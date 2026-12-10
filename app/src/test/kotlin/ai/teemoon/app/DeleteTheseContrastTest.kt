// "delete these chats" read under its contrast floor on the Pixel (smoke on 32b9b10f, teemoon dark, chats filter: #FF453A on
// #2C2C2E, 4.09:1, SmokeTourTest's checkContrast). Its text against the card actually drawn under it, in every theme, light
// and dark, with the smoke's own measure (RenderedContrast: the WCAG 2.x luminance and ratio, and its 4.5:1 text floor).
package ai.teemoon.app

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteTheseContrastTest {
    /**
     * The card under the row: the chats list is a sheet, so dark draws on the ELEVATED palette (MainActivity: every sheet),
     * whose grouped card is the theme's sheet card; light draws InsetGroup's floating card, the light style's card surface.
     */
    private fun card(t: ThemeSpec, dark: Boolean) = if (dark) t.palette(true).elevated().groupedCard else t.lightStyle.cardSurface

    private fun ratio(fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color) =
        RenderedContrast.ratio(RenderedContrast.luminance(fg.toArgb()), RenderedContrast.luminance(bg.toArgb()))

    @Test fun deleteTheseReadsOnItsCardInEveryThemeLightAndDark() {
        val floor = RenderedContrast.floor(large = false)   // bodyLarge, 17sp regular: text, not WCAG's large text
        val bad = mutableListOf<String>(); val table = mutableListOf<String>()
        for (t in Themes.defined) for (dark in listOf(true, false)) {
            val ink = DestructiveInk.of(t.palette(dark).let { if (dark) it.elevated() else it }); val bg = card(t, dark)
            val r = ratio(ink, bg)
            val line = "${t.name} ${if (dark) "dark" else "light"}: ${RenderedContrast.hex(ink.toArgb())} on ${RenderedContrast.hex(bg.toArgb())} %.2f".format(r)
            table += line; if (r < floor) bad += line
        }
        println("DELETE_THESE\n" + table.joinToString("\n"))
        assertTrue("\"delete these chats\" under $floor:1:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** The default theme's row takes Apple's Increase-Contrast system red (pm 2026-12-09; HIG values), light and dark. */
    @Test fun theDefaultThemeTakesTheIncreaseContrastRed() {
        org.junit.Assert.assertEquals(androidx.compose.ui.graphics.Color(0xFFFF6165), DestructiveInk.of(Themes.TEEMOON.palette(true).elevated()))
        org.junit.Assert.assertEquals(androidx.compose.ui.graphics.Color(0xFFE9152D), DestructiveInk.of(Themes.TEEMOON.palette(false)))
        org.junit.Assert.assertEquals(androidx.compose.ui.graphics.Color(0xFFFF6165), DestructiveInk.of(TeemoonPalette.dark(AppTintColor.BLUE).elevated()))
    }
}
