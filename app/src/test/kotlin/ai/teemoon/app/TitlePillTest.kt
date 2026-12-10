// the iOS test this was ported from was removed before release (iOS); this test keeps the behaviour
// (the title and subtitle read at 4.5:1 over the pill in every shown theme, light and dark;
//        the pill's geometry; no halo) — the maintainer 2026-12-05 "Good" (private notes).
//
// iOS reads its contrast in pixels over the chat scrolled under a translucent glass pill. Android's pill is the side buttons' fill (opaque: Compose has
// no backdrop glass) with the theme ground at 85% on top, so nothing of the chat shows through it and the pill is one colour: the contrast is
// computed, for every theme the app compiles (Themes.defined, hidden ones too), light and dark, and for the SOLID fallback (API 29-30 and the
// high-contrast stand-in), whose pill is the plain ground.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitlePillTest {
    private fun glassBase(t: ThemeSpec, dark: Boolean): Color = if (dark) t.palette(true).secondaryBackground else t.lightStyle.surface

    private fun pill(t: ThemeSpec, dark: Boolean, solid: Boolean): Color {
        val p = t.palette(dark)
        return TitlePill.fill(p.background, glassBase(t, dark), solid)
    }

    /** iOS TitlePill's numbers: minHeight 44, side 16, corner 22, the ground at 85% over the glass. */
    @Test fun theGeometryIsIOSs() {
        assertEquals(44.dp, TitlePill.MIN_HEIGHT); assertEquals(16.dp, TitlePill.SIDE_PADDING); assertEquals(22.dp, TitlePill.CORNER_RADIUS)
        assertEquals(0.85, TitlePill.FROST, 0.0)
        // Android's lines are taller than iOS's (title 24 dp + caption 16 dp against 17 + 13 pt), so 3 dp above and below would make the
        // pill 46 dp and the title block 2 dp taller than the round buttons: 2 dp keeps it at the buttons' 44 at the default size
        assertEquals("the pill is the buttons' 44 dp at the default text size", 44.dp, maxOf(TitlePill.MIN_HEIGHT, 24.dp + 16.dp + TitlePill.VERTICAL_PADDING * 2))
    }

    /** The material: the glass (the side buttons' fill) with the ground at 85% over it; the plain ground where there is no glass. */
    @Test fun theMaterialIsTheButtonsGlassWithTheGroundAt85_andTheGroundWhereThereIsNoGlass() {
        val t = Themes.TEEMOON
        for (dark in listOf(false, true)) {
            val p = t.palette(dark); val g = p.background; val base = glassBase(t, dark)
            val glass = pill(t, dark, solid = false)
            // Compose keeps a colour's channels in 10 bits and the alpha in 8: within half a level of 255 is the same pixel
            fun ch(a: Float, b: Float) = 0.85f * a + 0.15f * b
            assertEquals("red", ch(g.red, base.red), glass.red, 0.005f); assertEquals("green", ch(g.green, base.green), glass.green, 0.005f); assertEquals("blue", ch(g.blue, base.blue), glass.blue, 0.005f)
            assertEquals("opaque", 1f, glass.alpha, 0f)
            assertEquals("the solid fallback is the ground", g, pill(t, dark, solid = true))
        }
        // dark and light ground differ from the glass in at least one theme, or the test above would pass on a stub
        assertTrue(pill(Themes.TEEMOON, true, solid = false) != Themes.TEEMOON.palette(true).background)
    }

    /** The title and its caption at 4.5:1 on the pill, in every theme, light and dark, glass and solid. */
    @Test fun theTitleAndTheCaptionReadOnThePillInEveryTheme() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (t in Themes.defined) for (dark in listOf(false, true)) for (solid in listOf(false, true)) {
            val p = t.palette(dark); val fill = pill(t, dark, solid)
            val label = "${t.id.stored} ${if (dark) "dark" else "light"} ${if (solid) "solid" else "glass"}"
            fun check(what: String, ink: Color) {
                val r = contrastRatio(ink, fill)
                table += "%s: %s %.2f".format(label, what, r)
                if (r < 4.5) failures += "%s: the %s falls to %.2f:1 on the pill".format(label, what, r)
            }
            check("title", p.title)
            for ((i, w) in p.titleCycle.withIndex()) check("word-art colour $i", w)
            check("caption", p.secondaryLabel)
        }
        println("TITLE-PILL contrast table:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** The caption's alert tones (advisory orange, failed red) are measured and printed, not held: iOS holds the plain caption only. */
    @Test fun theAlertCaptionsAreMeasured() {
        val out = ArrayList<String>()
        for (t in Themes.defined) for (dark in listOf(false, true)) {
            val p = t.palette(dark); val fill = pill(t, dark, solid = false)
            out += "%s %s: orange %.2f red %.2f".format(t.id.stored, if (dark) "dark" else "light", contrastRatio(p.orange, fill), contrastRatio(p.red, fill))
        }
        println("TITLE-PILL alert captions:\n" + out.joinToString("\n"))
    }

    /** The pill's edge is the side buttons' (coordinator, first AVD crops: in light the pill was almost the ground, with no edge): light takes their shadow and hairline, dark none. */
    @Test fun theLightPillWearsTheSideButtonsEdge() {
        for (t in Themes.defined) {
            val light = t.lightStyle
            val e = TitlePill.edge(light, flat = false)!!
            assertEquals(light.controlElevation, e.elevation); assertEquals(light.hairlineWidth, e.hairlineWidth); assertEquals(light.hairline, e.hairline); assertEquals(light.shadowColor, e.shadow)
            assertTrue("a shadow to see: ${e.elevation}", e.elevation > 0.dp)
            assertEquals("a flat theme floats nothing", null, TitlePill.edge(light, flat = true))
        }
        assertEquals("dark's buttons have no edge", null, TitlePill.edge(null, flat = false))
    }

    /** The three themes kit 0.2.6 darkened: the light title ink and its contrast on the pill. */
    @Test fun theLightTitlesAreKit026() {
        fun hex(t: ThemeSpec) = "%06X".format(t.palette(false).title.toArgb() and 0xFFFFFF)
        assertEquals("3B5C0E", hex(Themes.all.first { it.id.stored == "napCat" }))
        assertEquals("046132", hex(Themes.all.first { it.id.stored == "pond" }))
        assertEquals("01604E", hex(Themes.all.first { it.id.stored == "slowSloth" }))
    }
}
