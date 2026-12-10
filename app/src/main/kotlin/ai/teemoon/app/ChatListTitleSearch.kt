// chat-search-titles (the maintainer approved, 2026-11-06, via pm): both platforms in 1.1.0. iOS's port of the same rule is in
// flight; the ordering below is pm's (title matches first, then the index's order) until iOS's commit pins it.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.ThreadFirstUser
import ai.teemoon.chat.search.ChatSearchHighlight
import ai.teemoon.chat.search.ChatSearchResult

/**
 * The chats list's search also matches TITLES. The index is fts5 over message text only, and an imported near.ai chat
 * keeps its near.ai title, which usually appears in none of its messages: searching the title found nothing (the Pixel
 * import run, 2026-11-06). A title match is case- and diacritic-insensitive — [ChatSearchHighlight.excerpt]'s folding,
 * the one the no-index fallback's snippets already use — and needs no index or schema change.
 */
object ChatListTitleSearch {
    /** The whole title with the matched run marked, or null when the title does not contain [query]. */
    fun highlightedTitle(title: String?, query: String): String? =
        title?.let { ChatSearchHighlight.excerpt(query, listOf(it), window = it.length) }

    fun titleMatches(title: String?, query: String): Boolean = highlightedTitle(title, query) != null

    /**
     * The title a chat is searched by: the stored one when it has one (a rename, an import, a generated title, a chat written
     * before 1.2.0), else the words the list row shows for it, cut as the app cut them when it stored them at send, until
     * 1.2.0 (first line, 60 characters: [ChatRepository.titleFrom]). 1.2.0 stops storing a first-words title at send (iOS derives it
     * at display, ThreadListTitle; a stored one with no source would read as imported and block generated titles), and
     * the approved search (chat-search-titles, 2026-11-06) must find a never-renamed chat by its first words exactly as before,
     * so the derived title stands in for the stored one here.
     *
     * Android differs from iOS 1.1.2's ChatListTitleSearch, which is given `\.title` (the stored title only): there a
     * never-renamed chat's first words are found by the message index, not as a title match (no bold title, no title-first order).
     * Android keeps what a search finds and shows today (the maintainer via pm, 2026-11-30); iOS matches it since cb7f3dc4 (the same rule:
     * a stored title non-empty after trimming, else the first line of the first user text cut to 60 Characters; "image" and
     * "untitled" match nothing).
     */
    fun searchTitle(stored: String?, first: ThreadFirstUser?): String? =
        stored?.takeIf { it.isNotBlank() && !ai.teemoon.chat.ThreadListTitle.isAutoImageTitle(it) } ?: first?.content?.let { ChatRepository.titleFrom(it) }

    /**
     * No index: title matches first, then the threads whose messages contain the text, each in the list's order — as
     * iOS's fallback orders them (pm, 2026-11-06).
     */
    fun fallbackShown(threads: List<ThreadEntity>, query: String, messageMatchIds: Set<String>, titleOf: (ThreadEntity) -> String? = { it.title }): List<ThreadEntity> {
        val byTitle = threads.filter { titleMatches(titleOf(it), query) }
        val seen = byTitle.mapTo(HashSet()) { it.id }
        return byTitle + threads.filter { it.id in messageMatchIds && it.id !in seen }
    }

    /** Title matches first, in the list's order; then the index's hits in its rank order, each thread once. */
    fun shown(threads: List<ThreadEntity>, query: String, hits: List<ChatSearchResult>, titleOf: (ThreadEntity) -> String? = { it.title }): List<ThreadEntity> {
        val byTitle = threads.filter { titleMatches(titleOf(it), query) }
        val seen = byTitle.mapTo(HashSet()) { it.id }
        val byId = threads.associateBy { it.id }
        return byTitle + hits.mapNotNull { h -> byId[h.threadID]?.takeIf { seen.add(it.id) } }
    }
}
