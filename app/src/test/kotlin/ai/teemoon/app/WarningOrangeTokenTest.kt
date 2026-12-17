// backlog #9 "Incident sheet colours" (the maintainer 2026-12-10 on the 1.2.0 near.ai incident sheet, light: "Why is the color that awful";
// pm's design call for 1.2.1). Android renders first; iOS ports from this commit.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One standard warning orange, Apple's systemOrange as it renders — #FF9500 in light, #FF9F0A in dark, NOT darkened — for the
 * incident sheet's triangle and the title lock's orange state, wherever they are drawn. One token ([Palette.warningMark]), not
 * per-screen or per-theme values. It is a MARK colour (a glyph, a lock), never text: the text orange stays [Palette.warningText].
 *
 * The sheet's "what happened" is a link: the theme's accent ([TeemoonPalette.link]), underlined (the maintainer 2026-11-29), at 4.5:1 or
 * better on the sheet's ground (the chat's palette's grouped background, IncidentSheetHost) in every theme and appearance.
 */
class WarningOrangeTokenTest {
    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test fun theWarningOrangeIsSystemOrange() {
        assertEquals(Color(0xFFFF9500), Palette.warningMark.light)
        assertEquals(Color(0xFFFF9F0A), Palette.warningMark.dark)
    }

    @Test fun theTriangleAndTheLockWearTheOneToken() {
        for (dark in listOf(false, true)) for (t in Themes.all) {
            val p = t.palette(dark)
            val orange = if (dark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
            assertEquals("${t.id} dark=$dark triangle", orange, IncidentSheetColours.of(p).triangle)
            // the lock's orange state: the verified lock under an orange (ADVISORY) hero
            assertEquals("${t.id} dark=$dark lock", orange, TitleLockTint.of(TrustTone.OK, TrustTone.ADVISORY, p))
            assertEquals("${t.id} dark=$dark sealed advisory lock", orange, TitleLockTint.advisoryLock(p))
        }
    }

    @Test fun theLinkIsTheThemeAccent() {
        for (dark in listOf(false, true)) for (t in Themes.all) {
            val p = t.palette(dark)
            assertEquals("${t.id} dark=$dark", p.link, IncidentSheetColours.of(p).link)
        }
    }

    @Test fun theLinkHoldsAaOnTheSheetInEveryTheme() {
        val fails = mutableListOf<String>()
        for (dark in listOf(false, true)) {
            for (t in Themes.all) {
                val p = t.palette(dark)
                val c = contrast(IncidentSheetColours.of(p).link, p.groupedBackground)
                if (c < 4.5) fails += "${t.id} ${if (dark) "dark" else "light"} %.2f".format(c)
            }
            for (tint in AppTintColor.entries) {
                val p = if (dark) TeemoonPalette.dark(tint) else TeemoonPalette.light(tint)
                val c = contrast(IncidentSheetColours.of(p).link, p.groupedBackground)
                if (c < 4.5) fails += "tint ${tint.name.lowercase()} ${if (dark) "dark" else "light"} %.2f".format(c)
            }
        }
        assertTrue("links under 4.5:1 on the sheet: $fails", fails.isEmpty())
    }
}
