// ports: teemoonTests/TitleLockTintTests.swift (iOS v1.2.0; its 19 expectations, case for case: iosTitleLockTintTestsCaseForCase)
// The title pill's E2EE lock, one tint per trust state (the maintainer 2026-12-08 via pm: "Yes lock green on title"; the approved stills are
// private notes). Verified reads the trust page's sealing-step green (TeemoonColors.verified), so the
// two are one signal; verifying still breathes in the secondary grey; the incident stays orange and a failure red. Red > orange > green.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleLockTintTest {
    private val palettes = Themes.defined.flatMap { listOf(it.palette(false), it.palette(true)) }

    @Test fun verifiedIsTheVerifiedGreen() = palettes.forEach { p ->
        assertEquals(p.green, TitleLockTint.of(TrustTone.OK, TrustTone.OK, incidentOrange = false, p))
    }

    @Test fun verifyingIsTheGreyItBreathesInToday() = palettes.forEach { p ->
        assertEquals(p.secondaryLabel, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.NEUTRAL, incidentOrange = false, p))
    }

    @Test fun theIncidentIsOrangeOverGreenAndGrey() = palettes.forEach { p ->
        assertEquals(p.orange, TitleLockTint.of(TrustTone.OK, TrustTone.OK, incidentOrange = true, p))
        assertEquals(p.orange, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.NEUTRAL, incidentOrange = true, p))
    }

    @Test fun failureIsRedOverEverything() = palettes.forEach { p ->
        assertEquals(p.red, TitleLockTint.of(TrustTone.FAILED, TrustTone.FAILED, incidentOrange = false, p))
        assertEquals(p.red, TitleLockTint.of(TrustTone.FAILED, TrustTone.FAILED, incidentOrange = true, p))
    }

    /** ADVISORY and NEUTRAL draw other glyphs (the orange sealed lock, the open lock, none): not this lock. */
    @Test fun otherTonesAreNotThisLock() = palettes.forEach { p ->
        assertNull(TitleLockTint.of(TrustTone.ADVISORY, TrustTone.ADVISORY, incidentOrange = false, p))
        assertNull(TitleLockTint.of(TrustTone.NEUTRAL, TrustTone.NEUTRAL, incidentOrange = false, p))
    }

    /** The green is a real green, not the label: a verified chat no longer draws the lock in the title's ink. */
    @Test fun verifiedIsNotTheLabel() = palettes.forEach { p ->
        check(p.green != p.label)
        assertEquals(false, TitleLockTint.of(TrustTone.OK, TrustTone.OK, incidentOrange = false, p) == p.label)
    }

    // --- The lock follows the trust page's hero (release audit 2026-12-09, LOW): the chip says verified (TrustTone.OK), and the
    // hero is computed the way the trust page computes it (heroTone over AttestationSummary.headerSeverity), never re-derived here.

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun online() { NearAIModelCatalog.tierListSeenOverride = null }

    /** A row: the chip's tone and the trust page's hero tone, both as trustSnapshot derives them (the review and incident rows feed heroTone the trust page's own way). */
    private data class HeroRow(val name: String, val hero: TrustTone, val state: () -> Pair<TrustTone, TrustTone>)
    private fun snap(change: (ConfidentialSession) -> Unit) = SendGateFixtures.snapshot(change).let { it.chip.tone to it.heroTone }
    private fun reviewed(audit: EverydayAuditState?, incidentEveryday: Boolean) = SendGateFixtures.snapshot {}.let { it.chip.tone to heroTone(it.summary.headerSeverity, audit, incidentEveryday = incidentEveryday) }

    private val heroRows = listOf(
        HeroRow("verified", TrustTone.OK) { snap {} },
        HeroRow("LEAKS review", TrustTone.ADVISORY) { reviewed(EverydayAuditState.LEAKS, false) },
        HeroRow("COMPROMISABLE review", TrustTone.ADVISORY) { reviewed(EverydayAuditState.REVIEWED_WITH_CAVEAT, false) },
        HeroRow("unchecked provenance", TrustTone.ADVISORY) { snap { it.imageProvenance = null; it.provenanceUnchecked = true } },
        // an incident the hero counts (open, or its sheet unseen: IncidentSheetTest has the seen/open rows), with the lock's own incident flag off
        HeroRow("everyday incident", TrustTone.ADVISORY) { reviewed(EverydayAuditState.REVIEWED, true) },
        // a flagged / failed run is the header severity's ADVISORY / FAILED under an OK state (AttestationHeroCopyTest.runResultDemotesTheHero);
        // the chip is the baseline's verified one, as on iOS's case (a TLS-inconclusive fixture also turns the chip ADVISORY: its own orange glyph)
        HeroRow("flagged run", TrustTone.ADVISORY) { SendGateFixtures.snapshot {}.chip.tone to heroTone(AttestationSummary.HeaderSeverity.ADVISORY, EverydayAuditState.REVIEWED, incidentEveryday = false) },
        HeroRow("failed run", TrustTone.FAILED) { SendGateFixtures.snapshot {}.chip.tone to heroTone(AttestationSummary.HeaderSeverity.FAILED, EverydayAuditState.REVIEWED, incidentEveryday = false) },
    )

    @Test fun theLockIsTheHerosColourInEveryHeroState() {
        // every row is checked and every miss named, so one red run shows each state that disagrees
        val misses = heroRows.mapNotNull { r ->
            val (chip, hero) = r.state()
            assertEquals("${r.name}: the hero's own tone", r.hero, hero)
            assertEquals("${r.name}: the title shows the verified lock (the audited case)", TrustTone.OK, chip)
            r.name.takeIf { palettes.any { p -> TitleLockTint.of(chip, hero, incidentOrange = false, p) != hero.color(p) } }
        }
        assertEquals("the title lock is not the hero's colour for", emptyList<String>(), misses)
    }

    /** iOS's rule wins (b7eb3816): only the verified lock reads the hero; verifying breathes grey whatever the hero says, and the incident's orange comes before the hero's red. */
    @Test fun onlyTheVerifiedLockReadsTheHero() = palettes.forEach { p ->
        assertEquals(p.secondaryLabel, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.ADVISORY, incidentOrange = false, p))
        assertEquals(p.secondaryLabel, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.FAILED, incidentOrange = false, p))
        assertEquals(p.orange, TitleLockTint.of(TrustTone.OK, TrustTone.FAILED, incidentOrange = true, p))
        assertEquals("iOS's neutral hero is .label", p.label, TitleLockTint.of(TrustTone.OK, TrustTone.NEUTRAL, incidentOrange = false, p))
    }

    // --- iOS TitleLockTintTests (iOS v1.2.0), case for case (19 expectations). Its chip modes map to the title's chip tone:
    // verified -> OK, verifying -> VERIFYING, hardBlock/mismatch -> FAILED, softDegrade -> ADVISORY; its HeaderSeverity to the hero's TrustTone.
    private data class IosCase(val name: String, val chip: TrustTone, val incident: Boolean, val hero: () -> TrustTone, val expected: (TeemoonPalette) -> androidx.compose.ui.graphics.Color?)

    private val iosCases = listOf(
        IosCase("verifiedIsTheTrustPagesGreen", TrustTone.OK, false, { TrustTone.OK }, { it.green }),
        IosCase("verifyingBreathesGrey", TrustTone.VERIFYING, false, { TrustTone.NEUTRAL }, { it.secondaryLabel }),
        IosCase("theIncidentIsOrange: verified", TrustTone.OK, true, { TrustTone.OK }, { it.orange }),
        IosCase("theIncidentIsOrange: verifying", TrustTone.VERIFYING, true, { TrustTone.NEUTRAL }, { it.orange }),
        IosCase("aFailureIsRed: hardBlock, incident, hero ok", TrustTone.FAILED, true, { TrustTone.OK }, { it.red }),
        IosCase("aFailureIsRed: hardBlock, degraded, hero failed", TrustTone.FAILED, false, { TrustTone.FAILED }, { it.red }),
        IosCase("aFailureIsRed: mismatch, incident, hero ok", TrustTone.FAILED, true, { TrustTone.OK }, { it.red }),
        IosCase("aFailureIsRed: mismatch, degraded, hero failed", TrustTone.FAILED, false, { TrustTone.FAILED }, { it.red }),
        // iOS: .label, the soft degrade's own open lock; Android draws that glyph at the call site, so this lock is null
        IosCase("aDegradedSessionIsNotGreen", TrustTone.ADVISORY, false, { TrustTone.ADVISORY }, { null }),
        IosCase("hero orange: a LEAKS review (hero)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.LEAKS, incidentEveryday = false) }, { TrustTone.ADVISORY.color(it) }),
        IosCase("hero orange: a LEAKS review (lock)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.LEAKS, incidentEveryday = false) }, { it.orange }),
        IosCase("hero orange: COMPROMISABLE review (hero)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.REVIEWED_WITH_CAVEAT, incidentEveryday = false) }, { TrustTone.ADVISORY.color(it) }),
        IosCase("hero orange: COMPROMISABLE review (lock)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.REVIEWED_WITH_CAVEAT, incidentEveryday = false) }, { it.orange }),
        IosCase("hero orange: unchecked provenance (hero)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, null, provenanceUnchecked = true, incidentEveryday = false) }, { TrustTone.ADVISORY.color(it) }),
        IosCase("hero orange: unchecked provenance (lock)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, null, provenanceUnchecked = true, incidentEveryday = false) }, { it.orange }),
        IosCase("hero orange: an everyday incident (hero)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, null, incidentEveryday = true) }, { TrustTone.ADVISORY.color(it) }),
        IosCase("hero orange: an everyday incident (lock)", TrustTone.OK, false, { heroTone(AttestationSummary.HeaderSeverity.OK, null, incidentEveryday = true) }, { it.orange }),
        IosCase("aFlaggedRunIsOrange", TrustTone.OK, false, { TrustTone.ADVISORY }, { it.orange }),
        IosCase("aFailedRunIsRed", TrustTone.OK, false, { TrustTone.FAILED }, { it.red }),
    )

    @Test fun iosTitleLockTintTestsCaseForCase() {
        check(iosCases.size == 19)
        val misses = iosCases.mapNotNull { c ->
            val hero = c.hero()
            // the "(hero)" rows are iOS's `hero == .advisory` expectation: the hero's own colour is orange
            val got = if (c.name.endsWith("(hero)")) { p: TeemoonPalette -> hero.color(p) } else { p: TeemoonPalette -> TitleLockTint.of(c.chip, hero, c.incident, p) }
            c.name.takeIf { palettes.any { p -> got(p) != c.expected(p) } }
        }
        assertEquals("rows that differ from iOS", emptyList<String>(), misses)
    }

    // --- the maintainer 2026-12-09 in pm: "Yes, green after the notice is read" (1.2.0, both apps). The hero, and so the title lock, is
    // orange for an incident only while it is OPEN or its sheet is unseen on this device (seen is per incident: IncidentSheetSeen);
    // a CLOSED incident, once seen, leaves them green. The card stays on the trust page for the everyday period either way. Only
    // the hero's incident input changes. (IncidentSheetTest's fixtures: TrustUi112Fixtures, the same incident open and closed.)
    private val f = TrustUi112Fixtures
    private fun withIncident(i: ai.teemoon.confidential.AuditIndex.Incident) =
        ai.teemoon.confidential.AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = ai.teemoon.confidential.AuditIndex.Incidents(mapOf(TrustUi112Fixtures.PAGE to i))))
    private fun openIncident() = withIncident(f.incident.copy(status = "open", window = ai.teemoon.confidential.AuditIndex.Incident.Window("2026-11-06", null)))
    /** reopened: an open record that already names an end (IncidentNotice.isOpen) */
    private fun reopened() = withIncident(f.incident.copy(status = "open"))
    private fun sealed(audit: ai.teemoon.confidential.AuditIndex, seen: IncidentSheetSeen): TrustSnapshot { val (s, p) = f.settled(TrustUi112Fixtures.NOW); return trustSnapshot(s, p, audit = audit, incidentSeen = seen::isSeen) }

    @Test fun theHeroAndTheLockAreOrangeForAnIncidentOnlyWhileOpenOrUnseen() {
        data class Row(val name: String, val audit: () -> ai.teemoon.confidential.AuditIndex, val markSeen: Boolean, val hero: TrustTone)
        val rows = listOf(
            Row("closed, unseen", { f.audit() }, false, TrustTone.ADVISORY),
            Row("closed, seen", { f.audit() }, true, TrustTone.OK),
            Row("open, unseen", { openIncident() }, false, TrustTone.ADVISORY),
            Row("open, seen", { openIncident() }, true, TrustTone.ADVISORY),
            Row("reopened, seen", { reopened() }, true, TrustTone.ADVISORY),
        )
        val misses = rows.mapNotNull { r ->
            val seen = IncidentSheetSeen(InMemoryPrefs())
            if (r.markSeen) seen.markSeen(sealed(r.audit(), seen).incidentSheet!!)
            val t = sealed(r.audit(), seen)
            assertEquals("${r.name}: the chip is verified", TrustTone.OK, t.chip.tone)
            org.junit.Assert.assertNotNull("${r.name}: the trust card stays", t.everydayIncident)
            val lockIsHero = palettes.all { p -> TitleLockTint.of(t.chip.tone, t.heroTone, t.incidentLockOrange, p) == t.heroTone.color(p) }
            "${r.name}: hero ${t.heroTone}, lock is hero $lockIsHero".takeIf { t.heroTone != r.hero || !lockIsHero }
        }
        assertEquals(emptyList<String>(), misses)
    }
}
