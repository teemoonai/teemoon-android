//  sidebar tone (the design call, 2026-12-20): at expanded width the list pane — the chats sidebar, the settings list
// column — takes its own tone, derived from the theme's ground: one step darker in light, one step lighter in dark, its hue
// kept (a pink theme's pane is a deeper pink, not grey). Red on the stub that drew the detail's own ground.
//
// The delta, and why: CIELAB lightness L* is Material's "tone" (HCT tone = L*), and Material's list pane is surfaceContainer
// against the detail's surface: tone 98 → 94 in light (ΔL* 4), 6 → 12 in dark (ΔL* 6). Apple's grouped grey against white
// is ΔL* ≈ 3.5. So the pane must sit 4 ± 0.5 below the ground in light and 6 ± 0.5 above it in dark (the ± is 8-bit
// rounding), never less than PaneTone.VISIBLE_STEP (3, the step a hairline is dropped at). This test measures with its own
// CIELAB (D65), not the implementation's.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.pow

class PaneToneTest {
    private data class Lab(val l: Double, val a: Double, val b: Double) {
        val chroma get() = hypot(a, b)
        val hue get() = Math.toDegrees(atan2(b, a))
    }

    private fun lin(c: Float): Double = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun lab(c: Color): Lab {
        val r = lin(c.red); val g = lin(c.green); val b = lin(c.blue)
        val x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
        val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        val z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        fun f(t: Double) = if (t > 216.0 / 24389) cbrt(t) else (24389.0 / 27 * t + 16) / 116
        return Lab(116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05; val lb = b.luminance() + 0.05
        return maxOf(la, lb) / minOf(la, lb)
    }
    private fun hex(c: Color) = "#%06X".format(c.copy(alpha = 1f).value.toLong().shr(32).toInt() and 0xFFFFFF)
    private fun hueGap(a: Double, b: Double): Double { val d = abs(a - b) % 360; return if (d > 180) 360 - d else d }

    /** Every look the app can wear: each theme, and the plain palette (a saved tint with no theme). */
    private val looks: List<Pair<String, (Boolean) -> TeemoonPalette>> =
        Themes.all.map { t -> t.id.stored to { d: Boolean -> t.palette(d) } } +
            listOf("tint orange" to { d: Boolean -> if (d) TeemoonPalette.dark(AppTintColor.ORANGE) else TeemoonPalette.light(AppTintColor.ORANGE) })

    /** The two list panes and the detail each sits beside: the sidebar by the chat, the settings list by the settings page. */
    private val panes: List<Pair<String, (TeemoonPalette) -> TeemoonPalette>> = listOf("sidebar" to { p -> p }, "settings list" to { p -> p.elevated() })

    @Test fun everyPaneTakesItsOwnToneOfTheThemesGround() {
        val out = ArrayList<String>()
        val rows = StringBuilder("look\tmode\tpane\tdetail\tpaneTone\tdL\tlabel before\tlabel after\tink2 before\tink2 after\tselected before\tselected after\thairline\n")
        for ((name, palette) in looks) for (dark in listOf(false, true)) for ((where, detailOf) in panes) {
            val detail = detailOf(palette(dark))
            val pane = detail.pane()
            val tag = "$name ${if (dark) "dark" else "light"} $where"
            val g = lab(detail.groupedBackground); val p = lab(pane.groupedBackground)
            val dL = p.l - g.l
            // the step: darker in light, lighter in dark, by Material's tone step
            val want = if (dark) PaneToneSpec.DARK else PaneToneSpec.LIGHT
            if (abs(dL - want) > 0.5) out += "$tag: the pane ${hex(pane.groupedBackground)} sits ΔL* ${"%+.2f".format(dL)} from the ground ${hex(detail.groupedBackground)}, wanted ${"%+.1f".format(want)} ± 0.5"
            if (abs(dL) < PaneTone.VISIBLE_STEP) out += "$tag: ΔL* ${"%.2f".format(dL)} is under a visible step"
            if (pane.background != pane.groupedBackground) out += "$tag: the pane's background ${hex(pane.background)} is not its grouped ground ${hex(pane.groupedBackground)}"
            // the theme's own hue: a coloured ground stays its colour (chroma kept, hue within 6°)
            if (g.chroma >= 2.0) {
                if (hueGap(g.hue, p.hue) > 6.0) out += "$tag: the hue moved ${"%.1f".format(hueGap(g.hue, p.hue))}° (${hex(detail.groupedBackground)} → ${hex(pane.groupedBackground)})"
                if (p.chroma < 0.8 * g.chroma) out += "$tag: the pane greyed: chroma ${"%.1f".format(g.chroma)} → ${"%.1f".format(p.chroma)}"
            }
            // the text on it: WCAG 4.5:1 for body text, the label and the secondary label (section headers, row meta)
            val labelBefore = contrast(detail.label, detail.groupedBackground); val labelAfter = contrast(pane.label, pane.groupedBackground)
            val ink2Before = contrast(detail.secondaryLabel, detail.groupedBackground); val ink2After = contrast(pane.secondaryLabel, pane.groupedBackground)
            if (labelAfter < 4.5) out += "$tag: the label reads ${"%.2f".format(labelAfter)}:1 on the pane"
            if (ink2After < 4.5) out += "$tag: the secondary label reads ${"%.2f".format(ink2After)}:1 on the pane"
            // the open chat's row (the sidebar only): its title on its fill as drawn over the pane
            val before = SidebarSelection.of(detail); val after = SidebarSelection.of(pane)
            val selBefore = contrast(before.title, SidebarSelection.drawnFill(detail)); val selAfter = contrast(after.title, SidebarSelection.drawnFill(pane))
            if (where == "sidebar" && selAfter < 4.5) out += "$tag: the selected row's title reads ${"%.2f".format(selAfter)}:1 on ${hex(SidebarSelection.drawnFill(pane))}"
            // the rungs on the pane in dark (the header's buttons, a card) keep their step off the ground
            if (dark) for ((rung, b, a) in listOf(Triple("secondary", detail.secondaryBackground, pane.secondaryBackground), Triple("card", detail.groupedCard, pane.groupedCard))) {
                val was = lab(b).l - g.l; val now = lab(a).l - p.l
                if (abs(was - now) > 1.5) out += "$tag: the $rung rung sat ΔL* ${"%.1f".format(was)} off the ground, now ${"%.1f".format(now)}"
            }
            // the hairline between the panes: only while the two tones are less than a visible step apart
            val hairline = PaneTone.hairline(detail.groupedBackground, pane.groupedBackground)
            if (hairline != abs(dL) < PaneTone.VISIBLE_STEP) out += "$tag: hairline $hairline at ΔL* ${"%.2f".format(dL)}"
            rows.append(listOf(name, if (dark) "dark" else "light", where, hex(detail.groupedBackground), hex(pane.groupedBackground), "%+.2f".format(dL),
                "%.2f".format(labelBefore), "%.2f".format(labelAfter), "%.2f".format(ink2Before), "%.2f".format(ink2After),
                "%.2f".format(selBefore), "%.2f".format(selAfter), hairline).joinToString("\t")).append('\n')
        }
        File("build/pane-tone").apply { mkdirs() }.resolve("values.tsv").writeText(rows.toString())
        assertTrue(out.joinToString("\n"), out.isEmpty())
    }

    /** The washed row's fill as drawn: the accent at 18 % over the pane, not over the chat's ground. */
    @Test fun theWashIsCompositedOverThePane() {
        for ((_, palette) in looks) for (dark in listOf(false, true)) {
            val pane = palette(dark).pane()
            val look = SidebarSelection.of(pane)
            if (!look.solid) assertTrue(SidebarSelection.drawnFill(pane) == look.fill.compositeOver(pane.groupedBackground))
        }
    }

    /** The test's own statement of the step (CIELAB ΔL*), so a change to PaneTone's constants has to change this too. */
    private object PaneToneSpec { const val LIGHT = -4.0; const val DARK = 6.0 }
}
