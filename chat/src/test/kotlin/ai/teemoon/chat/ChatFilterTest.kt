// android leads (1.2.0 chat filter model, the maintainer 2026-12-01 "is the filtering generalizable to other criteria?"): iOS ports these
// tests with ChatFilter.kt, from the kit proposal the planning notes.
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ChatFilterTest {
    private val threads = listOf(ThreadEntity("t1", timestamp = 1), ThreadEntity("t2", timestamp = 2), ThreadEntity("t3", timestamp = 3))

    /** A fixture filter (never shipped): it narrows to an id set and shows while anything matches or it is active. */
    private fun fixture(id: String, ids: Set<String>) = ChatFilter(id, label = id, predicate = { it.id in ids }, count = ids.size,
        shownWhen = { active -> ids.isNotEmpty() || active })

    @Test fun thePredicateNarrowsTheList() {
        val f = fixture("a", setOf("t1", "t3"))
        assertEquals(listOf("t1", "t3"), ChatFilters.apply(threads, f).map { it.id })
        assertEquals("no filter: the list as it is", threads, ChatFilters.apply(threads, null))
    }

    @Test fun theCountIsTheFiltersOwn() {
        assertEquals(2, fixture("a", setOf("t1", "t3")).count)
        assertEquals(0, fixture("b", emptySet()).count)
    }

    @Test fun shownWhenDecidesTheRow() {
        val empty = fixture("b", emptySet())
        assertTrue(ChatFilters.shown(listOf(empty), activeId = null).isEmpty())
        assertFalse("nothing shown: no row", ChatFilters.rowShown(listOf(empty), activeId = null))
        assertEquals("active, it shows even at 0", listOf("b"), ChatFilters.shown(listOf(empty), activeId = "b").map { it.id })
    }

    @Test fun anActiveIdThatDisappearedResetsToNone() {
        val a = fixture("a", setOf("t1"))
        assertEquals("a", ChatFilters.resolve(listOf(a), "a"))
        assertNull("the active filter is gone from the list", ChatFilters.resolve(emptyList(), "a"))
        assertNull(ChatFilters.resolve(listOf(a), "gone"))
        assertNull(ChatFilters.active(listOf(a), "gone"))
        assertEquals(threads, ChatFilters.apply(threads, ChatFilters.active(listOf(a), "gone")))
    }

    @Test fun twoFiltersCoexist() {
        val a = fixture("a", setOf("t1")); val b = fixture("b", setOf("t2", "t3"))
        val both = listOf(a, b)
        assertEquals(listOf("a", "b"), ChatFilters.shown(both, null).map { it.id })
        assertSame(b, ChatFilters.active(both, "b"))
        assertEquals(listOf("t2", "t3"), ChatFilters.apply(threads, ChatFilters.active(both, "b")).map { it.id })
        assertEquals(listOf("t1"), ChatFilters.apply(threads, ChatFilters.active(both, "a")).map { it.id })
    }

    // ── the first instance: "may have been exposed" ─────────────────────────────────────────────────────────────────────

    private fun ms(s: String) = Instant.parse(s).toEpochMilli()
    private val nearai = listOf(AuditIndex.Incident.Scope("provider", "nearai"))
    private val incidents = mapOf("incidents/2026-11-06-nearai-sglang.md" to
        AuditIndex.Incident("closed", "summary", nearai, AuditIndex.Incident.Window("2026-11-06", "2026-11-08"), null))
    private fun msg(id: String, thread: String, at: String) = MessageEntity(id, thread, "user", "x", ms(at), isE2EE = true)
    private val now = ms("2026-11-26T12:00:00Z")
    private val marked = ExposureFilter.state(incidents, mapOf("t1" to listOf(msg("m-1", "t1", "2026-11-07T09:00:00Z"))), nearaiUser = true, now)
    private val none = ExposureFilter.state(incidents, emptyMap(), nearaiUser = true, now)

    @Test fun theExposureFilterIsTheFirstInstance() {
        val f = marked.chatFilter()
        assertEquals(ExposureFilter.CHAT_FILTER_ID, f.id)
        assertEquals(IncidentExposureCopy.FILTER_LABEL, f.label)
        assertEquals(1, f.count)
        assertEquals(listOf("t1"), ChatFilters.apply(threads, f).map { it.id })
        assertTrue(f.warn)
        assertTrue(f.offersDeleteAll)
        assertEquals("the approved qualifier, word for word", marked.qualifier!!.qualifier(1), f.qualifier)
    }

    /** shownWhen is the state's chipsShown: on its own in the everyday period with a chat marked, or when asked for. */
    @Test fun theExposureFilterShowsWhenAnIncidentApplies() {
        assertTrue(marked.chatFilter().shownWhen(false))
        assertTrue("a near.ai user is offered it at 0 (iOS, pm 2026-12-06)", none.chatFilter().shownWhen(false))
        assertFalse("not a near.ai user", ExposureFilter.state(incidents, emptyMap(), nearaiUser = false, now).chatFilter().shownWhen(false))
        assertTrue("asked for, the qualified empty state", none.chatFilter().shownWhen(true))
        assertFalse("no incident: nothing", ExposureFilter.State.NONE.chatFilter().shownWhen(false))
        val after = ExposureFilter.state(incidents, mapOf("t1" to listOf(msg("m-1", "t1", "2026-11-07T09:00:00Z"))), nearaiUser = true, ms("2026-12-10T00:00:00Z"))
        assertTrue("after the warning a near.ai user is still offered it", after.chatFilter().shownWhen(false))
    }

    /** Audit condition (3): at 0 the qualifier is the empty state, which says nothing about unmarked chats being safe. */
    @Test fun theExposureFiltersEmptyStateIsTheQualifiedOne() {
        val q = none.chatFilter().qualifier!!
        assertEquals(none.qualifier!!.qualifier(0), q)
        assertTrue(q.endsWith("that doesn't mean nothing else was seen."))
        assertTrue(ChatFilters.apply(threads, none.chatFilter()).isEmpty())
    }
}
