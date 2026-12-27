// ports: teemoon/Views/Chat/TrustLadderView.swift (iOS v1.3.0; the timer; iOS has no test of it — these are Android's)
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.SealedModels
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifierTimeoutTest {
    /** No first record for 8 s: the verifier is unreachable — and not a moment before. */
    @Test fun aSilentVerifierTimesOutAfterEightSeconds() = runTest {
        var timedOut = false
        launch { VerifierTimeout.run({ true }) { timedOut = it } }
        advanceTimeBy(VerifierTimeout.AFTER_MS - 1); runCurrent()
        assertFalse(timedOut)
        advanceTimeBy(2); runCurrent()
        assertTrue(timedOut)
    }

    /** The record lands during the wait: the slow part was never the verifier. */
    @Test fun aRecordArrivingInTimeNeverTimesOut() = runTest {
        var timedOut = false; var awaits = true
        launch { VerifierTimeout.run({ awaits }) { timedOut = it } }
        advanceTimeBy(3_000); awaits = false
        advanceTimeBy(VerifierTimeout.AFTER_MS); runCurrent()
        assertFalse(timedOut)
    }

    /** A record already in (VERIFYING is the provenance sweep): the timer does not arm, and a stale flag clears. */
    @Test fun withARecordInTheTimerDoesNotArmAndClearsAStaleFlag() = runTest {
        var timedOut = true
        launch { VerifierTimeout.run({ false }) { timedOut = it } }
        advanceTimeBy(VerifierTimeout.AFTER_MS * 2); runCurrent()
        assertFalse(timedOut)
    }

    /**
     * protects: "timed out" is said of a check that ended, never of one still running (a near.ai that took over 8 s read "timed out",
     * then passed). The session's own fetch, slow and then answered.
     */
    @Test fun aSlowCheckThatIsStillRunningHasNotTimedOut() = runTest {
        val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = "zai-org/SLOW-CHECK")
        NearAIModelCatalog.recordTiers(mapOf(near.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        fun session(live: Boolean) = ConfidentialSession(backgroundScope, { near }, credentialFor = { "" }, services = ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> delay(20_000); AttestationRecord.preview.copy(model = near.model) }, verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = null, verifyNras = null, verifyTls = null,
            skipLiveAttestation = !live), sealedModels = SealedModels(InMemorySealedModelStore()))
        val slow = session(live = true); val none = session(live = false)
        var slowTimedOut = false; var noneTimedOut = false
        backgroundScope.launch { VerifierTimeout.follow(slow) { slowTimedOut = it } }
        backgroundScope.launch { VerifierTimeout.follow(none) { noneTimedOut = it } }
        advanceTimeBy(19_000); runCurrent()
        assertTrue("precondition: the first check still runs", slow.awaitsFirstRecord)
        assertFalse(slowTimedOut)
        assertTrue("no check runs, and no record is in", noneTimedOut)
        advanceTimeBy(30_000); runCurrent()
        assertNotNull("it passed", slow.attestation); assertFalse(slowTimedOut)
        NearAIModelCatalog.resetTierCache()
    }
}
