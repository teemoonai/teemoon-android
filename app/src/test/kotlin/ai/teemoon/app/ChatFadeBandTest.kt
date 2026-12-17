// ports: teemoonTests/ChatFadeBandTests.swift (iOS v1.2.1; composer edge v2, the maintainer's pick B 2026-12-03; tests 2868c112) — the 15 tests of
//        81107be that stand, plus the iOS edge-v2 set (the retired "band must land on the chrome" is a comment there and here:
//        the requirement was aimed at the wrong object; the inset's own background covers the chrome)
package ai.teemoon.app

import kotlin.math.abs
import org.junit.Test

// JUnit 4 with the Swift Testing shapes the port reads naturally in
private fun assertEquals(expected: Double, actual: Double, message: String? = null) = org.junit.Assert.assertEquals(message, expected, actual, 1e-9)
private fun assertEquals(expected: Any?, actual: Any?) = org.junit.Assert.assertEquals(expected, actual)
private fun assertTrue(condition: Boolean) = org.junit.Assert.assertTrue(condition)
private fun assertNotNull(value: Any?, message: String) = org.junit.Assert.assertNotNull(message, value)

/**
 * The chat's bottom edge has been got wrong three separate ways, each time in a manner no preview could show (they
 * render without a keyboard) and no test could catch (the arithmetic lived inline in a mask builder). These pin all
 * three. Geometry is the real thing, measured on an iPhone 17 Pro: a 132pt inset, 16pt of padding above a 44pt chip,
 * an 8pt gap, then the 48pt composer.
 */
class ChatFadeBandTest {
    private val inset = 132.0
    private val chipTop = 16.0
    private val chipBottom = 60.0      // 16 + 44
    private val band get() = ChatFadeBand(chipTop, chipBottom, inset)

    // Regression 1: text bleeding through the gap between the capsules

    /** THE recurring bug: the gap sits ~40% along a ramp stretched over the whole inset, ~78% opaque — plainly readable. */
    @Test fun theGapBetweenChipAndComposerIsFullyHidden() {
        var offset = chipBottom
        while (offset <= chipBottom + 8) { assertEquals(0.0, band.alpha(offset), "transcript visible ${offset - chipBottom}pt into the chip/composer gap"); offset += 1.0 }
    }

    /** Nothing below the chip may show at all — gap, composer, or the padding under it. */
    @Test fun nothingBelowTheChipIsEverPartiallyVisible() {
        var offset = chipBottom
        while (offset <= inset) { assertEquals(0.0, band.alpha(offset), "transcript visible at ${offset}pt, below the chip"); offset += 0.5 }
    }

    // Regression 2: the dissolve starting above the chip

    /** Sizing the band to the whole inset put its top above the chip: text dissolved into empty background ~40pt early. */
    @Test fun nothingAboveTheChipFades() {
        var offset = -200.0
        while (offset <= chipTop) { assertEquals(1.0, band.alpha(offset), "transcript dimmed at ${offset}pt, above the chip"); offset += 1.0 }
    }

    /** A hard cut slices glyphs; that treatment was tried and reverted. The ramp must actually ramp. */
    @Test fun theDissolveIsGradual_notAHardEdge() {
        val quarter = band.alpha(chipTop + band.ramp * 0.4)
        val half = band.alpha(chipTop + band.ramp * 0.6)
        val most = band.alpha(chipTop + band.ramp * 0.9)
        assertTrue(quarter > half); assertTrue(half > most); assertTrue(most > 0)
    }

    // Regression 3: overflowing the mask's container

    /** If the band ever exceeds the container the spacer collapses and the band is drawn far above the chrome (the keyboard-up case). */
    @Test fun theBandNeverOutgrowsTheChromeItCovers() {
        assertEquals(inset - chipTop, band.total); assertTrue(band.total <= inset)
    }

    /** The measured keyboard-up case: a 291pt container must still fit the band. */
    @Test fun theBandFitsTheKeyboardUpContainer() { assertTrue(band.total <= 291) }

    // Degenerate geometry

    @Test fun aZeroHeightChipStillHidesEverythingBelowIt() {
        val collapsed = ChatFadeBand(16.0, 16.0, 132.0)
        assertEquals(0.0, collapsed.ramp); assertEquals(0.0, collapsed.alpha(16.0)); assertEquals(1.0, collapsed.alpha(15.0))
    }

