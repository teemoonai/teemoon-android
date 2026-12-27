package ai.teemoon.confidential

import ai.teemoon.providers.TeemoonHttp
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/**
 * #148 (2026-12-19): the JVM's stand-in for Android's NetworkOnMainThreadException. A phone that started like a fresh install
 * logged "Attestation fetch failed: android.os.NetworkOnMainThreadException" on every refresh while each check passed, and the
 * model read "can't verify". The JVM has no main-thread policy, so this gives it one: [main] is a single named thread to run the
 * session's scope on, and the installed [ProxySelector] — which every OkHttpClient and URLConnection without an explicit proxy asks
 * for its route before a socket opens, on the thread that runs the call — throws the way the platform does when that thread is [main].
 * Off [main] it refuses every host but loopback and `.invalid`, as [NoNetwork] does: no test reaches a live host either way.
 * [socketIo] is the same check for socket work that asks no route (a pool's eviction).
 * Call [install] in @Before and [check] in @After; [check] fails on any call from [main], even one the code under test swallowed.
 */
object MainThreadNetwork {
    /** What Android throws; a subclass of nothing the app catches by type. */
    class OnMainThread(uri: URI) : IOException("network on the main thread: $uri")

    private const val MAIN = "teemoon-test-main"
    private val executor: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, MAIN).apply { isDaemon = true; mainThread = this } }
    // by identity: kotlinx.coroutines' debug mode (on under -ea) renames a thread while a coroutine runs on it
    @Volatile private var mainThread: Thread? = null
    private fun onMainNow() = Thread.currentThread() === mainThread
    private val thread = executor.asCoroutineDispatcher()

    /**
     * The session's "main" thread, shaped as the app's scope is (AppState: `Dispatchers.Main.immediate`): [main] dispatches onto the
     * thread, its [MainCoroutineDispatcher.immediate] runs a `launch` body inline when already on it, as Android's does.
     */
    val main: MainCoroutineDispatcher = Main(immediateHere = false)

    private class Main(private val immediateHere: Boolean) : MainCoroutineDispatcher() {
        override val immediate: MainCoroutineDispatcher get() = if (immediateHere) this else Main(immediateHere = true)
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = !immediateHere || !onMainNow()
        override fun dispatch(context: CoroutineContext, block: Runnable) = thread.dispatch(context, block)
        override fun toString() = if (immediateHere) "MainThreadNetwork.main.immediate" else "MainThreadNetwork.main"
    }

    private val onMain = CopyOnWriteArrayList<String>()
    private val offMain = CopyOnWriteArrayList<String>()
    private var previous: ProxySelector? = null

    private val strict = object : ProxySelector() {
        override fun select(uri: URI): List<Proxy> {
            if (onMainNow()) { onMain += uri.toString(); throw OnMainThread(uri) }
            val host = uri.host.orEmpty().lowercase()
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]" || host.endsWith(".invalid")) return listOf(Proxy.NO_PROXY)
            offMain += uri.toString()
            throw IOException("MainThreadNetwork: no live host in a JVM test ($uri)")
        }
        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {}
    }

    /**
     * The same check on every client built by TeemoonHttp, read per call: its shared client keeps the ProxySelector that was the
     * default when it was first built (an earlier test's NoNetwork, in a whole run), so the selector alone can miss them.
     */
    private val hostGuard: (String) -> String? = { host ->
        if (onMainNow()) { onMain += host; "network on the main thread" }
        else if (host == "localhost" || host == "127.0.0.1" || host.endsWith(".invalid")) null
        else { offMain += host; "no live host in a JVM test" }
    }
    private var previousGuard: ((String) -> String?)? = null

    fun install() {
        onMain.clear(); offMain.clear()
        if (ProxySelector.getDefault() !== strict) previous = ProxySelector.getDefault()
        ProxySelector.setDefault(strict)
        if (TeemoonHttp.hostGuard !== hostGuard) previousGuard = TeemoonHttp.hostGuard
        TeemoonHttp.hostGuard = hostGuard
    }

    /**
     * Socket work that opens no route — a pool's eviction, a close — which the platform still counts as network (a TLS close writes
     * close_notify). A seam calls this where that work happens: on [main] it throws as Android does, and [check] fails.
     */
    fun socketIo(what: String) {
        if (onMainNow()) { onMain += what; throw OnMainThread(URI("socket:" + what.replace(' ', '-'))) }
    }

    /** What ran on [main] so far ([check] fails on any of it). */
    val seenOnMain: List<String> get() = onMain.toList()

    /** The live hosts asked for off the main thread (refused, never reached). */
    val refusedOffMain: List<String> get() = offMain.toList()

    /** Throws when any call ran on [main]; the guard is lifted either way. */
    fun check() {
        val seen = onMain.toList()
        onMain.clear(); offMain.clear()
        ProxySelector.setDefault(previous)
        TeemoonHttp.hostGuard = previousGuard
        if (seen.isNotEmpty()) throw AssertionError("network on the main thread: $seen")
    }
}
