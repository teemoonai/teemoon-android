// protects: the composer's web chip says on or off at a glance, in every theme (the maintainer's Pixel, 2026-12-27: mochi dark, a tap
// changed nothing to see: on and off had one ink, and in the dark one plate). Read from the pixels of the real message box.
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class WebChipOnOffTest {
    @get:Rule val rule = createComposeRule()

    private data class Look(val theme: ThemeSpec, val dark: Boolean, val word: Boolean) {
        override fun toString() = "${theme.id.stored} ${if (dark) "dark" else "light"} ${if (word) "with the word" else "glyph only"}"
    }
    private val looks = Themes.all.flatMap { t -> listOf(true, false).flatMap { d -> listOf(true, false).map { Look(t, d, it) } } }

    private var look by mutableStateOf(looks.first())
    private var state by mutableStateOf(WebSearchChipState.OFF)

    /** The message box with a tap that does what the app's does with a key saved: it flips the setting the chip reads. */
    private fun show() = rule.setContent { val l = look
        TeemoonTheme(theme = l.theme, dark = l.dark) {
            Box(Modifier.width(411.dp).background(TeemoonColors.background)) {
                Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                    // the word goes for a level on the model's chip, as in the report
                    whereChip = { io -> WhereChip("glm-5.1", "near.ai", WhereLocality.CLOUD, onClick = {}, iconOnly = io, level = "none".takeIf { !l.word }, modifier = Modifier.testTag("test.whereChip")) },
                    webChip = { io -> WebSearchChip(state, iconOnly = io, onClick = {
                        state = webSearchChipState(hasProvider = true, hasKey = true, groundingEnabled = state != WebSearchChipState.ON) }) },
                    whereStatus = !l.word)
            }
        }
    }

    private data class Drawn(val plate: Color, val ink: Color)
    /** The plate: the chip's commonest colour. The ink: the drawn colour furthest from it, inside the hairline's edge. */
    private fun drawn(): Drawn {
        val px = rule.onNodeWithTag("chat.webSearchChip", useUnmergedTree = true).captureToImage().toPixelMap()
        val edge = px.height / 5
        val inside = (edge until px.width - edge).flatMap { x -> (edge until px.height - edge).map { y -> px[x, y] } }
        val plate = inside.groupingBy { it }.eachCount().maxBy { it.value }.key
        return Drawn(plate, inside.maxBy { contrastRatio(it, plate) })
    }
    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
    private fun set(s: WebSearchChipState) { state = s; rule.waitForIdle() }

    /**
     * iOS's own inks, on over off: 2.86:1 in every dark theme (white over its secondary label), 3.05 in teemoon light, 2.07 to 2.31 in the
     * other light themes (their ink over their ink2). [INK] is that range's floor. The plates differ too, but 1.09 to 1.29 is under what
     * tells two states apart alone, there as here, so the ink carries it and [PLATE] only holds that the plate still moves.
     */
    @Test fun onAndOffDifferInInkAndPlateInEveryTheme() {
        show()
        val measured = looks.map { l ->
            look = l
            set(WebSearchChipState.OFF); val off = drawn()
            set(WebSearchChipState.UNCONFIGURED); assertEquals("$l: unconfigured is not off's look", off, drawn())
            set(WebSearchChipState.ON); val on = drawn()
            Triple(l, contrastRatio(on.ink, off.ink), contrastRatio(on.plate, off.plate)).also {
                println("web chip $l: ink %.2f plate %.2f, off reads %.2f, on reads %.2f".format(it.second, it.third, contrastRatio(off.ink, off.plate), contrastRatio(on.ink, on.plate)))
                assertTrue("$l: the off chip's word is under 4.5:1", contrastRatio(off.ink, off.plate) >= 4.5)
            }
        }
        assertEquals("on and off look alike", emptyList<String>(),
            measured.filter { it.second < INK || it.third < PLATE }.map { "${it.first}: ink %.2f plate %.2f".format(it.second, it.third) })
    }

    @Test fun aTapTogglesAndNothingInTheRowMoves() {
        show()
        val tags = listOf("chat.composerPanel", "chat.attach", "test.whereChip", "chat.webSearchChip", "chat.send")
        for (l in looks) {
            look = l; set(WebSearchChipState.OFF)
            val before = tags.map(::bounds)
            rule.onNodeWithTag("chat.webSearchChip").performClick(); rule.waitForIdle()
            assertEquals("$l: the tap did not turn it on", WebSearchChipState.ON, state)
            assertEquals("$l: the row moved", before, tags.map(::bounds))
            rule.onNodeWithTag("chat.webSearchChip").performClick(); rule.waitForIdle()
            assertEquals("$l: the second tap did not turn it off", WebSearchChipState.OFF, state)
        }
    }

    /** iOS's label and value: "web search", then "on" or "off", with the word or without. */
    @Test fun talkBackSaysWebSearchAndItsState() {
        show()
        for (word in listOf(true, false)) for (s in WebSearchChipState.entries) {
            look = Look(Themes.TEEMOON, dark = true, word = word); set(s)
            val c = rule.onNodeWithTag("chat.webSearchChip").fetchSemanticsNode().config
            assertEquals(listOf("web search"), c[SemanticsProperties.ContentDescription])
            assertEquals(if (s == WebSearchChipState.ON) "on" else "off", c[SemanticsProperties.StateDescription])
        }
        set(WebSearchChipState.DISABLED); rule.onNodeWithTag("chat.webSearchChip").assertIsNotEnabled()
    }

    private companion object { const val INK = 2.0; const val PLATE = 1.05 }
}
