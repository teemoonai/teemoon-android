// protects: the open layout's chat uses the room it has (2026-12-27): the transcript and the message box on one pair of edges, both
// wider when the list goes, sliding with it; the model's name whole beside the list, and still while someone types.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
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
@Config(qualifiers = "w1376dp-h1032dp-mdpi", application = android.app.Application::class)
class WideColumnTest {
    @get:Rule val rule = createComposeRule()

    private var window by mutableStateOf(951 to 669)
    private var model by mutableStateOf("deepseek v4.1 flash 1214")
    private var level by mutableStateOf<String?>(null)
    private var look by mutableStateOf(Themes.TEEMOON to true)
    private val fold = SidebarFold()

    private fun show() {
        val vm = ChatViewModel(provider = { Provider.fireworks }).apply {
            restore((0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t", "user", "question $i, long enough that it takes more than the one line it would have if it were short, " +
                "so the bubble is as wide as it may be in a narrow column and in a wide one", 1_000L + i * 2),
                MessageEntity("a$i", "t", "assistant", (if (i == 11) "The last reply. " else "") + "a sentence that fills the line ".repeat(12), 1_001L + i * 2)) })
        }
        rule.setContent { TeemoonTheme(theme = look.first, dark = look.second) { val (w, h) = window
            Box(Modifier.requiredSize(w.dp, h.dp)) {
                DuoChatFrame(DuoLayout.expanded(w.toFloat(), h.toFloat()), remember { fold }, DuoLayout.split(w.toFloat(), null), forceFold = false, inspector = null,
                    list = { Box(Modifier.fillMaxSize()) }, chat = {
                        ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF, whereModel = model,
                            wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, whereLevel = level, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    })
            }
        } }
        rule.waitForIdle()
    }
    private data class Span(val left: Float, val right: Float) { val width get() = right - left }
    private fun span(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot().let { Span(it.left.value, it.right.value) }
    private fun lastReply() = rule.onNodeWithText("The last reply.", substring = true, useUnmergedTree = true).getBoundsInRoot()
    private fun fold(to: Boolean) { if (fold.folded != to) rule.runOnUiThread { fold.toggle() }; rule.waitForIdle() }

    /** The column in each window, the list shown and hidden; a window with one pane keeps the phone's card at its full width. */
    @Test fun theColumnFillsItsPaneAndHidingTheListWidensIt() {
        show()
        for ((w, h, columns) in listOf(Triple(951, 669, 528f to 903f), Triple(1376, 1032, 850.85f to 1100f))) {
            window = w to h
            for ((folded, column) in listOf(false to columns.first, true to columns.second)) {
                fold(folded)
                val row = span("chat.panel")
                assertEquals("$w, list ${if (folded) "hidden" else "shown"}: the message box", column, row.width, 1f)
                val pane = if (folded) 0f else 375f
                assertEquals("$w: centred in its pane", pane + (w - pane - column) / 2, row.left, 1f)
                val text = lastReply()
                assertEquals("$w: the transcript starts on the message box's edge", row.left, text.left.value, 1f)
                assertTrue("$w: the transcript uses the column (${text.right} of ${row.right})", text.right.value > row.right - 60f && text.right.value <= row.right + 1f)
            }
        }
        for ((w, h) in listOf(575 to 900, 720 to 900, 956 to 440, 440 to 956, 669 to 951)) {
            window = w to h; rule.waitForIdle()
            assertEquals("$w x $h: one pane", 0, rule.onAllNodesWithTag("duo.list", useUnmergedTree = true).fetchSemanticsNodes().size)
            assertEquals("$w x $h: the card spans the window", w - 32f, span("chat.panel").width, 1f)
        }
    }

    /**
     * Frame by frame, the list going and coming back: the message box moves one way only, in step with the list; the reply takes its new line breaks
     * once and its place with them, and its foot never moves (the maintainer, 2026-12-27: no line crossing another, no wrapping step by step).
     */
    @Test fun theBoxSlidesWithTheListAndTheTextBreaksItsLinesOnce() {
        show()
        for ((w, h) in listOf(951 to 669, 1300 to 900, 1376 to 1032)) for (to in listOf(true, false)) {
            rule.mainClock.autoAdvance = true; window = w to h; rule.waitForIdle(); rule.mainClock.autoAdvance = false
            val foot = lastReply().bottom.value; val was = lastReply().let { it.left.value to it.right.value }
            val boxes = ArrayList<Span>(); val feet = ArrayList<Float>(); val texts = arrayListOf(was); val gaps = ArrayList<Float>()
            rule.runOnUiThread { fold.toggle() }
            repeat(60) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame()
                boxes += span("chat.panel"); lastReply().let { feet += it.bottom.value; texts += it.left.value to it.right.value }
                rule.onAllNodesWithTag("duo.list", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { l -> gaps += boxes.last().left - maxOf(0f, minOf(375f, l.positionInRoot.x + l.size.width)) } }
            val where = "$w dp, list ${if (to) "going" else "coming"}"; val widths = boxes.map { it.width }
            println("$where: box ${widths.map { it.toInt() }.distinct()} text ${texts.distinct()} from the list's edge ${gaps.map { it.toInt() }}")
            assertTrue("$where: the box turned back: $widths", widths.zipWithNext().all { (a, b) -> if (to) b >= a - 1f else b <= a + 1f })
            assertTrue("$where: it jumped instead of sliding: ${widths.distinct()}", widths.map { it.toInt() }.distinct().size >= 5)
            assertTrue("$where: the box's right edge moved back and forth", boxes.map { it.right }.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) <= 30f })
            assertEquals("$where: the text's places", 2, texts.distinct().size)
            assertTrue("$where: the last reply moved by ${feet.map { it - foot }}", feet.all { kotlin.math.abs(it - foot) <= 1f })
        }
    }

    private fun name(): TextLayoutResult = ArrayList<TextLayoutResult>().also {
        rule.onNodeWithTag("chip.model", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.first()

    /** Beside the list on the unfolded phone and with it hidden, in every theme's face: the whole name, the web button with its word. */
    @Test fun theModelsNameIsWhole() {
        show()
        for (folded in listOf(false, true)) { fold(folded)
            for (t in Themes.all) for (dark in listOf(true, false)) for (l in listOf(null, "none")) {
                look = t to dark; level = l; rule.waitForIdle()
                assertEquals("${t.id.stored} ${if (dark) "dark" else "light"}, list ${if (folded) "hidden" else "shown"}, level $l", model, name().layoutInput.text.text)
            }
        }
        fold(false); level = "none"; model = "deepseek v4.1 flash 1214 abliterated instruct preview"; rule.waitForIdle()
        val cut = name().layoutInput.text.text
        assertTrue("a longer name is cut in the middle: $cut", cut.startsWith("deepseek") && "…" in cut && cut.endsWith("preview"))
        assertEquals("the level goes before the name does", 0, rule.onAllNodesWithTag("chip.level", useUnmergedTree = true).fetchSemanticsNodes().count { it.layoutInfo.isPlaced })
    }

    @Test fun typingNeverMovesTheChip() {
        show()
        val before = span("chat.whereChip")
        for (t in listOf("h", "ello, a question that is longer than the field is wide and so takes a second line and a third one, too")) {
            rule.onNodeWithTag("chat.composer").performTextInput(t); rule.waitForIdle()
            assertEquals(before, span("chat.whereChip"))
        }
    }
}
