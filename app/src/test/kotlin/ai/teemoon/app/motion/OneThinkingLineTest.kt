// protects: filmed 2026-12-26: after a long wait for the first word, "thinking… 8s" stood on the screen twice for half a second, on the reasoning's own
// line and on the chip under it. The wait is not a pause in the text, and a chip never repeats the line above it.
package ai.teemoon.app.motion

import ai.teemoon.app.ActivityChip
import ai.teemoon.app.ActivityState
import ai.teemoon.app.AssistantMessageView
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.CompletableDeferred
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
@Config(qualifiers = "w411dp-h891dp-xhdpi", application = android.app.Application::class)
class OneThinkingLineTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun frame() { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame() }
    private fun chips() = rule.onAllNodesWithTag("chat.activityChip", useUnmergedTree = true).fetchSemanticsNodes().size

    /** Eight seconds of nothing, then the first words of [first]: never a chip under them. */
    private fun firstWords(first: String) {
        val word = CompletableDeferred<Unit>()
        val wire = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult { word.await(); onPartial(first); kotlinx.coroutines.awaitCancellation() }
        }
        val vm = ChatViewModel(provider = { Provider.fireworks }, session = null, credential = { "k" }, generatedTitlesEnabled = { false }, makeTransport = { _, _, _, _, _, _, _ -> wire })
        vm.restore(emptyList()); rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme { ChatScreen(focusOnEmpty = false, vm = vm, title = "chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF) } }
        repeat(20) { frame() }
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("hello"); rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
        repeat(500) { frame() }; assertEquals("the wait has its chip", 1, chips())
        word.complete(Unit)
        val words = first.substringAfter(">").take(8)
        for (i in 0 until 400) { Thread.sleep(2); frame(); if (rule.onAllNodesWithText(words, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) break }
        val seen = List(20) { val n = chips(); frame(); n }
        assertTrue("a chip under the first words: $seen", seen.all { it == 0 })
        vm.stop(); repeat(5) { frame() }
    }

    @Test fun theWaitsChipIsGoneWithTheFirstReasoning() = firstWords("<think>weighing one")
    @Test fun theWaitsChipIsGoneWithTheFirstAnswer() = firstWords("They stand tall. ")

    /** A pause inside the reasoning: its line counts on by itself; another activity (a search) still has its chip. */
    @Test fun aPauseInTheReasoningAddsNoSecondLine() {
        var state by mutableStateOf<ActivityState>(ActivityState.Thinking)
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme { AssistantMessageView("m", "<think>weighing", null, isLLMRunning = true, streaming = true, sources = emptyList(),
            trailing = { ActivityChip(state, 8.0) }, showTrailing = true, trailingSaysThinking = state == ActivityState.Thinking, thinkingElapsedMs = 8_000) } }
        repeat(3) { frame() }; assertEquals(0, chips())
        state = ActivityState.Searching; repeat(3) { frame() }; assertEquals(1, chips())
    }
}
