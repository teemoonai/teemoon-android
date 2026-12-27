// The idle is drawn, not composed (fix/120-idle-per-frame, 2026-12-02). After the idle went on at all times (63564b7f), the
// Pixel smoke on 9529634e lost two touches: the wheel's long press (cloud sheep, dark; the wheel is retired for the row) and an appearance-grid tap (coconut
// can, light). The bob, the beckon's hop and the reaction's progress were read in composition, so the character recomposed
// every frame and rewrote its semantics every frame (pose, bob), which with accessibility on (TalkBack, or the
// instrumentation's UiAutomation) is accessibility work every frame; and each of the grid's fifteen miniatures idled too.
// Here, as the app runs (MotionReadout off): the character composes no more while it idles, the semantics tree holds still
// frame to frame, and the grid's miniatures do not idle. Robolectric, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.AppearanceSettingsScreen
import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.JumpCharacterCompositions
import ai.teemoon.app.JumpCharacterIdle
import ai.teemoon.app.MotionReadout
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeRowHostDraws
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class IdlePerFrameTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }

    @Before fun asTheAppRuns() { MotionReadout.on = false }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    /**
     * Every node's id, bounds and properties, in tree order, in the merged tree: what an accessibility service is told
     * about. (The drawing's own layer moves every frame, inside the art's clearAndSetSemantics: those nodes are not in it.)
     */
    private fun tree(): String {
        val out = StringBuilder()
        fun walk(n: SemanticsNode, depth: Int) {
            out.append(" ".repeat(depth)).append(n.id).append(' ').append(n.boundsInRoot).append(' ')
                .append(n.config.joinToString(";") { "${it.key.name}=${it.value}" }).append('\n')
            n.children.forEach { walk(it, depth + 1) }
        }
        rule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes().forEach { walk(it, 0) }
        return out.toString()
    }

    @Test fun theIdlingCharacterDoesNotRecomposePerFrame() {
        for (t in listOf(Themes.TEEMOON, Themes.MOCHI)) {   // a stander and a peeker
            c.open(t)
            step(500)
            val before = JumpCharacterCompositions.count
            step(1_000)
            val idling = rule.onAllNodes(SemanticsMatcher.expectValue(JumpCharacterIdle, true), useUnmergedTree = true).fetchSemanticsNodes().size
            assertEquals("${t.name}: the character idles", 1, idling)
            val per = JumpCharacterCompositions.count - before
            assertTrue("${t.name}: the character composed $per times in 1 s of idle (~60 is once a frame)", per <= 2)
        }
    }

    @Test fun theSemanticsTreeHoldsStillWhileTheCharacterIdles() {
        c.open(Themes.TEEMOON)
        step(500)
        val first = tree()
        val changed = ArrayList<Int>(); var what = ""
        for (frame in 1..60) { step(16); val now = tree(); if (now != first) { changed += frame
            if (what.isEmpty()) what = (now.lines() - first.lines().toSet()).take(3).joinToString("\n") } }
        assertTrue("the semantics tree changed on ${changed.size} of 60 idle frames (first at ${changed.firstOrNull()}):\n$what", changed.isEmpty())
    }

    @Test fun theGridsMiniaturesDoNotIdle() {
        val settings = AppSettings(InMemoryPrefs())
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = Themes.TEEMOON, dark = true) { Surface(color = TeemoonColors.groupedBackground) {
            AppearanceSettingsScreen(settings, onBack = {})
        } } }
        step(1_000)
        val arts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(JumpCharacterIdle), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("the grid's miniatures draw their characters (${arts.size})", arts.size >= 2)
        assertEquals("a miniature idles", 0, arts.count { it.config[JumpCharacterIdle] })
        val before = JumpCharacterCompositions.count
        step(1_000)
        val per = JumpCharacterCompositions.count - before
        assertTrue("the grid's characters composed $per times in 1 s", per <= 2)
    }
    /**
     * The row's host (ThemeRow.kt) records the app into the crossfade's layer only for a picture: once per re-theme (review
     * 2026-12-03, as iOS: one snapshot per re-theme, faded over 0.2 s). Otherwise the app draws straight through,
     * as before the row (49a9d250 recorded the whole app into the layer on every draw of the host, row or no row). Robolectric draws the window only
     * when asked, so each frame here is drawn by a capture. The host's own draw runs when the root is invalidated (the open,
     * a re-theme), not on the jump's frames: the list scrolls in its own layer. Both are counted, and no closed-row draw
     * records; then the row open: a slide to a slot records for its one picture, holding still records nothing more; and
     * closed again, nothing.
     */
    @Test fun theClosedRowRecordsNoLayerPerFrame() {
        fun drawFrames(ms: Long, every: Long = 48) { var t = 0L; while (t < ms) { step(every); rule.onRoot().captureToImage(); t += every } }
        val draws0 = ThemeRowHostDraws.draws; val records0 = ThemeRowHostDraws.records
        c.open(Themes.TEEMOON, exchanges = 12); rule.onRoot().captureToImage()
        rule.runOnIdle { c.switcher.step(1) }; step(400); rule.onRoot().captureToImage()   // a re-theme: the whole app redraws
        rule.onNodeWithTag("chat.transcript").performScrollToIndex(0); step(800); rule.onRoot().captureToImage()
        val beforeJump = ThemeRowHostDraws.draws
        rule.onNodeWithTag("chat.jumpCharacter", useUnmergedTree = true).performClick()
        drawFrames(1_000)
        val drew = ThemeRowHostDraws.draws - draws0; val recorded = ThemeRowHostDraws.records - records0
        println("theClosedRowRecordsNoLayerPerFrame: row closed: the host drew $drew times (${ThemeRowHostDraws.draws - beforeJump} of them over the jump's ~21 captured frames), recorded the layer $recorded times")
        assertTrue("the host drew $drew times: the check measures nothing", drew >= 2)
        assertEquals("the closed row recorded the app into its layer on $recorded of $drew draws", 0, recorded)
        // open: a re-theme records for its picture; held still, nothing more
        c.press(); drawFrames(300, every = 16)
        assertEquals("the row opening (no re-theme yet) recorded the layer", 0, ThemeRowHostDraws.records - records0)
        c.slide(3, settle = 0); drawFrames(400, every = 16)   // every frame drawn, as on a device: the picture is taken from a drawn one
        val open = ThemeRowHostDraws.records - records0
        drawFrames(500, every = 16)
        println("theClosedRowRecordsNoLayerPerFrame: one slide's re-theme recorded the layer $open times; held 0.5 s, ${ThemeRowHostDraws.records - records0 - open} more")
        assertTrue("the re-theme took no picture (recorded $open)", open in 1..2)
        assertEquals("held still, the open row recorded again", open, ThemeRowHostDraws.records - records0)
        c.slide(1); c.release()
        c.step(1_500); rule.onRoot().captureToImage()
        val after = ThemeRowHostDraws.records; val drawsAfter = ThemeRowHostDraws.draws
        rule.runOnIdle { c.switcher.step(1) }; step(400); rule.onRoot().captureToImage()
        assertTrue("closed again, the host did not draw", ThemeRowHostDraws.draws > drawsAfter)
        assertEquals("closed again, the row still records", after, ThemeRowHostDraws.records)
    }
}
