// ports: teemoon/Confidential/IncidentWarning.swift (iOS v1.2.0; IncidentFirstSeen.key: scope + window, kit incidentwarning 0.5.0; audit LOW 2026-12-08;
//        iOS release/1.1.2 as 24497927)
//        before it (IncidentFirstSeen; iOS feat/incident-month-per-device, kit incidentwarning 0.4.0)
package ai.teemoon.confidential

/**
 * When this device first loaded each published incident: the everyday month starts here, per device.
 *
 * The maintainer 2026-12-08 (via pm): "The incident screen should stay for a month after launch, not dismiss tomorrow."
 * pm's definition of "first seen" (both apps): the first time the app evaluates the incident on this device, i.e. the first launch
 * of a build whose index contains it. It does not depend on the sheet or on any surface. Recorded once per incident, where the audits
 * index loads ([AuditIndex]: the saved snapshot and the fetch), and never overwritten. Prefs only, never the chat store: no Room change.
 *
 * The key is iOS's (kit incidentwarning 0.5.0 firstSeenKeyRule): "incidentFirstSeen." + scope + "|" + window.from + "|" +
 * (window.to, or "open"), scope = every entry as kind:id, sorted ascending by BYTE value, joined with ",". The record's scope and
 * window name it, not its page (index.json pages can be renamed; scope and window are what the rule reads). The window alone was
 * not enough (audit 2026-12-08): a later incident on the same window, scoped elsewhere, inherited the first one's date and skipped
 * its month. An incident that closes later gets a new key, whose first load is then: harmless, since the later of the widened end
 * and that load is still a month the user had not been shown of the closed record. 1.2.0 had not shipped: no migration, a dev
 * build's window-only keys are simply re-recorded once.
 */
object IncidentFirstSeen {
    /** Where the instants persist (SharedPreferences in the app). */
    interface Store {
        fun get(key: String): Long?
        /** Writes [ms] under [key] only when nothing is there yet. */
        fun putIfAbsent(key: String, ms: Long)
    }

    /** For tests and previews. */
    class Memory(initial: Map<String, Long> = emptyMap()) : Store {
        private val map = HashMap(initial)
        @Synchronized override fun get(key: String): Long? = map[key]
        @Synchronized override fun putIfAbsent(key: String, ms: Long) { map.putIfAbsent(key, ms) }
    }

    /** The device's store; the app installs it before the audits index loads. null (JVM tests, previews): nothing recorded, every lookup reads as now. */
    @Volatile var store: Store? = null

    fun key(incident: AuditIndex.Incident): String {
        val scope = incident.scope.map { "${it.kind}:${it.id}" }.sortedWith(byUtf8).joinToString(",")
        return "incidentFirstSeen.$scope|${incident.window.from}|${incident.window.to ?: "open"}"
    }

    /**
     * iOS sorts by `Array($0.utf8).lexicographicallyPrecedes`. String.compareTo compares UTF-16 units, which differs from UTF-8 byte
     * order for characters above U+FFFF against U+E000..U+FFFF; ids are verbatim from index.json, so compare the bytes (unsigned).
     */
    private val byUtf8 = Comparator<String> { a, b ->
        val x = a.encodeToByteArray(); val y = b.encodeToByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val c = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (c != 0) return@Comparator c
        }
        x.size - y.size
    }

    /** This device's first load of [incident]; null when none is recorded (the rule then reads now). */
    fun ms(incident: AuditIndex.Incident, store: Store? = this.store): Long? = store?.get(key(incident))

    /** The index load that shows these records (AuditIndex): once per record, never overwritten. */
    fun record(incidents: Collection<AuditIndex.Incident>, nowMs: Long, store: Store? = this.store) {
        store ?: return
        for (incident in incidents) store.putIfAbsent(key(incident), nowMs)
    }

    /** The lookup every surface defaults to: the device store, read at call time. */
    val device: (AuditIndex.Incident) -> Long? = { ms(it) }
}
