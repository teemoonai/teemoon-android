// The composer edge (the maintainer 2026-12-04 via pm; iOS's ComposerEdgeBlurTests, fix 6aa2bc9f): text stays fully sharp down to the composer's top,
// with no band above it, and runs on faint and blurred (7 dp under the ground's wash, 2026-12-05) in the margin under the panel. The band's start is a 1 dp marker the transcript's host lays
// (`chat.edgeBlurStart`), so the rule is read as geometry in the shipping ChatScreen: every shown theme, light and dark, font 1.0 and 2.0, keyboard
// down and up (260 and 340 dp). The marker is AT the panel's top (the poster layout's composer is its own surface), the last line of a chat resting at
// its end is above it, and with the keyboard down the margin under the panel is there to show text. The pixels (sharpness 1.00 above the panel, the
// margin's contrast) are the device's (SmokeTourTest.composerEdgeSharp) and ComposerEdgeMarginTest's blur model; Robolectric does not blur. On Android 10-11 and with the high-contrast stand-in for Reduce Transparency, the band is a solid fade: no marker.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.EdgeMode
import ai.teemoon.app.LocalEdgeModeOverride
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeLayout
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode


@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class ComposerEdgeBlurTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.\n\n" +
        "The phone checks a signed report from the hardware before it sends anything, and the lock in the title is that check's result."
    private val lastReply = "In one line: the hardware proves what runs, and the phone checks it before it sends anything. That is the end of this chat."
    private data class Case(val theme: ThemeSpec, val scale: Float, val mode: EdgeMode?, val n: Int, val dark: Boolean = true)
    private var case by mutableStateOf<Case?>(null)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, scale: Float, mode: EdgeMode? = null, dark: Boolean = true) {
        if (n == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                val c = case ?: return@setContent
                key(c.n) {
                    val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        val now = 1_756_900_000_000L
                        restore((0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
                            MessageEntity("a$i", "t1", "assistant", if (i == 11) lastReply else reply, now + i * 2_000 + 1_000)) })
                    } }
                    TeemoonTheme(theme = c.theme, dark = c.dark) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale), LocalEdgeModeOverride provides c.mode) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, scale, mode, ++n, dark) }
        step(3_300)   // past the open's landing window: the chat rests at its end
    }

    private fun SemanticsNode.box() = layoutInfo.coordinates.let { c -> Rect(c.positionInRoot(), c.size.toSize()) }
    private fun surface(theme: ThemeSpec) = rule.onNodeWithTag(if (theme.layout == ThemeLayout.POSTER) "poster.composer" else "chat.panel", useUnmergedTree = true).fetchSemanticsNode()
    private fun marker() = rule.onAllNodes(androidx.compose.ui.test.hasTestTag("chat.edgeBlurStart"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
    private fun lastLine() = rule.onAllNodesWithText("That is the end of this chat", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.box().bottom }

    /** The check: the band starts AT the composer's top, in every theme, light and dark, at both font scales, keyboard down and up; the last line is above it; keyboard down leaves the margin. */
    @Test fun textIsSharpToTheComposerTop_inEveryTheme() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (theme in Themes.all) for (dark in listOf(true, false)) for (scale in listOf(1f, 2f)) for (kb in listOf(0f, 260f, 340f)) {
            show(theme, scale, dark = dark)
            if (kb > 0f) { val k = ScriptedKeyboard(rule.activity, heightDp = kb); k.show(atMs = -1_000); k.apply(0); step(600) }
            try {
                val d = rule.density.density
                val where = "${theme.name} ${if (dark) "dark" else "light"} ${scale}× ${if (kb > 0f) "keyboard ${kb.toInt()}dp" else "keyboard down"}"
                val m = marker()
                if (m == null) { failures += "$where: no blur band (chat.edgeBlurStart)"; continue }
                val panel = surface(theme).box()
                val above = (panel.top - m.box().top) / d
                val gapToLast = (m.box().top - lastLine()) / d
                val margin = (rule.onRoot().fetchSemanticsNode().size.height - panel.bottom) / d
                table += "$where: the band starts ${"%.1f".format(above)} dp above the panel's top; the last line ends ${"%.1f".format(gapToLast)} dp above it; the margin under the panel is ${"%.1f".format(margin)} dp"
                if (kotlin.math.abs(above) > 0.6f) failures += "$where: the band starts ${"%.1f".format(above)} dp above the composer's top, wants 0 (nothing above the panel)"
                if (gapToLast < -0.6f) failures += "$where: the last line ends ${"%.1f".format(-gapToLast)} dp inside the band"
                if (kb == 0f && margin < 7f) failures += "$where: the margin under the panel is ${"%.1f".format(margin)} dp, there is none to show the text in"
            } finally { if (kb > 0f) { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(400) } }
        }
        println("textIsSharpToTheComposerTop_inEveryTheme:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** The fade (Android 10-11, the high-contrast stand-in): no blur band, the solid bottom edge stays. */
    @Test fun theFadeModeLaysNoBlurBand() {
        show(Themes.all.first(), 1f, mode = EdgeMode.SOLID)
        assertTrue("a blur band in the fade mode", marker() == null)
        assertTrue("the solid bottom edge is gone", rule.onAllNodes(androidx.compose.ui.test.hasTestTag("chat.bottomEdge"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }
}
