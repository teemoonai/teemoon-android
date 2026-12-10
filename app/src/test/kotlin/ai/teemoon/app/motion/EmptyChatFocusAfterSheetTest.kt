// The empty chat's composer focus around the near.ai incident sheet (Robolectric: the motion package's own JVM).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * pm 2026-11-28, from the incident-sheet proof clip: after "got it" the empty chat focused its composer and the keyboard
 * rose; iOS's chat has no keyboard there. A chat that opened under the sheet focuses only when the composer is tapped.
 * A chat that opened without it still focuses its empty composer, as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class EmptyChatFocusAfterSheetTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var focusOnEmpty by mutableStateOf(true)

    private fun open() {
        val vm = ChatViewModel(provider = { Provider.nearAI }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        vm.restore(emptyList())
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = focusOnEmpty, vm = vm, title = "chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF)
        } }
        rule.waitForIdle()
    }

    @Test fun anEmptyChatWithoutTheSheetStillFocuses() {
        open()
        rule.onNodeWithTag("chat.composer").assertIsFocused()
    }

    @Test fun afterTheSheetClosesTheComposerWaitsForATap() {
        focusOnEmpty = false   // the sheet is up
        open()
        rule.onNodeWithTag("chat.composer").assertIsNotFocused()
        rule.runOnIdle { focusOnEmpty = true }   // "got it"
        rule.waitForIdle()
        rule.onNodeWithTag("chat.composer").assertIsNotFocused()
    }
}
