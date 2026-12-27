// The sheet's corner is iOS's continuous corner, not a circular arc (the maintainer on the Pixel, build 73111382, via review
// 2026-12-09: "The Android sheets dont have as nice curves as ios sheets").
//
// THE iOS EDGE, read off two simulator stills by tools/ios_corner_profile.py (the planning notes: the where sheet
// at rest, iOS, and the model card at the large detent, iOS; both 2.736 px/pt). For each still: the
// corner's 45-degree point gives its radius r (a circle and the 60% continuous curve of radius r both cross the diagonal
// r(1 - 1/sqrt 2) in from each side): 35.76 pt at rest, 37.51 pt at the large detent. Then the edge's inset from the
// straight side at depths 0.30 .. 1.20 r below the straight top, each the mean of the row reading and (the corner being
// symmetric) the column reading, over r. The two stills agree to 0.003 r (0.4 px at this test's radius) except one
// reading at 0.75 r, where a background dot sits on the edge of the where still (0.009 r); IOS below is their mean.
// What the script measured, as fits over each still's ~250 edge points:
//   where sheet: circle r 36.50 pt rms 0.28 pt;  60% continuous r 36.25 pt rms 0.16 pt
//   model card:  circle r 38.25 pt rms 0.29 pt;  60% continuous r 38.00 pt rms 0.13 pt
// The two shapes agree to the 45-degree point; they part where the corner meets the straight side: the circle is straight
// from depth r, iOS's edge is still 0.011 r in at r and 0.005 r in at 1.2 r — it eases into the side.
//
// THE BAR: N = 1.5 px at xxhdpi, as the largest |inset - iOS| over those depths at the sheet's own radius (44 dp = 132 px
// here). The ideal shapes against IOS at 132 px: the circle misses by up to 2.19 px (at 0.85 r) and by more than 1.5 px
// over 0.70-0.95 r; the 60% curve by up to 1.02 px (at 0.60 r, where both shapes read 0.65 px under iOS: the stills'
// edge reads a little wide there). N sits above the curve's 1.02 plus the rasteriser's own ~0.3 px, and below the
// circle's 2.19. Measured here: before (RoundedCornerShape) and after (ContinuousCornerShape) in the commit message.
//
// DELIBERATE EXCEPTION (the maintainer 2026-12-09, typed in the perf session: "Lets just use Androids native primatives for the
// corners that are causibf slowdown"): the SHEET itself now draws Android's circular round rect at the same radius, since
// HWUI has no fast path for a path clip and the continuous corner cost ~4-5 ms a frame while a sheet scrolls
// (the planning notes; docs/ANDROID_NATIVE.md). So the sheet's case below
// holds the circle (within 0.6 px of the ideal arc, the rasteriser's ~0.3 px with room) and records that it no longer
// meets iOS's edge. The shape-alone cases still hold ContinuousCornerShape to iOS, for the surfaces that keep it.
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class SheetCornerProfileTest {
    @get:Rule val rule = createComposeRule()

    /** iOS's edge: inset / r at depth / r = 0.30, 0.35 .. 1.20 (the mean of the two stills; see the file's top). */
    private val ios = floatArrayOf(
        0.28555f, 0.24475f, 0.20500f, 0.16950f, 0.13890f, 0.11395f, 0.09205f, 0.07360f, 0.05880f, 0.04225f,
        0.03600f, 0.02790f, 0.02055f, 0.01545f, 0.01090f, 0.01020f, 0.00815f, 0.00705f, 0.00510f,
    )
    private val maxPx = 1.5f
    /** A circle's edge at the same depths: inset / r = 1 - sqrt(1 - (1 - t)^2) above depth r, 0 below. */
    private val circle = FloatArray(ios.size) { i -> val t = 0.30f + 0.05f * i; if (t >= 1f) 0f else 1f - kotlin.math.sqrt(1f - (1f - t) * (1f - t)) }
    private val circlePx = 0.6f

    /** The maintainer's exception (file top): the sheet is Android's circle at iOS's radius, not iOS's continuous curve. */
    @Test fun theSheetsCornerIsAndroidsCircle_TheOwnersExceptionForScroll() {
        rule.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                IosSheet(visible = true, tops = listOf(SheetDetents.MEDIUM), onDismiss = {}, grabber = false, containerColor = Color.White) {}
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
        val px = rule.onRoot().captureToImage().toPixelMap()
        val b = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot
        val c = corner(px, sheetTop = b.top, sheetMidY = b.top + b.height / 2, from = b.left)
        val d = rule.density.density
        // the resting sheet's corner: the display's radius less the 8 dp float (Robolectric reports none: 52 - 8)
        assertEquals("the corner's radius at its 45-degree point (dp)", 44f, c.r45 / d, 0.5f)
        val dev = deviation(c, circle)
        val fromIos = deviation(c)
        println("SHEET_CORNER sheet r45 ${c.r45} px vs circle worst ${dev.max()} px; vs iOS worst ${fromIos.max()} px")
        assertTrue("the sheet's corner is the circular arc within $circlePx px at r ${c.r45} px: " +
            "worst ${"%.2f".format(dev.max())} px; per depth ${dev.joinToString { "%.2f".format(it) }}", dev.max() <= circlePx)
        assertTrue("and no longer iOS's continuous edge (the circle misses it by more than $maxPx px): ${"%.2f".format(fromIos.max())} px", fromIos.max() > maxPx)
    }

    /** The shape alone at the model card's radius (38 dp), clipped AND with a shaped background, as callers use it. */
    @Test fun theShapeAloneMeetsIosAtIosRadius() {
        rule.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.size(300.dp, 300.dp).testTag("box").clip(ContinuousCornerShape(38.dp)).background(Color.White, ContinuousCornerShape(38.dp)))
            }
        }
        val px = rule.onRoot().captureToImage().toPixelMap()
        val b = rule.onNodeWithTag("box").fetchSemanticsNode().boundsInRoot
        val c = corner(px, sheetTop = b.top, sheetMidY = b.top + b.height / 2, from = b.left)
        assertEquals("radius at the 45-degree point (dp)", 38f, c.r45 / rule.density.density, 0.5f)
        val dev = deviation(c)
        println("SHEET_CORNER shape38 r45 ${c.r45} px worst ${dev.max()} px: ${dev.joinToString { "%.2f".format(it) }}")
        assertTrue("38 dp: worst ${"%.2f".format(dev.max())} px; ${dev.joinToString { "%.2f".format(it) }}", dev.max() <= maxPx)
    }

    /** One convex outline (shadow takes it on API 29+); smoothing 0 is the circle; past half the side it clamps, as UIKit. */
    @Test fun theOutlineIsConvexAndClamps() {
        val dens = Density(3f)
        val o = ContinuousCornerShape(20.dp).createOutline(Size(300f, 200f), LayoutDirection.Ltr, dens)
        assertTrue("a generic outline", o is Outline.Generic)
        assertTrue("one corner's control polygon turns one way only (so the curve and the outline are convex)", convex(cornerCurve(60f, IOS_CORNER_SMOOTHING, 100f)))
        assertTrue("its bounds are the rect", (o as Outline.Generic).path.getBounds().let { abs(it.left) < 0.01f && abs(it.top) < 0.01f && abs(it.right - 300f) < 0.01f && abs(it.bottom - 200f) < 0.01f })
        // 50 dp = 150 px on a 300 x 120 rect: the corner spans at most 60 px (half the short side) and stays convex — a capsule
        val clamped = cornerCurve(150f, IOS_CORNER_SMOOTHING, 60f)
        assertEquals("the span is half the short side", 60f, clamped.p, 0.001f)
        val big = ContinuousCornerShape(50.dp).createOutline(Size(300f, 120f), LayoutDirection.Ltr, dens) as Outline.Generic
        assertTrue("clamped: still convex", convex(clamped))
        assertTrue("clamped: the left side's middle is on the edge", big.path.getBounds().let { abs(it.left) < 0.01f && abs(it.bottom - 120f) < 0.01f })
        // s = 0: the ease-in and ease-out vanish, the arc is the quarter circle
        val circle = cornerCurve(30f, 0f, 1000f)
        assertEquals(30f, circle.p, 0.001f)
        val arc = circle.cubics[1]
        assertEquals("the arc starts on the top side's tangent", 30f, arc[0], 0.01f); assertEquals(0f, arc[1], 0.01f)
        assertEquals("and ends on the left side's", 0f, arc[6], 0.01f); assertEquals(30f, arc[7], 0.01f)
        assertEquals("a quarter circle's control", 30f - 30f * 0.5523f, arc[2], 0.05f)
    }

    /** android.graphics.Path.isConvex is unreliable by its own javadoc (deprecated in API 30): check the control points. */
    private fun convex(c: CornerCurve): Boolean {
        val pts = mutableListOf(c.cubics[0][0] to c.cubics[0][1])
        for (s in c.cubics) for (i in 1..3) pts += s[2 * i] to s[2 * i + 1]
        val turns = pts.zipWithNext().zipWithNext().map { (e, f) ->
            val (a, b) = e; val (_, d) = f
            (b.first - a.first) * (d.second - b.second) - (b.second - a.second) * (d.first - b.first)
        }
        return turns.all { it <= 1e-3f } || turns.all { it >= -1e-3f }
    }

    private class Corner(val r45: Float, val rows: List<Pair<Float, Float>>, val cols: List<Pair<Float, Float>>)

    /** |Android - iOS| in px at each depth of [ios], the corner normalised by its own 45-degree radius. */
    private fun deviation(c: Corner, profile: FloatArray = ios): List<Float> = profile.indices.map { i ->
        val t = 0.30f + 0.05f * i
        val readings = listOfNotNull(interp(c.rows, t * c.r45), interp(c.cols, t * c.r45))
        val inset = readings.average().toFloat()
        abs(inset - profile[i] * c.r45)
    }

    private fun interp(tab: List<Pair<Float, Float>>, x: Float): Float? {
        for ((a, b) in tab.zipWithNext()) if (a.first <= x && x <= b.first)
            return if (b.first == a.first) a.second else a.second + (b.second - a.second) * (x - a.first) / (b.first - a.first)
        return null
    }

    /**
     * The top-left corner of a white shape on black: its straight top and left sides (subpixel, from the coverage of the
     * edge pixels), then for each pixel row the uncovered width from the left side (the inset at that row's centre) and
     * for each pixel column the uncovered height from the top. Coverage is the pixel's grey.
     */
    private fun corner(px: PixelMap, sheetTop: Float, sheetMidY: Float, from: Float): Corner {
        fun cov(x: Int, y: Int) = px[x, y].let { (it.red + it.green + it.blue) / 3f }.coerceIn(0f, 1f)
        val midY = sheetMidY.roundToInt()
        val xa = from.roundToInt()
        val left = xa + (0 until 60).sumOf { (1f - cov(xa + it, midY)).toDouble() }.toFloat()
        val ya = (sheetTop - 4).roundToInt().coerceAtLeast(0)
        val colX = (left + 250).roundToInt()
        val top = ya + (0 until 40).sumOf { (1f - cov(colX, ya + it)).toDouble() }.toFloat()
        val span = 220
        val rows = (0 until span).map { k ->
            val y = top.toInt() + k
            val inset = (0 until span).sumOf { (1f - cov(left.toInt() + it, y)).toDouble() }.toFloat() - (left - left.toInt())
            (y + 0.5f - top) to inset
        }.filter { it.first > 0f }
        val cols = (0 until span).map { k ->
            val x = left.toInt() + k
            val inset = (0 until span).sumOf { (1f - cov(x, top.toInt() + it)).toDouble() }.toFloat() - (top - top.toInt())
            (x + 0.5f - left) to inset
        }.filter { it.first > 0f }
        // the 45-degree point: where the row reading's inset equals its depth
        val diag = rows.zipWithNext().first { (a, b) -> a.second >= a.first && b.second < b.first }.let { (a, b) ->
            val fa = a.second - a.first; val fb = b.second - b.first
            a.first + (b.first - a.first) * fa / (fa - fb)
        }
        return Corner(diag / (1f - 1f / sqrt(2f)), rows, cols)
    }
}
