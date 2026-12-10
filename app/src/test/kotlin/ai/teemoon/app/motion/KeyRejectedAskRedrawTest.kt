// The send-gate ask on screen when near.ai's rejection of the key lands under it (Robolectric: the motion package's own JVM).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.SendGateFixtures
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustSnapshot
import ai.teemoon.confidential.TrustScopeText
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * iOS's KeyRejectedFirstSend ReturnRefetch (release/1.1.2 3b34aae9; android 09c90f51's return-to-app / network-back refetch): a
 * refetch can land near.ai's 401 while the GENERIC ask ("end-to-end encryption unavailable") is on screen. TLC holds
 * KeyRejectedNeverOffersPlain only because the ask on screen is redrawn from the session (iOS ChatViewModel.e2eeAsk). Android
 * draws it from the live TrustSnapshot (ChatScreen: E2EEAsk(trust.alertTitle, trust.alertMessage, trust.sendChoices)); this
 * pins that the generic ask becomes the fix-key ask: its "retry verification" (which would ask again with the same key) gone,
 * and no "send without encryption" on either.
 *
 * Sendgate 0.9.3 (a3dd736e, iOS; the maintainer 2026-12-04 "Remove it"): the generic no-key ask is [retry verification |
 * don't send] and never offers "send without encryption" (only the tier-downgrade ask does). Until fix/120-gate-red this test
 * still found the generic ask by that row: the motion check runs apart from testDebugUnitTest, so a3dd736e's run missed it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class KeyRejectedAskRedrawTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val unavailable: TrustSnapshot = SendGateFixtures.snapshot { s -> s.attestation = null; s.attestationFetchFailed = true }
    private val rejected: TrustSnapshot = SendGateFixtures.snapshot { s -> s.attestation = null; s.attestationFetchFailed = true; s.attestationKeyRejected = true }
    private var trust by mutableStateOf(unavailable)

    @Test fun aRejectionLandingUnderTheGenericAskTurnsItIntoFixKey() {
        val vm = ChatViewModel(provider = { Provider.nearAI })
        vm.restore(emptyList())
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "near.ai", trust = trust, hasProvider = true, onFixKey = {})
        } }
        rule.onNodeWithTag("chat.composer").performTextInput("hi")
        rule.onNodeWithTag("chat.send").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("end-to-end encryption unavailable").assertExists()
        rule.onNodeWithText("retry verification").assertExists()
        rule.onAllNodesWithText("send without encryption").assertCountEquals(0)
        rule.runOnIdle { trust = rejected }
        rule.waitForIdle()
        rule.onNodeWithText(TrustScopeText.KeyRejected.FIX_KEY).assertExists()
        rule.onAllNodesWithText("retry verification").assertCountEquals(0)
        rule.onAllNodesWithText("send without encryption").assertCountEquals(0)
    }
}
