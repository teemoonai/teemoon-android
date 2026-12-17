// ports: teemoon/Views/Chat/ChatFadeBand.swift (iOS v1.2.1; ChatFadeBand (iOS v1.2.1); ChatGlassFade and ChatChrome.topOverlayHeight (iOS v1.2.1),
//        composer edge v3, the maintainer 2026-12-04: sharp to the panel's top, a plain 2 pt blur under it) — the arithmetic of the transcript's edges, as pure values the Compose transcript
//        lays its overlays out from (ComposerEdgeBlur.kt)
package ai.teemoon.app

/**
 * The shape of the mask that dissolves the transcript into the chat's bottom chrome. Split out of the view because
 * this edge has been got wrong three separate ways, each time in a manner no preview and no unit test could see —
 * so the arithmetic lives somewhere `ChatFadeBandTest` can assert on it.
 *
 * All offsets are measured DOWN FROM THE TOP OF THE INSET. The inset holds two floating capsules with a gap:
 *
 *     ─────────────────────  0            inset top
 *        (padding)
 *     ┌───────────────────┐  chipTop      ← nothing above here may fade
 *     │   Where chip      │
 *     └───────────────────┘  chipBottom
 *        (gap)                            ← text bled through HERE
 *     ┌───────────────────┐
 *     │   composer        │
 *     └───────────────────┘
 *        (padding)
 *     ─────────────────────  insetHeight
 *
 * The mask is therefore three regions, not two: OPAQUE above chipTop (the transcript is untouched until it reaches
 * something to hide behind — a band that starts higher dissolves text into empty background); a RAMP across the chip
 * (a gradient, so the dissolve reads as depth rather than a hard edge slicing glyphs); HIDDEN from chipBottom down,
 * fully masked, including the gap. The third region is the whole point: a single ramp spanning the inset leaves the
 * gap between the capsules around 78% opaque, which is exactly legible — the recurring "text bleeds through between
 * the chip and the composer".
 */
data class ChatFadeBand(val chipTop: Double, val chipBottom: Double, val insetHeight: Double) {
    // A geometry read can arrive before layout settles: clamp nonsense ordering rather than go negative.
    val top: Double = maxOf(chipTop, 0.0)
    val bottom: Double = maxOf(chipBottom, top)
    val inset: Double = maxOf(insetHeight, bottom)

    /** Height of the gradient — the chip's own height. */
    val ramp: Double get() = bottom - top
    /** Height of the fully-masked region below the ramp: the gap, the composer, and the padding under it. */
    val hidden: Double get() = inset - bottom
    /**
     * Total height the mask must reserve at the bottom of its container. Load-bearing: the mask stacks this beneath
     * a flexible spacer, so if it ever exceeds the container the spacer collapses, the stack overflows and centres,
     * and the band is drawn far above the chrome — which is what happened with the keyboard up.
     */
    val total: Double get() = ramp + hidden

    /** The transcript's opacity at [offset] points below the inset's top: 1 above the chip, a plateau then a linear dissolve across it, 0 below. */
    fun alpha(offset: Double): Double {
        if (offset >= bottom) return 0.0
        if (offset <= top) return 1.0
        if (ramp <= 0) return 0.0
        val travelled = (offset - top) / ramp
        if (travelled <= PLATEAU) return 1.0
        return 1 - (travelled - PLATEAU) / (1 - PLATEAU)
    }

    /**
     * Where the ramp lands in a container of [height]. The collection view ignores the container's bottom safe area
     * so it can run behind the composer, which also extends it through the home indicator: if the mask still parks
     * `hidden` against the screen bottom, the ramp sits 34pt too low and text runs through the chips. Passing the
     * indicator as extra bottom clear puts the ramp back on the chip; with the keyboard up the indicator is gone and
     * the extra clear must be 0, or the ramp climbs into empty background and eats the last lines above the keyboard.
     */
    fun rampRange(height: Double, homeIndicator: Double = 0.0): ClosedRange<Double> {
        val end = height - hidden - homeIndicator
        return (end - ramp)..end
    }
    fun hiddenRange(height: Double, homeIndicator: Double = 0.0): ClosedRange<Double> {
        val start = height - hidden - homeIndicator
        return start..(height - homeIndicator)
    }
    /** The bottom overlay's height: from the panel's top to the view's bottom, the indicator it runs through included. Nothing may start above the panel. */
    fun overlayHeight(homeIndicator: Double = 0.0): Double = total + homeIndicator

    companion object {
        /** The first fifth of the ramp stays fully opaque, so the dissolve begins ON the chip rather than at its edge. */
        const val PLATEAU = 0.2
    }
}

