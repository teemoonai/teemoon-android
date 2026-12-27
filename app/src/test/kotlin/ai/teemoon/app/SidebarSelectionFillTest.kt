//  call 4 (2026-12-18, revised for every theme): SidebarSelection's rule — the solid accent with white text only where
// white reads at 4.5:1 on it; otherwise the accent at 18 % with the theme's own ink (title and meta both at 4.5:1 on the
// wash as drawn over the sidebar's ground) and a 3 dp accent bar. Every theme and every tint, light and dark.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarSelectionFillTest {
    private val themes = Themes.all.flatMap { t -> listOf("${t.id.stored} light" to t.palette(false), "${t.id.stored} dark" to t.palette(true)) }
    private val tints = AppTintColor.entries.flatMap { t -> listOf("$t light" to TeemoonPalette.light(t), "$t dark" to TeemoonPalette.dark(t)) }

    private fun failures(palettes: List<Pair<String, TeemoonPalette>>) = palettes.mapNotNull { (name, p) ->
        val look = SidebarSelection.of(p)
        if (look.solid) SidebarSelection.contrast(Color.White, look.fill).takeIf { it < 4.5 }?.let { "$name: white on the accent ${"%.2f".format(it)}" }
        else {
            val drawn = SidebarSelection.drawnFill(p)
            val t = SidebarSelection.contrast(look.title, drawn); val m = SidebarSelection.contrast(look.meta, drawn)
            if (t < 4.5 || m < 4.5) "$name: on the wash title ${"%.2f".format(t)}, meta ${"%.2f".format(m)}" else null
        }
    }

    @Test fun everyThemeReadsAt4_5LightAndDark() { val f = failures(themes); assertTrue("under 4.5:1: $f", f.isEmpty()) }
    @Test fun everyTintReadsAt4_5LightAndDark() { val f = failures(tints); assertTrue("under 4.5:1: $f", f.isEmpty()) }

    @Test fun theSolidAccentOnlyWhereWhiteReads() {
        for ((name, p) in themes + tints) {
            val look = SidebarSelection.of(p)
            assertEquals(name, SidebarSelection.contrast(Color.White, p.tint.copy(alpha = 1f)) >= 4.5, look.solid)
            if (look.solid) { assertEquals(name, Color.White, look.title); assertEquals(name, p.tint.copy(alpha = 1f), look.fill) }
            else { assertEquals(name, p.label, look.title); assertEquals(name, p.secondaryLabel, look.meta); assertEquals(name, p.tint.copy(alpha = 1f), look.bar) }
        }
    }

    @Test fun orangeIsSolidInLightAndTheWashInDark() {
        // light's text tint #B65200 carries white; the brand #FF7A1A in dark does not (~2.9:1)
        assertTrue(SidebarSelection.of(TeemoonPalette.light(AppTintColor.ORANGE)).solid)
        val dark = SidebarSelection.of(TeemoonPalette.dark(AppTintColor.ORANGE))
        assertFalse(dark.solid)
        assertEquals(0.18f, dark.fill.alpha, 0.001f)
    }
}
