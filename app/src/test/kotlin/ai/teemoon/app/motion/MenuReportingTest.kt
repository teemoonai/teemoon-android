// Menus over the chat report themselves (ReportMenu; final lows, L1/L2), on the JVM with Robolectric: open while shown,
// closed when dismissed OR when they leave the composition with the menu up — the LaunchedEffect it replaced left the
// chat "covered" for good when a row scrolled away or the chat was left with a menu open.
package ai.teemoon.app.motion

import ai.teemoon.app.ReportMenu
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.UserBubble
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class MenuReportingTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aMenuLeavingTheCompositionWhileOpenReportsClosed() {
        var count = 0
        var show by mutableStateOf(true)
        var open by mutableStateOf(false)
        rule.setContent { if (show) ReportMenu(open) { o -> count += if (o) 1 else -1 } }
        rule.runOnIdle { open = true }
        rule.runOnIdle { assertEquals(1, count) }
        rule.runOnIdle { open = false }
        rule.runOnIdle { assertEquals("dismissed", 0, count) }
        rule.runOnIdle { open = true }
        rule.runOnIdle { show = false }   // the row scrolls away, the chat is left: the menu goes with it, open
        rule.runOnIdle { assertEquals("never stuck open", 0, count) }
    }

    @Test fun aUserBubblesCopyMenuReportsOpenAndClosed() {
        val seen = mutableListOf<Boolean>()
        var show by mutableStateOf(true)
        rule.setContent { TeemoonTheme(dark = true) { if (show) UserBubble("a question", onCopy = {}, onMenu = { seen += it }) } }
        rule.onNodeWithText("a question").performTouchInput { longClick() }
        rule.runOnIdle { assertEquals(listOf(true), seen) }
        rule.runOnIdle { show = false }
        rule.runOnIdle { assertEquals(listOf(true, false), seen) }
    }
}
