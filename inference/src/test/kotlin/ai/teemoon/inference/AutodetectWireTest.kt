// ports: teemoonTests/KeyServerRequestTests.swift @ iOS port pending (1.2.2) (everyAutodetectedProvidersChatGoesToItsOwnAddress)
//
// protects: "a key goes only to its own provider's address, over https, with no redirect to another host, and never before the user has
// confirmed a row whose provider was a question or a hint" (the maintainer's rules, 2026-12-22). "autodetect keys" the whole way over
// real sockets: the paste, the check, the save and the first message of the setup it saved. Every request is carried to a server on
// loopback; what is asserted is the address it was made for. Nothing live is asked.
package ai.teemoon.inference

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.AddKeysModel.Check
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.KeyChoice
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.KeyProviderTable
import ai.teemoon.providers.KeyServer
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ServerApi
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutodetectWireTest {
    private val key = "TESTtest01abcdef0123456789"

    /** One request as the server got it: the address it was made for, and the header its key came in. */
    private data class Asked(val url: String, val bearer: String?, val apiKey: String?)

    private val asked = CopyOnWriteArrayList<Asked>()
    /** Another host: a redirect names it, and nothing may reach it. */
    private val elsewhere = CopyOnWriteArrayList<String>()
    private val other = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> elsewhere += x.requestURI.toString(); x.sendResponseHeaders(200, -1); x.close() }; start() }
    private var redirects = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val h = x.requestHeaders; val path = x.requestURI.path; x.requestBody.readBytes()
            val a = Asked("https://${h.getFirst("X-Test-Host")}${x.requestURI}", h.getFirst("Authorization"), h.getFirst("x-api-key")).also { asked += it }
            val (status, body) = when {
                redirects -> { x.responseHeaders.add("Location", "http://localhost:${other.address.port}$path"); 307 to "" }
                a.bearer != "Bearer $key" && a.apiKey != key -> 401 to "{}"
                path.endsWith("/models") -> 200 to """{"object":"list","data":[{"id":"its-model","object":"model"}]}"""
                else -> 200 to ""
            }
            val b = body.toByteArray(); x.sendResponseHeaders(status, if (b.isEmpty()) -1 else b.size.toLong()); if (b.isNotEmpty()) x.responseBody.write(b); x.close()
        }
        start()
    }
    @After fun down() { server.stop(0); other.stop(0) }

    private fun local(url: HttpUrl) = url.newBuilder().scheme("http").host("127.0.0.1").port(server.address.port).build()

    /** The live question to a server ([ServerApi.ask] over the live fetch), carried to loopback; any other surface fails the test. */
    private val catalog = AddEditProviderModel.liveCatalog().copy(
        validateKey = { _, e -> error("asked $e") }, checkModels = { b, _, _ -> error("asked $b") }, checkAttestation = { u, _ -> error("asked $u") }, checkKeyStatus = { u, _ -> error("asked $u") }, checkMessagesKey = { u, _ -> error("asked $u") },
        askServer = { base, k, known, header -> ServerApi.ask(base, k, known, header) { url, headers, t ->
            val u = url.toHttpUrl(); assertTrue("over https: $url", u.isHttps)
            EndpointModelCatalog.fetchFollowingNothing(local(u).toString(), headers + ("X-Test-Host" to u.host), t)
        } },
        // the live question at the address messages go to, carried to loopback the same way
        checkWireKey = { url, headers -> val u = url.toHttpUrl(); assertTrue("over https: $url", u.isHttps)
            ai.teemoon.providers.liveMessagesKeyCheck(local(u).toString(), headers + ("X-Test-Host" to u.host)) })

    private class Store : AddKeysModel.Store {
        val saved = ArrayList<Pair<Provider, String>>()
        override fun credential(endpoint: String): String? = null
        override fun connect(preset: Provider, apiKey: String) { saved += preset to apiKey }
    }
    private val store = Store()
    private fun model(paste: String) = AddKeysModel(catalog).also { it.store = store; it.apply(KeyPaste.parse(paste)) }

    /** The first message of a saved setup, built as AppState.transportFor builds it. */
    private fun send(p: Provider, k: String) {
        val client = OkHttpClient.Builder().addInterceptor { c -> val u = c.request().url
            c.proceed(c.request().newBuilder().url(local(u)).header("X-Test-Host", u.host).build()) }.build()
        // the empty reply may throw; only what was sent is asked about
        runCatching { runBlocking { OpenAiTransport(p.chatCompletionsUrl, p.model, apiKey = k, authHeaderName = p.authHeaderName, client = client)
            .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), includeTools = false, tools = emptyList()) {} } }
    }

    @Test fun everyProvidersKeyIsCheckedSavedAndSentAtItsOwnAddressInItsOwnHeader() = runBlocking {
        // anthropic is saved as the setup the app already knows and asked by its own check: AnthropicKeyDetectTest
        for (s in KeyProviderTable.servers - KeyServer.anthropic) for (address in s.addresses) {
            asked.clear(); store.saved.clear()
            val m = model("${s.names.first()}=$key\n"); m.checkAll()
            if (s.asksRegion) { assertEquals("${s.label}: nothing before the answer", emptyList<Asked>(), asked); m.answer(0, KeyChoice.Region(address)) }
            assertEquals(s.label, Check.Works, m.rows.single().check); assertEquals(s.label, 1, m.checkAndSave())
            val (setup, k) = store.saved.single()
            assertEquals(s.label, listOf(key, "its-model"), listOf(k, setup.model))
            send(setup, k)
            fun with(url: String) = if (s.messages) Asked(url, null, key) else Asked(url, "Bearer $key", null)
            val list = address.base + if (s.messages) "/models?limit=1000" else "/models"
            assertEquals("${s.label}: its list with the key and without, then the message", listOf(with(list), Asked(list, null, null), with(address.base + if (s.messages) "/messages" else "/chat/completions")), asked)
        }
    }

    @Test fun nothingIsSentForAQuestionAHintOrAPastedAddressBeforeTheTap() = runBlocking {
        val hinted = model("DeepSeek 密钥：sk-$key\n"); hinted.checkAll(); assertEquals(0, hinted.checkAndSave())
        val pasted = model("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example\n"); pasted.checkAll()
        assertEquals(emptyList<Asked>(), asked)
        assertEquals(1, pasted.checkAndSave())
        assertEquals("the tap asks the pasted address, and no other", setOf("https://llm.acme.example/v1/models"), asked.map { it.url }.toSet())
    }

    @Test fun aRedirectIsNotFollowedAndSaysNothingAboutTheKey() = runBlocking {
        redirects = true
        for (paste in listOf("MISTRAL_API_KEY=$key\n", "ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n", "ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1/messages\n")) {
            asked.clear(); val m = model(paste); m.checkAll(); m.checkAndSave()
            assertEquals(paste, Check.CouldNotCheck, m.rows.single().check); assertEquals("$paste: asked once", 1, asked.size)
        }
        assertEquals("the other host was asked", emptyList<String>(), elsewhere)
    }
}
