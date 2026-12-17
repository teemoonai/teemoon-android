// android leads; iOS ports from this commit (1.1.2 incident warning: the maintainer's pick "B + lock tweak", 2026-11-27 in pm,
// private notes). The sheet as the trust state holder derives it; since backlog #8 (2026-12-12) the lock is not the incident's.
package ai.teemoon.app

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.IncidentSheetCopy
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.AttestationState
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

class IncidentSheetTest {
    /**
     * Backlog #8 (the maintainer 2026-12-12 via pm: "the hack notice is informational and shouldn't change to orange. the attestation lock and the
     * title lock should have same color"): the incident adds no tint. The hero (and so the title lock) is the record's own: green on this
     * verified fixture, neutral on a plain chat. These rows asserted the lock orange while open or unseen until then (the maintainer 2026-11-27).
     */
    private fun noIncidentTint(t: TrustSnapshot) = t.heroTone == (if (t.state == AttestationState.NONE) TrustTone.NEUTRAL else TrustTone.OK)

    private val f = TrustUi112Fixtures
    private val now: Instant = TrustUi112Fixtures.NOW

    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((ai.teemoon.confidential.AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null }

    /** The same incident still open: no end (the live shape of an ongoing record). */
    private fun openNoEnd() = withIncident(f.incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-06", null)))
    /** An open record that already names an end (index_page.py allows it): still open (IncidentNotice.isOpen). */
    private fun openWithEnd() = withIncident(f.incident.copy(status = "open"))
    private fun withIncident(i: AuditIndex.Incident) = AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = AuditIndex.Incidents(mapOf(TrustUi112Fixtures.PAGE to i))))

