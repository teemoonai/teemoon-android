// protects: a key goes only to the server it belongs to (the send-path security review, 2026-12-23; iOS port pending (1.2.2)). A request that
// carries a key follows no redirect to another scheme, host or port, by our own rule and not only by what the HTTP library drops: OkHttp
// takes the Authorization header off and still asks the other host, whose answer then counted as the first one's.
package ai.teemoon.providers

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyedRequestsStayOnOriginTest {
    /** A loopback server that records each request's head and answers it with [reply]. */
    private class Server(private val reply: (path: String) -> String) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val port get() = socket.localPort
        val heads = CopyOnWriteArrayList<String>()
        init { thread(isDaemon = true) { while (true) { val c = try { socket.accept() } catch (_: Exception) { break }; runCatching { answer(c) } } } }
        private fun answer(c: Socket) = c.use {
            c.soTimeout = 5_000
            val input = c.getInputStream(); val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) return@use; head.append(b.toChar()) }
            input.readNBytes(Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0)
            heads += head.toString()
            c.getOutputStream().write(reply(head.split(' ')[1]).toByteArray()); c.getOutputStream().flush()
        }
        override fun close() = socket.close()
    }
    private fun ok(body: String = "{}") = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
    private fun moved(code: Int, to: String) = "HTTP/1.1 $code Moved\r\nLocation: $to\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"

    /** Every keyed request this module makes, by the live function that makes it. */
    private val keyed: Map<String, suspend (url: String) -> Int> = run {
        CredentialHeaders.register("X-Gateway-Pass")
        val headers = listOf("Authorization" to "Bearer sk-stays", "X-Subscription-Token" to "sk-stays", "x-api-key" to "sk-stays", "X-Gateway-Pass" to "sk-stays")
        headers.flatMap { (name, value) -> listOf<Pair<String, suspend (String) -> Int>>(
            "a model list, $name" to { u -> EndpointModelCatalog.liveFetch(u, mapOf(name to value), 5_000).first },
            "a key check, $name" to { u -> liveStatusFetch(u, mapOf(name to value)) },
            "a check at the send address, $name" to { u -> liveMessagesKeyCheck(u, mapOf(name to value)).first },
            "any client built here, $name" to { u -> TeemoonHttp.client().newCall(Request.Builder().url(u).header(name, value).build()).execute().use { it.code } }) }.toMap()
    }

    @Test fun aKeyedRequestIsNotFollowedToAnotherHostOrPort() = runBlocking {
        for ((what, ask) in keyed) for (code in listOf(301, 302, 303, 307, 308)) for (host in listOf("localhost", "127.0.0.1"))
            Server { ok() }.use { other -> Server { moved(code, "http://$host:${other.port}/v1/models") }.use { first ->
                val status = ask("http://127.0.0.1:${first.port}/v1/models")
                assertTrue("$what: ${first.heads}", first.heads.single().contains("sk-stays"))
                assertEquals("$what, $code to $host: another server was asked", emptyList<String>(), other.heads)
                assertEquals("$what: the redirect is the answer", code, status)
            } }
    }

    /** A hop on the same server does not launder a second one: the call's own address is what is compared. */
    @Test fun aHopOnTheSameServerIsItsOwnBusinessAndLaundersNothing() = runBlocking {
        Server { ok() }.use { other -> lateinit var first: Server
            first = Server { path -> if (path == "/v1/models") moved(307, "/v2/models") else moved(307, "http://localhost:${other.port}/v2/models") }
            first.use {
                assertEquals(307, liveStatusFetch("http://127.0.0.1:${first.port}/v1/models", mapOf("Authorization" to "Bearer sk-stays")))
                assertEquals(listOf("/v1/models", "/v2/models"), first.heads.map { it.split(' ')[1] }); assertEquals(emptyList<String>(), other.heads)
            } }
        // with no key a redirect is followed as before: a model's file is served from another host
        Server { ok() }.use { other -> Server { moved(302, "http://localhost:${other.port}/file") }.use { first ->
            assertEquals(200, TeemoonHttp.client().newCall(Request.Builder().url("http://127.0.0.1:${first.port}/file").build()).execute().use { it.code }); assertEquals(1, other.heads.size) } }
    }

    /**
     * A new keyed request can't be without the rule: it is on every client [TeemoonHttp] builds, so what is held here is that nothing in the
     * app's own sources makes an HTTP client any other way, and that no key goes out under a header name the rule doesn't know.
     */
    @Test fun noKeyedRequestInTheSourcesIsWithoutTheRule() {
        val modules = File("..").listFiles()!!.filter { it.name != "vendor" && File(it, "src").isDirectory && it.name !in setOf("conformance", "macrobenchmark") }
        // everything that ships, whichever source set it is in
        val sources = modules.flatMap { m -> File(m, "src").listFiles()!!.filter { d -> !d.name.contains("test", ignoreCase = true) } }
            .flatMap { d -> d.walkTopDown().filter { it.extension == "kt" || it.extension == "java" } }
        assertTrue("the scan is broken: ${sources.size} files", sources.size > 200 && sources.any { it.name == "BraveWebSearchTool.kt" })
        val wrong = ArrayList<String>()
        for (f in sources) f.readLines().forEachIndexed { i, raw ->
            val line = raw.trim(); if (line.startsWith("*") || line.startsWith("//") || line.startsWith("/*")) return@forEachIndexed
            val at = "${f.name}:${i + 1}: ${line.take(120)}"
            if (f.name != "TeemoonHttp.kt" && OTHER_CLIENT.containsMatchIn(line)) wrong += "an HTTP client TeemoonHttp did not build: $at"
            KEY_HEADER.findAll(line).forEach { if (name(it).lowercase() !in CredentialHeaders.STANDARD) wrong += "a key under a header the rule does not know (CredentialHeaders.attach registers one): $at" }
        }
        assertEquals("", wrong.joinToString("\n"))
        // the scan sees what it is for
        assertTrue(OTHER_CLIENT.containsMatchIn("val c = OkHttpClient.Builder().build()") && OTHER_CLIENT.containsMatchIn("url.openConnection()") && OTHER_CLIENT.containsMatchIn("OkHttpClient()"))
        for (l in listOf("mapOf(\"X-New-Token\" to key)", ".header(\"X-New-Token\", apiKey)", "headers[\"X-New-Token\"] = \"Bearer \$token\"")) assertEquals(l, "X-New-Token", KEY_HEADER.find(l)?.let(::name))
        val client = TeemoonHttp.client()
        assertTrue("the rule is not on the clients built here", client.networkInterceptors.contains(TeemoonHttp.keyStaysOnOrigin))
    }

    private companion object {
        val OTHER_CLIENT = Regex("""\bOkHttpClient(\.Builder)?\(|\.openConnection\(|\.openStream\(|HttpClient\.new|\bHttpURLConnection\b|\bUrlConnectionTransport\b|etworkInterceptors\(\)\.(clear|remove)""")
        fun name(m: MatchResult) = m.groupValues[1] + m.groupValues[2]
        /** A header name written beside a key: `"X-Name" to key`, `header("X-Name", key)`, `headers["X-Name"] = key`. */
        val KEY_HEADER = Regex("""(?:eader\("([A-Za-z][A-Za-z0-9-]*)", |"([A-Za-z][A-Za-z0-9-]*)"(?: to |\] = ))(?:"Bearer |"?\$?\{?(?:\w+\.)*(?:key|k|apiKey|trimmed|token|credential|secret)\b)""")
    }
}
