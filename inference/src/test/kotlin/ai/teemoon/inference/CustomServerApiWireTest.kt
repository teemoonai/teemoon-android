// android-first: iOS port pending (1.2.2)
//
// A custom server speaks one of two APIs and the user is never asked which (the maintainer's call, 2026-12-22). Each case goes the
// whole way over real sockets: the form's "connect", its save check, and the first message of the setup it saved, against a server on
// loopback that records every request. What must hold: the three use one API, the key travels in that API's header, a refused key is
// tried in the other header once, and no other host ever sees it.
package ai.teemoon.inference

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.ConnState
import ai.teemoon.providers.AnthropicAdapter
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ServerApi
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomServerApiWireTest {
    private val key = "server-key-0123456789"

    /** What one request carried: enough to say which API and which header. */
    private data class Asked(val path: String, val bearer: String?, val apiKey: String?, val version: String?)

    private enum class Shape { OPENAI, ANTHROPIC, BOTH }

    private inner class Server(
        val shape: Shape = Shape.OPENAI,
        /** The headers this server takes a key in; empty refuses every key. */
        val takes: Set<String> = setOf("authorization", "x-api-key"),
        val redirectTo: String? = null, val redirects: (String) -> Boolean = { true },
    ) {
        val asked = CopyOnWriteArrayList<Asked>()
        private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> answer(x) }; start() }
        val port get() = http.address.port
        /** The API requests alone: a private host is first asked, with no key, whether it is ollama or lm studio. */
        val api get() = asked.filter { !it.path.startsWith("/api/") }.filter { it.path.endsWith("/models") || it.path.endsWith("/messages") || it.path.endsWith("/chat/completions") }
        init { servers += this }
        fun stop() = http.stop(0)

        private fun answer(x: HttpExchange) {
            val h = x.requestHeaders; val path = x.requestURI.path
            asked += Asked(path, h.getFirst("Authorization")?.removePrefix("Bearer "), h.getFirst("x-api-key"), h.getFirst("anthropic-version"))
            x.requestBody.readBytes()
            val known = ("authorization" in takes && h.getFirst("Authorization") == "Bearer $key") || ("x-api-key" in takes && h.getFirst("x-api-key") == key)
            when {
                redirectTo != null && redirects(path) -> { x.responseHeaders.add("Location", redirectTo + x.requestURI); x.sendResponseHeaders(307, -1) }
                path.endsWith("/models") -> if (known) say(x, 200, list()) else say(x, 401, """{"error":{"message":"invalid key"}}""")
                path.endsWith("/messages") -> if (known) say(x, 200, MESSAGES_REPLY, "text/event-stream") else say(x, 401, "{}")
                path.endsWith("/chat/completions") -> if (known) say(x, 200, CHAT_REPLY, "text/event-stream") else say(x, 401, "{}")
                else -> say(x, 404, "")
            }
            x.close()
        }
        private fun say(x: HttpExchange, code: Int, body: String, type: String = "application/json") {
            val b = body.toByteArray(); x.responseHeaders.add("Content-Type", type); x.sendResponseHeaders(code, b.size.toLong()); x.responseBody.write(b)
        }
        private fun list() = when (shape) {
            Shape.OPENAI -> """{"object":"list","data":[{"id":"some-model","object":"model"}]}"""
            Shape.ANTHROPIC -> """{"data":[{"type":"model","id":"some-model","display_name":"Some Model"}],"has_more":false,"first_id":"some-model","last_id":"some-model"}"""
            Shape.BOTH -> """{"object":"list","data":[{"id":"some-model","object":"model","type":"model","display_name":"Some Model"}],"has_more":false}"""
        }
    }

    private val servers = ArrayList<Server>()
    @After fun down() = servers.forEach { it.stop() }

    private class Store : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }

    private fun form(address: String) = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.CLOUD_KEY)
        .apply { store = Store(); loadInitialValues(); endpointEdited(address); enterKey(key) }

    /** The first message of the one setup [f] saved, built as AppState.transportFor builds it. */
    private fun send(f: AddEditProviderModel, client: OkHttpClient? = null): String {
        val store = f.store as Store; val p = store.providers.single()
        return runBlocking { OpenAiTransport(p.chatCompletionsUrl, p.model, apiKey = store.keys.getValue(p.id), authHeaderName = p.authHeaderName, client = client)
            .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), includeTools = false, tools = emptyList()) {}.content }
    }

    private fun bearer(path: String) = Asked(path, key, null, null)
    private fun xApiKey(path: String, version: Boolean = true) = Asked(path, null, key, AnthropicAdapter.VERSION.takeIf { version })

    /** Connect, save, send; the requests each made, in order. A custom server whose list is open is also asked once at save, on the path and
     *  with the headers its sends use, so a wrong key is refused there (SaveKeyProbe.wireKeyCheck). "connect" asks that too, last: its
     *  list is returned without it. */
    private fun walk(server: Server, address: String, choose: Provider.WireFormat? = null): List<List<Asked>> = runBlocking {
        val f = form(address)
        assertEquals("nothing is asked while the address is typed", emptyList<Asked>(), server.asked)
        choose?.let(f::chooseApi)
        f.probe(userInitiated = true)
        assertEquals(ConnState.Connected, f.conn); assertEquals("some-model", f.model)
        val connect = server.api
        assertTrue(f.saveChecked())
        val check = server.api.drop(connect.size)
        assertEquals("connect tries the key where messages go, as the save does", check.last(), connect.last())
        assertEquals("Hello", send(f))
        listOf(connect.dropLast(1), check, server.api.drop(connect.size + check.size))
    }

    @Test fun anAddressEndingInMessagesIsMessages() {
        val s = Server(Shape.ANTHROPIC)
        assertEquals(listOf(listOf(xApiKey("/v1/models")), listOf(xApiKey("/v1/models"), xApiKey("/v1/messages")), listOf(xApiKey("/v1/messages"))), walk(s, "http://127.0.0.1:${s.port}/v1/messages"))
        // without a /v1: the typed path is a decision
        val bare = Server(Shape.ANTHROPIC)
        assertEquals(listOf(listOf(xApiKey("/gw/models")), listOf(xApiKey("/gw/models"), xApiKey("/gw/messages")), listOf(xApiKey("/gw/messages"))), walk(bare, "http://127.0.0.1:${bare.port}/gw/messages"))
    }

    @Test fun aListInAnthropicsShapeIsMessages() {
        val s = Server(Shape.ANTHROPIC)
        val (connect, check, first) = walk(s, "http://127.0.0.1:${s.port}/v1")
        assertEquals("found by the list, then listed as a Messages send asks", listOf(bearer("/v1/models"), xApiKey("/v1/models")), connect)
        assertEquals(listOf(xApiKey("/v1/models"), xApiKey("/v1/messages")), check)
        assertEquals(listOf(xApiKey("/v1/messages")), first)
    }

    @Test fun aServerThatOffersBothWorksWithEither() {
        val auto = Server(Shape.BOTH)
        assertEquals("nothing says Messages: chat completions", listOf(listOf(bearer("/v1/models")), listOf(bearer("/v1/models"), bearer("/v1/chat/completions")), listOf(bearer("/v1/chat/completions"))),
            walk(auto, "http://127.0.0.1:${auto.port}/v1"))
        val chosen = Server(Shape.BOTH)
        assertEquals("the choice under advanced", listOf(listOf(xApiKey("/v1/models")), listOf(xApiKey("/v1/models"), xApiKey("/v1/messages")), listOf(xApiKey("/v1/messages"))),
            walk(chosen, "http://127.0.0.1:${chosen.port}/v1", choose = Provider.WireFormat.ANTHROPIC_MESSAGES))
        val chat = Server(Shape.ANTHROPIC)
        assertEquals("it wins over the address and over the list", listOf(listOf(bearer("/v1/models")), listOf(bearer("/v1/models"), bearer("/v1/chat/completions")), listOf(bearer("/v1/chat/completions"))),
            walk(chat, "http://127.0.0.1:${chat.port}/v1/messages", choose = Provider.WireFormat.OPENAI_CHAT))
    }

    @Test fun aServerThatOnlyTakesXApiKeyIsAskedOnceMoreAndSentToThatWay() {
        val chat = Server(Shape.OPENAI, takes = setOf("x-api-key"))
        // the third ask carries no key at all: a list this server showed to anyone would not have read the second header (ServerApi.ask)
        assertEquals("the header that was accepted is the header that is saved and sent", listOf(
            listOf(bearer("/v1/models"), xApiKey("/v1/models"), Asked("/v1/models", null, null, null)), listOf(xApiKey("/v1/models"), xApiKey("/v1/chat/completions", version = false)), listOf(xApiKey("/v1/chat/completions", version = false))),
            walk(chat, "http://127.0.0.1:${chat.port}/v1"))
        val messages = Server(Shape.ANTHROPIC, takes = setOf("x-api-key"))
        val (_, check, first) = walk(messages, "http://127.0.0.1:${messages.port}/v1")
        assertEquals(listOf(xApiKey("/v1/models"), xApiKey("/v1/messages")), check); assertEquals(listOf(xApiKey("/v1/messages")), first)
    }

    @Test fun aServerThatRefusesBothIsAskedTwiceAndNothingIsSaved() = runBlocking {
        val s = Server(takes = emptySet()); val f = form("http://127.0.0.1:${s.port}/v1")
        f.probe(userInitiated = true)
        assertTrue(f.keyRefused)
        assertEquals("each header once, no third try", listOf(bearer("/v1/models"), xApiKey("/v1/models")), s.api)
        f.model = "typed-by-hand"; f.name = "x"
        assertFalse(f.saveChecked()); assertTrue(f.keyRefused)
        assertTrue((f.store as Store).providers.isEmpty()); assertTrue((f.store as Store).keys.isEmpty())
        // an address known to be Messages has one header to send: Bearer would vouch for something its sends never do
        val m = Server(takes = setOf("authorization")); val g = form("http://127.0.0.1:${m.port}/v1/messages")
        g.probe(userInitiated = true)
        assertTrue(g.keyRefused); assertEquals(listOf(xApiKey("/v1/models")), m.api)
    }

    /** Whatever redirects, and whichever header the key is in, the other host never sees it — and what it answers decides nothing. */
    @Test fun aRedirectToAnotherHostIsNotFollowedWithTheKey() = runBlocking {
        for (path in listOf("/v1", "/v1/messages", "/v1/chat/completions")) {
            val other = Server(Shape.ANTHROPIC); val s = Server(redirectTo = "http://localhost:${other.port}")
            val f = form("http://127.0.0.1:${s.port}$path")
            f.probe(userInitiated = true)
            assertEquals(path, ConnState.Failed(EndpointModelCatalog.FailureKind.OFFLINE), f.conn)
            assertEquals("$path: one ask, and no other header after a redirect", 1, s.api.size)
            f.model = "typed-by-hand"; f.name = "x"
            assertFalse(path, f.saveChecked()); assertTrue(path, f.couldNotCheckKey)
            assertEquals("$path: the other host was asked nothing", emptyList<Asked>(), other.api)
        }
        // the list is its own, and only the send is redirected
        for ((address, takes) in listOf("/v1/messages" to "x-api-key", "/v1" to "x-api-key", "/v1" to "authorization")) {
            val other = Server(); val s = Server(takes = setOf(takes), redirectTo = "http://localhost:${other.port}", redirects = { !it.endsWith("/models") && !it.startsWith("/api") })
            val f = form("http://127.0.0.1:${s.port}$address")
            f.probe(userInitiated = true); assertTrue(f.saveChecked())
            runCatching { send(f) }
            assertTrue("$address $takes: the key reached another host: ${other.asked}", other.asked.none { it.bearer != null || it.apiKey != null })
        }
    }

    /** Anthropic's own host, on the wire: its requests are carried to the loopback server, so nothing live is asked. */
    @Test fun anthropicsHostIsMessagesHoweverItIsTyped() = runBlocking {
        for (address in listOf("api.anthropic.com", "https://api.anthropic.com/v1", "api.anthropic.com/v1/messages")) {
            val s = Server(Shape.ANTHROPIC, takes = setOf("x-api-key")); val hosts = CopyOnWriteArrayList<String>()
            fun local(url: String) = url.toHttpUrl().also { hosts += "${it.scheme}://${it.host}" }.newBuilder().scheme("http").host("127.0.0.1").port(s.port).build()
            val f = form(address).apply { probeCatalog = probeCatalog.copy(askServer = { base, k, known, header ->
                ServerApi.ask(base, k, known, header) { url, headers, t -> EndpointModelCatalog.fetchFollowingNothing(local(url).toString(), headers, t) } }) }
            f.probe(userInitiated = true); assertTrue(address, f.saveChecked())
            val saved = (f.store as Store).providers.single()
            assertEquals("https://api.anthropic.com/v1/messages", saved.endpoint); assertEquals("anthropic", saved.name); assertNull(saved.apiChoice)
            assertEquals("Hello", send(f, OkHttpClient.Builder().addInterceptor { c -> c.proceed(c.request().newBuilder().url(local(c.request().url.toString())).build()) }.build()))
            assertEquals(listOf(xApiKey("/v1/models"), xApiKey("/v1/models"), xApiKey("/v1/messages")), s.asked)
            assertEquals(setOf("https://api.anthropic.com"), hosts.toSet())
        }
    }

    private companion object {
        val MESSAGES_REPLY = listOf("""{"type":"message_start","message":{"id":"m","usage":{"input_tokens":1,"output_tokens":1}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}""", """{"type":"content_block_stop","index":0}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":1}}""", """{"type":"message_stop"}""").joinToString("") { "data: $it\n\n" }
        const val CHAT_REPLY = "data: {\"id\":\"c\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hello\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
    }
}