/**
 * The transcript's edges (the maintainer 2026-12-04, private notes): the transcript runs to the
 * screen's bottom, fully sharp to the panel's top, and runs on in the margin under the panel faint and heavily blurred (2026-12-05,
 * "Match": a 7 dp blur under the ground's wash, no tint); at the top the blur stays
 * behind the title bar. Reduce Transparency: the solid ground, no blur (Android: [EdgeMode.SOLID], ComposerEdgeBlur.kt). Each stop is
 * a location along the overlay, a blur weight (the blur mask's alpha: 1 is full frost, 0 none), and the dim of the chat's ground.
 *
 * iOS draws these with a progressive blur under a progressive dim (GlassEdgeFadeView); Android draws them with a RenderEffect
 * blur of the transcript's own layer, masked by the same blur weights, under the same dims (ComposerEdgeHost).
 */
object ChatGlassFade {
    data class Stop(val location: Double, val blur: Double, val dim: Double)

    /** The bottom blur's ramp, starting at the panel's middle so its edge is under the panel, never beside its top. */
    const val BOTTOM_BLUR_RAMP = 12.0
    /**
     * The margin's blur radius (dp, a BlurEffect radius: HWUI's gaussian sigma is 0.57735 x radius + 0.5 px, ~4.2 dp here). The maintainer via pm
     * 2026-12-05 20:35 (private notes, "Match" Claude iOS's strip, about 6-8 pt): the strip under the composer is
     * heavily blurred, Claude iOS's ~3-4 pt sigma (read off private notes). Was 2 (12-04: the
     * words readable, at least 0.45 of the contrast). The same one offscreen pass: a larger radius is not a dearer one (Skia downsamples
     * a wide blur). [ComposerEdgeMarginTest] reads the radius back off a rendered line.
     */
    const val MARGIN_BLUR_RADIUS = 7.0
    /**
     * The ground's wash over the margin's blur (the maintainer via pm 2026-12-05, "Match"): what the blur leaves of the text (0.26-0.38 of its
     * contrast at 14-20 sp, the link's underline the most) times (1 - wash) is at most 0.12 — Claude iOS reads ~0.08 (its darkest text pixel
     * ~220 on a ~242 ground). The ground only, no tint; drawn as a plain gradient over the blur, no offscreen pass. [ComposerEdgeMarginTest]
     * holds the 0.12, light and dark, links included. 0.82, not the model's 0.75: the AVD read 0.75 at 0.119 (light) and 0.129 (dark) of the
     * text's contrast, about 1.4x the model (the device's thread text, several lines, the theme's dots); at 0.82 it reads about 0.09, Claude iOS's.
     * The blur itself read back as the model has it (tools/strip_measure.py: sigma 4.25 dp, a 7.03 dp BlurEffect radius).
     * 0.86 since fix/120-composer-bleed (the maintainer 2026-12-09 via pm: "The transluxency of composer seems greater in Android than ios"): read
     * the same way as iOS's own stills (ComposerBleedTest: a 7-unit median, so the dots don't count), the AVD's strip kept 0.051-0.056 of
     * the text's contrast at 0.82 in sloth and shiba dark, iOS's 0.051 (teemoon dark, e34f391c); the strip's text is what read as more see-through.
     * Kept scales with 1 - wash: 0.86 reads ~0.044. The panel's body was already under iOS's (0.005 against 0.018).
     * Held at 0.86 by fix/120-composer-fill (the maintainer 2026-12-09 via pm, his iPhone shot: "On ios text bw the composer and bottom screen edge
     * is blurred. That is correct. I want that effect as its same as [Claude iOS]"): the strip's blurred text, (p98 - p2) of a 7-unit median over the
     * sharp text's contrast, worst of 12 steps (ComposerBleedTest), read 0.0467 sloth dark and 0.0463 shiba dark on the AVD against his
     * iPhone's 0.0445 (+5%), and 0.133 nap cat light against e34f391c's 0.107 (+24%): inside the 25% the test allows, so the wash stays.
     * iOS washes 0.7 over the same 7 pt blur; Android's blur keeps more of the text, so the same look takes a heavier wash.
     */
    const val MARGIN_WASH = 0.86
    /**
     * The panel as the stops see it: iOS's measured band ramp (the Where chip's 44 pt, GlassEdgeFadeView's cached stops), whose half is the
     * panel's middle. Android's host knows the panel's top, not its height, and every panel is taller than 44 dp, so the ramp stays under it.
     */
    const val PANEL_RAMP = 44.0
    /**
     * Android only: SOLID mode's ground over the margin under the panel (API 29-30, no blur), so the text shows faint instead of hidden. Was
     * 0.5 (pm 2026-12-04, text at half); 0.9 since the maintainer's "Match" (2026-12-05): the text at 0.10 of its contrast, the blurred strip's faint read.
     */
    const val SOLID_MARGIN_DIM = 0.9

    /** The run-out starts [TOP_LIFT] above the bar's measured bottom and runs [TOP_APPROACH]. */
    const val TOP_LIFT = 6.0
    const val TOP_APPROACH = 10.0

