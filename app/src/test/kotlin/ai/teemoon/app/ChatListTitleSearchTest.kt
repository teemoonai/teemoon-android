package ai.teemoon.app

// chat-search-titles (the maintainer, 2026-11-06, via review): an imported near.ai chat keeps its near.ai title, which usually
// appears in none of its messages — and the list's search matched message text only, so searching the title found
// nothing (the Pixel import run, 2026-11-06). Titles now match too, case- and diacritic-insensitive, merged with the
// index's hits: title matches first, then the index's order.

import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.search.ChatSearchHighlight
import ai.teemoon.chat.search.ChatSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatListTitleSearchTest {
    private val imported = ThreadEntity("imp", "a ~10 MB JPEG data URL (300×200, comment-padded): imports", timestamp = 1_000)
    private val recent = ThreadEntity("new", "trip to Montréal", timestamp = 3_000)
    private val other = ThreadEntity("old", "groceries", timestamp = 2_000)
    private val threads = listOf(recent, other, imported)
    private fun hit(thread: String) = ChatSearchResult("m-$thread", thread, "user", 0, "\u0001jpeg\u0002 in a message")

    @Test fun anImportedChatIsFoundByItsTitleWhenNoMessageHasIt() {
        assertEquals(listOf(imported), ChatListTitleSearch.shown(threads, "JPEG data URL", hits = emptyList()))
    }

    @Test fun titlesFoldCaseAndDiacritics() {
        assertEquals(listOf(recent), ChatListTitleSearch.shown(threads, "montreal", hits = emptyList()))
        assertEquals(listOf(recent), ChatListTitleSearch.shown(threads, "MONTRÉAL", hits = emptyList()))
    }

    @Test fun titleMatchesComeFirstThenTheIndexOrderWithoutRepeats() {
        // the index answers "groceries" then the imported chat; the imported chat's title also matches "jpeg"
        val shown = ChatListTitleSearch.shown(threads, "jpeg", hits = listOf(hit("old"), hit("imp")))
        assertEquals(listOf(imported, other), shown)
    }

    @Test fun anIndexHitWithNoThreadIsDropped() {
        assertEquals(listOf(other), ChatListTitleSearch.shown(threads, "zzz", hits = listOf(hit("gone"), hit("old"))))
    }

    @Test fun theTitleIsHighlightedAsTheReason() {
        val marked = ChatListTitleSearch.highlightedTitle(recent.title, "montreal")!!
        assertEquals("trip to Montréal", ChatSearchHighlight.plainText(marked))
        assertEquals(listOf("Montréal"), ChatSearchHighlight.segments(marked).filter { it.isMatch }.map { it.text })
        assertNull(ChatListTitleSearch.highlightedTitle(other.title, "montreal"))
        assertNull(ChatListTitleSearch.highlightedTitle(null, "montreal"))
    }

    /** The no-index fallback keeps matching titles as it did, with the same folding now. */
    @Test fun theFallbackMatchesTitlesWithTheSameRule() {
        assertTrue(ChatListTitleSearch.titleMatches("trip to Montréal", "montreal"))
        assertTrue(!ChatListTitleSearch.titleMatches(null, "montreal"))
        assertTrue(!ChatListTitleSearch.titleMatches("anything", "  "))
    }

    /** The no-index fallback orders as iOS's does: title matches first, then message matches, each in list order. */
    @Test fun theFallbackPutsTitleMatchesFirst() {
        // "old" matches by its messages only, "new" by its title; the list order is new, old, imp
        val byMessage = setOf("old", "imp")
        assertEquals(listOf(recent, other, imported), ChatListTitleSearch.fallbackShown(threads, "montreal", byMessage))
        val titleLast = listOf(other, recent)   // a title match below a message match in the list still comes first
        assertEquals(listOf(recent, other), ChatListTitleSearch.fallbackShown(titleLast, "montreal", setOf("old")))
    }

    // ── 1.2.0: a never-renamed chat stores no title, and is found by the title its row shows ───────────────────────

    private fun first(id: String, text: String?) = ai.teemoon.chat.ThreadFirstUser(id, text, sawUser = true)
    private val fresh = ThreadEntity("fresh", null, timestamp = 4_000)
    private val firsts = mapOf("fresh" to first("fresh", "Why is the sky blue?\nOne sentence."), "new" to first("new", "a first message"), "old" to first("old", "groceries please"))
    private fun titleOf(t: ThreadEntity) = ChatListTitleSearch.searchTitle(t.title, firsts[t.id])

    /** What Android showed and found before 1.2.0, when the send stored the first line: the first words, cut at 60 characters. */
    @Test fun aNeverRenamedChatIsFoundByItsFirstWords() {
        assertEquals("Why is the sky blue?", titleOf(fresh))
        assertEquals(listOf(fresh), ChatListTitleSearch.shown(listOf(fresh) + threads, "SKY BLUE", hits = emptyList(), titleOf = ::titleOf))
        assertEquals(listOf(fresh), ChatListTitleSearch.fallbackShown(listOf(fresh) + threads, "sky blue", emptySet(), ::titleOf))
        // the row marks the match as the reason, as it did when the title was stored
        assertEquals(listOf("sky blue"), ChatSearchHighlight.segments(ChatListTitleSearch.highlightedTitle(titleOf(fresh), "sky blue")!!).filter { it.isMatch }.map { it.text.lowercase() })
        // the first line only, at most 60 characters: exactly what titleFromFirstMessage stored
        val long = ThreadEntity("long", null, timestamp = 5_000)
        assertEquals("a".repeat(60), ChatListTitleSearch.searchTitle(long.title, first("long", "a".repeat(80) + "\nsecond line")))
        assertEquals(emptyList<ThreadEntity>(), ChatListTitleSearch.shown(listOf(long), "second line", emptyList(), { ChatListTitleSearch.searchTitle(it.title, first("long", "a".repeat(80) + "\nsecond line")) }))
    }

    /** A renamed chat is found by its new name; the old first words are no longer its title (they are found only where a message holds them). */
    @Test fun aRenamedChatIsFoundByItsNewNameAndNotByTheOldOne() {
        val renamed = fresh.copy(title = "lisbon weekend", titleSource = "manual")
        assertEquals("lisbon weekend", titleOf(renamed))
        assertEquals(listOf(renamed), ChatListTitleSearch.shown(listOf(renamed), "lisbon", emptyList(), ::titleOf))
        assertEquals("the old first words match no title", emptyList<ThreadEntity>(), ChatListTitleSearch.shown(listOf(renamed), "sky blue", emptyList(), ::titleOf))
        // cleared: no stored title, source manual — the row shows the first words again, and so does the search
        val cleared = fresh.copy(title = null, titleSource = "manual")
        assertEquals(listOf(cleared), ChatListTitleSearch.shown(listOf(cleared), "sky blue", emptyList(), ::titleOf))
    }

    /** A stored title (imported, generated, from before 1.2.0) still wins, as it always did; and a chat with no user text has none to find. */
    @Test fun aStoredTitleStillWinsAndAChatWithNoTextHasNone() {
        assertEquals("trip to Montréal", ChatListTitleSearch.searchTitle("trip to Montréal", first("x", "hello")))
        assertNull(ChatListTitleSearch.searchTitle(null, null)); assertNull(ChatListTitleSearch.searchTitle("", first("x", null)))
    }

    /** iOS: the 60 are Characters, so an emoji before the cut is kept whole, never half a surrogate pair. */
    @Test fun theFirstWordsAreCutAtSixtyCharactersNeverHalfAnEmoji() {
        val text = "\uD83C\uDF34".repeat(59) + "\uD83E\uDD65\uD83E\uDD65 more"
        val t = ChatListTitleSearch.searchTitle(null, ai.teemoon.chat.ThreadFirstUser("t", text, true))!!
        assertEquals(60, t.codePointCount(0, t.length))
        assertTrue(t.endsWith("\uD83E\uDD65"))
    }

    /** A stored "image" / "N images" is the app's old placeholder, not a name: the chat has no title match (iOS: none either). */
    @Test fun anOldImagePlaceholderIsNoTitle() {
        assertEquals(null, ChatListTitleSearch.searchTitle("2 images", ai.teemoon.chat.ThreadFirstUser("t", null, true)))
        assertEquals(null, ChatListTitleSearch.searchTitle("  ", null))
    }
}
