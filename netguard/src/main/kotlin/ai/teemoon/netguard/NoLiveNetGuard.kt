// Android-only, test-only (no Swift source; 1.2.2, #109's Android half): no JVM test reaches a live host.
package ai.teemoon.netguard

import java.net.InetAddress
import java.net.UnknownHostException
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.stream.Stream

/**
 * Every JVM test task (root build.gradle.kts, "NO LIVE HOST IN A JVM TEST") puts this module on the test classpath, so
 * the JDK resolves every host name through [Provider]: a name that is not loopback is refused before a socket opens,
 * with the host named, and the refusal is printed with [MARKER]. The task fails afterwards if any test's output carries
 * the marker, so a request the app caught and swallowed (a title fetched on a background thread, a catalogue refresh)
 * still turns the gate red, naming the test.
 *
 * Why the resolver: a ChatViewModel built with a thread row and no title transport sent its title to the place's real
 * endpoint (#109), and the where sheet's refresh fetched near.ai's real /models (#100). Both went through OkHttp's
 * system DNS. The test JVM is given no HTTP proxy (the same block in build.gradle.kts), so a proxied request cannot
 * slip past the resolver by asking the proxy for the host instead.
 *
 * Live tests (NearAILiveSmokeTest and the rest, gated on TEEMOON_LIVE=1) are the one way through: with that variable
 * the guard resolves everything and the proxy is kept. Limits: a literal non-loopback IP needs no name and is not seen.
 */
object NoLiveNetGuard {
    const val MARKER = "[no live host]"

    /** TEEMOON_LIVE=1: the opt-in live run (docs/CI.md, "Real keys"). */
    val live: Boolean get() = System.getenv("TEEMOON_LIVE") == "1"

    private val refused = ConcurrentLinkedQueue<String>()
    private val expecting = ThreadLocal<MutableList<String>?>()

    /**
     * Loopback, where the in-process fake servers (MockWebServer, the fake SSE server) listen, and RFC 6761's `.invalid`,
     * which never resolves anywhere: a test names it to watch a lookup fail (confidential's NoNetwork leaves it to fail too).
     */
    fun allowed(host: String): Boolean {
        val h = host.lowercase().trimEnd('.').removePrefix("[").removeSuffix("]")
        return h == "localhost" || h.endsWith(".localhost") || h == "::1" || h == "0:0:0:0:0:0:0:1" || h.matches(Regex("""127(\.\d{1,3}){3}""")) ||
            h == "invalid" || h.endsWith(".invalid")
    }

    /** The hosts refused in this JVM, outside [expectRefusal]. */
    fun refusedHosts(): List<String> = refused.toList()

    /**
     * Runs [block] with refusals expected (the guard's own test) and returns the hosts it refused on this thread, which are
     * neither recorded nor reported. The JDK often rethrows a refusal as a bare UnknownHostException (an unresolved
     * InetSocketAddress), so the refused hosts, not the exception's text, say the guard was what stopped it.
     */
    fun expectRefusal(block: () -> Unit): List<String> {
        val was = expecting.get(); val mine = mutableListOf<String>(); expecting.set(mine)
        try { runCatching(block).exceptionOrNull()?.let { if (it !is java.io.IOException) throw it } } finally { expecting.set(was) }
        return mine
    }

    /** Where the test task collects refusals (the system property the build sets); the task fails if anything is there. */
    const val DIR_PROPERTY = "teemoon.netguard.dir"

    /**
     * The machine's own name, which InetAddress.getLocalHost resolves (the JDK's font configuration asks for it under
     * Paparazzi and Robolectric): it names this host, not a live one, so it is let through by its caller.
     */
    internal fun isOwnName(): Boolean = StackWalker.getInstance().walk { frames ->
        frames.anyMatch { it.className == "java.net.InetAddress" && it.methodName == "getLocalHost" }
    }

    internal fun refuse(host: String): UnknownHostException {
        val why = "$MARKER $host: a JVM test resolved a live host; serve a fixture, pass a fake transport, or gate the test on TEEMOON_LIVE=1"
        val expected = expecting.get()
        if (expected != null) expected += host else {
            refused += host
            val stack = Throwable().stackTrace.drop(2)
            // the test it came from, when the call is on its thread (a background coroutine names its thread only)
            val test = stack.lastOrNull { it.className.substringBefore('$').endsWith("Test") }?.let { "${it.className.substringBefore('$')}.${it.methodName}" }
            val line = "$why (thread ${Thread.currentThread().name}${test?.let { ", $it" } ?: ""})"
            System.err.println(line + "\n" + stack.take(25).joinToString("\n") { "    at $it" })
            System.getProperty(DIR_PROPERTY)?.let { dir ->
                runCatching { java.io.File(dir).apply { mkdirs() }.resolve("refused-${ProcessHandle.current().pid()}.txt").appendText(line + "\n") }
            }
        }
        return UnknownHostException(why)
    }

    /** The JDK's resolver SPI (JDK 18+), found through META-INF/services. */
    class Provider : InetAddressResolverProvider() {
        override fun name(): String = "teemoon-no-live-host"
        override fun get(configuration: InetAddressResolverProvider.Configuration): InetAddressResolver {
            val builtin = configuration.builtinResolver()
            return object : InetAddressResolver {
                override fun lookupByName(host: String, lookupPolicy: InetAddressResolver.LookupPolicy): Stream<InetAddress> {
                    if (!live && !allowed(host) && !isOwnName()) throw refuse(host)
                    return builtin.lookupByName(host, lookupPolicy)
                }
                override fun lookupByAddress(addr: ByteArray): String = builtin.lookupByAddress(addr)
            }
        }
    }
}
