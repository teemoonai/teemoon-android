// pm 2026-12-05 (the maintainer: "the moon icon (and perhaps others) is still oversized when the keyboard is showing"): one size
// everywhere. The character draws its chat size on the empty chat too, so the first send no longer changes it (it eased
// 118/96 → 76/62 from 2026-12-03 to 12-05), and the keyboard never did (pm 2026-12-03). With the keyboard up (340dp, as a
// send is made), font 1.0 and 2.0, every shown theme: frame by frame from the send, the drawn size is the empty chat's,
// which is the chat's; and the newest turn is never under the drawing.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.LocalReduceMotion
import ai.teemoon.app.TeemoonTheme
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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
class FirstSendSizeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private data class Case(val theme: ThemeSpec, val scale: Float, val reduce: Boolean, val n: Int)
    private var case by mutableStateOf<Case?>(null)
    private var vm: ChatViewModel? = null
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, scale: Float, reduce: Boolean) {
        if (n == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                val c = case ?: return@setContent
                key(c.n) {
                    val v = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply { restore(emptyList()) } }
                    vm = v
                    TeemoonTheme(theme = c.theme) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale), LocalReduceMotion provides c.reduce) {
                            ChatScreen(focusOnEmpty = false, vm = v, title = "a new chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, scale, reduce, ++n) }
        step(3_300)
    }

    private fun box(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().layoutInfo.coordinates.let { c -> Rect(c.positionInRoot(), c.size.toSize()) }
    private fun art(theme: ThemeSpec) = box(if (theme.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art")

    @Test fun theFirstSendChangesNothingAndNeitherDoesTheKeyboard() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (theme in Themes.all) for (scale in listOf(1f, 2f)) {
            show(theme, scale, reduce = false)
            val d = rule.density.density
            val where = "${theme.name} ${scale}×"
            val chatSize = theme.characterSize()!!.value
            val k = ScriptedKeyboard(rule.activity, heightDp = 340f)
            try {
                val down = art(theme).height / d
                if (scale == 1f && kotlin.math.abs(down - chatSize) > 0.5f) failures += "$where: the empty chat draws $down dp, not the chat's $chatSize"
                k.show(atMs = -1_000); k.apply(0); step(600)
                val up = art(theme).height / d
                if (kotlin.math.abs(down - up) > 0.5f) failures += "$where: the empty chat's character is $down dp down, $up dp with the keyboard up"
                // the send: the thread's first turn arrives (the keyboard stays up)
                rule.runOnIdle { vm!!.restore(listOf(MessageEntity("u0", "t1", "user", "plan a long weekend in lisbon", 1_756_900_000_000L),
                    MessageEntity("a0", "t1", "assistant", "That is the end of this chat: three days, two neighbourhoods.", 1_756_900_001_000L))) }
                val sizes = ArrayList<Float>()
                repeat(40) {
                    step(16)
                    val a = art(theme); sizes += a.height / d
                    // the newest turn never under the drawing (its part above the composer's edge)
                    val edge = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
                    val drawn = Rect(a.left, a.top, a.right, minOf(a.bottom, edge))
                    for (r in rule.onAllNodesWithText("That is the end of this chat", substring = true, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot })
                        if (r.overlaps(drawn)) failures += "$where frame $it: the reply $r is under the character $drawn"
                }
                table += "$where: empty ${"%.1f".format(down)} dp (keyboard up ${"%.1f".format(up)}), then ${sizes.joinToString(" ") { "%.0f".format(it) }}"
                if (sizes.any { kotlin.math.abs(it - down) > 0.5f }) failures += "$where: the first send changes the size from $down dp: $sizes"
            } finally { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(400) }
        }
        println("theFirstSendChangesNothingAndNeitherDoesTheKeyboard:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
