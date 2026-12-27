// ports: teemoonTests/IncidentWarningTests.swift (iOS v1.3.0; theFirstLoadIsRecordedOnceAndNeverOverwritten, aClosedIncidentFirstSeenToday…,
//        theWindowPlusThirtyDaysNoLongerEndsItEarly; iOS feat/incident-month-per-device, kit incidentwarning 0.4.0)
//
// The maintainer 2026-12-08: "The incident screen should stay for a month after launch, not dismiss tomorrow." The month runs from this
// device's first load of the record (review: the first launch of a build whose index contains it), recorded where the index loads.
package ai.teemoon.confidential

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class IncidentFirstSeenTest {
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()
    private val day = 24L * 3600 * 1000

    private fun closed(from: String, to: String) =
        AuditIndex.Incident("closed", "s", listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window(from, to), null)

    private fun body(vararg records: Pair<String, AuditIndex.Incident>): ByteArray {
        val incidents = records.joinToString(",") { (page, i) ->
            """"$page":{"status":"${i.status}","summary":"s","scope":[{"kind":"provider","id":"nearai"}],"window":{"from":"${i.window.from}","to":${i.window.to?.let { "\"$it\"" } ?: "null"}}}"""
        }
        return """{"schema":1,"images":{},"manifests":{},"measured":[],"incidents":{$incidents}}""".encodeToByteArray()
    }

    private class SnapshotStore(var bytes: ByteArray?, var at: Long?) : AuditIndex.Store {
        override fun loadIndex() = bytes
        override fun loadFetchedAtMs() = at
        override fun save(index: ByteArray, fetchedAtMs: Long) { bytes = index; at = fetchedAtMs }
    }

    // ── the rule ──

    /** A closed incident whose window ended 60 days ago, first loaded today: everyday for the month that starts now, then expert only. */
    @Test fun aClosedIncidentFirstSeenTodayStaysEverydayForThirtyDaysThenEnds() {
        val incident = closed("2026-10-07", "2026-10-09")
        val today = ms("2026-12-08T12:00:00Z")
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, today, firstSeenMs = today))
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, today + 29 * day, firstSeenMs = today))
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, IncidentWarning.level(incident, today + 30 * day, firstSeenMs = today))
        // first seen 31 days ago: its month is over
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, IncidentWarning.level(incident, today, firstSeenMs = today - 31 * day))
    }

    /** First seen during the window: the window's own 30 days still hold, never shortened. */
    @Test fun theWindowPlusThirtyDaysNoLongerEndsItEarly() {
        val incident = closed("2026-11-06", "2026-11-08")
        val seen = ms("2026-11-07T00:00:00Z")
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, ms("2026-12-09T11:59:59Z"), seen))
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, IncidentWarning.level(incident, ms("2026-12-09T12:00:00Z"), seen))
        // seen on 2026-12-08, one day before the window's month ends: the device's month wins
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, ms("2026-12-20T00:00:00Z"), ms("2026-12-08T00:00:00Z")))
    }

    /** No record (and nowhere to record one): reads as first seen now, so a closed record the device has never shown warns. */
    @Test fun aMissingRecordReadsAsNow() {
        val incident = closed("2026-09-01", "2026-09-02")
        val now = ms("2027-06-01T00:00:00Z")
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, now, firstSeenMs = null))
        assertNull("no device store installed: nothing recorded", IncidentFirstSeen.ms(incident, store = null))
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, now, IncidentFirstSeen.ms(incident, store = null)))
    }

    /** Open stays everyday whatever its first load. */
    @Test fun openIsEverydayWhateverItsFirstLoad() {
        val open = AuditIndex.Incident("open", "s", listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window("2026-01-01", null), null)
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(open, ms("2027-06-01T00:00:00Z"), ms("2026-01-01T00:00:00Z")))
    }

    // ── the recorder ──

    @Test fun theKeyIsIOSs() {
        assertEquals("incidentFirstSeen.provider:nearai|2026-11-06|2026-11-08", IncidentFirstSeen.key(closed("2026-11-06", "2026-11-08")))
        val open = AuditIndex.Incident("open", null, emptyList(), AuditIndex.Incident.Window("2026-11-20", null), null)
        assertEquals("incidentFirstSeen.|2026-11-20|open", IncidentFirstSeen.key(open))
    }

    /** The first load (the saved snapshot) records now; a later fetch of the same record never overwrites it; a new record gets its own. */
    @Test fun theFirstLoadIsRecordedOnceAndNeverOverwritten() = runTest {
        val a = "incidents/a.md" to closed("2026-11-06", "2026-11-08")
        val b = "incidents/b.md" to closed("2026-11-20", "2026-11-21")
        val seen = IncidentFirstSeen.Memory()
        var now = ms("2026-12-08T09:00:00Z")
        val snapshot = SnapshotStore(body(a), now - 2 * day)   // older than the TTL: the launch also fetches
        val idx = AuditIndex(fetch = { AuditIndex.Reply(200, body(a, b)) }, store = snapshot, nowMs = { now }, firstSeen = { seen })
        idx.loadIfNeeded(this)
        // the snapshot path, synchronously
        assertEquals(ms("2026-12-08T09:00:00Z"), IncidentFirstSeen.ms(a.second, seen))
        now += 3_600_000
        advanceUntilIdle()
        // the fetch path: a is kept, b is new
        assertEquals(ms("2026-12-08T09:00:00Z"), IncidentFirstSeen.ms(a.second, seen))
        assertEquals(ms("2026-12-08T10:00:00Z"), IncidentFirstSeen.ms(b.second, seen))
        // a relaunch a week later, from the snapshot then a fetch: nothing moves
        now += 7 * day
        val relaunch = AuditIndex(fetch = { AuditIndex.Reply(200, body(a, b)) }, store = SnapshotStore(body(a, b), now - 2 * day), nowMs = { now }, firstSeen = { seen })
        relaunch.loadIfNeeded(this); advanceUntilIdle()
        assertEquals(ms("2026-12-08T09:00:00Z"), IncidentFirstSeen.ms(a.second, seen))
        assertEquals(ms("2026-12-08T10:00:00Z"), IncidentFirstSeen.ms(b.second, seen))
    }

    /** The default store is the device's, read at load time: an index built before the app installs it still records there. */
    @Test fun theIndexRecordsIntoTheDeviceStoreByDefault() = runTest {
        val a = "incidents/a.md" to closed("2026-11-06", "2026-11-08")
        val before = IncidentFirstSeen.store
        try {
            val idx = AuditIndex(fetch = { AuditIndex.Reply(200, body(a)) }, nowMs = { 42L })
            val seen = IncidentFirstSeen.Memory()
            IncidentFirstSeen.store = seen
            idx.refresh()
            assertEquals(42L, IncidentFirstSeen.ms(a.second, seen))
            assertEquals(42L, IncidentFirstSeen.device(a.second))
        } finally { IncidentFirstSeen.store = before }
    }
}
