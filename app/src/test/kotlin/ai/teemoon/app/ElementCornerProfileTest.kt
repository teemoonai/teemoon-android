// Every rounded rectangle draws iOS's continuous corner, not only the sheets (the maintainer 2026-12-09, answered in review:
// "Everywhere, in 1.2.0 (Recommended)"). SwiftUI's RoundedRectangle and .rect(cornerRadius:) are continuous by default,
// so iOS's cards, composer and bubbles all ease into their sides; Android drew them with RoundedCornerShape's circle.
//
// THE METHOD is SheetCornerProfileTest's, on three elements that render here as the app draws them: a grouped-row card
// (InsetGroup, through themeCorners), the composer panel (Composer, "chat.composerPanel") and a three-line user bubble
// (UserBubble), each on black in the dark palette.
//
// THE iOS EDGES, read off native 3x simulator stills (1206 px wide, black ground) by
// `python3 -I tools/ios_corner_profile.py --elements` (the planning notes):
//   card      chat-filter-b/3ddbf8cd/hosted-renders/dark_chatsList_button.png  (the chats list's card)  r45 26.00 pt
//   composer  chatlist-theme/61746cb7/stills/after/photo-gap-teemoon-dark.png   (the panel's top-left)   r45 29.85 pt
//   bubble    title-pill/6ebfd52f/stills/blurline-teemoon-dark-0.png           (a three-line bubble's top-right, mirrored) r45 24.01 pt
// Each edge is read where a row (or column) first reaches half of the plateau just inside it — the composer's rim is
// brighter than its fill, so coverage would read it wide — and normalised by its own 45-degree radius. Against the ideal
// shapes: a circle misses iOS by up to 0.0132 r (card), 0.0172 r (composer), 0.0180 r (bubble); the 60% continuous curve
// by 0.0048 r, 0.0051 r, 0.0060 r. The three agree with the sheets' numbers (SheetCornerProfileTest) to 0.003 r.
//
// THE BAR is relative, N = 0.010 r: the elements' radii (20-30 dp) are smaller than the sheet's 44, and at 3x a circle of
// 20 dp misses iOS by under a pixel, inside the rasteriser's own ~0.3 px. So each element is drawn at density 6 (its
// radius 120-180 px; the layout is the app's, in dp, only the pixels finer) and held to 0.010 of its own radius: above the
// curve's 0.005-0.006 r plus the rasteriser's 0.3 px (0.002 r at this size), below the circle's 0.013-0.018 r.
// Measured: before (RoundedCornerShape) and after (ContinuousCornerShape) in the commit message.
//
// DELIBERATE EXCEPTION (the maintainer 2026-12-09, typed in the perf session: "Lets just use Androids native primatives for the
// corners that are causibf slowdown"): cards, grouped rows, menus and alerts (themeCorners, InsetGroup) draw Android's
// circular round rect at iOS's radius, since HWUI has no fast path for a path clip and the continuous corner cost frames in
// every scrolling list (the planning notes; docs/ANDROID_NATIVE.md). The
// card case holds the circle (within the same 0.010 r of the ideal arc). The composer and bubble keep iOS's curve.
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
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
class ElementCornerProfileTest {
    @get:Rule val rule = createComposeRule()

    /** iOS's edges: inset / r at depth / r = 0.30, 0.35 .. 1.20 (tools/ios_corner_profile.py --elements). */
    private val iosCard = floatArrayOf(
        0.28579f, 0.24052f, 0.20031f, 0.16559f, 0.13572f, 0.11014f, 0.08845f, 0.07047f, 0.05530f, 0.04306f,
        0.03293f, 0.02453f, 0.01804f, 0.01425f, 0.01136f, 0.00948f, 0.00739f, 0.00815f, 0.00589f,
    )
    private val iosComposer = floatArrayOf(
        0.28593f, 0.23979f, 0.19985f, 0.16527f, 0.13515f, 0.11061f, 0.08905f, 0.07098f, 0.05612f, 0.04489f,
        0.03393f, 0.02654f, 0.02226f, 0.01557f, 0.01124f, 0.01106f, 0.00905f, 0.00625f, 0.00376f,
    )
    private val iosBubble = floatArrayOf(
        0.28579f, 0.24007f, 0.19981f, 0.16502f, 0.13554f, 0.11060f, 0.08912f, 0.07165f, 0.05747f, 0.04494f,
        0.03650f, 0.02813f, 0.02305f, 0.01646f, 0.01384f, 0.01171f, 0.01000f, 0.00751f, 0.00531f,
    )
    /** A circle's edge at the same depths: inset / r = 1 - sqrt(1 - (1 - t)^2) above depth r, 0 below. */
    private val circle = FloatArray(iosCard.size) { i -> val t = 0.30f + 0.05f * i; if (t >= 1f) 0f else 1f - sqrt(1f - (1f - t) * (1f - t)) }
    private val bar = 0.010f
    private val scale = 6f

