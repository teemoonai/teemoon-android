// Backlog #63 (pm 2026-12-13, after the maintainer: "the issue earlier is when we tried to not use the default curve, performance got
// very slow because it was rerendering it often"): variant C's shape must cost no path work after its first frame at a
// size. Counted here: one path per distinct size, none for a recomposition, none for a scroll of a list whose rows share
// the shape and the size. This is the CPU side only. The regression dbf6102 / f554eac reverted was the RenderThread's:
// HWUI clipping and filling a path every frame, which no cache on this side removes; SheetCornerFrameTimeTest
// (androidTest, the Pixel) measures that.
package ai.teemoon.app.motion

import ai.teemoon.app.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class CornerVariantShapesTest {
    @get:Rule val compose = createComposeRule()
    private val d = Density(3f)

    @Test fun onePathPerDistinctSize() {
        val s = CachedContinuousCornerShape(38.dp)
        val a = Size(1200f, 2000f); val b = Size(1200f, 1100f)
        val first = s.createOutline(a, LayoutDirection.Ltr, d)
        repeat(100) { assertSame("a size it has seen allocates nothing", first, s.createOutline(a, LayoutDirection.Ltr, d)) }
        assertEquals(1, s.builds)
        s.createOutline(b, LayoutDirection.Ltr, d); s.createOutline(a, LayoutDirection.Ltr, d); s.createOutline(b, LayoutDirection.Ltr, d)
        assertEquals("two sizes, two paths", 2, s.builds)
        assertTrue(first is Outline.Generic)
    }

    @Test fun theConcentricVariantStaysOnTheFastPath() {
        // B moves a radius and nothing else: RoundedCornerShape's outline is Outline.Rounded, which HWUI clips, fills and
        // shadows as a round rect (its fast path), the same draw today's corner makes
        val o = CornerVariantShapes.concentricSheet.createOutline(Size(1200f, 2000f), LayoutDirection.Ltr, d)
        assertTrue("B is a native round rect, not a path: $o", o is Outline.Rounded)
        assertTrue(CornerVariantShapes.todaySheet.createOutline(Size(1200f, 2000f), LayoutDirection.Ltr, d) is Outline.Rounded)
        assertTrue("C_GROUND clips on the native circle", CornerVariantShapes.continuousSheetClip.createOutline(Size(1200f, 2000f), LayoutDirection.Ltr, d) is Outline.Rounded)
    }

    @Test fun theNativeClipCircleStaysInsideTheContinuousGround() {
        // C_GROUND clips the content to a circle of (1 + s)·r and draws the continuous ground of r: no content pixel may land
        // outside the ground. Every point of the circle's corner arc, a hair inward, is inside the continuous corner.
        for (rDp in listOf(25f, 38f, 44f)) {
            val r = rDp * 3f; val big = innerCircleRadius(rDp.dp).value * 3f
            val rect = Rect(0f, 0f, 1200f, 2000f)
            for (i in 0..90) {
                val t = Math.toRadians(180.0 + i)   // the top-left arc, from the left side round to the top
                val p = Offset((big + big * cos(t)).toFloat() + 0.75f, (big + big * sin(t)).toFloat() + 0.75f)
                assertTrue("r=$rDp: the clip circle at ${i}° ($p) is outside the continuous ground", continuousRectContains(rect, r, p))
            }
        }
    }

    @Test fun noPathOnRecompositionOrScroll() {
        val ground = CachedContinuousCornerShape(38.dp)
        val row = CachedContinuousCornerShape(12.dp)
        var tick by mutableIntStateOf(0)
        compose.setContent {
            Column {
                // the sheet's way (C_GROUND): drawn behind from the cache on every draw, clipped natively. A recomposition
                // under it alone does not redraw it at all; this one changes its own colour, so each tick redraws the ground
                Box(Modifier.size(300.dp, 200.dp).continuousGround(ground, if (tick % 2 == 0) Color.DarkGray else Color.Gray, RoundedCornerShape(innerCircleRadius(38.dp)))) { Text("tick $tick") }
                // a list whose rows all clip to and fill one shape at one size
                LazyColumn(Modifier.height(300.dp).fillMaxWidth().testTag("list")) {
                    items((0 until 200).toList()) { i -> Box(Modifier.fillMaxWidth().height(56.dp).clip(row).background(Color.Gray, row)) { Text("row $i") } }
                }
            }
        }
        compose.waitForIdle(); compose.onRoot().captureToImage()
        assertEquals("the ground: one size, one path", 1, ground.builds)
        assertEquals("the rows: one size, one path", 1, row.builds)
        val drawnBefore = ground.calls
        // Robolectric draws a frame when asked: captureToImage is that frame
        repeat(20) { tick++; compose.waitForIdle(); compose.onRoot().captureToImage() }
        assertTrue("the recompositions redrew the ground (${ground.calls} calls), so the count means something", ground.calls > drawnBefore)
        assertEquals("no path for a recomposition", 1, ground.builds)
        listOf(40, 120, 199, 0).forEach { compose.onNodeWithTag("list").performScrollToIndex(it); compose.waitForIdle(); compose.onRoot().captureToImage() }
        assertEquals("no path for a scroll", 1, row.builds)
        assertEquals(1, ground.builds)
    }
}
