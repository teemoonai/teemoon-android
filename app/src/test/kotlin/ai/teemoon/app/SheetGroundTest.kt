// A sheet carries its own ground and pattern (the maintainer via pm 2026-12-09: "In ios pulling sheet up keeps background on sheet
// but in android the background is just seen through transparent sheet … Ios actually looks like a sheet is pulled but
// android doesnt"). iOS draws a sheet page's ThemePattern in the page's own coordinates (ThemeDecorViews.swift), so the
// dots ride with the sheet; Android's themePattern anchored every grid to the ROOT, so inside a sheet the dots stood still
// and lined up with the chat's behind it while only the content moved — it read as a see-through sheet.
//
// Held mid-drag at two positions, the sheet's dot rows sit at the same offset from the sheet's top edge (they moved by
// exactly the drag), the first one half a spacing down (the grid starts at the sheet's top, as iOS's Canvas does at its
// view's), and nothing of the screen behind (a red ground with its own pattern) shows through the sheet.
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class SheetGroundTest {
    @get:Rule val rule = createComposeRule()

    /** Pond: dots, 28dp apart, 3dp radius. Light, so the sheet's ground is the page ground (no elevated rung). */
    private val theme = Themes.POND

    private data class Look(val sheetTop: Float, val dotRows: List<Float>, val redInside: Int)

    @Test fun theSheetsDotsTravelWithTheSheetAndNothingShowsThrough() {
        rule.setContent {
            TeemoonTheme(theme = theme, dark = false) {
                // the screen behind: a red ground with the theme's pattern, root-anchored as the chat's is
                Box(Modifier.fillMaxSize().background(Color.Red).themePattern(art = false)) {
                    IosSheet(visible = true, tops = listOf(SheetDetents.WHERE, SheetDetents.LARGE), onDismiss = {}, grabber = true,
                        containerColor = TeemoonColors.groupedBackground) {
                        GroupedPage(scroll = false) {}
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
        val sp = with(rule.density) { theme.background.pattern!!.spacing.toPx() }

        // hold the finger down: the sheet stays where the drag put it (no settle until the finger lifts)
        rule.onNodeWithTag("sheet").performTouchInput { down(center); moveBy(Offset(0f, -40f)); moveBy(Offset(0f, -100f)) }
        rule.mainClock.advanceTimeBy(100)
        val a = look(sp)
        rule.onNodeWithTag("sheet").performTouchInput { moveBy(Offset(0f, -137f)) }
        rule.mainClock.advanceTimeBy(100)
        val b = look(sp)
        rule.onNodeWithTag("sheet").performTouchInput { up() }

        assertTrue("the drag moved the sheet (a ${a.sheetTop}, b ${b.sheetTop})", abs(a.sheetTop - b.sheetTop) > 100f)
        assertTrue("dot rows found in the sheet (a ${a.dotRows.size}, b ${b.dotRows.size})", a.dotRows.size >= 5 && b.dotRows.size >= 5)
        val phaseA = phase(a, sp); val phaseB = phase(b, sp)
        assertEquals("the dots moved by exactly the drag: their offset from the sheet's top is the same at both positions " +
            "(a $phaseA px, b $phaseB px; sheet tops ${a.sheetTop}, ${b.sheetTop})", phaseA, phaseB, 1.5f)
        assertEquals("the grid starts at the sheet's top edge, the first row half a spacing down (as iOS's Canvas)", sp / 2, phaseA, 1.5f)
        assertEquals("nothing of the red screen shows through the sheet (a)", 0, a.redInside)
        assertEquals("nothing of the red screen shows through the sheet (b)", 0, b.redInside)
    }

    /**
     * iOS 26's frame (the where sheet's reference, iOS): at rest it floats 8pt in from the sides, at the large
     * detent it is edge to edge; the grabber is ~57 x 3.5pt, its top 6pt under the sheet's edge.
     */
    @Test fun theSheetFloatsAtRestAndIsEdgeToEdgeAtFull() {
        rule.setContent {
            TeemoonTheme(theme = theme, dark = false) {
                Box(Modifier.fillMaxSize()) {
                    IosSheet(visible = true, tops = listOf(SheetDetents.WHERE, SheetDetents.LARGE), onDismiss = {}, grabber = true,
                        containerColor = TeemoonColors.groupedBackground) { GroupedPage(scroll = false) {} }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
        val d = rule.density.density
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val sheet = rule.onNodeWithTag("sheet").fetchSemanticsNode()
        val g = rule.onNodeWithTag("sheet.grabber", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals("grabber width", 57f, g.width / d, 0.5f)
        assertEquals("grabber height", 3.5f, g.height / d, 0.5f)
        assertEquals("grabber's top under the sheet's edge", 6f, (g.top - sheet.boundsInRoot.top) / d, 0.5f)
        val atRest = sheetFrameInset()
        assertEquals("at rest the sheet floats 8dp in from each side", 8f, atRest / d, 0.5f)
        // drag to the large detent and let it settle
        rule.onNodeWithTag("sheet").performTouchInput { down(Offset(center.x, 30f)); moveBy(Offset(0f, -40f)); moveBy(Offset(0f, -(SheetDetents.WHERE - SheetDetents.LARGE) * root.height)); up() }
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals("at the large detent the sheet is edge to edge", 0f, sheetFrameInset() / d, 0.5f)
    }

    /** The sheet's frame's left inset, at mid-height: the first column that is not the screen's edge pixel (scrim or nothing). */
    private fun sheetFrameInset(): Float {
        val px = rule.onRoot().captureToImage().toPixelMap()
        val b = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot
        val y = (b.top + b.height / 2).roundToInt().coerceAtMost(px.height - 1)
        val edge = px[0, y]
        var x = 0
        while (x < px.width / 2 && px[x, y] == edge) x++
        // one colour to the middle: the edge pixel IS the sheet's ground (a row between dot rows), so no inset
        return if (x >= px.width / 2 && edge == px[px.width / 2, y]) 0f else x.toFloat()
    }

    /** Each dot row's offset from the sheet's top, folded into one spacing: the median. */
    private fun phase(l: Look, sp: Float): Float =
        l.dotRows.map { ((it - l.sheetTop) % sp + sp) % sp }.sorted()[l.dotRows.size / 2]

    private fun look(sp: Float): Look {
        val bounds = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot
        val px = rule.onRoot().captureToImage().toPixelMap()
        val d = rule.density.density
        // the sheet's frame: 8dp in from each side; leave the corners, the grabber and the bottom edge out
        val x0 = (bounds.left + 8 * d + 48 * d).roundToInt(); val x1 = (bounds.right - 8 * d - 48 * d).roundToInt()
        val y0 = (bounds.top + 20 * d).roundToInt(); val y1 = (minOf(bounds.bottom, px.height.toFloat()) - 48 * d).roundToInt()
        // the ground: the commonest colour in the region
        val counts = HashMap<Int, Int>()
        for (y in y0 until y1 step 3) for (x in x0 until x1 step 3) { val c = px[x, y].argb(); counts[c] = (counts[c] ?: 0) + 1 }
        val ground = Color(counts.maxBy { it.value }.key)
        var red = 0
        val inked = BooleanArray(y1 - y0) { i ->
            val y = y0 + i
            var n = 0
            for (x in x0 until x1) {
                val c = px[x, y]
                if (c.red - c.green > 0.25f && c.red - c.blue > 0.25f) red++
                if (abs(c.red - ground.red) + abs(c.green - ground.green) + abs(c.blue - ground.blue) > 0.03f) n++
            }
            n >= 3
        }
        // the centre of each run of inked rows
        val rows = mutableListOf<Float>()
        var i = 0
        while (i < inked.size) {
            if (!inked[i]) { i++; continue }
            val s = i; while (i < inked.size && inked[i]) i++
            if (i < inked.size && s > 0) rows += y0 + (s + i - 1) / 2f + 0.5f   // whole runs only
        }
        assertTrue("dot rows are spaced by the pattern: $rows (sp $sp)", rows.zipWithNext().all { (p, q) -> abs(q - p - sp) < 2f })
        return Look(bounds.top, rows, red)
    }

    private fun Color.argb(): Int = (alpha * 255).roundToInt() shl 24 or ((red * 255).roundToInt() shl 16) or ((green * 255).roundToInt() shl 8) or (blue * 255).roundToInt()
}
