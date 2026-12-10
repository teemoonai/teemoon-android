// ports: teemoon/Chat/IncidentExposure.swift (iOS v1.2.0; window, bound: moved here from :chat so the incident warning, which lives in
//        :confidential like iOS's IncidentWarning, reads the same widened window as the exposure filter; one rule, one place)
package ai.teemoon.confidential

/** The widened window of a published incident (1.1.2 spec INCIDENT_EXPOSURE_FILTER rule 2). */
object IncidentWindow {
    /** The incident provider id near.ai answers to in audits `incidents` scope entries. */
    const val PROVIDER_ID = "nearai"

    /** [fromMs] inclusive, [untilMs] exclusive. */
    data class TimeWindow(val fromMs: Long, val untilMs: Long) {
        operator fun contains(ms: Long) = ms >= fromMs && ms < untilMs
    }

    /** A date-only bound widens to every time zone (from at UTC+14, to at UTC-12); an unreadable bound matches nothing. */
    fun window(window: AuditIndex.Incident.Window, nowMs: Long): TimeWindow? {
        val from = bound(window.from, dayStartOffsetMs = 14 * 3_600_000L) ?: return null
        val until = if (window.to != null) {
            bound(window.to, dayStartOffsetMs = -12 * 3_600_000L, nextDay = true) ?: return null
        } else {
            nowMs + 1   // an open incident runs up to now, inclusive
        }
        return if (from < until) TimeWindow(from, until) else null
    }

    /** A date-only value is that day's start at the given zone offset (or the next day's, exclusive); an instant is exact (inclusive end). */
    private fun bound(s: String, dayStartOffsetMs: Long, nextDay: Boolean = false): Long? = when (val b = AuditIndex.Incident.Window.bound(s)) {
        is AuditIndex.Incident.Window.Bound.Day -> b.midnightUtcMs + (if (nextDay) 86_400_000L else 0L) - dayStartOffsetMs
        is AuditIndex.Incident.Window.Bound.Instant -> if (nextDay) b.ms + 1 else b.ms
        null -> null
    }
}
