//  round 4 (Android audit round 3, M2 and L5): the compose-file path through the REAL http client. android-only: iOS has no OkHttp.
package ai.teemoon.confidential

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream

/**
 * protects: one unbound-log rule on both platforms (the ). Audit M2: every compose file depends on a 206 the code had only
 * seen from a hand-built fake. Here [OkHttpProvenanceHttp] itself asks a server in this JVM (127.0.0.1; the request's host is rewritten
 * before any lookup, so nothing reaches raw.githubusercontent.com) that answers as GitHub's edge does: a 206 with Content-Range for a Range
 * request, the body gzip-encoded with Content-Range counting the COMPRESSED bytes when the request accepts gzip, a 200 that ignores Range.
 */
class OkHttpProvenanceHttpTest {
    private lateinit var server: HttpServer
    private val requests = java.util.Collections.synchronizedList(ArrayList<Map<String, String>>())
    private val bigWritten = AtomicLong()
    private val body = ("services:\n  proxy:\n    image: nearaidev/vllm-proxy\n" + "# a line of the file\n".repeat(120)).toByteArray()

    private fun HttpExchange.note() { requests += requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") } }

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // the file, as GitHub's edge serves a range of it
        server.createContext("/file") { x ->
            x.note()
            val gzip = x.requestHeaders.getFirst("Accept-Encoding")?.contains("gzip") == true
            val bytes = if (gzip) ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(body) } }.toByteArray() else body
            if (gzip) x.responseHeaders.add("Content-Encoding", "gzip")
            val ranged = x.requestHeaders.getFirst("Range") != null
            if (ranged) x.responseHeaders.add("Content-Range", "bytes 0-${bytes.size - 1}/${bytes.size}")
            x.sendResponseHeaders(if (ranged) 206 else 200, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        // 64 MB, streamed, as a 200 that ignores Range
        server.createContext("/big") { x ->
            x.note()
            x.sendResponseHeaders(200, 0)
            val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }
            try { x.responseBody.use { o -> repeat(1024) { o.write(chunk); bigWritten.addAndGet(chunk.size.toLong()) } } } catch (_: java.io.IOException) {}
        }
        server.start()
    }

    @After fun stop() { server.stop(0) }

    /** The real client, every request sent to [server] at [path] instead of the host its URL names. */
    private fun service(path: String): ProvenanceService {
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.address.port}$path").build())
        }.build()
        return ProvenanceService(http = OkHttpProvenanceHttp(client))
    }
    private fun sha256Of(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun theRealClientReadsARangedFileWholeAndUnencoded() = runBlocking {
        val got = service("/file").fetchComposeFile("a".repeat(40), "prod/a.yaml")
        assertEquals("one request: $requests", 1, requests.size)
        val sent = requests.single()
        assertEquals("the range is asked for", "bytes=0-524288", sent["range"])
        // OkHttp adds its transparent gzip only when the request carries neither Accept-Encoding nor Range, so with Range it sends none of
        // its own; the request says identity itself, so the answer's Content-Range counts the file's bytes whatever the client library does
        assertEquals("the bytes are asked for unencoded", "identity", sent["accept-encoding"])
        assertEquals("the 206 is read as the file, and its digest is the file's own", ComposeFileFetch.Digest(sha256Of(body), listOf("proxy")), got)
    }

    @Test fun theRealClientStopsReadingABodyPastTheCap() = runBlocking {
        val got = service("/big").fetchComposeFile("b".repeat(40), "prod/big.yaml")
        assertEquals("over the cap is couldn't-check", ComposeFileFetch.Failed, got)
        // at most cap+1 bytes are read, so the server never gets to send the rest (what it had written into socket buffers aside)
        Thread.sleep(200)
        assertTrue("the client read on past the cap: the server wrote ${bigWritten.get()} bytes", bigWritten.get() < 16L * 1024 * 1024)
    }
}