    /** The maintainer's exception (file top): the grouped card is Android's circle at iOS's 26, not iOS's continuous curve. */
    @Test fun aGroupedCardsCornerIsAndroidsCircle_TheOwnersExceptionForScroll() = check("card", CardRadii.INSET_GROUP.value, circle, { rule.onNodeWithTag("card") }) {
        InsetGroup(Modifier.testTag("card")) {
            Text("bread recipe", Modifier.padding(16.dp)); Text("tax letter", Modifier.padding(16.dp))
        }
    }

    @Test fun theComposerPanelsCornerFollowsIos() = check("composer", ComposerSpacing.PANEL_RADIUS.value, iosComposer, { rule.onNodeWithTag("chat.composerPanel") }) {
        Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {})
    }

    @Test fun aBubblesCornerFollowsIos() = check("bubble", 24f, iosBubble, { rule.onNodeWithText(BUBBLE, substring = true) }) {
        UserBubble(BUBBLE)
    }

    private fun check(name: String, radiusDp: Float, ios: FloatArray, node: () -> SemanticsNodeInteraction, content: @Composable () -> Unit) {
        rule.setContent {
            TeemoonTheme(dark = true) {
                CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).padding(start = 10.dp, top = 10.dp).requiredWidth(320.dp)) { content() }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
        val image = rule.onRoot().captureToImage()
        val px = image.toPixelMap()
        val bounds = node().fetchSemanticsNode().boundsInRoot
        save(name, image.asAndroidBitmap(), bounds)
        val c = corner(px, bounds, radiusDp * scale)
        assertEquals("$name: the corner's radius at its 45-degree point (dp)", radiusDp, c.r45 / scale, 0.5f)
        val dev = ios.indices.map { i ->
            val t = 0.30f + 0.05f * i
            val inset = listOfNotNull(interp(c.rows, t * c.r45), interp(c.cols, t * c.r45)).average().toFloat()
            abs(inset - ios[i] * c.r45)
        }
        val worst = dev.max()
        println("ELEMENT_CORNER $name r45 ${"%.1f".format(c.r45)} px worst ${"%.2f".format(worst)} px = ${"%.4f".format(worst / c.r45)} r: ${dev.joinToString { "%.2f".format(it) }}")
        assertTrue("$name: the corner meets its reference edge (iOS's, or the circle where the owner's exception holds) within $bar r (${"%.2f".format(bar * c.r45)} px at r ${"%.1f".format(c.r45)} px): " +
            "worst ${"%.2f".format(worst)} px = ${"%.4f".format(worst / c.r45)} r; per depth ${dev.joinToString { "%.2f".format(it) }}", worst <= bar * c.r45)
    }

    /** The element and 30 px round it, for the crop sheet (the planning notes): build/corner-shots. */
    private fun save(name: String, bmp: android.graphics.Bitmap, b: Rect) {
        val x = (b.left - 30).roundToInt().coerceAtLeast(0); val y = (b.top - 30).roundToInt().coerceAtLeast(0)
        val w = (bmp.width - x).coerceAtMost((b.width + 60).roundToInt()); val h = (bmp.height - y).coerceAtMost((b.height + 60).roundToInt())
        val dir = java.io.File("build/corner-shots").apply { mkdirs() }
        java.io.FileOutputStream(java.io.File(dir, "$name.png")).use { android.graphics.Bitmap.createBitmap(bmp, x, y, w, h).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Per-corner radii (a code block's bar, the chats list's first and last rows): a corner of 0 is square; start/end follow the layout direction. */
    @Test fun perCornerRadiiAndTheirMirror() {
        val dens = Density(1f)
        val size = androidx.compose.ui.geometry.Size(200f, 100f)
        val top = ContinuousCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 0.dp, bottomStart = 0.dp)
        val o = top.createOutline(size, androidx.compose.ui.unit.LayoutDirection.Ltr, dens) as androidx.compose.ui.graphics.Outline.Generic
        val region = android.graphics.Region().apply { setPath(o.path.asAndroidPath(), android.graphics.Region(0, 0, 200, 100)) }
        assertTrue("the bottom corners are square", region.contains(1, 98) && region.contains(198, 98))
        assertTrue("the top corners are cut", !region.contains(1, 1) && !region.contains(198, 1))
        assertTrue("the sides are whole below the corner's span (1.6 r = 32)", region.contains(1, 40) && region.contains(198, 40))
        // only the top-start corner, mirrored: LTR cuts the top-left, RTL the top-right
        val one = ContinuousCornerShape(topStart = 20.dp, topEnd = 0.dp, bottomEnd = 0.dp, bottomStart = 0.dp)
        fun reg(d: androidx.compose.ui.unit.LayoutDirection) = android.graphics.Region().apply {
            setPath((one.createOutline(size, d, dens) as androidx.compose.ui.graphics.Outline.Generic).path.asAndroidPath(), android.graphics.Region(0, 0, 200, 100)) }
        assertTrue("LTR: top-left cut, top-right square", reg(androidx.compose.ui.unit.LayoutDirection.Ltr).let { !it.contains(1, 1) && it.contains(198, 1) })
        assertTrue("RTL: top-right cut, top-left square", reg(androidx.compose.ui.unit.LayoutDirection.Rtl).let { it.contains(1, 1) && !it.contains(198, 1) })
        // all four equal: the same path as the one-radius shape
        assertEquals(ContinuousCornerShape(20.dp), ContinuousCornerShape(20.dp, 20.dp, 20.dp, 20.dp))
    }

    /** The arithmetic hit test agrees with the path: ThemeRow's drawsAt reads it, its visible region draws the path. */
    @Test fun containsAgreesWithThePath() {
        val rect = Rect(10f, 20f, 310f, 140f); val r = 30f
        val path = continuousRectPath(rect, r).asAndroidPath()
        val region = android.graphics.Region().apply { setPath(path, android.graphics.Region(0, 0, 400, 200)) }
        var checked = 0
        for (y in 18..142 step 1) for (x in 8..60 step 1) {
            val p = androidx.compose.ui.geometry.Offset(x + 0.5f, y + 0.5f)
            val inside = continuousRectContains(rect, r, p)
            // a pixel the path's edge crosses can go either way; read only the ones clear of it
            val near = (-1..1).any { dx -> (-1..1).any { dy -> region.contains(x + dx, y + dy) != region.contains(x, y) } }
            if (!near) { assertEquals("($x, $y)", region.contains(x, y), inside); checked++ }
        }
        assertTrue("checked $checked", checked > 4000)
        // and the row edge: one row's outer edge, open where the card goes on, ends on the sides
        val edge = continuousRowEdgePath(androidx.compose.ui.geometry.Size(300f, 80f), 20f, first = true, last = false)
        assertTrue("the edge spans the row", edge.getBounds().let { abs(it.left) < 0.01f && abs(it.right - 300f) < 0.01f && abs(it.top) < 0.01f && abs(it.bottom - 80f) < 0.01f })
    }

    private class Corner(val r45: Float, val rows: List<Pair<Float, Float>>, val cols: List<Pair<Float, Float>>)

    private fun interp(tab: List<Pair<Float, Float>>, x: Float): Float? {
        for ((a, b) in tab.zipWithNext()) if (a.first <= x && x <= b.first)
            return if (b.first == a.first) a.second else a.second + (b.second - a.second) * (x - a.first) / (b.first - a.first)
        return null
    }

    /** tools/ios_corner_profile.py's half_crossing: where the run first reaches half of the plateau just past the ground. */
    private fun halfCrossing(v: FloatArray): Float? {
        for (i in v.indices) if (v[i] > 4f) {
            val half = (i until minOf(v.size, i + 4)).maxOf { v[it] } / 2f
            var j = i
            while (j > 0 && v[j - 1] >= half) j--
            while (v[j] < half) j++
            if (j == 0) return 0f
            return j - 1 + (half - v[j - 1]) / (v[j] - v[j - 1])
        }
        return null
    }

    /**
     * The top-left corner of the element whose (approximate) bounds are [b]: its straight top (read in columns 2.2-2.5 r
     * in) and left (read in rows about its middle), then for each row the edge's inset from the left side and for each
     * column its depth below the top — as the script reads iOS's, with pixel centres at +0.5.
     */
    private fun corner(px: PixelMap, b: Rect, r: Float): Corner {
        fun v(x: Int, y: Int) = px[x, y].let { maxOf(it.red, it.green, it.blue) * 255f }
        val x0 = (b.left - 30).roundToInt().coerceAtLeast(0)
        val y0 = (b.top - 30).roundToInt().coerceAtLeast(0)
        val span = (2.6f * r).roundToInt()
        fun row(y: Int) = halfCrossing(FloatArray(span) { v(x0 + it, y) })?.let { x0 + it + 0.5f }
        fun col(x: Int) = halfCrossing(FloatArray(span) { v(x, y0 + it) })?.let { y0 + it + 0.5f }
        val tops = ((x0 + 30 + 2.2f * r).roundToInt()..(x0 + 30 + 2.5f * r).roundToInt() step 3).mapNotNull { col(it) }.sorted()
        val top = tops[tops.size / 2]
        val midY = ((b.top + b.bottom) / 2).roundToInt().coerceAtMost(px.height - 20)
        val lefts = (midY - 15..midY + 15 step 3).mapNotNull { row(it) }.sorted()
        val left = lefts[lefts.size / 2]
        val n = (1.4f * r).roundToInt()
        val rows = (1..n).mapNotNull { k -> val y = top.toInt() + k; row(y)?.let { (y + 0.5f - top) to (it - left) } }
        val cols = (1..n).mapNotNull { k -> val x = left.toInt() + k; col(x)?.let { (x + 0.5f - left) to (it - top) } }
        // the 45-degree point: where the row reading's inset equals its depth
        val diag = rows.zipWithNext().first { (a, b) -> a.second >= a.first && b.second < b.first }.let { (a, b) ->
            val fa = a.second - a.first; val fb = b.second - b.first
            a.first + (b.first - a.first) * fa / (fa - fb)
        }
        return Corner(diag / (1f - 1f / sqrt(2f)), rows, cols)
    }

    private companion object {
        const val BUBBLE = "question 10: what does this actually prove, and how would I check it myself? one more line to be sure"
    }
}
