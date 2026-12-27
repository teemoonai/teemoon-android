// protects: the maintainer, 2026-12-26: "retry when near ai is busy seems to redraw the screen when clicking details". A tap on a
// card's "details" at the end of the chat carried the whole transcript up by the section's height in one frame. The card's top and the
// question above it keep their place in every frame while the section unfolds below them, and while it folds again. A section that
// would end behind the composer brings the chat up with it, in the same frames, just enough to show it and never past the tapped row.
//
// Robolectric with native graphics, both clocks stepped by hand (the motion package, testDebugMotionCheck's JVM).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TranscriptRowCompositions
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.RetryAfter
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnReport
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
class DisclosureStaysPutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** One turn over [earlier] stored ones: near.ai busy, or a short answer with its request card. */
    private fun chat(busy: Boolean, earlier: Int, answer: String = "a short answer", bodyLines: Int = 12) {
        ai.teemoon.app.ChatTitlesThisLaunch.reset()
        val url = "https://cloud-api.near.ai/v1/chat/completions"; val headers = mapOf("Content-Type" to "application/json"); val body = List(bodyLines) { "\"line $it\": \"of the request\"" }.joinToString(",\n", "{", "}")
        val wire = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                kotlinx.coroutines.delay(300)
                if (busy) throw LlmError(LlmError.Source.Provider("near.ai"), "near.ai is busy right now. try again in a few minutes.", httpStatus = 503, url = url, requestHeaders = headers,
                    requestBodyJson = body, messageHistory = "[]", responseBody = "overloaded", retryAfter = RetryAfter.TooLong)
                onPartial(answer); return TurnResult(content = answer, finishReason = "stop", report = TurnReport(url = url, requestHeaders = headers, requestBodyJson = body))
            }
        }
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { Provider.fireworks }, session = null, credential = { "k" }, generatedTitlesEnabled = { false },
            makeTransport = { _, _, _, _, _, _, _ -> wire })
        vm.restore((0 until earlier * 2).map { i -> MessageEntity("m$i", "t", if (i % 2 == 0) "user" else "assistant",
            if (i % 2 == 0) "earlier question $i?" else List(6) { "An earlier answer, long enough to fill the screen above the new turn." }.joinToString(" "), 1_000L + i) })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.Themes.TEEMOON.copy(character = null)) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF, developerMode = true,
                whereModel = "a model", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        repeat(70) { frame() }
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("hello")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
    }

    /** One frame on both clocks, as MotionRecorder.frame. */
    private fun frame() { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame() }

    private data class Seen(val question: Float, val top: Float, val height: Float)
    private fun seen(card: String): Seen {
        fun node(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().last()
        val c = node(card)
        return Seen(node("chat.lastQuestion").positionInRoot.y, c.positionInRoot.y, c.size.height.toFloat())
    }

    /** Taps and draws half a second: nothing above the section moved in any frame, and its height took more than one frame. */
    private fun tap(what: String, card: String, opens: Boolean, tap: () -> Unit) {
        val before = seen(card); val rows = TranscriptRowCompositions.composed
        tap()
        val frames = List(32) { frame(); seen(card) }
        println("$what: question ${before.question} -> ${frames.map { it.question }.distinct()}, card top ${before.top} -> ${frames.map { it.top }.distinct()}, height ${before.height} -> ${frames.map { it.height }.distinct()}, rows recomposed ${TranscriptRowCompositions.composed - rows}")
        for ((i, f) in frames.withIndex()) {
            assertEquals("$what: the question moved in frame $i", before.question, f.question, 1f)
            assertEquals("$what: the card's top moved in frame $i", before.top, f.top, 1f)
        }
        val heights = listOf(before.height) + frames.map { it.height }
        assertTrue("$what: the height is $heights", if (opens) heights.last() > before.height else heights.last() < before.height)
        assertEquals("$what: the height goes one way", if (opens) heights.sorted() else heights.sortedDescending(), heights)
        assertTrue("$what: the height jumped in one frame: ${heights.distinct()}", heights.distinct().size > 4)
        assertEquals("$what: a row of the transcript was composed again", rows, TranscriptRowCompositions.composed)
    }

    private fun details() { rule.onAllNodesWithTag("chat.error.details", useUnmergedTree = true)[0].performClick() }
    private fun row(label: String) { rule.onAllNodesWithText(label, useUnmergedTree = true)[0].performClick() }

    /** Every frame of half a second after a tap on [line]: the line's top and the card's height. */
    private fun rides(what: String, card: String, line: () -> SemanticsNodeInteraction): List<Pair<Float, Float>> {
        fun now() = line().fetchSemanticsNode().positionInRoot.y to rule.onAllNodesWithTag(card, useUnmergedTree = true).fetchSemanticsNodes().last().size.height.toFloat()
        val before = now(); line().performClick()
        val all = listOf(before) + List(32) { frame(); now() }
        println("$what: line ${all.map { it.first }}, height ${all.map { it.second }}")
        return all
    }

    /** It ends with the section's foot on the composer's edge or the tapped line at the band's top; up only, over the unfold's frames, never past its end. */
    private fun assertRidesUp(what: String, all: List<Pair<Float, Float>>, bandTop: Float) {
        val y = all.map { it.first }
        assertEquals("$what: up only, never past its end", y.sortedDescending(), y)
        assertTrue("$what: in more than one frame: ${y.distinct()}", y.distinct().size > 4)
        val panel = rule.onAllNodesWithTag("chat.panel", useUnmergedTree = true).fetchSemanticsNodes()[0].positionInRoot.y
        assertTrue("$what: the line left the band: ${y.last()} over $bandTop", y.last() >= bandTop - 1f)
        val foot = y.last() + sectionBelow(all)
        assertTrue("$what: the foot is at $foot, the composer at $panel, the line at ${y.last()}, the band's top at $bandTop", foot <= panel || y.last() <= bandTop + 1f)
        assertTrue("$what: scrolled further than it takes: foot $foot, composer $panel", foot > panel - 60f || y.last() <= bandTop + 1f)
        // it goes with the unfolding: at rest in the same frame, give or take the one that lays it out
        assertTrue("$what: two motions", kotlin.math.abs(y.indexOf(y.last()) - all.indexOfFirst { it.second == all.last().second }) <= 1)
    }
    private var lineHeight = 0f
    private fun sectionBelow(all: List<Pair<Float, Float>>) = lineHeight + all.last().second - all.first().second
    private fun bandTop() = rule.onAllNodesWithTag("chat.transcript", useUnmergedTree = true).fetchSemanticsNodes()[0].positionInRoot.y + titleBand
    private val titleBand = 104f   // the list's top padding on this screen (px): where phase A anchors a prompt

    @Test fun theBusyCardsDetailsUnfoldBelowItWhenTheyFit() {
        chat(busy = true, earlier = 0)
        repeat(200) { frame() }
        repeat(2) {
            tap("details open", "chat.error", opens = true, ::details)
            tap("details closed", "chat.error", opens = false, ::details)
        }
    }

    @Test fun atTheFootTheChatComesUpWithTheDetails() {
        chat(busy = true, earlier = 3)
        repeat(200) { frame() }
        val line = { rule.onAllNodesWithTag("chat.error.details", useUnmergedTree = true)[0] }
        lineHeight = line().fetchSemanticsNode().size.height.toFloat()
        assertRidesUp("details at the foot", rides("details at the foot", "chat.error", line), bandTop())
        val closing = rides("details closed again", "chat.error", line).map { it.first }
        assertEquals("closing goes one way", closing.sorted(), closing)
    }

    /** Inside the second in which the turn's end still pins the transcript to its foot. */
    @Test fun aTapRightAfterTheCardLandsIsOneMotionToo() {
        chat(busy = true, earlier = 3)
        for (i in 0 until 200) { frame(); if (rule.onAllNodesWithTag("chat.error", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) break }
        repeat(30) { frame() }
        val line = { rule.onAllNodesWithTag("chat.error.details", useUnmergedTree = true)[0] }
        lineHeight = line().fetchSemanticsNode().size.height.toFloat()
        assertRidesUp("details right after", rides("details right after", "chat.error", line), bandTop())
    }

    /** The request card under a short reply: the reserve under it gives way to the section and takes its room back. */
    @Test fun theRequestCardsRowsUnfoldBelowTheirLabel() {
        chat(busy = false, earlier = 3)
        repeat(300) { frame() }
        repeat(2) {
            tap("request body open", "chat.debugCard", opens = true) { row("request body") }
            tap("request body closed", "chat.debugCard", opens = false) { row("request body") }
        }
    }

    /** "thought for 4s" over a reasoning longer than the screen: its line goes no higher than the band's top. */
    @Test fun aLongReasoningStopsWithItsLineAtTheTop() {
        chat(busy = false, earlier = 3, answer = "<think>" + List(14) { "a thought that takes a line or two on a phone of this width, more or less" }.joinToString("\n\n") + "</think>the answer")
        repeat(300) { frame() }
        val line = { rule.onAllNodesWithText("thought for", substring = true, useUnmergedTree = true)[0] }
        val y = rides("a long reasoning", "chat.debugCard", line).map { it.first }
        assertEquals("up only", y.sortedDescending(), y)
        assertTrue("in more than one frame: ${y.distinct()}", y.distinct().size > 4)
        assertEquals("the line rests at the band's top", bandTop(), y.last(), 24f)   // the text sits inside its taller row
    }

    /**
     * A request body longer than the screen (filmed 2026-12-26): closed again, the chat rests where it was, not lower.
     */
    @Test fun aLongRequestBodyComesBackToWhereItWas() {
        chat(busy = false, earlier = 3, bodyLines = 90)
        repeat(300) { frame() }
        val line = { rule.onAllNodesWithText("request body", useUnmergedTree = true)[0] }
        repeat(2) {
            val open = rides("a long body opens", "chat.debugCard", line)
            val y = open.map { it.first }; val h = open.map { it.second }
            assertEquals("up only", y.sortedDescending(), y); assertTrue("over its frames: ${y.distinct()}", y.distinct().size > 4)
            val shown = rule.onAllNodesWithText("line 0", substring = true, useUnmergedTree = true).fetchSemanticsNodes(); assertTrue("laid out", shown.isNotEmpty())
            val closing = rides("a long body closes", "chat.debugCard", line)
            assertEquals("one way", closing.map { it.first }.sorted(), closing.map { it.first })
            assertEquals("where it was", y.first(), closing.last().first, 1f); assertEquals(h.first(), closing.last().second, 1f)
        }
    }

    /** Laying the long text out held a frame for 0.2 s, longer than the motion, and all of it moved in the next one: a late frame is one step. */
    @Test fun aLateFrameIsOneStepOfTheUnfolding() = kotlinx.coroutines.runBlocking {
        for (late in 0..3) {
            val times = generateSequence(0L) { it + 1 }.map { n -> n * 16_666_667L + if (n > late) 200_000_000L else 0L }.iterator()
            val clock = object : androidx.compose.runtime.MonotonicFrameClock { override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R { kotlinx.coroutines.yield(); return onFrame(times.next()) } }
            val steps = arrayListOf(0f)
            kotlinx.coroutines.withContext(clock) { ai.teemoon.app.unfoldCalmly(0f, 1f, androidx.compose.animation.core.tween(150)) { steps += it } }
            assertEquals(1f, steps.last()); assertTrue("late after frame $late: $steps", steps.zipWithNext().all { (a, b) -> b - a in 0f..0.55f } && steps.size > 6)
        }
    }

    /** The same for "details", in a chat whose end the card is. */
    @Test fun detailsAtTheFootComeBackToWhereTheyWere() {
        chat(busy = true, earlier = 3, bodyLines = 90)
        repeat(200) { frame() }
        val line = { rule.onAllNodesWithTag("chat.error.details", useUnmergedTree = true)[0] }
        val at = rides("details open", "chat.error", line).first().first
        assertEquals(at, rides("details closed", "chat.error", line).last().first, 1f)
    }
}
