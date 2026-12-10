// ports: teemoonTests/ExposureFilterTests.swift (iOS v1.2.0; the show rule, the link, isNearAIUser, the store's answer; iOS merge 4631e8f7)
// android leads (1.1.2 exposure filter UI, 4A / D1 / Q1): iOS ports these tests with ExposureFilter.kt.
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentFirstSeen
import ai.teemoon.confidential.IncidentNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ExposureFilterTest {
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()
    private val nearai = listOf(AuditIndex.Incident.Scope("provider", "nearai"))
    private fun incident(status: String = "closed", from: String = "2026-11-06", to: String? = "2026-11-08", scope: List<AuditIndex.Incident.Scope> = nearai) =
        AuditIndex.Incident(status, "summary", scope, AuditIndex.Incident.Window(from, to), null)
    private fun audit(vararg r: Pair<String, AuditIndex.Incident>) =
        AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList(), incidents = AuditIndex.Incidents(mapOf(*r))))

    private fun msg(id: String, thread: String, role: String, at: String, sealed: Boolean) = MessageEntity(id, thread, role, "x", ms(at), isE2EE = sealed)
    /** t1: a sealed turn inside the window, then a later one. t2: plain inside the window. t3: sealed, after the window. */
    private val chats = mapOf(
        "t1" to listOf(msg("m-1", "t1", "user", "2026-11-07T09:00:00Z", true), msg("a-1", "t1", "assistant", "2026-11-07T09:00:20Z", true),
            msg("m-2", "t1", "user", "2026-11-24T09:00:00Z", true), msg("a-2", "t1", "assistant", "2026-11-24T09:00:10Z", true)),
        "t2" to listOf(msg("m-3", "t2", "user", "2026-11-07T10:00:00Z", false), msg("a-3", "t2", "assistant", "2026-11-07T10:00:10Z", false)),
        "t3" to listOf(msg("m-4", "t3", "user", "2026-11-20T10:00:00Z", true), msg("a-4", "t3", "assistant", "2026-11-20T10:00:10Z", true)),
    )
    private val live = "incidents/2026-11-06-nearai-sglang.md" to incident()

    @Test fun theFilterCountsTheMarkedChats() {
        val s = ExposureFilter.state(ExposureFilter.incidents(audit(live)), chats, nearaiUser = true, ms("2026-11-26T12:00:00Z"))
        assertEquals(setOf("t1"), s.marked)
        assertEquals(1, s.count)
        assertEquals(IncidentExposure.Filter.Affected(1), s.filter)
        assertEquals("6–8 november", s.qualifier!!.dates)
        assertEquals("6–8 november", s.byChat.getValue("t1").dates)
        assertEquals("https://github.com/teemoonai/audits/blob/main/incidents/2026-11-06-nearai-sglang.md", s.qualifier.url)
        assertTrue(s.badge("t1", filtering = false))
        assertFalse("an unmarked chat carries no capsule", s.badge("t2", filtering = false))
    }

    /** Nothing marked is the qualified empty state, never a plain "none". */
    @Test fun nothingMarkedIsTheQualifiedEmpty() {
        val s = ExposureFilter.state(ExposureFilter.incidents(audit(live)), mapOf("t2" to chats.getValue("t2")), nearaiUser = true, ms("2026-11-26T12:00:00Z"))
        assertEquals(0, s.count)
        assertTrue(s.filter.qualifiedEmpty)
        assertTrue("opened filtered from the expert row, the qualified empty state still shows", s.chipsShown(filtering = true))
    }

    /** The chip shows with one marked chat or more. */
    @Test fun theChipShowsFromOneMarkedChat() {
        val s = ExposureFilter.state(ExposureFilter.incidents(audit(live)), chats, nearaiUser = true, ms("2026-11-26T12:00:00Z"))
        assertEquals(1, s.count)
        assertTrue(s.chipsShown(filtering = false))
    }

    /** Q1: after window.to + 30 days the capsules leave the list; the filter stays for a near.ai user (iOS, 2026-12-06 rule). */
    @Test fun afterTheWarningTheCapsulesLeaveTheFilterStays() {
        val during = ExposureFilter.state(ExposureFilter.incidents(audit(live)), chats, nearaiUser = true, ms("2026-12-08T00:00:00Z"), seenLongAgo)
        assertTrue(during.onList)
        val after = ExposureFilter.state(ExposureFilter.incidents(audit(live)), chats, nearaiUser = true, ms("2026-12-10T00:00:00Z"), seenLongAgo)
        assertFalse(after.onList)
        assertTrue("a near.ai user can still ask whether a chat was exposed", after.chipsShown(filtering = false))
        assertFalse(after.badge("t1", filtering = false))
        assertTrue("reachable from the expert view's incidents row", after.reachableFromExpert)
        assertTrue("opened from there, the chips show", after.chipsShown(filtering = true))
        assertEquals(setOf("t1"), after.marked)
    }

    /** Seen long ago (kit 0.4.0): the window's own 30 days, as these tests were written. */
    private val seenLongAgo: (AuditIndex.Incident) -> Long? = { 0L }
    private val day = 24L * 3600 * 1000

    /**
     * One rule, one first-seen: the trust notice (IncidentNotice, which feeds the card, the band, the sheet and the expert row) and the
     * list's capsules ([ExposureFilter.State.onList]) agree, for a passed lookup and for the device store both default to. The maintainer
     * 2026-12-08: "The incident screen should stay for a month after launch, not dismiss tomorrow."
     */
    @Test fun theTrustNoticeAndTheListAgreeOnTheMonth() {
        val old = "incidents/old.md" to incident(from = "2026-10-07", to = "2026-10-09")
        val a = audit(old)
        val now = ms("2026-12-08T12:00:00Z")
        fun notice(fs: (AuditIndex.Incident) -> Long?) = IncidentNotice.all(a, now, fs).single().everyday
        fun onList(fs: (AuditIndex.Incident) -> Long?) = ExposureFilter.state(ExposureFilter.incidents(a), chats, nearaiUser = true, now, fs).onList
        for ((seen, everyday) in listOf(now to true, now - 29 * day to true, now - 31 * day to false, ms("2026-10-08T00:00:00Z") to false, null to true)) {
            val fs: (AuditIndex.Incident) -> Long? = { seen }
            assertEquals("seen $seen: the notice", everyday, notice(fs))
            assertEquals("seen $seen: the list", everyday, onList(fs))
        }
        val before = IncidentFirstSeen.store
        try {
            IncidentFirstSeen.store = IncidentFirstSeen.Memory(mapOf(IncidentFirstSeen.key(old.second) to now - day))
            assertTrue(IncidentNotice.all(a, now).single().everyday)
            assertTrue(ExposureFilter.state(ExposureFilter.incidents(a), chats, nearaiUser = true, now).onList)
            IncidentFirstSeen.store = IncidentFirstSeen.Memory(mapOf(IncidentFirstSeen.key(old.second) to now - 31 * day))
            assertFalse(IncidentNotice.all(a, now).single().everyday)
            assertFalse(ExposureFilter.state(ExposureFilter.incidents(a), chats, nearaiUser = true, now).onList)
        } finally { IncidentFirstSeen.store = before }
    }

    // ── the show rule (iOS; the maintainer, pm 2026-12-06 12:30): a published near.ai incident AND a near.ai user ──

    private val now0 = ms("2026-11-26T12:00:00Z")

    /** A near.ai user with nothing marked still gets the filter: it answers "was I exposed?" with the qualified empty state. */
    @Test fun aNearAIUserWithNothingMarkedIsOfferedTheFilter() {
        val s = ExposureFilter.state(ExposureFilter.incidents(audit(live)), mapOf("t2" to chats.getValue("t2")), nearaiUser = true, now0)
        assertEquals(0, s.count)
        assertTrue(s.onList)
        assertTrue("a near.ai user is offered the filter at 0 marked", s.chipsShown(filtering = false))
        assertFalse("badges keep their rule: none on an unmarked chat", s.badge("t2", filtering = false))
    }

    /** Someone who never used near.ai is not offered it; asked for, it still answers. */
    @Test fun noNearAIUseNoFilter() {
        val s = ExposureFilter.state(ExposureFilter.incidents(audit(live)), emptyMap(), nearaiUser = false, now0)
        assertTrue("the incident is in its everyday period", s.onList)
        assertFalse("not a near.ai user: the filter is not offered", s.chipsShown(filtering = false))
        assertTrue(s.chipsShown(filtering = true))
    }

    /** No published near.ai incident: nothing to offer, near.ai user or not. */
    @Test fun noIncidentNoFilter() {
        assertFalse(ExposureFilter.state(emptyMap(), emptyMap(), nearaiUser = true, now0).chipsShown(filtering = false))
    }

    @Test fun aNearAIUserIsAnyOfThree() {
        for (configured in listOf(false, true)) for (sealed in listOf(false, true)) for (imported in listOf(false, true))
            assertEquals("$configured $sealed $imported", configured || sealed || imported, ExposureFilter.isNearAIUser(configured, sealed, imported))
    }

    /** The qualifier ends with the divider's approved "what happened" to the incident page, at any count. */
    @Test fun theFilterLinksWhatHappenedAtAnyCount() {
        for (candidates in listOf(chats, emptyMap())) {
            val s = ExposureFilter.state(ExposureFilter.incidents(audit(live)), candidates, nearaiUser = true, now0)
            assertEquals("count ${s.count}", Link(IncidentExposureCopy.DIVIDER_LINK, s.qualifier!!.url), s.chatFilter().link)
            assertEquals("https://github.com/teemoonai/audits/blob/main/incidents/2026-11-06-nearai-sglang.md", s.qualifier.url)
        }
        assertNull("no incident, no link", ExposureFilter.State.NONE.chatFilter().link)
    }

    /**
     * The store's answer: a sealed message, or an imported near.ai chat (titled by the importer, or a stored title with no source,
     * which predates titles and came from the importer). Untitled imports carry no marker (no schema change).
     */
    @Test fun theStoreSaysWhetherNearAIWasUsed() = kotlinx.coroutines.runBlocking {
        suspend fun read(build: ListChatDao.() -> Unit) = NearAIHistory.read(ListChatDao().apply(build))
        fun ListChatDao.chat(id: String, sealed: Boolean = false, title: String? = null, source: ChatTitleSource? = null) {
            threads += ThreadEntity(id, title, 1, source?.raw); messages += MessageEntity("m-$id", id, "user", "x", 1, isE2EE = sealed)
        }
        val empty = read { }
        assertTrue(!empty.sealed && !empty.imported)
        val plain = read { chat("a"); chat("b", title = "a title", source = ChatTitleSource.GENERATED); chat("c", title = "mine", source = ChatTitleSource.MANUAL) }
        assertTrue("plain chats and app titles are not near.ai use", !plain.sealed && !plain.imported)
        val sealed = read { chat("a", sealed = true) }
        assertTrue(sealed.sealed && !sealed.imported)
        val imported = read { chat("a", title = "from private chat", source = ChatTitleSource.IMPORTED) }
        assertTrue(!imported.sealed && imported.imported)
        assertTrue("a stored title with no source came from the importer", read { chat("a", title = "imported before titles") }.imported)
        assertTrue("a blank stored title is not a title", !read { chat("a", title = "  ") }.imported)
    }

    /**
     * An open incident marks and warns (the maintainer's rule; audit's correction of the hold, 2026-11-26). Its window runs up to now, as iOS
     * IncidentExposure.window and the exposure kit's "open-incident" vector have it ("window.to null: up to now").
     */
    @Test fun anOpenIncidentMarksUpToNow() {
        val open = audit("incidents/open.md" to incident(status = "open", from = "2026-11-20", to = null))
        val inc = ExposureFilter.incidents(open)
        assertEquals(1, inc.size)
        val s = ExposureFilter.state(inc, chats, nearaiUser = true, ms("2026-11-26T12:00:00Z"))
        assertEquals("t1's later turn and t3 fall inside the open window", setOf("t1", "t3"), s.marked)
        assertTrue(s.onList)
        assertEquals("a-4", ExposureFilter.divider(chats.getValue("t3"), inc, ms("2026-11-26T12:00:00Z"))!!.afterId)
        assertTrue(ExposureFilter.divider(chats.getValue("t3"), inc, ms("2026-11-26T12:00:00Z"))!!.open)
    }

    /**
     * An open record with an end (iOS, kit 0.4.0): the phrases name the first day only, and marking runs up to now, past the
     * end: the copy says new messages may be seen. The store's first pass ([ExposureFilter.windows]) takes the same span, or it would
     * skip t3 (sealed only after the end) before the rule ran.
     */
    @Test fun anOpenRecordWithAnEndMarksUpToNow() {
        val inc = ExposureFilter.incidents(audit("incidents/o.md" to incident(status = "open", from = "2026-11-06", to = "2026-11-08")))
        val now = ms("2026-11-26T12:00:00Z")
        val d = ExposureFilter.divider(chats.getValue("t1"), inc, now)!!
        assertTrue(d.open)
        assertEquals("6 november", d.dates)
        assertEquals("the later turn (24 Nov) is after the end but the record is open: the rule sits after it", "a-2", d.afterId)
        assertEquals(setOf("t1", "t3"), ExposureFilter.state(inc, chats, nearaiUser = true, now).marked)
        assertEquals("6 november", ExposureFilter.state(inc, chats, nearaiUser = true, now).qualifier!!.dates)
        val w = ExposureFilter.windows(inc, now).single()
        assertTrue("the store's window runs to now", w.untilMs > ms("2026-11-26T11:59:59Z"))
    }

    /** A closed record still stops at its end, in the store's first pass as in the rule. */
    @Test fun aClosedRecordStopsAtItsEnd() {
        val inc = ExposureFilter.incidents(audit(live))
        val now = ms("2026-11-26T12:00:00Z")
        assertTrue(ExposureFilter.windows(inc, now).single().untilMs < ms("2026-11-10T00:00:00Z"))
        assertEquals(setOf("t1"), ExposureFilter.state(inc, chats, nearaiUser = true, now).marked)
    }

    /** Two incidents: each chat's divider names the incident that marked it, never just the latest. */
    @Test fun eachChatNamesItsOwnIncident() {
        val older = "incidents/2026-10-01-a.md" to incident(from = "2026-10-01", to = "2026-10-02")
        val inc = ExposureFilter.incidents(audit(live, older))
        val oldChat = listOf(msg("m-9", "t9", "user", "2026-10-01T12:00:00Z", true), msg("a-9", "t9", "assistant", "2026-10-01T12:00:10Z", true))
        val now = ms("2026-11-26T12:00:00Z")
        val d9 = ExposureFilter.divider(oldChat, inc, now)!!
        assertEquals("1\u20132 october", d9.dates)
        assertEquals("https://github.com/teemoonai/audits/blob/main/incidents/2026-10-01-a.md", d9.url)
        assertEquals("6\u20138 november", ExposureFilter.divider(chats.getValue("t1"), inc, now)!!.dates)
        val s = ExposureFilter.state(inc, chats + ("t9" to oldChat), nearaiUser = true, now)
        assertEquals(setOf("t1", "t9"), s.marked)
        assertEquals("1\u20132 october", s.byChat.getValue("t9").dates)
        assertEquals("6\u20138 november", s.byChat.getValue("t1").dates)
    }

    /** A model- or image-scoped record can't be matched against stored history: it marks nothing. */
    @Test fun aModelScopedRecordIsNotRead() {
        val model = audit("incidents/m.md" to incident(scope = listOf(AuditIndex.Incident.Scope("model", "zai-org/GLM-5.1-FP8"))))
        assertTrue(ExposureFilter.incidents(model).isEmpty())
    }

    /** D1: the rule sits after the reply of the last sealed in-window turn; the later turn is below it. */
    @Test fun theDividerFollowsTheLastMarkedMessage() {
        val inc = ExposureFilter.incidents(audit(live))
        assertEquals("a-1", ExposureFilter.divider(chats.getValue("t1"), inc, ms("2026-11-26T12:00:00Z"))!!.afterId)
        assertNull(ExposureFilter.divider(chats.getValue("t2"), inc, ms("2026-11-26T12:00:00Z")))
        assertNull(ExposureFilter.divider(chats.getValue("t3"), inc, ms("2026-11-26T12:00:00Z")))
    }

    /** The store is asked about each widened window: a chat is read only when it holds a sealed message inside one. */
    @Test fun theWindowsAreWidened() {
        val w = ExposureFilter.windows(ExposureFilter.incidents(audit(live)), ms("2026-11-26T12:00:00Z")).single()
        assertEquals(ms("2026-11-05T10:00:00Z"), w.fromMs)   // 6 Nov at UTC+14
        assertEquals(ms("2026-11-09T12:00:00Z"), w.untilMs)  // the end of 8 Nov at UTC-12
    }

    @Test fun theDeleteConfirmCountsItsChats() {
        assertEquals("delete 3 chats?", ExposureFilterCopy.deleteTitle(3))
        assertEquals("delete 1 chat?", ExposureFilterCopy.deleteTitle(1))
        assertTrue(ExposureFilterCopy.deleteMessage(3).startsWith("these 3 chats are removed"))
        assertTrue(ExposureFilterCopy.deleteMessage(3).endsWith("this doesn't delete any copy near.ai kept."))
    }
}
