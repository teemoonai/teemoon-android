package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.CollateralHttpException
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DcapVerifier
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.StepState
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * DECISION 2026-12-02, the maintainer (the planning notes, "DECISION 2026-12-02"): the provenance asks say "verified
 * hardware key" only when DCAP verified, otherwise "the model's hardware key". The audit found the LOW at shipped 1.1.1:
 * Intel unreachable + image provenance pending → "your message would still be sealed to the model's verified hardware key…".
 *
 * On this line the provenance asks no longer exist on Android: 1ec0dcad (1.1.2, iOS) removed
 * PROVENANCE_ONLY_MESSAGE / PROVENANCE_PENDING_MESSAGE / PROVENANCE_UNCHECKED_MESSAGE and PendingKind's provenance case,
 * so image provenance never asks. This holds the decision for the state the audit named, through the real session and
 * trustSnapshot (the ask the chat shows is built there), and the behavior ledger keeps the phrase out of the sources.
 */
class ProvenanceAskClaimTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
    }
    @After fun online() { NearAIModelCatalog.resetTierCache() }

    @Test fun intelUnreachableWithProvenanceUncheckedNeverClaimsAVerifiedHardwareKey() {
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        NearAIModelCatalog.recordTiers(mapOf(p.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val sess = ConfidentialSession(scope, { p }, services = ConfidentialSession.Services(skipLiveAttestation = true),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        sess.attestation = preview; sess.lastRequestUsedE2EE = true
        sess.gpuAttestation = NrasVerification.Verified; sess.tlsAttestation = TlsAttestation.Verified
        // Intel answered nothing (status -1), classified by the real verifier; GitHub didn't answer either
        val outage = DcapVerifier.collateralUnavailable(CollateralHttpException(-1, "api.trustedservices.intel.com", "/sgx/certification/v4/tcb"))
        sess.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""), model = outage)
        sess.imageProvenance = null; sess.provenanceUnchecked = true

        val snap = trustSnapshot(sess, p)
        assertEquals("precondition: Intel couldn't be asked", StepState.UNCHECKED, snap.summary.dcapState)
        assertTrue("precondition: provenance unchecked", snap.summary.provenanceUnchecked)
        assertEquals("precondition: the session degrades", AttestationState.DEGRADED, snap.state)
        for (text in listOf(snap.alertTitle, snap.alertMessage) + snap.sendChoices.map { it.label })
            assertFalse("the ask claims a verified hardware key while Intel is unchecked: \"$text\"", text.contains("verified hardware key"))
    }

    /** The sealed-but-unconfirmed ask the soft states use names the key without "verified" (approved 2026-11-06). */
    @Test fun theStillCheckingAskNamesTheKeyWithoutVerified() {
        assertFalse(E2EESendChoice.STILL_CHECKING_MESSAGE.contains("verified"))
        assertTrue(E2EESendChoice.STILL_CHECKING_MESSAGE.contains("locked to the model's key"))
    }
}
