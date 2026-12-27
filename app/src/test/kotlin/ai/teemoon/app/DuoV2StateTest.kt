//  V2: the state rules at the Duo's unfolded size (Robolectric, the app's DuoChatFrame / DuoPanes / ChatWithInspector).
// The inspector ("who can read this?") stays open through the composer's "+" menu, the keyboard and a saved-state restore
// (rotation); folding to compact turns it into today's sheet with the same content; the draft survives folding and
// unfolding (the chat moves between the split's detail pane and the phone layout as one movable piece).
package ai.teemoon.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-xhdpi", application = android.app.Application::class)
class DuoV2StateTest {
    @get:Rule val rule = createComposeRule()

    private var expanded by mutableStateOf(true)

    /** The chat as far as these rules go: a draft field (saved as ChatScreen's prompt is) and a "+" with its menu. */
    @Composable private fun FakeChat() {
        var draft by rememberSaveable { mutableStateOf("") }
        var menu by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize()) {
            BasicTextField(draft, { draft = it }, Modifier.testTag("draft"))
            Box {
                Text("+", Modifier.testTag("plus").clickable { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { DropdownMenuItem(text = { Text("attach") }, onClick = { menu = false }, modifier = Modifier.testTag("menu.attach")) }
            }
        }
    }

    /** The root's rules in miniature: the route (saved), its presentation, the focus rule, the inspector or today's sheet. */
    @Composable private fun Host() {
        val route by rememberSaveable(stateSaver = RouteCodec.saver) { mutableStateOf<Route?>(Route.Trust) }
        val fold = rememberSaveable(saver = SidebarFold.saver) { SidebarFold() }
        val p = DuoLayout.presentation(route, null, expanded)
        val focus = LocalFocusManager.current
        LaunchedEffect(route) { if (!DuoLayout.keepsFocus(p)) focus.clearFocus() }
        val trust: @Composable () -> Unit = { Text("who can read this?", Modifier.testTag("trust.content")) }
        TeemoonTheme(dark = false) {
            Box(Modifier.fillMaxSize()) {
                DuoChatFrame(expanded, fold, DuoLayout.split(951f, null), forceFold = p == DuoLayout.Presentation.INSPECTOR && DuoLayout.inspectorFoldsSidebar(951f, null),
                    inspector = if (p == DuoLayout.Presentation.INSPECTOR) trust else null, list = { Text("chats") }, chat = { FakeChat() })
                if (p == DuoLayout.Presentation.SHEET) Box(Modifier.testTag("sheet")) { trust() }
            }
        }
    }

    @Test fun theInspectorStaysOpenThroughThePlusMenuTheKeyboardAndARotation() {
        val restore = StateRestorationTester(rule)
        restore.setContent { Host() }
        rule.onNodeWithTag("unfolded.inspector").assertIsDisplayed()
        // the keyboard: the composer takes focus with the inspector open, and keeps it
        rule.onNodeWithTag("draft").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("draft").assertIsFocused()
        rule.onNodeWithTag("unfolded.inspector").assertIsDisplayed()
        // the "+" menu
        rule.onNodeWithTag("plus").performClick()
        rule.onNodeWithTag("menu.attach").assertIsDisplayed()
        rule.onNodeWithTag("unfolded.inspector").assertIsDisplayed()
        rule.onNodeWithTag("menu.attach").performClick()
        // a rotation (the activity's saved state)
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("unfolded.inspector").assertIsDisplayed()
        rule.onNodeWithTag("trust.content").assertIsDisplayed()
    }

    @Test fun foldingTurnsTheInspectorIntoTodaysSheetWithTheSameContent() {
        rule.setContent { Host() }
        rule.onNodeWithTag("unfolded.inspector").assertIsDisplayed()
        expanded = false
        rule.waitForIdle()
        rule.onNodeWithTag("unfolded.inspector").assertDoesNotExist()
        rule.onNodeWithTag("sheet").assertIsDisplayed()
        rule.onNodeWithTag("trust.content").assertIsDisplayed()
        expanded = true
        rule.waitForIdle()
        rule.onNodeWithTag("unfolded.inspector").assertIsDisplayed()
    }

    @Test fun theDraftSurvivesFoldingAndUnfolding() {
        rule.setContent { Host() }
        rule.onNodeWithTag("draft").performTextInput("half a thought")
        expanded = false
        rule.waitForIdle()
        rule.onNodeWithTag("draft").assertTextEquals("half a thought")
        expanded = true
        rule.waitForIdle()
        rule.onNodeWithTag("draft").assertTextEquals("half a thought")
    }
}

