// The near.ai incident sheet's colours: the maintainer's pick "1 · neutral" (pm, 2026-11-28; "Colors are bad for near ai notice").
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Orange is the trust warning and only the triangle wears it: "got it" is an acknowledgement, not a second alarm. It is
 * filled in ink (#17140F with #F5F4F2 text in light, 1.2.0; white with black text in dark), "show chats that may have been exposed"
 * is outlined with ink text, and "what happened" is a link: the accent (the tint), underlined. Every text pair holds AA; the
 * dark "got it" used to be white on #FF7A1A at 2.61:1.
 */
class IncidentSheetColoursTest {
    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }
    private val light = TeemoonPalette.light(AppTintColor.ORANGE)
    private val dark = TeemoonPalette.dark(AppTintColor.ORANGE)

    @Test fun lightIsTheNeutralPick() {
        val r = IncidentSheetColours.of(light)
        assertEquals(Color(0xFF17140F), r.gotFill); assertEquals(Color(0xFFF5F4F2), r.gotText)
        assertEquals(light.tint, r.link); assertEquals(light.label, r.showText)
    }

    @Test fun darkIsTheNeutralPick() {
        val r = IncidentSheetColours.of(dark)
        assertEquals(Color.White, r.gotFill); assertEquals(Color.Black, r.gotText)
        assertEquals(dark.tint, r.link); assertEquals(dark.label, r.showText)
    }

    @Test fun orangeIsOnlyTheTriangle() {
        for (p in listOf(light, dark)) {
            val r = IncidentSheetColours.of(p)
            for (c in listOf(r.gotFill, r.gotText, r.showOutline, r.showText, r.link)) assertNotEquals(p.orange, c)
            // the buttons are neutral; the link alone takes the accent (pm 2026-11-29)
            for (c in listOf(r.gotFill, r.gotText, r.showOutline, r.showText)) assertNotEquals(p.tint, c)
        }
    }

    @Test fun everyTextHoldsAa() {
        for (p in listOf(light, dark)) {
            val r = IncidentSheetColours.of(p)
            assertTrue("got it ${contrast(r.gotText, r.gotFill)}", contrast(r.gotText, r.gotFill) >= 4.5)
            assertTrue("link ${contrast(r.link, p.groupedBackground)}", contrast(r.link, p.groupedBackground) >= 4.5)
            assertTrue("show chats ${contrast(r.showText, p.groupedBackground)}", contrast(r.showText, p.groupedBackground) >= 4.5)
            assertTrue("show chats outline ${contrast(r.showOutline, p.groupedBackground)}", contrast(r.showOutline, p.groupedBackground) >= 3.0)
        }
    }
}
