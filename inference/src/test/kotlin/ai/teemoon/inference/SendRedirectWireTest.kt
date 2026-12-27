// protects: a send never follows a redirect to another scheme, host or port, whatever header its key rides in (the maintainer's
// call, 2026-12-22; iOS port pending (1.2.2)). A 307 or 308 re-posted the whole conversation to the other host with the key
// removed, and a 301 to 303 became a GET whose reply was shown as the answer. Same-origin redirects stay. Real sockets on
// loopback: the redirect is OkHttp's, so nothing short of the wire shows what left.
package ai.teemoon.inference

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SendRedirectWireTest {
    private val key = "redirect-key-0123456789"

    private class Asked(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    /** A server that answers chat completions, or sends [redirect] (status, Location) for a request [redirects] picks. */
    private inner class Server(val redirect: Pair<Int, String>? = null, val redirects: (Asked) -> Boolean = { true }, val reply: String = CHAT_REPLY) {
        val asked = CopyOnWriteArrayList<Asked>()
        private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> answer(x) }; start() }
        val port get() = http.address.port
        val base get() = "http://127.0.0.1:$port"
        init { servers += this }
        fun stop() = http.stop(0)

        private fun answer(x: HttpExchange) {
            val a = Asked(x.requestMethod, x.requestURI.path, x.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }, String(x.requestBody.readBytes()))
            asked += a
            if (redirect != null && redirects(a)) { x.responseHeaders.add("Location", redirect.second); x.sendResponseHeaders(redirect.first, -1) }
            else {
                val b = (if (a.body.contains("\"role\":\"tool\"")) CHAT_REPLY else reply).toByteArray()
                x.responseHeaders.add("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b)
            }
            x.close()
        }
    }

    private val servers = ArrayList<Server>()
    @After fun down() = servers.forEach { it.stop() }

    private fun transport(base: String, apiKey: String?, header: String?) =
        OpenAiTransport("$base/v1/chat/completions", "some-model", apiKey = apiKey, authHeaderName = header)

    private fun turn(t: OpenAiTransport) = runBlocking { t.runTurn(listOf(mapOf("role" to "user", "content" to "the whole conversation")), includeTools = false, tools = emptyList()) {} }

    /** Bearer, a header of the place's own, and no key at all. */
    private val keys = listOf<Pair<String?, String?>>(key to null, key to "X-Custom-Key", null to null)

    @Test fun aRedirectToAnotherPortIsNeverFollowedWhateverTheStatusOrTheKeyHeader() {
        for (status in listOf(301, 302, 303, 307, 308)) for ((apiKey, header) in keys) {
            val other = Server()
            val first = Server(redirect = status to "${other.base}/v1/chat/completions")
            val what = "$status key=${apiKey != null} header=$header"
            try { turn(transport(first.base, apiKey, header)); fail("$what: a redirect's answer is never the reply") }
            catch (e: LlmError) { assertEquals(what, status, e.httpStatus) }
            assertEquals("$what: nothing reaches the other server", emptyList<String>(), other.asked.map { it.method + " " + it.path })
            assertEquals("$what: asked once", 1, first.asked.size)
        }
    }

    @Test fun aRedirectToAnotherHostOrAnotherSchemeIsNeverFollowed() {
        // "localhost" is another host than 127.0.0.1 for this rule, and https another scheme: the other server's port is never asked
        for (to in listOf<(Server) -> String>({ "http://localhost:${it.port}/v1/chat/completions" }, { "https://127.0.0.1:${it.port}/v1/chat/completions" })) {
            val other = Server()
            val first = Server(redirect = 307 to to(other))
            try { turn(transport(first.base, key, null)); fail("followed ${to(other)}") } catch (e: LlmError) { assertEquals(to(other), 307, e.httpStatus) }
            assertEquals(to(other), 0, other.asked.size); assertEquals(1, first.asked.size)
        }
    }

    @Test fun aRedirectWithinTheSameSchemeHostAndPortIsStillFollowed() {
        for ((apiKey, header) in keys) {
            lateinit var server: Server
            server = Server(redirect = 307 to "/moved/v1/chat/completions", redirects = { !it.path.startsWith("/moved") })
            assertEquals("Hello", turn(transport(server.base, apiKey, header)).content)
            assertEquals(listOf("POST /v1/chat/completions", "POST /moved/v1/chat/completions"), server.asked.map { it.method + " " + it.path })
            assertTrue("the body went again, to the same server", server.asked.last().body.contains("the whole conversation"))
        }
    }

    /** A same-origin hop cannot launder a second one: the origin is the call's, not the hop's. */
    @Test fun aSecondHopThatLeavesIsRefusedToo() {
        val other = Server()
        var hops = 0
        val chain = object {
            val asked = CopyOnWriteArrayList<String>()
            val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/") { x ->
                    x.requestBody.readBytes(); asked += x.requestURI.path
                    x.responseHeaders.add("Location", if (hops++ == 0) "/again/v1/chat/completions" else "${other.base}/v1/chat/completions")
                    x.sendResponseHeaders(307, -1); x.close()
                }; start()
            }
        }
        try {
            try { turn(transport("http://127.0.0.1:${chain.http.address.port}", key, null)); fail("followed") } catch (e: LlmError) { assertEquals(307, e.httpStatus) }
            assertEquals(listOf("/v1/chat/completions", "/again/v1/chat/completions"), chain.asked.toList())
            assertEquals(0, other.asked.size)
        } finally { chain.http.stop(0) }
    }

    /** The request after a tool round is a send like the first: its redirect is refused, and the tool's result goes nowhere else. */
    @Test fun aToolRoundsFollowUpRequestIsNotRedirectedEither() {
        val other = Server()
        val server = Server(redirect = 308 to "${other.base}/v1/chat/completions", redirects = { it.body.contains("\"role\":\"tool\"") }, reply = TOOL_CALL_REPLY)
        val tool = object : Tool {
            override val name = "lookup"; override val description = "looks up"
            override val parametersSchema = """{"type":"object","properties":{"q":{"type":"string"}},"required":["q"]}"""
            override suspend fun execute(argumentsJson: String) = "the tool's result"
        }
        val engine = GenerationEngine(transport(server.base, key, null), tools = listOf(tool), events = object : StreamCallbacks { override fun onText(text: String) {} })
        try { runBlocking { engine.run(emptyList(), "ask the tool") }; fail("the redirect's answer is not the reply") } catch (e: LlmError) { assertEquals(308, e.httpStatus) }
        assertEquals("the first request and its follow-up, both to the turn's own server", 2, server.asked.size)
        assertTrue(server.asked.last().body.contains("the tool's result"))
        assertEquals(0, other.asked.size)
    }

    private companion object {
        const val CHAT_REPLY = "data: {\"id\":\"c\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hello\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        const val TOOL_CALL_REPLY = "data: {\"id\":\"c\",\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\"," +
            "\"function\":{\"name\":\"lookup\",\"arguments\":\"{\\\"q\\\":\\\"x\\\"}\"}}]},\"finish_reason\":null}]}\n\n" +
            "data: {\"id\":\"c\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n"
    }
}
