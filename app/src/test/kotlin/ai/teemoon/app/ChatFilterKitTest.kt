// ports: teemoonTests/ConformanceChatFilterVectors.swift (iOS v1.2.0; iOS on release/1.1.2; kit chatfilter 0.2.0: filter and expected `link`,
// expected `emptyResult`, case 2 renamed exposed-not-nearai-user, cases 6-8, and the exposureShown table)
//
// conformance/vendor/chatfilter.json, byte for byte iOS's (sha256 ab666a0d…fa02f on both sides). Until 0.2.0 this repo held no copy:
// ChatFilterTest ran from the kit proposal. A predicate is not serialisable, so a vector states it by the thread ids it keeps. Expected values
// are iOS's, written by hand from the rule; a fixture and this port disagreeing means the fixture wins.
package ai.teemoon.app

import ai.teemoon.chat.ChatFilter
import ai.teemoon.chat.ChatFilters
import ai.teemoon.chat.ExposureFilter
import ai.teemoon.chat.Link
import ai.teemoon.chat.ThreadEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.MessageDigest

class ChatFilterKitTest {
    private val bytes by lazy { ChatFilterKitTest::class.java.getResourceAsStream("/chatfilter.json")!!.readBytes() }
    private val doc by lazy { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }
    private val vectors by lazy { doc.getValue("vectors").jsonObject }
    private val cases by lazy { vectors.getValue("cases").jsonArray.map { it.jsonObject } }
    private val shownCases by lazy { vectors.getValue("exposureShown").jsonArray.map { it.jsonObject } }

    private fun str(e: JsonElement?): String? = if (e == null || e is JsonNull) null else e.jsonPrimitive.content
    private fun ids(e: JsonElement?) = e!!.jsonArray.map { it.jsonPrimitive.content }
    private fun link(e: JsonElement?): Link? = (e as? JsonObject)?.let { Link(str(it["label"])!!, str(it["url"])!!) }

    private fun filter(f: JsonObject): ChatFilter {
        val keeps = ids(f["keeps"]).toSet(); val sw = f.getValue("shownWhen").jsonObject
        return ChatFilter(f.getValue("id").jsonPrimitive.content, f.getValue("label").jsonPrimitive.content, predicate = { it.id in keeps },
            count = f.getValue("count").jsonPrimitive.int, shownWhen = { active -> sw.getValue(if (active) "active" else "inactive").jsonPrimitive.boolean },
            qualifier = str(f["qualifier"]), link = link(f["link"]), warn = f.getValue("warn").jsonPrimitive.boolean,
            offersDeleteAll = f.getValue("offersDeleteAll").jsonPrimitive.boolean)
    }

    @Test fun theKitIsChatfilter020IOSsBytes() {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("chatfilter.json sha256 (iOS)", "ab666a0da187379f64fdc5295479073522aad3c95da80a87da731591e8cfa02f", sha)
        assertEquals("chatfilter", doc.getValue("fixtureClass").jsonPrimitive.content)
        assertEquals("0.2.0", doc.getValue("kitVersion").jsonPrimitive.content)
        assertEquals(8, cases.size)
        assertEquals(8, shownCases.size)
    }

    @Test fun everyCaseResolvesAsTheRuleSays() {
        for (c in cases) {
            val name = c.getValue("name").jsonPrimitive.content
            val e = c.getValue("expected").jsonObject
            val filters = c.getValue("filters").jsonArray.map { filter(it.jsonObject) }
            val activeId = str(c["activeId"])
            val threads = ids(c["threads"]).mapIndexed { i, id -> ThreadEntity(id, timestamp = i.toLong()) }
            assertEquals(name, str(e["resolvedActiveId"]), ChatFilters.resolve(filters, activeId))
            assertEquals(name, ids(e["shownIds"]), ChatFilters.shown(filters, activeId).map { it.id })
            assertEquals(name, e.getValue("rowShown").jsonPrimitive.boolean, ChatFilters.rowShown(filters, activeId))
            assertEquals(name, ids(e["listed"]), ChatFilters.apply(threads, ChatFilters.active(filters, activeId)).map { it.id })
            val bar = ChatFilterBar(filters, activeId)
            assertEquals(name, str(e["qualifier"]), bar.qualifier)
            assertEquals(name, link(e["link"]), bar.link)
            assertEquals(name, e.getValue("emptyResult").jsonPrimitive.boolean, bar.emptyResult(threads))
            assertEquals(name, e.getValue("deleteOffered").jsonPrimitive.boolean, bar.deleteOffered)
            assertEquals(name, e.getValue("rowShown").jsonPrimitive.boolean, bar.buttonShown)
        }
    }

