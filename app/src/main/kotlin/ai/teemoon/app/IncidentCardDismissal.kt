// ports: teemoon/Views/Chat/IncidentCardDismissal.swift (iOS, not in its public tree; the iOS repo, backlog #60)
package ai.teemoon.app

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentNotice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The X on the trust sheet's near.ai incident card (backlog #60). One place for the whole rule: the key, the revision and which card shows.
 *
 * A SETTINGS KEY, NEVER THE CHAT DB: tapping the X stores `true` in prefs (iOS UserDefaults) under
 * `incidentCardDismissed.<page>|<revision>`. Room holds the user's messages and nothing about them depends on this.
 *
 * DISMISSED IS OF THE RECORD AS IT WAS: the revision is the record's `updated` when the index publishes one, else
 * `<status>|<window.to ?? "open">|<FNV-1a-64 of the summary's UTF-8>`. A new page, or the same page with a changed status, end or
 * summary (or a new `updated`), is a new key, so the card shows again. Keys of an earlier revision are simply unused.
 *
 * IT HIDES THE CARD AND NOTHING ELSE: the expert incidents list, the one-time sheet ([IncidentSheetSeen]), the incident's level, the
 * locks, the tint, the verdicts and the send gate never read it — the trust snapshot is built without it, and the root hands the card
 * to the trust sheet ([card]). IncidentCardDismissalTest scans that no such file names it.
 */
class IncidentCardDismissal(private val prefs: Prefs) {
    private val _revision = MutableStateFlow(0)
    /** Bumped on every [dismiss]: the root re-reads [card] when it changes. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun isDismissed(n: IncidentNotice.Notice): Boolean = prefs.getBoolean(key(n)) == true

    fun dismiss(n: IncidentNotice.Notice) {
        if (isDismissed(n)) return
        prefs.putBoolean(key(n), true)
        _revision.value += 1
    }

    companion object {
        const val KEY_PREFIX = "incidentCardDismissed."

        /** "incidentCardDismissed.<page>|<revision>"; [page] is the record's key in index.json. */
        fun key(page: String, incident: AuditIndex.Incident): String = KEY_PREFIX + page + "|" + revision(incident)
        fun key(n: IncidentNotice.Notice): String = key(n.page, n.incident)

        /** The record's `updated` if present, else `<status>|<window.to ?? "open">|<FNV-1a-64(summary ?? "")>`. */
        fun revision(i: AuditIndex.Incident): String =
            i.updated ?: listOf(i.status, i.window.to ?: "open", fnv1a64Hex(i.summary ?: "")).joinToString("|")

        /** The card the trust sheet shows: the strongest everyday notice that isn't dismissed ([incidents] come strongest first). */
        fun card(incidents: List<IncidentNotice.Notice>, isDismissed: (IncidentNotice.Notice) -> Boolean): IncidentNotice.Notice? =
            incidents.firstOrNull { it.everyday && !isDismissed(it) }

        private const val FNV_OFFSET = -0x340d631b7bdddcdbL   // 0xcbf29ce484222325
        private const val FNV_PRIME = 0x100000001b3L

        /** FNV-1a 64 over the UTF-8 bytes, 16 lowercase hex digits: "" → cbf29ce484222325, "s" → af63ee4c86020b22. */
        fun fnv1a64Hex(s: String): String {
            var h = FNV_OFFSET
            for (b in s.toByteArray(Charsets.UTF_8)) { h = h xor (b.toLong() and 0xff); h *= FNV_PRIME }
            return java.lang.Long.toUnsignedString(h, 16).padStart(16, '0')
        }
    }
}
