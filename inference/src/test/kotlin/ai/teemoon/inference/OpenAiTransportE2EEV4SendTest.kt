// ports: teemoonTests/E2EEV4SendTests.swift (iOS v1.2.0; iOS release/1.1.2, merge d26d1b8a; was 9f488328, implementation 35ee06f2)
//
// E2EE v4 on the send path, through OpenAiTransport: every sealed near.ai send is v4 and no answer sends it again as v3,
// near.ai's unauthenticated `unsupported_encryption_version` (HTTP 400) included (the maintainer 2026-12-08, "Remove the fallback
// (Recommended)": a forger's downgrade); the request names the attested model id; every reply opens through the v4 openers or the turn fails;
// a seal that fails locally sends nothing. Android differs only in the harness: OkHttp interceptors stand in for iOS's
// URLProtocol stub. theModelLegKeepsTheServedNameVerbatim lives in AttestationServiceTest and the session's version in
// ConfidentialSessionTest (both :confidential).
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.E2EEEnvelope
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.E2EESuite
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.E2EEV4Session
import ai.teemoon.confidential.E2EEVersionMemory
import ai.teemoon.confidential.Ed25519ToX25519
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.XChaChaPoly
import ai.teemoon.confidential.hexToBytes
import ai.teemoon.confidential.toHex
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.NamedParameterSpec
import java.security.spec.XECPrivateKeySpec
import java.security.spec.XECPublicKeySpec
import java.time.Instant
import javax.crypto.KeyAgreement

class OpenAiTransportE2EEV4SendTest {
    private val base = "https://cloud-api.near.ai/v1"
    private val endpoint = "$base/chat/completions"

    private class ModelKey {
        private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val edPub: ByteArray = kp.public.encoded.takeLast(32).toByteArray()
        val x25519Priv: ByteArray = Ed25519ToX25519.privateKey(kp.private.encoded.takeLast(32).toByteArray())
    }

    private class Answer(val status: Int, val contentType: String, val body: String)

    /** What the model enclave sees of a v4 request: the outer JSON, the opened inner JSON and the session its replies are sealed under. */
    private class Opened(val outer: JsonObject, val inner: JsonObject, val session: E2EEV4Session)

    private inner class Rig(val model: String = "z-ai/glm-5.3-flash", attested: String? = null, val memory: E2EEVersionMemory = E2EEVersionMemory(),
                            extraParams: Map<String, String> = emptyMap(), customPeer: E2EEPeer? = null, modelKey: ModelKey = ModelKey()) {
        val key = modelKey
        val peer = customPeer ?: E2EEPeer(key.edPub)
        val requests = ArrayList<Pair<okhttp3.Request, String>>()
        var respond: (okhttp3.Request, String, Int) -> Answer = { _, _, _ -> Answer(503, "application/json", "") }
        var failure: IOException? = null
        val transport: OpenAiTransport
        init {
            val record = AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null,
                gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = key.edPub,
                quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p",
                attestedModelName = attested ?: model)
            val ctx = TeeContext(base, model, "k", record, null, peer)
            val stub = Interceptor { chain ->
                val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                val index = requests.size
                requests += chain.request() to body
                failure?.let { throw it }
                val a = respond(chain.request(), body, index)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(a.status).message("x")
                    .header("Content-Type", a.contentType).body(a.body.toResponseBody(a.contentType.toMediaType())).build()
            }
            transport = OpenAiTransport(endpoint, model, "k", client = OkHttpClient.Builder().addInterceptor(stub).build(), teeContext = ctx,
                extraParams = extraParams, e2eeVersions = memory)
        }
        fun run(prompt: String = "hello") = runBlocking { transport.runTurn(listOf(mapOf("role" to "user", "content" to prompt)), false, emptyList()) {} }
        fun versions(): List<String?> = requests.map { it.first.header("X-Encryption-Version") }

