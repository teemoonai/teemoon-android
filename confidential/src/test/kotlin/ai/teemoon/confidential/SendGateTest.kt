// Ported from teemoonTests/SendGateTests.swift (iOS port pending (1.3.2))
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MODEL = "zai-org/SEND-GATE"

class SendGateTest {
    private var stands = true
    private val here = object : SendGate.Now {
        override fun tapStands() = stands
        override fun addressStands() = stands
        override fun stillPicked() = stands
        override fun addressPicked(): String? = near.endpoint
        override fun engineBusy() = false
    }
    private val gate = SendGate(null, here)
    private val cloud = Provider.fireworks.copy(model = "m")

    private fun ask(place: Provider, startedAttestable: Boolean = false) = SendRequest(place, "k", Asker.CHAT, images = 0, seesImages = false, startedAttestable = startedAttestable)
    private fun refused(d: SendDecision) = (d as SendDecision.Refuse).refusal.reason

    // protects: a place that promises encryption is never let out plain, by a chat or a title
    @Test fun aPlaceThatPromisesEncryptionNeverGoesPlain() = runTest {
        assertEquals(SendRefusal.Reason.NoSeal, refused(gate.decide(ask(Provider.nearAI))))
        assertEquals(SendRefusal.Reason.NoSeal, refused(gate.decideNow(ask(Provider.nearAI))))
        assertNull(Protection.Plain.of(ask(Provider.nearAI)))
    }

    // protects: a turn that began on an encrypted model is not finished on a plain one
    @Test fun aTurnThatBeganEncryptedNeverGoesPlain() = runTest {
        assertEquals(SendRefusal.Reason.NoLongerEncrypted, refused(gate.decide(ask(cloud, startedAttestable = true))))
    }

    // protects: the clearance is not a permit: what moved after the decision stops the first request
    @Test fun whatMovedAfterTheDecisionStopsTheFirstRequest() = runTest {
        val clearance = (gate.decide(ask(cloud)) as SendDecision.Send).clearance
        val go = clearance.beforeFirst() as RequestDecision.Go
        assertTrue(go.permit.protection is Protection.Plain)
        stands = false
        assertEquals(SendRefusal.Reason.PlaceChanged, (clearance.beforeFirst() as RequestDecision.Stop).refusal.reason)
        assertEquals(SendRefusal.Reason.PlaceChanged, clearance.running(go.permit)?.reason)
    }

    // MARK: - a new record during a turn

    private val record = AttestationRecord.preview.copy(model = MODEL)
    private val near = Provider.nearAI.copy(id = record.providerID, model = MODEL)
    private var seconds = 0L
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    @After fun forgetTiers() = NearAIModelCatalog.resetTierCache()

    private fun ConfidentialSession.passes(next: AttestationRecord) {
        attestation = next; lastRequestUsedE2EE = true
        imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        dcapVerification = RecordDcapVerification(upToDate, upToDate, listed = next.modelCandidates?.enclaves.orEmpty().map { upToDate })
        gpuAttestation = NrasVerification.Verified; tlsAttestation = TlsAttestation.Verified
    }

    private fun runningOn(service: String): AttestationRecord {
        val enclave = ModelCandidates.Enclave(SendGateRuleTest().iid("one"), "", "", keyProviderID = service, mrKMS = null, ModelCandidates.Result.Clean)
        return record.copy(modelCandidates = ModelCandidates.Listed(listOf(enclave)), gpuNodeReport = SendGateRuleTest().dstackReport(enclave.instanceID))
    }

    private suspend fun TestScope.movesTo(next: AttestationRecord, from: AttestationRecord = record, ageAnswered: Boolean = false, late: Long = 0): List<RequestDecision> {
        NearAIModelCatalog.recordTiers(mapOf(near.model to NearAIModelCatalog.Confidentiality.TEE_OWN)); seconds = 0
        val session = ConfidentialSession(backgroundScope, { near }, credentialFor = { "" }, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt.plusSeconds(seconds) }))
        session.passes(from)
        val clearance = (SendGate(session, here).decide(ask(near)) as SendDecision.Send).clearance
        val first = (clearance.beforeFirst() as RequestDecision.Go).permit
        val sent = SendPermit(first.place, first.apiKey, first.protection, ageAnswered)
        session.passes(next); seconds = late
        assertEquals("precondition: the policy alone allows", TrustSendPolicy.ALLOW, session.sendPolicy)
        return listOf(clearance.beforeNext(sent), clearance.beforeRetry(sent))
    }

    private fun checksChanged(d: RequestDecision) = assertEquals(SendRefusal.Reason.ChecksChanged, (d as RequestDecision.Stop).refusal.reason)

    // protects: a turn moves to a new record, but never to one whose key another key service holds
    @Test fun aNewRecordFromAnotherKeyServiceEndsTheTurn() = runTest {
        val next = runningOn("a").copy(gpuNonce = "next")
        movesTo(next, from = runningOn("a")).forEach { assertTrue((it as RequestDecision.Go).permit.seal!!.context.attestation === next) }
        movesTo(next, from = runningOn("b")).forEach(::checksChanged)
    }

    // protects: "send anyway" about a record past its hour is about that record alone
    @Test fun anAnswerAboutARecordsAgeDoesNotCoverTheNextRecord() = runTest {
        movesTo(record.copy(gpuNonce = "next"), ageAnswered = true, late = 2 * ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS).forEach(::checksChanged)
    }
}
