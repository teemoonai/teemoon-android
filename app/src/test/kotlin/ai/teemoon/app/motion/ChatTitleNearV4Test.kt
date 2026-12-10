// ports: none (Android probe for iOS's report after 960e7d07: near.ai chats get no generated title once the send path is v4).
//
// A near.ai chat's title, end to end through ChatViewModel on the E2EE v4 wire: the turn AND the title go through real OpenAiTransports
// (the title through ChatTitleRequest.liveTransport, the exact production builder; only the OkHttp client is a stand-in for the network,
// as in OpenAiTransportE2EEV4SendTest). The stand-in opens each request as the model enclave would and answers with a v4-sealed stream.
// The title body (max_tokens 24, the lowest reasoning level, no tools) must pass the v4 allow-list, leave as v4, and its reply must set
// the chat's title.
//
// In the motion JVM (testDebugMotionCheck), as RequestBytesVs111Test and RefusedSealedSendTest: it builds real OkHttp clients, and once a
// Paparazzi test in the unit JVM has initialised OkHttp under layoutlib, OkHttp's static Platform is its Android one, whose certificate
// chain cleaner needs com/android/org/conscrypt/TrustManagerImpl (NoClassDefFoundError). It passed alone and failed by test order.
package ai.teemoon.app.motion

import ai.teemoon.app.ChatTitleRequest
import ai.teemoon.app.ChatTitlesThisLaunch
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TurnWarnings

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.E2EEEnvelope
import ai.teemoon.confidential.E2EESuite
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.E2EEV4Session
import ai.teemoon.confidential.Ed25519ToX25519
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.XChaChaPoly
import ai.teemoon.confidential.hexToBytes
import ai.teemoon.confidential.toHex
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.ReasoningEffort
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.NamedParameterSpec
import java.security.spec.XECPrivateKeySpec
import java.security.spec.XECPublicKeySpec
import javax.crypto.KeyAgreement

