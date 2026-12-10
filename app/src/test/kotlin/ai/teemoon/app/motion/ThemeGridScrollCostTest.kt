// The appearance grid under a fling (perf/120-theme-grid-scroll, the maintainer 2026-12-08 on the Pixel: "Setting appearance themes
// is not smoothly scrolling"). Each cell is the real ChatScreen in its theme (ThemeMiniChat): a transcript under the
// edge host's blurs (ComposerEdgeBlur), the title bar and the composer's glass. A scroll frame should only move them:
// nothing under a mini chat composes, and the edge hosts draw and record nothing. Every frame is drawn (Robolectric draws
// the window only when asked: a capture per frame, as IdlePerFrameTest does). Robolectric, the motion JVM.
@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)

package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.AppearanceSettingsScreen
import ai.teemoon.app.ComposerEdgeHostDraws
import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.MiniChatRaster
import ai.teemoon.app.MotionReadout
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.Themes
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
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
class ThemeGridScrollCostTest {
    @get:Rule val rule = createComposeRule()

    @Before fun asTheAppRuns() { MotionReadout.on = false; MiniChatRaster.enabled = true }
    @org.junit.After fun reset() { MiniChatRaster.enabled = true }

    private fun frame(): Int {
        rule.mainClock.advanceTimeBy(16)
        val b = rule.onRoot().captureToImage().asAndroidBitmap()
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return px.contentHashCode()
    }

    private fun offset(): Float = rule.onNodeWithTag("page.scroll").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()

