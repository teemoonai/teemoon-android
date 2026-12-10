// The key-rejected ask on screen (1.1.2, the maintainer via pm 2026-11-26): two actions, fix key and don't send, and no retry. Drawn
// through SendAskAlert, the composable ChatScreen draws every send-gate question with.
package ai.teemoon.app.motion

import ai.teemoon.app.E2EEAsk
import ai.teemoon.app.E2EESendChoice
import ai.teemoon.app.SendAskAlert
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.confidential.TrustScopeText
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class KeyRejectedAskScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun twoActionsAndNoRetry() {
        val tapped = ArrayList<E2EESendChoice>()
        val ask = E2EEAsk.make(hardFailure = false, pendingAsk = null, softButSealed = false, cause = null, enclaveListFailed = true, keyRejected = true)
        rule.setContent { TeemoonTheme { SendAskAlert(ask, actionFor = { c -> c.label to { tapped += c } }, onDismiss = {}) } }
        rule.onNodeWithText(TrustScopeText.KeyRejected.ASK_TITLE).assertExists()
        rule.onNodeWithText(TrustScopeText.KeyRejected.ASK_MESSAGE).assertExists()
        rule.onNodeWithText(TrustScopeText.KeyRejected.FIX_KEY).assertExists()
        rule.onNodeWithText("don't send").assertExists()
        rule.onAllNodesWithText("retry verification").assertCountEquals(0)
        rule.onAllNodesWithText("send anyway").assertCountEquals(0)
        rule.onAllNodesWithText("send without encryption").assertCountEquals(0)
        rule.onNodeWithText(TrustScopeText.KeyRejected.FIX_KEY).performClick()
        assertEquals(listOf<E2EESendChoice>(E2EESendChoice.FixKey), tapped)
    }

    /** With no key form to open (no setup to route to), fix key is left out rather than drawn dead; don't send stays. */
    @Test fun noFormNoFixKeyRow() {
        val ask = E2EEAsk.make(hardFailure = false, pendingAsk = null, softButSealed = false, cause = null, keyRejected = true)
        rule.setContent { TeemoonTheme { SendAskAlert(ask, actionFor = { c -> if (c == E2EESendChoice.FixKey) null else c.label to {} }, onDismiss = {}) } }
        rule.onAllNodesWithText(TrustScopeText.KeyRejected.FIX_KEY).assertCountEquals(0)
        rule.onNodeWithText("don't send").assertExists()
    }
}
