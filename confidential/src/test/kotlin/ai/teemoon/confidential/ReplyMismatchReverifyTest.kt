// ports: teemoonTests (iOS port pending (1.2.2); : iOS's suite for a failed reply's red lock and re-verify, a new file there)
//
// protects: a failed reply's red lock ends when a re-verify adopts a fresh record (the maintainer's report, 2026-12-17: a verified
// near.ai chat read "a reply didn't check out" with no tap, and only a relaunch brought it back).
//
// iOS docs/VERIFY_FAILURES.md row 77 (`sig.mismatch`). Before the fix `mismatchedResponseCount` was zeroed only by a provider or model
// switch (`clearDerivedState(resetCounts = true)`), so one reply that failed its signature check kept "a reply didn't check out" on
// every chat with that model for the life of the process: re-verify fetched and checked a new record and the lock stayed red.
// Android had the same code and the same bug.
//
// The rule (iOS TLA+ TeemoonTrust `mismRec`, ReplyMismatchOnItsRecordOnly; sendgate.json lockScope pair reply-mismatch): the red
// belongs to the record the reply was checked under, as an unsealed turn's block does (UnsealedTurnReverifyTest). Nothing but an
// adopted record or a switch ends it, and the shared report keeps counting.
//
// The six iOS cases are here under their iOS names. Android adds the cases through the session's own fetch (reverify(), a stale
// refetch, a fetch that failed), since iOS's call adopt() directly, and the fail-closed side: verifying first, and a new record that
// fails its own check is not verified. iOS sets `freezeAttestationFixtures`; Android's session has no such switch, so [adoptFrozen] puts the planted verdicts back
// after adopt(), as UnsealedTurnReverifyTest does. The clearing under test happens inside adopt() itself.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyMismatchReverifyTest {
    @After fun noNetwork() { NoNetwork.check(); NearAIModelCatalog.tierListSeenOverride = null }

    private val failed = ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureMismatch("0xa", "0xb"))

    /** A verified session, then one reply whose signature check failed (as `finishTurn` books it). */
    private fun oneReplyFailed(): ConfidentialSession {
        val listed = ModelCandidatesTest.listedFor(List(3) { ModelCandidates.Result.Clean })
        val s = SendGateRuleTest().also { it.offline() }.baselineSession(AttestationRecord.preview.copy(modelCandidates = listed,
            gpuNodeReport = SendGateRuleTest().dstackReport(listed.enclaves.first().instanceID)))
        s.recordVerification(ResponseVerification.Verified("0xa"))
        s.recordVerification(failed)
        return s
    }

    /** A same-model re-verify whose fetch succeeded: the fetch job's only write is `adopt`. The planted verdicts are kept (iOS's freeze). */
    private fun adoptFrozen(s: ConfidentialSession) {
        val dcap = s.dcapVerification; val gpu = s.gpuAttestation; val tls = s.tlsAttestation; val image = s.imageProvenance
        s.adopt(s.attestation!!, s.activeProvider!!)
        s.dcapVerification = dcap; s.gpuAttestation = gpu; s.tlsAttestation = tls; s.imageProvenance = image
    }

    /** What the title lock and the trust page hero are given (app trustSnapshot's TrustVerdict.Input). */
    private fun caption(s: ConfidentialSession) = TrustVerdict.chipMode(TrustVerdict.Input(attestationState = s.chipState,
        degradeIsHardFailure = s.degradeIsHardFailure, mismatchedResponseCount = s.effectiveMismatchCount))

    // MARK: iOS's cases

    @Test fun aFailedReplyReddensTheLockAndNeverGatesTheSend() {
        val s = oneReplyFailed()
        assertEquals(1, s.effectiveMismatchCount)
        assertEquals(TrustChipMode.MISMATCH, caption(s))
        assertTrue(s.attestationState == AttestationState.OK && s.sendPolicy == TrustSendPolicy.ALLOW)
    }

    /** Red before the fix: adopt() left `mismatchedResponseCount` at 1, so the re-verified record still read "a reply didn't check out". */
    @Test fun aReverifiedRecordEndsTheRedLock() {
        val s = oneReplyFailed()
        adoptFrozen(s)
        assertEquals("the failed reply belongs to the record it was checked under", 0, s.effectiveMismatchCount)
        assertEquals("the new record's verdicts colour the lock", TrustChipMode.VERIFIED, caption(s))
        assertEquals("replies that checked out stay counted", 1, s.verifiedResponseCount)
    }

    /** Fail-closed: the failure is still in the report the user can share, for the whole session. */
    @Test fun theSharedReportStillCountsTheFailedReply() {
        val s = oneReplyFailed()
        adoptFrozen(s)
        assertEquals(1, s.sessionMismatchTotal)
        s.recordVerification(failed)
        assertTrue(s.sessionMismatchTotal == 2 && s.effectiveMismatchCount == 1)
    }

    /** A later reply that checks out, or one with no signature to fetch, proves nothing about the one that failed. */
    @Test fun nothingShortOfAnAdoptedRecordEndsIt() {
        val s = oneReplyFailed()
        s.recordVerification(ResponseVerification.Verified("0xa"))
        s.recordVerification(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable))
        assertEquals(1, s.effectiveMismatchCount)
        assertEquals(TrustChipMode.MISMATCH, caption(s))
    }

    /** The rule is per record, not once per session: a reply that fails under the new record reddens it again. */
    @Test fun aReplyThatFailsUnderTheNewRecordReddensAgain() {
        val s = oneReplyFailed()
        adoptFrozen(s)
        s.recordVerification(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content")))
        assertEquals(TrustChipMode.MISMATCH, caption(s))
    }

    /** A switch starts the next model clean, the report's count and the expert view's trace included. */
    @Test fun aSwitchClearsBothCounts() {
        val s = oneReplyFailed()
        adoptFrozen(s)
        s.clearDerivedState(resetCounts = true)
        assertTrue(s.sessionMismatchTotal == 0 && s.effectiveMismatchCount == 0 && s.clearedMismatchCount == 0)
    }

    // MARK: no trace in the expert view (1.2.2 parity: iOS keeps the earlier failure in the shared report's count alone, and so does Android)

    /**
     * The expert view's reply-signature row is the new record's again (passed, by the replies that checked out) and says nothing of
     * the record before it: the line Android alone added at the port ("one reply didn't check out under an earlier record")
     * is out of 1.2.2 (the maintainer's call, 2026-12-17). The reply that failed is still counted for the shared report.
     */
    @Test fun theExpertRowSaysNothingOfAnEarlierRecordAndTheReportStillCountsIt() {
        val s = oneReplyFailed()
        val before = AttestationSummary.of(s, s.activeProvider)
        assertEquals(StepState.STUCK, before.responseSigState)
        assertEquals("1 mismatch of 2", before.responseSigDetail)
        adoptFrozen(s)
        val after = AttestationSummary.of(s, s.activeProvider)
        assertEquals(StepState.DONE, after.responseSigState)
        assertEquals("1 verified this session", after.responseSigDetail)
        assertEquals("SHA-256 content binding + EIP-191 ecrecover · 1 verified this session", after.responseSigEvidence)
        assertEquals("the report's count keeps the reply that failed under the record before", 1, s.sessionMismatchTotal)
        // a second failure under the new record is that record's own; the row names it alone, and the report counts both
        s.recordVerification(failed)
        val again = AttestationSummary.of(s, s.activeProvider)
        assertEquals(StepState.STUCK, again.responseSigState)
        assertEquals("1 mismatch of 2", again.responseSigDetail)
        assertEquals(2, s.sessionMismatchTotal)
        adoptFrozen(s)
        assertEquals("1 verified this session", AttestationSummary.of(s, s.activeProvider).responseSigDetail)
        assertEquals(2, s.sessionMismatchTotal)
        // no summary line anywhere speaks of an earlier record
        val lines = AttestationSummary.of(s, s.activeProvider).let { listOf(it.responseSigDetail, it.responseSigEvidence.orEmpty(), it.shareText(1, 1, s.sessionMismatchTotal)) }
        assertTrue(lines.toString(), lines.none { "earlier record" in it })
        assertTrue("the shared report counts both failed replies", "Signature mismatches this session: 2" in lines.last().lines())
    }

    // MARK: fail closed (android adds: iOS's cases freeze the verdicts, so none sees a record that fails, or the order)

    /** The new record's verdicts decide: one that fails a check is red for that check, not verified because the old red ended. */
    @Test fun aReverifiedRecordThatFailsItsOwnCheckIsNotVerified() {
        val s = oneReplyFailed()
        adoptFrozen(s)
        s.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch")
        assertEquals(TrustChipMode.HARD_BLOCK, caption(s))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
    }

    /** The send gate never read a failed reply, before or after: the same policy with the count at 0, at 1, and after the adoption. */
    @Test fun theSendGateNeverReadsAFailedReply() {
        val s = oneReplyFailed()
        val withOne = s.sendPolicy to s.attestationState
        s.mismatchedResponseCount = 0
        assertEquals(s.sendPolicy to s.attestationState, withOne)
        s.mismatchedResponseCount = 1
        adoptFrozen(s)
        assertEquals(s.sendPolicy to s.attestationState, withOne)
    }

    // MARK: through the session's own fetch (android adds: the report was "re-verify doesn't clear it")

    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
    private var now: Instant = Instant.now()
    private var fetch: suspend () -> AttestationRecord = { AttestationRecord.preview.copy(providerID = "p-near", model = provider.model, fetchedAt = now) }

    /** A session that fetches its records itself; its verifiers never answer, so the chip is the fetch's doing alone. */
    private fun fetching(scope: CoroutineScope): ConfidentialSession {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf(provider.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
        return ConfidentialSession(scope, { provider }, credentialFor = { "" }, warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" }, fetchRecord = { _, _, _, _, _ -> fetch() },
                verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() }, now = { now }))
    }

    /**
     * THE REPORT. Red before the fix: the re-verify fetched and adopted a fresh record and the lock still read "a reply didn't check out".
     * Fail closed: the adopted record's checks start over, so the lock reads "verifying…" until they answer (here they never do), never a
     * verified lock the new record has not earned. Before the fix it read "a reply didn't check out" throughout, since a failed reply
     * shows over verifying too (TrustVerdict.chipMode). What the verdicts then make of it is aReverifiedRecordEndsTheRedLock and the case above.
     */
    @Test fun reverifyEndsTheRedLock() = runTest {
        val s = fetching(this); runCurrent()
        s.recordVerification(failed)
        assertEquals(TrustChipMode.MISMATCH, caption(s))
        val first = s.attestation!!.fetchedAt
        now = now.plusSeconds(5)
        s.reverify(); runCurrent()
        assertNotEquals("the re-verify adopted a fresh record", first, s.attestation!!.fetchedAt)
        assertEquals(0, s.effectiveMismatchCount)
        assertEquals("verifying, until the fresh record's checks answer", TrustChipMode.VERIFYING, caption(s))
        s.clearDerivedState(resetCounts = true)
    }

    /** A stale record's refetch is an adoption like any other: it ends the red with no tap and no notice. */
    @Test fun aStaleRefetchEndsItToo() = runTest {
        val s = fetching(this); runCurrent()
        s.recordVerification(failed)
        now = now.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1L)
        s.refreshAttestationIfStale(); runCurrent()
        assertEquals(now, s.attestation!!.fetchedAt)
        assertEquals(0, s.effectiveMismatchCount)
        assertEquals(TrustChipMode.VERIFYING, caption(s))
        s.clearDerivedState(resetCounts = true)
    }

    /** A re-verify whose fetch failed adopts nothing: the failed reply stays on the lock. */
    @Test fun aReverifyWhoseFetchFailedKeepsTheRedLock() = runTest {
        val s = fetching(this); runCurrent()
        s.recordVerification(failed)
        fetch = { throw IOException("unreachable") }
        s.reverify(); runCurrent()
        assertFalse(s.attestationFetchInFlight)
        assertEquals(1, s.effectiveMismatchCount)
        assertNotEquals(TrustChipMode.VERIFIED, caption(s))
        s.clearDerivedState(resetCounts = true)
    }
}
