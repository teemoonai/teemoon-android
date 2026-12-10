// ports: teemoonTests/E2EEV3TransportTests.swift (iOS v1.2.0; + E2EEV3ConformanceTests.theAllowListIsConsistentWithV3sFieldSet)
//
// teemoon-ios docs/E2EE_V3.md (iOS, not yet public) through OpenAiTransport: what a sealed turn puts on the wire, how strict its reply is, and that no
// answer from the server ever sends the request again under v2 or in plaintext (conformance/e2ee-v3.json `downgrade`).
// Android differs only in the harness: OkHttp interceptors stand in for iOS's URLProtocol stub. The expert-view line and
// ConfidentialSession.lastSealedE2EEVersion are not ported (a new user-visible string, wording pending the maintainer).
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.E2EEEnvelope
import ai.teemoon.confidential.E2EEFieldLabel
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.E2EEVersionCopy
import ai.teemoon.confidential.E2EEVersionMemory
import ai.teemoon.confidential.Ed25519ToX25519
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.hexToBytes
import ai.teemoon.confidential.toHex
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.time.Instant

class OpenAiTransportE2EEV3Test {
    internal class ModelKey {
        private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val edPub: ByteArray = kp.public.encoded.takeLast(32).toByteArray()
        val x25519Priv: ByteArray = Ed25519ToX25519.privateKey(kp.private.encoded.takeLast(32).toByteArray())
    }

    internal class Answer(val status: Int, val contentType: String, val body: String)

    /** A rig: the transport, its peer and the requests the stub saw. [answer] is what the stub answers every request with; [failure] is thrown instead. */
    internal class Rig(val model: ModelKey = ModelKey()) {
        val peer = E2EEPeer(model.edPub)
        val requests = ArrayList<Pair<okhttp3.Request, String>>()
        var answer = Answer(503, "application/json", "")
        var failure: IOException? = null
        val transport: OpenAiTransport
        init {
            val record = AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null,
                gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = model.edPub,
                quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p")
            val ctx = TeeContext("https://cloud-api.near.ai/v1", "z-ai/glm-5.3-flash", "k", record, null, peer)
            val stub = Interceptor { chain ->
                requests += chain.request() to Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                failure?.let { throw it }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(answer.status).message("x")
                    .header("Content-Type", answer.contentType).body(answer.body.toResponseBody(answer.contentType.toMediaType())).build()
            }
            transport = OpenAiTransport("https://cloud-api.near.ai/v1/chat/completions", "z-ai/glm-5.3-flash", "k",
                client = OkHttpClient.Builder().addInterceptor(stub).build(), teeContext = ctx, e2eeVersions = E2EEVersionMemory.v3Only())
        }
        fun seal(text: String): String = E2EEEnvelope.seal(text.toByteArray(), peer.agreementPublicKey).toHex()
        fun run(tools: Boolean = false) = runBlocking {
            transport.runTurn(listOf(mapOf("role" to "user", "content" to "hello")), tools, if (tools) listOf(searchTool) else emptyList()) {}
        }
    }

