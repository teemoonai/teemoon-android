@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
// android-only: the far jump's frames (fix/120-jump-snap-frame). On the Pixel 10 Pro (2026-12-04, JumpCharacterJankTest, 40 rich
// turns) the jump's snap frame took 260-313 ms on the UI thread and a frame mid-glide 92-105 ms: the snap measured back from the
// end through two screens of rich rows in one frame, and the last screen's rows, measured but not shown, were composed again as
// the glide reached them. Here the rows composed per frame are counted (TranscriptRowCompositions) and the movement is read off
// the laid-out lines. Robolectric with native graphics (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TranscriptRowCompositions
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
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
class JumpSnapFrameTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** The rich long thread of UiTestSeeding.seedLongThread (photos aside): code, tables, think blocks, markdown. */
    private fun content(i: Int) = when {
        i % 2 == 0 -> "question $i: what does this actually prove, and how would I check it myself?"
        i % 10 == 1 -> "<think>\nTurn $i. The user is asking about verification, so the useful split is what the quote covers versus what it does not.\n</think>\nReply $i. " + "The measurement binds the code, not the intent behind it. ".repeat(6)
        i % 5 == 1 -> "Reply $i, with a block that needs the structured renderer:\n\n```swift\nlet quote = try TDXQuote(parsing: report)\nguard quote.mrConfigID == expected else { throw Err.mismatch }\n```\n\n" + "Followed by prose that wraps across several lines. ".repeat(5)
        i % 7 == 3 -> "reply $i: the fields, side by side\n\n| field | quote | expected |\n|---|---|---|\n| mrtd | 8f3a…c1 | 8f3a…c1 |\n| mrconfigid | 00…00 | 00…00 |\n| tcb | up to date | up to date |\n\n" + "Each row is one claim the verifier checked. ".repeat(3)
        i % 4 == 3 -> "## reply $i\n\nWhat to check, in order:\n\n1. **The quote** — fetch it with `attest --raw` and keep the bytes.\n2. **The measurement** — compare `mrtd` to the published build.\n3. **The collateral** — current, or *out of date*?\n\n> The quote binds the code, not the intent behind it.\n\n- one more point with `inline code`\n- and a last one that wraps across the line on a phone screen\n\n" + "Then the prose goes on for a while. ".repeat(4)
        else -> "Reply $i. " + "The quote names the enclave and the model it loaded; the collateral says whether that platform is current. ".repeat(3)
    }

    /**
     * Compose's prefetch on a device: requests run in the idle time after a frame, about one rich row a frame (Robolectric's own
     * scheduler is a no-op). The test runs one request after each frame it steps.
     */
    @Suppress("DEPRECATION")
    private class AfterFrame : androidx.compose.foundation.lazy.layout.PrefetchScheduler {
        private val queue = ArrayDeque<androidx.compose.foundation.lazy.layout.PrefetchRequest>()
        private val slot = object : androidx.compose.foundation.lazy.layout.PrefetchRequestScope { override fun availableTimeNanos() = 100_000_000L }   // a whole row in a slot: an unmarked request runs only when its average fits, and a row on this JVM can take longer than a device frame (8 ms here failed when the machine was loaded: frame 38, nine rows)
        override fun schedulePrefetch(prefetchRequest: androidx.compose.foundation.lazy.layout.PrefetchRequest) { queue.addLast(prefetchRequest) }
        fun runOne() { val r = queue.removeFirstOrNull() ?: return; if (with(r) { slot.execute() }) queue.addFirst(r) }
    }
    private val prefetch = AfterFrame()

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @org.junit.Before fun scheduler() { ai.teemoon.app.JumpPrefetch.schedulerForTests = prefetch }
    @org.junit.After fun noScheduler() { ai.teemoon.app.JumpPrefetch.schedulerForTests = null }

    private fun oneFrame() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame()
        prefetch.runOne(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { oneFrame(); t += 16 }
    }

    private fun panelTop() = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).getBoundsInRoot().top.value
    /** Every laid-out line of text in the transcript by its text, and its top in px (the list's own scroll range is an estimate, so movement is read off the rows). */
    private fun lines(): Map<String, Float> = rule.onAllNodes(androidx.compose.ui.test.hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.layoutInfo.isPlaced }   // a row composed ahead (JumpPrefetch) is in the tree before it is laid out
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { Regex("^(question \\d|Reply \\d|reply \\d|## reply)").containsMatchIn(it) }?.let { it to n.boundsInRoot.top } }.toMap()

    /**
     * The far jump composes at most one row a frame (the Pixel 10 Pro, 2026-12-04, JumpCharacterJankTest: the snap's frame took
     * 260-313 ms on the UI thread and a frame mid-glide 92-105 ms). From the top of the 40-turn rich chat: the snap's rows are
     * composed ahead, one per frame, so the snap's frame and the glide's compose none; and the jump still lands the last row
     * on the composer after ONE glide of one screen from the snap (JumpToLatestScreenTest's contract, 67630d34).
     */
    @Test fun aFarJumpComposesAtMostOneRowAFrame() {
        val turns = 40
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val base = 1_770_000_000_000L
        vm.restore((0 until turns).map { i -> MessageEntity("m$i", "t1", if (i % 2 == 0) "user" else "assistant", content(i), base + i * 30_000L) })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.Themes.TEEMOON.copy(character = null)) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "long thread", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        step(2_200)
        // The jump twice: the second runs on the prefetch's own measurements of the first (an unmarked request waits for a slot
        // its average fits, so a scheduler that hands out less than a row takes never composes the rows ahead: the jump then
        // waits out its 0.6 s and snaps the old way, nine rows in a frame)
        fun jumpFromTheTop(round: Int) {
            // up to the top a few screens at a time, as a reader gets there: the end's rows have left composition
            for (i in listOf(32, 24, 16, 8, 0)) { rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performScrollToIndex(i); step(300) }
            step(500)
            val viewport = rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.height
            val rows = ArrayList<Int>(); val ms = ArrayList<Long>(); val moved = ArrayList<Float?>()
            var seen = lines()
            fun frame(work: () -> Unit) {
                val c0 = TranscriptRowCompositions.composed; val t0 = System.nanoTime()
                work()
                ms += (System.nanoTime() - t0) / 1_000_000; rows += TranscriptRowCompositions.composed - c0
                // how far the content moved up this frame, read off the lines on screen before and after; null when none is (the snap)
                val now = lines(); moved += seen.keys.filter { it in now }.maxOfOrNull { seen.getValue(it) - now.getValue(it) }; seen = now   // the largest: a line clipped at the top reads less
            }
            val button = rule.onAllNodesWithTag("chat.jumpToLatest", useUnmergedTree = true)[0]
            frame { button.performClick() }
            repeat(120) { frame { oneFrame() } }
            println("aFarJumpComposesAtMostOneRowAFrame jump $round: rows composed per frame ${rows.joinToString(",")}; ms ${ms.joinToString(",")}; moved px ${moved.joinToString(",") { it?.let { "%.0f".format(it) } ?: "snap" }}")
            assertTrue("jump $round: a frame composed ${rows.max()} rows (frame ${rows.indexOf(rows.max())}): the jump composes at most one a frame", rows.max() <= 1)
            // one snap (no line on screen both before and after it), then one glide of one screen that only moves forward
            val snap = moved.indexOfFirst { it == null }
            assertTrue("no snap: ${moved.joinToString(",")}", snap >= 0)
            val glide = moved.drop(snap + 1)
            assertTrue("a second jump after the snap: ${glide.joinToString(",")}", glide.all { it != null })
            assertTrue("the glide moved back: ${glide.joinToString(",")}", glide.all { it!! >= -0.5f })
            assertEquals("the glide's travel is one screen", viewport, glide.sumOf { it!!.toDouble() }.toFloat(), 2f * rule.density.density)
            val end = rule.onAllNodesWithText("reply 39", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom } / rule.density.density
            val last = rule.onAllNodesWithText("a last one that wraps", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.bottom / rule.density.density } ?: end
            assertTrue("the last row ends ${panelTop() - last} dp above the panel", last <= panelTop() + 0.6f && panelTop() - last < 120f)
        }
        jumpFromTheTop(1)
        jumpFromTheTop(2)
    }
}
