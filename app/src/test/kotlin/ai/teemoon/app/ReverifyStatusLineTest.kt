// android-only for now: Android leads (1.2.2; the maintainer's call, 2026-12-17). iOS port pending (1.2.2).
//
// protects: — tapping re-verify showed no visible change, even when the check ran and failed again, and the everyday header and
// the step under "your message" named different causes (both reached the maintainer). The trust page's hero, as drawn: while a re-verify
// runs the status line says so and the button can't be tapped; after a repeat failure it shows the attempt and its time in the device's
// own format; the header and the step say the same plain reason; the verifier's own line is one tap deeper, in the expert view.
// Every lookup is by test tag.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.CheckFailure
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.FailedCheck
import ai.teemoon.confidential.ReverifyStatus
import ai.teemoon.providers.Provider
import android.provider.Settings
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ReverifyStatusLineTest {
    @get:Rule val rule = createComposeRule()

    private val zone: TimeZone = TimeZone.getDefault()
    @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    @After fun restore() = TimeZone.setDefault(zone)

    private val at: Instant = Instant.parse("2026-12-17T09:12:00Z")

    /** near.ai didn't answer: no record, the fetch failed. The session as the trust page meets it. */
    private fun unreachable(): TrustSnapshot {
        val p = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = null; s.attestationFetchFailed = true
        return trustSnapshot(s, p)
    }

    private fun text(tag: String): String =
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { it.text }

    private fun hero(snap: TrustSnapshot, onReverify: () -> Unit = {}) =
        rule.setContent { TeemoonTheme(dark = true) { Surface { Hero(snap, onReverify) } } }

    @Test fun whileAReverifyRunsTheStatusSaysSoAndTheButtonCantBeTapped() {
        var taps = 0
        hero(unreachable().copy(reverifying = true, reverifyStatus = ReverifyStatus.Checking)) { taps++ }
        assertEquals(ReverifyStatus.CHECKING, text("trust.status.checking"))
        rule.onNodeWithTag("trust.reverifying", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("trust.reverify").assertIsNotEnabled()
        rule.onNodeWithTag("trust.reverify").performClick()
        assertEquals("a re-verify in flight was tapped again", 0, taps)
    }

    @Test fun atRestTheButtonTapsAndTheStatusIsTheStamp() {
        var taps = 0
        hero(unreachable()) { taps++ }
        rule.onNodeWithTag("trust.status", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("trust.status.checking", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("trust.status.tried", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("trust.reverify").assertIsEnabled().performClick()
        assertEquals(1, taps)
    }

    @Test fun aRepeatFailureShowsTheAttemptAndItsTimeInTheDevicesFormat() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        hero(unreachable().copy(reverifyStatus = ReverifyStatus.Tried(at, reason = null)))
        assertEquals("tried again 09:12 · same result", text("trust.status.tried"))
    }

    @Test fun aTwelveHourDeviceReadsTwelveHourTime() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        val reason = ReverifyStatus.trimmed(FailedCheck.LISTED_QUOTE.sentence!!)
        hero(unreachable().copy(reverifyStatus = ReverifyStatus.Tried(at, reason = reason)))
        val line = text("trust.status.tried")
        assertNotEquals("tried again 09:12 · $reason", line)
        assertTrue(line, line.startsWith("tried again 9:12") && line.endsWith(" · an enclave on near.ai's list for this model failed its hardware check"))
    }

    /** The session's own snapshot: one failure, read once, said by the header and by the step. */
    @Test fun theHeaderAndTheStepSayTheSamePlainReason() {
        val snap = unreachable()
        assertEquals(CheckFailure(FailedCheck.NEAR_UNREACHABLE, "couldn't reach the attestation server."), snap.failure)
        val plain = "couldn't reach near.ai to check this model."
        assertTrue(snap.verdict.heroSubtitle, snap.verdict.heroSubtitle.equals("nothing is sent yet. $plain"))
        val step = snap.verdict.everydayLadder.single { it.id == "sealed" }
        assertEquals(plain, step.detail)
        // the alert keeps the verifier's line: the kit pins it (sendgate reasonLine)
        assertEquals("couldn't reach the attestation server.", snap.e2eeDegradedReason)
    }

    @Test fun theVerifiersOwnLineIsInTheExpertViewOnly() {
        val snap = unreachable()
        rule.setContent { TeemoonTheme(dark = true) { Surface { TrustScreen(snap, onBack = {}, onReverify = {}) } } }
        rule.onNodeWithText("couldn't reach the attestation server.", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun theExpertViewShowsTheVerifiersOwnLine() {
        val snap = unreachable()
        rule.setContent { TeemoonTheme(dark = true) { Surface { TrustScreen(snap, onBack = {}, onReverify = {}, initialRung = TrustRung.EXPERT) } } }
        rule.onNodeWithText("couldn't reach the attestation server.", useUnmergedTree = true).assertExists()
    }
}
