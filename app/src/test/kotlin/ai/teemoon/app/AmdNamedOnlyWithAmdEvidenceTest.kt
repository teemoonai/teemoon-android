package ai.teemoon.app

// protects: the trust copy names AMD only when the model's evidence includes an AMD hardware report (parity round, the
// maintainer's call, 2026-12-17). For an Intel-only model the genuine-hardware subtitle and every "what you still trust" line
// read exactly as they did before 1.2.2; for a model with an AMD report they name AMD beside Intel and NVIDIA.
// iOS port pending (1.2.2).

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.SnpLaunch
import ai.teemoon.confidential.SnpLeg
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmdNamedOnlyWithAmdEvidenceTest {
    private val key = ByteArray(32) { 7 }
    private val leg = SnpLeg(ai.teemoon.confidential.SnpProofStandIn.VERIFIED, null, key + ByteArray(32), SnpLaunch("c".repeat(64), null, "1".repeat(40), "0".repeat(64), null))
    private val intel = AttestationRecord.preview.copy(nvidiaPayload = "{}")
    private val amd = intel.copy(modelEd25519PubKey = key, modelIntelQuote = "", modelSnp = leg, modelQuoteVerification = leg.verification)

    private fun summary(r: AttestationRecord) = AttestationSummary(r, AttestationState.OK, true, null, null, null, 0, 0, false)
    private fun session(r: AttestationRecord): ConfidentialSession {
        val p = Provider.nearAI.copy(id = r.providerID, model = r.model ?: Provider.nearAI.model)
        return ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { r.fetchedAt }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())).also { it.attestation = r }
    }
    private fun expert(r: AttestationRecord) = ExpertSections.make(session(r), summary(r), "glm", "near.ai")

    /** The approved text, verbatim (the maintainer 2026-12-26): an Intel-only model reads exactly this. */
    @Test fun anIntelOnlyModelNamesIntelAndNvidia() {
        assertNull("the Intel-only fixture carries no AMD report", summary(intel).snpState)
        val x = expert(intel)
        assertEquals("real, tamper-resistant chips — vouched for by Intel and NVIDIA themselves, not by near.ai.", x.hardwareSubtitle)
        assertEquals("you still trust that the public code is honest. you also trust Intel and NVIDIA chips to protect your data.",
            x.residualEveryday)
        assertEquals("you trust Intel's and NVIDIA's hardware roots and attestation services.", x.residualExpert.single { it.first == "cpu" }.second)
        val text = listOf(
            "the model reads your plaintext in the enclave. you trust hardware to block outside access.",
            "you trust near.ai's open-source code to be safe. anyone can audit it.",
            "you trust Intel's and NVIDIA's hardware roots and attestation services.")
        assertEquals("one text on both pages", text, x.residualExpert.map { it.second })
        assertEquals(text, RESIDUAL_TRUST)
        assertEquals(text, residualTrust(summary(intel)))
        val all = listOf(x.hardwareSubtitle, x.residualEveryday) + x.residualExpert.map { it.second } + residualTrust(summary(intel))
        assertTrue(all.none { it.contains("amd", ignoreCase = true) })
    }

    /** A model whose evidence includes an AMD report names AMD in each place. */
    @Test fun aModelWithAnAmdReportNamesAmd() {
        assertNotNull(summary(amd).snpState)
        val x = expert(amd)
        assertEquals("real, tamper-resistant chips — vouched for by Intel, AMD and NVIDIA themselves, not by near.ai.", x.hardwareSubtitle)
        assertEquals("you still trust that the public code is honest. you also trust Intel, AMD and NVIDIA chips to protect your data.",
            x.residualEveryday)
        assertEquals("you trust Intel's, AMD's and NVIDIA's hardware roots and attestation services.", x.residualExpert.single { it.first == "cpu" }.second)
        assertEquals("you trust Intel's, AMD's and NVIDIA's hardware roots and attestation services.", residualTrust(summary(amd)).last())
    }
}
