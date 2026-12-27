// Turning an unfolded phone whose landscape is large enough for the two panes (RotationJourneysTest#rotatingWithTheKeyboardUpHoldsTheKeyboardAndThePlace,
// the emulator run of 2026-12-22): the real DuoChatFrame around the real chat. The chat goes into the split's place and its
// composer stays the same card, one field for both. The JVM has no rotation and no keyboard: the chat is hosted in a box of the window's size, as in
// RotationKeepsTheEndTest, the keyboard is ScriptedKeyboard's inset, and what the field asks of it is recorded.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.DuoChatFrame
import ai.teemoon.app.DuoLayout
import ai.teemoon.app.SidebarFold
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** protects: the keyboard, the draft, the cursor and the scroll place survive turning the phone, both ways (that run: the keyboard went down, 4 of 4). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class TurnKeepsTheComposerTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var landscape by mutableStateOf(false)
    /** What the field asked of the keyboard. */
    private val asked = ArrayList<String>()
    private val imm get() = org.robolectric.Shadows.shadowOf(rule.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
    private val controller = object : SoftwareKeyboardController {
        override fun show() { asked += "show" }
        override fun hide() { asked += "hide" }
    }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }
    private fun show() {
        rule.mainClock.autoAdvance = false
        imm.setSoftInputVisibilityHandler { asked += if (it) "show" else "hide" }
        rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
            val now = 1_756_900_000_000L
            restore((0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
                MessageEntity("a$i", "t1", "assistant", if (i == 11) LAST else REPLY, now + i * 2_000 + 1_000)) })
        }
        rule.setContent {
            val wide = if (landscape) 951 else 669
            CompositionLocalProvider(LocalSoftwareKeyboardController provides controller) {
                Box(Modifier.requiredSize(wide.dp, if (landscape) 669.dp else 951.dp)) { TeemoonTheme {
                    DuoChatFrame(DuoLayout.expanded(wide.toFloat(), if (landscape) 669f else 951f), remember { SidebarFold() }, DuoLayout.split(wide.toFloat(), null), forceFold = false, inspector = null, list = { Box(Modifier.fillMaxSize()) }, chat = {
                        ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                            whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    })
                } }
            }
        }
        step(3_300)   // past the open's landing window: the chat rests at its end
    }
    private fun keyboard(dp: Float) { ScriptedKeyboard(rule.activity, heightDp = dp).apply { show(atMs = -1_000); apply(0) }; step(600) }
    private fun field() = rule.onNodeWithTag("chat.composer").fetchSemanticsNode().config
    private fun assertInUse(where: String) {
        assertEquals("$where: the field lost its focus", true, field()[SemanticsProperties.Focused])
        assertEquals("$where: the draft", "half a thought", field()[SemanticsProperties.EditableText].text)
        assertEquals("$where: the cursor", TextRange(4), field()[SemanticsProperties.TextSelectionRange])
    }
    private fun useTheField() {
        rule.onNodeWithTag("chat.composer").performClick(); step(100)
        rule.onNodeWithTag("chat.composer").performTextInput("half a thought"); step(100)
        rule.onNodeWithTag("chat.composer").performTextInputSelection(TextRange(4)); step(100)
        assertInUse("precondition")
    }
    /** The turn, as the window takes it: its size flips in one frame, the keyboard at the new height after it. */
    private fun turn(to: Boolean, keyboardDp: Float) {
        asked.clear(); rule.runOnUiThread { landscape = to }; step(32)
        step(48)   // out of the split takes a frame more than into it
        assertEquals("precondition: the two panes in landscape only", if (to) 1 else 0, rule.onAllNodesWithTag("duo.list", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertInUse("a few frames after the turn")
        keyboard(keyboardDp)
    }

    @Test fun theKeyboardTheDraftAndTheCursorSurviveTheTurnBothWaysAtTheEnd() {
        show(); useTheField(); keyboard(300f)
        fun last() = rule.onAllNodesWithText("That is the end of this chat", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.bottom }
        val before = last()!!
        repeat(2) { n ->
            turn(true, 200f); assertInUse("landscape ${n + 1}"); assertTrue("landscape: the keyboard was put down: $asked", "hide" !in asked)
            turn(false, 300f); assertInUse("back ${n + 1}"); assertTrue("back: the keyboard was put down: $asked", "hide" !in asked)
            assertEquals("the last line moved", before, last()!!, 2 * rule.density.density)
        }
    }

    /** A reader scrolled up, typing: the question they read is still there after the turn, both ways. */
    @Test fun aReaderScrolledUpKeepsTheirPlace() {
        show()
        rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performScrollToIndex(4); step(600)
        useTheField(); keyboard(300f)
        fun top() = rule.onAllNodesWithText("question 3", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        val before = top()!!
        turn(true, 100f); assertTrue("landscape: the question read is gone", top() != null)
        turn(false, 300f); assertEquals("back: the question read moved", before, top()!!, 2 * rule.density.density)
    }

    /** The keyboard put down with the field still in use (back): the turn keeps the cursor and does not bring the keyboard up. */
    @Test fun aKeyboardPutDownStaysDown() {
        show(); useTheField(); keyboard(300f); keyboard(0f); step(1_500)
        turn(true, 0f); assertInUse("landscape"); assertTrue("the turn raised a keyboard the user had put down: $asked", "show" !in asked)
        turn(false, 0f); assertInUse("back"); assertTrue("$asked", "show" !in asked)
        // a tap asks for it as ever
        rule.onNodeWithTag("chat.composer").performClick(); step(200); assertEquals("show", asked.lastOrNull())
    }

    /** A field not in use takes nothing. */
    @Test fun aTurnWithNothingInUseRaisesNoKeyboard() {
        show(); turnIdle(true); turnIdle(false)
    }
    private fun turnIdle(to: Boolean) {
        asked.clear(); rule.runOnUiThread { landscape = to }; step(600)
        assertEquals(false, field()[SemanticsProperties.Focused]); assertTrue("$asked", "show" !in asked)
    }

    private companion object {
        const val REPLY = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.\n\n" +
            "The phone checks a signed report from the hardware before it sends anything, and the lock in the title is that check's result."
        const val LAST = "In one line: the hardware proves what runs, and the phone checks it before it sends anything. That is the end of this chat."
    }
}
