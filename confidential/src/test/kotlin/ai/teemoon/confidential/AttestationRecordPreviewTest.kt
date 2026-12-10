// ports: teemoonTests/AttestationRecordTests.swift (iOS v1.2.0; previewRecordsAreStampedWhenRead; Android has the same stale-fixture trap: `by lazy` froze fetchedAt)
//
// The full gate on iOS (1.1.2) failed ~30 tests that pass alone: the host ran for 2 h, `.preview` was first read early and its `fetchedAt` stayed at that
// moment, so every later test read a record past ATTESTATION_MAX_AGE (T5: stale, refetch in flight). Android's `AttestationRecord.preview` was `by lazy` with
// `Instant.now()`: the same trap, so a long JVM (a stalled host, a long test class order) would age the fixture the same way. It is computed, stamped when read.
package ai.teemoon.confidential

import org.junit.Assert.assertTrue
import org.junit.Test

class AttestationRecordPreviewTest {
    /** A preview record is stamped when it is read, or a fixture's verdict depends on how long the suite has run. */
    @Test fun previewRecordsAreStampedWhenRead() {
        val preview = AttestationRecord.preview.fetchedAt; val degraded = AttestationRecord.previewDegraded.fetchedAt
        Thread.sleep(20)
        assertTrue(AttestationRecord.preview.fetchedAt > preview)
        assertTrue(AttestationRecord.previewDegraded.fetchedAt > degraded)
    }
}
