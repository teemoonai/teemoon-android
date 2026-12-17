// Backlog #59, the parity check for an iOS bug (the maintainer 2026-12-13: "if you turn off developer card after generation, theres
// still a big gap where the card used to be"). The case: a chat with one finished reply, developer mode on so the reply shows
// its developer card, developer mode turned off (Settings is a sheet over the chat, so the chat stays composed and only its
// developerMode flag changes), back to the chat. The card must leave no space behind: the transcript is laid out as a chat
// that never had developer mode on — at rest, and at the end of its scroll — with no jump arriving later. And the reverse:
// turned on after the turn, the card shows under the reply without overlapping it or the composer.
//
// Two reply lengths, because the transcript has two regimes (Transcript.kt): a short reply sits inside the anchor band, where
// the reserve (the slack spacer) re-sizes against the ink below the prompt; a long one runs past the band, where the end is
// the last row's and the reserve is 0. Robolectric with native graphics, both clocks stepped by hand, as FollowDebugCardTest.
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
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
class DeveloperCardToggleTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val PLAIN = ai.teemoon.app.Themes.TEEMOON.copy(character = null)

    /** A reply of [paragraphs] paragraphs, a word every 25 ms, then a sealed request report (what the card shows). */
    private class Wire(val paragraphs: Int) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var text = ""
            val words = List(paragraphs) { "The attestation report is signed by the processor itself, and the phone checks that signature before it sends a single byte." }.joinToString("\n\n").split(" ")
            for (w in words) { kotlinx.coroutines.delay(25); text += (if (text.isEmpty()) "" else " ") + w; onPartial(text) }
            return TurnResult(content = text, finishReason = "stop", report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions",
                requestHeaders = mapOf("Authorization" to "Bearer fake-key"), requestBodyJson = "{\"model\":\"fake\",\"stream\":true}", isE2eeActive = true))
        }
    }

    private val developerMode = mutableStateOf(false)
    /** The chat on screen. One composition for the test (the rule takes one setContent), each chat keyed by its own model. */
    private val current = mutableStateOf<ChatViewModel?>(null)
    private var composed = false
    private var chats = 0

    private fun chat(paragraphs: Int, developer: Boolean) {
        ai.teemoon.app.ChatTitlesThisLaunch.reset()
        developerMode.value = developer
        val id = "t${++chats}"
        val dao = ai.teemoon.app.FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = id, title = null, timestamp = 0)
        val clock = java.util.concurrent.atomic.AtomicLong(1_756_900_000_000L)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = id, provider = { Provider.fireworks }, credential = { "fake-key" },
            systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, now = { clock.addAndGet(1_000) }, makeTransport = { _, _, _, _, _, _, _ -> Wire(paragraphs) },
            generatedTitlesEnabled = { false })
        vm.restore(emptyList())
        current.value = vm
        if (!composed) {
            composed = true
            rule.mainClock.autoAdvance = false
            rule.setContent { TeemoonTheme(theme = PLAIN) {
                val shown = current.value ?: return@TeemoonTheme
                androidx.compose.runtime.key(shown) {
                    ChatScreen(focusOnEmpty = false, vm = shown, title = "new chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                        whereModel = "glm-5", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() },
                        developerMode = developerMode.value)
                }
            } }
        }
        step(1_000)
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("how is the reply sealed?")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
        step(9_000)   // the stream, its hand-off and the settle
    }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private val d get() = rule.density.density
    private fun panelTop() = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).getBoundsInRoot().top.value
    private fun replyBottom() = rule.onAllNodesWithTag("chat.turn.reply", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom } / d
    private fun replyTop() = rule.onAllNodesWithTag("chat.turn.reply", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.top } / d
    private fun slack() = rule.onAllNodesWithTag("chat.slack", useUnmergedTree = true).fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.height / d } ?: 0f
    private fun cards() = rule.onAllNodesWithTag("chat.debugCard", useUnmergedTree = true).fetchSemanticsNodes().filter { it.boundsInRoot.height > 0 }

    /** What the reader sees of the transcript's foot: the reply's bottom against the composer, and the slack spacer. */
    private data class Foot(val gap: Float, val slack: Float)
    private fun foot() = Foot(panelTop() - replyBottom(), slack())

    /** Drag the transcript up as far as it goes: the end of its scroll, where a leftover band would show. */
    private fun toTheEnd() {
        repeat(4) { rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performTouchInput { swipeUp(startY = bottom - height * 0.25f, endY = top + height * 0.25f, durationMillis = 150) }; step(600) }
        step(1_500)
    }

    /** At rest and at the scroll's end, two seconds apart (no late jump): each the same as [baseline] to a dp. */
    private fun assertLikeNeverOn(what: String, baseline: Pair<Foot, Foot>) {
        assertTrue("$what: the card is still laid out", cards().isEmpty())
        val rest = foot(); step(2_000); val later = foot()
        assertEquals("$what: the reply's foot moved after the toggle settled (a late jump)", rest.gap, later.gap, 1f)
        assertEquals("$what: the gap under the reply at rest, against a chat that never had the card", baseline.first.gap, rest.gap, 1f)
        assertEquals("$what: the slack under the reply at rest, against a chat that never had the card", baseline.first.slack, rest.slack, 1f)
        toTheEnd(); val end = foot()
        assertEquals("$what: the gap under the reply at the scroll's end, against a chat that never had the card", baseline.second.gap, end.gap, 1f)
        assertEquals("$what: the slack at the scroll's end, against a chat that never had the card", baseline.second.slack, end.slack, 1f)
    }

    private fun baseline(paragraphs: Int): Pair<Foot, Foot> {
        chat(paragraphs, developer = false)
        val rest = foot(); toTheEnd(); return rest to foot()
    }

    private fun turnedOff(paragraphs: Int, baseline: Pair<Foot, Foot>) {
        chat(paragraphs, developer = true)
        assertTrue("the developer card never showed", cards().isNotEmpty())
        developerMode.value = false
        step(1_000)   // the card's fade-out
        assertLikeNeverOn("$paragraphs paragraphs", baseline)
    }

    @Test fun turningItOffUnderAShortReplyLeavesNoGap() { val b = baseline(SHORT); turnedOff(SHORT, b) }
    @Test fun turningItOffUnderAMidReplyLeavesNoGap() { val b = baseline(MID); turnedOff(MID, b) }
    @Test fun turningItOffUnderALongReplyLeavesNoGap() { val b = baseline(LONG); turnedOff(LONG, b) }

    /** Turned on after the turn: the card shows under the reply, overlapping neither it nor the composer, and the reader at the end sees its foot. */
    @Test fun turningItOnAfterTheTurnShowsTheCardWithoutOverlap() = turnedOn(LONG)

    private fun turnedOn(paragraphs: Int) {
        chat(paragraphs, developer = false)
        assertTrue(cards().isEmpty())
        developerMode.value = true
        step(2_000)
        val card = cards().maxByOrNull { it.boundsInRoot.bottom } ?: error("the card never showed")
        val top = card.boundsInRoot.top / d; val bottom = card.boundsInRoot.bottom / d
        assertTrue("the card (top $top dp) overlaps the reply (bottom ${replyBottom()} dp)", top >= replyBottom() - 1f)
        assertTrue("the card's foot is ${bottom - panelTop()} dp under the composer (the reader at the end was not followed)", bottom <= panelTop() + 1f)
        assertTrue("a ${panelTop() - bottom} dp band stands between the card and the composer", panelTop() - bottom < 40f)
    }

    @Test fun turningItOnUnderAMidReplyShowsTheCardWithoutOverlap() = turnedOn(MID)

    @Test fun turningItOnUnderAShortReplyShowsTheCardWithoutOverlap() {
        chat(SHORT, developer = false)
        val replyTopBefore = replyTop()
        developerMode.value = true
        step(2_000)
        val card = cards().maxByOrNull { it.boundsInRoot.bottom } ?: error("the card never showed")
        val top = card.boundsInRoot.top / d; val bottom = card.boundsInRoot.bottom / d
        assertTrue("the card (top $top dp) overlaps the reply (bottom ${replyBottom()} dp)", top >= replyBottom() - 1f)
        assertTrue("the card's foot is ${bottom - panelTop()} dp under the composer", bottom <= panelTop() + 1f)
        assertTrue("the reply moved ${replyTop() - replyTopBefore} dp although the card fits under it", kotlin.math.abs(replyTop() - replyTopBefore) <= 1f || bottom >= panelTop() - 40f)
    }

    companion object {
        const val SHORT = 2    // the reply and its card fit inside the anchor band
        const val MID = 6      // the reply fits the band, the reply with its card does not (FollowDebugCardMountTest's)
        const val LONG = 10    // past the band: the end is the last row's
    }
}
