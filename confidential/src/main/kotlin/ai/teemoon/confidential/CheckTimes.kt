// android-only: where a near.ai check's seconds go, for a run on a device (2026-12-23: a first check took 9 to 12 s and the log named near.ai's
// answers alone). Debug builds only: AppState sets [log] there and nowhere else, and with none every call runs its block and nothing more.
package ai.teemoon.confidential

import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.TransportRequest
import java.net.URI

/**
 * One line for each request and each local step of a check when it ends: `[check] <what> <start>..<end> ms (<took>)`, in ms on [clockMs].
 * A request is its host, never its path or query: Intel's names the platform, AMD's the chip, near.ai's the nonce. No key, nonce, body,
 * status text or exception message ever comes here.
 */
object CheckTimes {
    @Volatile var log: ((String) -> Unit)? = null
    /** Milliseconds since the app started, as AppState gives it. */
    @Volatile var clockMs: () -> Long = { System.nanoTime() / 1_000_000 }

    suspend fun <T> timed(what: String, step: suspend () -> T): T {
        val to = log ?: return step()
        val start = clockMs(); var ended = false
        try { return step().also { ended = true } } finally { val end = clockMs(); to("[check] $what $start..$end ms (${end - start})${if (ended) "" else " no answer"}") }
    }

    /** A moment: a record adopted, every check in. */
    fun at(what: String) { log?.invoke("[check] $what at ${clockMs()} ms") }

    fun host(url: String): String = runCatching { URI(url).host }.getOrNull() ?: "unknown host"
}

/** Every request that really leaves for Intel, AMD, NVIDIA or near.ai through [base], timed by its host. It observes; the request and the answer are unchanged. */
internal class TimedTransport(private val base: HttpTransport) : HttpTransport by base {
    override suspend fun send(request: TransportRequest) = CheckTimes.timed("request ${CheckTimes.host(request.url)}") { base.send(request) }
}
