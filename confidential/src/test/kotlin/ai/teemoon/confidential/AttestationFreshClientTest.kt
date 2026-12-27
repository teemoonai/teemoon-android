// ports: teemoonTests (iOS port pending (1.2.2); cause 1: a fresh HTTP client per attestation fetch). The iOS suite
//        stubs URLSession; here a loopback keep-alive socket counts the connections a plain OkHttpClient opens (the cleartext gate
//        is the app's client's; this test reads the pool, not the gate).
//
// : on near.ai "couldn't reach the attestation server" appeared and re-verify never cleared it, only a relaunch did.
// One pooled client carried every attestation fetch, so a retry rode the same kept-alive connection to the same bad replica.
// Each fetch now opens its own pool, used by every leg of that fetch and evicted when the fetch ends.
package ai.teemoon.confidential

import org.junit.After
import org.junit.Before
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AttestationFreshClientTest {
    @Before fun offline() = NoNetwork.install()
    // : a fallback to a live client fails the test (testFixtures NoNetwork)
    @After fun noNetwork() = NoNetwork.check()
    /** A keep-alive HTTP/1.1 server: answers every request on a connection with `{}`, and counts connections opened and closed. */
    private class KeepAliveServer : AutoCloseable {
        val socket = ServerSocket(0)
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        @Volatile var closedLatch = CountDownLatch(1)
        val base get() = "http://127.0.0.1:${socket.localPort}"

        init {
            Thread {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    opened.incrementAndGet()
                    Thread {
                        s.use { conn ->
                            val r = conn.getInputStream().bufferedReader()
                            val out = conn.getOutputStream()
                            runCatching {
                                while (true) {
                                    val first = r.readLine() ?: break
                                    if (first.isEmpty()) continue
                                    while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break }
                                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}".toByteArray())
                                    out.flush()
                                }
                            }
                        }
                        closed.incrementAndGet(); closedLatch.countDown()
                    }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }

        override fun close() { socket.close() }
    }

    /** The chat app's client stands in for TeemoonHttp's: one pool, kept across calls. */
    private val base = OkHttpClient()

    @Test fun eachFetchOpensItsOwnConnection() {
        KeepAliveServer().use { server ->
            runBlocking {
                AttestationService.openFetchHttp(base).use { it.http("${server.base}/a", emptyMap()) }
                AttestationService.openFetchHttp(base).use { it.http("${server.base}/b", emptyMap()) }
            }
            // one shared pool reuses the first fetch's kept-alive connection: the retry reaches the same replica
            assertEquals("a second fetch rode the first fetch's connection", 2, server.opened.get())
        }
    }

    @Test fun theLegsOfOneFetchShareItsConnection() {
        KeepAliveServer().use { server ->
            runBlocking {
                AttestationService.openFetchHttp(base).use { f ->
                    f.http("${server.base}/gpu", emptyMap()); f.http("${server.base}/model", emptyMap())
                }
            }
            assertEquals(1, server.opened.get())
        }
    }

    @Test fun theFetchClosesItsConnectionsWhenItEnds() {
        KeepAliveServer().use { server ->
            runBlocking { AttestationService.openFetchHttp(base).use { it.http("${server.base}/a", emptyMap()) } }
            assertTrue("the fetch's connection outlived the fetch", server.closedLatch.await(2, TimeUnit.SECONDS))
            assertEquals(1, server.closed.get())
        }
    }

    @Test fun theChatClientsPoolIsNotTheFetchs() {
        KeepAliveServer().use { server ->
            runBlocking { AttestationService.openFetchHttp(base).use { it.http("${server.base}/a", emptyMap()) } }
            assertEquals("an attestation connection was left in the chat client's pool", 0, base.connectionPool.connectionCount())
        }
    }

    @Test fun theRecordFetcherOpensAndClosesOneClientPerFetch() {
        var opened = 0; var closed = 0
        val legs = mutableListOf<Int>()
        val fetcher = AttestationService.recordFetcher(openHttp = {
            val n = ++opened
            AttestationService.FetchHttp({ _, _ -> legs += n; 401 to ByteArray(0) }) { closed += 1 }
        })
        runBlocking {
            repeat(2) { runCatching { fetcher("https://gateway.invalid/v1", "k", "", "p", "https://gpu.invalid/v1") } }
        }
        assertEquals(2, opened)
        assertEquals("a fetch's client was left open", 2, closed)
        // every leg of the first fetch rode client 1, every leg of the second client 2
        assertTrue(legs.toString(), legs.isNotEmpty() && legs.contains(1) && legs.contains(2))
    }
}
