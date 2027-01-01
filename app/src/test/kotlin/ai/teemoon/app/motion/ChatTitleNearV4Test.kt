// ports: none (Android probe for iOS's report after 960e7d07: near.ai chats get no generated title once the send path is v4).
//
// A near.ai chat's title, end to end through ChatViewModel on the E2EE v4 wire: the turn AND the title go through real OpenAiTransports
// (the title through ChatTitleRequest.liveTransport, the exact production builder; only the OkHttp client is a stand-in for the network,
// as in OpenAiTransportE2EEV4SendTest). The stand-in opens each request as the model enclave would and answers with a v4-sealed stream.
// The title body (max_tokens 1024, the lowest reasoning level, no tools) must pass the v4 allow-list, leave as v4, and its reply must set
// the chat's title.
//
// In the motion JVM (testDebugMotionCheck), as RequestBytesVs111Test and RefusedSealedSendTest: it builds real OkHttp clients, and once a
// Paparazzi test in the unit JVM has initialised OkHttp under layoutlib, OkHttp's static Platform is its Android one, whose certificate
// chain cleaner needs com/android/org/conscrypt/TrustManagerImpl (NoClassDefFoundError). It passed alone and failed by test order.
package ai.teemoon.app.motion

import ai.teemoon.app.ChatTitleRequest
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.app.ChatTitlesThisLaunch
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TurnWarnings
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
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
import kotlinx.serialization.json.JsonObject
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

@OptIn(ExperimentalCoroutinesApi::class)
class ChatTitleNearV4Test {
    private val dispatcher = StandardTestDispatcher()
    private var savedLogger: (String) -> Unit = {}
    @Before fun up() { Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset(); savedLogger = TurnWarnings.logger; TurnWarnings.logger = {} }
    // Teardown: each ChatViewModel's viewModelScope runs on Dispatchers.Main; its work is drained (MotionDrain), then the scope is
    // cancelled and the dispatcher drained before resetMain(),
    // or a job left behind fails a later test in this JVM with a Dispatchers.Main error (trust review LOW, 2026-12-18).
    private val vms = ArrayList<ChatViewModel>()
    private fun closeViewModels() { drain(vms, dispatcher.scheduler); vms.forEach { it.viewModelScope.cancel() }; vms.clear(); dispatcher.scheduler.advanceUntilIdle() }
    @After fun down() { closeViewModels(); Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache(); TurnWarnings.logger = savedLogger }

    private val enclave = ModelEnclave()

    private val CHAT_PATH = "/v1/chat/completions"
    private class Seen(val path: String, val headers: okhttp3.Headers, val wire: String, val inner: JsonObject)
    private val seen = ArrayList<Seen>()
    private val others = ArrayList<String>()

    /** The model enclave: opens the v4 request, answers [reply] when the inner body is the title's (it carries max_tokens), else the turn's. */
    private val network = Interceptor { chain ->
        val req = chain.request()
        others += req.url.encodedPath
        // anything but the chat path (the engine's signature fetch): not found, so nothing here reaches the real network
        if (req.url.encodedPath != CHAT_PATH) return@Interceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("nf")
            .body("".toResponseBody("application/json".toMediaType())).build()
        others.removeAt(others.size - 1)
        val wire = Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        val opened = enclave.open(req.header("X-Client-Pub-Key"), wire)
        seen += Seen(req.url.encodedPath, req.headers, wire, opened.inner)
        val body = opened.answer(if (opened.inner["max_tokens"] != null) "Paris Sights" else "The Louvre.")
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .header("Content-Type", "text/event-stream").body(body.toResponseBody("text/event-stream".toMediaType())).build()
    }
    private val stub = ai.teemoon.confidential.StubWire(OkHttpClient.Builder().addInterceptor(network).build())

    /**
     * The session's own context with the model key swapped for one this test holds the private half of (the preview record's key is a
     * fixed pattern bound into its quote, so the gate needs it). Everything else is the context the session handed over, sealedModels included.
     */
    private fun rekey(c: TeeContext): TeeContext =
        TeeContext(c.baseUrl, c.model, c.apiKey, c.attestation.copy(sealedKey = NearSealedKey.today(enclave.edPub)), c.gpuNodeUrl, enclave.peer())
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
            makeTransport = { permit, _, effort, affinity -> val endpoint = permit.place.chatCompletionsUrl; val m = permit.place.model; val tee = permit.seal?.context;
                OpenAiTransport(endpoint, m, apiKey = "sk-test", authHeaderName = place.authHeaderName, teeContext = tee?.let(::rekey), nearWire = stub.wire,
                    extraParams = place.extraParams, providerName = place.name, effort = effort?.let { ReasoningEffort.For(it, place) }, affinityID = affinity) },
            generatedTitlesEnabled = { true },
            makeTitleTransport = { permit -> val p = permit.place; val c = permit.seal?.context; ChatTitleRequest.liveTransport(ai.teemoon.confidential.permitForTests(p, "sk-test", c?.let(::rekey)), nearWire = stub.wire) }).also { vms += it }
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
        assertEquals("the title went to near.ai's chat path", CHAT_PATH, title.path)
        assertEquals("the title left as v4", "4", title.headers["X-Encryption-Version"])
        assertFalse("the title prompt went out in clear", title.wire.contains("a private question"))
        assertEquals("the title's cap was sealed in", "1024", title.inner["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("the reply set the chat's title (title card: ${card?.responseBody})", "paris sights", dao.threads.single().title)
    }

    /**
     * A model that thinks first (2026-12-26): 34 tokens of reasoning, then the title, on a plain place. The stand-in stops at the request's
     * own max_tokens, so a cap of 24 ends on reasoning alone and the chat keeps no title.
     */
    @Test fun aReplyThatThinksPast24TokensStillTitlesTheChat() = runTest(dispatcher) {
        val thinks = 34; var asked = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            asked++
            val wire = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            val cap = kotlinx.serialization.json.Json.parseToJsonElement(wire).jsonObject["max_tokens"]!!.jsonPrimitive.content.toInt()
            val whole = cap >= thinks + 2
            val events = List(minOf(thinks, cap)) { """{"choices":[{"index":0,"delta":{"reasoning_content":"hm "}}]}""" } +
                (if (whole) listOf("""{"choices":[{"index":0,"delta":{"content":"Red Bicycle"}}]}""") else emptyList()) +
                """{"choices":[{"index":0,"delta":{},"finish_reason":"${if (whole) "stop" else "length"}"}]}""" + "[DONE]"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").header("Content-Type", "text/event-stream")
                .body(events.joinToString("") { "data: $it\n\n" }.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { Provider.fireworks },
            makeTransport = { _, _, _, _ -> object : ai.teemoon.inference.GenerationTransport {
                override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<ai.teemoon.inference.Tool>, onPartial: (String) -> Unit) =
                    ai.teemoon.inference.TurnResult(content = "A red bicycle.", finishReason = "stop").also { onPartial(it.content) }
            } },
            generatedTitlesEnabled = { true },
            makeTitleTransport = { permit -> val p = permit.place; val c = permit.seal?.context; ChatTitleRequest.liveTransport(ai.teemoon.confidential.permitForTests(p, "sk-test", c), client = client) }).also { vms += it }
        vm.send("what is this?")
        // real IO dispatchers inside the transport: wait on the wall clock until the title request has ended
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.advanceUntilIdle()
            if (vm.state.value.titleRequestDebugInfo != null) break
            Thread.sleep(20)
        }
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("exactly one title request", 1, asked)
        assertEquals("the title after the thinking was stored", "red bicycle", dao.threads.single().title)
    }
}
