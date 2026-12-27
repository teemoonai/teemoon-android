// protects: a stored text that is not one key goes into no request, whoever builds it: an earlier version saved two keys on one line for one provider, and
// every message took both there (2026-12-27). It counts as that provider's rejected key, before anything leaves.
package ai.teemoon.inference

import ai.teemoon.providers.CredentialHeaders
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.TeemoonHttp
import ai.teemoon.providers.UnsendableKey
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnsendableKeyTest {
    private val two = "sk-or-v1-0a1b2c3d4e5f60718293 xai-TESTxTESTxTEST0123456789"
    private val bad = listOf(two, two.replace(' ', '\n'), two.replace(' ', '\t'), two.replace(' ', '\u0000'), "ключ")

    /** Counts connections: a request that left opened one. */
    private fun server(use: suspend (port: Int) -> Unit): Int {
        var met = 0; val s = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) { while (true) { try { s.accept().close() } catch (_: Exception) { break }; met++ } }
        try { runBlocking { use(s.localPort) } } finally { Thread.sleep(50); s.close() }
        return met
    }

    @Test fun aSendIsRefusedAsARejectedKeyWithNothingSent() {
        val met = server { port -> for (key in bad) for (path in listOf("chat/completions", "messages")) for (header in listOf(null, "X-Own")) {
            val e = runCatching { OpenAiTransport("http://127.0.0.1:$port/v1/$path", "m", apiKey = key, authHeaderName = header, providerName = "nvidia")
                .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) {} }.exceptionOrNull()
            assertTrue("$e", e is LlmError && e.httpStatus == 401 && e.source == LlmError.Source.Provider("nvidia")); assertFalse("the key is in the error", "$e ${(e as LlmError).requestHeaders}".contains("sk-or")) } }
        assertEquals("connections opened", 0, met)
    }

    @Test fun noOtherRequestCarriesItEither() {
        val met = server { port -> for (key in bad) {
            assertEquals(EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED), EndpointModelCatalog.probe("http://127.0.0.1:$port/v1", apiKey = key))
            assertEquals(BraveWebSearchTool.KeyCheck.REJECTED, BraveWebSearchTool.checkKey(key) { _, _, _ -> error("asked") }.kind)
            val e = runCatching { BraveWebSearchTool(key, fetch = { _, _, _ -> error("asked") }).call("q") }.exceptionOrNull(); assertTrue("$e", (e as? LlmError)?.isKeyRejection == true) }
            // whatever builds a request by hand, under any name a key rides in
            CredentialHeaders.register("X-Own")
            for ((name, value) in listOf("Authorization" to "Bearer $two", "x-api-key" to two, "X-Own" to two)) assertTrue(name, runCatching {
                TeemoonHttp.client().newCall(Request.Builder().url("http://127.0.0.1:$port/").header(name, value).build()).execute() }.exceptionOrNull() is UnsendableKey) }
        assertEquals("connections opened", 0, met)
    }
}