    private fun sealed(audit: AuditIndex, seen: IncidentSheetSeen): TrustSnapshot { val (s, p) = f.settled(now); return trustSnapshot(s, p, audit = audit, incidentSeen = seen::isSeen) }
    /** A plain near.ai model (Kimi K3-like): nothing to attest, still on near.ai. */
    private fun plain(provider: Provider, audit: AuditIndex, seen: IncidentSheetSeen): TrustSnapshot {
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { now }),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        return trustSnapshot(s, provider, audit = audit, incidentSeen = seen::isSeen)
    }
    private val kimi = Provider.nearAI.copy(model = "moonshotai/kimi-k3")

    @Test fun theSheetShowsOnceAndNeverAgainAcrossARestart() {
        val prefs = InMemoryPrefs()
        val seen = IncidentSheetSeen(prefs)
        val first = sealed(f.audit(), seen)
        assertEquals("the first near.ai chat after the update shows the sheet", TrustUi112Fixtures.PAGE, first.incidentSheet?.page)
        seen.markSeen(first.incidentSheet!!)   // "got it", a swipe, the scrim or back: every way out is IncidentSheetHost's onClosed
        assertNull("closed, it doesn't come back", sealed(f.audit(), seen).incidentSheet)
        val relaunched = IncidentSheetSeen(prefs)
        assertNull("nor after a restart", sealed(f.audit(), relaunched).incidentSheet)
        assertNull("nor on another near.ai chat", plain(kimi, f.audit(), relaunched).incidentSheet)
        assertEquals(true, prefs.getBoolean(IncidentSheetSeen.key(first.incidentSheet)))
    }

    @Test fun seenIsPerIncident() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        seen.markSeen(sealed(f.audit(), seen).incidentSheet!!.copy(page = "incidents/some-other.md"))
        assertNotNull("another incident's close doesn't hide this one", sealed(f.audit(), seen).incidentSheet)
    }

    @Test fun markSeenBumpsTheRevisionOnce() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        val n = sealed(f.audit(), seen).incidentSheet!!
        seen.markSeen(n); seen.markSeen(n)
        assertEquals(1, seen.revision.value)
    }

    @Test fun itShowsOnAPlainNearAIChatAndASealedOneButNeverAnotherProvider() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        val k = plain(kimi, f.audit(), seen)
        assertEquals(AttestationState.NONE, k.state)
        assertNotNull("a plain near.ai model (Kimi K3) gets the sheet", k.incidentSheet)
        assertNotNull("a sealed near.ai model gets the sheet", sealed(f.audit(), seen).incidentSheet)
        for (other in listOf(Provider.fireworks, Provider.openRouter, Provider.nvidia)) {
            val o = plain(other, f.audit(), seen)
            assertNull("${other.name} never shows it", o.incidentSheet)
            assertTrue("${other.name}'s lock is never tinted for it", noIncidentTint(o))
        }
    }

    @Test fun aClosedIncidentTintsNothingSeenOrNot() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        val before = sealed(f.audit(), seen)
        assertTrue("no tint before the sheet is seen either (backlog #8)", noIncidentTint(before))
        seen.markSeen(before.incidentSheet!!)
        val after = sealed(f.audit(), seen)
        assertTrue("a closed incident, seen: no tint", noIncidentTint(after))
        assertEquals(TrustTone.OK, after.chip.tone)
        assertNotNull("the trust card stays", after.everydayIncident)
        assertTrue("a plain chat draws no lock for it", noIncidentTint(plain(kimi, f.audit(), seen)))
    }

    @Test fun anOpenIncidentTintsNothingBeforeOrAfterTheSheet() {
        for (audit in listOf(openNoEnd(), openWithEnd())) {
            val seen = IncidentSheetSeen(InMemoryPrefs())
            assertTrue(noIncidentTint(sealed(audit, seen)))
            assertTrue(noIncidentTint(plain(kimi, audit, seen)))
            seen.markSeen(sealed(audit, seen).incidentSheet!!)
            assertNull(sealed(audit, seen).incidentSheet)
            assertTrue("open: no tint after the sheet either", noIncidentTint(sealed(audit, seen)))
            assertTrue("open: nor a plain chat's", noIncidentTint(plain(kimi, audit, seen)))
        }
    }

    @Test fun theOpenTitleIsUsedWhileTheIncidentIsOpen() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        assertEquals("near.ai had a security incident, 6–8 nov", IncidentSheetCopy.title(sealed(f.audit(), seen).incidentSheet!!))
        assertEquals("near.ai has a security incident that began 6 nov", IncidentSheetCopy.title(sealed(openNoEnd(), seen).incidentSheet!!))
        assertEquals("an open record with an end date is still open", "near.ai has a security incident that began 6 nov", IncidentSheetCopy.title(sealed(openWithEnd(), seen).incidentSheet!!))
    }

    /** The everyday-period rule ends it (IncidentWarning.level: window.to + 30 days = 2026-12-08 for a device that loaded it then): no sheet after. */
    @Test fun itEndsWithTheEverydayPeriod() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        val (s, p) = f.settled(TrustUi112Fixtures.AFTER)
        val after = trustSnapshot(s, p, audit = f.audit(), incidentSeen = seen::isSeen, firstSeen = f.firstSeen)
        assertNull(after.incidentSheet)
        assertTrue(noIncidentTint(after))
        assertTrue("the expert row still lists it", after.incidents.isNotEmpty())
        // The maintainer 2026-12-08: "The incident screen should stay for a month after launch, not dismiss tomorrow." A device that first
        // loads the record on 2026-12-11 shows the sheet on 2026-12-12, past the window's own 30 days (the lock stays untinted: backlog #8).
        val launched = trustSnapshot(s, p, audit = f.audit(), incidentSeen = seen::isSeen,
            firstSeen = { java.time.Instant.parse("2026-12-11T00:00:00Z").toEpochMilli() })
        assertTrue(launched.incidentSheet != null)
        assertTrue(noIncidentTint(launched))
    }

    // ── audit on b253688a ─────────────────────────────────────────────────────────────────────────────────────────────

    private val closedPage = "incidents/2026-11-06-a-closed.md"
    private val openPage = "incidents/2026-11-20-b-open.md"
    private fun two() = AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = AuditIndex.Incidents(mapOf(
        closedPage to f.incident, openPage to f.incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-20", null))))))
    private fun markSeen(seen: IncidentSheetSeen, n: ai.teemoon.confidential.IncidentNotice.Notice) = seen.markSeen(n)

    /** FIX 1: a seen closed record that sorts first must not hide an unseen open one's sheet. */
    @Test fun aSeenClosedRecordDoesNotHideAnOpenOne() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        val first = sealed(two(), seen)
        assertEquals("both warn everyday", 2, first.incidents.count { it.everyday })
        markSeen(seen, first.incidents.first { it.page == closedPage })
        val after = sealed(two(), seen)
        assertEquals("the open record's sheet still shows", openPage, after.incidentSheet?.page)
        assertTrue("the open record adds no tint", noIncidentTint(after))
        markSeen(seen, after.incidentSheet!!)
        val both = sealed(two(), seen)
        assertNull(both.incidentSheet)
        assertTrue("open, seen: no tint", noIncidentTint(both))
    }

    /** FIX 1: with both unseen, the open record's sheet comes first. */
    @Test fun anOpenRecordsSheetComesFirst() {
        assertEquals(openPage, sealed(two(), IncidentSheetSeen(InMemoryPrefs())).incidentSheet?.page)
    }

    /** FIX 2: "seen" is of the record as it was; the same page reopened, or with a wider window, shows the sheet again. */
    @Test fun aMateriallyChangedRecordShowsAgain() {
        val seen = IncidentSheetSeen(InMemoryPrefs())
        markSeen(seen, sealed(f.audit(), seen).incidentSheet!!)
        assertNull(sealed(f.audit(), seen).incidentSheet)
        assertEquals("closed → open on the same page: shown again", TrustUi112Fixtures.PAGE, sealed(openWithEnd(), seen).incidentSheet?.page)
        val wider = withIncident(f.incident.copy(window = AuditIndex.Incident.Window("2026-11-05", "2026-11-08")))
        assertEquals("a wider window: shown again", TrustUi112Fixtures.PAGE, sealed(wider, seen).incidentSheet?.page)
    }
}
