package ai.teemoon.confidential

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Backlog #78 (2026-12-15): a JVM test that falls back to a live client fails, rather than reaching near.ai. An earlier run of the #78
 * tests did reach it, and the brief was 0 network calls. Every OkHttpClient without an explicit proxy, and every URLConnection, asks
 * [ProxySelector.getDefault] for its route first, so a selector that refuses every host but loopback and RFC 2606 `.invalid` stops
 * the call before a socket opens (the container's JAVA_TOOL_OPTIONS would otherwise route it through the agent proxy) and records it.
 * A refused call can be swallowed by the code under test (an attestation leg that fails reads as an outage), so [check] is what
 * fails the test: call [install] in @Before and [check] in @After.
 */
object NoNetwork {
    private val attempts = CopyOnWriteArrayList<String>()
    private var previous: ProxySelector? = null

    private val refusing = object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            val host = uri.host.orEmpty().lowercase()
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]" || host.endsWith(".invalid")) return listOf(Proxy.NO_PROXY)
            attempts += uri.toString()
            throw IllegalStateException("NoNetwork: a test reached for $uri")
        }
        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {}
    }

    fun install() {
        attempts.clear()
        if (ProxySelector.getDefault() !== refusing) previous = ProxySelector.getDefault()
        ProxySelector.setDefault(refusing)
    }

    /** The hosts the test reached for, then the guard is lifted. Throws when there was any. */
    fun check() {
        val seen = attempts.toList()
        attempts.clear()
        ProxySelector.setDefault(previous)
        if (seen.isNotEmpty()) throw AssertionError("network calls in an offline test: $seen")
    }
}