        /** Opens a v4 request as the model enclave would: the outer pair binds the AAD, the frame carries the nonce. */
        fun open(request: okhttp3.Request, body: String): Opened {
            val outer = Json.parseToJsonElement(body).jsonObject
            val blob = outer["encrypted_request"]!!.jsonPrimitive.content.hexToBytes()
            val shared = ecdh(key.x25519Priv, blob.copyOfRange(0, 32))
            val replyKey = request.header("X-Client-Pub-Key")!!.hexToBytes()
            val modelId = outer["model"]!!.jsonPrimitive.content
            val stream = outer["stream"]?.jsonPrimitive?.content == "true"
            val aad = E2EEV4.requestAAD(E2EESuite.ED25519, replyKey, E2EEV4.CHAT_PATH, modelId, stream)
            val frame = XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), E2EEEnvelope.deriveKey(shared), aad)
            assertEquals(4.toByte(), frame[0])
            val length = frame.copyOfRange(25, 29).fold(0) { acc, x -> acc shl 8 or (x.toInt() and 0xff) }
            val nonce = frame.copyOfRange(9, 25)
            val inner = Json.parseToJsonElement(String(frame.copyOfRange(29, 29 + length))).jsonObject
            return Opened(outer, inner, E2EEV4Session(E2EESuite.ED25519, replyKey, shared, nonce, E2EEV4.CHAT_PATH, stream))
        }
    }

    // MARK: - The model's side of the wire

    /** The model enclave's X25519 agreement (JDK XDH: :inference's tests carry no BouncyCastle). */
    private fun ecdh(priv: ByteArray, pub: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("XDH")
        val sk = kf.generatePrivate(XECPrivateKeySpec(NamedParameterSpec.X25519, priv))
        val pk = kf.generatePublic(XECPublicKeySpec(NamedParameterSpec.X25519, BigInteger(1, pub.reversedArray())))
        return KeyAgreement.getInstance("XDH").apply { init(sk); doPhase(pk, true) }.generateSecret()
    }

    private fun salt() = ByteArray(16).also { SecureRandom().nextBytes(it) }

    private fun sealReply(obj: JsonElement, s: E2EEV4Session, salt: ByteArray, kind: E2EEV4.FrameKind, seq: Long, isFinal: Boolean): String {
        val json = obj.toString().toByteArray()
        var frame = byteArrayOf(0, 0, (json.size shr 8).toByte(), json.size.toByte()) + json
        frame += ByteArray(E2EEV4.paddedLength(frame.size, 64) - frame.size)
        val key = E2EEV4.responseKey(s.sharedSecret, salt, s.suite, s.replyKey, s.requestNonce)
        val aad = E2EEV4.responseAAD(s.suite, s.replyKey, s.requestNonce, salt, s.path, s.stream, kind, seq, isFinal)
        return (salt + XChaChaPoly.seal(frame, key, null, aad).combined).toHex()
    }

    private fun line(key: String, hex: String) = JsonObject(mapOf(key to JsonPrimitive(hex))).toString()

    private fun chunk(delta: Map<String, Any?>, finish: String? = null): JsonObject =
        OpenAiTransportE2EEV3Test.chunk(delta, finish)

    /** A v4 stream: one `encrypted_event` per chunk, then `encrypted_end` and `[DONE]` unless left out. */
    private fun sse(chunks: List<JsonObject>, s: E2EEV4Session, end: Boolean = true, done: Boolean = true, after: String = ""): String {
        val salt = salt()
        var text = ""
        chunks.forEachIndexed { i, c -> text += "data: " + line("encrypted_event", sealReply(c, s, salt, E2EEV4.FrameKind.STREAM_EVENT, i.toLong(), false)) + "\n\n" }
        if (end) text += "data: " + line("encrypted_end", sealReply(JsonObject(mapOf("chunk_count" to JsonPrimitive(chunks.size))), s, salt,
            E2EEV4.FrameKind.STREAM_END, chunks.size.toLong(), true)) + "\n\n"
        if (done) text += "data: [DONE]\n\n"
        return text + after
    }

    private fun jsonReply(inner: JsonObject, s: E2EEV4Session, extraOuter: Map<String, JsonElement> = emptyMap()): String {
        val hex = sealReply(inner, s, salt(), E2EEV4.FrameKind.RESPONSE, 0, true)
        val outer = linkedMapOf<String, JsonElement>("object" to JsonPrimitive("chat.completion"), "encrypted_response" to JsonPrimitive(hex))
        inner["id"]?.let { outer["id"] = it }
        return JsonObject(outer + extraOuter).toString()
    }

    private fun Rig.answerSSE(chunks: List<JsonObject>) {
        respond = { req, body, _ -> Answer(200, "text/event-stream", sse(chunks, open(req, body).session)) }
    }

    /** near.ai's gateway answer for a version it does not take (nearai/cloud-api ErrorResponse::new). */
    private val unsupported = """{"error":{"message":"E2EE v4 is not supported on this endpoint","type":"unsupported_encryption_version","param":null,"code":null}}"""

    /** A v3 reply: each protected field sealed to the client's key on its own. */
    private fun Rig.v3SSE(text: String): String {
        val sealed = E2EEEnvelope.seal(text.toByteArray(), peer.agreementPublicKey).toHex()
        return OpenAiTransportE2EEV3Test.sse(listOf(chunk(mapOf("content" to sealed), "stop")))
    }

    private fun assertFails(what: String = "", block: () -> Unit) {
        try { block() } catch (_: LlmError) { return }
        fail("expected an LlmError: $what")
    }

    // MARK: - v4 by default

    @Test fun aSealedNearAISendGoesOutAsV4() {
        val rig = Rig()
        val seen = ArrayList<Opened>()
        rig.respond = { req, body, _ ->
            val wire = rig.open(req, body).also { seen += it }
            Answer(200, "text/event-stream", sse(listOf(chunk(mapOf("content" to "Hi"), "stop")), wire.session))
        }
        val out = rig.run("the secret prompt")
        assertEquals("Hi", out.content)
        assertEquals(1, rig.requests.size)
        val (request, wireBody) = rig.requests.first()
        assertEquals("4", request.header("X-Encryption-Version"))
        assertEquals(rig.peer.clientPubKeyHex, request.header("X-Client-Pub-Key"))
        assertEquals(rig.peer.modelPubKeyHex, request.header("X-Model-Pub-Key"))
        assertFalse("nothing of the prompt in the clear", wireBody.contains("the secret prompt"))
        assertEquals(setOf("model", "encrypted_request", "stream"), seen.first().outer.keys)
        assertEquals("the secret prompt", seen.first().inner["messages"]!!.jsonArray.first().jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test fun aStreamedReplyOpensThroughTheV4Opener() {
        val rig = Rig()
        rig.answerSSE(listOf(
            chunk(mapOf("role" to "assistant", "content" to "")),
            chunk(mapOf("reasoning_content" to "thinking")),
            chunk(mapOf("content" to "Hel")),
            chunk(mapOf("content" to "lo")),
            chunk(emptyMap(), "stop"),
        ))
        val out = rig.run()
        assertEquals("Hello", out.content)
        assertEquals("thinking", out.reasoning)
        assertEquals("stop", out.finishReason)
        assertTrue(out.report.isE2eeActive)
    }

    @Test fun aJSONReplyOpensThroughTheV4Opener() {
        val rig = Rig()
        rig.respond = { req, body, _ ->
            val inner = OpenAiTransportE2EEV3Test.obj("id" to "chatcmpl-j", "object" to "chat.completion",
                "choices" to listOf(mapOf("index" to 0, "finish_reason" to "stop",
                    "message" to mapOf("role" to "assistant", "content" to "fine", "reasoning_content" to "why"))),
                "usage" to mapOf("completion_tokens" to 3))
            Answer(200, "application/json", jsonReply(inner, rig.open(req, body).session))
        }
        val out = rig.run()
        assertEquals("fine", out.content)
        assertEquals("why", out.reasoning)
    }

    // MARK: - Any reply that does not open fails the send

    @Test fun aStreamThatDoesNotOpenFailsTheSend() {
        val a = chunk(mapOf("content" to "a"))
        val cases: List<Pair<String, (Rig, E2EEV4Session) -> String>> = listOf(
            "a plaintext chunk" to { _, _ -> "data: {\"id\":\"x\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"hi\"}}]}\n\ndata: [DONE]\n\n" },
            "a v3 reply" to { rig, _ -> rig.v3SSE("hi") },
            "[DONE] before encrypted_end" to { _, s -> sse(listOf(a), s, end = false) },
            "the body ends before encrypted_end" to { _, s -> sse(listOf(a), s, end = false, done = false) },
            "an event after encrypted_end" to { _, s ->
                sse(listOf(a), s, done = false) + sse(listOf(chunk(mapOf("content" to "b"))), s, end = false, done = false) },
            "a frame sealed to another request" to { _, s ->
                sse(listOf(a), E2EEV4Session(s.suite, s.replyKey, ByteArray(32) { 7 }, s.requestNonce, s.path, s.stream)) },
            "an event: error" to { _, _ -> "event: error\ndata: {\"error\":{\"message\":\"x\"}}\n\n" },
        )
        for ((name, make) in cases) {
            val rig = Rig()
            rig.respond = { req, body, _ -> Answer(200, "text/event-stream", make(rig, rig.open(req, body).session)) }
            assertFails(name) { rig.run() }
            assertEquals("$name: re-sent", 1, rig.requests.size)
        }
    }

    @Test fun aJSONReplyThatDoesNotOpenFailsTheSend() {
        val plain = OpenAiTransportE2EEV3Test.obj("id" to "chatcmpl-j", "choices" to listOf(mapOf("index" to 0, "finish_reason" to "stop",
            "message" to mapOf("role" to "assistant", "content" to "hi"))))
        val cases: List<Pair<String, (E2EEV4Session) -> String>> = listOf(
            "a plaintext reply" to { _ -> plain.toString() },
            "not JSON" to { _ -> "hello" },
            "a plaintext field beside the ciphertext" to { s -> jsonReply(plain, s, mapOf("choices" to plain["choices"]!!)) },
        )
        for ((name, make) in cases) {
            val rig = Rig()
            rig.respond = { req, body, _ -> Answer(200, "application/json", make(rig.open(req, body).session)) }
            assertFails(name) { rig.run() }
            assertEquals("$name: re-sent", 1, rig.requests.size)
        }
    }

    // MARK: - sendgate.json 0.9.4 encryptionVersion

    /**
     * iOS E2EEV4SendTests.everyEncryptionVersionRowFailsWithOneV4Request (02b74841): the kit's rows, run through the real transport.
     * A v3 retry would answer; the row says the turn fails with only its one v4 request on the wire.
     */
    @Test fun everyEncryptionVersionRowFailsWithOneV4Request() {
        val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
        val rows = kit["encryptionVersion"]!!.jsonArray.map { it.jsonObject }
        assertTrue("at least 3 rows", rows.size >= 3)
        for (row in rows) {
            val name = row["name"]!!.jsonPrimitive.content
            assertEquals("$name: only a failed v4 turn is pinned", "4", row["requestVersion"]!!.jsonPrimitive.content)
            assertEquals(name, "fails", row["turn"]!!.jsonPrimitive.content)
            val status = row["status"]!!.jsonPrimitive.content.toInt()
            val body = row["body"]!!.jsonPrimitive.content
            val rig = Rig()
            rig.respond = { req, _, _ ->
                if (req.header("X-Encryption-Version") == "4") Answer(status, "application/json", body)
                else Answer(200, "text/event-stream", rig.v3SSE("hi"))
            }
            assertFails(name) { rig.run() }
            assertEquals(name, row["requests"]!!.jsonPrimitive.content.toInt(), rig.requests.size)
            assertEquals(name, row["versionsOnWire"]!!.jsonArray.map { it.jsonPrimitive.content }, rig.versions())
        }
    }

    // MARK: - unsupported_encryption_version fails closed

    /** iOS theNextSendAfterUnsupportedIsStillV4: nothing is remembered from the answer; the next send to that model is v4 again. */
    @Test fun theNextSendAfterUnsupportedIsStillV4() {
        val memory = E2EEVersionMemory()
        val key = ModelKey()
        val first = Rig(memory = memory, modelKey = key)
        first.respond = { _, _, _ -> Answer(400, "application/json", unsupported) }
        assertFails { first.run() }
        val second = Rig(memory = memory, modelKey = key)
        second.answerSSE(listOf(chunk(mapOf("content" to "again"), "stop")))
        assertEquals("again", second.run().content)
        assertEquals(listOf<String?>("4"), second.versions())
    }

    /**
     * iOS unsupportedEncryptionVersionFailsTheTurnWithNoV3Resend (02b74841): 1.2.0 has no v4-to-v3 fallback (the maintainer 2026-12-08,
     * via pm and release: "Remove the fallback (Recommended)"; audit of d066d2f6, MEDIUM). The 400 is unauthenticated: anyone on the path to near.ai's gateway can forge it. It fails the turn
     * closed with the error card every other 400 gets, nothing goes out as v3, and the next send is v4 again.
     */
    @Test fun aForgedUnsupportedVersionFailsClosedAndSendsNoV3() {
        val rig = Rig()
        rig.respond = { req, _, _ ->
            if (req.header("X-Encryption-Version") == "4") Answer(400, "application/json", unsupported)
            else Answer(200, "text/event-stream", rig.v3SSE("downgraded"))
        }
        try { rig.run(); fail("expected an LlmError") } catch (e: LlmError) {
            assertEquals(400, e.httpStatus)
            assertEquals("the card every 400 gets", LlmError.apiErrorMessage(unsupported, 400, endpoint), e.userMessage)
            assertEquals(unsupported, e.responseBody)
        }
        assertEquals("no v3 request", listOf<String?>("4"), rig.versions())

        rig.answerSSE(listOf(chunk(mapOf("content" to "x"), "stop")))
        assertEquals("x", rig.run().content)
        assertEquals("the next send is v4 again", listOf<String?>("4", "4"), rig.versions())
    }

    /** No answer, unsupported_encryption_version included, is ever sent again under v3. */
    @Test fun noOtherAnswerFallsBackToV3() {
        val answers = listOf(
            500 to """{"error":{"message":"Internal error","type":"server_error","param":null,"code":null}}""",
            401 to """{"error":{"message":"Invalid API key","type":"authentication_error","param":null,"code":null}}""",
            400 to """{"error":{"message":"Invalid X-Encryption-Version: 4. Must be 1, 2 or 3","type":"bad_request","param":null,"code":null}}""",
            400 to """{"error":{"message":"Model 'a' is an alias of 'b'. Model aliases are not supported with E2EE v4; use the canonical model name 'b'.","type":"model_alias_rejected","param":null,"code":null}}""",
            400 to """{"error":{"message":"Auto-redact is not supported with E2EE v4","type":"unsupported_parameter","param":null,"code":null}}""",
            400 to """{"error":{"message":"unsupported_encryption_version","type":"invalid_request_error","param":null,"code":null}}""",
            500 to unsupported,
            400 to "unsupported_encryption_version",
            400 to unsupported,
            503 to "",
        )
        for ((status, body) in answers) {
            val rig = Rig()
            rig.respond = { _, _, _ -> Answer(status, "application/json", body) }
            assertFails("$status $body") { rig.run() }
            assertEquals("$status $body", listOf<String?>("4"), rig.versions())
            assertEquals("$status: not remembered", "4", rig.memory.version)
        }
    }

    @Test fun aTransportErrorNeverFallsBack() {
        val rig = Rig()
        rig.failure = IOException("connection lost")
        try { rig.run(); fail("expected an IOException") } catch (_: IOException) {}
        assertEquals(listOf<String?>("4"), rig.versions())
    }

    // MARK: - The model id

    /** v4 refuses aliases: the request names the id the enclave's attestation answered with. */
    @Test fun theRequestNamesTheAttestedModel() {
        val canonical = "deepseek-ai/DeepSeek-V4.1-Flash-1017"
        val rig = Rig(model = "deepseek-ai/deepseek-v4.1-flash-1017", attested = canonical)
        val seen = ArrayList<Opened>()
        rig.respond = { req, body, _ ->
            val wire = rig.open(req, body).also { seen += it }
            Answer(200, "text/event-stream", sse(listOf(chunk(mapOf("content" to "ok"), "stop")), wire.session))
        }
        rig.run()
        assertEquals(canonical, seen.first().outer["model"]!!.jsonPrimitive.content)
        assertEquals(canonical, seen.first().inner["model"]!!.jsonPrimitive.content)
    }

    // MARK: - Fail closed

    /** A v4 seal that throws locally (a low-order model key) sends nothing, as v3 does. */
    @Test fun aSealThatFailsLocallySendsNothing() {
        val peer = E2EEPeer.bypassingConversion(ByteArray(32), "00".repeat(32))
        val rig = Rig(customPeer = peer)
        rig.respond = { _, _, _ -> Answer(200, "text/event-stream", "") }
        assertFails { rig.run() }
        assertTrue("nothing touched the wire", rig.requests.isEmpty())
    }

    @Test fun aBodyOutsideTheAllowListSendsNothing() {
        val rig = Rig(extraParams = mapOf("return_token_ids" to "true"))
        rig.respond = { _, _, _ -> Answer(200, "text/event-stream", "") }
        assertFails { rig.run() }
        assertTrue(rig.requests.isEmpty())
    }

    /** The v3 suites pin their wire with the v3Only() seam. */
    @Test fun aV3OnlyMemorySendsV3() {
        val rig = Rig(memory = E2EEVersionMemory.v3Only())
        rig.respond = { _, _, _ -> Answer(200, "text/event-stream", rig.v3SSE("hi")) }
        assertEquals("hi", rig.run().content)
        assertEquals(listOf<String?>("3"), rig.versions())
    }
}
