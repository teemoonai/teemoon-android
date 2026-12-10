// ports: teemoonTests/GatewayPinTests.swift (iOS v1.2.0; aRequestWithNoTEEContextUsesTheChatSession,
//        aRefusedPinBecomesTheNothingWasSentError) — the transport's half, over OkHttp
package ai.teemoon.inference

import ai.teemoon.confidential.E2EEVersionMemory
import ai.teemoon.confidential.GatewayPin
import ai.teemoon.confidential.GatewayPinRefused
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.OkHttpClient
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class GatewayPinTransportTest {
    private val url = "https://cloud-api.near.ai/v1/chat/completions"
    private val msgs = listOf<Map<String, Any>>(mapOf("role" to "user", "content" to "hi"))

    /** The Fireworks request path is unchanged: no TEE context, no pin, the plain chat client. */
    @Test fun aRequestWithNoTeeContextIsNotPinned() {
        assertNull(OpenAiTransport(url, "m", "k").gatewayPin)
    }

    @Test fun aSealedRequestRidesThePinnedClient() {
        val pin = GatewayPin.session("ab".repeat(32))
        val sent = OpenAiTransport(url, "m", "k", gatewayPin = pin).sendClient
        assertSame(pin.pool, sent.connectionPool)
        assertTrue(sent.networkInterceptors.contains(pin.guard))
        assertTrue("the pin is about one host", !sent.followRedirects)
        assertTrue("a retry would knock on a refused door again", !sent.retryOnConnectionFailure)
        // one pool per pin for the app's life; the same base gets the same pinned client
        val base = OpenAiTransport.chatClient()
        assertSame(pin.clientOver(base), pin.clientOver(base))
        assertSame(pin.pool, pin.clientOver(OpenAiTransport.chatClient()).connectionPool)
    }

    private fun answering(status: Int, body: String, seen: MutableList<okhttp3.Request>) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        seen += chain.request()
        okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(status).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun sealedContext(): ai.teemoon.confidential.TeeContext {
        val kp = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val edPub = kp.public.encoded.takeLast(32).toByteArray()
        val record = ai.teemoon.confidential.AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null,
            gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = edPub,
            quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = java.time.Instant.now(), providerID = "p")
        return ai.teemoon.confidential.TeeContext("https://cloud-api.near.ai/v1", "z-ai/glm-5.3-flash", "k", record, null, ai.teemoon.confidential.E2EEPeer(edPub))
    }

    /** A turn with a pin sends on the pinned client whatever base client it was built over (a test's included): never the plain one. */
    @Test fun aPinnedTurnNeverSendsOnThePlainClient() {
        val pin = GatewayPin.session("a1".repeat(32))
        val seen = mutableListOf<okhttp3.Request>()
        val t = OpenAiTransport(url, "m", "k", client = answering(503, "{}", seen), gatewayPin = pin)
        assertTrue(t.sendClient.networkInterceptors.contains(pin.guard))
        val before = pin.requestsOnPin
        runCatching { runBlocking { t.runTurn(msgs, false, emptyList(), {}) } }
        assertEquals(1, seen.size)
        assertEquals("the chat request was handed to the pinned client", before + 1, pin.requestsOnPin)
    }

    /** /signature/{id} carries the API key to the gateway: it rides the same pin as the chat (1.2.0). */
    @Test fun theSignatureFetchRidesThePinnedClient() {
        val pin = GatewayPin.session("a2".repeat(32))
        val seen = mutableListOf<okhttp3.Request>()
        val ctx = sealedContext()
        val t = OpenAiTransport(url, "z-ai/glm-5.3-flash", "k", client = answering(200, "{}", seen), teeContext = ctx, gatewayPin = pin)
        val before = pin.requestsOnPin
        runBlocking { t.fetchSignature(ctx, "chatcmpl-1", "ecdsa") }
        assertEquals(1, seen.size)
        assertTrue(seen[0].url.encodedPath.endsWith("/signature/chatcmpl-1"))
        assertEquals("the signature fetch was handed to the pinned client", before + 1, pin.requestsOnPin)
    }

    /**
     * 1.2.0 (iOS): a /signature fetch the pin refuses reads as an unverified signature: one attempt (no retry, no
     * other algorithm), and nothing marks the record for refetch (only a refused CHAT request does, through finishTurn).
     */
    @Test fun aRefusedSignatureFetchIsUnverifiedAndNotRetried() {
        val pin = GatewayPin.session("a5".repeat(32))
        val ctx = sealedContext()
        var asked = 0
        val refusing = OkHttpClient.Builder().addInterceptor(Interceptor { asked++; pin.noteRefusal(); throw GatewayPinRefused() }).build()
        val t = OpenAiTransport(url, "z-ai/glm-5.3-flash", "k", client = refusing, teeContext = ctx, gatewayPin = pin)
        val v = runBlocking { ai.teemoon.confidential.TEESignatureVerifier.verify("chatcmpl-2", ctx.attestation,
            ai.teemoon.confidential.SignedExchange(listOf("{}".toByteArray()), "data: [DONE]"),
            fetchSignature = { id, algo -> t.fetchSignature(ctx, id, algo) }, sleepMs = {}) }
        assertEquals("one attempt", 1, asked)
        val reason = (v as? ai.teemoon.confidential.ResponseVerification.Unverified)?.reason
        assertTrue("unverified, fetch failed: $v", reason is ai.teemoon.confidential.ResponseVerification.UnverifiedReason.FetchFailed &&
            reason.error is GatewayPinRefused)
    }

    /**
     * Gap 6: the one resend a turn may make (the effort refusal's, which on a sealed turn is a fresh v3 seal; formal E2EEVersion
     * AtMostOneResend) rides the pinned client too, and goes out sealed v3 again.
     */
    @Test fun theEffortResendRidesThePinnedClientSealed() {
        ReasoningEffort.forgetRefusals()
        val pin = GatewayPin.session("a3".repeat(32))
        val p = ai.teemoon.providers.Provider(id = "pin-resend", name = "near.ai", endpoint = url, model = "z-ai/glm-5.3-flash", requiresAPIKey = true)
        val effort = ReasoningEffort.For(ReasoningEffort.THINK_HARDER, p)
        assertTrue("precondition: the effort field reaches the body", effort.bodyFields()?.containsKey("reasoning_effort") == true)
        val seen = mutableListOf<okhttp3.Request>()
        val refusedOnce = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            seen += chain.request()
            val (code, body) = if (seen.size == 1) 400 to "{\"error\":\"Invalid reasoning effort.\"}" else 503 to "{}"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }).build()
        val ctx = sealedContext()
        val t = OpenAiTransport(url, "z-ai/glm-5.3-flash", "k", client = refusedOnce, teeContext = ctx, gatewayPin = pin, effort = effort, e2eeVersions = E2EEVersionMemory.v3Only())
        val before = pin.requestsOnPin
        try {
            runCatching { runBlocking { t.runTurn(msgs, false, emptyList(), {}) } }
            assertEquals("the refused request and its one resend", 2, seen.size)
            assertEquals("both were handed to the pinned client", before + 2, pin.requestsOnPin)
            for (r in seen) assertEquals("sealed v3 both times", "3", r.header("X-Encryption-Version"))
        } finally { ReasoningEffort.forgetRefusals() }
    }

    /**
     * Audit of d066d2f6 (LOW): this suite was pinned to v3. A sealed near.ai send goes out as v4 by default (the transport's own
     * version memory, no test seam): it rides the pinned client, once, sealed v4, and nothing of the prompt is in the clear.
     */
    @Test fun aV4SealedSendRidesThePinnedClient() {
        val pin = GatewayPin.session("a6".repeat(32))
        val seen = mutableListOf<okhttp3.Request>()
        val bodies = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            seen += chain.request(); bodies += okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(503).message("x")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }).build()
        val t = OpenAiTransport(url, "z-ai/glm-5.3-flash", "k", client = client, teeContext = sealedContext(), gatewayPin = pin)
        assertTrue(t.sendClient.networkInterceptors.contains(pin.guard))
        val before = pin.requestsOnPin
        runCatching { runBlocking { t.runTurn(listOf(mapOf("role" to "user", "content" to "the secret prompt")), false, emptyList(), {}) } }
        assertEquals("one request, no resend", 1, seen.size)
        assertEquals("handed to the pinned client", before + 1, pin.requestsOnPin)
        assertEquals("sealed v4", ai.teemoon.confidential.E2EEV4.VERSION, seen[0].header("X-Encryption-Version"))
        assertTrue("a v4 envelope", bodies[0].contains("\"encrypted_request\""))
        assertTrue("nothing of the prompt in the clear", !bodies[0].contains("the secret prompt"))
    }

    /** The effort refusal's one resend on a v4 turn: both requests ride the pinned client, both sealed v4 (never v3). */
    @Test fun theEffortResendOfAV4TurnRidesThePinnedClientSealedV4() {
        ReasoningEffort.forgetRefusals()
        val pin = GatewayPin.session("a7".repeat(32))
        val p = ai.teemoon.providers.Provider(id = "pin-resend-v4", name = "near.ai", endpoint = url, model = "z-ai/glm-5.3-flash", requiresAPIKey = true)
        val effort = ReasoningEffort.For(ReasoningEffort.THINK_HARDER, p)
        assertTrue("precondition: the effort field reaches the body", effort.bodyFields()?.containsKey("reasoning_effort") == true)
        val seen = mutableListOf<okhttp3.Request>()
        val refusedOnce = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            seen += chain.request()
            val (code, body) = if (seen.size == 1) 400 to "{\"error\":\"Invalid reasoning effort.\"}" else 503 to "{}"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }).build()
        val t = OpenAiTransport(url, "z-ai/glm-5.3-flash", "k", client = refusedOnce, teeContext = sealedContext(), gatewayPin = pin, effort = effort)
        val before = pin.requestsOnPin
        try {
            runCatching { runBlocking { t.runTurn(msgs, false, emptyList(), {}) } }
            assertEquals("the refused request and its one resend", 2, seen.size)
            assertEquals("both were handed to the pinned client", before + 2, pin.requestsOnPin)
            for (r in seen) assertEquals("sealed v4 both times", ai.teemoon.confidential.E2EEV4.VERSION, r.header("X-Encryption-Version"))
        } finally { ReasoningEffort.forgetRefusals() }
    }

    /**
     * B1 arms the model as the sealed request is handed to the network (it only adds a later ask), so it stays FIRST: the
     * model is armed before the pin's refusal, and the refusal still sends nothing and reads "nothing was sent".
     */
    @Test fun aRefusedSealedSendIsArmedFirstAndSendsNothing() {
        val pin = GatewayPin.session("a4".repeat(32))
        val sealed = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        val ctx = sealedContext().also { it.sealedModels = sealed }
        var armedWhenRefused: Set<String>? = null
        val refusing = OkHttpClient.Builder().addInterceptor(Interceptor { armedWhenRefused = sealed.ids; pin.noteRefusal(); throw GatewayPinRefused() }).build()
        val t = OpenAiTransport(url, "z-ai/glm-5.3-flash", "k", client = refusing, teeContext = ctx, gatewayPin = pin)
        try { runBlocking { t.runTurn(msgs, false, emptyList(), {}) }; fail() } catch (e: LlmError) {
            assertTrue(e.underlyingError is GatewayPinRefused)
        }
        assertEquals("armed before the refusal", setOf("z-ai/glm-5.3-flash"), armedWhenRefused)
    }

    /**
     * Audit INFO (8b41d7c8): a refusal is the exception the guard threw, never a counter snapshot. Another call on the same
     * pin is refused while THIS request, already sent and answering, fails mid-stream with a plain IOException: that is an
     * ordinary transport failure of a request that went out, never "nothing was sent".
     */
    @Test fun anotherCallsRefusalNeverBooksThisMidStreamFailureAsNothingSent() {
        val pin = GatewayPin.session("c7".repeat(32))
        val failingMidStream = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val src = object : okio.Source {
                var sent = false
                override fun read(sink: okio.Buffer, byteCount: Long): Long {
                    if (sent) { pin.noteRefusal(); throw IOException("stream reset") }   // another call's refusal lands while this one streams
                    sent = true
                    return sink.writeUtf8("data: {\"id\":\"c\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"he\"}}]}\n\n").size
                }
                override fun timeout() = okio.Timeout.NONE
                override fun close() {}
            }
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("ok")
                .body(object : okhttp3.ResponseBody() {
                    override fun contentType() = "text/event-stream".toMediaType()
                    override fun contentLength() = -1L
                    override fun source() = src.buffer()
                }).build()
        }).build()
        val t = OpenAiTransport(url, "m", "k", client = failingMidStream, gatewayPin = pin)
        val before = pin.refusals
        val thrown = runCatching { runBlocking { t.runTurn(msgs, false, emptyList(), {}) } }.exceptionOrNull()
        assertTrue("precondition: the counter moved during the request", pin.refusals > before)
        assertTrue("a mid-stream failure of a sent request must not read as a pin refusal: $thrown",
            generateSequence(thrown) { it.cause }.none { it is GatewayPinRefused || (it as? LlmError)?.underlyingError is GatewayPinRefused })
    }

    /**
     * A request that failed after its pin refused a connection IS the refusal, whatever the IOException the stack
     * reports for the abandoned handshake. The user sees "nothing was sent"; anything else passes through unchanged.
     */
    @Test fun aRefusedPinBecomesTheNothingWasSentError() {
        val pin = GatewayPin.session("cd".repeat(32))
        val refusing = OkHttpClient.Builder().addInterceptor(Interceptor { pin.noteRefusal(); throw GatewayPinRefused() }).build()
        val t = OpenAiTransport(url, "m", "k", client = refusing, gatewayPin = pin)
        try { runBlocking { t.runTurn(msgs, false, emptyList(), {}) }; fail() } catch (e: LlmError) {
            assertEquals(GatewayPinRefused.USER_MESSAGE, e.userMessage)
            assertTrue(e.underlyingError is GatewayPinRefused)
        }
        // An IOException with no refusal on the session is not the pin's, and passes through unchanged.
        val plain = OkHttpClient.Builder().addInterceptor(Interceptor { throw IOException("boom") }).build()
        try { runBlocking { OpenAiTransport(url, "m", "k", client = plain, gatewayPin = pin).runTurn(msgs, false, emptyList(), {}) }; fail() } catch (e: IOException) {
            assertEquals("boom", e.message)
        }
    }
}
