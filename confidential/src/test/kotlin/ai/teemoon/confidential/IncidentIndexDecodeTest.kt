// ports: teemoonTests/IncidentExposureTests.swift (iOS v1.2.0; IncidentIndexDecodeTests; iOS feature/exposure-filter 1f8e88a2 -> 49259b8d -> 12919d94)
//        teemoonTests/Fixtures/audits_index_incidents_39eed56.json (byte for byte)
// The incidents part of audits index.json: the exposure filter's input (1.1.2 spec INCIDENT_EXPOSURE_FILTER). No new host: the same index Android already fetches.
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentIndexDecodeTest {
    private fun decode(json: String) = AuditIndex.decodeIndex(json.toByteArray())!!

    /** Built from teemoonai/audits 39eed56 index.json: its `incidents` record verbatim, the other keys emptied. */
    @Test fun decodesTheLiveIncidentRecord() {
        val index = AuditIndex.decodeIndex(javaClass.getResource("/fixtures/audits_index_incidents_39eed56.json")!!.readBytes())!!
        val records = index.incidents!!.records
        assertEquals(1, records.size)
        val incident = records["incidents/2026-11-06-nearai-sglang.md"]!!
        assertEquals("closed", incident.status)
        assertEquals(listOf(AuditIndex.Incident.Scope("provider", "nearai")), incident.scope)
        assertEquals(AuditIndex.Incident.Window("2026-11-06", "2026-11-08"), incident.window)
        assertTrue(incident.summary!!.startsWith("Between 6 and 8 November 2026"))
        assertEquals("https://near.ai/blog/security-incident-report-sglang-vulnerability", incident.sources!!.first())
        assertEquals(7, incident.sources.size)
    }

    @Test fun anIndexWithoutIncidentsStillDecodes() {
        assertNull(decode("""{"schema":1,"images":{},"manifests":{},"measured":[]}""").incidents)
    }

    @Test fun anOpenIncidentDecodesWithANullEnd() {
        val index = decode("""{"schema":1,"images":{},"manifests":{},"measured":[],"incidents":{"incidents/x.md":
              {"status":"open","summary":"s","scope":[{"kind":"provider","id":"nearai"}],"window":{"from":"2026-11-20","to":null},"sources":[]}}}""")
        assertEquals(AuditIndex.Incident.Window("2026-11-20", null), index.incidents!!.records["incidents/x.md"]!!.window)
    }

    @Test fun aMalformedRecordIsDroppedNotTheIndex() {
        val index = decode("""{"schema":1,"images":{"r":["aa"]},"manifests":{},"measured":[],"incidents":{
              "incidents/bad.md":{"status":"open","scope":"nearai"},
              "incidents/good.md":{"status":"closed","scope":[{"kind":"provider","id":"nearai"}],"window":{"from":"2026-11-06","to":"2026-11-08"}}}}""")
        assertEquals(listOf("aa"), index.images["r"])
        assertEquals(listOf("incidents/good.md"), index.incidents!!.records.keys.sorted())
        assertEquals(1, index.incidents.unreadable)
    }

    /** Audit 2026-11-25: a bound that is neither a date nor an ISO instant makes the record unreadable, never "matches nothing". */
    @Test fun anUnreadableWindowBoundDropsTheRecordAndIsCounted() {
        fun decodeWindow(window: String) = decode("""{"schema":1,"images":{},"manifests":{},"measured":[],"incidents":{
                  "incidents/x.md":{"status":"closed","scope":[{"kind":"provider","id":"nearai"}],"window":$window},
                  "incidents/good.md":{"status":"closed","scope":[{"kind":"provider","id":"nearai"}],"window":{"from":"2026-11-06","to":"2026-11-08"}}}}""").incidents!!
        for (bad in listOf("""{"from":"not-a-date","to":"2026-11-08"}""", """{"from":"2026-11-06","to":"soon"}""",
            """{"from":"6 Nov","to":null}""", """{"from":"","to":"2026-11-08"}""")) {
            val incidents = decodeWindow(bad)
            assertEquals(bad, listOf("incidents/good.md"), incidents.records.keys.sorted())
            assertEquals(bad, 1, incidents.unreadable)
        }
        for (good in listOf("""{"from":"2026-11-06","to":null}""", """{"from":"2026-11-06T03:00:00Z","to":"2026-11-06T04:00:00Z"}""", """{"from":"2026-11-06"}""")) {
            val incidents = decodeWindow(good)
            assertEquals(good, 2, incidents.records.size)
            assertEquals(good, 0, incidents.unreadable)
        }
    }

    @Test fun incidentsOfTheWrongShapeLeaveTheIndex() {
        val index = decode("""{"schema":1,"images":{"r":["aa"]},"manifests":{},"measured":[],"incidents":["oops"]}""")
        assertEquals(listOf("aa"), index.images["r"])
        assertTrue(index.incidents!!.records.isEmpty())
        assertEquals(0, index.incidents.unreadable)
    }

    @Test fun theBoundParserReadsDatesAndInstantsOnly() {
        val day = AuditIndex.Incident.Window.bound("2026-11-06") as AuditIndex.Incident.Window.Bound.Day
        assertEquals(1793923200000L, day.midnightUtcMs)
        assertEquals(1793934000000L, (AuditIndex.Incident.Window.bound("2026-11-06T03:00:00Z") as AuditIndex.Incident.Window.Bound.Instant).ms)
        assertEquals(1793934000000L, (AuditIndex.Incident.Window.bound("2026-11-06T12:00:00+09:00") as AuditIndex.Incident.Window.Bound.Instant).ms)
        for (bad in listOf("2026-13-01", "2026-11-06T03:00:00", "2026-11-06T03:00:00.5Z", "6 Nov", "")) assertNull(bad, AuditIndex.Incident.Window.bound(bad))
        assertNotNull(AuditIndex.Incident.Window.bound("2026-02-28"))
    }
}
