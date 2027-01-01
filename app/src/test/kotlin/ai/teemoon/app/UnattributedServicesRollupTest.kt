// protects: the everyday review claim never covers services no retained log entry attributes (android leads; iOS port pending (1.2.2)).
// The audit round of 2026-12-22: near.ai's signed action log on the DeepSeek-V4.1-Flash-1017 machines had been pruned to six entries
// that attribute 5 of the 19 services its newest recipe revision names (the two proxies, nginx, the GPU exporter, the registrar). The
// eight engines and the router, which read every message in the clear, have no entry: nothing ties what runs there to a revision
// anyone reviewed. The rollup took its rows from the newest file's text, so once every image that file names had a page it read
// "reviewed". Rule: a service the newest running revision of a file names and no retained entry attributes is a gap, "not everything
// here has been reviewed yet" (INCOMPLETE): never a finding, never a block, and the send gate does not read it.
//
// Inputs: the direct host's recorded answer of 2026-12-22T06:12Z and the two recipe revisions its log names, as GitHub served them
// (confidential's fixtures/nearai-live-20261222). The index is built here: a page of class qualified-pass for every image, both
// recipe revisions, the measured config and the guest OS, which is the state the audit warned of, not today's index.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.BootLogReplay
import ai.teemoon.confidential.ChatPath
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DeployLog
import ai.teemoon.confidential.DeployLogBinding
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.Live20261222
import ai.teemoon.confidential.MODEL_COMPOSE_REPO
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelLayerVerification
import ai.teemoon.confidential.NearTrustScope
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.ProvenanceParsing
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TdxQuoteVerifier
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UnattributedServicesRollupTest {
    private val model = "deepseek-ai/DeepSeek-V4.1-Flash-1017"
    private val host = "deepseek-v4-1-flash.completions.near.ai"
    private val file = "prod/deepseek-v4.1-flash-1017-vllm-pd4.yaml"
    private val node = Live20261222.answer(23)
    private val info = node.json.getValue("info").jsonObject
    private val quote = node.json.getValue("intel_quote").jsonPrimitive.content
    private val measured = info.getValue("tcb_info").jsonObject.getValue("app_compose").jsonPrimitive.content
    private val newest = Live20261222.recipeBody("e1a3d558")
    private val older = Live20261222.recipeBody("e6cdbfaa")
    private val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val attributed = setOf("proxy-dsv41", "proxy-dsv41-abliterated", "nginx", "dcgm-dsv41", "model-proxy-registrar")

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
    }

    /** The two running revisions, by the source the log names them with. */
    private val sources: Map<DeployLog.Source, String> by lazy {
        Live20261222.recipeFetches.filter { it.key.second == file }.mapNotNull { (key, fetch) ->
            val sha = (fetch as ai.teemoon.confidential.ComposeFileFetch.Digest).sha256
            when (sha.take(8)) { "e1a3d558" -> newest; "e6cdbfaa" -> older; else -> null }?.let { DeployLog.Source(key.first, file, sha) to it }
        }.toMap()
    }
    private val newestSource get() = sources.keys.first { it.fileSha256.startsWith("e1a3d558") }

    private val record: AttestationRecord by lazy {
        val qv = TdxQuoteVerifier.verify(quote)
        AttestationRecord.preview.copy(model = model, attestedModelName = model, fetchedAt = node.at, modelCandidates = null,
            sealedKey = NearSealedKey.today(node.key), modelIntelQuote = quote, modelQuoteVerification = qv, modelNonce = node.nonce, modelAdvertisedReportData = null,
            modelComposeManifest = measured, modelOSImageHash = info.getValue("os_image_hash").jsonPrimitive.content,
            gpuNodeReport = node.json, gpuIntelQuote = quote, gpuQuoteVerification = qv, gpuNonce = node.nonce, gpuAdvertisedReportData = null, gpuNodeHost = host,
            // the node leg (signing_algo=ecdsa) was not recorded: the signer is set to what the recorded quote binds
            gpuSigningAddress = "0x" + qv.measurements.reportData.copyOfRange(0, 20).joinToString("") { "%02x".format(it) },
            gpuNodeComposeHash = info.getValue("compose_hash").jsonPrimitive.content, gpuNodeComposeManifest = measured,
            modelComposePath = file, modelComposeCommit = newestSource.commit, modelFileHash = newestSource.fileSha256)
    }
    private val images by lazy { ProvenanceParsing.imageRefs(listOf("model" to measured, "model" to newest, "model" to older)) }

    /** A session on the recorded node, every unrecorded verifier answering as on a healthy day. */
    private fun session(): ConfidentialSession {
        val p = Provider.nearAI.copy(id = record.providerID, model = model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = SealedModels(InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(images, emptyList())
        s.modelLayerManifest = newest; s.modelLayerVerification = ModelLayerVerification.VERIFIED
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        s.composeFileFetches = Live20261222.recipeFetches; s.composeBodies = sources
        s.dcapVerification = RecordDcapVerification(gateway = ok, model = ok, gpu = ok, manager = ok)
        return s
    }

    /** Every image the node's files name, both recipe revisions, the measured config and the guest OS have a page, all passing. */
    private fun everythingPaged(): AuditIndex {
        val base = AuditIndex.Index(schema = 1,
            images = images.groupBy({ AuditIndex.normalizedRef(it.image) }, { it.digest }),
            manifests = mapOf("$MODEL_COMPOSE_REPO/$file" to sources.keys.map { it.fileSha256 }),
            measured = listOf(record.gpuNodeComposeHash!!), os = listOf(record.modelOSImageHash!!), updated = "2026-12-22")
        val bare = AuditIndex(fixedIndex = base)
        val pages = images.mapNotNull { bare.imageAuditURL(it.image, it.digest) } + sources.keys.mapNotNull { bare.manifestAuditURL(it.file, it.fileSha256) } +
            listOfNotNull(bare.measuredAuditURL(record.gpuNodeComposeHash!!), bare.osAuditURL(record.modelOSImageHash!!))
        return AuditIndex(fixedIndex = base.copy(verdictClass = pages.associate { AuditIndex.pagePath(it)!! to "qualified-pass" }),
            fetch = { AuditIndex.Reply(304, ByteArray(0)) }, nowMs = { node.at.toEpochMilli() }).also { runBlocking { it.refresh() } }
    }

    /** What the test stands on: the recorded log is bound and clean, and attributes 5 of the newest revision's 19 services. */
    @Test fun theRecordedLogAttributesFiveOfNineteenServices() {
        val scope = session().nearScope!!
        assertEquals(DeployLogBinding.Bound, scope.deployLogBinding); assertEquals(BootLogReplay.Matches, scope.bootLogReplay)
        assertEquals(NearTrustScope.Severity.NONE, scope.severity)
        assertEquals(attributed, scope.runningServices.map { it.service }.toSet())
        assertEquals(19, DeployLog.serviceNames(newest).size)
        assertTrue(scope.chatPath is ChatPath.Result.Ambiguous)   // the walk stops at the router, which no entry attributes
        // and the page set is the one the audit warned of: every relevant row is covered
        val audit = everythingPaged()
        val group = ai.teemoon.confidential.EnclaveGrouping(record, ManifestProvenance.AllVerified(images, emptyList()), newest, ModelLayerVerification.VERIFIED, audit).groups().first { it.primary }
        val relevant = group.images.filter { it.plaintextRole != null || it.kind == ai.teemoon.confidential.ImageEntry.Kind.LOCAL || it.kind == ai.teemoon.confidential.ImageEntry.Kind.GUEST_OS }
        assertTrue(relevant.map { it.name }.toString(), relevant.size >= 3 && relevant.all(::coversForEveryday))
        assertNotNull(group.configAuditURL); assertNotNull(group.recipe?.auditURL)
    }

    /** The finding: with a page for everything the newest file names, the node must still read "fable miniaudit incomplete". */
    @Test fun aNodeWhoseEnginesNoLogEntryAttributesIsNotReviewed() {
        val s = session()
        val r = modelNodeAudit(s, everythingPaged())
        assertEquals("14 of 19 services have no log entry: a gap, not a review", EverydayAuditState.INCOMPLETE, r.state)
        assertEquals(null, r.leaksExposure)
        // a gap only: the hero stays green, and the gate is untouched
        assertEquals(TrustTone.OK, heroTone(ai.teemoon.confidential.AttestationSummary.HeaderSeverity.OK, r.state))
        assertEquals(AttestationState.OK, s.attestationState)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        assertFalse(s.degradeIsHardFailure)
    }
}
