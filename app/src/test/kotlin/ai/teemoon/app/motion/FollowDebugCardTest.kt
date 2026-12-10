// The maintainer on the Pixel dev app (line/112 c3b860db): "Android near ai doesnt scroll to end of generation incl debug panel".
// With developer mode on, the turn's request card stands under the last reply; it is part of the transcript's end, so the
// follow ends on ITS bottom, above the composer — during the reply's end and after the card lands, on the first send and
// on the second. A reader who scrolled up is never moved by it. Robolectric with native graphics, both clocks stepped by
// hand: in the motion package, so it runs in testDebugMotionCheck's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnReport
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class FollowDebugCardTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** The plain look (no jump character), as JumpToLatestScreenTest: the list ends on the composer panel. */
    private val PLAIN = ai.teemoon.app.Themes.TEEMOON.copy(character = null)

    /**
     * A near.ai-shaped turn with fake bytes: a reply a word every 40 ms, then a sealed request report (the card's E2EE token,
     * its request headers and sealed body). Long enough to run past the anchor band, so the end is the card's, not the reserve's.
     */
    private object Wire : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var text = ""
            val words = List(8) { "The attestation report is signed by the processor itself, and the phone checks that signature before it sends a single byte of your question." }.joinToString("\n\n").split(" ")
            for (w in words) { kotlinx.coroutines.delay(25); text += (if (text.isEmpty()) "" else " ") + w; onPartial(text) }
            return TurnResult(content = text, finishReason = "stop", report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions",
                requestHeaders = mapOf("Authorization" to "Bearer fake-key"), requestBodyJson = "{\"model\":\"fake\",\"stream\":true}", isE2eeActive = true))
        }
    }

    /**
     * The chat's title request, as near.ai answers it: sealed, its own round trip after the turn, so its row lands at the card's
     * foot seconds after the reply ended (2.5 s here) — after the follow's 1 s settle. A fake local model answers it inside the
     * settle, which is why the bug needs near.ai's timing.
     */
    private object SlowTitle : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            kotlinx.coroutines.delay(2_500)
            return TurnResult(content = "Title: \"How Replies Are Sealed\"", finishReason = "stop",
                report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions", requestBodyJson = "{\"model\":\"fake\"}", isE2eeActive = true))
        }
    }

    private fun chat() {
        ai.teemoon.app.ChatTitlesThisLaunch.reset()
        val dao = ai.teemoon.app.FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t1", title = null, timestamp = 0)
        val clock = java.util.concurrent.atomic.AtomicLong(1_756_900_000_000L)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t1", provider = { Provider.fireworks }, credential = { "fake-key" },
            systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, now = { clock.addAndGet(1_000) }, makeTransport = { _, _, _, _, _, _, _ -> Wire },
            generatedTitlesEnabled = { true }, makeTitleTransport = { _, _ -> SlowTitle })
        vm.restore(emptyList())   // the host's load of a new chat: nothing stored yet
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = PLAIN) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "new chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() },
                developerMode = true)
        } }
        step(1_000)
    }

    /** One frame on both clocks (MotionRecorder.frame): Compose's, and the main looper's where the turn's delays run. */
    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun send(text: String) {
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput(text)
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
    }

    private fun panelTop() = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).getBoundsInRoot().top.value
    private fun transcriptBox() = rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).getBoundsInRoot()
    /** The card's bottom (the lower of AppearFade's wrapper and the card), in dp; null when no card is laid out. */
    private fun cardBottom(): Float? = rule.onAllNodesWithTag("chat.debugCard", useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.boundsInRoot.height > 0 }.maxOfOrNull { it.boundsInRoot.bottom / rule.density.density }

    /** The end of the transcript is the card's bottom, on the composer: neither cut off under it nor a band above it. */
    private fun assertEndsOnTheCard(what: String) {
        val bottom = cardBottom() ?: error("$what: no debug card is laid out at the end")
        val gap = panelTop() - bottom
        assertTrue("$what: the card's bottom is ${-gap} dp under the composer's top (the follow stopped short)", gap >= -1f)
        assertTrue("$what: a ${gap} dp band stands between the card and the composer", gap < 40f)
        assertTrue("$what: the card is not inside the transcript", bottom > transcriptBox().top.value)
    }

    @Test fun theFirstSendFollowsToTheCardsBottom() {
        chat()
        send("how is the reply sealed?")
        step(9_000)    // the stream (~200 words at 25 ms), its hand-off, and the title's row landing on the card
        assertTrue("the title's row never reached the card", rule.onAllNodesWithTag("chat.debugCard.titleRequest", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertEndsOnTheCard("first send")
    }

    @Test fun theSecondSendFollowsToTheCardsBottom() {
        chat()
        send("how is the reply sealed?"); step(9_000)
        send("and who holds the key?"); step(9_000)
        assertEndsOnTheCard("second send")
    }

    /** The card growing under a reader who scrolled up does not pull them back down. */
    @Test fun aReaderWhoScrolledUpIsNotMoved() {
        chat()
        send("how is the reply sealed?"); step(2_500)
        repeat(2) { rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performTouchInput { swipeDown(startY = top + height * 0.2f, endY = bottom - height * 0.2f, durationMillis = 150) }; step(400) }
        step(6_000)
        val bottom = cardBottom()
        assertTrue("the reader was pulled back to the card (${bottom?.let { panelTop() - it }} dp)", bottom == null || bottom > panelTop() + 100f)
    }
}
