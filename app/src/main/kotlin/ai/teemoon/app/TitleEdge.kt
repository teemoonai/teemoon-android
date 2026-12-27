// ports: teemoon/Views/Chat/TranscriptCollectionView.swift (iOS v1.3.0; the top: topEdgeEffect .soft, the system's soft scroll-edge effect, measured row by row
//        against Claude iOS's top: the planning notes) and teemoon/Views/Chat/ChatFadeBand.swift (iOS v1.3.0)
//        (ChatGlassFade.topStops, kept by iOS as the fallback below iOS 26 and under Reduce Transparency; here ChatFadeBand.kt, unchanged)
//        (the maintainer 2026-12-05 "Good", the planning notes line 248; "No. Why cant the blur look like [Claude iOS]?" was the rejection of the cross-faded blur before it)
package ai.teemoon.app

/**
 * The top edge: iOS 26's soft scroll-edge effect, a progressive blur that is strongest at the top of the screen and runs out to nothing below the pills,
 * under a faint dim. Compose has no backdrop blur and no variable-radius blur, so Android BLENDS a few copies of the transcript's own graphics layer, each
 * blurred at one radius (RenderEffect, API 31+): every row is a weighted mix of two neighbouring radii (or the last blur and the sharp picture), the weights
 * adding to 1 and ramping over 12-14 dp, so the blur grows smoothly up the screen.
 *
 * Not the STEPPED bands this replaced (77fa9c37, 259194bc: each radius drawn over its own rows, no mask), which the maintainer saw on the Pixel 10 Pro on 2026-12-06,
 * shiba dark, a long reply mid-scroll ("Android title blurring is wrong", the planning notes): the line under
 * the pills cut in half where 4.5 dp met 0.8 dp, and, with TileMode.Clamp, a hard-edged rectangle of blur whose top was the host's top and whose sides were
 * the text block's (ComposerEdgeBlur.kt, titleEdge). And not one radius cross-faded by a mask over sharp text (ca6841bf's smeared first line).
 *
 * Every y here is in dp below the PILLS' BOTTOM (negative: behind them, up to the host's top, the status bar's foot). Shortened to Claude iOS's top on 2026-12-06
 * (the maintainer, "like [Claude iOS]'s"; iOS is the reference): line 1 under the pills only lightly soft (Claude iOS's 0.44 sharpness), the text fully sharp
 * by 45 dp below the pills ([END]); TitleEdgeProfileTest holds the model, TitleEdgeShapeTest the device's pixels.
 *
 * The render cost scales with the NUMBER of offscreen passes, not their pixels (measured on the Pixel 10 Pro with the composer's edge: 6 passes, about
 * 4 ms of RenderThread a frame, and half- or quarter-resolution blurs gave nothing). The blend costs [PASSES] = 4: one layer a blurred copy (each takes its
 * weights before its blur, so no mask pass) and the group they are added up in; the sharp copy's share is masked inside the group.
 */
internal object TitleEdgeBands {
    /**
     * One blurred copy of the transcript ([radius] dp, a BlurEffect radius; 0 is the sharp picture) and where it is drawn: its weight by
     * [stops], (dp below the pills' bottom, weight), linear between stops and held beyond the first and the last. At every row the weights
     * add to 1, so a row is a blend of two neighbouring radii, never a step from one radius to the next (fix/120-title-edge-rect, the maintainer
     * 2026-12-06 on the Pixel: the stepped bands of 77fa9c37 cut the line under the pills in half where 4.5 dp met 0.8 dp).
     */
    data class Layer(val radius: Double, val stops: List<Pair<Double, Double>>)

    /**
     * Fitted on the Pixel 10 Pro's stills of the first blend (2026-12-06, shiba dark, TitleEdgeShapeTest read line by line): with 1.6 dp under the pills a
     * line centred 2-6 dp below them read 0.37-0.41 sharpness, under Claude iOS's 0.44, and the 4.5 dp copy's blur reached into it from above. So the light
     * copy is 1.1 dp, and the heavy one is gone 2 dp ABOVE the pills' bottom.
     *
     * Then matched to iOS (fix/120-title-edge-match-ios, pm 2026-12-06: iOS is the reference): the Pixel's stills of those layers read line 1
     * under the pills too sharp by cmp.py's arithmetic (teemoon dark 1.21, nap cat light 0.91; iOS 0.84 and 0.56). The 1.1 dp copy is 1.6 dp and the
     * 0.5 dp one 1.2 dp (BlurEffect's radius is not a sigma: hwui blurs at 0.577 r + 0.5 px, so a 0.5 dp radius barely blurred). Same weights, same
     * [END]; TitleEdgePixelModelTest reads 0.84 / 0.56 on the Pixel's own text, ink 0.50 / 0.35, and line 2 sharp again.
     *
     * Then the band level with the pills made unreadable (fix/120-title-band-unreadable, the maintainer 2026-12-07 via pm: "in dark mode you can make out the
     * text still behind title"; 33659de1's teemoon-dark crop showed "intent" and "inds t" in the gaps between the pills, band edge 0.19 against iOS's
     * 0.08): the heavy copy is 8 dp (was 4.5) and holds to 12 dp above the pills' bottom, running out AT it (was 2 dp above), and the dim behind the
     * pills is 0.60 ([DIM_STOPS]). Line 1 keeps its numbers (the model: 0.84 / 0.62).
     */
    val LAYERS: List<Layer> = listOf(
        Layer(8.0, listOf(-12.0 to 1.0, 0.0 to 0.0)),                                  // behind the pills: unreadable
        Layer(1.6, listOf(-12.0 to 0.0, 0.0 to 1.0, 2.0 to 1.0, 14.0 to 0.0)),        // the first line under them: soft, iOS's 0.84 / 0.56
        Layer(1.2, listOf(2.0 to 0.0, 14.0 to 1.0, 18.0 to 1.0, 30.0 to 0.0)),        // its lower rows, running out: line 2 sharp
        Layer(0.0, listOf(18.0 to 0.0, 30.0 to 1.0)),                                  // sharp from END down
    )