    @Test fun aFlungGridComposesAndRedrawsNoMiniChatPerFrame() {
        val settings = AppSettings(InMemoryPrefs())
        rule.setContent {
            TeemoonTheme(theme = Themes.TEEMOON, dark = true) { Surface(color = TeemoonColors.groupedBackground) {
                AppearanceSettingsScreen(settings, onBack = {})
            } }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val r0 = MiniChatRaster.rasters
        // the pictures: each chat settled, still, drawn and recorded once
        for (i in 1..200) { if (MiniChatRaster.rasters - r0 >= Themes.all.size) break; frame() }
        assertEquals("pictures taken for the grid before the flings", Themes.all.size, MiniChatRaster.rasters - r0)
        val counts = CompositionCounts().also { Composer.setTracer(it) }
        var frames = 0; var moved = 0
        val ras0 = MiniChatRaster.rasters
        val draws0 = ComposerEdgeHostDraws.draws; val rec0 = ComposerEdgeHostDraws.records
        try {
            counts.on = true
            for (up in listOf(true, true, false, false)) {
                rule.onNodeWithTag("page.scroll").performTouchInput {
                    // a short flick from the middle: the fling runs on after the lift (a full swipe reaches the end in the gesture)
                    val dy = if (up) -40f else 40f
                    down(center); repeat(5) { advanceEventTime(8); moveBy(androidx.compose.ui.geometry.Offset(0f, dy)) }; up()
                }
                var last = offset()
                val seen = ArrayList<Float>()
                repeat(FRAMES) { frame(); val o = offset(); seen += o; frames++; if (o != last) moved++; last = o }
                println("aFlungGridComposesAndRedrawsNoMiniChatPerFrame: ${if (up) "up" else "down"} offsets $seen")
            }
            counts.on = false
        } finally { Composer.setTracer(CompositionCounts.Off) }
        val chat = counts.of("ai.teemoon.app.ChatScreen")
        val mini = counts.of("ai.teemoon.app.ThemeMiniChat")
        val app = counts.runs.entries.filter { it.key.startsWith("ai.teemoon.") && !it.key.contains(".<get-") }.sumOf { it.value }
        val all = counts.runs.values.sum()
        val draws = ComposerEdgeHostDraws.draws - draws0; val rec = ComposerEdgeHostDraws.records - rec0
        println("aFlungGridComposesAndRedrawsNoMiniChatPerFrame: $frames frames ($moved moved): compositions all $all (${all.toDouble() / frames}/frame), " +
            "app $app, ThemeMiniChat $mini, ChatScreen $chat; edge host draws $draws (${draws.toDouble() / frames}/frame), layer records $rec (${rec.toDouble() / frames}/frame)\n${counts.top(20)}")
        assertTrue("the grid did not scroll ($moved of $frames frames moved): the check measures nothing", moved >= 8)
        assertEquals("ChatScreen composed $chat times over $frames scroll frames", 0, chat)
        assertEquals("mini chats composed $mini times over $frames scroll frames", 0, mini)
        // the cost that was there (eab9bb56: 630 draws, 5670 layer records over 120 frames): each mini chat's ground reads its
        // position in the root in the draw phase (themePattern), so every scroll frame re-ran its draw and the edge host under
        // it re-recorded its picture and its blur layers. A picture of a chat is drawn once and then moved.
        assertEquals("mini chats re-pictured ${MiniChatRaster.rasters - ras0} times over $frames scroll frames", 0, MiniChatRaster.rasters - ras0)
        assertEquals("the mini chats' edge hosts drew $draws times over $frames scroll frames", 0, draws)
        assertEquals("the mini chats' edge layers were re-recorded $rec times over $frames scroll frames", 0, rec)
    }

    /**
     * One picture per mini chat, as large as the live chat. Pixel for pixel is the device's check (ThemeGridScrollJankTest.
     * thePicturesAreTheLiveChats): here the picture is taken through Robolectric's capture, which draws the edge host's
     * RenderEffect blurs as sharp copies (a doubled bubble edge under the title),
     * so the count of differing pixels is logged, not held.
     */
    @Test fun thePicturesAreTheLiveChats() {
        val settings = AppSettings(InMemoryPrefs())
        var live by androidx.compose.runtime.mutableStateOf(true)
        MiniChatRaster.enabled = false
        rule.setContent {
            TeemoonTheme(theme = Themes.TEEMOON, dark = true) { Surface(color = TeemoonColors.groupedBackground) {
                androidx.compose.runtime.key(live) { AppearanceSettingsScreen(settings, onBack = {}) }
            } }
        }
        rule.waitForIdle()
        fun grid() = rule.onNodeWithTag("appearance.theme").captureToImage().asAndroidBitmap()
        val a = grid()
        val r0 = MiniChatRaster.rasters
        MiniChatRaster.enabled = true; live = false
        rule.waitForIdle()
        for (i in 1..200) { if (MiniChatRaster.rasters - r0 >= Themes.all.size) break; grid(); rule.mainClock.advanceTimeBy(16); rule.waitForIdle() }   // each chat settled, still, drawn and pictured
        val pictures = MiniChatRaster.rasters - r0
        val b = grid()
        assertEquals("the grid's size", a.width to a.height, b.width to b.height)
        val pa = IntArray(a.width * a.height); a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        val pb = IntArray(b.width * b.height); b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        val diff = pa.indices.count { pa[it] != pb[it] }
        fun ch(c: Int, k: Int) = (c shr k) and 0xff
        val maxDelta = pa.indices.maxOf { i -> listOf(0, 8, 16, 24).maxOf { k -> kotlin.math.abs(ch(pa[i], k) - ch(pb[i], k)) } }
        val over8 = pa.indices.count { i -> listOf(0, 8, 16, 24).any { k -> kotlin.math.abs(ch(pa[i], k) - ch(pb[i], k)) > 8 } }
        val stills = java.io.File("build/theme-grid-stills").apply { mkdirs() }
        for ((n, bm) in listOf("live" to a, "picture" to b)) java.io.File(stills, "$n.png").outputStream().use { bm.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        println("thePicturesAreTheLiveChats: max channel delta $maxDelta, pixels off by more than 8: $over8")
        println("thePicturesAreTheLiveChats: $pictures pictures; ${diff} of ${pa.size} grid pixels differ from the live chats")
        assertEquals("pictures taken for the visible grid", Themes.all.size, pictures)
    }

    companion object { const val FRAMES = 30 }
}
