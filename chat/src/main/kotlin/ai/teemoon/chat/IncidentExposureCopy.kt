// ports: teemoon/Chat/IncidentExposureCopy.swift (iOS v1.3.0; isOpen delegates to IncidentExposure.isOpen on iOS; here both read IncidentNotice.isOpen, the one definition; no wording change)
// ports: teemoon/Chat/IncidentExposureCopy.swift (iOS v1.3.0; isOpen = status != closed OR no end; the entry points take the record)
// ports: teemoon/Chat/IncidentExposureCopy.swift (iOS v1.3.0; open-incident wording: openQualifier/openDivider/openEmptyState and the window entry points)
// ports: teemoon/Chat/IncidentExposureCopy.swift (iOS v1.3.0; 1.1.2 final wording; dates from the incident's own window, UTC), divider (iOS v1.3.0); before that
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentDates
import ai.teemoon.confidential.IncidentNotice

/**
 * Final wording, approved by the maintainer 2026-11-26 ("Text ok", android session): change only with his go. Every user-visible
 * string of the exposure filter lives here, and IncidentExposureCopyTest scans this file: nothing may say an unmarked chat
 * was not exposed. Shown by the 1.1.2 trust UI (the maintainer's picks 4A / D1 / Q1, 2026-11-26): the chats list's filter and badge, the chat's divider.
 * (Approval comments sit on their own lines: the guard reads every quoted literal on a code line.)
 */
object IncidentExposureCopy {
    // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    const val FILTER_LABEL = "may have been exposed"
    // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    const val BADGE = "may have been exposed"
    // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    const val DIVIDER_LINK = "what happened"
    // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    const val MODEL_SCOPE_ONLY = "this incident affected one near.ai model. teemoon doesn't record which model each message used, so it can't mark chats."
    // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    const val UNREADABLE_RECORD = "teemoon couldn't read this incident's details. see near.ai's incident page."

    // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    fun qualifier(dates: String) =
        "encrypted near.ai messages sent during the $dates incident. teemoon can't tell which unencrypted near.ai messages were sent then, so other chats may also have been seen."

    /** Followed by [DIVIDER_LINK], which opens the incident page and its summary. */
    // Approved by the maintainer 2026-11-26 (android session): iOS's attacker-neutral divider, word for word; it replaces "were sent to near.ai during…" (bc242b9a)
    fun divider(dates: String) = "messages above may have been seen during the $dates near.ai incident"

    // Approved by the maintainer 2026-11-28 in pm ("Reword now", the planning notes), on audit's LOW: the old
    // line ("no encrypted near.ai messages from …") can be false after a Think Harder re-ask moves the question's time, or for a
    // message sent while near.ai's proof was loading (saved as not encrypted). [dates] is the short window, "6–8 nov".
    fun emptyState(dates: String) = "teemoon found no encrypted near.ai messages from $dates. that doesn't mean nothing else was seen."

    // An incident still open: the maintainer's version 2, typed in ios 2026-11-26 (iOS), word for word; approved: the maintainer 2026-11-27, typed in android ("go on the strings, orange for both"; review entry trust-ui-strings-112 with his edits)
    // [from] is window.from's day ("6 november").
    fun openQualifier(from: String) =
        "encrypted near.ai messages sent since the incident began on $from. it isn't over, so new near.ai messages may be seen too. teemoon can't tell which unencrypted near.ai messages were sent, so other chats may also have been seen."
    // iOS
    fun openDivider(from: String) = "messages above may have been seen during the near.ai incident that began $from and isn't over"
    // iOS
    fun openEmptyState(from: String) = "no encrypted near.ai messages since $from, when the incident began. that doesn't mean nothing else was seen."

    /**
     * The one entry point for views (iOS): an open incident never gets the dated wording (it would read as over).
     * Open = status != "closed" OR no end date ([IncidentNotice.isOpen], iOS isOpen): index_page.py lets an open record carry both
     * dates (audit 2026-11-26). Its dates are window.from's day then ([IncidentNotice.dates]). Kit exposure 0.3.0 cases 23-24.
     */
    fun qualifier(incident: AuditIndex.Incident) = if (IncidentNotice.isOpen(incident)) openQualifier(IncidentNotice.dates(incident)) else qualifier(IncidentNotice.dates(incident))
    fun divider(incident: AuditIndex.Incident) = if (IncidentNotice.isOpen(incident)) openDivider(IncidentNotice.dates(incident)) else divider(IncidentNotice.dates(incident))
    fun emptyState(incident: AuditIndex.Incident) = if (IncidentNotice.isOpen(incident)) openEmptyState(IncidentNotice.dates(incident)) else emptyState(IncidentNotice.dates(incident, short = true))

    /**
     * The incident's own window as published ("6–8 november"), read in UTC; no year, as iOS. An open incident (a null
     * [AuditIndex.Incident.Window.to]) has no approved phrase yet: it reads from its first day only, and must get the maintainer's
     * wording before one is shown. An unreadable start reads "".
     */
    fun dates(window: AuditIndex.Incident.Window): String = IncidentDates.format(window)

    private val months = IncidentDates.MONTHS

    /** Every string a view can show, rendered for the guard test with a sample window. */
    const val SAMPLE_DATES = "6–8 november"
    const val SAMPLE_FROM = "6 november"
    val all = listOf(FILTER_LABEL, BADGE, DIVIDER_LINK, MODEL_SCOPE_ONLY, UNREADABLE_RECORD,
        qualifier(SAMPLE_DATES), divider(SAMPLE_DATES), emptyState(SAMPLE_DATES), emptyState("6–8 nov"),
        openQualifier(SAMPLE_FROM), openDivider(SAMPLE_FROM), openEmptyState(SAMPLE_FROM)) + months
}
