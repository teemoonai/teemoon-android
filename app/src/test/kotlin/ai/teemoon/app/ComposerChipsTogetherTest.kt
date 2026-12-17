// Backlog #47 (the maintainer 2026-12-12, seen on iOS): with a short model name ("grok 4.7") the composer's bottom row spread
// out — the where chip floated mid-row and "web" sat far right by send; with a long one (glm-5.3-flash) they sat
// together. Wanted on both apps: "+", the where chip and the web chip sit left, side by side at the row's fixed gap
// (ComposerSpacing.ROW_GAP) whatever the label's length; send stays at the right edge; a long name still truncates.
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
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
class ComposerChipsTogetherTest {
    @get:Rule val rule = createComposeRule()

    private data class Label(val model: String, val place: String, val locality: WhereLocality)
    private data class Case(val label: Label, val width: Int, val dark: Boolean)

    /** The short and long cloud names from the report, the on-device label and a home (local) one. */
    private val labels = listOf(
        Label("grok 4.7", "openrouter", WhereLocality.CLOUD),
        Label("glm-5.3-flash", "openrouter", WhereLocality.CLOUD),
        Label("gemma 4 e2b", "on this device", WhereLocality.PHONE),
        Label("llama3.2", "home", WhereLocality.HOME),
    )
    private val long = Label("deepseek-v4.1-flash-1017-instruct-preview", "fireworks", WhereLocality.CLOUD)

    private var case by mutableStateOf(Case(labels.first(), 411, true))

    private fun show() = rule.setContent { val c = case
        TeemoonTheme(dark = c.dark) {
            Box(Modifier.width(c.width.dp)) {
                Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                    whereChip = { io -> WhereChip(c.label.model, c.label.place, c.label.locality, onClick = {}, iconOnly = io, modifier = Modifier.testTag("test.whereChip")) },
                    webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
            }
        }
    }

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
    private fun near(a: Float, b: Dp) = kotlin.math.abs(a - b.value) <= 0.5f

    @Test fun plusWhereAndWebSitTogetherAtTheRowGapWhateverTheLabel() {
        show()
        val cases = labels.flatMap { l -> listOf(360, 411).flatMap { w -> listOf(true, false).map { Case(l, w, it) } } }
        val wrong = cases.mapNotNull { c ->
            case = c; rule.waitForIdle()
            val tag = "\"${c.label.model}\" ${c.width}dp ${if (c.dark) "dark" else "light"}"
            val panel = bounds("chat.composerPanel"); val plus = bounds("chat.attach"); val where = bounds("test.whereChip")
            val web = bounds("chat.webSearchChip"); val send = bounds("chat.send")
            val plusToWhere = where.left - plus.right; val whereToWeb = web.left - where.right
            when {
                !near(plus.left - panel.left, ComposerSpacing.ROW_EDGE) -> "$tag: \"+\" ${plus.left - panel.left}dp from the left edge"
                !near(plusToWhere, ComposerSpacing.ROW_GAP) -> "$tag: \"+\" → where chip ${plusToWhere}dp"
                !near(whereToWeb, ComposerSpacing.ROW_GAP) -> "$tag: where chip → web ${whereToWeb}dp"
                !near(panel.right - send.right, ComposerSpacing.ROW_EDGE) -> "$tag: send ${panel.right - send.right}dp from the right edge"
                else -> null
            }
        }
        assertEquals("the bottom row's chips spread or send left the edge", emptyList<String>(), wrong)
    }

    @Test fun aLongNameStillTruncatesAndKeepsWebAndSendInTheRow() {
        show()
        val wrong = listOf(360, 411).flatMap { w -> listOf(true, false).map { Case(long, w, it) } }.mapNotNull { c ->
            case = c; rule.waitForIdle()
            val tag = "${c.width}dp ${if (c.dark) "dark" else "light"}"
            val panel = bounds("chat.composerPanel"); val plus = bounds("chat.attach"); val where = bounds("test.whereChip")
            val web = bounds("chat.webSearchChip"); val send = bounds("chat.send")
            when {
                !near(where.left - plus.right, ComposerSpacing.ROW_GAP) -> "$tag: \"+\" → where chip ${where.left - plus.right}dp"
                !near(web.left - where.right, ComposerSpacing.ROW_GAP) -> "$tag: where chip → web ${web.left - where.right}dp"
                // web stays in the row, at least the gap short of send (light can leave a few dp of slack before send:
                // its place is whole or dropped, ChipPlaceWholeTest, so the chip need not fill the room it was given)
                send.left - web.right < ComposerSpacing.ROW_GAP.value - 0.5f -> "$tag: web → send ${send.left - web.right}dp"
                !near(panel.right - send.right, ComposerSpacing.ROW_EDGE) -> "$tag: send ${panel.right - send.right}dp from the right edge"
                else -> null
            }
        }
        assertEquals("a long name pushed web or send out of place", emptyList<String>(), wrong)
        // and the name itself was cut (it cannot fit whole at these widths)
        case = Case(long, 360, true); rule.waitForIdle()
        val model = bounds("chip.model"); val where = bounds("test.whereChip")
        assertTrue("the long name drew past its chip", model.right <= where.right)
    }
}
