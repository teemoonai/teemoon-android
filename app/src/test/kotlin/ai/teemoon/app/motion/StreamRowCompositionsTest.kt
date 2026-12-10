// android-only: the send glide's accumulation (2026-12-07). SendGlideJankTest's stub arm — no trust work at all — went 0.26% → 1.4%
// → 15% → 13% → 22% janky frames over five sends on the Pixel at 120 Hz, p50 7 → 15 ms: each send's frames cost more as the chat
// grew. The transcript's row lambda captured the screen's whole state, so every streamed partial recomposed EVERY row on screen,
// the earlier replies' markdown with them. Held here: a partial recomposes the streaming row alone. Robolectric with native
// graphics (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TranscriptRowCompositions
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.channels.Channel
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
class StreamRowCompositionsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Partials as the test hands them over, one a frame; the turn ends when the channel closes. */
    private class Handed(val partials: Channel<String>) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var last = ""
            for (p in partials) { last = p; onPartial(p) }
            return TurnResult(content = last)
        }
    }

    private fun oneFrame() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    private fun step(ms: Long) { var t = 0L; while (t < ms) { oneFrame(); t += 16 } }

    private fun reply(i: Int) = "## reply $i\n\nWhat to check, in order:\n\n1. **The quote** — fetch it with `attest --raw`.\n2. **The measurement** — compare `mrtd`.\n\n" + "Then the prose goes on. ".repeat(3)

    /** N earlier turns, then a send and 10 partials: the rows composed go up by about 10 (the streaming row), not 10 × the rows on screen. */
    @Test fun aPartialRecomposesTheStreamingRowAlone() {
        val partials = Channel<String>(Channel.UNLIMITED)
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, makeTransport = { _, _, _, _, _, _, _ -> Handed(partials) })
        val base = 1_770_000_000_000L
        vm.restore((0 until 6).map { i -> MessageEntity("m$i", "t1", if (i % 2 == 0) "user" else "assistant", if (i % 2 == 0) "question $i?" else reply(i), base + i * 30_000L) })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.Themes.TEEMOON.copy(character = null)) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "thread", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        step(1_500)
        rule.runOnIdle { vm.send("one more?") }
        val text = StringBuilder("The answer starts")
        partials.trySend(text.toString()); step(1_000)   // the send's glide and its first text, settled
        val c0 = TranscriptRowCompositions.composed
        repeat(10) { text.append(" and goes on"); partials.trySend(text.toString()); repeat(4) { oneFrame() } }   // one partial every ~4 frames, as at 120 Hz and 33 ms
        val composed = TranscriptRowCompositions.composed - c0
        partials.close(); step(500)
        println("[sendglide] rows composed over 10 partials: $composed")
        assertTrue("10 partials composed $composed rows: each partial recomposes the streaming row only, not every row on screen", composed <= 12)
    }
}
