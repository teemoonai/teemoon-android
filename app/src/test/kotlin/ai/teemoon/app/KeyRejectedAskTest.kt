// Android-first (1.1.2, the maintainer via pm 2026-11-26): near.ai rejecting the key is its own ask — fix key or don't send, never
// "retry verification", which re-asks with the same key and loops. The wire half is confidential's NearKeyRejectedTest.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustScopeText
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyRejectedAskTest {
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val model = "zai-org/KEY-REJECTED-PROBE"

    private fun TestScope.session(): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val record = AttestationRecord.preview.copy(model = model, modelCandidates = null, modelCandidatesListFailed = true, keyRejected = true)
        val near = Provider.nearAI.copy(id = record.providerID, model = model)
        val s = ConfidentialSession(this, { near }, credentialFor = { "sk-bad" },
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record
        s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        s.gpuAttestation = NrasVerification.Verified
        s.tlsAttestation = TlsAttestation.Verified
        runCurrent()
        return s
    }

    @Test fun theAskIsFixKeyOrDontSend() {
        val ask = E2EEAsk.make(hardFailure = false, pendingAsk = null, softButSealed = false, cause = null, keyRejected = true)
        assertEquals(TrustScopeText.KeyRejected.ASK_TITLE, ask.title)
        assertEquals(TrustScopeText.KeyRejected.ASK_MESSAGE, ask.message)
        assertEquals(listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend), ask.choices)
        assertFalse("no retry loop", ask.choices.contains(E2EESendChoice.RetryVerification))
        assertEquals(TrustScopeText.KeyRejected.FIX_KEY, E2EESendChoice.FixKey.label)
        assertFalse(E2EESendChoice.FixKey.isDestructive)
    }

    /** The list did fail too (it was asked with the same key), but its retry cannot pass: the key's ask outranks it and any soft ask. */
    @Test fun itOutranksTheListAndTheSoftAsks() {
        val both = E2EEAsk.make(hardFailure = false, pendingAsk = ConfidentialSession.PendingKind.HARDWARE, softButSealed = true, cause = null, tierGaveUp = true, enclaveListFailed = true, keyRejected = true)
        assertEquals(TrustScopeText.KeyRejected.ASK_TITLE, both.title)
        assertEquals(listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend), both.choices)
    }

    @Test fun aHardBreakStillOutranksIt() {
        val hard = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = "x", keyRejected = true)
        assertEquals("verification failed — sending blocked", hard.title)
        assertEquals(listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), hard.choices)
    }

    @Test fun withoutTheFlagTheListAskIsUnchanged() {
        val list = E2EEAsk.make(hardFailure = false, pendingAsk = null, softButSealed = false, cause = null, enclaveListFailed = true)
        assertEquals(E2EESendChoice.LIST_FAILED_TITLE, list.title)
        assertEquals(listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), list.choices)
    }

    /** As TrustPresentation builds it from the session: the snapshot carries the key's ask, its reason and a block. */
    @Test fun theSnapshotCarriesTheKeysAsk() = runTest {
        val s = session()
        assertTrue(s.keyRejectedAsks)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        val snap = trustSnapshot(s, Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model))
        assertEquals(TrustScopeText.KeyRejected.ASK_TITLE, snap.alertTitle)
        assertEquals(listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend), snap.sendChoices)
        assertEquals(TrustScopeText.KeyRejected.REASON, snap.e2eeDegradedReason)
    }
}
