package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.Themes
import ai.teemoon.app.TitleCopy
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction

/**
 * A tap on the chat's title opens the trust page (iOS: the title is the trust entry). At the 1.2.0 cut the live near.ai gate's
 * performClick on chat.titleBlock opened nothing while a real touch did (ev-nearai-testfix2). This pins the click path:
 * performClick, the semantics click TalkBack's double-tap sends, and a touch at the block's centre each reach onOpenTrust.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h918dp-420dpi", application = android.app.Application::class)
class TitleTapOpensTrustTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var opens = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }) }
            TeemoonTheme(theme = Themes.TEEMOON) {
                ChatScreen(focusOnEmpty = false, vm = vm, title = "chat", renameTo = "chat", onRename = { },
                    hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF, onOpenTrust = { opens++ },
                    whereModel = "fake-model", wherePlace = "127.0.0.1", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        }
        step(1_500)
    }

    private fun block() = rule.onAllNodes(hasTestTag("chat.titleBlock")).onFirst()

    @Test fun performClickOpensTrust() { show(); block().performClick(); step(600); assertTrue("performClick: onOpenTrust calls = $opens", opens == 1) }

    @Test fun theSemanticsClickOpensTrust() { show(); block().performSemanticsAction(SemanticsActions.OnClick); step(600); assertTrue("semantics click: onOpenTrust calls = $opens", opens == 1) }

    @Test fun aTouchAtTheCentreOpensTrust() { show(); block().performTouchInput { down(center); advanceEventTime(80); up() }; step(600); assertTrue("touch: onOpenTrust calls = $opens", opens == 1) }
}