    @Test fun nonsenseOrderingIsClamped_notNegative() {
        val backwards = ChatFadeBand(90.0, 20.0, 10.0)
        assertTrue(backwards.ramp >= 0); assertTrue(backwards.hidden >= 0); assertTrue(backwards.total >= 0)
    }

    // The UIKit transcript's home-indicator shift

    @Test fun theRampLandsOnTheChipWhenTheContainerIncludesTheHomeIndicator() {
        val home = 34.0; val screen = 874.0
        val chromeTop = screen - home - inset
        assertEquals((chromeTop + chipTop)..(chromeTop + chipBottom), band.rampRange(screen, home))
        assertEquals(chromeTop + chipBottom, band.hiddenRange(screen, home).start)
    }

    /** Keyboard up: the collection view has shrunk and the indicator is gone; a short container still places the ramp at its own bottom. */
    @Test fun noHomeIndicatorKeepsTheRampOnTheChrome() {
        val container = 291.0
        assertEquals(container - band.hidden, band.rampRange(container, 0.0).endInclusive)
    }

    @Test fun navOverlapIsTheTitleBand_notABandOnTheFirstBodyLine() {
        val chrome = ChatChrome(bottom = band)
        assertEquals(96.0, chrome.navOverlap(96.0)); assertEquals(0.0, chrome.navOverlap(0.0))
        assertEquals(96.0, ChatChrome(topInset = 96.0, bottom = band).navOverlap(0.0))
    }

    /** One-line titles and the two-line e2ee header differ: the overlay is the measured title plus the approach, never statusBar + a constant. */
    @Test fun topOverlayIsTheMeasuredTitle_notStatusPlusAConstant() {
        val chrome = ChatChrome(bottom = band)
        assertEquals(118.0, chrome.topChromeHeight(118.0))
        assertEquals(118.0 - ChatGlassFade.TOP_LIFT + ChatGlassFade.TOP_APPROACH, chrome.topOverlayHeight(118.0))
        assertEquals(96.0 - ChatGlassFade.TOP_LIFT + ChatGlassFade.TOP_APPROACH, chrome.topOverlayHeight(96.0))
        assertEquals(0.0, chrome.topOverlayHeight(0.0)); assertEquals(0.0, chrome.topOverlayHeight(0.4))
    }

    @Test fun theTallerOfHostAndMeasuredTitleIsTheOverlay() {
        val chrome = ChatChrome(topInset = 130.0, bottom = band)
        assertEquals(130.0, chrome.topChromeHeight(96.0))
        assertEquals(140.0 - ChatGlassFade.TOP_LIFT + ChatGlassFade.TOP_APPROACH, chrome.topOverlayHeight(140.0))
    }

    /** The maintainer's pick B (2026-12-03): behind the title bar the transcript is blurred under the ground at 0.8; the blur ends in the run-out just under the bar, so the text below the title is sharp. */
    @Test fun theTopBlursBehindTheTitleOnly() {
        val stops = ChatGlassFade.topStops(106.0)
        val held = (106 - ChatGlassFade.TOP_LIFT) / (106 - ChatGlassFade.TOP_LIFT + ChatGlassFade.TOP_APPROACH)
        assertTrue(stops.filter { it.location <= held + 0.0001 }.all { it.blur == 1.0 })
        assertEquals(ChatGlassFade.TOP_DIM, stops.first().dim)
        assertTrue(stops.last().location == 1.0 && stops.last().dim == 0.0 && stops.last().blur == 0.0)
    }

    /** The run-out starts 6 pt above the bar's measured bottom and runs 10 pt (the maintainer 2026-11-14: text clears the buttons, no wide strip under the bar). */
    @Test fun textClearsTheButtons() {
        assertEquals(6.0, ChatGlassFade.TOP_LIFT); assertEquals(10.0, ChatGlassFade.TOP_APPROACH)
        assertEquals(110.0, ChatChrome(topInset = 0.0, bottom = band).topOverlayHeight(106.0))
    }

