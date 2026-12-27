// protects: the maintainer's films of 2026-12-26: "retry" on a failure card dropped the whole chat by the card's height in one frame. The
// question stays where it is from the tap until the reply has filled the card's room (iOS CardRoomLeft, docs/MOTION.md there), with "details"
// open too; what a short reply or a second failure leaves of it goes in one short ride; and a reader who scrolls while it waits is never pulled.
//
// Robolectric with native graphics, both clocks stepped by hand (the motion package, testDebugMotionCheck's JVM).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnReport
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class RetryHoldsTheQuestionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val longQuestion = List(44) { "a question of many lines, number $it" }.joinToString("\n")

    /** The first ask fails; the retry gets [pieces], a word at a time, or fails too when there are none. */
    private fun chat(question: String, pieces: List<String>?, earlier: Int = 3) {
        ai.teemoon.app.ChatTitlesThisLaunch.reset()
        var asked = 0
        val url = "https://api.example.com/v1/chat/completions"; val body = List(8) { "\"line $it\": \"of the request\"" }.joinToString(",\n", "{", "}")
        val wire = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                kotlinx.coroutines.delay(400)
                if (asked++ == 0 || pieces == null) throw LlmError(LlmError.Source.Provider("a place"), "busy right now. try again in a few minutes.", httpStatus = 503, url = url, requestBodyJson = body, messageHistory = "[]", responseBody = "overloaded")
                var all = ""
                for (p in pieces) { all += p; onPartial(all); kotlinx.coroutines.delay(60) }
                return TurnResult(content = all, finishReason = "stop", report = TurnReport(url = url, requestBodyJson = body))
            }
        }
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { Provider.fireworks }, session = null, credential = { "k" }, generatedTitlesEnabled = { false },
            makeTransport = { _, _, _, _, _, _, _ -> wire })
        vm.restore((0 until earlier * 2).map { i -> MessageEntity("m$i", "t", if (i % 2 == 0) "user" else "assistant",
            if (i % 2 == 0) "earlier question $i?" else List(6) { "An earlier answer, long enough to fill the screen above the new turn." }.joinToString(" "), 1_000L + i) })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.Themes.TEEMOON.copy(character = null)) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF, developerMode = false,
                whereModel = "a model", wherePlace = "a place", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        repeat(70) { frame() }
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput(question)
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
        repeat(200) { frame() }
        assertTrue("precondition: a failure card", has("chat.error"))
    }

    private fun frame() { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame() }
    private fun nodes(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
    private fun has(tag: String) = nodes(tag).isNotEmpty()
    /** The question's foot on screen. */
    private fun foot() = nodes("chat.lastQuestion").lastOrNull()?.let { it.positionInRoot.y + it.size.height }
    private fun details() { rule.onAllNodesWithTag("chat.error.details", useUnmergedTree = true)[0].performClick(); repeat(40) { frame() } }
    private fun retry() { rule.onAllNodesWithTag("chat.retry", useUnmergedTree = true)[0].performClick() }
    /** Where the last row's foot rests at the end of the chat: the card's, before the tap. */
    private fun rest() = nodes("chat.error").last().let { it.positionInRoot.y + it.size.height }
    private fun answerFoot() = nodes("chat.turn.answer").lastOrNull()?.let { it.positionInRoot.y + it.size.height } ?: 0f

    /** From the tap on, frame by frame: still, then at most one move, down, over more than one frame and at most about 0.2 s. */
    private fun assertStillThenOneRide(what: String, from: Float, y: List<Float?>) {
        println("$what: from $from, ${y.filterNotNull().distinct()}")
        val moved = y.map { it ?: from }.withIndex().filter { it.value - (if (it.index == 0) from else y[it.index - 1] ?: from) != 0f }
        if (moved.isEmpty()) return
        val span = moved.last().index - moved.first().index + 1
        assertTrue("$what: one ride: moves in frames ${moved.map { it.index }}", span <= 14)
        assertTrue("$what: not in one frame: ${y.distinct()}", moved.size > 3 || kotlin.math.abs(y.last()!! - from) < 8f)
        assertTrue("$what: not before the turn has landed: frame ${moved.first().index}", moved.first().index > 50)
    }
    private fun run(frames: Int = 260) = List(frames) { frame(); foot() }

    @Test fun aLongQuestionAndAOneWordReply() {
        chat(longQuestion, listOf("yes")); val at = foot()!!; val rest = rest(); retry()
        assertStillThenOneRide("long question, one word", at, run())
        assertEquals("the reply's foot rests where a chat's end does", rest, answerFoot(), 2f)
    }

    @Test fun withDetailsOpenAndAOneWordReply() {
        chat("hello", listOf("yes")); details(); val at = foot()!!; retry()
        assertStillThenOneRide("details open, one word", at, run())
    }

    @Test fun aLongQuestionWithDetailsOpen() {
        chat(longQuestion, listOf("yes")); details(); val at = foot()!!; retry()
        assertStillThenOneRide("long question, details open", at, run())
    }

    @Test fun aRetryThatFailsAgain() {
        chat(longQuestion, null); details(); val at = foot()!!; retry()
        val y = run(); assertTrue(has("chat.error"))
        assertStillThenOneRide("failed again, was open", at, y)
        val again = foot()!!; retry(); assertStillThenOneRide("failed a third time, closed", again, run())
        assertEquals("the same card leaves nothing to give back", again, foot()!!, 1f)
    }

    @Test fun aReplyThatFillsTheRoomThenScrolls() {
        chat(longQuestion, List(60) { "a line of the answer that is about one line long\n\n" }); val at = foot()!!; val rest = rest(); retry()
        val ends = ArrayList<Float>(); val seen = List(320) { frame(); ends += answerFoot(); foot() ?: -1f }
        val first = seen.indexOfFirst { it != at }
        println("fills: from $at, still for $first frames, the reply's foot at ${ends[first]} over $rest, then ${seen.drop(first).distinct().take(12)}")
        assertTrue("still until the room is full: the reply's foot was at ${ends.take(first).lastOrNull()} of $rest", ends.take(first).any { it >= rest - 60f })
        assertTrue("then up only", seen.drop(first).zipWithNext().all { (a, b) -> b <= a + 1f })
    }

    @Test fun scrollingWhileItWaitsNeverJumps() {
        chat(longQuestion, null); val at = foot()!!; retry(); repeat(4) { frame() }; assertEquals(at, foot()!!, 1f)
        val list = rule.onAllNodesWithTag("chat.transcript", useUnmergedTree = true)[0]
        list.performTouchInput { down(center); moveBy(Offset(0f, 60f)) }; frame()
        val y = ArrayList<Pair<Float, Float>>(); var before = foot()!!
        // down the screen, back past where it was, and down again: the question goes with the finger, or stops at the end; never further
        for (d in List(8) { 20f } + List(16) { -20f } + List(6) { 20f }) { list.performTouchInput { moveBy(Offset(0f, d)) }; frame(); val f = foot()!!; y += d to f - before; before = f }
        println("dragged: $y")
        assertTrue("$y", y.all { (d, m) -> if (d > 0) m in -1f..d + 1f else m in d - 1f..1f })
        list.performTouchInput { up() }
        val after = List(40) { frame(); foot()!! }
        assertTrue("let go: ${after.distinct()}", (listOf(before) + after).zipWithNext().all { (a, b) -> kotlin.math.abs(b - a) < 30f })
    }
}
