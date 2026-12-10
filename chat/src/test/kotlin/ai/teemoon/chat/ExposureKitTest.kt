// ports: teemoonTests/ConformanceExposureVectors.swift (iOS v1.2.0; kit 0.4.0: 25 cases; an open record marks up to now, case 23 marks [0,1,2,3], case 25; the store-path test is Android's own)
// ports: teemoonTests/ConformanceExposureVectors.swift (iOS v1.2.0; kit 0.3.0: cases 23-24 and expectedWording; everyWordingCaseTakesTheRightWording)
// ports: teemoonTests/ConformanceExposureVectors.swift (iOS v1.2.0; conformance/exposure.json kit 0.2.0, 22 vectors; iOS feature/exposure-filter)
//
// conformance/vendor/exposure.json, byte for byte iOS's (kit 0.3.0; 0.2.0 was 12919d94): every case runs through the incidents decode (so an
// unreadable record is dropped and counted, as in the app) and IncidentExposure. Expected outputs are the kit's, written by hand
// from the rule in iOS; a fixture and this port disagreeing means the fixture wins.
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ExposureKitTest {
    private val doc = Json.parseToJsonElement(javaClass.getResourceAsStream("/exposure.json")!!.reader().readText()).jsonObject
    private val cases = doc["vectors"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }

    private fun ms(s: String) = Instant.parse(s).toEpochMilli()

    /** The case's incidents as index.json carries them, through the app's own decode. */
    private fun decode(case: JsonObject): AuditIndex.Incidents {
        val records = JsonObject(case["incidents"]!!.jsonArray.withIndex().associate { (i, r) -> "incidents/$i.md" to r })
        val index = JsonObject(mapOf("schema" to JsonPrimitive(1), "images" to JsonObject(emptyMap()), "manifests" to JsonObject(emptyMap()),
            "measured" to JsonArray(emptyList()), "incidents" to records))
        return AuditIndex.decodeIndex(index.toString().toByteArray())!!.incidents!!
    }

    private fun turns(chat: JsonObject) = chat["messages"]!!.jsonArray.map {
        val m = it.jsonObject
        IncidentExposure.Turn(m["role"]!!.jsonPrimitive.content, ms(m["timestamp"]!!.jsonPrimitive.content), m["isE2EE"]!!.jsonPrimitive.boolean)
    }

    private fun exposure(chat: JsonObject, incidents: AuditIndex.Incidents, nowMs: Long) =
        IncidentExposure.exposure(turns(chat), incidents.records.values, nowMs)

    @Test fun theKitIsExposure040With25Cases() {
        assertEquals("exposure", doc["fixtureClass"]!!.jsonPrimitive.content)
        assertEquals("0.4.0", doc["kitVersion"]!!.jsonPrimitive.content)
        assertEquals("teemoon-ios", doc["sourceOfTruth"]!!.jsonPrimitive.content)
        assertEquals(25, cases.size)
        assertEquals((1..25).toList(), cases.map { it["number"]!!.jsonPrimitive.int }.sorted())
    }

    /**
     * Kit 0.3.0 (iOS, audit 2026-11-26): open = status != "closed" OR no end date, and the copy follows the record. Every case
     * with expectedWording takes it through IncidentExposureCopy's entry points (qualifier, divider, emptyState), open ones naming
     * window.from's day; cases 23 (open with an end) and 24 (open, no end) must both be open.
     */
    @Test fun everyWordingCaseTakesTheRightWording() {
        val wording = cases.filter { it["expectedWording"] != null }
        assertTrue(listOf(23, 24, 25).all { n -> wording.any { it["number"]!!.jsonPrimitive.int == n } })
        for (case in wording) {
            val label = "${case["number"]} ${case["name"]}"
            val incident = decode(case).records.values.first()
            val open = case["expectedWording"]!!.jsonPrimitive.content == "open"
            assertEquals(label, open, ai.teemoon.confidential.IncidentNotice.isOpen(incident))
            val first = IncidentExposureCopy.dates(AuditIndex.Incident.Window(incident.window.from, null))
            val dated = IncidentExposureCopy.dates(incident.window)
            assertEquals(label, if (open) IncidentExposureCopy.openDivider(first) else IncidentExposureCopy.divider(dated), IncidentExposureCopy.divider(incident))
            assertEquals(label, if (open) IncidentExposureCopy.openQualifier(first) else IncidentExposureCopy.qualifier(dated), IncidentExposureCopy.qualifier(incident))
            assertEquals(label, if (open) IncidentExposureCopy.openEmptyState(first) else IncidentExposureCopy.emptyState(ai.teemoon.confidential.IncidentNotice.dates(incident, short = true)), IncidentExposureCopy.emptyState(incident))
        }
        // case 23 names the first day only, never "6–8"
        val c23 = decode(cases.first { it["number"]!!.jsonPrimitive.int == 23 }).records.values.first()
        assertEquals("messages above may have been seen during the near.ai incident that began 6 november and isn't over", IncidentExposureCopy.divider(c23))
    }

    @Test fun everyCaseGivesItsExposureOrFilter() {
        val red = mutableListOf<String>()
        for (case in cases) {
            val label = "${case["number"]} ${case["name"]}"
            val now = ms(case["now"]?.jsonPrimitive?.content ?: "2026-11-25T12:00:00Z")
            val incidents = decode(case)
            val unreadable = case["expectedUnreadableIncidents"]?.jsonPrimitive?.int ?: 0   // absent means 0
            if (incidents.unreadable != unreadable) red += "$label unreadable ${incidents.unreadable} want $unreadable"
            if (case["number"]!!.jsonPrimitive.int == 17) {
                // Vector 17 has its own shape: {store, expectedFilter{count, qualifiedEmpty}} instead of {chat, expected}.
                val filter = IncidentExposure.filter(case["store"]!!.jsonArray.map { exposure(it.jsonObject, incidents, now) })
                val want = case["expectedFilter"]!!.jsonObject
                if (filter.count != want["count"]!!.jsonPrimitive.int || filter.qualifiedEmpty != want["qualifiedEmpty"]!!.jsonPrimitive.boolean) {
                    red += "$label filter $filter want $want"
                }
                continue
            }
            val got = exposure(case["chat"]!!.jsonObject, incidents, now)
            val want = case["expected"]!!.jsonObject
            val wantMarked = want["marked"]!!.jsonArray.map { it.jsonPrimitive.int }
            if (got.affected != want["affected"]!!.jsonPrimitive.boolean || got.marked != wantMarked) red += "$label -> $got want affected=${want["affected"]} marked=$wantMarked"
        }
        assertTrue("red cases:\n" + red.joinToString("\n"), red.isEmpty())
    }

    /**
     * The same cases through the Android rows: each message becomes a MessageEntity with the id its origin gives it (an import key
     * or "m-<n>"), the rows are handed over in TIMESTAMP order (the store's order), and [IncidentExposure.turns] must put them back
     * in conversation order, so the kit's expected indices hold. The kit says imported rows go first; this is the proof they do.
     */
    @Test fun storedRowsInTimestampOrderComeBackInConversationOrder() {
        val red = mutableListOf<String>()
        for (case in cases) {
            val chat = case["chat"]?.jsonObject ?: continue
            val msgs = chat["messages"]!!.jsonArray.map { it.jsonObject }
            val entities = msgs.mapIndexed { i, m ->
                val imported = m["imported"]!!.jsonPrimitive.boolean
                MessageEntity(id = if (imported) "near:c:$i" else "m-$i", threadId = "t", role = m["role"]!!.jsonPrimitive.content, content = "",
                    timestamp = ms(m["timestamp"]!!.jsonPrimitive.content), isE2EE = m["isE2EE"]!!.jsonPrimitive.boolean)
            }
            val now = ms(case["now"]!!.jsonPrimitive.content)
            val incidents = decode(case).records.values
            val viaStore = IncidentExposure.exposure(IncidentExposure.turns(entities.sortedBy { it.timestamp }), incidents, now)
            val direct = IncidentExposure.exposure(turns(chat), incidents, now)
            if (viaStore != direct) red += "${case["number"]} ${case["name"]}: via rows $viaStore, in order $direct"
        }
        assertTrue("red cases:\n" + red.joinToString("\n"), red.isEmpty())
    }

    /**
     * Kit 0.4.0 (iOS, audit 2026-11-26): an open record marks up to now whatever its window.to says. The store is asked first:
     * [ExposureFilter.windows] feeds [ChatRepository.exposureCandidates], and a chat it doesn't return is never marked. So every chat case
     * runs through the store (the rows saved, handed back in timestamp order), and case 25, whose only sealed send is after window.to,
     * is found by the store and marked by the rule. Before the fix the window stopped at window.to: the store skipped the chat.
     */
    @Test fun everyCaseGivesItsMarksThroughTheStoreQuery() {
        val red = mutableListOf<String>()
        for (case in cases) {
            val chat = case["chat"]?.jsonObject ?: continue
            val dao = ListChatDao()
            val msgs = chat["messages"]!!.jsonArray.map { it.jsonObject }
            kotlinx.coroutines.runBlocking {
                dao.upsertThread(ThreadEntity(id = "t", title = null, timestamp = 0))
                msgs.forEachIndexed { i, m ->
                    val imported = m["imported"]!!.jsonPrimitive.boolean
                    dao.upsertMessage(MessageEntity(id = if (imported) "near:c:$i" else "m-$i", threadId = "t", role = m["role"]!!.jsonPrimitive.content, content = "",
                        timestamp = ms(m["timestamp"]!!.jsonPrimitive.content), isE2EE = m["isE2EE"]!!.jsonPrimitive.boolean))
                }
            }
            val now = ms(case["now"]!!.jsonPrimitive.content)
            val incidents = decode(case).records.filterValues { IncidentExposure.matchesStoredHistory(it) }
            val found = kotlinx.coroutines.runBlocking { ChatRepository(dao).exposureCandidates(ExposureFilter.windows(incidents, now)) }
            val rows = found["t"]
            val got = if (rows == null) IncidentExposure.Result.UNMARKED else IncidentExposure.exposure(IncidentExposure.turns(rows), incidents.values, now)
            val want = case["expected"]!!.jsonObject
            val wantMarked = want["marked"]!!.jsonArray.map { it.jsonPrimitive.int }
            if (got.affected != want["affected"]!!.jsonPrimitive.boolean || got.marked != wantMarked) red += "${case["number"]} ${case["name"]} -> $got want marked=$wantMarked"
        }
        assertTrue("red cases:\n" + red.joinToString("\n"), red.isEmpty())
    }
}
