// protects (security review of, F6): how a service's retry hint is read ([RetryAfter]), as near.ai's inference SDK reads it. near.ai's own
// endpoints use it (AttestationService, until step 5 of docs/SDK_ADOPTION.md); AMD's and Intel's hints are the SDK's to read.
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Test

class RetryAfterTest {
    /** Retry-After-Ms first, then Retry-After in seconds (a fraction allowed) or as an HTTP date; over two minutes: don't retry. */
    @Test fun retryHintsAreReadAsUpstreamReadsThem() {
        val now = 1_797_498_480_000L
        assertEquals(RetryAfter.Delay(1_500), RetryAfter.read("1500", "9", now))
        assertEquals(RetryAfter.Delay(2_500), RetryAfter.read(null, "2.5", now))
        assertEquals(RetryAfter.Delay(9_000), RetryAfter.read("-1", "9", now))
        assertEquals(RetryAfter.Delay(9_000), RetryAfter.read("soon", "9", now))
        val at = java.time.Instant.ofEpochMilli(now + 30_000).atZone(java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        assertEquals(RetryAfter.Delay(30_000), RetryAfter.read(null, at, now))
        assertEquals(RetryAfter.TooLong, RetryAfter.read(null, "121", now))
        assertEquals(RetryAfter.TooLong, RetryAfter.read("120001", null, now))
        assertEquals(RetryAfter.Absent, RetryAfter.read(null, null, now))
        // there but unreadable: not retried
        assertEquals(RetryAfter.Unreadable, RetryAfter.read("", "later", now))
    }
}
