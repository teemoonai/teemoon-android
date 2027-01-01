package ai.teemoon.app

// android-only (no Swift source): the send glide's trust replay for SendGlideJankTest (2026-12-06). In src/seeding, so a store
// build compiles none of it (tools/check_release_seeds.py).

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.InMemoryProvenanceCacheStore
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelLayerFetch
import ai.teemoon.confidential.ProvenanceHttp
import ai.teemoon.confidential.ProvenanceResponse
import ai.teemoon.confidential.ProvenanceService
import ai.teemoon.confidential.RecordDcapVerification
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * `seed_trust_replay=active|stub`: the near.ai session's seams answer from a recorded record instead of the network, with small
 * delays, so a device test can measure the trust work a send starts (prepareTurn → refreshAttestationIfStale) against none.
 *
 * - `active`: the recorded gpu04 report ([fixture], handed over in-process by the instrumentation), the manager quote's DCAP pass,
 *   the model layer's YAML and every compose file the log names, served from the recorded files (404 for the rest). The DCAP
 *   pass binds the log, so each send runs (a), (b) and (c) as a live near.ai send does.
 * - `stub`: the same record without the GPU node's report: the same refetch, no trust scope, no compose files.
 *
 * Both records are stamped past ATTESTATION_MAX_AGE_SECONDS, so every send refetches. Nothing reaches a network host. The verdict
 * itself comes from `seed_attestation=ok` (UiTestTrustSeeds.verdict), set by the test with this: the replay is about the work, not the answer.
 * Every seeded launch applies it, present or not, so one launch's replay never answers the next.
 */
object TrustReplaySeeding {
    /** The recorded inputs, set by the instrumentation in this process before the launch (they live in the test APK's assets). */
    class Fixture(val report: JsonObject, val nonce: String, val composeFiles: Map<String, ByteArray>, val layerYaml: String?)
    @Volatile var fixture: Fixture? = null

    @Volatile var standIn: ConfidentialSession.Services? = null

    /** The provenance service the replay replaced, put back by the next launch without it. */
    private var replaced: ProvenanceService? = null

    /** On the main thread (the session's), before the seeded places trigger their refresh. */
    fun apply(mode: String?) {
        replaced?.let { ProvenanceService.default = it; replaced = null }
        UiTestTrustSeeds.replayServices = null
        if (mode == "stand-in") UiTestTrustSeeds.replayServices = standIn
        if (mode != "active" && mode != "stub") return
        val f = fixture
        val active = mode == "active" && f != null
        val yaml = f?.layerYaml
        val layer: (suspend (String, String, String) -> ModelLayerFetch)? =
            if (active && yaml != null) ({ _, _, _ -> delay(STEP_MS); ModelLayerFetch.Verified(yaml) }) else null
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        UiTestTrustSeeds.replayServices = ConfidentialSession.Services(
            directBase = { "https://replay.invalid" },
            fetchRecord = { _, _, model, providerID, _ ->
                delay(FETCH_MS)
                val base = AttestationRecord.preview.copy(providerID = providerID, model = model,
                    fetchedAt = Instant.now().minusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 60))
                if (!active) base else base.copy(gpuNodeReport = f.report, gpuNonce = f.nonce,
                    gpuIntelQuote = (f.report["intel_quote"] as? JsonPrimitive)?.content,
                    modelComposePath = f.layerYaml?.let { "prod/replay.yaml" }, modelComposeCommit = f.layerYaml?.let { "0".repeat(40) })
            },
            fetchModelLayerManifest = layer,
            verifyManifests = { delay(STEP_MS); ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList()) },
            verifyDcap = { delay(DCAP_MS); manager },
            offMainWork = kotlinx.coroutines.Dispatchers.Default,
        )
        if (active) {
            replaced = ProvenanceService.default
            ProvenanceService.default = ProvenanceService(http = ProvenanceHttp { url, _ ->
                delay(FILE_MS)
                val body = f.composeFiles[url.substringAfter("/cvm-compose-files/", "")]
                ProvenanceResponse(if (body != null) 200 else 404, emptyMap(), body ?: ByteArray(0))
            }, cache = InMemoryProvenanceCacheStore())
        }
    }

    private const val FETCH_MS = 40L
    private const val DCAP_MS = 60L
    private const val STEP_MS = 30L
    /** A compose file's answer: small, so (c)'s ~99 files land inside the send's glide and the reply's first lines. */
    private const val FILE_MS = 8L
}
