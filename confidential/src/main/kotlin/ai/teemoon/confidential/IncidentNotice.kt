// android leads (1.1.2 trust UI, the maintainer's picks 3A / Q1, 2026-11-26): iOS ports this file from the commit that adds it.
package ai.teemoon.confidential

import java.time.Instant
import java.time.ZoneOffset

/**
 * What the screens may show of a provider incident ([IncidentWarning]): the trust screen's orange card (3A), the chat's band under
 * the title, the everyday rung's warning slot (1B) and the expert view's "incidents" row (Q1). Data only: the summary is the audits
 * index's own sentence, verbatim; the link is the incident's own page in the audits repo (no host beyond the index's).
 *
 * AN OPEN INCIDENT WARNS (the maintainer 2026-11-25: open → everyday; audit's correction 2026-11-26 of 459e5e12, which held it from every
 * view): only its date phrase was unapproved, never the warning. An open record ([Notice.open]: no `window.to`, or a status other
 * than closed) shows on every view with its own phrase, "since <first day>" ([IncidentNoticeCopy.title]), and stays everyday while
 * it is open ([IncidentWarning.level]).
 */
object IncidentNotice {
    data class Notice(
        /** The audits repo page path (index.json `incidents` key). */
        val page: String,
        val incident: AuditIndex.Incident,
        /** The incident's own window as published, "6–8 november"; while open, its first day alone ([IncidentNotice.dates]). */
        val dates: String,
        /** index.json's summary, verbatim; null when the record carries none (the card then shows its title and link only). */
        val summary: String?,
        /** The incident page: what "what happened" opens. */
        val url: String,
        /** EVERYDAY: card, band and the warning slot; EXPERT_ONLY: the expert view's incidents row alone (Q1). */
        val level: IncidentWarning.Level,
    ) {
        val everyday: Boolean get() = level == IncidentWarning.Level.EVERYDAY
        /** Still open: no end to the window (or not marked closed). Its dates read from the first day only: "since 20 november". */
        val open: Boolean get() = isOpen(incident)
        /** [dates] with three-letter months, "6–8 nov" (or "6 nov" while open): the one-time sheet's title ([IncidentSheetCopy]). */
        val shortDates: String get() = dates(incident, short = true)
    }

    /** No end to the window, or a status other than closed: the incident is still running. */
    fun isOpen(incident: AuditIndex.Incident): Boolean = incident.status != "closed" || incident.window.to == null

    /**
     * The dates every phrase names: the window as published while closed ("6–8 november"); window.from's day alone while open, even
     * when an open record sets an end (index_page.py requires window.to only when closed): "since 6 november", never "since 6–8
     * november". Marking still reads window.to when it is set ([IncidentWindow]).
     */
    fun dates(incident: AuditIndex.Incident, short: Boolean = false): String =
        if (isOpen(incident)) IncidentDates.format(AuditIndex.Incident.Window(incident.window.from, null), short) else IncidentDates.format(incident.window, short)

    /** The incident page in the audits repo: the same base every audit link uses, so no new host. */
    fun url(page: String): String = "${AuditIndex.WEB_BASE}/$page"

    /** The notices a chat shows, strongest first, open ones included; only a match with no page (a bare list) is dropped. */
    fun shown(result: IncidentWarning.Result, nowMs: Long, firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): List<Notice> =
        result.matching.mapNotNull { m ->
            val page = m.page ?: return@mapNotNull null
            Notice(page, m.incident, dates(m.incident), m.incident.summary?.takeIf { it.isNotBlank() }, url(page),
                IncidentWarning.level(m.incident, nowMs, firstSeen(m.incident)))
        }.sortedByDescending { it.level }

    /** Every published incident the index carries, open or closed, for views that are not about one chat's path. */
    fun all(audit: AuditIndex, nowMs: Long, firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): List<Notice> {
        val records = (audit.index?.incidents?.records ?: emptyMap()).toSortedMap()
        return records.map { (page, incident) ->
            Notice(page, incident, dates(incident), incident.summary?.takeIf { it.isNotBlank() }, url(page), IncidentWarning.level(incident, nowMs, firstSeen(incident)))
        }.sortedByDescending { it.level }
    }
}

/**
 * An incident window as published, "6–8 november", read in UTC, no year (iOS: the exposure copy's dates, bc242b9a). Lives here so
 * the trust screen (:confidential, :app) and the exposure copy (:chat) read ONE formatter; the exposure copy's dates() delegates here.
 * An open window reads its first day only; the titles say "since" it ([IncidentNoticeCopy.titleOpen]).
 */
