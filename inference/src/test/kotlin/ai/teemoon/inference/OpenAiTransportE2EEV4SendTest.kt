// ports: teemoonTests/E2EEV4SendTests.swift (iOS v1.3.0; iOS release/1.1.2, merge d26d1b8a; was 9f488328, implementation 35ee06f2)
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
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.E2EEV4Session
import ai.teemoon.confidential.Ed25519ToX25519
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.ModelEnclave.Companion.chunk
import ai.teemoon.confidential.ModelEnclave.Companion.sse
import ai.teemoon.confidential.TeeContext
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
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.time.Instant

class OpenAiTransportE2EEV4SendTest {
    private val base = "https://cloud-api.near.ai/v1"
    private val endpoint = "$base/chat/completions"

    private class Answer(val status: Int, val contentType: String, val body: String)

    private inner class Rig(val model: String = "z-ai/glm-5.3-flash", attested: String? = null,
                            extraParams: Map<String, String> = emptyMap(), customPeer: E2EEPeer? = null, modelKey: ModelEnclave = ModelEnclave()) {
        val key = modelKey
        val peer = customPeer ?: key.peer()
        val requests = ArrayList<Pair<okhttp3.Request, String>>()
        var respond: (okhttp3.Request, String, Int) -> Answer = { _, _, _ -> Answer(503, "application/json", "") }
        var failure: IOException? = null
        /** The server sends its answer and never closes: a read after it waits until the turn ends the call. */
        var staysOpen = false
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
                    .header("Content-Type", a.contentType).body(if (staysOpen) neverEnding(a.body, chain.call()) else a.body.toResponseBody(a.contentType.toMediaType())).build()
            }
            transport = OpenAiTransport(endpoint, model, "k", client = OkHttpClient.Builder().addInterceptor(stub).build(), teeContext = ctx,
                extraParams = extraParams)
        }
        fun run(prompt: String = "hello") = runBlocking { transport.runTurn(listOf(mapOf("role" to "user", "content" to prompt)), false, emptyList()) {} }
        fun versions(): List<String?> = requests.map { it.first.header("X-Encryption-Version") }

        fun open(request: okhttp3.Request, body: String) = key.open(request.header("X-Client-Pub-Key"), body)
    }

    // MARK: - The model's side of the wire

    private fun jsonReply(inner: JsonObject, s: E2EEV4Session, extraOuter: Map<String, JsonElement> = emptyMap()): String {
        val hex = ModelEnclave.sealReply(inner, s, ModelEnclave.salt(), E2EEV4.FrameKind.RESPONSE, 0, true)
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
    private fun v3SSE(text: String, clientKey: String): String {
        val sealed = E2EEEnvelope.seal(text.toByteArray(), Ed25519ToX25519.publicKey(clientKey.hexToBytes())).toHex()
        return "data: ${chunk(mapOf("content" to sealed), "stop")}\n\ndata: [DONE]\n\n"
    }

    private fun neverEnding(text: String, call: okhttp3.Call) = object : okhttp3.ResponseBody() {
        private val body = object : okio.ForwardingSource(Buffer().writeUtf8(text)) {
            override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { while (it < 0) { if (call.isCanceled()) throw IOException("Canceled"); Thread.sleep(2) } }
        }.buffer()
        override fun contentType() = "text/event-stream".toMediaType()
        override fun contentLength() = -1L
        override fun source() = body
    }

    private fun assertFails(what: String = "", block: () -> Unit) {
        try { block() } catch (_: LlmError) { return }
        fail("expected an LlmError: $what")
    }

    // MARK: - v4 by default

    @Test fun aSealedNearAISendGoesOutAsV4() {
        val rig = Rig()
        val seen = ArrayList<ModelEnclave.Opened>()
        rig.respond = { req, body, _ ->
            val wire = rig.open(req, body).also { seen += it }
            Answer(200, "text/event-stream", sse(listOf(chunk(mapOf("content" to "Hi"), "stop")), wire.session))
        }
        val out = rig.run("the secret prompt")
        assertEquals("Hi", out.content)
        assertEquals(1, rig.requests.size)
        val (request, wireBody) = rig.requests.first()
        assertEquals("4", request.header("X-Encryption-Version"))
        assertEquals("true", request.header("X-No-Aliasing"))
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

    /** Every sealed request asks for a stream, so a reply that is none is not the reply to it, sealed or not. */
    @Test fun aSealedJSONReplyToAStreamedRequestFailsTheSend() {
        val rig = Rig()
        rig.respond = { req, body, _ ->
            Answer(200, "application/json", jsonReply(ModelEnclave.obj("id" to "chatcmpl-j", "choices" to listOf(mapOf("index" to 0, "finish_reason" to "stop",
                "message" to mapOf("role" to "assistant", "content" to "fine")))), rig.open(req, body).session))
        }
        assertFails { rig.run() }
        assertEquals("not re-sent", 1, rig.requests.size)
    }

    /** A keep-alive server never closes: the turn ends at the authenticated end and [DONE], not at the socket's. */
    @Test(timeout = 20_000) fun theTurnEndsAtDoneWithoutWaitingForTheServerToClose() {
        val rig = Rig()
        rig.respond = { req, body, _ -> Answer(200, "text/event-stream", rig.open(req, body).answer("Hi")) }
        rig.staysOpen = true
        assertEquals("Hi", rig.run().content)
    }

    // MARK: - Any reply that does not open fails the send

    @Test fun aStreamThatDoesNotOpenFailsTheSend() {
        val a = chunk(mapOf("content" to "a"))
        val cases: List<Pair<String, (String, E2EEV4Session) -> String>> = listOf(
            "a plaintext chunk" to { _, _ -> "data: {\"id\":\"x\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"hi\"}}]}\n\ndata: [DONE]\n\n" },
            "a v3 reply" to { client, _ -> v3SSE("hi", client) },
            "[DONE] and nothing else" to { _, _ -> "data: [DONE]\n\n" },
            "a body with nothing in it" to { _, _ -> "" },
            // the opener says so only when it is fed again: never taken for the missing end after it
            "a bad chunk, and then no end" to { _, s -> sse(listOf(a), s, end = false, done = false) + "data: {\"encrypted_event\":\"00\"}\n\n" },
            "a bad chunk right before [DONE]" to { _, s -> sse(listOf(a), s, end = false, done = false) + "data: {\"encrypted_event\":\"00\"}\n\ndata: [DONE]\n\n" },
            "a bad last chunk without its blank line" to { _, s -> sse(listOf(a), s, end = false, done = false) + "data: {\"encrypted_event\":\"00\"}" },
            "an end that does not open" to { _, s -> sse(listOf(a), s, end = false, done = false) + "data: {\"encrypted_end\":\"00\"}\n\ndata: [DONE]\n\n" },
            "a frame sealed to another request" to { _, s ->
                sse(listOf(a), E2EEV4Session(s.suite, s.replyKey, ByteArray(32) { 7 }, s.requestNonce, s.path, s.stream)) },
            "an event: error" to { _, _ -> "event: error\ndata: {\"error\":{\"message\":\"x\"}}\n\n" },
        )
        for ((name, make) in cases) {
            val rig = Rig()
            rig.respond = { req, body, _ -> Answer(200, "text/event-stream", make(req.header("X-Client-Pub-Key")!!, rig.open(req, body).session)) }
            assertFails(name) { rig.run() }
            assertEquals("$name: re-sent", 1, rig.requests.size)
        }
    }

    /** protects: with any line end, a last record that does not open fails the turn, never "the end is missing"; and a real missing end keeps the words. */
    @Test fun aBadLastRecordIsNeverAMissingEnd() {
        val bad = "data: {\"encrypted_event\":\"00\"}\n\n"; val a = chunk(mapOf("content" to "a"))
        for (nl in listOf("\n", "\r\n", "\r")) for ((name, last) in listOf("closed" to bad, "no blank line" to bad.trim(), "one line end" to bad.dropLast(1), "[DONE]" to bad + "data: [DONE]\n\n", "the end's name" to bad.replace("event", "end"))) {
            val rig = Rig(); rig.respond = { req, body, _ -> Answer(200, "text/event-stream", (sse(listOf(a), rig.open(req, body).session, end = false, done = false) + last).replace("\n", nl)) }
            assertFails("$name ${nl.length}") { rig.run() }
        }
        for (nl in listOf("\n", "\r\n", "\r")) for (last in listOf("", "data: [DONE]\n\n", "data: {\"encrypted_ev", ": \"encrypted_end\"\n\n")) {
            val rig = Rig(); rig.respond = { req, body, _ -> Answer(200, "text/event-stream", (sse(listOf(a), rig.open(req, body).session, end = false, done = false) + last).replace("\n", nl)) }
            val out = rig.run(); assertEquals("$last ${nl.length}", listOf("a", null, true, null), listOf(out.content, out.finishReason, out.endedWithoutDone, out.report.verify))
        }
        for (nl in listOf("\r\n", "\r")) { val rig = Rig(); rig.respond = { req, body, _ -> Answer(200, "text/event-stream", sse(listOf(a), rig.open(req, body).session, done = false).replace("\n", nl)) }
            assertEquals("a" to false, rig.run().let { it.content to it.endedWithoutDone }) }
    }

    /** protects: the authenticated end makes the reply whole, and nothing after it is text. */
    @Test fun nothingAfterTheEndIsRead() {
        val a = chunk(mapOf("content" to "a")); val b = chunk(mapOf("content" to "b"))
        for (after in listOf<(E2EEV4Session) -> String>({ sse(listOf(b), it, end = false) }, { "data: [DONE]\n\ndata: {}\n\n" }, { "data: $b\n\n" }, { "" })) {
            val rig = Rig(); rig.respond = { req, body, _ -> val s = rig.open(req, body).session; Answer(200, "text/event-stream", sse(listOf(a), s, done = false) + after(s)) }
            val out = rig.run(); assertEquals("a" to false, out.content to out.endedWithoutDone)
        }
    }

    @Test fun aJSONReplyThatDoesNotOpenFailsTheSend() {
        val plain = ModelEnclave.obj("id" to "chatcmpl-j", "choices" to listOf(mapOf("index" to 0, "finish_reason" to "stop",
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
                else Answer(200, "text/event-stream", v3SSE("hi", req.header("X-Client-Pub-Key")!!))
            }
            assertFails(name) { rig.run() }
            assertEquals(name, row["requests"]!!.jsonPrimitive.content.toInt(), rig.requests.size)
            assertEquals(name, row["versionsOnWire"]!!.jsonArray.map { it.jsonPrimitive.content }, rig.versions())
        }
    }

    // MARK: - unsupported_encryption_version fails closed

    /** iOS theNextSendAfterUnsupportedIsStillV4: nothing is remembered from the answer; the next send to that model is v4 again. */
    @Test fun theNextSendAfterUnsupportedIsStillV4() {
        val key = ModelEnclave()
        val first = Rig(modelKey = key)
        first.respond = { _, _, _ -> Answer(400, "application/json", unsupported) }
        assertFails { first.run() }
        val second = Rig(modelKey = key)
        second.answerSSE(listOf(chunk(mapOf("content" to "again"), "stop")))
        assertEquals("again", second.run().content)
        assertEquals(listOf<String?>("4"), second.versions())
    }

    /**
     * iOS unsupportedEncryptionVersionFailsTheTurnWithNoV3Resend (02b74841): 1.2.0 has no v4-to-v3 fallback (the maintainer 2026-12-08,
     * via review and release: "Remove the fallback (Recommended)"; audit of d066d2f6, MEDIUM). The 400 is unauthenticated: anyone on the path to near.ai's gateway can forge it. It fails the turn
     * closed with the error card every other 400 gets, nothing goes out as v3, and the next send is v4 again.
     */
    @Test fun aForgedUnsupportedVersionFailsClosedAndSendsNoV3() {
        val rig = Rig()
        rig.respond = { req, _, _ ->
            if (req.header("X-Encryption-Version") == "4") Answer(400, "application/json", unsupported)
            else Answer(200, "text/event-stream", v3SSE("downgraded", req.header("X-Client-Pub-Key")!!))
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
        val seen = ArrayList<ModelEnclave.Opened>()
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
        val peer = E2EEPeer(ByteArray(32))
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
}
