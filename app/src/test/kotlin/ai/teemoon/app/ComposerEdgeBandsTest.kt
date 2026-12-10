// The maintainer's pick B, composer edge v2 (2026-12-03, private notes; mock private notes): the transcript runs
// to the screen's bottom, sharp until 12 dp above the composer's top, blurred from there behind and under it; the top blurs only behind the
// title bar. These are ChatFadeBandTests' edge-v2 assertions (teemoon-ios 65f34c9a) laid on the band's real placement in a host, in dp from the
// host's top: the pixels are the device's (the smoke tour's composerEdgeSharp); here the geometry is what must hold in every theme and keyboard state.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerEdgeBandsTest {
    // a 412 x 915 dp phone: the panel's top 92 dp above the host's bottom (the panel 60 dp tall, 8 dp under it, the 24 dp nav bar the list now runs through)
    private val host = 915.0
    private val belowPanelTop = 92.0 + 24.0
    private val panelTop = host - belowPanelTop

    /** API 31+ blurs; 29 and 30 (Android 10 and 11) fade instead, and so does Reduce Transparency's stand-in. */
    @Test fun blurOn31AndUp_fadeOn29And30() {
        assertEquals(EdgeMode.BLUR, EdgeMode.of(31, reduceTransparency = false))
        assertEquals(EdgeMode.BLUR, EdgeMode.of(36, reduceTransparency = false))
        assertEquals(EdgeMode.SOLID, EdgeMode.of(30, reduceTransparency = false))
        assertEquals(EdgeMode.SOLID, EdgeMode.of(29, reduceTransparency = false))
        assertEquals(EdgeMode.SOLID, EdgeMode.of(36, reduceTransparency = true))
    }

    /** The check: text is fully sharp down to the panel's top, in any host height (the keyboard's too), and the band starts exactly there. */
    @Test fun textIsSharpToThePanelTop_blurredBelow() {
        for (h in listOf(915.0, 915.0 - 300.0, 640.0)) {
            val top = h - belowPanelTop
            assertEquals("the band starts at the panel's top at host $h", top, ComposerEdgeBands.bottomTop(h, belowPanelTop), 1e-9)
            var y = 0.0
            while (y <= top) { val s = ComposerEdgeBands.bottomAt(y, h, belowPanelTop); assertEquals("sharp at $y (panel top $top)", 0.0, s.blur, 1e-9); assertEquals(0.0, s.dim, 1e-9); y += 1.0 }
            // no step at the panel's top: the blur weight is still 0 at the panel's middle, its ramp (12 dp) is under the panel
            val mid = ChatGlassFade.PANEL_RAMP / 2
            assertEquals("not yet blurred at the panel's middle", 0.0, ComposerEdgeBands.bottomAt(top + mid, h, belowPanelTop).blur, 1e-9)
            assertEquals("fully blurred 12 dp on, still under the panel (60 dp tall)", 1.0, ComposerEdgeBands.bottomAt(top + mid + ChatGlassFade.BOTTOM_BLUR_RAMP, h, belowPanelTop).blur, 1e-9)
            var below = top + 60.0   // the panel's bottom: the margin runs from here to the host's bottom
            while (below <= h) { assertEquals("blurred at $below", 1.0, ComposerEdgeBands.bottomAt(below, h, belowPanelTop).blur, 1e-9); below += 1.0 }
        }
    }

    /**
     * No hole under the panel, and no tint: the ground's wash only, and only where the blur is (the maintainer via pm 2026-12-05, "Match" Claude iOS's
     * faint strip): none to the panel's middle, then the wash rises with the blur weight to the margin's stop. ComposerEdgeMarginTest reads
     * what that leaves of the text (at most 0.12 of its contrast).
     */
    @Test fun theGroundWashesOnlyTheBlur() {
        val wash = ComposerEdgeBands.bottomAt(host, host, belowPanelTop).dim
        assertTrue("the margin is washed by the ground (was $wash)", wash > 0.5 && wash < 1.0)
        var y = panelTop
        while (y <= host) {
            val s = ComposerEdgeBands.bottomAt(y, host, belowPanelTop)
            assertEquals("the wash follows the blur at $y", s.blur * wash, s.dim, 1e-9); y += 1.0
        }
        assertEquals(1.0, ComposerEdgeBands.bottomAt(host, host, belowPanelTop).blur, 1e-9)
        assertTrue("the margin's blur is 6-8 dp (was ${ChatGlassFade.MARGIN_BLUR_RADIUS})", ChatGlassFade.MARGIN_BLUR_RADIUS in 6.0..8.0)
    }

    /** The top blurs behind the title bar only, under the ground at 0.8; the text just below the title is sharp. */
    @Test fun theTopBlursBehindTheTitleOnly() {
        val title = 106.0
        assertEquals(1.0, ComposerEdgeBands.topAt(0.0, title).blur, 1e-9); assertEquals(0.8, ComposerEdgeBands.topAt(0.0, title).dim, 1e-9)
        assertEquals(1.0, ComposerEdgeBands.topAt(title - 6.0, title).blur, 1e-9)
        assertEquals(0.0, ComposerEdgeBands.topAt(title + 4.0, title).blur, 1e-9); assertEquals(0.0, ComposerEdgeBands.topAt(title + 4.0, title).dim, 1e-9)
        var y = title + 4.0
        while (y < 400) { assertEquals("sharp below the title at $y", 0.0, ComposerEdgeBands.topAt(y, title).blur, 1e-9); y += 1.0 }
    }

    /** Reduce Transparency's stand-in (and 10-11's fade): no blur anywhere, the ground whole at the panel's top and under it, whole behind the title. */
    @Test fun solidModeHasNoBlurAndAWholeGroundAtThePanel() {
        assertEquals(0.0, ComposerEdgeBands.bottomAt(panelTop, host, belowPanelTop, reduceTransparency = true).blur, 1e-9)
        assertEquals(1.0, ComposerEdgeBands.bottomAt(panelTop, host, belowPanelTop, reduceTransparency = true).dim, 1e-9)
        assertEquals("the ground is whole from the panel's top: the 12 dp ramp above it is gone", 1.0, ComposerEdgeBands.bottomAt(panelTop, host, belowPanelTop, reduceTransparency = true).dim, 1e-9)
        assertEquals(1.0, ComposerEdgeBands.topAt(50.0, 106.0, reduceTransparency = true).dim, 1e-9)
        assertEquals(0.0, ComposerEdgeBands.topAt(50.0, 106.0, reduceTransparency = true).blur, 1e-9)
    }
}
