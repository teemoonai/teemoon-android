// protects: the maintainer's rule for a busy near.ai (2026-12-23; docs/SDK_ADOPTION.md, section 14): only 429 and 503; at most four more
// tries; 1, 2, 4, 8 s, each up to a quarter shorter; a wait near.ai names counts whole; 20 s of waiting in all; a wait that can't be read,
// or is too long, is none. Three of these had no test: with any refused status tried again, a fifth try, or an unreadable header waited
// out, every suite stayed green (the security review of 2026-12-23). iOS port pending (1.2.2).
package ai.teemoon.inference

import ai.teemoon.confidential.RetryAfter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BusyRetryPolicyTest {
    private fun answered(status: Int?, named: RetryAfter = RetryAfter.Absent) = LlmError(LlmError.Source.Provider("near.ai"), "x", httpStatus = status, retryAfter = named)

    @Test fun onlyTooBusyIsTriedAgain() {
        for (status in listOf(429, 503)) assertEquals("$status", 1_000L, BusyRetry.waitMs(answered(status), tried = 0, waitedMs = 0, random = 0.0))
        // a refused key, a refused request, a server's own fault, a redirect that was not followed, no answer at all: sent once
        for (status in listOf(null, 200, 301, 307, 400, 401, 402, 403, 404, 408, 409, 422, 500, 502, 504, 529))
            assertNull("$status", BusyRetry.waitMs(answered(status), tried = 0, waitedMs = 0, random = 0.0))
    }

    @Test fun fourMoreTriesAndNoFifth() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), (0 until 4).map { BusyRetry.waitMs(answered(429), tried = it, waitedMs = 0, random = 0.0) })
        assertNull(BusyRetry.waitMs(answered(429), tried = 4, waitedMs = 0, random = 0.0))
        assertNull("nor when near.ai names a wait", BusyRetry.waitMs(answered(429, RetryAfter.Delay(0)), tried = 4, waitedMs = 0, random = 0.0))
        assertEquals(4, BusyRetry.TRIES)
    }

    @Test fun aWaitOfItsOwnIsUpToAQuarterShorterAndNeverLonger() {
        assertEquals(listOf(750L, 1_500L, 3_000L, 6_000L), (0 until 4).map { BusyRetry.waitMs(answered(503), tried = it, waitedMs = 0, random = 1.0) })
        assertEquals("a random number out of range is one in it", 750L, BusyRetry.waitMs(answered(503), tried = 0, waitedMs = 0, random = 7.0))
        assertEquals(1_000L, BusyRetry.waitMs(answered(503), tried = 0, waitedMs = 0, random = -3.0))
    }

    @Test fun aNamedWaitCountsWholeAndTwentySecondsAreAll() {
        assertEquals("not shortened", 3_000L, BusyRetry.waitMs(answered(429, RetryAfter.Delay(3_000)), tried = 0, waitedMs = 0, random = 1.0))
        assertEquals("none at all is a wait too", 0L, BusyRetry.waitMs(answered(429, RetryAfter.Delay(0)), tried = 3, waitedMs = 20_000, random = 0.0))
        assertEquals(20_000L, BusyRetry.waitMs(answered(429, RetryAfter.Delay(20_000)), tried = 0, waitedMs = 0, random = 0.0))
        assertNull(BusyRetry.waitMs(answered(429, RetryAfter.Delay(20_001)), tried = 0, waitedMs = 0, random = 0.0))
        assertNull("with what was waited before", BusyRetry.waitMs(answered(429, RetryAfter.Delay(5_000)), tried = 1, waitedMs = 15_001, random = 0.0))
        assertNull("teemoon's own wait is under the same total", BusyRetry.waitMs(answered(429), tried = 3, waitedMs = 14_001, random = 1.0))
    }

    @Test fun aWaitThatCantBeReadOrIsTooLongIsNone() {
        assertNull(BusyRetry.waitMs(answered(429, RetryAfter.Unreadable), tried = 0, waitedMs = 0, random = 0.0))
        assertNull(BusyRetry.waitMs(answered(429, RetryAfter.TooLong), tried = 0, waitedMs = 0, random = 0.0))
        // as the transport reads the headers: a negative number, a word, a number with a unit, a date far off
        for (header in listOf("-5", "soon", "5s", "1e3", "NaN", "Infinity")) assertEquals(header, RetryAfter.Unreadable, RetryAfter.read(null, header, 0))
        assertEquals(RetryAfter.TooLong, RetryAfter.read(null, "3600", 0))
        assertEquals(RetryAfter.TooLong, RetryAfter.read(null, "Fri, 01 Jan 2100 00:00:00 GMT", 0))
        assertEquals("a date already past is now", RetryAfter.Delay(0), RetryAfter.read(null, "Thu, 01 Jan 1970 00:00:00 GMT", 5_000))
        assertEquals("milliseconds first", RetryAfter.Delay(250), RetryAfter.read("250", "9", 0))
    }
}
