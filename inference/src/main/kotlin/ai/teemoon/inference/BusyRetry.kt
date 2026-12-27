// android leads (1.2.2, 2026-12-23); iOS port pending (1.2.2). No Swift source.
package ai.teemoon.inference

import ai.teemoon.confidential.RetryAfter
import kotlin.math.roundToLong

/**
 * Whether a message near.ai was too busy to take (HTTP 429 or 503) is tried again, and after how long. near.ai asks for it in so many words
 * ("The service is temporarily overloaded. Please retry with exponential backoff."). Pure: who waits, what is read again before each try, and
 * what ends the wait are the turn owner's (ChatViewModel, `CountingTransport`; TLA+ busy-retry). near.ai's shared SDK never repeats a request
 * by itself: it is asked for one each time.
 */
object BusyRetry {
    /** Tries after the first request, for a whole turn. */
    const val TRIES = 4
    /** Waiting in all, for a whole turn. A wait near.ai names that would go past it is not begun. */
    const val MAX_WAIT_MS = 20_000L
    /** Each wait of teemoon's own is up to this much shorter, at random: phones that were turned away together don't come back together. */
    const val JITTER = 0.25

    fun isBusy(status: Int?): Boolean = status == 429 || status == 503

    /**
     * How long to wait before the next try, or null: not that kind of answer, no try left, or a longer wait asked for than there is.
     * [tried] and [waitedMs]: this turn's tries and waits so far. [random]: 0 until 1. near.ai's own wait counts as it stands; one that is
     * there and can't be read is none ([RetryAfter.Unreadable]: final, as for its attestation reports).
     */
    fun waitMs(error: LlmError, tried: Int, waitedMs: Long, random: Double): Long? {
        if (!isBusy(error.httpStatus) || tried >= TRIES) return null
        val wait = when (val named = error.retryAfter) {
            RetryAfter.Absent -> ((1_000L shl tried) * (1 - JITTER * random.coerceIn(0.0, 1.0))).roundToLong()
            is RetryAfter.Delay -> named.ms
            RetryAfter.TooLong, RetryAfter.Unreadable -> return null
        }
        return wait.takeIf { waitedMs + it <= MAX_WAIT_MS }
    }
}
