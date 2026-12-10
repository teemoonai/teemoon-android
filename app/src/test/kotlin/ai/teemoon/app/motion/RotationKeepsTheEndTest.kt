// Turning the phone with the keyboard up (2026-12-06, RotationJourneysTest#rotatingWithTheKeyboardUpHoldsTheKeyboardAndThePlace,
// red 4 of 4 on the teemoon AVD): a reader at the chat's end, keyboard up, turns to landscape and back, and the reply's last
// line came back 242 px lower, under the composer. MainActivity handles the rotation itself (configChanges), so nothing is
// recreated: the same list state sees its width change, every row reflow, and the room shrink and grow again. The list holds
// its FIRST row through all of it; the keyboard-room collector scrolls back what the room loses, never what it gains. So the
// landscape room's loss was scrolled on and never given back, and the narrower portrait rows grew below the held first row.
//
// The JVM has no rotation: the chat is hosted in a box whose size is the window's, portrait or landscape, and the keyboard is
// ScriptedKeyboard's inset, as KeyboardReopenTest plays it. The device test is the red one; this pins the same mechanism.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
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
class RotationKeepsTheEndTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.\n\n" +
        "The phone checks a signed report from the hardware before it sends anything, and the lock in the title is that check's result."
    private val lastReply = "In one line: the hardware proves what runs, and the phone checks it before it sends anything. That is the end of this chat, " +
        "and it runs on for a few lines so that a wider screen folds it into fewer of them than a narrow one does."
    private data class Case(val theme: ThemeSpec, val n: Int)
    private var case by mutableStateOf<Case?>(null)
    private var landscape by mutableStateOf(false)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec) {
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
                    // the window, turned: the box is what the activity's window would be, the same composition throughout
                    Box(Modifier.requiredSize(if (landscape) 915.dp else 412.dp, if (landscape) 412.dp else 915.dp)) {
                        TeemoonTheme(theme = c.theme) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { landscape = false; case = Case(theme, ++n) }
        step(3_300)   // past the open's landing window: the chat rests at its end
    }

    private fun surfaceTop(theme: ThemeSpec) =
        rule.onNodeWithTag(if (theme.layout == ThemeLayout.POSTER) "poster.composer" else "chat.panel", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun lastBottom(): Float? = rule.onAllNodesWithText("That is the end of this chat", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.bottom }

    /** Keyboard up at the end, turned to landscape (the keyboard there at its landscape height) and back: the last line is where it was. */
    @Test fun turningWithTheKeyboardUpKeepsTheEnd() {
        val failures = ArrayList<String>()
        for (theme in listOf(Themes.TEEMOON, Themes.MOCHI)) for (slide in listOf(false, true)) {
            show(theme)
            val where = "${theme.name} ${if (slide) "sliding" else "landing"}"
            val k = ScriptedKeyboard(rule.activity, heightDp = 300f)
            try {
                if (slide) { k.show(atMs = 0); for (ms in 0L..400L step 16) { k.apply(ms); step(16) } } else { k.show(atMs = -1_000); k.apply(0) }
                step(600)
                val before = lastBottom(); val edge = surfaceTop(theme)
                if (before == null || before > edge) { failures += "$where: not at the end before the turn (last line $before px, composer $edge px)"; continue }
                // the turn: the window's size flips in one frame, and the keyboard takes its landscape height (the AVD's: most of it)
                rule.runOnIdle { landscape = true }; step(32)
                ScriptedKeyboard(rule.activity, heightDp = LANDSCAPE_KEYBOARD_DP).apply { show(atMs = -1_000); apply(0) }; step(1_000)
                rule.runOnIdle { landscape = false }; step(32)
                ScriptedKeyboard(rule.activity, heightDp = 300f).apply { show(atMs = -1_000); apply(0) }; step(1_000)
                val after = lastBottom()
                if (after == null || kotlin.math.abs(after - before) > 2 * rule.density.density)
                    failures += "$where: the last line's bottom moved from $before px to $after px (composer top ${surfaceTop(theme)} px)"
            } finally { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); rule.runOnIdle { landscape = false }; step(600) }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // the AVD's landscape keyboard leaves the transcript no room at all (2-landscape.png: the composer right under the title)
    private companion object { const val LANDSCAPE_KEYBOARD_DP = 330f }
}
