// android-only: the send glide (2026-12-07). trustSnapshot runs in composition — on the main thread — at every change of the
// session (AppRoot's remember(sessionVersion, …)), and a near.ai send changes it many times while the glide runs. It read the
// read enclave's instance id through the record's verdict and reasons, and each read replayed the GPU report's boot log
// (Rtmr3Replay.instanceID). Held here: after the record's first read, a snapshot replays nothing.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.Rtmr3Replay
import ai.teemoon.confidential.SealedModels
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TrustSnapshotReplayTest {
    @After fun down() { NearAIModelCatalog.resetTierCache() }

    private fun res(n: String) = Json.parseToJsonElement(File("../confidential/src/test/resources/fixtures/nearai-trust/$n").readText()).jsonObject

    @Test fun aSnapshotReplaysTheBootLogAtMostOncePerRecord() = runTest {
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        val near = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        NearAIModelCatalog.recordTiers(mapOf(near.model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val s = ConfidentialSession(this, { near }, credentialFor = { "sk-fake-0" }, services = ConfidentialSession.Services(skipLiveAttestation = true,
            verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = null, verifyNras = null, verifyTls = null, tierDeadlineMs = null),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        s.attestation = record
        val before = Rtmr3Replay.reportReplays
        val snaps = List(10) { trustSnapshot(s, near) }
        val replays = Rtmr3Replay.reportReplays - before
        println("[sendglide] replays over 10 snapshots: $replays")
        assertEquals("10 snapshots of one record: one boot-log replay, not one per read", 1, replays)
        assertEquals(snaps.first(), snaps.last())
    }
}
