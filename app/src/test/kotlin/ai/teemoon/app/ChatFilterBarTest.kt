// ports: teemoonTests/ChatFilterBarTests.swift (iOS v1.3.0; theQualifierEndsWithWhatHappened, anEmptyActiveFilterIsAResult; iOS merge 4631e8f7)
// android leads (1.2.0 chat filter, the maintainer's pick B, "i like B", 2026-12-01 in review): iOS ports these with ChatFilterBar.kt.
package ai.teemoon.app

import ai.teemoon.chat.ChatFilter
import ai.teemoon.chat.ExposureFilter
import ai.teemoon.chat.ExposureFilterCopy
import ai.teemoon.chat.IncidentExposureCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFilterBarTest {
    private val f = TrustUi112Fixtures
    private val marked = f.exposure()
    /** A fixture filter (never shipped wording). */
    private val other = ChatFilter("fixture-b", "fixture-b", predicate = { it.id == "t1" }, count = 1, shownWhen = { true })

    @Test fun noFilterShownNoButton() {
        val bar = ChatFilterBar(listOf(ExposureFilter.State.NONE.chatFilter()), null)
        assertFalse(bar.buttonShown)
        assertNull(bar.token)
        assertNull(bar.qualifier)
    }

    @Test fun anIncidentWithMarkedChatsShowsTheButtonUntinted() {
        val bar = ChatFilterBar(listOf(marked.chatFilter()), null)
        assertTrue(bar.buttonShown)
        assertFalse(bar.buttonTinted)
        assertNull("no filter, no token", bar.token)
        assertFalse(bar.deleteOffered)
    }

    /** The menu: "all" first (checked with no filter), then each shown filter with its count, in order. */
    @Test fun theMenuListsAllThenTheFilters() {
        val bar = ChatFilterBar(listOf(marked.chatFilter(), other), null)
        assertEquals(listOf(null, ExposureFilter.CHAT_FILTER_ID, "fixture-b"), bar.menu.map { it.id })
        assertEquals(listOf(ExposureFilterCopy.ALL, IncidentExposureCopy.FILTER_LABEL, "fixture-b"), bar.menu.map { it.label })
        assertEquals(listOf(true, false, false), bar.menu.map { it.checked })
        assertEquals(listOf(null, marked.count, 1), bar.menu.map { it.count })
        assertEquals(listOf(false, true, false), bar.menu.map { it.warn })
    }

    @Test fun anActiveFilterTintsTheButtonAndIsTheToken() {
        val bar = ChatFilterBar(listOf(marked.chatFilter()), ExposureFilter.CHAT_FILTER_ID)
        assertTrue(bar.buttonTinted)
        assertEquals(ExposureFilter.CHAT_FILTER_ID, bar.token!!.id)
        assertEquals(IncidentExposureCopy.FILTER_LABEL, bar.token!!.label)
        assertEquals("the approved qualifier, word for word", marked.qualifier!!.qualifier(marked.count), bar.qualifier)
        assertEquals(listOf(false, true), bar.menu.map { it.checked })
        assertTrue(bar.deleteOffered)
    }

    /** Audit condition (3): at 0 the active filter's qualifier is the qualified empty state, never a plain "none". */
    @Test fun anEmptyActiveFilterShowsTheQualifiedEmptyState() {
        val none = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, f.NOW.toEpochMilli())
        val bar = ChatFilterBar(listOf(none.chatFilter()), ExposureFilter.CHAT_FILTER_ID)
        assertTrue("asked for, the button and token stay", bar.buttonShown)
        assertTrue(bar.qualifier!!.endsWith("that doesn't mean nothing else was seen."))
        assertFalse("nothing to delete", bar.deleteOffered)
    }

    /** The qualifier ends with the divider's "what happened" to the incident page, with matches or none (iOS, 2026-12-06). */
    @Test fun theQualifierEndsWithWhatHappened() {
        val none = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, nowMs = f.NOW.toEpochMilli())
        for (state in listOf(marked, none)) {
            val bar = ChatFilterBar(listOf(state.chatFilter()), ExposureFilter.CHAT_FILTER_ID)
            assertEquals(IncidentExposureCopy.DIVIDER_LINK, bar.link?.label)
            assertEquals(state.qualifier!!.url, bar.link?.url)
            assertNull("no filter on, no qualifier, no link", ChatFilterBar(listOf(state.chatFilter()), null).link)
        }
    }

    /** 0 chats kept while filtered is a result: the empty state and its link, never the plain "no results". */
    @Test fun anEmptyActiveFilterIsAResult() {
        val none = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, nowMs = f.NOW.toEpochMilli())
        val t3 = ai.teemoon.chat.ThreadEntity("t3", timestamp = 3)
        val empty = ChatFilterBar(listOf(none.chatFilter()), ExposureFilter.CHAT_FILTER_ID)
        assertTrue(empty.emptyResult(listOf(t3)))
        assertEquals(none.qualifier!!.qualifier(0), empty.qualifier)
        assertEquals(none.qualifier!!.url, empty.link?.url)
        assertFalse(ChatFilterBar(listOf(marked.chatFilter()), ExposureFilter.CHAT_FILTER_ID).emptyResult(f.threads))
        assertFalse("no filter on", ChatFilterBar(listOf(none.chatFilter()), null).emptyResult(listOf(t3)))
    }

    @Test fun anActiveIdThatLeftTheListIsNone() {
        val bar = ChatFilterBar(listOf(marked.chatFilter()), "gone")
        assertNull(bar.token)
        assertFalse(bar.buttonTinted)
    }

    // ── how the list is entered (Q1): the incident sheet's and the expert row's link open it filtered ──────────────────

    @Test fun theExposedLinkOpensTheListOnTheExposureFilter() {
        val entry = ChatsListEntry()
        assertNull("any other way in: all", entry.initialFilter)
        entry.showExposed()
        assertEquals(ExposureFilter.CHAT_FILTER_ID, entry.initialFilter)
        entry.left()
        assertNull("left the list: the next open is unfiltered", entry.initialFilter)
    }
}