object IncidentDates {
    /** [short]: three-letter months ("6–8 nov"), the one-time sheet's title; the same window, the same rules. */
    fun format(window: AuditIndex.Incident.Window, short: Boolean = false): String {
        val from = day(window.from, short) ?: return ""
        val to = window.to?.let { day(it, short) } ?: return "${from.day} ${from.month}"
        if (from == to) return "${from.day} ${from.month}"
        if (from.month == to.month) return "${from.day}–${to.day} ${from.month}"
        return "${from.day} ${from.month}–${to.day} ${to.month}"
    }

    private data class Day(val day: Int, val month: String)

    private fun day(bound: String, short: Boolean): Day? {
        val ms = when (val b = AuditIndex.Incident.Window.bound(bound)) {
            is AuditIndex.Incident.Window.Bound.Day -> b.midnightUtcMs
            is AuditIndex.Incident.Window.Bound.Instant -> b.ms
            null -> return null
        }
        val date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
        val month = MONTHS[date.monthValue - 1]
        return Day(date.dayOfMonth, if (short) month.take(3) else month)
    }

    val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august",
        "september", "october", "november", "december")
}

/**
 * New incident wording for the 1.1.2 trust UI. approved: the maintainer 2026-11-27, typed in android ("go on the strings, orange for both"; review entry trust-ui-strings-112 with his edits). Nothing here may say or imply that
 * a chat without a mark wasn't exposed (audit condition 3; IncidentNoticeCopyTest runs the exposure guard over every string).
 */
object IncidentNoticeCopy {
    fun title(dates: String) = "near.ai incident, $dates"
    // an open incident: its window has no end yet
    fun titleOpen(since: String) = "near.ai incident, since $since"
    /** The card's, band's and expert row's title: the window's dates, or "since" its first day while it is open. */
    fun title(n: IncidentNotice.Notice) = if (n.open) titleOpen(n.dates) else title(n.dates)
    const val EXPERT_SECTION = "incidents"
    const val SHOW_AFFECTED = "show chats that may have been exposed"
    /** The incident card's X, its accessibility label (backlog #60, iOS IncidentNoticeCopy.dismiss (iOS v1.3.0)): the one new string. */
    const val DISMISS = "dismiss"

    const val SAMPLE_DATES = "6–8 november"
    val all = listOf(title(SAMPLE_DATES), titleOpen("6 november"), EXPERT_SECTION, SHOW_AFFECTED, DISMISS)
}

/**
 * The one-time incident sheet (1.1.2, the maintainer's pick "B + lock tweak", 2026-11-27 in pm: the planning notes).
 * Approved: the maintainer 2026-11-27 in pm ("Approve"), the planning notes. A change here is a new go.
 * Everything else on the sheet is already approved: the index's summary verbatim, "what happened" (the divider's link)
 * and "show chats that may have been exposed" ([IncidentNoticeCopy.SHOW_AFFECTED]).
 */
object IncidentSheetCopy {
    // approved: the maintainer 2026-11-27 in pm, incident-exposure-filter.md:44; [dates] the window with short months, "6–8 nov"
    fun title(dates: String) = "near.ai had a security incident, $dates"
    // approved: the maintainer 2026-11-27 in pm, incident-exposure-filter.md:44; an open incident (IncidentNotice.isOpen), [from] its first day, "6 nov"
    fun titleOpen(from: String) = "near.ai has a security incident that began $from"
    // approved: the maintainer 2026-11-27 in pm, incident-exposure-filter.md:44
    const val GOT_IT = "got it"

    /** The sheet's title: the open form while the incident is open (no end, or not closed), else the dated one. */
    fun title(n: IncidentNotice.Notice) = if (n.open) titleOpen(n.shortDates) else title(n.shortDates)

    val all = listOf(title("6–8 nov"), titleOpen("6 nov"), GOT_IT)

    /**
     * For drawing only: the dates never break across lines. Never pin or compare this form; the copy above is the approved
     * text. iOS (proof clip at 45ab9aad: "6–" over "8 nov"); android's largest-text golden broke "began 6" / "nov".
     */
    fun drawn(title: String) = title.replace("\u2013", "\u2013\u2060").replace(DAY_MONTH, "$1\u00A0$2")
    private val DAY_MONTH = Regex("""([0-9]) ([a-z]+)$""")
}
