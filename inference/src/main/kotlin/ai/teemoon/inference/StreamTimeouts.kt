// ports: teemoon/Inference/StreamStallWatchdog.swift (iOS v1.3.2) — REBUILD over OkHttp/Okio timeouts
//
// Two different waits on a chat request. Before headers, a free-tier queue (NVIDIA held glm-5.3-flash 253–282 s,
// 2026-10-19) is still a live request, so the wait is long. After headers, bytes that stop for [STREAM_IDLE_MS] mean
// the stream is dead.
//
// iOS needs a polling watchdog because URLSession has one request timeout for both waits. OkHttp's readTimeout is
// already "the longest gap between bytes", and it is an Okio Timeout on the response's source: the client carries
// the header wait, and once headers are in, the body source's own timeout is narrowed to the stream's idle limit.
// When it fires, Okio closes the socket (HTTP/1) or cancels the stream (HTTP/2) and the read throws
// SocketTimeoutException — the same error the 240 s read timeout raised before this.
package ai.teemoon.inference

import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.timeout
import okio.BufferedSource

object StreamTimeouts {
    /** OkHttp's readTimeout for chat: the longest wait for headers. iOS: `StreamStallWatchdog.headerWait`. */
    const val HEADER_WAIT_MS = 600_000L
    /** The longest gap between bytes once the response has started. iOS: `StreamStallWatchdog.streamIdle`. */
    const val STREAM_IDLE_MS = 240_000L
    /**
     * Once words are shown: the longest time with nothing more of the reply (conformance/vendor/turnends.json). The longest pauses measured: 0.7 s between
     * near.ai's chunks (2026-10-19), and 21 s at the end of a 93 s DeepSeek reply (StallChip's case). A server that hands over a search call only
     * once it is written is as quiet for the call's 50 to 100 tokens, 10 s at near.ai's slowest. Three times the longest of them.
     */
    const val NO_PROGRESS_MS = 60_000L
    /**
     * After the model's finish_reason: its usage, its sealed end and `[DONE]`. The server has nothing left to work out, so they come with it or within
     * what a phone's network loses: two resends of a packet are 3 s.
     */
    const val AFTER_FINISH_MS = 5_000L

    /**
     * When a reply is over, whatever the server goes on sending (2026-12-27: a finished sealed reply stood under "thinking…" for good). Progress is what the
     * person gets: words, reasoning, a call being written. A comment line or an empty chunk is none, and used to start the idle limit again.
     * Before the first word there is no limit here: a request may queue, and a model may think, as long as [STREAM_IDLE_MS] lets it.
     */
    class Progress(private val noProgressMs: Long = NO_PROGRESS_MS, private val afterFinishMs: Long = AFTER_FINISH_MS, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
        @Volatile private var last: Long? = null
        @Volatile private var finished: Long? = null
        /** The reply ran past its limit, and the connection was ended here. */
        @Volatile var overdue = false
            private set
        /** Words are on the screen, or about to be. */
        fun onWords() { last = now() }
        /** Reasoning, or a call's arguments: counts between two parts of an answer, not before its first word nor after its finish. */
        fun onWork() { if (last != null && finished == null) last = now() }
        fun onFinish() { if (finished == null) finished = now() }
        private fun isOver(): Boolean {
            finished?.let { return now() - it >= afterFinishMs }   // nothing starts this one again
            return last?.let { now() - it >= noProgressMs } == true
        }
        /** Runs beside the read, and ends it with [hangUp] once the reply is over. */
        suspend fun watch(hangUp: () -> Unit) {
            while (!isOver()) delay((minOf(noProgressMs, afterFinishMs) / 10).coerceIn(10, 500))
            overdue = true; hangUp()
        }
    }

    /**
     * The same for a near.ai reply, whose transport has one limit for both waits: the same error, and the collector's end closes the connection.
     * A failure of [body] is carried as its last element: thrown inside `timeout` it would cancel the collector while it still draws the read before.
     */
    @OptIn(FlowPreview::class)
    fun idle(body: Flow<ByteArray>, idleMs: Long = STREAM_IDLE_MS): Flow<ByteArray> =
        body.map { Result.success(it) }.catch { emit(Result.failure(it)) }.timeout(idleMs.milliseconds)
            .catch { e -> throw if (e is TimeoutCancellationException) SocketTimeoutException("timeout") else e }.map { it.getOrThrow() }

    /** From headers on, [source] gives up after [idleMs] without a byte. */
    fun startStream(source: BufferedSource, idleMs: Long = STREAM_IDLE_MS) {
        source.timeout().timeout(idleMs, TimeUnit.MILLISECONDS)
    }
}
