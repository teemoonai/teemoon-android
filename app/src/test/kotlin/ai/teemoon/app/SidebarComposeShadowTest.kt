//  (2026-12-18): the sidebar's compose button casts teemoon's shadow in every light theme. The reported grey smudge
// under it in light pond, slow sloth, axolotl and shiba was a spot shadow cast from a light at the top centre of a window
// 2.5k dp tall, so the lower a theme sat in the stacked contact sheet the further its shadow slid below the button
// (SidebarSelectionThemesSnapshotTest's header has the cause). This reads the per-theme goldens and holds the shadow under
// each light theme's compose button to teemoon's: the same weight, centred at the same depth. It reads the stacked sheet's
// cells as failing (the shadow 6-40 px further down, and fainter where it left the window below the button).
package ai.teemoon.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

class SidebarComposeShadowTest {
    /** The shadow below the light cell's compose button, at 2x: its total darkness against the ground, and its centre's depth. */
    internal data class Shadow(val weight: Double, val centreY: Double)

    internal companion object {
        // the light cell's compose button: the header is the cell's first DuoLayout.BAR (58 dp), the 44 dp button 8 dp from its end
        private val s = SidebarThemeSheet
        private const val PX = 2
        val BUTTON_X = s.GAP + s.CELL_W - 8 - 22
        val BUTTON_BOTTOM = s.GAP + s.LABEL + 29 + 22
        /** Under the button, to just above the first section header ("today", 16 dp under the band). */
        val BAND = BUTTON_BOTTOM + 1 until s.GAP + s.LABEL + 58 + 14

        fun lum(rgb: Int): Double = 0.2126 * (rgb shr 16 and 0xFF) + 0.7152 * (rgb shr 8 and 0xFF) + 0.0722 * (rgb and 0xFF)

        fun shadowOf(img: BufferedImage, top: Int = 0): Shadow {
            // the ground: the header band's empty middle, clear of the title and the buttons
            val ground = lum(img.getRGB((s.GAP + 250) * PX, top + (s.GAP + s.LABEL + 6) * PX))
            var weight = 0.0; var moment = 0.0
            for (y in BAND.first * PX until BAND.last * PX) for (x in (BUTTON_X - 24) * PX until (BUTTON_X + 24) * PX) {
                val d = (ground - lum(img.getRGB(x, top + y))).coerceAtLeast(0.0)
                weight += d; moment += d * y
            }
            return Shadow(weight, if (weight == 0.0) 0.0 else moment / weight)
        }
    }

    @Test fun everyLightThemeCastsTeemoonsShadowUnderTheComposeButton() {
        val goldens = Themes.all.associateWith { File(SidebarThemeSheet.golden(it)) }
        goldens.forEach { (t, f) -> assertTrue("no golden for ${t.name}: ${f.path}", f.exists()) }
        val teemoon = shadowOf(ImageIO.read(goldens.getValue(Themes.TEEMOON)))
        assertTrue("teemoon's button casts a shadow ($teemoon)", teemoon.weight > 0)
        for ((t, f) in goldens) {
            val it = shadowOf(ImageIO.read(f))
            assertTrue("${t.name}: the shadow's centre is ${it.centreY} px down, teemoon's ${teemoon.centreY}", abs(it.centreY - teemoon.centreY) <= 3.0)
            assertTrue("${t.name}: the shadow weighs ${it.weight}, teemoon's ${teemoon.weight}", it.weight in teemoon.weight * 0.5..teemoon.weight * 2.0)
        }
    }
}
