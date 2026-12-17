// android-only (backlog #8, 1.2.1). The maintainer 2026-12-12 via pm: "the problem is that the near.ai hack notification made the lock orange. i think the
// solution is that the hack notice is inforrmational and shouldnt change to orange. the attestation lock and the title lock should have same color".
//
// A near.ai incident, open or closed, its sheet seen or not, over a clean verified attestation: the trust page's hero and the title lock are the
// record's own colour (green), the same colour, and the chip stays verified (the banner title's "sealed" stamp read it; that
// title was deleted with the hidden themes, 2026-12-09). The incident keeps its own surfaces (the one-time sheet, the trust
// card, the capsule, the divider, the chat filter): those read TrustSnapshot.incidents / incidentSheet / everydayIncident, untouched here.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class IncidentInformationalTest {
    private val f = TrustUi112Fixtures
    private val palettes = Themes.all.flatMap { listOf(it.palette(false), it.palette(true)) }

    // the model's tier known (TEE_OWN) and the list seen, offline, as TitleLockTintTest sets it: else the chip holds at verifying
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun online() { NearAIModelCatalog.tierListSeenOverride = null }

    private fun withIncident(i: AuditIndex.Incident) = AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = AuditIndex.Incidents(mapOf(TrustUi112Fixtures.PAGE to i))))
    private fun openIncident() = withIncident(f.incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-06", null)))
    private fun reopened() = withIncident(f.incident.copy(status = "open"))
    private fun sealed(audit: AuditIndex, seen: IncidentSheetSeen): TrustSnapshot { val (s, p) = f.settled(TrustUi112Fixtures.NOW); return trustSnapshot(s, p, audit = audit, incidentSeen = seen::isSeen) }

    /** What the title draws for [t]: the lock's tint in [p] (ChatScreen's titleLeading, verified chip), and whether the chip stays verified. */
    private fun lock(t: TrustSnapshot, p: TeemoonPalette) = TitleLockTint.of(t.chip.tone, t.heroTone, p)
    private fun stamp(t: TrustSnapshot) = t.chip.mode == ai.teemoon.confidential.TrustChipMode.VERIFIED

    @Test fun anIncidentLeavesTheHeroAndTheTitleLockGreenAndTheSame() {
        data class Row(val name: String, val audit: () -> AuditIndex, val markSeen: Boolean)
        val rows = listOf(
            Row("open, unseen", { openIncident() }, false),
            Row("open, seen", { openIncident() }, true),
            Row("reopened, seen", { reopened() }, true),
            Row("closed, unseen", { f.audit() }, false),
            Row("closed, seen", { f.audit() }, true),
        )
        val misses = rows.mapNotNull { r ->
            val seen = IncidentSheetSeen(InMemoryPrefs())
            if (r.markSeen) seen.markSeen(sealed(r.audit(), seen).incidentSheet!!)
            val t = sealed(r.audit(), seen)
            assertEquals("${r.name}: the chip is verified", TrustTone.OK, t.chip.tone)
            assertNotNull("${r.name}: the trust card stays", t.everydayIncident)
            val lockGreen = palettes.all { p -> lock(t, p) == p.green && lock(t, p) == t.heroTone.color(p) }
            "${r.name}: hero ${t.heroTone}, lock green and the hero's $lockGreen, stamp ${stamp(t)}".takeIf { t.heroTone != TrustTone.OK || !lockGreen || !stamp(t) }
        }
        assertEquals("the incident is informational: it turns neither the hero nor the title lock orange, nor demotes the verified chip", emptyList<String>(), misses)
    }

    @Test fun theIncidentKeepsItsOwnSurfaces() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        val t = sealed(openIncident(), seen)
        assertNotNull("the one-time sheet still shows until seen", t.incidentSheet)
        assertNotNull("the trust card still shows", t.everydayIncident)
        assertEquals("the expert incidents row still lists it", 1, t.incidents.size)
    }
}