    /** Where the effect ends: sharp from here down. The maintainer 2026-12-06 (via pm, "like [Claude iOS]'s"; iOS shortened to Claude iOS's): text fully sharp by 45 dp below the pills. */
    val END: Double get() = LAYERS.last().stops.first { it.second >= 1.0 }.first

    /**
     * Where the edge's group ends, past [END]: the last blurred copy's tail. A copy takes its weights before its blur, so its blur spreads its weighted
     * rows a few px past the row its weight reaches 0 (3 radii); a group cut at [END] cut that tail, a one-row step of ~1.8 luma across a photo 30 dp
     * under the pills on the Pixel (fix/120-title-blur-image). Ended here, the tail fades out inside the group, and the sharp picture (weight 1 past
     * [END]) carries on below it.
     */
    val GROUP_END: Double get() = END + 3.0 * BLURRED.filter { span(it).second == END }.maxOf { it.radius }

    /** The blurred layers (the sharp one is drawn in the group, masked, with no pass of its own). */
    val BLURRED: List<Layer> get() = LAYERS.filter { it.radius > 0.0 }

    /** Offscreen passes the edge costs: one blur layer a blurred copy, and the group they are added up in. */
    val PASSES: Int get() = BLURRED.size + 1

    fun weight(layer: Layer, y: Double): Double {
        val s = layer.stops
        if (y <= s.first().first) return s.first().second
        for ((a, b) in s.zipWithNext()) if (y <= b.first) return if (b.first == a.first) b.second else a.second + (b.second - a.second) * (y - a.first) / (b.first - a.first)
        return s.last().second
    }

    /** The rows a layer is drawn over, dp below the pills: from its last zero before it shows (or -infinity: up to the host's top) to its first zero after (or +infinity). */
    fun span(layer: Layer): Pair<Double, Double> {
        val s = layer.stops
        val first = s.indexOfFirst { it.second > 0.0 }; val last = s.indexOfLast { it.second > 0.0 }
        return (if (first == 0) Double.NEGATIVE_INFINITY else s[first - 1].first) to (if (last == s.lastIndex) Double.POSITIVE_INFINITY else s[last + 1].first)
    }

    /**
     * The transcript fades in from the host's top: its alpha is 0 at the host's top row (the status bar's foot: Android's transcript does not run
     * under the status bar, so the host's top is where the text ENDS) and 1 [TOP_FADE] dp below it. Before this the blur read the text clamped at that
     * row and drew it there at full strength: a hard top edge 1-2 dp above the pills (the maintainer's Pixel, 2026-12-06). Quadratic, not linear: the linear fade
     * still read 4.0 luma over the status bar in the host's top 2 dp with the user's bubble under it (the first blend on the Pixel, limit 3).
     */
    const val TOP_FADE = 16.0

    fun topFade(yFromHostTop: Double): Double { val t = (yFromHostTop / TOP_FADE).coerceIn(0.0, 1.0); return t * t }

    /**
     * The ground's dim over the blur, (dp below the pills' bottom, strength): dark behind the pills (0.60 since fix/120-title-band-unreadable: with the 8 dp
     * blur, the band's edge is iOS's; 33659de1's 0.10 left glyphs readable in the gaps), 0.30 over the first line (so it reads grey, not
     * bright and smeared), gone by [END].
     */
    val DIM_STOPS: List<Pair<Double, Double>> = listOf(0.0 to 0.60, 8.0 to 0.30, 16.0 to 0.25, 28.0 to 0.0)

    fun dimAt(y: Double): Double {
        if (y <= DIM_STOPS.first().first) return DIM_STOPS.first().second
        for ((a, b) in DIM_STOPS.zipWithNext()) if (y <= b.first) return a.second + (b.second - a.second) * (y - a.first) / (b.first - a.first)
        return 0.0
    }

    /**
     * The SOLID fallback (the high-contrast stand-in for Reduce Transparency; layoutlib, no RenderEffect): no blur at all. The title bar's solid ground
     * ends [SOLID_RUN_OUT] dp below the bar and fades out over it, so the text slides under the bar and out of the ground instead of being cut by it
     * (iOS's reduceTransparency stops, ChatGlassFade.topStops: the ground whole to the bar's foot, then gone over 10).
     */
    const val SOLID_RUN_OUT = 10.0
}
