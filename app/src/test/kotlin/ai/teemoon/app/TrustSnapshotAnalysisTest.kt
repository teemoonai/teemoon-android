// android-only: the send glide's active-arm stall (2026-12-07). MainStallWatch on the Pixel: every stall was one Choreographer
// frame of 460-545 ms, 1-3 per send, inside AppRoot's trustSnapshot → ExpertSections.make / modelNodeAudit → EnclaveGrouping.groups
// → PlaintextExposure.analyze, ProvenanceParsing and MeasuredConfig over the model layer's ~50 KB YAML: run twice per snapshot,
// at every change of the session, on the main thread, and again for each send's refetched record with the same texts.
// Held here: the parses run once per text (TextMemo), off the main thread as the record and the model layer land
// (EnclaveGrouping.warmParses), and a grouping once per record; the snapshot on the main thread finds them kept.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.EnclaveGrouping
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelLayerFetch
import ai.teemoon.confidential.ModelLayerVerification
import ai.teemoon.confidential.PlaintextExposure
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.VerifyWork
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TrustSnapshotAnalysisTest {
    @After fun down() { NearAIModelCatalog.resetTierCache() }

    private fun res(n: String) = Json.parseToJsonElement(File("../confidential/src/test/resources/fixtures/nearai-trust/$n").readText()).jsonObject
    private val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
    private val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
    private val yaml = File("../confidential/src/test/resources/fixtures/glm53flash_compose.yaml").readText()
    private val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content,
        modelComposePath = "prod/replay.yaml", modelComposeCommit = "0".repeat(40))
    private val near = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
    private val oneImage = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())

    private fun session(scope: CoroutineScope, services: ConfidentialSession.Services): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(near.model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return ConfidentialSession(scope, { near }, credentialFor = { "sk-fake-0" }, services = services, sealedModels = SealedModels(InMemorySealedModelStore()))
    }

    private data class Counts(val analyses: Int, val groupings: Int, val made: Int) {
        operator fun minus(o: Counts) = Counts(analyses - o.analyses, groupings - o.groupings, made - o.made)
    }
    private fun counts() = Counts(PlaintextExposure.analyses, EnclaveGrouping.groupings, ExpertSections.made)

    /** 10 snapshots of one record, then 10 of the next send's refetched record (same texts, new objects): the parses run once per text. */
    @Test fun snapshotsParseEachTextOnceAndGroupEachRecordOnce() = runTest {
        val s = session(this, ConfidentialSession.Services(skipLiveAttestation = true, verifyManifests = null, fetchModelLayerManifest = null,
            verifyDcap = null, verifyNras = null, verifyTls = null, tierDeadlineMs = null))
        s.dcapVerification = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        fun land(r: AttestationRecord, layer: String) { s.attestation = r; s.modelLayerManifest = layer; s.modelLayerVerification = ModelLayerVerification.VERIFIED; s.imageProvenance = oneImage }
        // a text no other test parsed, so the first count is this test's own
        val mine = yaml + "\n# snapshotsParseEachTextOnceAndGroupEachRecordOnce\n"
        land(record, mine)
        val c0 = counts()
        repeat(10) { trustSnapshot(s, near, audit = AuditIndex.shared) }
        val first = counts() - c0
        land(record.copy(fetchedAt = record.fetchedAt.plusSeconds(1)), String(mine.toCharArray()))
        val c1 = counts(); val t1 = System.nanoTime()
        repeat(10) { trustSnapshot(s, near, audit = AuditIndex.shared) }
        val ms = (System.nanoTime() - t1) / 10 / 1e6
        val second = counts() - c1
        println("[sendglide] 10 snapshots, record 1: $first; record 2 (same texts): $second; record 2's snapshot ${"%.2f".format(java.util.Locale.US, ms)} ms on this JVM")
        assertTrue("record 1: the exposure analysed ${first.analyses} times over 10 snapshots: once per text", first.analyses <= 1)
        assertTrue("record 1: grouped ${first.groupings} times over 10 snapshots: once per record and flags (the node audit's, the expert sections')", first.groupings <= 2)
        assertEquals("record 2, the same texts: no analysis", 0, second.analyses)
        assertTrue("record 2: grouped ${second.groupings} times: once per record and flags", second.groupings <= 2)
    }

    /** As AppRoot reads it: after the record and the model layer land, the main thread's snapshots run no analysis of their own. */
    @Test fun theMainThreadsSnapshotRunsNoAnalysis() {
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        val mainDispatcher = main.asCoroutineDispatcher()
        val layer = yaml + "\n# theMainThreadsSnapshotRunsNoAnalysis\n"
        // no DCAP pass, so (a) never binds and nothing asks GitHub for compose files (ProvenanceService.default is the real one)
        val services = ConfidentialSession.Services(directBase = { "https://node.example" }, fetchRecord = { _, _, _, _, _ -> record }, verifyDcap = null,
            fetchModelLayerManifest = { _, _, _ -> ModelLayerFetch.Verified(layer) }, verifyManifests = { oneImage },
            verifyNras = null, verifyTls = null, tierDeadlineMs = null, offMainWork = VerifyWork.dispatcher)
        val sessionScope = CoroutineScope(mainDispatcher + kotlinx.coroutines.SupervisorJob())
        var during: Int
        try {
            kotlinx.coroutines.runBlocking(mainDispatcher) {
                val s = session(sessionScope, services)
                s.refreshAttestation()
                kotlinx.coroutines.withTimeout(20_000) { while (s.attestation == null || s.modelLayerManifest == null || !s.provenanceSettled || s.imageProvenance == null) delay(10) }
                val before = PlaintextExposure.analyses
                repeat(5) { trustSnapshot(s, near, audit = AuditIndex.shared) }
                during = PlaintextExposure.analyses - before
            }
        } finally {
            // every job of the session ends on its own thread before that thread goes (nothing left to resume on a shut executor)
            kotlinx.coroutines.runBlocking { sessionScope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin() }
            main.shutdown()
        }
        println("[sendglide] analyses inside 5 main-thread snapshots: $during")
        assertEquals("the snapshot on the main thread analysed the compose itself", 0, during)
    }
}
