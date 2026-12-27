//  (A2): the split at the Duo's unfolded size, driven through its own toggle — the fold folds and unfolds the list, it
// survives a saved-state restore (rotation, process death), the chat pane's reading gutter follows it, and the chat on a
// phone never sees a toggle. The scaffold is ListDetailPaneScaffold (DuoScaffold.kt); the rules are DuoLayout's.
package ai.teemoon.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-xhdpi", application = android.app.Application::class)
class DuoPanesTest {
    @get:Rule val rule = createComposeRule()

    private var gutter: Dp = (-1).dp
    private var toggleSeen: SidebarToggle? = null

    /** The chat pane as ChatScreen reads it: the toggle in its leading slot, the gutter it pads by. */
    @Composable private fun FakeChat() {
        val t = LocalSidebarToggle.current
        toggleSeen = t
        gutter = LocalReadingGutter.current
        Box(Modifier.fillMaxSize().testTag("chat")) {
            t?.let { CircleButton(it.glyph, it.label, it.onToggle, Modifier.testTag("chat.sidebarToggle")) }
        }
    }

    @Composable private fun Split() {
        val fold = rememberSaveable(saver = SidebarFold.saver) { SidebarFold() }
        TeemoonTheme(dark = true) {
            DuoPanes(fold, DuoLayout.split(951f, null), list = { Box(Modifier.fillMaxSize().testTag("list")) { Text("chats") } }, chat = { FakeChat() })
        }
    }

    @Test fun theToggleFoldsAndUnfoldsTheList() {
        rule.setContent { Split() }
        rule.onNodeWithTag("list").assertIsDisplayed()
        assertEquals("beside the 375 dp list the column is the pane less its edges", 0.dp, gutter)

        rule.onNodeWithContentDescription(SidebarGlyphs.HIDE).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("list").assertDoesNotExist()
        assertEquals("folded: the same edges in the 951 dp window, so the column is wider", 0.dp, gutter)

        rule.onNodeWithContentDescription(SidebarGlyphs.SHOW).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("list").assertIsDisplayed()
        assertEquals(0.dp, gutter)
    }

    @Test fun theFoldSurvivesASavedStateRestore() {
        val restore = StateRestorationTester(rule)
        restore.setContent { Split() }
        rule.onNodeWithContentDescription(SidebarGlyphs.HIDE).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("list").assertDoesNotExist()

        restore.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        rule.onNodeWithTag("list").assertDoesNotExist()
        rule.onNodeWithContentDescription(SidebarGlyphs.SHOW).assertIsDisplayed()
    }

    @Test fun theSidebarListHasComposeNotCloseAndHighlightsTheOpenChat() {
        val now = 1_756_900_000_000L
        val threads = listOf(ai.teemoon.chat.ThreadEntity("t1", "packing list for lisbon", now - 60_000), ai.teemoon.chat.ThreadEntity("t2", "rewrite my cover letter", now - 120_000))
        var newChats = 0; var opened: String? = null
        rule.setContent { TeemoonTheme(dark = true) { ThreadsScreen(threads, onOpen = { opened = it }, onNew = { newChats++ }, onClose = {}, nowMs = { now }, sidebar = true, selectedId = "t2") } }
        rule.onNodeWithContentDescription("close").assertDoesNotExist()
        // at the sidebar's foot now (call 5); the field sits inside its 48 dp touch row, which merges it
        rule.onNodeWithTag("sidebar.search", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("sidebar.row.selected", useUnmergedTree = true).assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Selected, true))
        rule.onNodeWithContentDescription(SidebarGlyphs.NEW_CHAT).performClick()
        assertEquals(1, newChats)
        rule.onNodeWithTag("sidebar.row", useUnmergedTree = true).performClick()
        assertEquals("t1", opened)
    }

    @Test fun onAPhoneTheChatHasNoToggleAndNoGutter() {
        rule.setContent { TeemoonTheme(dark = true) { FakeChat() } }
        rule.waitForIdle()
        assertNull(toggleSeen)
        assertEquals(0.dp, gutter)
    }
}
