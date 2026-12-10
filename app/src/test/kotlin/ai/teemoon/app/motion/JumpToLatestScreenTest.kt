// Jump to the latest message (1.1.2) on the real chat screen, the plain button (a theme without a jump character): the button's threshold, hidden and unfaded at rest, never
// over the composer at font 2.0, and the follow — a drag away mid-reply stops it, the tap lands on the end and it
// carries on with the reply. Robolectric with native graphics, both clocks stepped by hand: in the motion package, so it
// runs in testDebugMotionCheck's JVM, never beside Paparazzi (a Robolectric test there fails every snapshot after it).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.JUMP_TO_LATEST_LABEL
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState

import ai.teemoon.chat.MessageEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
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
class JumpToLatestScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /**
     * The plain button: since the jump characters (1.2.0, JumpCharacter.kt) every theme's chat has a character that is the
     * jump, and the plain button is what a theme without one (and every trust surface) draws. This holds that button on
     * the default theme's look with its character taken off; JumpCharacterTest holds the characters.
     */
    private val PLAIN = ai.teemoon.app.Themes.TEEMOON.copy(character = null)

    /** A long reply, a word every 60 ms (~25 s): time to leave it, come back, and watch it keep arriving. */
    private object Wire : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var text = ""
            val words = List(14) { "The attestation report is signed by the processor itself, and the phone checks that signature before it sends a single byte of your question." }.joinToString("\n\n").split(" ")
            for (w in words) { kotlinx.coroutines.delay(60); text += (if (text.isEmpty()) "" else " ") + w; onPartial(text) }
            return TurnResult(content = text)
        }
    }

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.\n\n" +
        "The phone checks a signed report from the hardware before it sends anything, and the lock in the title is that check's result."
    private val lastReply = "In one line: the hardware proves what runs, and the phone checks it before it sends anything. That is the end of this chat."

    private fun chat(scale: Float = 1f, turns: Int = 12) {
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, makeTransport = { _, _, _, _, _, _, _ -> Wire })
        val now = 1_756_900_000_000L
        vm.restore((0 until turns).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
            MessageEntity("a$i", "t1", "assistant", if (i == turns - 1) lastReply else reply, now + i * 2_000 + 1_000)) })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = PLAIN) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        } }
        // the open's landing window (1 s) re-pins the end until it closes; it and the follow run on SystemClock, the clock
        // step() advances (fix/120-jump-follow-flake: on the wall clock the follow pinned once per ~130 stepped frames)
        step(2_200)
    }

    /** One frame on both clocks (MotionRecorder.frame): Compose's, and the main looper's where the turn's delays run. */
    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun transcript() = rule.onNodeWithTag("chat.transcript", useUnmergedTree = true)
    private fun buttons() = rule.onAllNodesWithTag("chat.jumpToLatest", useUnmergedTree = true)
    private fun fades() = rule.onAllNodesWithTag("chat.jumpFade", useUnmergedTree = true)
    private fun panelTop() = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).getBoundsInRoot().top.value
    /** The bottom of the lowest laid-out line holding [text], or null when none is laid out. */
    private fun lowest(text: String) = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes()
        .maxOfOrNull { it.boundsInRoot.bottom / rule.density.density }

    /** First open of a new chat, no messages: no last row, so no button and no fade (bug 2026-11-26: "not laid out" read as far). */
    @Test fun hiddenOnAnEmptyChat() {
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, makeTransport = { _, _, _, _, _, _, _ -> Wire })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = PLAIN) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "new chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        step(2_600)
        buttons().assertCountEquals(0)
        fades().assertCountEquals(0)
    }

    @Test fun hiddenAndUnfadedAtTheBottom() {
        chat()
        buttons().assertCountEquals(0)
        fades().assertCountEquals(0)
        // the last line is drawn where it rests: above the panel, not under a band
        val end = lowest("That is the end of this chat") ?: error("the last reply is not laid out at the bottom")
        assertTrue("the last line ends ${panelTop() - end} dp above the panel", end <= panelTop() && panelTop() - end < 40f)
    }

    @Test fun hiddenWithinOneScreenOfTheEnd() {
        chat()
        transcript().performScrollToIndex(21); step(600)   // the second-to-last turn at the top: the end is under a screen away
        buttons().assertCountEquals(0)
    }

    /**
     * The maintainer's pick (pm 2026-11-28, "Right-aligned (Recommended)"): the button FLOATS over the text, no fade band behind it,
     * its disc 8dp above the composer panel and its right edge lined up with the send button's.
     */
    @Test fun shownPastOneScreenFloatingAtTheRightWithNoBand() {
        chat()
        transcript().performScrollToIndex(8); step(600)
        buttons().assertCountEquals(1)
        fades().assertCountEquals(0)
        rule.onNodeWithTag("chat.jumpToLatest", useUnmergedTree = true).assertContentDescription()
        val b = rule.onNodeWithTag("chat.jumpToLatest.disc", useUnmergedTree = true).getBoundsInRoot()
        val send = rule.onNodeWithTag("chat.send", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(44f, b.right.value - b.left.value, 0.5f)
        assertEquals("the disc's right edge on the send button's", send.right.value, b.right.value, 0.5f)
        assertEquals("8dp between the disc and the panel", 8f, panelTop() - b.bottom.value, 0.5f)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertContentDescription() {
        val cd = fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription]
        assertEquals(listOf(JUMP_TO_LATEST_LABEL), cd)
    }

    /** At the largest text the button is 56dp, at the right (on the send button's edge), wholly above the composer panel. */
    @Test fun atFontTwoTheButtonNeverOverlapsTheComposer() {
        chat(scale = 2f)
        transcript().performScrollToIndex(8); step(600)
        val b = rule.onNodeWithTag("chat.jumpToLatest.disc", useUnmergedTree = true).getBoundsInRoot()
        val root = rule.onRoot().getBoundsInRoot()
        assertEquals(56f, b.right.value - b.left.value, 0.5f)
        val send = rule.onNodeWithTag("chat.send", useUnmergedTree = true).getBoundsInRoot()
        assertEquals("the disc's right edge on the send button's", send.right.value, b.right.value, 0.5f)
        assertTrue("the disc stays on screen", b.left.value >= root.left.value)
        assertEquals("8dp between the disc and the panel", 8f, panelTop() - b.bottom.value, 0.5f)
        assertTrue(b.bottom.value <= panelTop())
    }

    @Test fun theTapLandsTheLastRowOnTheComposer() {
        chat()
        transcript().performScrollToIndex(4); step(600)
        buttons()[0].performClick(); step(1_500)
        buttons().assertCountEquals(0)
        val end = lowest("That is the end of this chat") ?: error("the tap did not bring the last reply in")
        assertTrue("the last line ends ${panelTop() - end} dp above the panel", end <= panelTop() && panelTop() - end < 40f)
    }

    /** Whether a "question n" bubble (exact text) is laid out inside the transcript's viewport now. */
    private fun questionOnScreen(n: Int): Boolean {
        val t = transcript().getBoundsInRoot()
        return rule.onAllNodesWithText("question $n", substring = false, useUnmergedTree = true).fetchSemanticsNodes()
            .any { val b = it.boundsInRoot; b.height > 0 && b.bottom / rule.density.density > t.top.value && b.top / rule.density.density < t.bottom.value }
    }

    /**
     * The 2026-11-29 Pixel measurement (JumpFromTopTest, 40 rich turns): animated from the top through every row, the jump
     * drew ~5 frames in 700 ms, each 230-380 ms. iOS SNAPS a far jump to one screen above the end and glides only that
     * last screen; so must this. From the very top of a 30-turn chat (~5 turns a screen here), within two frames of the
     * tap, nothing of its first half is still on screen: the snap leaves two screens' worth above the end at most.
     */
    @Test fun aFarJumpSnapsToOneScreenAboveTheEndThenGlides() {
        chat(turns = 30)
        transcript().performScrollToIndex(0); step(600)
        assertTrue("the chat is not at its top", questionOnScreen(1))
        buttons()[0].performClick(); step(32)
        val early = (1..15).filter { questionOnScreen(it) }
        assertTrue("two frames after the tap, questions $early of the first half are still on screen: the jump did not snap", early.isEmpty())
        // and the glide still lands the last row on the composer
        step(1_500)
        val end = lowest("That is the end of this chat") ?: error("the jump did not bring the last reply in")
        assertTrue("the last line ends ${panelTop() - end} dp above the panel", end <= panelTop() && panelTop() - end < 40f)
    }

    /**
     * The Pixel clip (2026-11-29): the chevron faded on the tap and came back during the glide, because the glide's own
     * geometry read "more than a screen from the end". From the tap until the glide ends it stays down: once its fade-out
     * is over (Motion.fadeOut, 150 ms) no frame shows it.
     */
    @Test fun theButtonStaysHiddenFromTheTapUntilTheGlideEnds() {
        chat()
        transcript().performScrollToIndex(0); step(600)
        buttons()[0].performClick()
        var t = 0L
        while (t < 1_500) {
            step(16); t += 16
            if (t > 200) assertEquals("the jump button is back $t ms after the tap", 0, buttons().fetchSemanticsNodes().size)
        }
    }

    /** Mid-reply: a real swipe up stops the follow (the reply grows off screen); the tap goes to the end and it follows again. */
    @Test fun aSwipeUpStopsTheFollowAndTheTapResumesIt() {
        chat()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("and how long does the check take?")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
        step(4_000)
        repeat(2) { transcript().performTouchInput { swipeDown(startY = top + height * 0.2f, endY = bottom - height * 0.2f, durationMillis = 150) }; step(500) }
        step(2_000)
        // left behind: the reply's newest line is nowhere near the composer, and the button is up
        val away = lowest("byte of your question")
        assertTrue("the follow pulled the reader back (${away?.let { panelTop() - it }} dp)", away == null || panelTop() - away > 200f)
        buttons().assertCountEquals(1)
        buttons()[0].performClick(); step(1_500)
        // back where the follow holds it, and held there while the reply keeps arriving: over 6 s (~100 words, 6+ lines) a
        // chat that stopped following would let the reply's newest line run well under the panel. A line may sit up to one
        // line under the panel's top between a wrap and the throttled pin's glide (40ms floor, 0.12s) — the follow's own
        // lag, under the solid ground (-10dp and +12dp measured either side of a wrap)
        //
        // One frame cannot tell that lag from a chat that stopped following: a sample landing just after a wrap read the end
        // 32 and 65.5 dp under the panel (the 1.2.0 batch gates, 2026-11-30, red once in ~6 runs, green alone). So each
        // pass asks whether the end SETTLES back within the line's lag inside one settle window (the glide plus its floor and
        // the throttle, frame by frame); a chat that stopped following never comes back and still fails.
        for (i in 0 until 4) {
            assertFollowSettles(i)
            buttons().assertCountEquals(0)
            step(1_500)
        }
    }

    /** The reply's end comes back to within one line's lag of the panel's top within [SETTLE_MS], sampled every frame. */
    private fun assertFollowSettles(pass: Int) {
        var lastLag = Float.NaN
        var waited = 0L
        while (true) {
            val end = lowest("byte of your question") ?: error("pass $pass: the reply is not on screen after the tap")
            lastLag = end - panelTop()
            if (lastLag <= 30f && end > 100f) return
            if (waited >= SETTLE_MS) break
            step(FRAME_MS); waited += FRAME_MS
        }
        throw AssertionError("pass $pass: the reply's end stayed ${-lastLag} dp above the panel for ${SETTLE_MS} ms (the follow let it go)")
    }

    private companion object {
        /** The follow's settle: the throttled pin's glide (0.12 s) after its 40 ms floor, plus two frames of throttle. */
        const val SETTLE_MS = 300L
        const val FRAME_MS = 16L
    }

    /**
     * pm 2026-11-29 (the maintainer): iOS's chevron sometimes disappears while the reader is NOT at the end. Away from the end while
     * a reply streams, the button stays up through every chunk, and through the composer taking focus (the keyboard).
     */
    @Test fun awayFromTheEndTheButtonStaysWhileTheReplyStreams() {
        chat()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("and how long does the check take?")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick()
        step(3_000)
        repeat(3) { transcript().performTouchInput { swipeDown(startY = top + height * 0.2f, endY = bottom - height * 0.2f, durationMillis = 150) }; step(500) }
        for (i in 0 until 12) { buttons().assertCountEquals(1); step(500) }
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performClick(); step(600)
        for (i in 0 until 4) { buttons().assertCountEquals(1); step(500) }
    }
}
