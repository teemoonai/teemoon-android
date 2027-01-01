// ports: teemoonTests/GatewayPinTests.swift (iOS v1.3.2; aRequestWithNoTEEContextUsesTheChatSession, aRefusedPinBecomesTheNothingWasSentError) and
//        (iOS v1.3.2; the signature fetch). Android's connection is near.ai's shared SDK's transport (docs/SDK_ADOPTION.md, step 8): the pin
//        itself, over a real server with two keys, is confidential's NearWireTest. Here: what a turn does with it.
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.GatewayPinRefused
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.SealRevoked
import ai.teemoon.confidential.StubWire
import ai.teemoon.confidential.TeeContext
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class GatewayPinTransportTest {
    private val url = "https://cloud-api.near.ai/v1/chat/completions"
    private val model = "z-ai/glm-5.3-flash"
    private val msgs = listOf<Map<String, Any>>(mapOf("role" to "user", "content" to "the secret prompt"))
    private val pin = AttestationRecord.PREVIEW_GATEWAY_FINGERPRINT
    private val enclave = ModelEnclave()
    /** The preview record's gateway is bound: its context has a pin. */
    private fun context() = TeeContext("https://cloud-api.near.ai/v1", model, "k", AttestationRecord.preview.copy(attestedModelName = model), null, enclave.peer())

    private val seen = ArrayList<okhttp3.Request>(); private val bodies = ArrayList<String>()
    private fun net(answer: (n: Int, body: String) -> Triple<Int, String, String>) = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val body = chain.request().body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
        seen += chain.request(); bodies += body
        val (code, type, text) = answer(seen.size, body)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body(text.toResponseBody(type.toMediaType())).build()
    }).build())
    private fun refusing(onRefusal: () -> Unit = {}) = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { onRefusal(); throw GatewayPinRefused() }).build())
    private fun transport(net: StubWire, ctx: TeeContext = context(), effort: ReasoningEffort.For? = null) = OpenAiTransport(url, model, "k", teeContext = ctx, nearWire = net.wire, effort = effort)
    private fun OpenAiTransport.turn() = runBlocking { runTurn(msgs, false, emptyList(), {}) }

    /** The Fireworks request path is unchanged: no TEE context, no pin, the plain chat client. */
    @Test fun aRequestWithNoTeeContextIsNotPinned() {
        val stub = net { _, _ -> error("the near.ai connection") }
        val plain = OkHttpClient.Builder().addInterceptor(Interceptor { chain -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .body("""{"choices":[{"message":{"content":"plain"}}]}""".toResponseBody("application/json".toMediaType())).build() }).build()
        val t = OpenAiTransport("https://api.fireworks.ai/inference/v1/chat/completions", "m", "k", client = plain, nearWire = stub.wire)
        assertEquals("plain", t.turn().content); assertEquals(0, stub.pins.size)
    }

    /** A sealed message goes out once, sealed as v4, pinned to the key the record's gateway attested; so does its signature's fetch (1.2.0). */
    @Test fun theMessageAndItsSignatureFetchGoToTheAttestedKey() {
        val stub = net { n, body -> if (n == 1) Triple(200, "text/event-stream", enclave.open(seen[0].header("X-Client-Pub-Key"), body).answer("Hi")) else Triple(200, "application/json", "{}") }
        val ctx = context(); val t = transport(stub, ctx)
        assertEquals("Hi", t.turn().content)
        assertEquals("4", seen[0].header("X-Encryption-Version"))
        assertFalse("nothing of the prompt in the clear", bodies[0].contains("the secret prompt"))
        runBlocking { t.fetchSignature(ctx, "chatcmpl-1", "ecdsa") }
        assertTrue(seen[1].url.encodedPath.endsWith("/signature/chatcmpl-1")); assertEquals("Bearer k", seen[1].header("Authorization"))
        assertEquals(listOf<String?>(pin, pin), stub.pins)
    }

    /**
     * 1.2.0 (iOS): a /signature fetch the pin refuses reads as an unverified signature: one attempt (no retry, no
     * other algorithm), and nothing marks the record for refetch (only a refused CHAT request does, through finishTurn).
     */
    @Test fun aRefusedSignatureFetchIsUnverifiedAndNotRetried() {
        var asked = 0; val ctx = context(); val t = transport(refusing { asked++ }, ctx)
        val v = runBlocking { ai.teemoon.confidential.TEESignatureVerifier.verify("chatcmpl-2", ctx.attestation,
            ai.teemoon.confidential.SignedExchange(listOf("{}".toByteArray()), "data: [DONE]"),
            fetchSignature = { id, algo -> t.fetchSignature(ctx, id, algo) }, sleepMs = {}) }
        assertEquals("one attempt", 1, asked)
        val reason = (v as? ai.teemoon.confidential.ResponseVerification.Unverified)?.reason
        assertTrue("unverified, fetch failed: $v", reason is ai.teemoon.confidential.ResponseVerification.UnverifiedReason.FetchFailed && reason.error is GatewayPinRefused)
    }

    /** The one resend a turn may make (the effort refusal's, a fresh v4 seal; formal E2EEVersion AtMostOneResend) is pinned and sealed too. */
    @Test fun theEffortResendIsPinnedAndSealed() {
        ReasoningEffort.forgetRefusals()
        val p = ai.teemoon.providers.Provider(id = "pin-resend", name = "near.ai", endpoint = url, model = model, requiresAPIKey = true)
        val effort = ReasoningEffort.For(ReasoningEffort.THINK_HARDER, p)
        assertTrue("precondition: the effort field reaches the body", effort.bodyFields()?.containsKey("reasoning_effort") == true)
        val stub = net { n, _ -> if (n == 1) Triple(400, "application/json", "{\"error\":\"Invalid reasoning effort.\"}") else Triple(503, "application/json", "{}") }
        try {
            runCatching { transport(stub, effort = effort).turn() }
            assertEquals("the refused request and its one resend", listOf<String?>(pin, pin), stub.pins)
            for (r in seen) assertEquals("sealed both times", "4", r.header("X-Encryption-Version"))
        } finally { ReasoningEffort.forgetRefusals() }
    }

    /**
     * B1 arms the model as the sealed request is handed to the network (it only adds a later ask), so it stays FIRST: the model is armed before
     * the pin's refusal, and the refusal still sends nothing and reads "nothing was sent".
     */
    @Test fun aRefusedPinIsArmedFirstAndReadsNothingWasSent() {
        val sealed = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        var armedWhenRefused: Set<String>? = null
        val t = transport(refusing { armedWhenRefused = sealed.ids }, context().also { it.sealedModels = sealed })
        try { t.turn(); fail() } catch (e: LlmError) {
            assertEquals(GatewayPinRefused.USER_MESSAGE, e.userMessage); assertTrue(e.underlyingError is GatewayPinRefused)
        }
        assertEquals("armed before the refusal", setOf(model), armedWhenRefused)
    }

    /** A failure of a message that went out is an ordinary one, never "nothing was sent"; in the middle of its answer, the reply is cut short (2026-12-27). */
    @Test fun anyOtherFailurePassesThroughAsItIs() {
        val gone = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { throw IOException("boom") }).build())
        assertEquals("boom", runCatching { transport(gone).turn() }.exceptionOrNull()?.message)
        val cut = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val first = enclave.open(chain.request().header("X-Client-Pub-Key"), okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()).answer("he", "llo").substringBefore("\n\n") + "\n\n"
            val src = object : okio.Source {
                var sent = false
                override fun read(sink: okio.Buffer, byteCount: Long): Long { if (sent) throw IOException("stream reset"); sent = true; return sink.writeUtf8(first).size }
                override fun timeout() = okio.Timeout.NONE
                override fun close() {}
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok").body(object : okhttp3.ResponseBody() {
                override fun contentType() = "text/event-stream".toMediaType()
                override fun contentLength() = -1L
                private val body = src.buffer()
                override fun source() = body
            }).build()
        }).build())
        val partials = ArrayList<String>()
        val turn = runBlocking { transport(cut).runTurn(msgs, false, emptyList()) { partials += it } }
        assertEquals("what had opened was shown, and stays", listOf("he") to "he", partials to turn.content)
        assertTrue("as one cut short, never verified", turn.endedWithoutDone && turn.finishReason == null && turn.report.verify == null)
    }

    /** A stop that lands while the connection is made: the turn's first request says nothing was sent, a later one that one was. */
    @Test fun aStopBeforeTheFirstByteSaysWhetherAnythingWasSent() {
        val ctx = context()
        ctx.noteRequestLeaves(); ctx.stoppedBecause = "sending is blocked until this re-verifies."
        assertFalse(ctx.refusalBeforeTheFirstByte(earlier = false)!!.afterARequest)
        assertTrue(ctx.refusalBeforeTheFirstByte(earlier = true)!!.afterARequest)
        val stopped = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { throw SealRevoked("blocked", afterARequest = false) }).build())
        val e = runCatching { transport(stopped).turn() }.exceptionOrNull() as LlmError
        assertEquals("blocked", e.userMessage); assertTrue(e.underlyingError is SealRevoked)
    }

    /** A reply that stops is dead after the stream's own limit, not after the long wait for an answer's head (StreamTimeouts). */
    @Test(timeout = 20_000) fun aReplyThatStopsEndsTheTurn() {
        val stub = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { chain -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .body(object : okhttp3.ResponseBody() {
                override fun contentType() = "text/event-stream".toMediaType()
                override fun contentLength() = -1L
                private val silent = object : okio.Source {   // as a socket: silent, and closed by the call's cancellation
                    override fun read(sink: okio.Buffer, byteCount: Long): Long { while (!chain.call().isCanceled()) Thread.sleep(5); throw IOException("Canceled") }
                    override fun timeout() = okio.Timeout.NONE
                    override fun close() {}
                }.buffer()
                override fun source() = silent
            }).build() }).build())
        val t = OpenAiTransport(url, model, "k", teeContext = context(), nearWire = stub.wire, streamIdleMs = 200)
        val started = System.nanoTime()
        assertTrue(runCatching { t.turn() }.exceptionOrNull() is java.net.SocketTimeoutException)
        assertTrue(System.nanoTime() - started < 5_000_000_000L)
    }
}
