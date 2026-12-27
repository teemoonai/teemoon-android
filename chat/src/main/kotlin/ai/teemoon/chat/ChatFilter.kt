// ports: the link and the empty result of teemoon/Chat/ChatFilter.swift (iOS v1.3.0; ChatFilter.Link and link; iOS merge 4631e8f7)
// android leads (1.2.0 chat filter model, the maintainer 2026-12-01: "did you build it in a generic way so that the filtering is generalizable
// to other criteria?"): iOS ports this file from the commit that adds it, from the kit proposal
// the planning notes (the kit is iOS's to cut; nothing here edits conformance/).
package ai.teemoon.chat

/**
 * One way to narrow the chats list, as data. The list takes a list of these and one active id (or none); it draws a filter's chip
 * while [shownWhen] says so, and narrows to [predicate] while it is active. "may have been exposed" is the first instance
 * ([ExposureFilter.State.chatFilter]); there are no others yet, and a new one needs approved wording before it ships.
 *
 * TRUST COPY IS DATA: [label] and [qualifier] are approved strings handed in by the filter's owner; the list never composes them.
 * A filter says which chats match. It never says anything about the chats that don't, and nothing the list draws may (the exposure
 * filter's audit condition 3: nothing may say or imply that an unmarked chat was NOT exposed).
 */
data class ChatFilter(
    /** Stable: the active filter is kept by id, and an id that leaves the list resets the list to no filter ([ChatFilters.resolve]). */
    val id: String,
    /** The chip's text: an approved string. */
    val label: String,
    /** Which chats the filter keeps, over the thread's metadata. */
    val predicate: (ThreadEntity) -> Boolean,
    /** The number on the chip: the filter's own count (the exposure filter's marked chats), not the list's. */
    val count: Int,
    /** Whether the chip shows, given whether this filter is the active one. */
    val shownWhen: (active: Boolean) -> Boolean,
    /** The approved line under the chips while this filter is active; at count 0 it is the filter's empty state. null draws none. */
    val qualifier: String? = null,
    /** Ends the qualifier, at any count: an approved label and where it opens (iOS ChatFilter.link, 0770d3a8). */
    val link: Link? = null,
    /** The chip leads with the orange warning triangle. */
    val warn: Boolean = false,
    /** While active with a match, the list offers "delete these chats" (behind a confirm; never a default, never automatic). */
    val offersDeleteAll: Boolean = false,
)

/** An approved label and where it opens, drawn after the qualifier (iOS ChatFilter.Link (iOS v1.3.0)). */
data class Link(val label: String, val url: String)

/** The list's side of [ChatFilter]: which chips show, which filter is active, what the list keeps. Pure. */
object ChatFilters {
    /** [activeId] if a filter with it is in [filters]; otherwise none: an active filter that disappeared resets the list. */
    fun resolve(filters: List<ChatFilter>, activeId: String?): String? = activeId?.takeIf { id -> filters.any { it.id == id } }

    fun active(filters: List<ChatFilter>, activeId: String?): ChatFilter? = resolve(filters, activeId)?.let { id -> filters.first { it.id == id } }

    /** The chips drawn after "all", in the order given. */
    fun shown(filters: List<ChatFilter>, activeId: String?): List<ChatFilter> {
        val active = resolve(filters, activeId)
        return filters.filter { it.shownWhen(it.id == active) }
    }

    /** The chip row draws at all (with "all" first) when any filter shows. */
    fun rowShown(filters: List<ChatFilter>, activeId: String?): Boolean = shown(filters, activeId).isNotEmpty()

    /** The chats [active] keeps; every chat with no filter. */
    fun apply(threads: List<ThreadEntity>, active: ChatFilter?): List<ThreadEntity> = if (active == null) threads else threads.filter(active.predicate)
}
