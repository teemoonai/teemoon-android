package ai.teemoon.app

// android-only: both halves of the cleartext gate on a real Android network stack. The JVM test (TeemoonHttpTest)
// cannot see the network-security-config; this does. Hermetic: the server is in this process, reached through the
// device's own PRIVATE address (not loopback), which is exactly what "connect a computer" on a LAN looks like to the
// platform. Until 2026-10-02 the config permitted only 10.0.2.2 and this request died with
// "CLEARTEXT communication to <private ip> not permitted by network security policy".

import ai.teemoon.providers.Provider
import ai.teemoon.providers.TeemoonHttp
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class CleartextGateDeviceTest {
    private fun privateAddress(): String? = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>().map { it.hostAddress!! }
        .firstOrNull { Provider.isPrivateHost(it) }

    /** Plain http to a private address passes both halves — the platform config and the runtime gate. */
    @Test fun plainHttpToAPrivateAddressGoesThrough() {
        val ip = privateAddress()
        assumeTrue("no private IPv4 on this device", ip != null)
        val server = ServerSocket(0, 4, InetAddress.getByName("0.0.0.0"))
        thread(isDaemon = true) {
            runCatching { server.accept().use { c ->
                c.getInputStream().bufferedReader().let { r -> while (r.readLine()?.isNotEmpty() == true) { /* drain the response headers */ } }
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
            } }
        }
        try {
            TeemoonHttp.client().newCall(Request.Builder().url("http://$ip:${server.localPort}/v1/models").build()).execute().use { resp ->
                assertEquals("http://$ip must reach a server on the device's own network", 200, resp.code)
            }
        } finally { server.close() }
    }

    /**
     * The app's own client, without the run's network guard: that refuses every public host before the app's check is asked (NetworkGuard).
     * Only this copy goes without; [TeemoonHttp.hostGuard] stays as the runner set it, for every other client. The copy cannot
     * reach a host either: it looks no name up, and [asked] notes each one that got that far.
     */
    private fun unguarded(asked: MutableList<String>) = TeemoonHttp.client().newBuilder()
        .apply { interceptors().remove(TeemoonHttp.testHostGuard); networkInterceptors().remove(TeemoonHttp.testHostGuard) }
        .proxy(java.net.Proxy.NO_PROXY)
        .dns(object : okhttp3.Dns { override fun lookup(hostname: String): List<InetAddress> { asked += hostname; throw java.net.UnknownHostException("no lookups in this test: $hostname") } })
        .build()

    /**
     * protects: teemoon never talks plain http to a public host. The app's gate refuses it before the name is looked up; https to the
     * same host passes the gate and gets as far as the lookup, which this test ends.
     */
    @Test fun plainHttpToAPublicHostIsRefusedOnDevice() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val guard = TeemoonHttp.hostGuard
        val client = unguarded(asked)
        fun call(url: String) = runCatching { client.newCall(Request.Builder().url(url).build()).execute().close() }.exceptionOrNull()
        val http = call("http://example.com/")
        assertTrue("public http was not refused by the app's gate: $http", http is IOException && http.message!!.startsWith("CLEARTEXT communication to example.com not permitted: teemoon"))
        assertEquals("refused only after its name was looked up", emptyList<String>(), asked.toList())
        val https = call("https://example.com/")
        assertTrue("https was refused too: $https", https is java.net.UnknownHostException); assertEquals(listOf("example.com"), asked.toList())
        // every other client still carries the run's network guard, on the call and on every hop
        assertTrue(TeemoonHttp.hostGuard === guard)
        TeemoonHttp.client().let { assertTrue(TeemoonHttp.testHostGuard in it.interceptors && TeemoonHttp.testHostGuard in it.networkInterceptors) }
    }
}
