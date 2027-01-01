// protects: what 1.2.2 concludes about near.ai's fleet as it answered on 2026-12-22 (the audit round of that day), replayed offline:
// every enclave the gateway lists for each of sixteen models, and the direct hosts' own answers, pass the real checks at the nonce and
// time they were asked with, fail at any other nonce, and reach a sealed send; Kimi K3.1 Pro (AMD SEV-SNP, a measured config teemoon
// had not met) verifies like 1214. Not recorded, so stood in and said so at each use: Intel's collateral for these quotes (the
// verdict is given as "up to date", and as "unreachable"), NVIDIA's answer, the direct hosts' node leg (signing_algo=ecdsa) and TLS
// probe, GitHub's build attestations. AMD's chain is the real one (fixtures/amd-snp). iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.near.inference.AttestationDecoding
import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

class LiveFleet20261222Test {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private companion object {
        const val GATEWAY = "https://gw.invalid/v1"
        const val DIRECT = "https://direct.invalid/v1"
        val SNP_MODELS = listOf("deepseek-ai/DeepSeek-V4.1-Flash-1214", "deepseek-ai/DeepSeek-V4.1-Flash-1214-abliterated", "moonshotai/kimi-k3.1-pro", "moonshotai/kimi-k3.1-pro-abliterated")
        /** The instances each model's list named, by the first eight of the id (the audit's short names in brackets). */
        val LISTED = mapOf(
            "deepseek-ai/DeepSeek-V4.1-Flash-1214" to listOf("1ca6cfae", "1c610454"), "deepseek-ai/DeepSeek-V4.1-Flash-1214-abliterated" to listOf("1ca6cfae", "1c610454"),
            "moonshotai/kimi-k3.1-pro" to listOf("13cd2e59", "ed386204"), "moonshotai/kimi-k3.1-pro-abliterated" to listOf("13cd2e59", "ed386204"),
            "deepseek-ai/DeepSeek-V4.1-Flash-1017" to listOf("a7b85a92", "7bb9af0a"), "deepseek-ai/DeepSeek-V4.1-Flash-1017-abliterated" to listOf("a7b85a92", "7bb9af0a"),
            "z-ai/glm-5.3-flash" to listOf("19aea169", "a8a25faa"),   // its own machine, then the shared one
            "Qwen/Qwen3.8-27B" to listOf("a8a25faa", "0e37e762"), "Qwen/Qwen3.8-27B-abliterated" to listOf("a8a25faa", "0e37e762"),
            "Qwen/Qwen3.6-35B-A3B-FP8" to listOf("a8a25faa"), "Qwen/Qwen3-VL-30B-A3B-Instruct" to listOf("a8a25faa"), "Qwen/Qwen3-Embedding-0.6B" to listOf("a8a25faa"),
            "Qwen/Qwen3-Reranker-0.6B" to listOf("a8a25faa"), "black-forest-labs/FLUX.2-klein-4B" to listOf("a8a25faa"), "openai/whisper-large-v3" to listOf("a8a25faa"),
            "openai/privacy-filter" to listOf("a8a25faa"))
    }
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val intelDown = DcapVerification.Unchecked("intel's collateral for this quote was not recorded")
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun nonceOf(url: String) = Regex("nonce=([0-9a-f]{64})").find(url)!!.groupValues[1].hexToBytes()

    @Before fun offline() {
        SendGateRuleTest().offline()
        // every recorded model is one of near.ai's own (`owned_by: nearai` in the /v1/models answer of the same minute)
        NearAIModelCatalog.recordTiers(LISTED.keys.associateWith { NearAIModelCatalog.Confidentiality.TEE_OWN })
    }

    private suspend fun listed(a: Live20261222.Answer, nonce: String = a.nonce, at: Instant = a.at): ModelCandidates.Listed =
        ModelCandidates.enclaves(a.body, nonce, a.key, AttestationService.snpAnswers(a.body, AmdFixtures.check, at.epochSecond))!!

