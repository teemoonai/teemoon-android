// ports: teemoonTests/TitleLockTintTests.swift (iOS v1.2.1; its 19 expectations, case for case: iosTitleLockTintTestsCaseForCase)
// The title pill's E2EE lock, one tint per trust state (the maintainer 2026-12-08 via pm: "Yes lock green on title"; the approved stills are
// private notes). Verified reads the trust page's sealing-step green (TeemoonColors.verified), so the
// two are one signal; verifying still breathes in the secondary grey; a failure red. A near.ai incident no longer turns it orange (backlog #8,
// The maintainer 2026-12-12 via pm: "the hack notice is informational and shouldn't change to orange. the attestation lock and the title lock should
// have same color"): IncidentInformationalTest. iOS's incident rows below are Android's new rule until iOS follows.
// Backlog #9 (pm's call for 1.2.1, after the maintainer 2026-12-10 on the incident sheet: "Why is the color that awful", and his 2026-12-12 rule
// above, the lock and the hero one colour): MARKS in the orange state — the hero's shield, the lock — wear the one warning orange,
// Palette.warningMark (systemOrange #FF9500 / #FF9F0A); orange TEXT keeps #A84D08. The lock is still exactly the hero's mark colour
// (TrustTone.markColor). iOS's orange "(hero)"/"(lock)" rows and aFlaggedRunIsOrange expect the mark until iOS follows.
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
    private val palettes = Themes.all.flatMap { listOf(it.palette(false), it.palette(true)) }

    @Test fun verifiedIsTheVerifiedGreen() = palettes.forEach { p ->
        assertEquals(p.green, TitleLockTint.of(TrustTone.OK, TrustTone.OK, p))
    }

    @Test fun verifyingIsTheGreyItBreathesInToday() = palettes.forEach { p ->
        assertEquals(p.secondaryLabel, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.NEUTRAL, p))
    }

    @Test fun failureIsRedOverEverything() = palettes.forEach { p ->
        assertEquals(p.red, TitleLockTint.of(TrustTone.FAILED, TrustTone.FAILED, p))
    }

    /** ADVISORY and NEUTRAL draw other glyphs (the orange sealed lock, the open lock, none): not this lock. */
    @Test fun otherTonesAreNotThisLock() = palettes.forEach { p ->
        assertNull(TitleLockTint.of(TrustTone.ADVISORY, TrustTone.ADVISORY, p))
        assertNull(TitleLockTint.of(TrustTone.NEUTRAL, TrustTone.NEUTRAL, p))
    }

    /** The green is a real green, not the label: a verified chat no longer draws the lock in the title's ink. */
    @Test fun verifiedIsNotTheLabel() = palettes.forEach { p ->
        check(p.green != p.label)
        assertEquals(false, TitleLockTint.of(TrustTone.OK, TrustTone.OK, p) == p.label)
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
    private fun reviewed(audit: EverydayAuditState?) = SendGateFixtures.snapshot {}.let { it.chip.tone to heroTone(it.summary.headerSeverity, audit) }

    private val heroRows = listOf(
        HeroRow("verified", TrustTone.OK) { snap {} },
        HeroRow("LEAKS review", TrustTone.ADVISORY) { reviewed(EverydayAuditState.LEAKS) },
        HeroRow("COMPROMISABLE review", TrustTone.ADVISORY) { reviewed(EverydayAuditState.REVIEWED_WITH_CAVEAT) },
        HeroRow("unchecked provenance", TrustTone.ADVISORY) { snap { it.imageProvenance = null; it.provenanceUnchecked = true } },
        // a flagged / failed run is the header severity's ADVISORY / FAILED under an OK state (AttestationHeroCopyTest.runResultDemotesTheHero);
        // the chip is the baseline's verified one, as on iOS's case (a TLS-inconclusive fixture also turns the chip ADVISORY: its own orange glyph)
        HeroRow("flagged run", TrustTone.ADVISORY) { SendGateFixtures.snapshot {}.chip.tone to heroTone(AttestationSummary.HeaderSeverity.ADVISORY, EverydayAuditState.REVIEWED) },
        HeroRow("failed run", TrustTone.FAILED) { SendGateFixtures.snapshot {}.chip.tone to heroTone(AttestationSummary.HeaderSeverity.FAILED, EverydayAuditState.REVIEWED) },
    )

    @Test fun theLockIsTheHerosColourInEveryHeroState() {
        // every row is checked and every miss named, so one red run shows each state that disagrees
        val misses = heroRows.mapNotNull { r ->
            val (chip, hero) = r.state()
            assertEquals("${r.name}: the hero's own tone", r.hero, hero)
            assertEquals("${r.name}: the title shows the verified lock (the audited case)", TrustTone.OK, chip)
            r.name.takeIf { palettes.any { p -> TitleLockTint.of(chip, hero, p) != hero.markColor(p) } }
        }
        assertEquals("the title lock is not the hero's colour for", emptyList<String>(), misses)
    }

    /** iOS's rule wins (b7eb3816): only the verified lock reads the hero; verifying breathes grey whatever the hero says. */
    @Test fun onlyTheVerifiedLockReadsTheHero() = palettes.forEach { p ->
        assertEquals(p.secondaryLabel, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.ADVISORY, p))
        assertEquals(p.secondaryLabel, TitleLockTint.of(TrustTone.VERIFYING, TrustTone.FAILED, p))
        assertEquals("the hero's red, no incident above it any more (backlog #8)", p.red, TitleLockTint.of(TrustTone.OK, TrustTone.FAILED, p))
        assertEquals("iOS's neutral hero is .label", p.label, TitleLockTint.of(TrustTone.OK, TrustTone.NEUTRAL, p))
    }

    // --- iOS TitleLockTintTests (iOS v1.2.1), case for case (19 expectations, 17 left). Its chip modes map to the title's chip tone:
    // verified -> OK, verifying -> VERIFYING, hardBlock/mismatch -> FAILED, softDegrade -> ADVISORY; its HeaderSeverity to the hero's TrustTone.
    // Backlog #8 (the maintainer 2026-12-12): the incident input is gone. iOS's theIncidentIsOrange rows now expect the lock as if there were no
    // incident (green verified, grey verifying), its incident-with-failure rows stay red, and its two "everyday incident" hero rows are
    // dropped (heroTone has no incident input). iOS still has them: the ports map records this divergence until iOS follows.
    private data class IosCase(val name: String, val chip: TrustTone, val hero: () -> TrustTone, val expected: (TeemoonPalette) -> androidx.compose.ui.graphics.Color?)

    private val iosCases = listOf(
        IosCase("verifiedIsTheTrustPagesGreen", TrustTone.OK, { TrustTone.OK }, { it.green }),
        IosCase("verifyingBreathesGrey", TrustTone.VERIFYING, { TrustTone.NEUTRAL }, { it.secondaryLabel }),
        IosCase("theIncidentIsOrange → informational: verified", TrustTone.OK, { TrustTone.OK }, { it.green }),
        IosCase("theIncidentIsOrange → informational: verifying", TrustTone.VERIFYING, { TrustTone.NEUTRAL }, { it.secondaryLabel }),
        IosCase("aFailureIsRed: hardBlock, incident, hero ok", TrustTone.FAILED, { TrustTone.OK }, { it.red }),
        IosCase("aFailureIsRed: hardBlock, degraded, hero failed", TrustTone.FAILED, { TrustTone.FAILED }, { it.red }),
        IosCase("aFailureIsRed: mismatch, incident, hero ok", TrustTone.FAILED, { TrustTone.OK }, { it.red }),
        IosCase("aFailureIsRed: mismatch, degraded, hero failed", TrustTone.FAILED, { TrustTone.FAILED }, { it.red }),
        // iOS: .label, the soft degrade's own open lock; Android draws that glyph at the call site, so this lock is null
        IosCase("aDegradedSessionIsNotGreen", TrustTone.ADVISORY, { TrustTone.ADVISORY }, { null }),
        IosCase("hero orange: a LEAKS review (hero)", TrustTone.OK, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.LEAKS) }, { Palette.warningMark.of(it.dark) }),
        IosCase("hero orange: a LEAKS review (lock)", TrustTone.OK, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.LEAKS) }, { Palette.warningMark.of(it.dark) }),
        IosCase("hero orange: COMPROMISABLE review (hero)", TrustTone.OK, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.REVIEWED_WITH_CAVEAT) }, { Palette.warningMark.of(it.dark) }),
        IosCase("hero orange: COMPROMISABLE review (lock)", TrustTone.OK, { heroTone(AttestationSummary.HeaderSeverity.OK, EverydayAuditState.REVIEWED_WITH_CAVEAT) }, { Palette.warningMark.of(it.dark) }),
        IosCase("hero orange: unchecked provenance (hero)", TrustTone.OK, { heroTone(AttestationSummary.HeaderSeverity.OK, null, provenanceUnchecked = true) }, { Palette.warningMark.of(it.dark) }),
        IosCase("hero orange: unchecked provenance (lock)", TrustTone.OK, { heroTone(AttestationSummary.HeaderSeverity.OK, null, provenanceUnchecked = true) }, { Palette.warningMark.of(it.dark) }),
        IosCase("aFlaggedRunIsOrange", TrustTone.OK, { TrustTone.ADVISORY }, { Palette.warningMark.of(it.dark) }),
        IosCase("aFailedRunIsRed", TrustTone.OK, { TrustTone.FAILED }, { it.red }),
    )

    @Test fun iosTitleLockTintTestsCaseForCase() {
        check(iosCases.size == 17)
        val misses = iosCases.mapNotNull { c ->
            val hero = c.hero()
            // the "(hero)" rows are iOS's `hero == .advisory` expectation: the hero's own colour is orange
            val got = if (c.name.endsWith("(hero)")) { p: TeemoonPalette -> hero.markColor(p) } else { p: TeemoonPalette -> TitleLockTint.of(c.chip, hero, p) }
            c.name.takeIf { palettes.any { p -> got(p) != c.expected(p) } }
        }
        assertEquals("rows that differ from iOS", emptyList<String>(), misses)
    }

    /** A flagged run: the hero's shield and the lock are both the one warning orange (backlog #9), so lock == hero holds. */
    @Test fun aFlaggedRunIsTheWarningMarkOnBoth() = palettes.forEach { p ->
        assertEquals("hero", Palette.warningMark.of(p.dark), TrustTone.ADVISORY.markColor(p))
        assertEquals("lock", Palette.warningMark.of(p.dark), TitleLockTint.of(TrustTone.OK, TrustTone.ADVISORY, p))
    }

    /** Orange TEXT is not a mark: the tone's text colour keeps the text orange (#A84D08 in light) for contrast. */
    @Test fun orangeTextKeepsTheTextOrange() = palettes.forEach { p -> assertEquals(p.orange, TrustTone.ADVISORY.color(p)) }

    // The incident rows (open/closed, seen/unseen) moved to IncidentInformationalTest: backlog #8, the maintainer 2026-12-12, the incident no longer
    // colours the hero or the lock (they were orange while open or unseen: the maintainer 2026-12-09 "Yes, green after the notice is read").
}
