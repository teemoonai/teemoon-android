// ports: teemoonTests/EnclaveListAskTests.swift (iOS v1.2.0; A8 body says retry verification)
// ports: teemoonTests/EnclaveListAskTests.swift (iOS v1.2.0; the ask selection and its copy; the wire half is confidential's EnclaveListReverifyTest)
//
// Audit 1.1.1 A8 (card trust-copy-sweep-111 v4): when near.ai's list of enclaves failed and nothing is in flight, the send
// asks to re-verify the list — not "still checking … wait", which waited on nothing.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnclaveListAskTest {
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    /** The ask exactly as TrustPresentation builds it, with no settle-timeout ask up. */
    private fun ask(s: ConfidentialSession) = E2EEAsk.make(hardFailure = s.degradeIsHardFailure, pendingAsk = null,
        softButSealed = s.softButSealed, cause = s.e2eeDegradedReason, tierGaveUp = s.tierGaveUp, enclaveListFailed = s.enclaveListFailedAsks)

    /** A verified session on a model of its own whose near.ai tier is known (an unknown tier is itself a check in flight), the list [listFailed]. */
    private fun TestScope.session(listFailed: Boolean = true): ConfidentialSession {
        val model = "zai-org/A8-LIST-PROBE"
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val record = AttestationRecord.preview.copy(model = model, modelCandidates = null, modelCandidatesListFailed = listFailed)
        val near = Provider.nearAI.copy(id = record.providerID, model = model)
        val s = ConfidentialSession(this, { near }, credentialFor = { "" },
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record
        s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        s.gpuAttestation = NrasVerification.Verified
        s.tlsAttestation = TlsAttestation.Verified
        runCurrent()
        return s
    }

    /** 1.1.2 (iOS, aFailedListOffersRetryOrDontSend): a failed list is no sealed send. The ask offers retry or don't send, never "send anyway". */
    @Test fun aFailedListOffersRetryOrDontSend() = runTest {
        val s = session()
        assertFalse(s.verdictsPending)
        assertEquals("teemoon couldn't load near.ai's list of enclaves for this model.", s.e2eeDegradedReason)
        assertTrue(s.enclaveListFailedAsks)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertFalse("near.ai's list not loading is not tamper", s.degradeIsHardFailure)
        val ask = ask(s)
        assertEquals("couldn't load near.ai's list of enclaves", ask.title)
        assertEquals(E2EESendChoice.LIST_FAILED_MESSAGE, ask.message)
        assertEquals(listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), ask.choices)
        assertEquals(listOf("retry verification", "don't send"), ask.choices.map { it.label })
    }

    /**
     * 1.1.2 (iOS aFailedListNeverOffersASend): something else in flight or another couldn't-check beside it: still no sealed send, still the
     * list's ask. (iOS also holds a refetch in flight here; Android's attestationFetchInFlight is private to the session, and the gate has no
     * refetching term to test.)
     */
    @Test fun aFailedListNeverOffersASend() = runTest {
        // an NVIDIA check that has not answered
        val gate = CompletableDeferred<NrasVerification>()
        val held = ConfidentialSession(this, { Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = "zai-org/A8-LIST-PROBE") }, credentialFor = { "" },
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, verifyNras = { _, _ -> gate.await() }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        NearAIModelCatalog.recordTiers(mapOf("zai-org/A8-LIST-PROBE" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val rec = AttestationRecord.preview.copy(model = "zai-org/A8-LIST-PROBE", nvidiaPayload = "{}", modelCandidatesListFailed = true)
        held.attestation = rec; held.lastRequestUsedE2EE = true
        held.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        held.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); held.tlsAttestation = TlsAttestation.Verified
        held.verifyGpu(rec); runCurrent()
        assertTrue(held.verdictsPending)
        val intel = session()
        intel.dcapVerification = RecordDcapVerification(gateway = upToDate, model = DcapVerification.Unchecked("collateral: pcs unreachable"))
        for ((name, s) in listOf("pending" to held, "intel" to intel)) {
            assertEquals(name, TrustSendPolicy.BLOCK, s.sendPolicy)
            assertTrue(name, s.enclaveListFailedAsks)
            assertFalse("$name offered send anyway", ask(s).choices.contains(E2EESendChoice.SendSealedUnconfirmed))
        }
        gate.complete(NrasVerification.Verified); runCurrent()
        val clean = session(listFailed = false)
        assertFalse(clean.enclaveListFailedAsks)
    }

    /** A hard verdict is never softened into a list ask; a failed list outranks a settle-timeout ask (nothing may send, 1.1.2). */
    @Test fun theNewAskNeverOutranksAHardBreakButOutranksAPendingAsk() {
        val soft = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = "x", enclaveListFailed = true)
        assertEquals("verification failed — sending blocked", soft.title)
        val pendingAsk = E2EEAsk.make(hardFailure = false, pendingAsk = ConfidentialSession.PendingKind.HARDWARE, softButSealed = true, cause = null, enclaveListFailed = true)
        assertEquals(E2EESendChoice.LIST_FAILED_TITLE, pendingAsk.title)
        assertEquals(listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), pendingAsk.choices)
    }

    /** iOS: the expert "bound" node and the everyday sealed row follow the listed state, so no green mark beside "couldn't load near.ai's list". */
    @Test fun theSealedAndBoundMarksFollowAFailedList() = runTest {
        val failed = session()
        val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = "zai-org/A8-LIST-PROBE")
        val snap = trustSnapshot(failed, near)
        assertEquals(ai.teemoon.confidential.TrustClaim.Status.ALERT, snap.verdict.everydayClaims.first { it.id == "sealed" }.status)
        assertEquals(ChainNode.Status.ALERT, snap.expertNodes.first { it.id == "bound" }.status)
    }
}
