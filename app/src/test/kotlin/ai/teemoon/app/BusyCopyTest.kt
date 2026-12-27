// protects: near.ai's card never names a wait of seconds (the maintainer, 2026-12-25). It shows once teemoon's own tries are over, and "in 2 seconds"
// is wrong by then: a named wait of a minute or less reads "a minute". A longer one, and any other provider's, is said as it was named.
package ai.teemoon.app

import ai.teemoon.confidential.RetryAfter
import ai.teemoon.inference.LlmError
import org.junit.Assert.assertEquals
import org.junit.Test

class BusyCopyTest {
    private fun line(ms: Long, nearAI: Boolean, status: Int = 429) = BusyCopy.line(
        LlmError(LlmError.Source.Provider("x"), "busy", httpStatus = status, retryAfter = RetryAfter.Delay(ms)), "Fireworks", nearAI)

    @Test fun nearAIsWaitOfAMinuteOrLessReadsAMinute() {
        for (ms in listOf(0L, 1_000L, 2_000L, 45_000L, 60_000L)) for (status in listOf(429, 503, 529))
            assertEquals("$ms ms, $status", "near.ai is busy right now. try again in a minute.", line(ms, nearAI = true, status = status))
        assertEquals("near.ai is busy right now. try again in 2 minutes.", line(60_001, nearAI = true))
        assertEquals("Fireworks isn't taking more requests right now. try again in 2 seconds.", line(2_000, nearAI = false))
        assertEquals("Fireworks is busy right now. try again in 45 seconds.", line(45_000, nearAI = false, status = 503))
    }
}