    /** The ground's strength over the blur at the top of the screen (mock B: 0.8). */
    const val TOP_DIM = 0.8

    /** `t = 0` is the top of the screen, `t = 1` the run-out's end, just under the title bar. */
    fun topStops(titleHeight: Double, reduceTransparency: Boolean = false): List<Stop> {
        val start = maxOf(titleHeight - TOP_LIFT, 0.0)
        val h = maxOf(start + TOP_APPROACH, 1.0)
        val held = (start / h).coerceIn(0.0, 1.0)
        if (reduceTransparency) return listOf(Stop(0.0, 0.0, 1.0), Stop(held, 0.0, 1.0), Stop(1.0, 0.0, 0.0))
        return listOf(
            Stop(0.0, 1.0, TOP_DIM),
            Stop(held * 0.7, 1.0, TOP_DIM),
            Stop(held, 1.0, TOP_DIM * 0.3),
            Stop(1.0, 0.0, 0.0),
        )
    }

    /** How much of the home indicator lies inside the view: none when the view ends above it (the keyboard is up). */
    fun homeIndicatorInView(safeAreaBottom: Double, gapBelowView: Double): Double = maxOf(safeAreaBottom - maxOf(gapBelowView, 0.0), 0.0)

    /** The composer panel's tint over its glass (the maintainer 2026-11-14: "85 is fine"). */
    const val PANEL_FILL = 0.85

    /** The composer panel's corner radius (iOS design notes (not published), composer panel spacing table). */
    const val PANEL_CORNER_RADIUS = 30.0

    /**
     * Stops for a measured bottom overlay, its top at the panel's top: no blur until the panel's middle ([ramp] / 2), full blur from
     * [BOTTOM_BLUR_RAMP] on (under the panel) down; the ground's wash rises with the blur to [MARGIN_WASH] (the maintainer 2026-12-05, "Match":
     * the strip is faint), never a tint. Reduce Transparency: the solid ground from the overlay's top, no blur.
     */
    fun bottomStops(ramp: Double, hidden: Double, home: Double, reduceTransparency: Boolean = false): List<Stop> {
        val h = maxOf(ramp + hidden + home, 1.0)
        if (reduceTransparency) return listOf(Stop(0.0, 0.0, 1.0), Stop(1.0, 0.0, 1.0))
        val start = ramp / 2
        val full = minOf(start + BOTTOM_BLUR_RAMP, ramp)
        return listOf(
            Stop(0.0, 0.0, 0.0),
            Stop(start / h, 0.0, 0.0),
            Stop(full / h, 1.0, MARGIN_WASH),
            Stop(1.0, 1.0, MARGIN_WASH),
        )
    }

    /**
     * Android's SOLID mode without Reduce Transparency's stand-in (API 29-30, no RenderEffect; pm 2026-12-04): no blur, the ground whole
     * from the panel's top across the panel's rows ([height]: the panel's top to the host's bottom; [margin]: the gap under the panel), then
     * [BOTTOM_BLUR_RAMP] of easing, hidden under the panel's body, to [dim] in the margin, so the margin's text shows at half. iOS has no
     * such state (its Reduce Transparency is [bottomStops] with `reduceTransparency`: solid, margin hidden), see docs/ANDROID_NATIVE.md.
     */
    fun solidBottomStops(height: Double, margin: Double, dim: Double = SOLID_MARGIN_DIM): List<Stop> {
        val h = maxOf(height, 1.0)
        val panelBottom = (maxOf(height - margin, 0.0)) / h
        val easeFrom = (maxOf(height - margin - BOTTOM_BLUR_RAMP, 0.0)) / h
        return listOf(Stop(0.0, 0.0, 1.0), Stop(easeFrom, 0.0, 1.0), Stop(panelBottom, 0.0, dim), Stop(1.0, 0.0, dim))
    }
}

/** Title and composer geometry. The canvas is full-bleed; these numbers become the content insets and the two fades. */
data class ChatChrome(val topInset: Double = 0.0, val bottom: ChatFadeBand) {
    /** The nav overlap is the title band, not a band on the first body line. */
    fun navOverlap(safeAreaTop: Double): Double = if (topInset > 0) topInset else maxOf(safeAreaTop, 0.0)
    /** One-line titles and the two-line e2ee header are different heights: the overlay is the MEASURED title, never status + a constant. */
    fun topChromeHeight(titleMaxYInCanvas: Double): Double {
        val measured = maxOf(topInset, titleMaxYInCanvas)
        return if (measured > 1) measured else 0.0
    }
    fun topOverlayHeight(titleMaxYInCanvas: Double): Double {
        val chrome = topChromeHeight(titleMaxYInCanvas)
        return if (chrome > 1) maxOf(chrome - ChatGlassFade.TOP_LIFT, 0.0) + ChatGlassFade.TOP_APPROACH else 0.0
    }
}
