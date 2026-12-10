// The glyph or label drawn on a tint fill, and the first run's download pill (design-system draft, pm 2026-11-29: bugs a and
// b of the Android inventory). Dark monochrome is #FFFFFF, dark yellow #FFD60A and dark mint #63E6E2: the send's arrow, the
// "choose where" chip's label, a filled capsule's label and a toggle's thumb were hard-coded white on them.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TintFillContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val (la, lb) = a.luminance().toDouble() to b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /**
     * Labels on the fill ("choose where", the first-run pill) at 4.5:1, and the arrow, glyphs and thumb held to it too, for
     * all 13 tints in dark (1.2.0, pm 2026-11-29: black wherever white is under 4.5; dark orange's white was 2.61).
     */
    @Test fun theInkOnEveryDarkTintReadsAtAA() {
        val failing = AppTintColor.entries.map { t ->
            val p = TeemoonPalette.dark(t)
            "$t dark" to contrast(TintFill.ink(p), p.tintFill)
        }.filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    /** Light's tints are all text shades: white on each at AA (as PaletteContrastTest.everyTintReadsAtAAInLight). */
    @Test fun theInkOnEveryLightTintReadsAtAA() {
        val failing = AppTintColor.entries.map { t -> val p = TeemoonPalette.light(t); "$t light" to contrast(TintFill.ink(p), p.tintFill) }
            .filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }

    /** The ink is the theme's own on-tint (Material's onPrimary), so a Material control on the tint agrees with the kit. */
    @Test fun theInkIsThePalettesOnTint() {
        for (t in AppTintColor.entries) for (p in listOf(TeemoonPalette.light(t), TeemoonPalette.dark(t))) assertTrue("$t", TintFill.ink(p) == p.onTint)
    }

    /**
     * The first run's "download · 2.4 gb" pill is the primary pill (pm 2026-11-29): the tint under the on-tint ink, the same
     * pair as the "choose where" chip; every tint holds it at AA in both modes since onTint's 4.5:1 rule (1.2.0).
     */
    @Test fun theFirstRunPillIsTheTintUnderItsInkAndReadsAtAAInBothModes() {
        for (t in AppTintColor.entries) for (p in listOf(TeemoonPalette.light(t), TeemoonPalette.dark(t))) {
            assertEquals("$t", p.tintFill, FirstRunPill.fill(p)); assertEquals("$t", TintFill.ink(p), FirstRunPill.label(p))
        }
        val failing = AppTintColor.entries.flatMap { t -> listOf(TeemoonPalette.light(t), TeemoonPalette.dark(t)).map { p -> "$t ${if (p.dark) "dark" else "light"}" to contrast(FirstRunPill.label(p), FirstRunPill.fill(p)) } }
            .filter { it.second < 4.5 }.map { (n, r) -> "$n ${"%.2f".format(r)}" }
        assertTrue("under 4.5:1 → $failing", failing.isEmpty())
    }
}
