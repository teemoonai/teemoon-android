// Android-only, test-only (1.2.2): the guard's own pin. Each case tries a live host the app really talks to and must
// fail before a socket opens; written red first (without the resolver every one of them reached the host).
package ai.teemoon.netguard

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test

class NoLiveNetGuardTest {
    @Before fun notTheLiveRun() = assumeFalse("TEEMOON_LIVE=1 is the live run: the guard lets it through", NoLiveNetGuard.live)

    private fun refused(host: String, attempt: () -> Unit) {
        val before = NoLiveNetGuard.refusedHosts().size
        var thrown: Throwable? = null
        val hosts = NoLiveNetGuard.expectRefusal { try { attempt() } catch (e: java.io.IOException) { thrown = e; throw e } }
        assertEquals("$host was not refused by the guard (thrown: $thrown)", listOf(host), hosts.distinct())
        assertTrue("the attempt went on after the refusal: $thrown", thrown is UnknownHostException)
        assertEquals("an expected refusal is not reported to the gate", before, NoLiveNetGuard.refusedHosts().size)
    }

    @Test fun aLiveHostNameIsRefused() = refused("cloud-api.near.ai") { InetAddress.getByName("cloud-api.near.ai") }

    @Test fun anHttpsRequestToALiveHostIsRefused() = refused("api.fireworks.ai") {
        val c = URI("https://api.fireworks.ai/inference/v1/models").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 5_000; c.readTimeout = 5_000
        try { c.responseCode } finally { c.disconnect() }
    }

    @Test fun aSocketOpenedByNameIsRefused() = refused("api.search.brave.com") {
        Socket().use { it.connect(InetSocketAddress("api.search.brave.com", 443), 5_000) }
    }

    @Test fun theTestJvmHasNoProxyToAskForTheHostInstead() {
        // a proxied request names its host to the proxy and never resolves it here; the test tasks clear the proxy (build.gradle.kts)
        assertEquals("[DIRECT]", java.net.ProxySelector.getDefault().select(URI("https://api.fireworks.ai/")).toString())
    }

    @Test fun loopbackAndInvalidStillPass() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            Socket().use { it.connect(InetSocketAddress("localhost", server.localPort), 5_000); assertTrue(it.isConnected) }
        }
        for (h in listOf("localhost", "127.0.0.1", "::1", "[::1]", "127.0.0.53", "box.localhost", "gateway.invalid")) assertTrue(h, NoLiveNetGuard.allowed(h))
        for (h in listOf("cloud-api.near.ai", "10.0.2.2", "192.168.1.20", "my-mac.local", "127.example.com")) assertFalse(h, NoLiveNetGuard.allowed(h))
    }
}
