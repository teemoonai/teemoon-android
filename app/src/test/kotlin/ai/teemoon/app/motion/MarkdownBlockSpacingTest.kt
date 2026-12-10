// The reply's block gaps, measured as laid out (Robolectric: the motion package's own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.MarkdownBody
import ai.teemoon.app.TeemoonTheme
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * iOS draws replies with Textual, whose blocks keep CSS-style margins that collapse to the larger of the two
 * (BlockVStack; teemoon MarkdownStreamSplitter.spacingEm, release/1.1.2): a paragraph or a list 0.8 em above, a heading
 * 1.6 above and 0.8 below, a code block 0.88 above; list items 0.25 em apart. android put ~4 dp between paragraphs (the
 * renderer's 2 dp a side), so "Japan." ran into "A few notes:" (pm 2026-11-28, the reply-line-clip probe). Body is 17 sp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class MarkdownBlockSpacingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reply = "First paragraph ends here.\n\nSecond paragraph leads the list:\n\n- item one\n- item two\n\nAfter the list.\n\n## A heading\n\nUnder the heading."

    private fun gap(above: String, below: String): Dp {
        val a = rule.onNodeWithText(above, substring = true).getUnclippedBoundsInRoot()
        val b = rule.onNodeWithText(below, substring = true).getUnclippedBoundsInRoot()
        return b.top - a.bottom
    }

    @Test fun blocksKeepIosGaps() {
        rule.setContent { TeemoonTheme(dark = true) { Box(Modifier.width(360.dp)) { MarkdownBody(reply, streaming = false) } } }
        val em = 17f
        assertEquals("paragraph → paragraph", 0.8f * em, gap("First paragraph", "Second paragraph").value, 1f)
        assertEquals("paragraph → list", 0.8f * em, gap("Second paragraph", "item one").value, 1f)
        assertEquals("item → item", 0.25f * em, gap("item one", "item two").value, 1f)
        assertEquals("list → paragraph", 0.8f * em, gap("item two", "After the list").value, 1f)
        assertEquals("paragraph → heading", 1.6f * em, gap("After the list", "A heading").value, 1f)
        assertEquals("heading → paragraph", 0.8f * em, gap("A heading", "Under the heading").value, 1f)
    }
}
