// protects: the activity chip's words stay inside the chip, in every state, at the narrowest supported width (320 dp)
// and at the largest text (font scale 2.0). Reported for 1.2.2: "waiting for near.ai" ran past the chip's edge (seen on
// iPhone). On Android a label wider than the row wrapped to a second line inside a capsule (CircleShape: a radius of
// half the chip's height), and the round ends cut the first and last words — "preparing the model for images… this
// happens once" at 1.0, and the provider wait with its counter at 2.0.
//
// The check is drawn, not modelled: the chip sits on a magenta ground, and each corner of each line of its text (1 dp
// in) must land on the chip's fill or ink, never on the ground. Shape-agnostic, so it holds whatever the chip's outline.
//
// Robolectric with native graphics (the motion package: its own JVM, never beside Paparazzi). In the unit JVM this class
// sorted first and every Paparazzi test after it failed with "Failed to init Bridge" (found integrating 1.2.2, 2026-12-17).
package ai.teemoon.app.motion

import ai.teemoon.app.*

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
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
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp-xxhdpi", application = android.app.Application::class)
class ActivityChipFitTest {
    @get:Rule val rule = createComposeRule()

    private data class Case(val name: String, val state: ActivityState, val elapsed: Double?)

    // every state the chip draws, with the longest words each can carry: a three-digit clock, a long provider name
    // (a custom place's name is the user's), both load lines
    private val cases = listOf(
        Case("thinking", ActivityState.Thinking, 125.0),
        Case("thinkingHarder", ActivityState.ThinkingHarder, 125.0),
        Case("searching", ActivityState.Searching, null),
        Case("sources", ActivityState.SourcesFound(12), null),
        Case("waitingNearAi", ActivityState.WaitingForProvider("near.ai"), 125.0),
        Case("waitingLongName", ActivityState.WaitingForProvider("the home server in the hallway cupboard"), 125.0),
        Case("loading", ActivityState.LoadingModel(EngineLoadLine.LOADING), null),
        Case("preparingForImages", ActivityState.LoadingModel(EngineLoadLine.PREPARING_FOR_IMAGES), null),
        Case("waitingForVerification", ActivityState.WaitingForVerification, null),
    )

    private val ground = Color(0xFFFF00FF)

    @Test fun everyChipStateKeepsItsWordsInsideTheChipAt320dpAtDefaultAndLargestText() {
        var case by mutableStateOf(cases.first())
        var fontScale by mutableStateOf(1f)
        // the breath (an infinite alpha animation) holds at its start, full alpha, while the test owns the clock
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                TeemoonTheme(dark = true) {
                    // the dark transcript's 16 dp margins: the row the chip lives in on a 320 dp screen
                    Column(Modifier.fillMaxSize().background(ground).padding(horizontal = 16.dp).testTag("fit.row")) {
                        ActivityChip(case.state, case.elapsed, Modifier)
                    }
                }
            }
        }
        val out = File("build/reports/chip-fit").apply { mkdirs() }
        val failures = cases.flatMap { c -> listOf(1f, 2f).mapNotNull { s ->
            case = c; fontScale = s
            rule.mainClock.advanceTimeByFrame(); rule.waitForIdle()
            val label = "${c.name} x$s"
            val chip = rule.onNodeWithTag("chat.activityChip", useUnmergedTree = true)
            val chipBounds = chip.fetchSemanticsNode().boundsInRoot
            val rowBounds = rule.onNodeWithTag("fit.row", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val text = rule.onNode(hasAnyAncestor(hasTestTag("chat.activityChip")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            val textNode = text.fetchSemanticsNode()
            // the words are the state's, whatever is drawn
            assertEquals(label, activityLabel(c.state, c.elapsed), textNode.config[SemanticsProperties.Text].joinToString("") { it.text })
            val layouts = mutableListOf<TextLayoutResult>()
            check(textNode.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)) { "no text layout" }
            val layout = layouts.single()
            val image = rule.onNodeWithTag("fit.row", useUnmergedTree = true).captureToImage()
            save(image, ((chipBounds.bottom - rowBounds.top) + 8 * rule.density.density).toInt(), File(out, "${c.name}_${s}x.png"))
            val px = image.toPixelMap()
            val inset = rule.density.density // 1 dp
            val origin = textNode.positionInRoot - rowBounds.topLeft
            fun onGround(p: Offset): Boolean {
                val x = p.x.toInt().coerceIn(0, px.width - 1); val y = p.y.toInt().coerceIn(0, px.height - 1)
                val c0 = px[x, y]
                return abs(c0.red - ground.red) < 0.08f && abs(c0.green - ground.green) < 0.08f && abs(c0.blue - ground.blue) < 0.08f
            }
            val cut = (0 until layout.lineCount).flatMap { i ->
                val l = origin.x + layout.getLineLeft(i) + inset; val r = origin.x + layout.getLineRight(i) - inset
                val t = origin.y + layout.getLineTop(i) + inset; val b = origin.y + layout.getLineBottom(i) - inset
                listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b)).filter(::onGround).map { "line $i corner (${it.x.toInt()}, ${it.y.toInt()})" }
            }
            val outOfRow = chipBounds.right > rowBounds.right + 0.5f
            when {
                outOfRow -> "$label: the chip ends ${(chipBounds.right - rowBounds.right) / inset} dp past the row"
                cut.isNotEmpty() -> "$label (${layout.lineCount} lines): text outside the chip at ${cut.joinToString()}"
                else -> null
            }
        } }
        assertTrue("the chip's words run past its edge:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** The row's top, down to just under the chip: the before/after pictures in build/reports/chip-fit. */
    private fun save(image: ImageBitmap, heightPx: Int, file: File) = file.outputStream().use {
        val b = image.asAndroidBitmap()
        android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, heightPx.coerceIn(1, b.height)).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }
}
