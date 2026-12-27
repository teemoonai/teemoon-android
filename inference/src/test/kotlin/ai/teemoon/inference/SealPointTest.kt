// protects: the gate is read last thing before the request, and what the request is sealed with is what the gate read (the
// maintainer's call, 2026-12-22). The gate is read on the main thread; the body is built and sealed on an IO thread after it. A
// send whose gate stopped holding in between is refused where it is sealed, before the call exists (TeeContext.refusalAtSeal);
// once a request of the turn has left, only a hard failure stops the next one.
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.SealRevoked
import ai.teemoon.confidential.TeeContext
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SealPointTest {
    private val base = "https://cloud-api.near.ai/v1"
    private var calls = 0
    private val enclave = ai.teemoon.confidential.ModelEnclave()
    private val net = ai.teemoon.confidential.StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        calls++
        val body = okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").header("Content-Type", "text/event-stream")
            .body(enclave.open(chain.request().header("X-Client-Pub-Key"), body).answer("Hello").toResponseBody("text/event-stream".toMediaType())).build()
    }).build())
    private val context = TeeContext(base, "some-model", "k", AttestationRecord.preview, null, enclave.peer())
    private val transport = OpenAiTransport("$base/chat/completions", "some-model", apiKey = "k", teeContext = context, nearWire = net.wire)
    private fun turn() = runBlocking { transport.runTurn(listOf(mapOf("role" to "user", "content" to "hi")), includeTools = false, tools = emptyList()) {} }
    private fun refused(): SealRevoked = try { turn(); fail("sent"); error("") } catch (e: LlmError) { e.underlyingError as SealRevoked }

    @Test fun aSendWhoseGateStoppedHoldingIsRefusedBeforeTheCallExists() {
        context.revokedBecause = "verification failed while preparing this message, so nothing was sent."
        val why = refused()
        assertEquals(0, calls); assertFalse("nothing left", why.afterARequest); assertFalse(context.requestLeft)
        assertEquals(context.revokedBecause, why.reason)
    }

    @Test fun onceARequestLeftOnlyAHardStopRefusesTheNext() {
        assertEquals("Hello", turn().content)
        assertTrue(context.requestLeft)
        // word that came too late for the first request says nothing about the turn that is now running
        context.revokedBecause = "verification is still running, so nothing was sent."
        assertEquals("Hello", turn().content); assertEquals(2, calls)
        context.stoppedBecause = "sending is blocked until this re-verifies."
        val why = refused()
        assertEquals(2, calls); assertTrue(why.afterARequest); assertEquals(context.stoppedBecause, why.reason)
    }
}
