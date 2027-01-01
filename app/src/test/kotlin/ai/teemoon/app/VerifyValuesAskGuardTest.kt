// ports: teemoonTests/VerifyValuesGateGuardTests.swift (iOS, not in its public tree; the ask half: iOS reads ChatViewModel.e2eeAsk; Android's ask is the trust
//        snapshot's, E2EEAsk in SendChoices.kt) and teemoonTests/VerifyValuesTests.swift (iOS, not in its public tree; onlyAPassingVerdictIsWritten, through the
//        snapshot that reads the verdict, as iOS's goes through ConfidentialSession.trustVerdict)
//
// The trust rule on the app side: with every recorded value planted (all failing, then all passing) the ask
// the composer shows, the verdict, the proof and the policy are exactly what they were. The full sendgate sweep of the ask's
// inputs is :confidential's VerifyValuesGateGuardTest; this one compares the ask itself on the sessions the app tests build.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapOutcome
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.FetchValues
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.LastPassingFile
import ai.teemoon.confidential.LastPassingStore
import ai.teemoon.confidential.LegRecord
import ai.teemoon.confidential.ListFailure
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.NrasOutcome
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.PcsStatus
import ai.teemoon.confidential.RecipeDigests
import ai.teemoon.confidential.RecordDcapOutcome
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TlsProbeCheck
import ai.teemoon.confidential.TlsProbeOutcome
import ai.teemoon.confidential.TransportStatus
import ai.teemoon.confidential.VerifyLeg
import ai.teemoon.confidential.VerifyValues
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class VerifyValuesAskGuardTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")

    private fun everyValueFailing() = VerifyValues(
        fetch = FetchValues(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", "203.0.113.7", TransportStatus.Http(503)),
            LegRecord(VerifyLeg.EnclaveList, "cloud-api.near.ai", status = TransportStatus.Transport("tooLarge"))), ListFailure.OVER8),
        dcap = RecordDcapOutcome(gateway = DcapOutcome.DebugTD, model = DcapOutcome.CollateralEvidence(PcsStatus("tcb", TransportStatus.Http(404)), "x"),
            gpu = DcapOutcome.CrossCheck, listed = listOf(DcapOutcome.ListedNoQuote, DcapOutcome.Verified(DcapTcbStatus.REVOKED, "", ""))),
        nras = mapOf(VerifyLeg.Model to NrasOutcome.VerdictFail, VerifyLeg.Listed(1) to NrasOutcome.Unreachable(TransportStatus.Http(503))),
        tlsProbe = TlsProbeCheck(TlsProbeOutcome.LiveCertDiffers, fingerprint = "aa", liveSPKI = "bb", status = TransportStatus.Http(200)),
        recipe = RecipeDigests("0".repeat(64), "1".repeat(64), "c", "p"))

    private fun everyValuePassing(): VerifyValues {
        val ok = DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        return VerifyValues(fetch = FetchValues(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", status = TransportStatus.Http(200)))),
            dcap = RecordDcapOutcome(gateway = ok, model = ok), nras = mapOf(VerifyLeg.Model to NrasOutcome.Verified),
            tlsProbe = TlsProbeCheck(TlsProbeOutcome.Verified, fingerprint = "aa", liveSPKI = "aa"), recipe = RecipeDigests("aa", "aa", "c", "p"))
    }

    private fun provider(record: AttestationRecord) = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)

    /** A verified near.ai session (SendGateChoicesKitTest's baseline), then [degrade]. */
    private fun session(record: AttestationRecord = AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now()), store: LastPassingStore? = null,
                        services: ConfidentialSession.Services = ConfidentialSession.Services(skipLiveAttestation = true),
                        degrade: (ConfidentialSession) -> Unit = {}): ConfidentialSession {
        val p = provider(record)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = services,
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()), lastPassingStore = store)
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate, listed = record.modelCandidates?.enclaves?.map { upToDate } ?: emptyList())
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        degrade(s)
        return s
    }

    /** What the composer and the trust sheet show, minus the record itself (which carries the planted fetchValues). */
    private data class Shown(val title: String, val message: String, val choices: List<E2EESendChoice>, val bypass: String?, val composer: Any,
                             val chainHalted: Boolean, val paused: Boolean, val verdict: Any, val chip: Any, val heroTone: Any, val metaLine: String,
                             val reason: String?, val proof: Any, val expertNodes: Any, val reportText: String, val state: Any)

    private fun shown(s: ConfidentialSession, record: AttestationRecord): Shown {
        val t = trustSnapshot(s, provider(record))
        return Shown(t.alertTitle, t.alertMessage, t.sendChoices, t.bypassLabel, t.composerPolicy, t.chainHalted, t.isPaused, t.verdict, t.chip,
            t.heroTone, t.metaLine, t.e2eeDegradedReason, t.proof, t.expertNodes, t.reportText, t.state)
    }

    private val unreachedRecord = AttestationRecord.preview.copy(modelCandidates = ModelCandidates.Listed(List(3) { i ->
        ModelCandidates.Enclave("i$i".toByteArray().joinToString("") { "%02x".format(it) }, "c$i", "a", null, null, ModelCandidates.Result.Clean) }),
        modelCandidatesListFailed = false, gpuNodeReport = null, gpuIntelQuote = null, fetchedAt = java.time.Instant.now())

    private val cases: List<Triple<String, AttestationRecord, (ConfidentialSession) -> Unit>> = listOf(
        Triple("verified", AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now())) { _ -> },
        Triple("dcap failed (hard)", AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now())) { s -> s.dcapVerification = s.dcapVerification?.copy(model = DcapVerification.Failed("signature invalid")) },
        Triple("dcap unchecked (soft)", AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now())) { s -> s.dcapVerification = s.dcapVerification?.copy(model = ai.teemoon.confidential.DcapVerifier.collateralUnavailable(IOException("pcs unreachable"))) },
        Triple("nras inconclusive", AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now())) { s -> s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable") },
        Triple("tls failed", AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now())) { s -> s.tlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint") },
        Triple("list failed", AttestationRecord.preview.copy(modelCandidates = null, modelCandidatesListFailed = true, fetchedAt = java.time.Instant.now())) { _ -> },
        Triple("read node unreached", unreachedRecord) { _ -> },
        Triple("key absent", AttestationRecord.preview.copy(modelOSImageHash = null, sealedKey = null, modelQuoteVerification = null, modelIntelQuote = null,
            modelCandidates = null, modelCandidatesListFailed = false, fetchedAt = java.time.Instant.now())) { _ -> },
        Triple("pending", AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now())) { s -> s.gpuAttestation = null },
    )

    @Test fun theAskTheComposerShowsNeverMovesWithEveryValueRecorded() {
        for ((name, record, degrade) in cases) {
            val before = shown(session(record, degrade = degrade), record)
            for ((label, values) in listOf("failing" to everyValueFailing(), "passing" to everyValuePassing())) {
                val s = session(record, degrade = degrade)
                s.verifyValues = values
                s.attestation?.let { s.attestation = it.copy(fetchValues = values.fetch) }
                assertEquals("$name: every value $label moved what is shown", before, shown(s, record))
            }
        }
    }

    /**
     * The snapshot hands the session exactly LastPassingRule.isOk over the verdict it built (iOS: trustVerdict → rememberIfPassing): a verdict
     * that isn't ok writes nothing, and the snapshot is the same as it was without a store. The positive write is :confidential's
     * (LastPassingStoreTest, LastPassingRuleTest): no session the app tests can build reaches every check passed, since the listed
     * enclaves' trust scopes are the confidential module's internals.
     */
    @Test fun aSnapshotThatIsNotOkWritesNothing() {
        var writes = 0
        val store = LastPassingStore(object : LastPassingFile {
            override fun read(): ByteArray? = null
            override fun write(data: ByteArray) { synchronized(this) { writes++ } }
            override fun remove() {}
        })
        val record = AttestationRecord.preview.copy(nvidiaPayload = "{}", fetchedAt = java.time.Instant.now())
        NearAIModelCatalog.recordTiers(mapOf(provider(record).model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        try {
            for ((name, _, degrade) in cases) {
                val s = session(record, store) { it.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); degrade(it) }
                val t = trustSnapshot(s, provider(record))
                assertFalse("$name: precondition, not ok", ai.teemoon.confidential.LastPassingRule.isOk(t.verdict, t.chainHalted, t.summary.everyCheckPassed))
                val bare = session(record) { it.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); degrade(it) }
                assertEquals("$name: a store changes nothing shown", shown(bare, record), shown(s, record))
            }
            Thread.sleep(200)
            assertEquals(0, writes)
        } finally { NearAIModelCatalog.tierListSeenOverride = null }
    }

    /** The app's send gate, asks and their wiring never name a typed outcome or a recorded value (iOS theGateNeverReadsTheRecordedValues). */
    @Test fun theAppsGateFilesNeverReadTheRecordedValues() {
        val names = listOf("verifyValues", "fetchValues", "VerifyValues", "FetchValues", "LegRecord", "LastPassing", "lastPassing", "rememberIfPassing",
            "DcapOutcome", "NrasOutcome", "TlsProbeOutcome", "TlsProbeCheck", "RecipeDigests", "PcsStatus", "TransportStatus",
            // the SDK's errors as the trust page shows them, and a failure's words for the page
            "NearFailure", "nearFailures", "TrustPageErrors", "IntelNotice", "Check?.failures", "check?.failures", "Check.failures", "check.failures", "ailure.said", "ailure?.said", "ailure.plain", "ailure?.plain")
        val dir = File("src/main/kotlin/ai/teemoon/app").also { assertTrue("run from the module dir", it.isDirectory) }
        for (path in listOf("SendChoices.kt", "GatedSend.kt", "ChatViewModel.kt", "ReverifyGate.kt", "SendRefetchGate.kt", "ChatGeneration.kt")) {
            val source = File(dir, path).readText()
            for (name in names) assertFalse("$path reads $name", source.contains(name))
        }
    }
}