    companion object {
        internal val searchTool = object : Tool {
            override val name = "web_search"; override val description = "search the web"
            override val parametersSchema = """{"type":"object","properties":{"query":{"type":"string"}}}"""
            override suspend fun execute(argumentsJson: String) = ""
        }
        private val kit = Json.parseToJsonElement(OpenAiTransportE2EEV3Test::class.java.getResourceAsStream("/e2ee-v3.json")!!.reader().readText()).jsonObject

        fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to el(v) })
        fun el(v: Any?): JsonElement = when (v) {
            null -> JsonNull
            is JsonElement -> v
            is String -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to el(x) })
            is List<*> -> JsonArray(v.map { el(it) })
            else -> error("$v")
        }
        fun chunk(delta: Map<String, Any?>, finish: String? = null, extra: Map<String, Any?> = emptyMap()): JsonObject =
            obj("id" to "chatcmpl-v3t", "object" to "chat.completion.chunk",
                "choices" to listOf(mapOf("index" to 0, "delta" to delta, "finish_reason" to finish) + extra))
        fun sse(chunks: List<JsonObject>, done: Boolean = true, after: String = ""): String =
            chunks.joinToString("") { "data: $it\n\n" } + (if (done) "data: [DONE]\n\n" else "") + after
        internal fun stream(body: String) = Answer(200, "text/event-stream", body)
    }

    private fun Rig.header(name: String) = requests.first().first.header(name)

    // MARK: - The wire

    @Test fun aSealedRequestGoesOutAsV3WithEveryHeader() {
        val rig = Rig()
        rig.answer = stream(sse(listOf(chunk(mapOf("content" to rig.seal("hi")), "stop"))))
        rig.run()
        assertEquals("3", rig.header("X-Encryption-Version"))
        assertEquals("true", rig.header("X-Encrypt-All-Fields"))
        assertEquals("true", rig.header("X-No-Aliasing"))
        assertEquals("ed25519", rig.header("X-Signing-Algo"))
        assertEquals(rig.peer.clientPubKeyHex, rig.header("X-Client-Pub-Key"))
        assertEquals(rig.peer.modelPubKeyHex, rig.header("X-Model-Pub-Key"))
    }

    /** The content on the wire opens only under the v3 AAD for `messages[].content` and this request's reply key. */
    @Test fun theWiresContentIsBoundToItsLabelAndReplyKey() {
        val rig = Rig()
        rig.answer = Answer(503, "application/json", "")
        runCatching {
            runBlocking { rig.transport.runTurn(listOf(mapOf("role" to "user", "content" to "the secret prompt")), false, emptyList()) {} }
        }
        val hex = Json.parseToJsonElement(rig.requests.first().second).jsonObject["messages"]!!.jsonArray.first().jsonObject["content"]!!.jsonPrimitive.content
        val wire = hex.hexToBytes()
        val opened = E2EEEnvelope.open(wire, rig.model.x25519Priv, rig.peer.requestAAD.field(E2EEFieldLabel.MESSAGES_CONTENT))
        assertEquals("the secret prompt", String(opened))
        assertTrue("the v2 open", runCatching { E2EEEnvelope.open(wire, rig.model.x25519Priv) }.isFailure)
        assertTrue("another label", runCatching { E2EEEnvelope.open(wire, rig.model.x25519Priv, rig.peer.requestAAD.field(E2EEFieldLabel.MESSAGES_NAME)) }.isFailure)
    }

    // MARK: - No downgrade

    /**
     * near.ai defines no "v3 unsupported" answer (teemoon-ios docs/E2EE_V3.md (iOS, not yet public) "Downgrade rule"). Every answer in the kit, the pre-v3
     * proxy's 400 included: exactly one request leaves, as v3, and the turn fails. Nothing is re-sent.
     */
    @Test fun noAnswerEverSendsTheRequestAgain() {
        val answers = kit["downgrade"]!!.jsonObject["answers"]!!.jsonArray.map { it.jsonObject }
        assertEquals(8, answers.size)
        for (a in answers) {
            val rig = Rig()
            val status = a["status"]!!.jsonPrimitive.content.toInt()
            rig.answer = Answer(status, "application/json", a["body"]!!.jsonPrimitive.content)
            assertTrue("$status", runCatching { rig.run() }.exceptionOrNull() is LlmError)
            assertEquals("$status ${a["body"]}: re-sent", 1, rig.requests.size)
            for ((request, _) in rig.requests) {
                assertEquals("$status", "3", request.header("X-Encryption-Version"))
                assertEquals("$status: sealed", "true", request.header("X-Encrypt-All-Fields"))
            }
        }
    }

    /** A timeout and a dropped connection fail the turn; neither re-sends. */
    @Test fun aTransportErrorNeverSendsTheRequestAgain() {
        for (error in listOf(SocketTimeoutException("timeout"), IOException("connection lost"), javax.net.ssl.SSLHandshakeException("tls"))) {
            val rig = Rig()
            rig.failure = error
            assertTrue("$error", runCatching { rig.run() }.isFailure)
            assertEquals("$error: re-sent", 1, rig.requests.size)
            assertEquals("3", rig.header("X-Encryption-Version"))
        }
    }

    /** A reply that does not open fails the turn: never shown, never re-sent. */
    @Test fun anUndecryptableReplyNeverSendsTheRequestAgain() {
        val rig = Rig()
        rig.answer = stream(sse(listOf(chunk(mapOf("content" to "68656c6c6f"), "stop"))))
        assertTrue(runCatching { rig.run() }.exceptionOrNull() is LlmError)
        assertEquals(1, rig.requests.size)
    }

    // MARK: - Strict replies

    @Test fun aStreamedReplyOpensEveryProtectedField() {
        val rig = Rig()
        rig.answer = stream(sse(listOf(
            chunk(mapOf("role" to "assistant", "content" to "")),
            chunk(mapOf("reasoning_content" to rig.seal("thinking"))),
            chunk(mapOf("content" to rig.seal("Hel")), extra = mapOf("logprobs" to mapOf("content" to listOf(mapOf("token" to rig.seal("Hel"), "bytes" to rig.seal("[72,101,108]")))))),
            chunk(mapOf("content" to rig.seal("lo"))),
            chunk(mapOf("nearai_tool_result" to mapOf("tool_call_id" to "c", "output" to rig.seal("tool output")))),
            chunk(emptyMap(), "stop"),
        )))
        val out = rig.run(tools = true)
        assertEquals("Hello", out.content)
        assertEquals("thinking", out.reasoning)
    }

    @Test fun partialToolCallDeltasOpenPerFragment() {
        val rig = Rig()
        rig.answer = stream(sse(listOf(
            chunk(mapOf("tool_calls" to listOf(mapOf("index" to 0, "id" to "call_1", "type" to "function", "function" to mapOf("name" to rig.seal("web_search"), "arguments" to ""))))),
            chunk(mapOf("tool_calls" to listOf(mapOf("index" to 0, "function" to mapOf("arguments" to rig.seal("{\"query\":")))))),
            chunk(mapOf("tool_calls" to listOf(mapOf("index" to 0, "function" to mapOf("arguments" to rig.seal("\"x\"}")))))),
            chunk(emptyMap(), "tool_calls"),
        )))
        val out = rig.run(tools = true)
        assertEquals("web_search", out.toolCalls[0]?.name)
        assertEquals("{\"query\":\"x\"}", out.toolCalls[0]?.arguments)
    }

    /** v3 strictness: fields the parser never shows still have to open. A v2 client let each of these through. */
    @Test fun aStreamedReplyWithAnyUnopenableProtectedFieldFails() {
        val cases: List<Pair<String, (Rig) -> JsonObject>> = listOf(
            "tool result output in the clear" to { _ -> chunk(mapOf("nearai_tool_result" to mapOf("output" to "tool output"))) },
            "logprob token in the clear" to { r -> chunk(mapOf("content" to r.seal("a")), extra = mapOf("logprobs" to mapOf("content" to listOf(mapOf("token" to "a"))))) },
            "logprob bytes in the clear" to { r -> chunk(mapOf("content" to r.seal("a")), extra = mapOf("logprobs" to mapOf("content" to listOf(mapOf("token" to r.seal("a"), "bytes" to listOf(97)))))) },
            "refusal in the clear" to { _ -> chunk(mapOf("refusal" to "no")) },
            "audio data in the clear" to { _ -> chunk(mapOf("audio" to mapOf("data" to "UklGRg=="))) },
            "delta is a string" to { _ -> obj("id" to "x", "choices" to listOf(mapOf("index" to 0, "delta" to "oops"))) },
            "tool_calls is an object" to { _ -> chunk(mapOf("tool_calls" to mapOf("0" to mapOf("function" to mapOf("name" to "x"))))) },
            "tool-call argument fragment in the clear" to { _ -> chunk(mapOf("tool_calls" to listOf(mapOf("index" to 0, "function" to mapOf("arguments" to "{\"q\":1}"))))) },
        )
        for ((name, make) in cases) {
            val rig = Rig()
            rig.answer = stream(sse(listOf(make(rig), chunk(emptyMap(), "stop"))))
            val t = runCatching { rig.run(tools = true) }.exceptionOrNull()
            assertTrue("$name: $t", t is LlmError)
        }
    }

    @Test fun aJSONReplyWithAnUnopenableProtectedFieldFails() {
        val rig = Rig()
        val message = mapOf("role" to "assistant", "content" to rig.seal("fine"))
        rig.answer = Answer(200, "application/json", obj("id" to "chatcmpl-j", "choices" to listOf(mapOf("index" to 0, "finish_reason" to "stop", "message" to message,
            "logprobs" to mapOf("content" to listOf(mapOf("token" to "fine")))))).toString())
        assertTrue(runCatching { rig.run() }.exceptionOrNull() is LlmError)
    }

    @Test fun aJSONReplyOpens() {
        val rig = Rig()
        val message = mapOf("role" to "assistant", "content" to rig.seal("fine"), "reasoning_content" to rig.seal("why"), "refusal" to null)
        rig.answer = Answer(200, "application/json", obj("id" to "chatcmpl-j", "choices" to listOf(mapOf("index" to 0, "finish_reason" to "stop", "message" to message)),
            "usage" to mapOf("completion_tokens" to 3)).toString())
        val out = rig.run()
        assertEquals("fine", out.content)
        assertEquals("why", out.reasoning)
    }

    /** inference-sdk #169 (58152a4): the stream ends at the [DONE] event; what follows is neither opened nor parsed. */
    @Test fun nothingAfterDoneIsOpened() {
        val rig = Rig()
        rig.answer = stream(sse(listOf(chunk(mapOf("content" to rig.seal("done")))),
            after = "data: {not json\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"zz\"}}]}\n\n"))
        assertEquals("done", rig.run().content)
        // the same, with the post-[DONE] garbage on the line right after it (no blank line between)
        val rig2 = Rig()
        rig2.answer = stream("data: ${chunk(mapOf("content" to rig2.seal("done")))}\n\ndata: [DONE]\ndata: {not json\n\n")
        assertEquals("done", rig2.run().content)
    }

    /** #169: EOF without [DONE] is not an E2EE failure; the last record without its blank line is still opened. */
    @Test fun aStreamThatEndsAtEOFStillOpensItsLastRecord() {
        val rig = Rig()
        val first = chunk(mapOf("content" to rig.seal("a")))
        rig.answer = stream("data: $first\n\ndata: ${chunk(mapOf("content" to rig.seal("b")), "stop")}")
        assertEquals("ab", rig.run().content)
        val rig2 = Rig()
        rig2.answer = stream("data: $first\n\ndata: ${chunk(mapOf("content" to "6869"), "stop")}")
        assertTrue("the unterminated last record is opened, so it can fail", runCatching { rig2.run() }.exceptionOrNull() is LlmError)
    }

    // MARK: - The version and the allow-list

    @Test fun theTurnReportCarriesTheVersionThatWentOut() {
        val rig = Rig()
        rig.answer = stream(sse(listOf(chunk(mapOf("content" to rig.seal("hi")), "stop"))))
        val out = rig.run()
        assertTrue(out.report.isE2eeActive)
        assertEquals("3", E2EEVersionCopy.version(out.report.requestHeaders))
        assertEquals("3", E2EEVersionCopy.version(mapOf("x-encryption-version" to "3")))
        assertNull(E2EEVersionCopy.version(emptyMap()))
        assertNull(E2EEVersionCopy.version(null))
    }

    /**
     * Every top-level key a sealed body may carry is either visible by design or a container whose protected fields the v3 table
     * names; the protected roots it refuses (`function_call`, an object `tool_choice`) stay refused.
     */
    @Test fun theAllowListIsConsistentWithV3sFieldSet() {
        assertEquals(setOf("messages", "tools", "model", "stream", "stream_options", "reasoning_effort", "max_tokens"), OpenAiTransport.SEALED_REQUEST_KEYS)
        val roots = E2EEFieldLabel.entries.map { e -> e.label.takeWhile { it != '[' && it != '.' } }.toSet()
        assertEquals(setOf("messages", "tools", "tool_choice", "function_call"), roots)
        assertFalse("function_call" in OpenAiTransport.SEALED_REQUEST_KEYS)
        fun sealable(json: String) = OpenAiTransport.isSealable(Json.parseToJsonElement(json))
        assertFalse(sealable("""{"model":"m","messages":[],"function_call":{"name":"f"}}"""))
        assertFalse(sealable("""{"model":"m","messages":[],"tool_choice":{"type":"function","function":{"name":"f"}}}"""))
        assertTrue(sealable("""{"model":"m","messages":[],"tool_choice":"auto"}"""))
    }
}
