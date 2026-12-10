// iOS asked (their late-card follow fix 61633619 missed it): the developer card that FIRST MOUNTS at the turn's hand-off — and
// then gains the title row — on a short (~14-line) reply. Their guard follows only if the reader was at the end on the frame
// before; at the mount that frame was not a free one. On Android the card is the last row's growth, and the end-growth
// collector refreshed its "frame before" on every frame, free or not: growth while not free (the streaming flag, the last
// chunk's glide) was swallowed, and the next free frame saw a reader already past the 50 dp band. Three mount moments, each
// with the title row 2 s after the mount; each with its scrolled-up reader, who must not be moved. Robolectric, both clocks
// stepped by hand, as FollowDebugCardTest.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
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
class FollowDebugCardMountTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val PLAIN = ai.teemoon.app.Themes.TEEMOON.copy(character = null)

    /** A reply that fits above the composer on its own and does not with its card under it (six short paragraphs at 411 dp: ~16 lines), a word every 40 ms, then the sealed report the card shows. */
    private object ShortWire : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var text = ""
            val words = List(6) { "The attestation report is signed by the processor itself, and the phone checks that signature before it sends a single byte." }.joinToString("\n\n").split(" ")
            for (w in words) { kotlinx.coroutines.delay(40); text += (if (text.isEmpty()) "" else " ") + w; onPartial(text) }
            return TurnResult(content = text, finishReason = "stop", report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions",
                requestHeaders = mapOf("Authorization" to "Bearer fake-key"), requestBodyJson = "{\"model\":\"fake\",\"stream\":true}", isE2eeActive = true))
        }
    }

    /** near.ai's sealed title round trip, landing [delayMs] after the turn. */
    private class SlowTitle(val delayMs: Long) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            kotlinx.coroutines.delay(delayMs)
            return TurnResult(content = "Title: \"How Replies Are Sealed\"", finishReason = "stop",
                report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions", requestBodyJson = "{\"model\":\"fake\"}", isE2eeActive = true))
        }
    }

    private lateinit var vm: ChatViewModel
    private val developerMode = mutableStateOf(false)

    /** A chat with history above (a stopped earlier reply: it is not a completed one, so the title is still due on this turn). */
    private fun chat(titleDelayMs: Long, devOn: Boolean) {
        ai.teemoon.app.ChatTitlesThisLaunch.reset()
        developerMode.value = devOn
        val dao = ai.teemoon.app.FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t1", title = null, timestamp = 0)
        val clock = java.util.concurrent.atomic.AtomicLong(1_756_900_000_000L)
        vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t1", provider = { Provider.fireworks }, credential = { "fake-key" },
            systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, now = { clock.addAndGet(1_000) }, makeTransport = { _, _, _, _, _, _, _ -> ShortWire },
            generatedTitlesEnabled = { true }, makeTitleTransport = { _, _ -> SlowTitle(titleDelayMs) })
        val history = List(6) { "An earlier answer, kept here so there is a thread to scroll back into." }.joinToString("\n\n")
        vm.restore(listOf(MessageEntity("u0", "t1", "user", "tell me something long", 1_756_800_000_000L),
            MessageEntity("a0", "t1", "assistant", history, 1_756_800_001_000L, status = "stopped")))
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = PLAIN) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "new chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() },
                developerMode = developerMode.value)
        } }
        step(1_000)
    }

    private fun frame() { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame() }
    private fun step(ms: Long) { var t = 0L; while (t < ms) { frame(); t += 16 } }

    private fun send(text: String) {
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput(text)
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
    }

    /** Steps frame by frame until the turn hands off (the streaming flag drops); fails if it never does. */
    private fun untilHandOff() {
        var t = 0
        while (!vm.state.value.isStreaming && t < 2_000) { frame(); t += 16 }   // the send's own start
        while (vm.state.value.isStreaming) { frame(); t += 16; check(t < 20_000) { "the turn never ended" } }
    }

    private fun scrollUp() = repeat(2) {
        rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performTouchInput { swipeDown(startY = top + height * 0.2f, endY = bottom - height * 0.2f, durationMillis = 150) }
        step(400)
    }

    private fun panelTopPx() = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).getBoundsInRoot().top.value * rule.density.density
    private fun cardBottomPx(): Float? = rule.onAllNodesWithTag("chat.debugCard", useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.boundsInRoot.height > 0 }.maxOfOrNull { it.boundsInRoot.bottom }

    private fun replyBottomPx(): Float? = rule.onAllNodesWithTag("chat.turn.reply", useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.boundsInRoot.height > 0 }.maxOfOrNull { it.boundsInRoot.bottom }

    /**
     * The mount: [mountAfterMs] after the hand-off frame the card appears (developer mode turned on; -1 = it was on all along,
     * so the card mounts in the hand-off frame itself); the title row lands 2 s after the mount. [readerLeft]: the reader
     * scrolled >50 dp up during the stream.
     */
    private fun run(mountAfterMs: Long, readerLeft: Boolean, what: String) {
        chat(titleDelayMs = maxOf(mountAfterMs, 0L) + 2_000, devOn = mountAfterMs < 0)
        send("how is the reply sealed?")
        if (readerLeft) { step(1_500); scrollUp() }
        untilHandOff()
        if (mountAfterMs >= 0) step(mountAfterMs)
        val replyGap = replyBottomPx()?.let { panelTopPx() - it }
        if (mountAfterMs >= 0) developerMode.value = true
        step(500)
        val mounted = cardBottomPx()
        step(3_000)   // the title row lands, and anything that follows it rests
        assertTrue("$what: the title's row never reached the card", rule.onAllNodesWithTag("chat.debugCard.titleRequest", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        val bottom = cardBottomPx()
        if (readerLeft) {
            assertTrue("$what: the reader who scrolled up was pulled to the card (${bottom?.let { panelTopPx() - it }} px)", bottom == null || bottom > panelTopPx() + 100f * rule.density.density)
            return
        }
        bottom ?: error("$what: no debug card is laid out at the end (it mounted at ${mounted} px)")
        // the room's end: a pinned row stops LIST_GAP above the composer block, BLOCK_TOP above the panel (ComposerEdge.FADE)
        val off = bottom - (panelTopPx() - ai.teemoon.app.ComposerEdge.FADE.value * rule.density.density)
        assertTrue("$what: the card's foot is $off px from the room's end (+ under it, - above it; the reply alone ended $replyGap px above the composer)", kotlin.math.abs(off) <= 1f)
    }

    @Test fun aCardMountingAtTheHandOffIsFollowed() = run(-1, readerLeft = false, "mount at the hand-off")
    @Test fun aCardMountingAtTheHandOffLeavesAScrolledUpReader() = run(-1, readerLeft = true, "mount at the hand-off, reader up")
    @Test fun aCardMountingInTheLastGlideIsFollowed() = run(32, readerLeft = false, "mount inside the last glide")
    @Test fun aCardMountingInTheLastGlideLeavesAScrolledUpReader() = run(32, readerLeft = true, "mount inside the last glide, reader up")
    @Test fun aCardMountingAfterTheSettleIsFollowed() = run(1_200, readerLeft = false, "mount after the settle")
    @Test fun aCardMountingAfterTheSettleLeavesAScrolledUpReader() = run(1_200, readerLeft = true, "mount after the settle, reader up")
}
