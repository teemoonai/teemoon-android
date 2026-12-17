// ports: teemoonTests/UnsealedTurnReverifyTests.swift (iOS v1.2.1; backlog #11: an unsealed turn's block and re-verify)
//
// docs/VERIFY_FAILURES.md row 76 (`send.wentPlain`), gap 11 (iOS): a turn that recorded `lastRequestUsedE2EE == false` held the hard block
// through any number of same-context re-verifies; only a provider or model switch cleared it, though the block's own ask says
// "sending is blocked until this re-verifies." and offers "retry verification".
//
// The rule (iOS TLA+ TeemoonTrust `plainRec`, PlainBlocksItsRecordOnly): the block holds on the record the unsealed turn went out
// under. A newly adopted record clears it for NEW sends, which its own verdicts then gate; the old turn keeps its mark, which is the
// persisted `Message.isE2EE` written when the turn ended, not session state.
//
// iOS sets `freezeAttestationFixtures` so adopt() launches no live verifier and the planted verdicts stay. Android's session has no
// such switch: adopt() resets each verdict (verifyDcap/verifyGpu/verifyTls/verifyImageProvenance), so [adoptFrozen] puts the planted
// ones back after it, which is what the freeze leaves on iOS. The clearing under test happens inside adopt() itself.
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnsealedTurnReverifyTest {
    /** A verified session whose last turn went out unsealed (the turn's report said not E2EE). */
    private fun wentPlain(): ConfidentialSession {
        val listed = ModelCandidatesTest.listedFor(List(3) { ModelCandidates.Result.Clean })
        val s = SendGateRuleTest().also { it.offline() }.baselineSession(AttestationRecord.preview.copy(modelCandidates = listed,
            gpuNodeReport = SendGateRuleTest().dstackReport(listed.enclaves.first().instanceID)))
        s.lastRequestUsedE2EE = false
        s.lastE2EEFailReason = "the server rejected the request (http 500)."
        return s
    }

    /**
     * The record a same-context re-verify's fetch brings back. Its content doesn't matter here: what the session does on adopting one does
     * (the fetch path calls `adopt` only on a successful fetch).
     */
    private fun refetched(s: ConfidentialSession): AttestationRecord = s.attestation!!

    /** adopt(), with the planted verdicts kept (iOS's freezeAttestationFixtures: no live verifier replaces them). */
    private fun adoptFrozen(s: ConfidentialSession, record: AttestationRecord) {
        val dcap = s.dcapVerification; val gpu = s.gpuAttestation; val tls = s.tlsAttestation; val image = s.imageProvenance
        s.adopt(record, s.activeProvider!!)
        s.dcapVerification = dcap; s.gpuAttestation = gpu; s.tlsAttestation = tls; s.imageProvenance = image
    }

    @Test fun theUnsealedTurnBlocksHard() {
        val s = wentPlain()
        assertTrue(s.sendPolicy == TrustSendPolicy.BLOCK && s.degradeIsHardFailure)
        assertEquals("the server rejected the request (http 500).", s.e2eeDegradedReason)
    }

    /** Red before the fix: adopt() kept `lastRequestUsedE2EE == false`, so the re-verified record still blocked hard. */
    @Test fun aReverifiedRecordClearsTheBlockForNewSends() {
        val s = wentPlain()
        adoptFrozen(s, refetched(s))
        assertNotEquals("the unsealed turn belongs to the record it went out under", false, s.lastRequestUsedE2EE)
        assertNull(s.lastE2EEFailReason)
        assertFalse(s.degradeIsHardFailure)
        assertEquals("the new record's verdicts gate the next send", TrustSendPolicy.ALLOW, s.sendPolicy)
        assertNotEquals(AttestationState.DEGRADED, s.attestationState)
    }

    /** The new record still gates: a re-verify that lands evidence blocks on that evidence, never on the old turn. */
    @Test fun aReverifiedRecordWithEvidenceStillBlocks() {
        val s = wentPlain()
        adoptFrozen(s, refetched(s))
        s.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch")
        assertTrue(s.sendPolicy == TrustSendPolicy.BLOCK && s.degradeIsHardFailure)
        assertEquals("the model node's tls certificate doesn't match its attestation.", s.e2eeDegradedReason)
    }

    /** A re-verify whose fetch failed adopts nothing (row 7): the old record and its block stay. */
    @Test fun aReverifyWhoseFetchFailedKeepsTheBlock() {
        val s = wentPlain()
        s.attestationFetchFailed = true
        assertEquals(false, s.lastRequestUsedE2EE)
        assertTrue(s.sendPolicy == TrustSendPolicy.BLOCK && s.degradeIsHardFailure)
    }

    /** A turn in flight when a record lands keeps its own outcome: only a recorded unsealed turn is cleared. */
    @Test fun aTurnInFlightIsNotTouched() {
        val s = wentPlain()
        s.lastRequestUsedE2EE = true
        s.lastE2EEFailReason = null
        adoptFrozen(s, refetched(s))
        assertEquals(true, s.lastRequestUsedE2EE)
    }

    /** An unsealed turn under the new record blocks again: the rule is per record, not once per chat. */
    @Test fun anUnsealedTurnUnderTheNewRecordBlocksAgain() {
        val s = wentPlain()
        adoptFrozen(s, refetched(s))
        s.beginRequest(expectingE2EE = false)
        assertTrue(s.sendPolicy == TrustSendPolicy.BLOCK && s.degradeIsHardFailure)
    }
}
