// ports: teemoonTests/ConformanceIncidentWarningVectors.swift (iOS v1.2.0; kit incidentwarning 0.5.0: firstSeenKeyRule + the 4 firstSeenKeys,
//        eachFirstSeenKeyThroughTheStore and aSameWindowIncidentIsRecordedSeparately; audit LOW 2026-12-08; iOS release/1.1.2 as 24497927)
//        before it (kit 0.4.0, 31 cases: each incident's firstSeen on this device, null = now; iOS feat/incident-month-per-device)
//        before it (kit 0.3.0, 24 cases; iOS release/1.1.2: d8cf0c01 red, a354747b, 7d073e88 red, 2bc95fd0, 87fd63be red)
//
// Every case runs through the incidents decode (as the app reads index.json) and IncidentWarning.evaluate, with each record's firstSeen
// (this device's record, not part of index.json) as the lookup. The expected results are the kit's,
// written by hand from the rule in iOS; a fixture and this port disagreeing means the fixture wins.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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

class IncidentWarningKitTest {
    private val doc = Json.parseToJsonElement(javaClass.getResourceAsStream("/incidentwarning.json")!!.reader().readText()).jsonObject
    private val cases = doc["vectors"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }

    private fun str(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    private fun list(o: JsonObject, k: String): JsonArray? = o[k]?.takeIf { it !is JsonNull }?.jsonArray

    /** Each incident's firstSeen by page; null = none recorded (reads as now). */
    private fun firstSeen(case: JsonObject): Map<String, Long?> = case["incidents"]!!.jsonArray.associate {
        val i = it.jsonObject
        str(i, "page") to i["firstSeen"]?.takeIf { f -> f !is JsonNull }?.let { f -> Instant.parse(f.jsonPrimitive.content).toEpochMilli() }
    }

    /** (page, incident) by page ascending, read through the index decode; none may be unreadable. */
    private fun records(case: JsonObject): List<Pair<String, AuditIndex.Incident>> {
        val map = JsonObject(case["incidents"]!!.jsonArray.associate {
            val i = it.jsonObject
            str(i, "page") to JsonObject(mapOf("status" to i["status"]!!, "summary" to i["summary"]!!, "scope" to i["scope"]!!, "window" to i["window"]!!))
        })
        val index = JsonObject(mapOf("schema" to JsonPrimitive(1), "images" to JsonObject(emptyMap()), "manifests" to JsonObject(emptyMap()),
            "measured" to JsonArray(emptyList()), "incidents" to map))
        val incidents = AuditIndex.decodeIndex(index.toString().toByteArray())!!.incidents!!
        assertEquals(str(case, "name"), 0, incidents.unreadable)
        return incidents.records.toSortedMap().map { it.key to it.value }
    }

    private class Got(val level: String, val matching: List<Pair<String, Boolean>>, val anyUnplaced: Boolean)

    private fun run(case: JsonObject): Got {
        val records = records(case)
        val chat = case["chat"]!!.jsonObject
        val known = list(chat, "knownImages")?.let { rows ->
            IncidentWarning.KnownImages(
                digests = rows.mapNotNull { it.jsonObject["digest"]?.takeIf { d -> d !is JsonNull }?.jsonPrimitive?.content },
                undigestedRepos = rows.filter { it.jsonObject["digest"] is JsonNull }.map { str(it.jsonObject, "image") })
        }
        val path = list(chat, "pathImages")?.map { ImageRef(str(it.jsonObject, "image"), str(it.jsonObject, "digest")) }
        val seen = firstSeen(case)
        val byIncident = java.util.IdentityHashMap<AuditIndex.Incident, Long?>().apply { records.forEach { put(it.second, seen[it.first]) } }
        val result = IncidentWarning.evaluate(records.map { it.second }, str(chat, "provider"), str(chat, "model"), path, known,
            Instant.parse(str(case, "now")).toEpochMilli(), firstSeen = { byIncident[it] })
        val matched = result.matching.map { m -> records.first { it.second == m.incident }.first to m.unplaced }
        val level = when (result.level) { IncidentWarning.Level.EVERYDAY -> "everyday"; IncidentWarning.Level.EXPERT_ONLY -> "expertOnly"; IncidentWarning.Level.NONE -> "none" }
        return Got(level, matched, result.anyUnplaced)
    }

    @Test fun theKitIsIncidentwarning050WithEveryVector() {
        assertEquals("incidentwarning", str(doc, "fixtureClass"))
        assertEquals("0.5.0", str(doc, "kitVersion"))
        assertEquals("teemoon-ios", str(doc, "sourceOfTruth"))
        assertEquals((1..31).toList(), cases.map { it["number"]!!.jsonPrimitive.int })
    }

    @Test fun everyVectorThroughTheRule() {
        val red = mutableListOf<String>()
        for (case in cases) {
            val want = case["expected"]!!.jsonObject
            val wantMatching = want["matching"]!!.jsonArray.map { str(it.jsonObject, "page") to it.jsonObject["unplaced"]!!.jsonPrimitive.boolean }
            val got = run(case)
            if (got.level != str(want, "level") || got.matching != wantMatching || got.anyUnplaced != want["anyUnplaced"]!!.jsonPrimitive.boolean) {
                red += "${case["number"]} ${case["name"]}: ${got.level} ${got.matching} anyUnplaced=${got.anyUnplaced} want ${str(want, "level")} $wantMatching ${want["anyUnplaced"]}"
            }
        }
        assertTrue("red cases:\n" + red.joinToString("\n"), red.isEmpty())
    }

    // ── the first-seen key (kit 0.5.0) ──

    private val keyCases = doc["vectors"]!!.jsonObject["firstSeenKeys"]!!.jsonArray.map { it.jsonObject }

    /** One firstSeenKeys incident through the index decode, as the app reads index.json. */
    private fun decoded(keyCase: JsonObject): AuditIndex.Incident {
        val i = keyCase["incident"]!!.jsonObject
        val page = str(i, "page")
        val index = JsonObject(mapOf("schema" to JsonPrimitive(1), "images" to JsonObject(emptyMap()), "manifests" to JsonObject(emptyMap()),
            "measured" to JsonArray(emptyList()), "incidents" to JsonObject(mapOf(page to JsonObject(
                mapOf("status" to i["status"]!!, "summary" to i["summary"]!!, "scope" to i["scope"]!!, "window" to i["window"]!!))))))
        val incidents = AuditIndex.decodeIndex(index.toString().toByteArray())!!.incidents!!
        assertEquals(str(keyCase, "name"), 0, incidents.unreadable)
        return incidents.records.getValue(page)
    }

    /** iOS eachFirstSeenKeyThroughTheStore: every case's key, exactly (the live record; same window, other scope; out of order; open). */
    @Test fun eachFirstSeenKeyThroughTheIndexDecode() {
        assertEquals(listOf("the-live-record", "same-window-other-scope", "scope-sorted", "open-window"), keyCases.map { str(it, "name") })
        val red = keyCases.mapNotNull { k ->
            val got = IncidentFirstSeen.key(decoded(k))
            if (got == str(k, "key")) null else "${str(k, "name")}: $got want ${str(k, "key")}"
        }
        assertTrue("red keys:\n" + red.joinToString("\n"), red.isEmpty())
    }

    /** The audit's case: a later incident on the same window keeps its own month (it does not inherit the first one's date). */
    @Test fun aSameWindowIncidentIsRecordedSeparately() {
        val first = decoded(keyCases.first { str(it, "name") == "the-live-record" })
        val later = decoded(keyCases.first { str(it, "name") == "same-window-other-scope" })
        val store = IncidentFirstSeen.Memory()
        IncidentFirstSeen.record(listOf(first), Instant.parse("2026-11-07T00:00:00Z").toEpochMilli(), store)
        IncidentFirstSeen.record(listOf(later), Instant.parse("2026-12-20T00:00:00Z").toEpochMilli(), store)
        assertEquals(Instant.parse("2026-12-20T00:00:00Z").toEpochMilli(), IncidentFirstSeen.ms(later, store))
        assertEquals(Instant.parse("2026-11-07T00:00:00Z").toEpochMilli(), IncidentFirstSeen.ms(first, store))
    }

    /** The kit's live record is the 39eed56 fixture's record (the rule's table is not typed from memory). */
    @Test fun theLiveRecordIsTheFixturesRecord() {
        val index = AuditIndex.decodeIndex(javaClass.getResource("/fixtures/audits_index_incidents_39eed56.json")!!.readBytes())!!
        val fixture = index.incidents!!.records["incidents/2026-11-06-nearai-sglang.md"]!!
        val live = records(cases.first { it["incidents"]!!.jsonArray.any { i -> str(i.jsonObject, "page") == "incidents/2026-11-06-nearai-sglang.md" } })
            .first { it.first == "incidents/2026-11-06-nearai-sglang.md" }.second
        assertEquals(fixture.status, live.status)
        assertEquals(fixture.summary, live.summary)
        assertEquals(fixture.scope, live.scope)
        assertEquals(fixture.window, live.window)
    }
}
