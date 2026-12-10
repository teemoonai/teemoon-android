// Trust surfaces keep teemoon's look (iOS, "trust surfaces keep teemoon's capsule ink and fill, as their motion
// does"; iOS teemoon/Settings/CapsuleInk.swift palette(_:onTrustSurface:) and teemoonTests/CapsuleInkTests.swift
// CapsuleOnTrustSurfaceTests at f5530a53): a capsule on one (the trust ladder's provenance and "primary · own quote" tags)
// takes teemoon's tone and ink whatever theme is picked; off one (the chats list's exposure badge) it takes the picked theme's.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleTrustSurfaceTest {
    @Test fun aCapsuleOnATrustSurfaceUsesTheDefaultTheme() {
        assertSame(Themes.TEEMOON, CapsuleInk.theme(Themes.MOCHI, onTrustSurface = true))
        assertSame(Themes.MOCHI, CapsuleInk.theme(Themes.MOCHI, onTrustSurface = false))
    }

    @Test fun everyThemesTrustCapsuleDrawsTeemoonsToneAndInk() {
        var differs = 0
        for (t in Themes.defined) for (dark in listOf(false, true)) for (tone in CapsuleTone.entries) {
            val key = "${t.id.stored} ${if (dark) "dark" else "light"} $tone"
            val p = t.palette(dark); val card = p.groupedCard
            val teemoonTone = tone.of(Themes.TEEMOON.palette(dark))
            val on = CapsuleInk.drawn(tone, t, p, onTrustSurface = true, drawnOn = card)
            assertEquals("$key on a trust surface: tone", teemoonTone, on.tone)
            assertEquals("$key on a trust surface: ink", CapsuleInk.ink(teemoonTone, (CapsuleInk.cards(Themes.TEEMOON, dark) + card).distinct()), on.ink)
            assertTrue("$key on a trust surface reads ${CapsuleInk.TARGET} on the card it is drawn on",
                contrastRatio(on.ink, CapsuleInk.fill(on.tone, card)) >= CapsuleInk.TARGET)
            val off = CapsuleInk.drawn(tone, t, p, onTrustSurface = false, drawnOn = card)
            assertEquals("$key off a trust surface: the picked theme's tone", tone.of(p), off.tone)
            assertEquals("$key off a trust surface: ink", CapsuleInk.ink(tone.of(p), (CapsuleInk.cards(t, dark) + card).distinct()), off.ink)
            if (on != off) differs++
        }
        assertTrue("some picked theme draws its capsules differently from teemoon ($differs)", differs > 0)
    }
}
