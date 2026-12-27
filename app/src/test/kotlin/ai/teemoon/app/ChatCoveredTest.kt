// The chat's "covered" decision (ChatScreen's ChatCovered.of), pure on the JVM (final lows, 8): an ask that can't be seen
// is declined to the unsent row (ChatViewModel.chatCovered).
package ai.teemoon.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCoveredTest {
    private fun of(resumed: Boolean = true, sheets: Boolean = false, menus: Int = 0, alert: Boolean = false, ask: Boolean = false) =
        ChatCovered.of(resumed, sheets, menus, alert, ask)

    @Test fun nothingOverTheChatIsUncovered() = assertFalse(of())
    @Test fun theAppInTheBackgroundCovers() = assertTrue(of(resumed = false))
    @Test fun aSheetOrDialogCovers() = assertTrue(of(sheets = true))
    @Test fun anyMenuCovers() { assertTrue(of(menus = 1)); assertTrue(of(menus = 2)) }
    @Test fun aRootAlertCovers() = assertTrue(of(alert = true))
    /** The ask sets the gate itself: its own alert is what is being asked, never what covers it. */
    @Test fun theAsksOwnAlertDoesNotCover() = assertFalse(of(alert = true, ask = true))
    @Test fun anAskUnderASheetIsCovered() = assertTrue(of(sheets = true, ask = true))
}