    /** A recorded report with what the README says was trimmed put back where near.ai serves it: the boot log beside the quote, from the copy in tcb_info that the quote's own RTMR3 proves; the compose manager's is the same machine's. */
    private fun whole(served: JsonObject): JsonObject {
        val e = (served["request_nonce"] as? JsonPrimitive)?.let { NearKit.askedWith(served, it.content) } ?: served   // NVIDIA's evidence was cut to its architecture
        val log = (e.getValue("info").jsonObject.getValue("tcb_info").jsonObject["event_log"] as? JsonArray)?.takeIf { e.s("intel_quote").isNotEmpty() }?.let { JsonPrimitive(it.toString()) } ?: return e
        val manager = (e["compose_manager_attestation"] as? JsonObject)?.let { mapOf("compose_manager_attestation" to JsonObject(it + ("event_log" to log))) }.orEmpty()
        return JsonObject(e + ("event_log" to log) + manager)
    }

    /**
     * The new path (docs/SDK_ADOPTION.md, step 5): every report recorded that day, listed, direct and the gateway's own, decodes in near.ai's SDK
     * and passes all of its checks at the nonce it was asked with, AMD's over AMD's real chain; the list gives the key and every entry is clean by
     * teemoon's reading too. At another nonce none passes. Intel's verdict on a quote is stood in ([NearKit.intel]).
     */
    @Test fun everyRecordedReportPassesNearAisSdk() = runTest {
        var checked = 0
        for (a in Live20261222.answers) {
            val env = TestSdk(KdsFixtures(), a.at.epochSecond).env
            suspend fun check(report: AttestationReport, nonce: String) = NearKit.reports(env = env).check(report, ClientBinding(nonce))
            if (a.direct) {
                val report = AttestationDecoding.decode(ai.near.inference.json.GoJson.read(whole(a.json).toString().toByteArray()), model = true)
                check(report, a.nonce).let { assertTrue("${a.n}: $it", it.verified != null) }
                assertNull("${a.n}", check(report, "5a".repeat(32)).verified); checked++
                continue
            }
            val body = JsonObject(a.json + ("model_attestations" to JsonArray(a.list.map(::whole)))).toString().toByteArray()
            val reports = NearKit.reports(listNonce = a.nonce, env = env)
            val list = reports.list(GATEWAY, a.model, "", SeamTransport { url, _ -> if ("ml-dsa-65" in url) NearKit.NOT_OFFERED.let { Triple(it.first, it.second, NearKit.gateway.peerSPKI) } else Triple(200, body, NearKit.gateway.peerSPKI) }) { NearKit.gateway.peerSPKI.hexToBytes() } as NearReports.Listed.Given
            val checks = list.reports.map { reports.check(it, list.binding) }
            for (c in checks) { assertTrue("${a.model}: $c", c.verified != null); checked++ }
            val key = ModelCandidates.sealedKey(list.entries, a.model)
            assertTrue(a.model, a.key.contentEquals(key))
            val l = ModelCandidates.enclaves(list.entries, list.nonce, key!!, emptyMap(), checks)!!
            assertEquals(a.model, List(checks.size) { ModelCandidates.Result.Clean }, l.enclaves.map { it.result })
            assertEquals(a.model, LISTED.getValue(a.model), l.enclaves.map { it.instanceID.take(8) })
            assertNull(a.model, check(list.reports[0], "5a".repeat(32)).verified)
            // the gateway's own report, as it stood beside this list (asked without the TLS key)
            val gateway = AttestationDecoding.decode(ai.near.inference.json.GoJson.read(whole(a.gateway).toString().toByteArray()), model = false)
            assertEquals(a.model, "UpToDate", NearKit.Verifier(env(), NearKit::intel).gateway(gateway, ClientBinding(a.nonce)).attestation.tcbStatus.value)
        }
        assertEquals("16 lists and 5 direct answers", Live20261222.lists.sumOf { it.list.size } + 5, checked)
    }

    @Test fun theRecordingCoversSixteenModelsAndFiveDirectAnswers() {
        assertEquals(LISTED.keys, Live20261222.lists.map { it.model }.toSet())
        assertEquals(listOf(20, 21, 22, 23, 24), Live20261222.directs.map { it.n })
        assertEquals(85, Live20261222.recipeFetches.size)
    }

