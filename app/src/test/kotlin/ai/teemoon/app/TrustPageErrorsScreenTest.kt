package ai.teemoon.app

// protects: on the trust page every error of a check sits under the row it belongs to, and a page whose checks all passed has none and reads as it did.
// The errors move no colour, no verdict and no send. A code check that couldn't run is orange on both rungs, as on the iPhone, and an AMD
// model's key step never speaks of a quote.

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.NearFailure
import ai.teemoon.confidential.NearFailureLog
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.PROVENANCE_UNCHECKED_STEP
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.SnpLeg
import ai.teemoon.confidential.StepState
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustClaim
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TrustPageErrorsScreenTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }); NearAIModelCatalog.tierListSeenOverride = true }
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null }

    private val quote = "aa01"
    private val at = java.time.Instant.now()
    private fun shown(log: NearFailureLog = NearFailureLog(), change: (ConfidentialSession) -> Unit = {}): Pair<ConfidentialSession, TrustSnapshot> {
        val record = AttestationRecord.preview.copy(fetchedAt = at, nvidiaPayload = "{}", gpuIntelQuote = quote, gpuNodeHost = "node.example")
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, nearFailures = log),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""))
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        change(s)
        return s to trustSnapshot(s, p)
    }

    @Test fun aPageWhoseChecksPassedHasNoErrors() {
        // an error left from an earlier check of the probe or of NVIDIA is not this page's
        val log = NearFailureLog().apply {
            note(NearFailureLog.Subject.Probe("node.example"), listOf(NearFailure.teemoons("old", NearFailure.Sentence.UNFINISHED)))
            note(NearFailureLog.Subject.Gpu("{}"), listOf(NearFailure.teemoons("old", NearFailure.Sentence.UNFINISHED)))
        }
        val x = shown(log).second
        assertTrue((x.expert.hardware + listOfNotNull(x.expert.transport)).all { it.errors.isEmpty() && it.notices.isEmpty() })
        assertTrue(x.expert.errors.isEmpty() && x.expertNodes.all { it.errors.isEmpty() && it.jumpTitle != "genuine hardware" }); assertEquals(null, x.failure)
    }

    @Test fun eachErrorIsUnderItsRowAndMovesNothingElse() {
        val why = "a **server's** [text](https://evil.example)\n\u202e"
        val log = NearFailureLog().apply {
            note(NearFailureLog.evidence(quote), listOf(NearFailure.teemoons(why, NearFailure.Sentence.READ_QUOTE, NearFailure.Maker.INTEL)))
            note(NearFailureLog.Subject.Gpu("{}"), listOf(NearFailure.teemoons("gpu", NearFailure.Sentence.GPU_REFUSED, NearFailure.Maker.NVIDIA)))
            note(NearFailureLog.Subject.Probe("node.example"), listOf(NearFailure.teemoons("probe", NearFailure.Sentence.NODE_CERTIFICATE)))
        }
        val failing: (ConfidentialSession) -> Unit = { s ->
            s.dcapVerification = RecordDcapVerification(gpu = DcapVerification.Failed(why)); s.gpuAttestation = NrasVerification.Failed("x"); s.tlsAttestation = TlsAttestation.Failed("y") }
        val (with, a) = shown(log, failing); val (without, b) = shown(change = failing)
        fun words(row: EvidenceItem) = row.errors.map { it.failure.words }
        assertEquals(listOf(listOf("a **server's** [text](https://evil.example)"), listOf("gpu")), a.expert.hardware.map(::words))
        assertEquals(listOf("probe"), words(a.expert.transport!!))
        assertTrue("no control character reaches a row", a.expert.hardware.none { row -> row.detail.any { it.isISOControl() || it == '\u202e' } })
        assertEquals(listOf(b.heroTone, b.chip, b.isPaused, b.verdict.sendPolicy, b.sendChoices, b.expertNodes.map { it.status }, b.expert.hardware.map { it.state }),
            listOf(a.heroTone, a.chip, a.isPaused, a.verdict.sendPolicy, a.sendChoices, a.expertNodes.map { it.status }, a.expert.hardware.map { it.state }))
        assertEquals(listOf(without.sendPolicy, without.e2eeDegradedReason, without.confirmationKey(false)), listOf(with.sendPolicy, with.e2eeDegradedReason, with.confirmationKey(false)))
    }

    @Test fun aCodeCheckThatCouldntRunIsOrangeOnBothRungs() {
        val x = shown { it.imageProvenance = null; it.provenanceUnchecked = true }.second
        assertEquals(StepState.UNCHECKED, x.summary.provenanceState)
        assertEquals(TrustClaim.Status.ALERT, x.verdict.everydayClaims.single { it.id == "identity" }.status)
        x.expertNodes.single { it.id == "source" }.let { assertEquals(ChainNode.Status.ALERT, it.status); assertEquals(PROVENANCE_UNCHECKED_STEP, it.title); assertEquals("", it.detail) }
    }

    @Test fun anAmdModelsKeyStepNamesItsReport() {
        val record = AttestationRecord.preview.copy(sealedKey = null, modelIntelQuote = "", modelQuoteVerification = null,
            modelSnp = SnpLeg(ai.teemoon.confidential.SnpAuth.Unreachable("x"), ai.teemoon.confidential.ModelCandidates.Why.HARDWARE_UNREACHABLE, null, null))
        val state = AttestationState.VERIFYING
        val step = TrustChain.expert(record, state, AttestationSummary(record, state, false, null, null, null, 0, 0, false), null, "m").single { it.id == "bound" }
        assertEquals("checking the model's AMD hardware report…", step.detail)
    }
}
