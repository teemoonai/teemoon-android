// ports: the open span of teemoon/Chat/IncidentExposure.swift (iOS v1.2.0; windows() reads IncidentExposure.markingWindow)
// ports: teemoon/Chat/ExposureFilter.swift (iOS v1.2.0; and 6a6840f1; the show rule: nearaiUser, isNearAIUser, NearAIHistory, the filter's link; iOS merge 4631e8f7)
// android leads (1.1.2 exposure filter UI, the maintainer's picks 4A / D1 / Q1, 2026-11-26): iOS ports this file from the commit that adds it.
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentFirstSeen
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentWarning
import ai.teemoon.confidential.IncidentWindow
import kotlinx.coroutines.flow.first

/**
 * What the chats list and the transcript show of the exposure filter ([IncidentExposure] decides which messages; this decides
 * where it is drawn). Pure: the caller hands it each candidate chat's stored messages.
 *
 *  - The incidents read are the index's published provider:nearai records, open ones included: an open incident warns (the maintainer
 *    2026-11-25) and marks up to now, as iOS IncidentExposure.window and the exposure kit's "open-incident" vector have it.
 *  - Each marked chat names the incident that marked it ([State.byChat], [Divider]): the one whose reach is furthest in that chat,
 *    the later window on a tie. A chat marked by an older incident never borrows the latest one's dates.
 *  - The chip "may have been exposed (n)" shows on the list to any near.ai user ([isNearAIUser]) while a published incident exists, at
 *    any count and after the everyday period (iOS, the maintainer pm 2026-12-06 12:30); each marked chat's capsule shows only
 *    while any of those incidents is in its everyday period (open, or closed + 30 days, [IncidentWarning.level]). Anyone else reaches
 *    the filter from the expert view's incidents row (Q1, [State.reachableFromExpert]).
 *  - Deleting the marked chats is never a default and never automatic: the list offers it only while filtered, behind a confirm.
 */
object ExposureFilter {

    /** The incident a chat or a divider names: its dates as published ("6–8 november", or the first day while [open]) and its page. */
    data class Named(val dates: String, val url: String, val open: Boolean, val incident: AuditIndex.Incident) {
        /** The views' wording, through the copy's one entry point (open → the open wording, else the dated one). */
        fun qualifier(count: Int) = if (count == 0) IncidentExposureCopy.emptyState(incident) else IncidentExposureCopy.qualifier(incident)
        val divider: String get() = IncidentExposureCopy.divider(incident)
    }

    /** D1: the rule sits after [afterId]; [named] is the incident that marked this chat. */
    data class Divider(val afterId: String, val named: Named) {
        val dates: String get() = named.dates
        val url: String get() = named.url
        val open: Boolean get() = named.open
    }

    data class State(
        /** Thread id → the incident that marked it. */
        val byChat: Map<String, Named>,
        /** What the filtered list's qualifier names: the latest of the incidents that marked a chat, else the latest published. */
        val qualifier: Named?,
        /** The chip and the capsules are on the list (an incident in its everyday period). */
        val onList: Boolean,
        /** The expert view's incidents row offers "show chats that may have been exposed" (any published incident). */
        val reachableFromExpert: Boolean,
        /** near.ai is or was used here ([isNearAIUser]). */
        val nearaiUser: Boolean = false,
    ) {
        val marked: Set<String> get() = byChat.keys
        val count: Int get() = marked.size
        val filter: IncidentExposure.Filter get() = if (marked.isEmpty()) IncidentExposure.Filter.QualifiedEmpty else IncidentExposure.Filter.Affected(marked.size)
        /**
         * Whether the list draws the chips: any published incident and a near.ai user, at any count and after the everyday period, where
         * 0 marked is the qualified empty state (iOS; the maintainer, pm 2026-12-06 12:30: it replaces "B + lock tweak"'s hidden-at-0),
         * or because the user asked for the filter (the expert row, the incident sheet). Never tie it back to [onList] or [count].
         */
        fun chipsShown(filtering: Boolean) = (reachableFromExpert && nearaiUser) || filtering
        /** A marked chat's capsule; never on an unmarked one, and gone with the warning (Q1). */
        fun badge(threadId: String, filtering: Boolean) = (onList || filtering) && threadId in marked

        /**
         * The chats list's first [ChatFilter]: the marked chats, the approved label, the count on the chip, shown per [chipsShown], and
         * while active the approved qualifier (the qualified empty state at 0). The list holds it whatever the state (NONE included),
         * so a list opened filtered before the state has loaded stays filtered, as it did when this was one boolean.
         */
        fun chatFilter(): ChatFilter {
            val marked = marked
            return ChatFilter(CHAT_FILTER_ID, IncidentExposureCopy.FILTER_LABEL, predicate = { it.id in marked }, count = count,
                shownWhen = { active -> chipsShown(active) }, qualifier = qualifier?.qualifier(count),
                link = qualifier?.let { Link(IncidentExposureCopy.DIVIDER_LINK, it.url) }, warn = true, offersDeleteAll = true)
        }

        companion object { val NONE = State(emptyMap(), null, onList = false, reachableFromExpert = false) }
    }

    /** The exposure filter's [ChatFilter.id]. */
    const val CHAT_FILTER_ID = "exposed"