    /**
     * The list, as the fetch checks it: each entry's key is the sealed key, its hardware evidence is genuine (AMD's chain for an SEV-SNP
     * report; teemoon's own signature and certificate-chain check for a TDX quote), it binds the key and the nonce the list was asked
     * with, and its launch is the compose it serves. The same answers held to another nonce fail on every entry.
     */
    @Test fun everyListedEnclaveOfEveryModelPassesAtTheNonceAndTimeItWasAskedWith() = runTest {
        for (a in Live20261222.lists) {
            val l = listed(a)
            assertEquals(a.model, LISTED.getValue(a.model), l.enclaves.map { it.instanceID.take(8) })
            assertEquals(a.model, l.enclaves.map { ModelCandidates.Result.Clean }, l.enclaves.map { it.result })
            val snp = a.model in SNP_MODELS
            assertTrue(a.model, l.enclaves.all { if (snp) it.snp is SnpAuth.Verified && it.quoteHex.isNullOrEmpty() else it.snp == null && !it.quoteHex.isNullOrEmpty() })
            // one key service on every entry (TDX: the boot log's key-provider event), none named on SEV-SNP (rule A)
            assertEquals(a.model, 1, l.enclaves.map { it.keyProviderID }.toSet().size)
            assertEquals(a.model, snp, l.enclaves[0].keyProviderID == null)
            assertFalse(a.model, AttestationRecord.preview.copy(modelCandidates = l).candidatesBroken)
            val replayed = listed(a, nonce = "5a".repeat(32))
            assertEquals(a.model, l.enclaves.map { ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE) }, replayed.enclaves.map { it.result })
        }
    }

    /** Kimi K3.1 Pro's guests are the 1214 kind (Turin, the same guest OS) under another measured config; both pass R1 to R4. */
    @Test fun kimiIsTheSameMachineKindAndGuestOsAs1214UnderAnotherMeasuredConfig() = runTest {
        val kimi = listed(Live20261222.listFor("moonshotai/kimi-k3.1-pro")).enclaves
        val ds = listed(Live20261222.listFor("deepseek-ai/DeepSeek-V4.1-Flash-1214")).enclaves
        assertEquals(setOf("c85866a6"), (kimi + ds).map { it.osImageHash!!.take(8) }.toSet())
        assertEquals(setOf("97bd7c46"), kimi.map { it.composeHash.take(8) }.toSet())
        assertEquals(setOf("ae58532f"), ds.map { it.composeHash.take(8) }.toSet())
        // a year before AMD issued these chips' certificates nothing verifies: the time is checked, not assumed
        val early = listed(Live20261222.listFor("moonshotai/kimi-k3.1-pro"), at = Instant.parse("2025-12-22T06:09:00Z")).enclaves
        assertTrue(early.all { it.result != ModelCandidates.Result.Clean })
    }

    /** The direct hosts' own model legs: clean against their nonce, answered by a guest the model's list names, and not against another nonce. */
    @Test fun eachDirectAnswerIsCleanAndFromAListedGuest() = runTest {
        for (d in Live20261222.directs) {
            val list = listed(Live20261222.listFor(d.model))
            val instance: String?
            if (d.json.s("intel_quote").isEmpty()) {
                val leg = AttestationService.snpLeg(d.json, d.key, d.nonce, AmdFixtures.check, d.at.epochSecond)!!
                assertTrue("${d.n}", leg.clean && leg.verification.isVerified)
                assertEquals(ModelCandidates.Why.NONCE, AttestationService.snpLeg(d.json, d.key, "5a".repeat(32), AmdFixtures.check, d.at.epochSecond)!!.why)
                instance = leg.instanceId
                val record = AttestationRecord.preview.copy(model = d.model, sealedKey = NearSealedKey.today(d.key), modelIntelQuote = "", modelQuoteVerification = leg.verification,
                    modelSnp = leg, modelNonce = d.nonce, modelCandidates = list)
                assertFalse("${d.n}", record.snpModelLegUnlisted || record.snpLegKeyServiceDiffers)
                assertEquals(true, record.e2eeKeyBoundToModelTEE)
            } else {
                assertEquals("${d.n}", ModelCandidates.Result.Clean, ModelCandidates.check(d.json, d.key, d.nonce))
                assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE), ModelCandidates.check(d.json, d.key, "5a".repeat(32)))
                instance = Rtmr3Replay.instanceID(d.json, d.json.s("intel_quote"))
            }
            assertTrue("${d.n}: $instance", list.enclaves.any { it.instanceID == instance })
        }
        // the 1214 host answered from both listed guests in two samples
        assertEquals(setOf("1c610454", "1ca6cfae"), listOf(20, 24).map { Live20261222.answer(it).json.getValue("info").jsonObject.s("instance_id").take(8) }.toSet())
    }

    private fun scopes(l: ModelCandidates.Listed, intel: DcapVerification) = ModelCandidates.trustScopes(l,
        RecordDcapVerification(listed = l.enclaves.map { if (it.snp != null) upToDate else intel },
            listedManagers = l.enclaves.map { e -> intel.takeIf { e.report?.get("compose_manager_attestation") is JsonObject } }),
        Live20261222.recipeFetches, emptyMap(), "direct.invalid")

    /**
     * Each listed enclave's scope. A TDX guest: its action log is the one its compose manager's quote signs for this nonce, from the same
     * TD; its boot log replays to the quote's RTMR3; and every file the log names as running hashes to its pin (the files as GitHub served
     * them that day). `compose_stage` entries (new this round) change nothing. An SEV-SNP guest serves no action log: soft, never a block.
     */
    @Test fun everyListedScopeHoldsAndIntelNotAnsweringOnlyAsks() = runTest {
        for (a in Live20261222.lists) {
            val l = listed(a)
            for ((e, sc) in l.enclaves.zip(scopes(l, upToDate))) {
                val who = "${a.model} ${e.instanceID.take(8)}"
                assertEquals(who, BootLogReplay.Matches, sc.bootLogReplay)
                if (e.snp != null) {
                    assertEquals(who, DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), sc.deployLogBinding)
                    assertTrue(who, sc.logAbsent && sc.severity == NearTrustScope.Severity.SOFT)
                } else {
                    assertEquals(who, DeployLogBinding.Bound, sc.deployLogBinding)
                    assertTrue(who, sc.composeFiles.isNotEmpty() && sc.composeFiles.all { it.check == ComposeFileCheck.Matches })
                    assertEquals(who, NearTrustScope.Severity.NONE, sc.severity)
                    assertTrue(who, sc.runningServices.none { it.service.isEmpty() })
                }
            }
            // Intel not answering about a TDX quote is "not checked": soft, the send asks; never a pass and never a block
            for ((e, sc) in l.enclaves.zip(scopes(l, intelDown))) if (e.snp == null) {
                assertEquals(DeployLogBinding.Unchecked, sc.deployLogBinding); assertEquals(NearTrustScope.Severity.SOFT, sc.severity)
            }
        }
    }

    /**
     * What each machine's retained log leaves unattributed (the audit round's count, by the app's own walk): on the DeepSeek 1017
     * machines 14 of the newest revision's 19 services, the eight engines and the router among them; on the shared machine 26;
     * on GLM's own machine and Qwen3.8's nothing; an SEV-SNP guest has no log to prune. Only the audit rollup reads it.
     */
    @Test fun theRetainedLogsLeaveTheseServicesUnattributed() = runTest {
        val seen = HashMap<String, Set<String>>()
        for (a in Live20261222.lists) { val l = listed(a); for ((e, sc) in l.enclaves.zip(scopes(l, upToDate))) seen.merge(e.instanceID.take(8), sc.unattributedServices.toSet()) { x, y -> x + y } }
        for (dsv41 in listOf("a7b85a92", "7bb9af0a")) {
            val gone = seen.getValue(dsv41)
            // 14 on the first; on the second two of those names (the downloader, the collector) still have an entry, from a file the machine ran before
            assertEquals(dsv41, if (dsv41 == "a7b85a92") 14 else 12, gone.size)
            assertTrue(dsv41, gone.containsAll((0..3).flatMap { listOf("model-vllm-dsv41-p$it", "model-vllm-dsv41-d$it") } + "pd-router-dsv41"))
        }
        assertEquals(emptySet<String>(), seen.getValue("19aea169"))
        assertEquals(emptySet<String>(), seen.getValue("0e37e762"))
        // the shared machine: 26, among them the audit's five that sit on a request's path (three engines, GLM's sidecar, the dstack socket filter)
        val shared = seen.getValue("a8a25faa")
        assertEquals(26, shared.size)
        assertTrue("$shared", shared.containsAll(listOf("model-vllm-qwen3-embedding-0.6b-tp1", "model-vllm-qwen3-reranker-0.6b-tp1", "model-privacy-filter", "sidecar-glm53-netns-a", "sage-dstack")))
        for (snp in listOf("1ca6cfae", "1c610454", "13cd2e59", "ed386204")) assertEquals(emptySet<String>(), seen.getValue(snp))
    }

    // MARK: the send decision

    private fun session(record: AttestationRecord, dcap: RecordDcapVerification, probe: TlsProbeCheck? = null): ConfidentialSession {
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model!!)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }, checkTls = probe?.let { answer -> { _ -> answer } }), sealedModels = SealedModels(InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        // not recorded: GitHub's build attestations, NVIDIA's answer, the TLS probe
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        s.gpuAttestation = NrasVerification.Verified
        s.composeFileFetches = Live20261222.recipeFetches
        s.dcapVerification = dcap
        if (probe == null) s.tlsAttestation = TlsAttestation.Verified else s.verifyTls(p, DIRECT)
        return s
    }

    /**
     * A TDX model's record from what was recorded. The gateway is the kit's baseline (its own leg is not the subject). The model leg is
     * the direct host's answer where one was recorded, else the gateway's list answer, which the app also races for that leg. The node
     * leg (the direct host asked with signing_algo=ecdsa) was not recorded: [node] stands in for it with its real quote, boot log and
     * action log, and with the signer set to what that quote binds, so only "the node's signing address is in its quote" is assumed.
     */
    private suspend fun tdxRecord(model: String, node: JsonObject, nodeNonce: String, modelLeg: JsonObject, modelNonce: String): AttestationRecord {
        val a = Live20261222.listFor(model)
        val q = node.s("intel_quote"); val mq = modelLeg.s("intel_quote")
        return AttestationRecord.preview.copy(model = model, attestedModelName = model, modelCandidates = listed(a), fetchedAt = a.at,
            sealedKey = NearSealedKey.today(a.key), modelIntelQuote = mq, modelQuoteVerification = TdxQuoteVerifier.verify(mq), modelNonce = modelNonce, modelAdvertisedReportData = null,
            gpuNodeReport = node, gpuIntelQuote = q, gpuQuoteVerification = TdxQuoteVerifier.verify(q), gpuNonce = nodeNonce, gpuAdvertisedReportData = null,
            gpuSigningAddress = "0x" + TdxQuoteVerifier.verify(q).measurements.reportData.copyOfRange(0, 20).toHex(), gpuNodeHost = "direct.invalid",
            gpuNodeComposeHash = node.getValue("info").jsonObject.s("compose_hash"), modelSnp = null, gpuSnp = null,
            // each leg's own compose, which its quote must commit to
            gpuNodeComposeManifest = AmdFixtures.compose(node), modelComposeManifest = AmdFixtures.compose(modelLeg))
    }

    private fun dcapFor(record: AttestationRecord, intel: DcapVerification): RecordDcapVerification {
        val l = record.modelCandidates!!.enclaves
        return RecordDcapVerification(listed = l.map { intel }, listedManagers = l.map { e -> intel.takeIf { e.report?.get("compose_manager_attestation") is JsonObject } },
            gateway = upToDate, model = intel, gpu = intel, manager = intel.takeIf { record.gpuNodeReport?.get("compose_manager_attestation") is JsonObject })
    }

    /**
     * Every TDX model, read through each guest its list names: with Intel answering "up to date" a sealed send goes out with no question;
     * with Intel not answering the app asks (never sends unasked, never blocks). GLM 5.3 Flash is read on its own machine and on the shared one.
     */
    @Test fun everyTdxModelSendsSealedAndAsksWhenIntelDoesNotAnswer() = runTest {
        val notAttested = ArrayList<String>()
        for (a in Live20261222.lists.filter { it.model !in SNP_MODELS }) {
            if (ProviderCapability.ATTESTATION !in Provider.nearAI.copy(model = a.model).capabilities) { notAttested += a.model; continue }
            val direct = Live20261222.directs.firstOrNull { it.model == a.model }
            for (entry in a.list) {
                val who = "${a.model} read on ${entry.getValue("info").jsonObject.s("instance_id").take(8)}"
                // the direct answer for the guest it came from; the listed entry itself for a guest or model no direct answer was recorded for
                val own = direct?.takeIf { it.json.getValue("info").jsonObject.s("instance_id") == entry.getValue("info").jsonObject.s("instance_id") }
                val node = own?.json ?: JsonObject(entry + ("model_name" to JsonPrimitive(a.model)))
                val record = tdxRecord(a.model, node, own?.nonce ?: a.nonce, own?.json ?: entry, own?.nonce ?: a.nonce)
                assertEquals(who, true, record.e2eeKeyBoundToModelTEE)
                assertEquals(who, true, record.nonceEchoed)
                assertFalse(who, record.candidatesBroken || record.readInstanceBroken || record.readReportUnreached)
                val s = session(record, dcapFor(record, upToDate))
                assertEquals(who, DeployLogBinding.Bound, s.nearScope!!.deployLogBinding)
                assertEquals(who, BootLogReplay.Matches, s.nearScope!!.bootLogReplay)
                assertNull("$who: ${s.e2eeDegradedReason}", s.e2eeDegradedReason)
                assertEquals(who, AttestationState.OK, s.attestationState)
                assertEquals(who, TrustSendPolicy.ALLOW, s.sendPolicy)
                assertTrue(who, s.e2eeBindingIntact)
                val unanswered = session(record, dcapFor(record, intelDown))
                assertEquals(who, TrustSendPolicy.CONFIRM, unanswered.sendPolicy)
                assertFalse(who, unanswered.degradeIsHardFailure)
                // and the recording replayed to a fetch that sent other nonces blocks
                val stale = session(record.copy(modelNonce = "5a".repeat(32), gpuNonce = "5a".repeat(32)), dcapFor(record, upToDate))
                assertEquals(who, TrustSendPolicy.BLOCK, stale.sendPolicy)
            }
        }
        // Two ids on the shared machine are near.ai's own (`owned_by: nearai`) yet read as proxied: the id rule refuses any upgrade of an
        // `openai/` name (NearAIModelCatalog.confidentiality), so the app shows no lock for them and never seals. Neither is a chat model
        // (speech to text, a text classifier). Pinned so a change of that rule is seen here.
        assertEquals(listOf("openai/whisper-large-v3", "openai/privacy-filter"), notAttested)
    }

    /**
     * An SEV-SNP model through the whole fetch. The fetch draws its own nonces, so each answer is the recorded one with report_data
     * rebuilt for the nonce it is asked with, and AMD's check runs on the recorded report it was made from (SnpSynthesized.kt). The
     * direct host's model leg is its recorded answer for 1214; its node leg and TLS probe, and every direct leg of Kimi (whose hosts
     * the recording did not reach), are rebuilt from a listed guest's report.
     */
    private inner class SnpFleet(val model: String) {
        val a = Live20261222.listFor(model)
        val direct: JsonObject = Live20261222.directs.firstOrNull { it.model == model }?.json ?: JsonObject(a.list[0] + ("model_name" to JsonPrimitive(model)))
        fun leg(bound: ByteArray?, nonce: ByteArray, edit: (JsonObject) -> JsonObject = { it }) = SnpSynth.alter(edit(direct), null, bound, nonce).toString().toByteArray()
        /** The direct host answering as its ECDSA signer: the address was not recorded (the audit asked with ed25519 only), so one is made up. */
        private val address = "0x" + "c7".repeat(20)
        private fun ecdsa(o: JsonObject) = JsonObject(o + ("signing_algo" to JsonPrimitive("ecdsa")) + ("signing_address" to JsonPrimitive(address)))
        val http: AttestationHttp = { url, _ ->
            when {
                url.startsWith(DIRECT) && url.contains("include_tls_fingerprint") -> 200 to leg(AttestationService.tlsBinding(address, TlsKit.tlsCertFingerprint), nonceOf(url)) {
                    JsonObject(ecdsa(it) + ("tls_cert_fingerprint" to JsonPrimitive(TlsKit.tlsCertFingerprint))) }
                url.startsWith(DIRECT) && url.contains("signing_algo=ed25519") -> 200 to leg(a.key, nonceOf(url))
                url.startsWith(DIRECT) -> 200 to leg(AttestationService.nodeBinding(address), nonceOf(url), ::ecdsa)
                url.contains("signing_algo=ml-dsa-65") -> NearKit.NOT_OFFERED
                url.contains("model=") -> 200 to JsonObject(mapOf("model_attestations" to JsonArray(a.list.map { SnpSynth.alter(whole(it), null, a.key, nonceOf(url)) }))).toString().toByteArray()
                else -> 404 to ByteArray(0)
            }
        }
        suspend fun record(amd: SnpHardwareCheck? = SnpSynth.amd): AttestationRecord {
            val fetched = AttestationService.fetch(GATEWAY, "", model, AttestationRecord.preview.providerID, gpuNodeUrl = DIRECT, http = http, gatewayHttp = NearKit.behindTheGateway(GATEWAY, http),
                directBase = { DIRECT }, now = { a.at }, snp = amd, reports = NearKit.reports(listNonce = a.nonce, amd = amd))
            val gw = AttestationRecord.preview   // the gateway is not the subject: the kit's baseline (Intel TDX)
            return fetched.copy(composeHash = gw.composeHash, mrtd = gw.mrtd, osImageHash = gw.osImageHash, intelQuote = gw.intelQuote, composeManifest = gw.composeManifest,
                signingAddress = gw.signingAddress, quoteVerification = gw.quoteVerification, gatewayNonce = gw.gatewayNonce,
                gatewayAdvertisedReportData = gw.gatewayAdvertisedReportData, gatewayTLS = gw.gatewayTLS, gatewayBootLog = gw.gatewayBootLog)
        }
        suspend fun probe(): TlsProbeCheck =
            TlsAttestationVerifier(TlsProbe { url -> TlsProbeResult(200, http(url, emptyMap()).second, TlsKit.certDer) }, snp = { SnpSynth.amd }, nowSecs = { a.at.epochSecond }).check(DIRECT)
    }

    /** 1214, its abliterated twin and both Kimi K3.1 Pro models verify end to end and send sealed; with AMD not answering, nothing is sent. */
    @Test fun everySevSnpModelVerifiesEndToEndAndBlocksWhenAmdDoesNotAnswer() = runTest {
        for (model in SNP_MODELS) {
            val fleet = SnpFleet(model)
            val record = fleet.record()
            assertEquals(model, List(2) { ModelCandidates.Result.Clean }, record.modelCandidates!!.enclaves.map { it.result })
            assertTrue("$model: ${record.modelSnp?.why} ${record.modelSnp?.auth} / ${record.gpuSnp?.why} ${record.gpuSnp?.auth}", record.modelSnp!!.clean && record.gpuSnp!!.clean)
            assertFalse(model, record.candidatesBroken || record.readInstanceBroken || record.snpLegBroken)
            assertEquals(model, true, record.e2eeKeyBoundToModelTEE)
            assertEquals(model, true, record.nonceEchoed)
            assertTrue(model, record.keyServiceUnnamed)
            val probe = fleet.probe()
            assertEquals(model, TlsProbeOutcome.Verified, probe.outcome)
            val s = session(record, DcapService(intelDown())
                .check(record.copy(intelQuote = "")).verification.copy(gateway = upToDate), probe)
            assertEquals(model, TlsAttestation.Verified, s.tlsAttestation)
            assertNull("$model: ${s.e2eeDegradedReason}", s.e2eeDegradedReason)
            assertEquals(model, AttestationState.OK, s.attestationState)
            assertEquals(model, TrustSendPolicy.ALLOW, s.sendPolicy)
            assertTrue(model, s.e2eeBindingIntact && !s.degradeIsHardFailure)
            // AMD's key server not answering and nothing kept: every report is unauthenticated, and the send is blocked with no "send anyway"
            val dark = fleet.record(amd = { _, _ -> SnpAuth.Unreachable("offline") })
            val blocked = session(dark, RecordDcapVerification(listed = dark.modelCandidates!!.enclaves.map { DcapOutcome.SnpUnreachable("offline").verification },
                listedManagers = dark.modelCandidates.enclaves.map { null }, gateway = upToDate))
            assertEquals(model, TrustSendPolicy.BLOCK, blocked.sendPolicy)
            assertTrue(model, blocked.degradeIsHardFailure)
        }
    }
}