    /**
     * The maintainer 2026-12-04 (via pm, "show chat text between the composer bottom margin and the screen bottom"): the band starts at the
     * panel's top, with no blur and no ground until the panel covers it; from the panel's bottom down the text is blurred, never
     * dimmed or filled. The blur starts at the panel's middle, its ramp hidden under the panel. Since 2026-12-05 (the maintainer via pm, "Match"
     * Claude iOS's faint strip) the margin's blur is 6-8 dp and the ground washes it, rising with the blur weight (no tint but the ground).
     */
    @Test fun nothingAboveThePanel_blurOnlyBelowIt() {
        val stops = ChatGlassFade.bottomStops(band.ramp, band.hidden, 34.0)
        assertEquals(band.total, band.overlayHeight())
        assertEquals(band.total + 34, band.overlayHeight(34.0))
        val h = band.ramp + band.hidden + 34
        assertEquals(ChatGlassFade.Stop(0.0, 0.0, 0.0), stops.first())
        assertTrue(stops.filter { it.location <= 0.5 * band.ramp / h + 0.0001 }.all { it.blur == 0.0 })
        assertTrue(stops.filter { it.location >= band.ramp / h - 0.0001 }.all { it.blur == 1.0 })
        val wash = stops.last().dim
        assertTrue(wash > 0.5 && wash < 1.0)
        assertTrue(stops.all { abs(it.dim - it.blur * wash) < 1e-9 })
        assertTrue(ChatGlassFade.MARGIN_BLUR_RADIUS in 6.0..8.0)
        assertEquals(12.0, ChatGlassFade.BOTTOM_BLUR_RAMP)
        assertEquals(44.0, ChatGlassFade.PANEL_RAMP)
    }

    /**
     * Android's own SOLID mode (API 29-30; pm 2026-12-04): sharp to the panel's top, the ground whole across the panel's rows,
     * and in the margin under the panel it eases to the strip's faint read (the maintainer via pm 2026-12-05, "Match": at most 0.12 of the text's
     * contrast, as the blurred strip), so the text shows faint, not hidden. Was half (pm 2026-12-04).
     */
    @Test fun solidMarginShowsTheTextFaint() {
        val h = 100.0; val margin = 8.0
        val stops = ChatGlassFade.solidBottomStops(h, margin)
        val dim = ChatGlassFade.SOLID_MARGIN_DIM
        org.junit.Assert.assertTrue("the solid margin leaves ${1 - dim} of the text", 1 - dim <= 0.12 && 1 - dim >= 0.04)
        assertTrue(stops.all { it.blur == 0.0 })
        assertEquals(1.0, stops.first().dim)
        assertEquals(dim, stops.last().dim)
        val panelBottom = (h - margin) / h
        assertTrue(stops.filter { it.location >= panelBottom - 1e-9 }.all { it.dim == dim })
        assertTrue(stops.filter { it.location <= (h - margin - ChatGlassFade.BOTTOM_BLUR_RAMP) / h + 1e-9 }.all { it.dim == 1.0 })
    }

    /** Reduce Transparency: no blur anywhere; the ground is solid from the panel's top down and behind the title. */
    @Test fun reduceTransparencyIsSolid() {
        val bottom = ChatGlassFade.bottomStops(band.ramp, band.hidden, 34.0, reduceTransparency = true)
        assertTrue(bottom.all { it.blur == 0.0 })
        assertTrue(bottom.all { it.dim == 1.0 })   // from the panel's top down (iOS: the 12 pt ramp above it went with the band)
        val top = ChatGlassFade.topStops(106.0, reduceTransparency = true)
        assertTrue(top.all { it.blur == 0.0 })
        assertTrue(top.dropLast(1).all { it.dim == 1.0 })
    }

    /** The panel is a tinted surface over its glass (the maintainer 2026-11-14: "85 is fine"), between Claude iOS's opaque composer and Grok's clear glass. */
    @Test fun thePanelFillIs85Percent() { assertEquals(0.85, ChatGlassFade.PANEL_FILL) }

    /** The composer panel's corner radius (iOS design notes (not published), composer panel spacing table). */
    @Test fun thePanelCornerRadiusIs30() { assertEquals(30.0, ChatGlassFade.PANEL_CORNER_RADIUS) }

    /** The fade reserves the home indicator only where it lies inside the view: with the keyboard up the view ends at the keyboard. */
    @Test fun theHomeIndicatorCountsOnlyInsideTheView() {
        assertEquals(34.0, ChatGlassFade.homeIndicatorInView(34.0, 0.0)); assertEquals(0.0, ChatGlassFade.homeIndicatorInView(34.0, 336.0))
        assertEquals(24.0, ChatGlassFade.homeIndicatorInView(34.0, 10.0)); assertEquals(0.0, ChatGlassFade.homeIndicatorInView(0.0, 0.0))
    }
}