    /** The published incidents the filter may read, page → record: provider:nearai and readable, open or closed. Sorted by page. */
    fun incidents(audit: AuditIndex): Map<String, AuditIndex.Incident> =
        (audit.index?.incidents?.records ?: emptyMap()).toSortedMap()
            .filterValues { IncidentExposure.matchesStoredHistory(it) }

    /** The widened windows to ask the store about (each incident's; an open one up to now whatever its end date says, as the rule marks it: [IncidentExposure.markingWindow]), so only chats with a sealed message inside one are read. */
    fun windows(incidents: Map<String, AuditIndex.Incident>, nowMs: Long): List<IncidentWindow.TimeWindow> =
        incidents.values.mapNotNull { IncidentExposure.markingWindow(it, nowMs) }

    private fun named(page: String, incident: AuditIndex.Incident) = Named(IncidentNotice.dates(incident), IncidentNotice.url(page), IncidentNotice.isOpen(incident), incident)

    /** [candidates]: thread id → its stored messages, for the chats the store found with a sealed message in a window. */
    fun state(incidents: Map<String, AuditIndex.Incident>, candidates: Map<String, List<MessageEntity>>, nearaiUser: Boolean, nowMs: Long,
              firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): State {
        if (incidents.isEmpty()) return State.NONE
        val byChat = candidates.mapNotNull { (id, rows) -> divider(rows, incidents, nowMs)?.let { id to it.named } }.toMap()
        val markers = incidents.entries.filter { e -> byChat.values.any { it.url == IncidentNotice.url(e.key) } }
        val latest = (markers.ifEmpty { incidents.entries }).maxByOrNull { it.value.window.from }!!
        return State(byChat, named(latest.key, latest.value),
            onList = incidents.values.any { IncidentWarning.level(it, nowMs, firstSeen(it)) == IncidentWarning.Level.EVERYDAY },
            reachableFromExpert = true, nearaiUser = nearaiUser)
    }

    /** A near.ai place or key, a sealed message, or an imported near.ai chat (iOS ExposureFilter.isNearAIUser (iOS v1.2.0); the maintainer, pm 2026-12-06 12:30). */
    fun isNearAIUser(configured: Boolean, sealedHistory: Boolean, importedHistory: Boolean): Boolean = configured || sealedHistory || importedHistory

    /**
     * The transcript's divider (D1): after the LAST message the rule marks, in conversation order; null when nothing in this chat is
     * marked. Messages after it were sent later and sit below the rule. It names the incident whose reach that is.
     */
    fun divider(messages: List<MessageEntity>, incidents: Map<String, AuditIndex.Incident>, nowMs: Long): Divider? {
        if (incidents.isEmpty() || messages.isEmpty()) return null
        val ordered = IncidentExposure.conversationOrder(messages, { it.id }, { it.timestamp })
        val turns = ordered.map { IncidentExposure.Turn(it.role, it.timestamp, it.isE2EE) }
        // each incident on its own: the furthest reach wins (the rule's own union), the later window on a tie
        val reach = incidents.entries.mapNotNull { e -> IncidentExposure.exposure(turns, listOf(e.value), nowMs).marked.lastOrNull()?.let { e to it } }
        val (e, last) = reach.maxWithOrNull(compareBy({ it.second }, { it.first.value.window.from })) ?: return null
        return Divider(ordered[last].id, named(e.key, e.value))
    }
}

/**
 * What the store says of near.ai use: any sealed message, any imported near.ai chat (iOS NearAIHistory (iOS v1.2.0)). No schema change, so
 * an untitled import (no title source) is not seen; near.ai is the only import source. An imported chat is one the importer titled, or a
 * stored title with no source, which predates titles and came from the importer ([ChatTitleWrite.effectiveSource]). Read through the
 * DAO's existing queries (a sealed message anywhere, the threads), so no Room query or schema moves.
 */
object NearAIHistory {
    data class History(val sealed: Boolean, val imported: Boolean)

    suspend fun read(dao: ChatDao): History {
        val sealed = dao.threadIdsSealedBetween(Long.MIN_VALUE, Long.MAX_VALUE).isNotEmpty()
        val imported = dao.observeThreads().first().any { ChatTitleWrite.effectiveSource(it.title, ChatTitleSource.fromRaw(it.titleSource)) == ChatTitleSource.IMPORTED }
        return History(sealed, imported)
    }
}

/**
 * The exposure filter's new wording on the chats list. approved: the maintainer 2026-11-27, typed in android ("go on the strings, orange for both"; review entry trust-ui-strings-112 with his edits). Guarded with the approved
 * copy (the exposure copy test): nothing may say or imply an unmarked chat wasn't exposed.
 */
object ExposureFilterCopy {
    const val ALL = "all"
    const val DELETE_THESE = "delete these chats"
    fun deleteTitle(n: Int) = if (n == 1) "delete 1 chat?" else "delete $n chats?"
    fun deleteMessage(n: Int) = (if (n == 1) "this chat is" else "these $n chats are") +
        " removed from this phone. it can't be undone. this doesn't delete any copy near.ai kept."
    const val CANCEL = "cancel"
    const val DELETE = "delete"
    val all = listOf(ALL, DELETE_THESE, deleteTitle(1), deleteTitle(3), deleteMessage(1), deleteMessage(3), CANCEL, DELETE)
}