    /** The vectors' exposure strings are what production hands the list for the fixture incident, word for word. */
    @Test fun theExposureFilterIsTheVectorsFirstInstance() {
        val f = TrustUi112Fixtures
        val incidents = ExposureFilter.incidents(f.audit())
        val now = f.NOW.toEpochMilli()
        val none = ExposureFilter.state(incidents, emptyMap(), nearaiUser = false, nowMs = now)
        val nearaiNone = ExposureFilter.state(incidents, emptyMap(), nearaiUser = true, nowMs = now)
        val named = none.qualifier!!
        val marked = ExposureFilter.State(mapOf("t1" to named), named, onList = true, reachableFromExpert = true, nearaiUser = true)
        // vectors by the case that carries each: 1 marked, 3 none (not a near.ai user), 7 none (near.ai user)
        val byCase = mapOf(1 to marked, 3 to none, 7 to nearaiNone)
        for ((number, state) in byCase) {
            val vector = filter(cases.first { it.getValue("number").jsonPrimitive.int == number }.getValue("filters").jsonArray.first().jsonObject)
            val actual = state.chatFilter()
            assertEquals("case $number", vector.id, actual.id); assertEquals(ExposureFilter.CHAT_FILTER_ID, actual.id)
            assertEquals("case $number", vector.label, actual.label)
            assertEquals("case $number", vector.count, actual.count)
            assertEquals("case $number", vector.qualifier, actual.qualifier)
            assertEquals("case $number", vector.link, actual.link)
            assertEquals("case $number", vector.warn, actual.warn)
            assertEquals("case $number", vector.offersDeleteAll, actual.offersDeleteAll)
            assertEquals("case $number", vector.shownWhen(false), actual.shownWhen(false))
            assertEquals("case $number", vector.shownWhen(true), actual.shownWhen(true))
            val threads = listOf("t1", "t2", "t3").mapIndexed { i, id -> ThreadEntity(id, timestamp = i.toLong()) }
            assertEquals("case $number", ChatFilters.apply(threads, vector).map { it.id }, ChatFilters.apply(threads, actual).map { it.id })
        }
    }

    /** The exposure filter's offer, per the kit's exposureShown table (the maintainer, pm 2026-12-06 12:30). */
    @Test fun theExposureFilterIsOfferedAsTheKitSays() {
        val f = TrustUi112Fixtures
        val named = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, nowMs = f.NOW.toEpochMilli()).qualifier!!
        for (c in shownCases) {
            val name = c.getValue("name").jsonPrimitive.content
            fun flag(k: String) = c.getValue(k).jsonPrimitive.boolean
            val filtering = flag("filtering")
            val user = ExposureFilter.isNearAIUser(flag("nearaiConfigured"), flag("sealedHistory"), flag("importedHistory"))
            val byChat = (0 until c.getValue("marked").jsonPrimitive.int).associate { "c$it" to named }
            val state = ExposureFilter.State(byChat, if (flag("incidentPublished")) named else null, onList = flag("everyday"),
                reachableFromExpert = flag("incidentPublished"), nearaiUser = user)
            assertEquals(name, flag("shown"), state.chipsShown(filtering))
            assertEquals(name, flag("shown"), state.chatFilter().shownWhen(filtering))
        }
    }

    @Test fun theKitHasNoLinkOnAFilterWithoutAQualifier() {
        assertNull(filter(cases.first { it.getValue("name").jsonPrimitive.content == "two-filters-fixture-active" }.getValue("filters").jsonArray[1].jsonObject).link)
    }

}
