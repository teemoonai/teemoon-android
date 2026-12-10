// android-only: a finished reply that leaves the transcript's lazy list and comes back must not parse again (the Pixel,
// 2026-11-29: 229–257 ms from the "jump to top/bottom" tap to the first movement, the rows it crossed re-parsing).
// Leaving and re-entering composition is an `if` toggled here, which is what a LazyColumn item does to its content.
// Counted through MarkdownParseCache.parses. Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.MarkdownBody
import ai.teemoon.app.MarkdownParseCache
import ai.teemoon.app.TeemoonTheme
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class MarkdownReentryParseTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before fun setUp() = MarkdownParseCache.clear()

    private fun reply(tag: String) = "## Notes $tag\n\nA paragraph with **bold** and a [link](https://example.invalid).\n\n- one\n- two\n\n```\ncode $tag\n```\n\nThe end $tag."

    /** Shows [markdown], then takes it out of composition and back [times] times; the parses that cost. */
    private fun parsesOver(markdown: String, streaming: Boolean, times: Int): Int {
        var shown by mutableStateOf(true)
        val before = MarkdownParseCache.parses
        rule.setContent { TeemoonTheme(dark = true) { Box(Modifier.width(360.dp)) { if (shown) MarkdownBody(markdown, streaming = streaming) } } }
        rule.waitForIdle()
        repeat(times) {
            shown = false; rule.waitForIdle()
            shown = true; rule.waitForIdle()
        }
        rule.onNodeWithText("The end", substring = true).assertIsDisplayed()
        return MarkdownParseCache.parses - before
    }

    @Test fun settledReplyParsesOnceAcrossReentries() {
        assertEquals("a finished reply parses on its first appearance only", 1, parsesOver(reply("settled"), streaming = false, times = 3))
        assert(MarkdownParseCache.cached(reply("settled")))
    }

    @Test fun streamingReplyIsNeverServedFromTheCache() {
        val text = reply("streaming")
        // every appearance of a streaming reply parses in composition; nothing about it is stored
        assertEquals(4, parsesOver(text, streaming = true, times = 3))
        assertFalse(MarkdownParseCache.cached(text))
        assertEquals(0, MarkdownParseCache.size)
    }
}
