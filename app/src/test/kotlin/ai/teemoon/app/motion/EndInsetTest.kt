// The maintainer 2026-12-03, on the iPhone build: "Is there too much vertical padding at the end?" (iOS measured ~127 pt from the last
// line to the composer against ~55 pt of visible character). pm's rule for both apps: at the end of a chat, the gap from the
// last line's bottom to the composer's top edge is the character's visible height above the composer + 12dp; with no visible
// character, 16dp. Every shown theme, font 1.0 and 2.0, keyboard down and up (260 and 340dp), a long chat resting at its end.
// Sizes come from positionInRoot and the laid-out size, never the clipped boundsInRoot. The table is printed.
//
// The rule is for a chat whose content overflows its room, resting at its end: every measured case also holds that the
// transcript is scrolled (its scroll range's value above 0), so a case that drifted to the top fails as that, not as a gap.
// (The phase-A slack, chat.slack, is laid out here too, hundreds of dp of it, but BELOW the composer's edge: the reader at
// the end can scroll into it. Its size alone does not tell the two states apart; where the list is does.) The one-exchange
// chat (the smoke tour's "lisbon weekend plan") is the other state: the prompt pinned at the top, the list not scrolled, the
// reply growing into reserved room under it (as on iOS and in the Claude iOS and ChatGPT apps). theOneExchangeChatGrowsIntoReservedRoom
// measures it for pm and holds only that it IS that state; the end rule is not applied there (49a9d250's tour applied it,
// and failed every theme).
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
class EndInsetTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.\n\n" +
        "The phone checks a signed report from the hardware before it sends anything, and the lock in the title is that check's result."
    private val lastReply = "In one line: the hardware proves what runs, and the phone checks it before it sends anything. That is the end of this chat."
    private data class Case(val theme: ThemeSpec, val scale: Float, val empty: Boolean, val n: Int, val oneExchange: Boolean = false)
    /** The smoke tour's fixture (FakeSseServer, lines = 3): its three paragraphs, word for word. */
    private val tourWords = ("attestation quote enclave measurement provenance transcript verifier ledger " +
        "signature manifest artifact digest revision endpoint gateway registry policy").split(" ")
    private val tourReply = (0 until 3).joinToString("\n\n") { i -> "Paragraph $i: " + (0 until 12).joinToString(" ") { j -> tourWords[(i * 7 + j * 3) % tourWords.size] + "-$i$j" } + "." }
    private var case by mutableStateOf<Case?>(null)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, scale: Float, empty: Boolean, oneExchange: Boolean = false) {
        if (n == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                val c = case ?: return@setContent
                key(c.n) {
                    val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        val now = 1_756_900_000_000L
                        restore(if (c.empty) emptyList() else if (c.oneExchange) listOf(MessageEntity("u0", "t1", "user", "plan a long weekend in lisbon", now),
                            MessageEntity("a0", "t1", "assistant", tourReply, now + 1_000)) else (0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
                            MessageEntity("a$i", "t1", "assistant", if (i == 11) lastReply else reply, now + i * 2_000 + 1_000)) })
                    } }
                    TeemoonTheme(theme = c.theme) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = if (c.oneExchange) "lisbon weekend plan" else "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, scale, empty, ++n, oneExchange) }
        step(3_300)   // past the open's landing window: the chat rests at its end
    }

    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun SemanticsNode.box() = layoutInfo.coordinates.let { c -> Rect(c.positionInRoot(), c.size.toSize()) }
    private fun art(theme: ThemeSpec) = rule.onAllNodes(androidx.compose.ui.test.hasTestTag(if (theme.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
    private fun surface(theme: ThemeSpec) = node(if (theme.layout == ThemeLayout.POSTER) "poster.composer" else "chat.panel")
    /** The last line: the bottom of the last reply's text, as laid out. */
    /** How far the transcript is scrolled (px, its scroll range's value): 0 at the top. */
    private fun scrolled() = rule.onNodeWithTag("chat.transcript").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
    /** The reserved room under the reply (dp); null when the list's last row is not laid out. */
    private fun slackDp() = rule.onAllNodes(androidx.compose.ui.test.hasTestTag("chat.slack"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { it.size.height / rule.density.density }
    private fun lastLine() = rule.onAllNodesWithText("That is the end of this chat", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.box().bottom }

    @Test fun theEndGapIsTheCharactersVisibleHeightPlusTwelve() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (theme in Themes.all) for (scale in listOf(1f, 2f)) for (kb in listOf(0f, 260f, 340f)) {
            show(theme, scale, empty = false)
            if (kb > 0f) { val k = ScriptedKeyboard(rule.activity, heightDp = kb); k.show(atMs = -1_000); k.apply(0); step(600) }
            try {
                val d = rule.density.density
                val edge = surface(theme).box().top
                val visible = art(theme)?.box()?.let { ((edge - it.top) / d).coerceAtLeast(0f) } ?: 0f
                val gap = (edge - lastLine()) / d
                val want = if (visible > 0.5f) visible + 12f else 16f
                val where = "${theme.name} ${scale}× ${if (kb > 0f) "keyboard ${kb.toInt()}dp" else "keyboard down"}"
                if (scrolled() < 1f) failures += "$where: the transcript is not scrolled (${scrolled()} px): the chat does not overflow its room, and the rule is not measured here"
                table += "$where: gap ${"%.1f".format(gap)} dp, visible ${"%.1f".format(visible)} dp, wants ${"%.1f".format(want)}"
                if (kotlin.math.abs(gap - want) > 1f) failures += "$where: the last line ends ${"%.1f".format(gap)} dp above the composer, wants ${"%.1f".format(want)} (visible ${"%.1f".format(visible)} + 12)"
            } finally { if (kb > 0f) { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(400) } }
        }
        println("theEndGapIsTheCharactersVisibleHeightPlusTwelve:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
    /**
     * The one-exchange chat as the smoke tour leaves it (its fixture, the keyboard down), on the Pixel 10 Pro's screen size
     * (411 × 918 dp): reserved room under the reply, the list not scrolled — the state the end rule does not hold. The
     * table is the JVM's (its fonts and a restored chat, not a sent one: teemoon reads ~394 dp here against the Pixel's
     * 259); the device's numbers are SmokeTourTest's log line for each theme ("the chat fits its room").
     */
    @Config(qualifiers = "w411dp-h918dp-420dpi")
    @Test fun theOneExchangeChatGrowsIntoReservedRoom() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (theme in Themes.all) {
            show(theme, 1f, empty = false, oneExchange = true)
            val d = rule.density.density
            val edge = surface(theme).box().top
            val visible = art(theme)?.box()?.let { ((edge - it.top) / d).coerceAtLeast(0f) } ?: 0f
            val last = rule.onAllNodesWithText("Paragraph 2:", substring = true, useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.box().bottom }
            val gap = (edge - last) / d; val slack = slackDp(); val top = scrolled()
            table += "${theme.name}: gap ${"%.1f".format(gap)} dp, slack ${slack?.let { "%.1f".format(it) }} dp, scrolled ${"%.0f".format(top)} px, visible ${"%.1f".format(visible)} dp, the end rule would want ${"%.1f".format(if (visible > 0.5f) visible + 12f else 16f)}"
            if (slack == null || slack <= 0.5f || top >= 1f) failures += "${theme.name}: the one-exchange chat is not the reserved-room state (slack $slack dp, scrolled $top px)"
        }
        println("theOneExchangeChatGrowsIntoReservedRoom:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
