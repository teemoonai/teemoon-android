// android-only for now: Android leads (1.2.2; the maintainer's call, 2026-12-17). iOS port pending (1.2.2).
//
// protects: — tapping re-verify showed no visible change, even when the check ran and failed again (reached the maintainer).
// A user re-verify that fails again is an attempt with a time, and reads "same result" or the new reason; while it runs the status
// says it is checking. None of it moves the send gate.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ReverifyAttemptTest {
    // a fallback to a live client fails the test (testFixtures NoNetwork)
    @After fun noNetwork() = NoNetwork.check()
    @Before fun offline() {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private var provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
    private val t0: Instant = Instant.parse("2026-12-17T09:00:00Z")
    private var now: Instant = t0
    private var fetch: suspend (String) -> AttestationRecord = { _ -> delay(500); throw IOException("unreachable") }

    private fun session(scope: CoroutineScope) = ConfidentialSession(scope, { provider }, credentialFor = { "" }, warn = {},
        sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" },
            fetchRecord = { _, _, model, _, _ -> fetch(model) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
            now = { now }))

    private fun status(s: ConfidentialSession) =
        ReverifyStatus.of(s.reverifying, verifying = s.attestationState == AttestationState.VERIFYING, attempt = s.lastReverify, now = s.checkFailure())

    private val unreachable = CheckFailure(FailedCheck.NEAR_UNREACHABLE, "couldn't reach the attestation server.")

    @Test fun aReverifyThatFailsAgainIsAnAttemptWithItsTimeAndTheSameResult() = runTest {
        val s = session(this); advanceTimeBy(600); runCurrent()
        assertEquals("the first fetch failed", unreachable, s.checkFailure())
        assertNull("no re-verify was asked: the status line is the ordinary one", status(s))

        now = t0.plusSeconds(12 * 60)
        s.reverify(); runCurrent()
        assertEquals("the status line didn't say it is checking while the re-verify ran", ReverifyStatus.Checking, status(s))
        advanceTimeBy(600); runCurrent()

        assertEquals("a re-verify that failed again left no attempt", ReverifyAttempt(now, before = unreachable), s.lastReverify)
        val tried = status(s)
        assertEquals(ReverifyStatus.Tried(now, reason = null), tried)
        assertEquals("tried again 09:12 · same result", ReverifyStatus.line(tried as ReverifyStatus.Tried, "09:12"))
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun theGateReadsNothingOfTheAttempt() = runTest {
        val s = session(this); advanceTimeBy(600); runCurrent()
        fun gate() = listOf(s.sendPolicy, s.sendPolicyAfterConfirmations, s.requiresE2EEConfirmation, s.attestationState, s.chipState, s.e2eeDegradedReason, s.degradeIsHardFailure)
        val before = gate()
        s.reverify(); advanceTimeBy(600); runCurrent()
        assertEquals(ReverifyAttempt(now, before = unreachable), s.lastReverify)
        assertEquals("an attempt on the record moved the send gate", before, gate())
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aRetryThatJoinsAFetchInFlightIsAnAttemptToo() = runTest {
        val s = session(this); advanceTimeBy(600); runCurrent()
        s.refreshAttestation(keepExisting = true); runCurrent()   // an ordinary refresh in flight
        s.retryVerification(); runCurrent()                       // the alert's retry joins it
        assertEquals(ReverifyStatus.Checking, status(s))
        advanceTimeBy(600); runCurrent()
        assertEquals(ReverifyStatus.Tried(now, reason = null), status(s))
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun anOrdinaryRefreshIsNoAttempt() = runTest {
        val s = session(this); advanceTimeBy(600); runCurrent()
        s.refreshAttestation(keepExisting = true); advanceTimeBy(600); runCurrent()
        assertNull(s.lastReverify)
        assertNull(status(s))
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aLaterFetchNobodyAskedForReplacesTheAttempt() = runTest {
        val s = session(this); advanceTimeBy(600); runCurrent()
        s.reverify(); advanceTimeBy(600); runCurrent()
        assertEquals(ReverifyAttempt(now, before = unreachable), s.lastReverify)
        s.refreshAttestation(keepExisting = true); advanceTimeBy(600); runCurrent()   // a return, or staleness
        assertNull("the status still spoke of the re-verify after a later check", status(s))
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aSwitchShowsNoAttempt() = runTest {
        val s = session(this); advanceTimeBy(600); runCurrent()
        s.reverify(); advanceTimeBy(600); runCurrent()
        assertEquals(ReverifyAttempt(now, before = unreachable), s.lastReverify)
        provider = provider.copy(model = "deepseek-ai/DeepSeek-V4.1")
        s.refreshAttestation(); advanceTimeBy(600); runCurrent()
        assertNull("the previous model's attempt showed on the next one", s.lastReverify)
        s.clearDerivedState(resetCounts = true)
    }

    /** The pure rule (iOS ReverifyStatus.line): a different kind is named, without its full stop; a pass, or a verdict still settling, shows no attempt. */
    @Test fun theStatusNamesANewReasonAndNothingOnAPass() {
        val attempt = ReverifyAttempt(t0, before = unreachable)
        val quote = CheckFailure(FailedCheck.LISTED_QUOTE, ListedEnclaveReason.ENCLAVE_FAILED)
        val words = "an enclave on near.ai's list for this model failed its hardware check"
        assertEquals(ReverifyStatus.Tried(t0, reason = words), ReverifyStatus.of(false, verifying = false, attempt = attempt, now = quote))
        assertEquals("tried again 9:12 AM · $words", ReverifyStatus.line(ReverifyStatus.Tried(t0, reason = words), "9:12 AM"))
        assertNull("a re-verify that passed still read as a failed attempt", ReverifyStatus.of(false, verifying = false, attempt = attempt, now = null))
        assertNull(ReverifyStatus.of(false, verifying = true, attempt = attempt, now = quote))
        // a first failure after a passing record is named too: nothing had failed before
        assertEquals(ReverifyStatus.Tried(t0, reason = "couldn't reach near.ai to check this model"),
            ReverifyStatus.of(false, verifying = false, attempt = ReverifyAttempt(t0, before = null), now = unreachable))
    }

    /** "same result" is the same KIND, as iOS compares it: the same check failing again with other words in its line is not a new reason. */
    @Test fun theSameKindIsTheSameResult() {
        val before = CheckFailure(FailedCheck.CHECK_UNFINISHED, ConfidentialSession.INTEL_UNREACHABLE)
        val now = CheckFailure(FailedCheck.CHECK_UNFINISHED, "teemoon couldn't finish NVIDIA's GPU check.")
        assertEquals(ReverifyStatus.Tried(t0, reason = null), ReverifyStatus.of(false, verifying = false, attempt = ReverifyAttempt(t0, before), now = now))
        // a kind with no sentence shows the ask's line, and the status line drops its full stop
        val key = CheckFailure(FailedCheck.KEY_NOT_BOUND, ReadEnclaveReason.KEY_NOT_BOUND)
        assertEquals(ReverifyStatus.Tried(t0, reason = "the encryption key isn't bound to verified hardware"),
            ReverifyStatus.of(false, verifying = false, attempt = ReverifyAttempt(t0, before), now = key))
        assertEquals("only one full stop goes", "a.", ReverifyStatus.trimmed("a.."))
        assertEquals("checking again…", ReverifyStatus.trimmed("checking again…"))
    }
}
