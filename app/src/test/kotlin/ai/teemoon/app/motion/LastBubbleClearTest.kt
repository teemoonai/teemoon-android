// The maintainer 2026-12-03 (Pixel smoke tour), pm's call: the character keeps its size; what is wrong is the transcript's last bubble
// under it. The composer block reserves the character's visible height and the list keeps LIST_GAP (8dp) over it, so at the
// end of a chat the last reply rests clear of the character. Every shown character, font 1.0 and 2.0, keyboard down and up, an
// empty and a long chat: the last reply (a long chat) or the empty chat's moon is never under the character's drawn part
// (its box above the composer's edge, lifted by the idle's top, and by the beckon's hop while the jump is offered).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.JUMP_TO_LATEST_LABEL
import ai.teemoon.app.JumpReactions
import ai.teemoon.app.MascotMotion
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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
class LastBubbleClearTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.\n\n" +
        "The phone checks a signed report from the hardware before it sends anything, and the lock in the title is that check's result."
    private val lastReply = "In one line: the hardware proves what runs, and the phone checks it before it sends anything. That is the end of this chat."
    private data class Case(val theme: ThemeSpec, val scale: Float, val empty: Boolean, val n: Int)
    private var case by mutableStateOf<Case?>(null)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, scale: Float, empty: Boolean) {
        if (n == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                val c = case ?: return@setContent
                key(c.n) {
                    val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        val now = 1_756_900_000_000L
                        restore(if (c.empty) emptyList() else (0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
                            MessageEntity("a$i", "t1", "assistant", if (i == 11) lastReply else reply, now + i * 2_000 + 1_000)) })
                    } }
                    TeemoonTheme(theme = c.theme) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, scale, empty, ++n) }
        step(3_300)   // past the open's landing window: the chat rests at its end
    }

    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun SemanticsNode.box() = layoutInfo.coordinates.let { c -> Rect(c.positionInRoot(), c.size.toSize()) }
    private fun art(theme: ThemeSpec) = node(if (theme.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art")
    private fun surface(theme: ThemeSpec) = node(if (theme.layout == ThemeLayout.POSTER) "poster.composer" else "chat.panel")
    private fun jumpOffered() = node("chat.jumpCharacter").config.getOrNull(SemanticsProperties.ContentDescription) == listOf(JUMP_TO_LATEST_LABEL)

    /** The character's drawn part: its box above the edge, lifted by the idle's top and, while it beckons, the hop. */
    private fun drawn(theme: ThemeSpec): Rect {
        val d = rule.density.density; val box = art(theme).box(); val edge = surface(theme).boundsInRoot.top
        val lift = 2 * MascotMotion.BOB.value * d + (if (jumpOffered()) JumpReactions.BECKON_HOP * box.height else 0f)
        return Rect(box.left, box.top - lift, box.right, minOf(box.bottom, edge))
    }

    /** What must stay clear of the character: the last reply's laid-out lines (a long chat), the empty chat's moon. */
    private fun last(empty: Boolean): List<Rect> =
        if (empty) rule.onAllNodesWithTag("chat.moon", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        else rule.onAllNodesWithText("That is the end of this chat", substring = true, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }

    @Test fun theLastBubbleIsNeverUnderTheCharacter() {
        val failures = ArrayList<String>()
        for (theme in Themes.all) for (scale in listOf(1f, 2f)) for (empty in listOf(false, true)) for (ime in listOf(false, true)) {
            show(theme, scale, empty)
            val k = ScriptedKeyboard(rule.activity, heightDp = 300f)
            if (ime) { k.show(atMs = 0); for (ms in 0L..400L step 16) { k.apply(ms); step(16) }; step(600) }
            try {
                val where = "${theme.name} ${scale}× ${if (empty) "empty" else "long"} ${if (ime) "keyboard up" else "keyboard down"}"
                val c = drawn(theme); val lines = last(empty)
                if (!empty && lines.isEmpty()) { failures += "$where: the last reply is not laid out"; continue }
                val edge = surface(theme).boundsInRoot.top
                if (!empty && lines.none { it.bottom <= edge }) failures += "$where: the last reply is behind the composer (its bottom ${lines.maxOf { it.bottom }} px, the edge $edge px)"
                for (r in lines) if (r.overlaps(c)) failures += "$where: ${if (empty) "the moon" else "the last reply"} $r is under the character $c"
            } finally { if (ime) { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(400) } }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
