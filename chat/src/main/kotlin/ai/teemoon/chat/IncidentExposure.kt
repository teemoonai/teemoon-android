// ports: teemoon/Chat/IncidentExposure.swift (iOS v1.2.0; isOpen; an open record marks up to now whatever its window.to says; exposure kit 0.4.0)
// ports: teemoon/Chat/IncidentExposure.swift (iOS v1.2.0; iOS release/1.1.2, the merge of feature/exposure-filter: 1f8e88a2 of 1565906a, then 49259b8d red + 12919d94, audit 2026-11-25; the file is byte-identical to 12919d94)
//        teemoon/Confidential/AuditIndex.swift (iOS v1.2.0; Incident, Incidents.unreadable: see ai.teemoon.confidential.AuditIndex)
// Android difference (the only one): iOS tells an imported row by its v5 UUID id (ImportKey); Android's import row id IS the key string
// "<source>:<chat sourceId>:<message sourceId>" (ChatImportWriter), so [wasImported] reads the id's shape instead.
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentWindow

/**
 * Which messages of a chat MAY have been seen during a published near.ai incident, from stored history and index.json
 * `incidents` only (1.1.2 spec INCIDENT_EXPOSURE_FILTER, audit read 2026-11-25). Vectors: conformance/vendor/exposure.json.
 * Logic only: nothing on screen reads this yet (the UI waits for variants and the maintainer's wording).
 *
 * Why it is shaped this way (the rationale, carried from iOS):
 *  - Neither app stores the provider or model a message went to. isE2EE = true proves the turn was sealed to near.ai's
 *    enclave key, so only sealed turns are matched ("encrypted only", the maintainer 2026-11-25); a plain-TLS near.ai send can't be told
 *    apart from any other provider's and is not marked.
 *  - The request carried the whole conversation, so everything up to the last sealed in-window turn is marked, earlier
 *    plain turns and imported rows included, in CONVERSATION order, never by timestamp (the timestamp only tests the window).
 *  - Failure is toward warning: a sealed user row counts even if its send failed (1.0.6 rows have no status), and several
 *    incidents mark through the furthest reach.
 */
object IncidentExposure {

    /** One stored message, in conversation order (the order the request carried it), never re-sorted by [exposure]. */
    data class Turn(
        /** "user" | "assistant" | "system" | "tool": only user and assistant rows are turns. */
        val role: String,
        val timestampMs: Long,
        val isE2EE: Boolean,
    )

    data class Result(
        val affected: Boolean,
        /** Conversation-order indices that may have been exposed, ascending. */
        val marked: List<Int>,
    ) {
        companion object { val UNMARKED = Result(false, emptyList()) }
    }

    /** The chats-list filter. There is no plain "none": an empty filter is always the sealed-only qualified state. */
    sealed interface Filter {
        data object QualifiedEmpty : Filter { override val count = 0 }
        data class Affected(override val count: Int) : Filter

        val count: Int
        val qualifiedEmpty: Boolean get() = this == QualifiedEmpty
    }

    /** The widened window (see [IncidentWindow], which the incident warning reads too); the code lives in :confidential. */
    fun window(window: AuditIndex.Incident.Window, nowMs: Long): IncidentWindow.TimeWindow? = IncidentWindow.window(window, nowMs)

    const val PROVIDER_ID = IncidentWindow.PROVIDER_ID

    /** A record scoped only to a model or image can't be matched: no message stores either. */
    fun matchesStoredHistory(incident: AuditIndex.Incident): Boolean =
        incident.scope.any { it.kind == "provider" && it.id == PROVIDER_ID }

    /** A user row's reply is the first assistant row after it, over system rows; a user row first means no reply. */
    fun reply(index: Int, turns: List<Turn>): Int? {
        if (turns[index].role != "user") return null
        val next = (index + 1 until turns.size).firstOrNull { turns[it].role == "user" || turns[it].role == "assistant" } ?: return null
        return if (turns[next].role == "assistant") next else null
    }

    /**
     * Open = not closed OR no end date; the exposure copy and the marks both follow this one test (iOS, same
     * test as the app's warning and the copy: [IncidentNotice.isOpen] is the one definition, status != "closed" || window.to == null).
     */
    fun isOpen(incident: AuditIndex.Incident): Boolean = IncidentNotice.isOpen(incident)

    /**
     * The window an incident marks: an open record runs up to now whatever its `to` says (index_page.py lets an open record carry an
     * end date): it isn't over, and its copy tells the user new messages may be seen, so a sealed send after `to` must be marked.
     * Both [exposure] and the store's first pass ([ExposureFilter.windows]) read it; if the store's pass stopped at `to` it would skip
     * the chat before this rule ran (audit 2026-11-26).
     */
    fun markingWindow(incident: AuditIndex.Incident, nowMs: Long): IncidentWindow.TimeWindow? =
        window(if (isOpen(incident)) AuditIndex.Incident.Window(incident.window.from, null) else incident.window, nowMs)

    fun exposure(turns: List<Turn>, incidents: Collection<AuditIndex.Incident>, nowMs: Long): Result {
        var reach: Int? = null
        for (incident in incidents) {
            if (!matchesStoredHistory(incident)) continue
            val w = markingWindow(incident, nowMs) ?: continue
            val last = turns.indices.lastOrNull { turns[it].isE2EE && turns[it].timestampMs in w } ?: continue
            reach = maxOf(reach ?: 0, reply(last, turns) ?: last)
        }
        return if (reach == null) Result.UNMARKED else Result(true, (0..reach).toList())
    }

    fun filter(results: List<Result>): Filter {
        val count = results.count { it.affected }
        return if (count == 0) Filter.QualifiedEmpty else Filter.Affected(count)
    }

    /**
     * Android's counterpart of iOS's v5-UUID check. An import row's id is its import key, "<source>:<chat sourceId>:<message
     * sourceId>" (ChatImportWriter); a thread's is "<source>:<chat sourceId>". Rows teemoon writes are "m-<ms>" (a question),
     * "a-<ms>" (a reply) or a UUID: none holds a colon. So a non-empty source, a colon and more is an import key.
     */
    fun wasImported(id: String): Boolean = id.indexOf(':') > 0 && id.length > id.indexOf(':') + 1

    /** The import created the chat, so its rows went first in every request, whatever near.ai times they carry. Stable on ties. */
    fun <R> conversationOrder(rows: List<R>, id: (R) -> String, timestampMs: (R) -> Long): List<R> =
        rows.sortedWith(compareBy<R>({ if (wasImported(id(it))) 0 else 1 }, { timestampMs(it) }))

    fun turns(messages: List<MessageEntity>): List<Turn> =
        conversationOrder(messages, { it.id }, { it.timestamp }).map { Turn(it.role, it.timestamp, it.isE2EE) }
}