@OptIn(ExperimentalCoroutinesApi::class)
class ChatTitleNearV4Test {
    private val dispatcher = StandardTestDispatcher()
    private var savedLogger: (String) -> Unit = {}
    @Before fun up() { Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset(); savedLogger = TurnWarnings.logger; TurnWarnings.logger = {} }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache(); TurnWarnings.logger = savedLogger }

    private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val edPub: ByteArray = kp.public.encoded.takeLast(32).toByteArray()
    private val x25519Priv: ByteArray = Ed25519ToX25519.privateKey(kp.private.encoded.takeLast(32).toByteArray())

    private class Seen(val path: String, val headers: okhttp3.Headers, val wire: String, val inner: JsonObject)
    private val seen = ArrayList<Seen>()
    private val others = ArrayList<String>()

    /** The model enclave: opens the v4 request, answers [reply] when the inner body is the title's (it carries max_tokens), else the turn's. */
    private val stub = Interceptor { chain ->
        val req = chain.request()
        others += req.url.encodedPath
        // anything but the chat path (the engine's signature fetch): not found, so nothing here reaches the real network
        if (req.url.encodedPath != E2EEV4.CHAT_PATH) return@Interceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("nf")
            .body("".toResponseBody("application/json".toMediaType())).build()
        others.removeAt(others.size - 1)
        val wire = Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        val outer = Json.parseToJsonElement(wire).jsonObject
        val blob = outer["encrypted_request"]!!.jsonPrimitive.content.hexToBytes()
        val shared = ecdh(x25519Priv, blob.copyOfRange(0, 32))
        val replyKey = req.header("X-Client-Pub-Key")!!.hexToBytes()
        val stream = outer["stream"]?.jsonPrimitive?.content == "true"
        val aad = E2EEV4.requestAAD(E2EESuite.ED25519, replyKey, E2EEV4.CHAT_PATH, outer["model"]!!.jsonPrimitive.content, stream)
        val frame = XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), E2EEEnvelope.deriveKey(shared), aad)
        val length = frame.copyOfRange(25, 29).fold(0) { acc, x -> acc shl 8 or (x.toInt() and 0xff) }
        val inner = Json.parseToJsonElement(String(frame.copyOfRange(29, 29 + length))).jsonObject
        seen += Seen(req.url.encodedPath, req.headers, wire, inner)
        val session = E2EEV4Session(E2EESuite.ED25519, replyKey, shared, frame.copyOfRange(9, 25), E2EEV4.CHAT_PATH, stream)
        val text = if (inner["max_tokens"] != null) "Paris Sights" else "The Louvre."
        val body = sse(listOf(chunk(mapOf("role" to "assistant", "content" to text)), chunk(emptyMap(), "stop")), session)
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .header("Content-Type", "text/event-stream").body(body.toResponseBody("text/event-stream".toMediaType())).build()
    }
    private val client = OkHttpClient.Builder().addInterceptor(stub).build()

    private fun ecdh(priv: ByteArray, pub: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("XDH")
        val sk = kf.generatePrivate(XECPrivateKeySpec(NamedParameterSpec.X25519, priv))
        val pk = kf.generatePublic(XECPublicKeySpec(NamedParameterSpec.X25519, BigInteger(1, pub.reversedArray())))
        return KeyAgreement.getInstance("XDH").apply { init(sk); doPhase(pk, true) }.generateSecret()
    }

    private fun sealReply(obj: JsonElement, s: E2EEV4Session, salt: ByteArray, kind: E2EEV4.FrameKind, seq: Long, isFinal: Boolean): String {
        val json = obj.toString().toByteArray()
        var frame = byteArrayOf(0, 0, (json.size shr 8).toByte(), json.size.toByte()) + json
        frame += ByteArray(E2EEV4.paddedLength(frame.size, 64) - frame.size)
        val key = E2EEV4.responseKey(s.sharedSecret, salt, s.suite, s.replyKey, s.requestNonce)
        val aad = E2EEV4.responseAAD(s.suite, s.replyKey, s.requestNonce, salt, s.path, s.stream, kind, seq, isFinal)
        return (salt + XChaChaPoly.seal(frame, key, null, aad).combined).toHex()
    }

    private fun line(key: String, hex: String) = JsonObject(mapOf(key to JsonPrimitive(hex))).toString()

    private fun sse(chunks: List<JsonObject>, s: E2EEV4Session): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        var text = ""
        chunks.forEachIndexed { i, c -> text += "data: " + line("encrypted_event", sealReply(c, s, salt, E2EEV4.FrameKind.STREAM_EVENT, i.toLong(), false)) + "\n\n" }
        text += "data: " + line("encrypted_end", sealReply(JsonObject(mapOf("chunk_count" to JsonPrimitive(chunks.size))), s, salt,
            E2EEV4.FrameKind.STREAM_END, chunks.size.toLong(), true)) + "\n\n"
        return text + "data: [DONE]\n\n"
    }

    private fun chunk(delta: Map<String, String>, finish: String? = null): JsonObject = JsonObject(mapOf(
        "id" to JsonPrimitive("c1"), "object" to JsonPrimitive("chat.completion.chunk"), "model" to JsonPrimitive("m"),
        "choices" to JsonArray(listOf(JsonObject(mapOf("index" to JsonPrimitive(0),
            "delta" to JsonObject(delta.mapValues { JsonPrimitive(it.value) }),
            "finish_reason" to (finish?.let { JsonPrimitive(it) } ?: JsonNull)))))))

    /**
     * The session's own context with the model key swapped for one this test holds the private half of (the preview record's key is a
     * fixed pattern bound into its quote, so the gate needs it). Everything else is the context the session handed over, sealedModels included.
     */
    private fun rekey(c: TeeContext): TeeContext =
        TeeContext(c.baseUrl, c.model, c.apiKey, c.attestation.copy(modelEd25519PubKey = edPub), c.gpuNodeUrl, E2EEPeer(edPub))
            .also { it.sealedModels = c.sealedModels }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    @Test fun aNearAIChatsTitleLeavesAsV4AndSetsTheTitle() = runTest(dispatcher) {
        val model = "zai-org/TITLE-V4-PROBE"
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val record = AttestationRecord.preview.copy(model = model, attestedModelName = model)
        val place = Provider.nearAI.copy(id = record.providerID, model = model)
        val session = ConfidentialSession(this, { place }, credentialFor = { "sk-test" },
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.verifierSettleTimeoutMs = 300
        session.attestation = record
        session.lastRequestUsedE2EE = true
        session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        session.gpuAttestation = NrasVerification.Verified
        session.tlsAttestation = TlsAttestation.Verified
        runCurrent()
        assertTrue("precondition: the gate allows: ${session.sendPolicy}", session.sendPolicy == TrustSendPolicy.ALLOW && !session.sendPending)

        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session,
            makeTransport = { _, endpoint, m, tee, _, effort, affinity ->
                OpenAiTransport(endpoint, m, apiKey = "sk-test", authHeaderName = place.authHeaderName, client = client, teeContext = tee?.let(::rekey),
                    extraParams = place.extraParams, providerName = place.name, effort = effort?.let { ReasoningEffort.For(it, place) }, affinityID = affinity) },
            generatedTitlesEnabled = { true },
            makeTitleTransport = { p, c -> ChatTitleRequest.liveTransport(p, "sk-test", c?.let(::rekey), client = client) })
        vm.send("a private question")
        // real IO dispatchers inside the transport: wait on the wall clock for the title job to land
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.advanceUntilIdle()
            if (dao.threads.single().title != null) break
            Thread.sleep(20)
        }
        val card = vm.state.value.titleRequestDebugInfo
        assertEquals("the turn and the title both went out (title card: ${card?.responseBody}; other paths: $others)", 2, seen.size)
        val title = seen[1]
        assertEquals("the title went to near.ai's chat path", E2EEV4.CHAT_PATH, title.path)
        assertEquals("the title left as v4", "4", title.headers["X-Encryption-Version"])
        assertFalse("the title prompt went out in clear", title.wire.contains("a private question"))
        assertEquals("the title's cap was sealed in", "24", title.inner["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("the reply set the chat's title (title card: ${card?.responseBody})", "paris sights", dao.threads.single().title)
    }
}
