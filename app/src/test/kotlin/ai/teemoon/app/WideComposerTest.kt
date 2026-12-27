// protects: the message box in the open layout (the maintainer, 2026-12-27: "where is the search button", and the field was far too small beside the
// list). It is always the phone's card, at the chat's width, with "+", the model's whole name, the web button and the send. A slide keeps the focus, the text and
// the cursor, with its line in view; a long message grows upward to its cap and leaves the chat its room.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-mdpi", application = android.app.Application::class)
class WideComposerTest {
    @get:Rule val rule = createComposeRule()

    private var height by mutableStateOf(669)
    private var scale by mutableStateOf(1f)
    private var panel by mutableStateOf(false)
    private var search by mutableStateOf(WebSearchChipState.OFF)
    private val fold = SidebarFold()

    private fun show() {
        val vm = ChatViewModel(provider = { Provider.fireworks }).apply {
            restore((0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t", "user", "question $i", 1_000L + i * 2),
                MessageEntity("a$i", "t", "assistant", (if (i == 11) "The last reply. " else "") + "a sentence that fills the line ".repeat(8), 1_001L + i * 2)) })
        }
        rule.setContent { TeemoonTheme(dark = true) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            Box(Modifier.requiredSize(951.dp, height.dp)) {
                DuoChatFrame(true, remember { fold }, DuoLayout.split(951f, null), forceFold = panel, inspector = if (panel) ({ Box(Modifier.fillMaxSize()) }) else null,
                    list = { Box(Modifier.fillMaxSize()) }, chat = {
                        ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = search, onWebSearchChip = {
                                search = if (search == WebSearchChipState.ON) WebSearchChipState.OFF else WebSearchChipState.ON },
                            whereModel = "deepseek v4.1 flash 1214", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    })
            }
        } } }
        rule.waitForIdle()
    }
    private fun boxes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
    private fun box(tag: String): Rect = boxes(tag).single()
    private fun lastReply(): Rect = rule.onAllNodes(hasText("The last reply.", substring = true), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    private fun field() = rule.onNodeWithTag("chat.composer").fetchSemanticsNode().config
    private fun step(frames: Int, each: () -> Unit = {}) = repeat(frames) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); each() }

    @Test fun itIsThePhonesCardWhateverIsBesideIt() {
        show()
        for ((what, folded, inspector) in listOf(Triple("the list", false, false), Triple("neither", true, false), Triple("the panel", false, true))) {
            rule.runOnUiThread { if (fold.folded != folded) fold.toggle(); panel = inspector }; rule.waitForIdle()
            val card = box("chat.panel"); val plus = box("chat.attach"); val where = box("chat.whereChip"); val web = box("chat.webSearchChip"); val send = box("chat.send")
            assertEquals("$what: the card's width", if (what == "the list") 528f else if (what == "neither") 903f else 513f, card.width, 1f)
            assertEquals("$what: + 8 in", 8f, plus.left - card.left, 0.5f); assertEquals("$what: the model beside it", 8f, where.left - plus.right, 0.5f)
            assertEquals("$what: the web button beside the model", 8f, web.left - where.right, 0.5f); assertTrue("$what: with its word", web.width > 50f)
            assertEquals("$what: the send 8 in", 8f, card.right - send.right, 0.5f); assertTrue("$what: the text over the buttons", box("chat.composer").bottom <= where.top)
            // the button is the phone's: a tap turns it on, and it says so
            for (want in listOf("on", "off")) { rule.onNodeWithTag("chat.webSearchChip").performClick(); rule.waitForIdle()
                assertEquals("$what", want, rule.onNodeWithTag("chat.webSearchChip").fetchSemanticsNode().config[SemanticsProperties.StateDescription]) }
        }
    }

    /** The cursor's line against what the card shows of the text: null when it is whole in view. */
    private fun cursorHidden(): String? {
        val node = rule.onAllNodes(hasTestTag("chat.composer"), useUnmergedTree = true).fetchSemanticsNodes().single()
        val laid = ArrayList<androidx.compose.ui.text.TextLayoutResult>().also { node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(it) }.first()
        val at = laid.getCursorRect(node.config[SemanticsProperties.TextSelectionRange].end); val top = node.positionInRoot.y + at.top; val foot = node.positionInRoot.y + at.bottom
        val card = box("chat.panel").top; val row = box("chat.whereChip").top - ComposerSpacing.TEXT_TO_ROW.value
        return "the cursor's line $top..$foot, the card shows $card..$row".takeIf { top < card - 0.5f || foot > row + 0.5f }
    }

    /** Typing while the list slides away and back, and the panel after it. */
    @Test fun theFocusTheTextAndTheCursorSurviveTheSlide() {
        show()
        rule.onNodeWithTag("chat.composer").performClick()
        var text = "a long message that is wrapped differently at every width it has, and so has more lines beside the list. ".repeat(6); var at = text.length
        rule.onNodeWithTag("chat.composer").performTextInput(text)
        rule.waitForIdle(); rule.mainClock.autoAdvance = false
        fun step(frames: Int, each: (Int) -> Unit = {}) = repeat(frames) { n ->
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); each(n) }
        step(60)
        for ((what, change) in listOf<Pair<String, () -> Unit>>("the list going" to { fold.toggle() }, "the list coming" to { fold.toggle() }, "the panel coming" to { panel = true }, "the panel going" to { panel = false })) {
            rule.runOnUiThread(change)
            step(70) { n ->
                if (n % 10 == 5) { rule.onNodeWithTag("chat.composer").performTextInput("x"); text += "x"; at++ }
                assertEquals("$what, frame $n: the focus", true, field()[SemanticsProperties.Focused])
            }
            step(30)
            assertEquals("$what: the text", text, field()[SemanticsProperties.EditableText].text)
            assertEquals("$what: the cursor", TextRange(at), field()[SemanticsProperties.TextSelectionRange])
            assertEquals("$what", null, cursorHidden())
            assertTrue("$what: the chat's end is under the box", lastReply().bottom <= box("chat.panel").top + 0.5f)
        }
    }

    private fun type(lines: Int) { rule.onNodeWithTag("chat.composer").performTextClearance(); rule.onNodeWithTag("chat.composer").performTextInput((1..lines).joinToString("\n") { "line $it" }); rule.waitForIdle()
        assertEquals("$lines lines", null, cursorHidden()) }

    /** It grows upward a line at a time to 6 lines (4 at large text), the buttons still, the chat's end with it, and shrinks back. */
    @Test fun aLongMessageGrowsUpwardToItsCap() {
        show()
        for (folded in listOf(false, true)) for ((s, cap) in listOf(1f to 6, 2f to 4)) {
            rule.runOnUiThread { if (fold.folded != folded) fold.toggle(); scale = s }; rule.waitForIdle()
            type(1)
            val at = "list ${if (folded) "hidden" else "shown"}, x$s"
            val buttons = listOf("chat.attach", "chat.whereChip", "chat.webSearchChip", "chat.send").associateWith(::box)
            val one = box("chat.panel"); val heights = ArrayList<Float>()
            for (n in 1..cap + 3) {
                type(n)
                buttons.forEach { (tag, was) -> assertEquals("$at, $n lines: $tag moved", was, box(tag)) }
                val p = box("chat.panel"); assertEquals("$at, $n lines: the foot moved", one.bottom, p.bottom, 0.5f); heights += p.height
                assertTrue("$at, $n lines: the chat's end is under the box", lastReply().bottom <= p.top + 0.5f)
            }
            val steps = heights.zipWithNext { a, b -> b - a }
            assertTrue("$at: a line at a time to $cap: $heights", steps.take(cap - 1).all { it > 12f } && steps.drop(cap).all { abs(it) < 0.5f })
            type(1); assertEquals("$at: it shrinks back", one.height, box("chat.panel").height, 0.5f)
        }
    }

    /** The keyboard up: the message stops growing with 120 dp of chat still showing, but keeps three lines; the cursor's line stays in view as the room changes. */
    @Test fun theChatKeepsItsRoomAboveALongMessage() {
        show()
        for (folded in listOf(false, true)) for (tall in listOf(669, 420, 380, 300)) {
            rule.runOnUiThread { if (fold.folded != folded) fold.toggle(); height = 669 }; rule.waitForIdle()
            type(9)
            rule.runOnUiThread { height = tall }; rule.waitForIdle()
            val at = "list ${if (folded) "hidden" else "shown"}, $tall dp"
            val chat = box("chat.panel").top - box("chat.titleBar").bottom; val line = 24f
            val lines = (box("chat.whereChip").top - 17f - box("chat.panel").top) / line
            assertTrue("$at: $chat dp of chat over a message of $lines lines", chat >= 119.5f || lines < 4.2f)
            assertTrue("$at: $lines lines", lines in 3f..7.2f)
            assertEquals(at, null, cursorHidden())
        }
    }
}
