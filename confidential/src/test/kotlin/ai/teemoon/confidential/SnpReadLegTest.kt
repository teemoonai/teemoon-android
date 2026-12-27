// protects: DeepSeek-V4.1-Flash-1214 verifies end to end from AMD SEV-SNP guests as near.ai serves it today (no `key_provider_id`
// in the signed launch: rule A, the maintainer's decision 2026-12-17), and when near.ai names the key service consistently, with no app
// change; a key service named on some entries or legs and not others, or two of them, blocks. The fleet here is the captured 1214
// fleet answered for each request's nonce, as captured or rebuilt with `key_provider_id` set (SnpSynthesized.kt says exactly what
// that rebuild can and cannot stand for). Every leg must hold on its own: the model leg, the node leg, the TLS probe, the reply signatures, and each leg must be answered by a
// guest near.ai lists and teemoon verified. iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

class SnpReadLegTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private companion object {
        const val MODEL = "deepseek-ai/DeepSeek-V4.1-Flash-1214-abliterated"
        const val GATEWAY = "https://gw.invalid/v1"
        const val DIRECT = "https://direct.invalid/v1"
        const val LEGS_AT = 1_797_502_080L   // 2026-12-17T10:08:00Z, when the direct legs were captured
        const val AMD_LINE = "teemoon couldn't reach AMD to check the hardware."
        const val AMD_REPORT_LINE = "AMD's hardware report failed teemoon's check."
    }
    private val c = LiveDsv41.snpAbliterated
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    @Before fun offline() {
        SendGateRuleTest().offline()
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(MODEL to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
    }

    private fun captured(name: String): JsonObject =
        Json.parseToJsonElement(String(javaClass.getResource("/fixtures/nearai-trust/nearai_live_dsv41_1214_abliterated_direct_${name}_20261217.json")!!.readBytes())).jsonObject
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun nonceOf(url: String) = Regex("nonce=([0-9a-f]{64})").find(url)!!.groupValues[1].hexToBytes()

    /**
     * near.ai's 1214 fleet as a server: each answer is the captured one, rebuilt for the nonce it was asked with and with the key
     * service [listIds] / [legId] name. [modelFrom], [nodeFrom], [tlsFrom]: which captured guest answers each direct leg.
     */
    private inner class Fleet(val listIds: List<String?> = List(4) { SnpSynth.KEY_SERVICE }, val legId: String? = SnpSynth.KEY_SERVICE,
                              val listed: List<Int> = listOf(0, 1, 2, 3), val edit: (String, JsonObject) -> JsonObject = { _, leg -> leg },
                              val nodeId: String? = legId) {
        fun model(nonce: ByteArray) = captured("model").let { edit("model", SnpSynth.alter(it, legId, it.s("signing_public_key").hexToBytes(), nonce)) }
        fun node(nonce: ByteArray) = captured("gpu").let { edit("gpu", SnpSynth.alter(it, nodeId, AttestationService.nodeBinding(it.s("signing_address")), nonce)) }
        /** The TLS leg, attesting the certificate the test's connection presents (TlsKit's). */
        fun tls(nonce: ByteArray) = captured("tls").let {
            val leg = JsonObject(it + ("tls_cert_fingerprint" to JsonPrimitive(TlsKit.tlsCertFingerprint)))
            edit("tls", SnpSynth.alter(leg, legId, AttestationService.tlsBinding(it.s("signing_address"), TlsKit.tlsCertFingerprint), nonce))
        }
        fun list(nonce: ByteArray) = JsonObject(mapOf("model_attestations" to JsonArray(listed.map { i -> SnpSynth.alter(c.list[i], listIds[i], c.key, nonce) })))
        val http: AttestationHttp = { url, _ ->
            when {
                url.startsWith(DIRECT) && url.contains("include_tls_fingerprint") -> 200 to tls(nonceOf(url)).toString().toByteArray()
                url.startsWith(DIRECT) && url.contains("signing_algo=ed25519") -> 200 to model(nonceOf(url)).toString().toByteArray()
                url.startsWith(DIRECT) -> 200 to node(nonceOf(url)).toString().toByteArray()
                url.contains("model=") -> 200 to list(nonceOf(url)).toString().toByteArray()
                else -> 404 to ByteArray(0)
            }
        }
        /**
         * The fetch's record: the list through near.ai's SDK ([listAmd] in AMD's place), the node leg through teemoon's own check ([amd]). Until
         * 1.2.2 the model's key had a leg of its own on the direct host; the record keeps its rules for a leg that is not a listed entry, so it
         * is put on here as that fetch did.
         */
        suspend fun record(amd: SnpHardwareCheck = SnpSynth.amd, listAmd: SnpHardwareCheck = amd): AttestationRecord {
            val got = AttestationService.fetch(GATEWAY, "", MODEL, AttestationRecord.preview.providerID, gpuNodeUrl = DIRECT, http = http,
                directBase = { DIRECT }, now = { Instant.ofEpochSecond(LEGS_AT) }, snp = amd, reports = NearKit.reports(listNonce = c.nonce, amd = listAmd))
            val nonce = AttestationService.randomNonce(); val leg = model(nonce.hexToBytes()); val key = leg.s("signing_public_key").hexToBytes()
            val modelLeg = AttestationService.snpLeg(leg, key, nonce, amd, LEGS_AT)!!
            val listed = if (key.contentEquals(got.modelEd25519PubKey)) got.modelCandidates else ModelCandidates.enclaves(list(c.nonce.hexToBytes()).toString().toByteArray(), c.nonce, key)
            val fetched = got.copy(modelEd25519PubKey = key, modelSnp = modelLeg, modelQuoteVerification = modelLeg.verification, modelNonce = nonce, modelCandidates = listed, modelCheck = null)
            // the gateway is not the subject: the kit's baseline gateway (Intel TDX), as every send-gate vector has it
            val gw = AttestationRecord.preview
            return fetched.copy(composeHash = gw.composeHash, mrtd = gw.mrtd, osImageHash = gw.osImageHash, intelQuote = gw.intelQuote, composeManifest = gw.composeManifest,
                signingAddress = gw.signingAddress, quoteVerification = gw.quoteVerification, gatewayNonce = gw.gatewayNonce,
                gatewayAdvertisedReportData = gw.gatewayAdvertisedReportData, gatewayTLS = gw.gatewayTLS, gatewayBootLog = gw.gatewayBootLog)
        }
        suspend fun probe(amd: SnpHardwareCheck? = SnpSynth.amd): TlsProbeCheck =
            TlsAttestationVerifier(TlsProbe { url -> TlsProbeResult(200, http(url, emptyMap()).second, TlsKit.certDer) }, snp = { amd }, nowSecs = { LEGS_AT }).check(DIRECT)
    }

    /** The record's own DCAP pass (the SNP slots repeat the fetch's verdicts; no Intel, no engine), with the baseline gateway's verdict. */
    private suspend fun dcap(record: AttestationRecord): RecordDcapVerification =
        DcapService(intelDown())
            .check(record.copy(intelQuote = "")).verification.copy(gateway = upToDate)

    /** A session on [record] with its real DCAP pass and its scopes derived from the record; NVIDIA and the probe as given. */
    private suspend fun session(record: AttestationRecord, probe: TlsProbeCheck? = null): ConfidentialSession {
        val p = Provider.nearAI.copy(id = record.providerID, model = MODEL)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }, checkTls = probe?.let { answer -> { _ -> answer } }),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        s.gpuAttestation = NrasVerification.Verified
        s.dcapVerification = dcap(record)
        if (probe == null) s.tlsAttestation = TlsAttestation.Verified else s.verifyTls(p, DIRECT)
        return s
    }

    /** Key service named, the same on every entry and every leg: 1214 verifies end to end, and a sealed send goes. */
    @Test fun withTheKeyServiceNamedConsistently1214VerifiesEndToEnd() = runTest {
        val fleet = Fleet()
        val record = fleet.record()
        // the list: four clean entries naming one key service
        val listed = record.modelCandidates!!
        assertEquals(List(4) { ModelCandidates.Result.Clean }, listed.enclaves.map { it.result })
        assertEquals(setOf<String?>(SnpSynth.KEY_SERVICE), listed.enclaves.map { it.keyProviderID }.toSet())
        assertFalse(record.candidatesBroken); assertNull(record.candidatesReason)
        // the model leg: the sealed key and this fetch's nonce under AMD's signature, from a listed guest
        assertTrue(record.modelSnp!!.clean && record.modelQuoteVerification!!.isVerified)
        assertEquals(true, record.e2eeKeyBoundToModelTEE)
        assertEquals("1ca6cfaea46cc0f621f76fb00fa6f0aefe9a84fb", record.modelSnp.instanceId)
        // the node leg: its address, twelve zero bytes, its nonce, from another listed guest (the host balances across them)
        assertTrue(record.gpuSnp!!.clean)
        assertEquals("de7ffef4ca1de93708b4009d2e0ec417896d49c2", record.readInstanceID)
        assertFalse(record.readInstanceBroken || record.snpLegBroken)
        assertEquals(true, record.nonceEchoed); assertEquals(true, record.modelNodesBootedTheirCompose)
        // the hardware slots the gates read
        val verdicts = dcap(record)
        assertTrue(verdicts.listed.size == 4 && (verdicts.listed + listOf(verdicts.model!!, verdicts.gpu!!)).all { it is DcapVerification.Verified && !it.isHardFailure })
        // the TLS probe: the live certificate is the attested one, bound with the address under AMD's signature, from a listed guest
        val probe = fleet.probe()
        assertEquals(TlsProbeOutcome.Verified, probe.outcome)
        assertTrue(probe.snp && probe.snpInstanceId == "de7ffef4ca1de93708b4009d2e0ec417896d49c2" && probe.quoteDCAP is DcapOutcome.SnpVerified)
        val s = session(record, probe)
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
        assertNull("${s.e2eeDegradedReason}", s.e2eeDegradedReason)
        assertEquals(AttestationState.OK, s.attestationState)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        assertTrue(s.e2eeBindingIntact && !s.degradeIsHardFailure)
        // the read enclave's scope: a boot record that matches, from the launch digest and HOST_DATA
        assertEquals(BootLogReplay.Matches, s.nearScope!!.bootLogReplay)
        assertTrue(s.listedNearScopes!!.all { it.bootLogReplay == BootLogReplay.Matches })
        // what the copy reads so it never calls the AMD guest Intel TDX
        assertNotNull(record.modelSnp)
    }

    /**
     * Rule A (the maintainer's decision 2026-12-17): the fleet as near.ai serves it today, no key service named on any entry or leg,
     * verifies end to end and a sealed send goes. Each answer is the captured one with only the request's nonce rebuilt.
     */
    @Test fun todaysFleetWithNoKeyServiceNamedVerifiesEndToEnd() = runTest {
        val fleet = Fleet(listIds = List(4) { null }, legId = null)
        val record = fleet.record()
        assertEquals(List(4) { ModelCandidates.Result.Clean }, record.modelCandidates!!.enclaves.map { it.result })
        assertEquals(setOf<String?>(null), record.modelCandidates.enclaves.map { it.keyProviderID }.toSet())
        assertTrue(record.modelSnp!!.clean && record.gpuSnp!!.clean)
        assertFalse(record.candidatesBroken || record.readInstanceBroken || record.snpLegBroken)
        assertEquals(true, record.e2eeKeyBoundToModelTEE)
        val probe = fleet.probe()
        assertEquals(TlsProbeOutcome.Verified, probe.outcome)
        val s = session(record, probe)
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
        assertNull("${s.e2eeDegradedReason}", s.e2eeDegradedReason)
        assertEquals(AttestationState.OK, s.attestationState)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        assertTrue(s.e2eeBindingIntact && !s.degradeIsHardFailure)
        assertTrue(s.listedNearScopes!!.all { it.bootLogReplay == BootLogReplay.Matches })
    }

    private fun summary(s: ConfidentialSession) = AttestationSummary.of(s, Provider.nearAI.copy(id = s.attestation!!.providerID, model = MODEL))
    private val intelWords = Regex("intel|tdx|dcap", RegexOption.IGNORE_CASE)

    /**
     * Rule A's stated limit is data, in the approved words (the maintainer's decision 2026-12-17): set for the fleet as served today,
     * never for a fleet that names its key service, and never while anything blocks.
     */
    @Test fun theKeyServiceLimitIsStatedOnlyForACleanFleetThatNamesNone() = runTest {
        val limit = "near.ai's AMD hardware report doesn't name the key service, so teemoon can't confirm which one gave this enclave its key."
        val today = Fleet(listIds = List(4) { null }, legId = null)
        val s = session(today.record(), today.probe())
        assertTrue(s.attestation!!.keyServiceUnnamed)
        val sum = summary(s)
        assertEquals(limit, sum.keyServiceLimit)
        // the verdict is verified all the same: every check counted passed, nothing asks before a send
        assertEquals(AttestationState.OK, sum.state)
        assertTrue("${sum.allChecks}", sum.allChecks.all { it })
        assertTrue(sum.shareText(0, 0, 0).contains("Key service: $limit"))
        // a fleet that names its key service has no such limit
        val named = Fleet()
        session(named.record(), named.probe()).let { assertFalse(it.attestation!!.keyServiceUnnamed); assertNull(summary(it).keyServiceLimit) }
        // blocked (the list names one and the legs none): the block's own line speaks, never the limit
        session(Fleet(legId = null).record()).let { assertFalse(it.attestation!!.keyServiceUnnamed); assertNull(summary(it).keyServiceLimit) }
    }

    /**
     * The wording pass (1.2.2): nothing says Intel, TDX or DCAP for an AMD guest, and an AMD verdict never fills an Intel slot. The
     * Intel row, its count and its export line speak for the gateway's quote alone; AMD's reports have their own row and line.
     */
    @Test fun anAmdVerdictHasItsOwnRowsAndNeverFillsAnIntelOne() = runTest {
        fun hardware(sum: AttestationSummary) = sum.pillars.first { it.id == "hardware" }.checks
        fun amdRow(sum: AttestationSummary) = hardware(sum).single { it.label == "amd hardware report" }
        fun export(sum: AttestationSummary) = sum.shareText(0, 0, 0).lines()
        val today = Fleet(listIds = List(4) { null }, legId = null)
        // verified: the Intel row is the gateway's, the AMD row is AMD's
        summary(session(today.record(), today.probe())).let { sum ->
            assertEquals(StepState.DONE, sum.dcapState); assertEquals(StepState.DONE, sum.snpState)
            assertEquals(StepState.DONE, amdRow(sum).state)
            assertFalse(amdRow(sum).detail, intelWords.containsMatchIn(amdRow(sum).detail))
            assertTrue(export(sum).contains("amd hardware report (kdsintf.amd.com): verified") && export(sum).contains("GPU Node SEV-SNP Report: Valid"))
            assertTrue(export(sum).none { it.startsWith("GPU Node TDX") })
            assertTrue(sum.pillars.first { it.id == "hardware" }.summaryLine.contains("AMD SEV-SNP"))
            val run = sum.verificationRun.flatMap { it.steps }.filter { it.detail.contains("amd", ignoreCase = true) }
            assertEquals(listOf("the AMD hardware report verifies under AMD's root key"), run.map { it.detail })
        }
        // AMD gave no answer: the AMD row says so in the shared draft line; Intel's row stays the gateway's verdict, untouched
        val down = SnpHardwareCheck { _, _ -> SnpAuth.Unreachable("no response from kdsintf.amd.com") }
        summary(session(today.record(down))).let { sum ->
            assertEquals(StepState.UNCHECKED, sum.snpState); assertEquals(AMD_LINE, sum.snpDetail); assertEquals(AMD_LINE, amdRow(sum).detail)
            assertEquals(StepState.DONE, sum.dcapState)
            assertFalse(sum.dcapDetail, sum.dcapDetail.contains("amd", ignoreCase = true))
            assertTrue(export(sum).any { it.startsWith("Intel DCAP (dcap-qvl): Verified") } && export(sum).contains("amd hardware report (kdsintf.amd.com): incomplete"))
            val step = sum.verificationRun.flatMap { it.steps }.single { it.detail == AMD_LINE }
            assertEquals(RunStepStatus.FLAG, step.status)
            assertTrue(sum.allChecks.any { !it })
        }
        // AMD's chain refuses the model leg's report: the AMD row fails in the shared draft line, and no Intel row or line carries it
        val forged = Fleet(listIds = List(4) { null }, legId = null, edit = { name, l -> if (name == "model") JsonObject(l + ("dstack_attestation" to JsonPrimitive(l.s("dstack_attestation").let { hex ->
            val at = (4 + 0x90) * 2; hex.substring(0, at) + (if (hex[at] == '0') '1' else '0') + hex.substring(at + 1) }))) else l })
        summary(session(forged.record())).let { sum ->
            assertEquals(StepState.STUCK, sum.snpState); assertEquals(AMD_REPORT_LINE, sum.snpDetail)
            assertEquals(StepState.DONE, sum.dcapState)
            assertTrue(export(sum).any { it.startsWith("Intel DCAP (dcap-qvl): Verified") } && export(sum).contains("amd hardware report (kdsintf.amd.com): failed"))
            for (row in sum.pillars.flatMap { it.checks }.filter { it.state == StepState.STUCK })
                assertFalse("${row.label}: ${row.detail}", intelWords.containsMatchIn(row.detail))
            assertEquals("Model SEV-SNP report verification failed", sum.e2eeFailDetail)
            assertTrue(sum.verificationRun.flatMap { it.steps }.any { it.detail == AMD_REPORT_LINE && it.status == RunStepStatus.FAIL })
        }
    }

    /** A report from a processor teemoon holds no firmware floor for (anything but Turin) blocks under its own shared draft line. */
    @Test fun aProcessorWithNoFirmwareFloorBlocksUnderItsOwnLine() = runTest {
        val line = "this model runs on an AMD processor teemoon has no minimum firmware level for."
        fun otherCpu(leg: JsonObject): JsonObject {
            val e = SnpEvidence.decode(leg.s("dstack_attestation"))
            val report = e.reportBytes.copyOf().also { it[0x188] = 0x19 }   // family 19h: Milan or Genoa
            return JsonObject(leg + ("dstack_attestation" to JsonPrimitive(SnpSynth.encode(SnpEvidence(report, e.certChain, e.mrConfig, e.stackReportData, e.vmConfig)))))
        }
        val asked = SnpSynth.asked
        val body = JsonObject(mapOf("model_attestations" to JsonArray(c.list.map(::otherCpu)))).toString().toByteArray()
        val listed = ModelCandidates.enclaves(body, c.nonce, c.key, AttestationService.snpAnswers(body, TestSdk({ throw AssertionError("AMD is not asked about a report teemoon refuses to read") }, LEGS_AT).amd, LEGS_AT))!!
        assertEquals(List(4) { ModelCandidates.Result.Mismatch(ModelCandidates.Why.UNKNOWN_CPU) }, listed.enclaves.map { it.result })
        assertEquals(asked, SnpSynth.asked)
        assertEquals(line, AttestationRecord.preview.copy(modelCandidates = listed).candidatesReason)
        // a read leg: the same line, and a block
        val fleet = Fleet(listIds = List(4) { null }, legId = null, edit = { name, l -> if (name == "model") otherCpu(l) else l })
        val record = fleet.record()
        assertEquals(ModelCandidates.Why.UNKNOWN_CPU, record.snpLegFinding)
        val s = session(record)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
        assertEquals(line, s.e2eeDegradedReason)
        assertEquals(line, summary(s).snpDetail)
    }

    /**
     * Rule A's consistency half: a key service named on some of the key's entries or legs and not others, or two of them, blocks.
     * Which line shows (the maintainer's wording, 2026-12-17): only some reports naming one reads the reports' line, two named ids the list's.
     */
    @Test fun aKeyServiceNamedOnSomeEntriesOrLegsOrDifferingBlocks() = runTest {
        val differs = ModelCandidates.Why.KEY_PROVIDER_DIFFERS
        val some = ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE
        val plain = ListedEnclaveReason.OTHER_KEY_SERVICE
        suspend fun blocked(record: AttestationRecord, line: String, probe: TlsProbeCheck? = null) = session(record, probe).let { s ->
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(line, s.e2eeDegradedReason)
        }
        // missing on one listed entry (the third): partial presence, that entry is unlike the first
        val missing = Fleet(listIds = listOf(SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE, null, SnpSynth.KEY_SERVICE)).record()
        assertEquals(listOf(null, null, differs, null), missing.modelCandidates!!.enclaves.map { (it.result as? ModelCandidates.Result.Mismatch)?.why })
        blocked(missing, some)
        // named on one entry only, with the legs as served today
        val one = Fleet(listIds = listOf(null, null, SnpSynth.KEY_SERVICE, null), legId = null).record()
        assertEquals(listOf(null, null, differs, null), one.modelCandidates!!.enclaves.map { (it.result as? ModelCandidates.Result.Mismatch)?.why })
        blocked(one, some)
        // another id on one entry: every entry is genuine, and the list names two key services for one key
        val split = Fleet(listIds = listOf(SnpSynth.KEY_SERVICE, SnpSynth.OTHER_KEY_SERVICE, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE)).record()
        assertEquals(listOf(null, differs, null, null), split.modelCandidates!!.enclaves.map { (it.result as? ModelCandidates.Result.Mismatch)?.why })
        blocked(split, plain)
        // another id on the FIRST entry marks every other entry: still a block, never a pass
        val first = Fleet(listIds = listOf(SnpSynth.OTHER_KEY_SERVICE, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE)).record()
        assertEquals(3, first.modelCandidates!!.enclaves.count { it.result == ModelCandidates.Result.Mismatch(differs) })
        assertEquals(TrustSendPolicy.BLOCK, session(first).sendPolicy)
        // named on the list and missing on the read legs: each leg is genuine, and the legs block on their own
        val legsMissing = Fleet(legId = null)
        legsMissing.record().let { r ->
            assertFalse(r.candidatesBroken); assertTrue(r.modelSnp!!.clean && r.gpuSnp!!.clean)
            assertTrue(r.snpLegBroken)
            blocked(r, some)
        }
        // named on the legs and on no listed entry
        Fleet(listIds = List(4) { null }).record().let { r -> assertFalse(r.candidatesBroken); assertTrue(r.snpLegBroken); blocked(r, some) }
        // another id on the legs than the list's
        Fleet(legId = SnpSynth.OTHER_KEY_SERVICE).record().let { r -> assertFalse(r.candidatesBroken); assertTrue(r.snpLegBroken); blocked(r, plain) }
        // the TLS probe's guest is held to the same rule by the session: verified on its own, failed against a list that names another
        val named = Fleet().record()
        for (probe in listOf(legsMissing.probe(), Fleet(legId = SnpSynth.OTHER_KEY_SERVICE).probe())) {
            assertEquals(TlsProbeOutcome.Verified, probe.outcome)
            session(named, probe).let { s ->
                assertEquals(TlsProbeOutcome.Snp(differs), s.verifyValues.tlsProbe!!.outcome)
                assertTrue(s.tlsAttestation is TlsAttestation.Failed)
                // the probe's verdict carries no ids: the list's line
                assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(plain, s.e2eeDegradedReason)
            }
        }
        session(Fleet(listIds = List(4) { null }, legId = null).record(), Fleet().probe()).let { s ->
            assertEquals(TlsProbeOutcome.Snp(differs), s.verifyValues.tlsProbe!!.outcome); assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        }
    }

    /**
     * The read legs (iOS's mapping, the reference; the maintainer's wording 2026-12-17): the model and node reports each naming a key
     * service and the ids differing read the "different key services" line; one of them naming none reads the "don't agree" line. The
     * block is unchanged either way (display only).
     */
    @Test fun theReadLegsNamingTwoIdsReadDifferentKeyServicesAndOnlyOneNamingOneReadsDontAgree() = runTest {
        val some = "near.ai's hardware reports don't agree on which key service gave this enclave its key."
        val plain = "near.ai's enclaves for this model name different key services for the same key."
        for ((fleet, line) in listOf(Fleet(nodeId = SnpSynth.OTHER_KEY_SERVICE) to plain, Fleet(nodeId = null) to some,
                Fleet(listIds = List(4) { null }, legId = null, nodeId = SnpSynth.KEY_SERVICE) to some)) {
            val record = fleet.record()
            assertFalse(record.candidatesBroken); assertTrue(record.snpLegKeyServiceDiffers)
            assertEquals(line, record.snpLegReason)
            val s = session(record)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(line, s.e2eeDegradedReason)
        }
    }

    /** An SEV-SNP read leg held against an Intel TDX list: TDX and AMD reports compared, so the "don't agree" line; still a block. */
    @Test fun anAmdLegAgainstAnIntelListReadsDontAgree() = runTest {
        val r = Fleet().record()
        val tdx = r.copy(modelCandidates = ModelCandidates.Listed(r.modelCandidates!!.enclaves.map { it.copy(snp = null, quoteHex = "04") }))
        assertFalse(tdx.candidatesBroken); assertTrue(tdx.snpLegKeyServiceDiffers)
        assertEquals(ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE, tdx.snpLegReason)
    }

    /**
     * Case 2 (2026-12-17): only some of near.ai's AMD reports name a key service: on the list, or between the read legs and the list.
     * Its own line; the plain case, every report naming one and the ids differing, keeps the list's approved line.
     */
    @Test fun onlySomeAmdReportsNamingAKeyServiceReadTheirOwnLineAndTwoIdsTheListsLine() = runTest {
        val some = "near.ai's hardware reports don't agree on which key service gave this enclave its key."
        val plain = "near.ai's enclaves for this model name different key services for the same key."
        suspend fun line(fleet: Fleet) = fleet.record().let { r -> session(r).also { assertEquals(TrustSendPolicy.BLOCK, it.sendPolicy) }.e2eeDegradedReason }
        // on the list
        assertEquals(some, line(Fleet(listIds = listOf(SnpSynth.KEY_SERVICE, null, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE))))
        assertEquals(some, line(Fleet(listIds = listOf(null, SnpSynth.KEY_SERVICE, null, null), legId = null)))
        // two ids and an entry naming none: two names, so "different key services" (kit sendgate 0.9.13 snp.keyService
        // two-names-and-one-unnamed: reason otherKeyService). Until the kit was vendored this read "don't agree" here.
        assertEquals(plain, line(Fleet(listIds = listOf(SnpSynth.KEY_SERVICE, SnpSynth.OTHER_KEY_SERVICE, SnpSynth.KEY_SERVICE, null))))
        // the legs against the list
        assertEquals(some, line(Fleet(legId = null)))
        assertEquals(some, line(Fleet(listIds = List(4) { null })))
        // the plain case: every report names one, and the ids differ
        assertEquals(plain, line(Fleet(listIds = listOf(SnpSynth.KEY_SERVICE, SnpSynth.OTHER_KEY_SERVICE, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE))))
        assertEquals(plain, line(Fleet(listIds = listOf(SnpSynth.OTHER_KEY_SERVICE, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE, SnpSynth.KEY_SERVICE))))
        assertEquals(plain, line(Fleet(legId = SnpSynth.OTHER_KEY_SERVICE, nodeId = SnpSynth.OTHER_KEY_SERVICE)))
    }

    /** Each read leg gates on its own: one leg failing blocks with every other leg and the whole list clean. */
    @Test fun eachReadLegBlocksOnItsOwn() = runTest {
        fun flip(hex: String, at: Int) = hex.substring(0, at) + (if (hex[at] == '0') '1' else '0') + hex.substring(at + 1)
        fun forged(leg: JsonObject) = JsonObject(leg + ("dstack_attestation" to JsonPrimitive(flip(leg.s("dstack_attestation"), (4 + 0x90) * 2))))
        fun otherCompose(leg: JsonObject): JsonObject {
            val info = leg.getValue("info").jsonObject; val tcb = info.getValue("tcb_info").jsonObject
            return JsonObject(leg + ("info" to JsonObject(info + ("tcb_info" to JsonObject(tcb + ("app_compose" to JsonPrimitive(tcb.s("app_compose") + " ")))))))
        }
        suspend fun blocked(fleet: Fleet, line: String, listClean: Boolean = true, check: (AttestationRecord) -> Unit = {}) {
            val record = fleet.record()
            if (listClean) assertFalse("the list is clean: the leg is what blocks ($line): ${record.modelCandidates?.enclaves?.map { it.result }}", record.candidatesBroken)
            check(record)
            val s = session(record)
            assertEquals(line, TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(line, s.degradeIsHardFailure && !s.e2eeBindingIntact)
            assertEquals(line, s.e2eeDegradedReason)
        }
        for (leg in listOf("model", "gpu")) {
            // a report AMD didn't sign (one changed byte of the measurement)
            blocked(Fleet(edit = { name, l -> if (name == leg) forged(l) else l }), AMD_REPORT_LINE) { r ->
                assertEquals(ModelCandidates.Why.QUOTE_INVALID, r.snpLegFinding)
                assertTrue((if (leg == "model") r.modelSnp else r.gpuSnp)!!.auth is SnpAuth.Failed)
            }
            // another compose than the one HOST_DATA commits to
            blocked(Fleet(edit = { name, l -> if (name == leg) otherCompose(l) else l }), ReadEnclaveReason.CODE) { r -> assertEquals(ModelCandidates.Why.MR_CONFIG, r.snpLegFinding) }
        }
        // the model leg names another key than the one its report binds (the list then holds another key than the send would seal to, as well)
        blocked(Fleet(edit = { name, l -> if (name == "model") JsonObject(l + ("signing_public_key" to JsonPrimitive(LiveDsv41.snpBase.key.toHex()))) else l }), ReadEnclaveReason.KEY_NOT_BOUND, listClean = false) { r ->
            assertEquals(ModelCandidates.Why.KEY_NOT_IN_QUOTE, r.modelSnp!!.why)
        }
        // the node leg names another address than the one its report binds: reply signatures could never be checked against it
        blocked(Fleet(edit = { name, l -> if (name == "gpu") JsonObject(l + ("signing_address" to JsonPrimitive("0x" + "11".repeat(20)))) else l }), ReadEnclaveReason.KEY_NOT_BOUND) { r ->
            assertEquals(ModelCandidates.Why.KEY_NOT_IN_QUOTE, r.gpuSnp!!.why)
        }
        // AMD gave no answer for the read legs' reports only (the list's are answered): blocked, under AMD's own line, never "send anyway"
        val unreachable = SnpHardwareCheck { e, now -> SnpAuth.Unreachable("no response from kdsintf.amd.com") }
        Fleet().record(unreachable).let { r ->
            assertEquals(ModelCandidates.Why.HARDWARE_UNREACHABLE, r.snpLegFinding)
            val s = session(r)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(AMD_LINE, s.e2eeDegradedReason)
        }
        // AMD answers for the list and not for the node leg's report (its address is what that report binds): the leg alone blocks
        val nodeAddress = AttestationService.nodeBinding(captured("gpu").s("signing_address"))!!
        val notTheNode = SnpHardwareCheck { e, now -> if (e.report.reportData.copyOfRange(0, 32).contentEquals(nodeAddress)) SnpAuth.Unreachable("no response") else SnpSynth.amd.check(e, now) }
        Fleet().record(notTheNode).let { r ->
            assertTrue(!r.candidatesBroken && r.modelSnp!!.clean && r.gpuSnp!!.why == ModelCandidates.Why.HARDWARE_UNREACHABLE)
            assertNull("an unverified report names no one", r.readInstanceID)
            val s = session(r)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(AMD_LINE, s.e2eeDegradedReason)
        }
    }

    /**
     * AMD busy (security review round 3): wherever it lands, a listed entry, a read leg or the TLS probe, the send is blocked as a
     * hard failure under AMD's busy line: AMD was reached and said "busy", so never the soft "couldn't check" ask, never "send anyway".
     */
    @Test fun amdBusyBlocksAsAHardFailureAtEveryLeg() = runTest {
        val busy = SnpAuth.Busy("amd key server is throttling requests")
        // a listed entry: the read legs answered, every listed report busy
        Fleet().record(listAmd = { _, _ -> busy }).let { r ->
            assertTrue("the legs verified: the list alone is busy", r.modelSnp!!.clean && r.gpuSnp!!.clean)
            assertTrue(r.modelCandidates!!.enclaves.all { it.snp is SnpAuth.Busy })
            assertEquals(ListedEnclaveReason.AMD_BUSY, r.candidatesReason)
            assertTrue("the wait AMD named is kept", r.modelCandidates.enclaves.all { it.check!!.retryAfterMs == NearKit.AMD_WAIT_MS.toLong() })
            val s = session(r)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            // round 4: AMD is the cause, so AMD's line, not "not listed" (a busy entry has no id, so the legs' guests read as unlisted)
            assertEquals(ListedEnclaveReason.AMD_BUSY, s.e2eeDegradedReason); assertEquals(BlockFraming.COULDNT_CHECK, s.blockFraming)
        }
        // a read leg: the node leg's report busy, everything else answered
        val nodeAddress = AttestationService.nodeBinding(captured("gpu").s("signing_address"))!!
        val nodeBusy = SnpHardwareCheck { e, now -> if (e.report.reportData.copyOfRange(0, 32).contentEquals(nodeAddress)) busy else SnpSynth.amd.check(e, now) }
        Fleet().record(nodeBusy).let { r ->
            assertTrue(!r.candidatesBroken && r.modelSnp!!.clean && r.gpuSnp!!.why == ModelCandidates.Why.HARDWARE_BUSY)
            val s = session(r)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(ListedEnclaveReason.AMD_BUSY, s.e2eeDegradedReason); assertEquals(BlockFraming.COULDNT_CHECK, s.blockFraming)
        }
        // the TLS probe: its report busy, the record clean
        val fleet = Fleet()
        session(fleet.record(), fleet.probe { _, _ -> busy }).let { s ->
            assertEquals(TlsProbeOutcome.Snp(ModelCandidates.Why.HARDWARE_BUSY), s.verifyValues.tlsProbe!!.outcome)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(ListedEnclaveReason.AMD_BUSY, s.e2eeDegradedReason); assertEquals(BlockFraming.COULDNT_CHECK, s.blockFraming)
        }
    }

    /**
     * A message held while a check can't finish: with no key to seal to, preparing its turn notes "not encrypted" on the session, which reads as evidence, so the
     * message said "verification failed" (seen on the emulator, 2026-12-24). Nothing was sent, and nothing failed.
     */
    @Test fun aTurnWithNothingToSealToIsNoFailedCheck() = runTest {
        // no verified report for the key, as with Intel silent and no copies kept
        val r = Fleet().record(amd = { _, _ -> SnpAuth.Busy("busy") }).copy(modelCheck = ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.OtherCheckFailed("x"), why = ModelCandidates.Why.LOCAL_FAULT))
        val s = session(r); s.lastRequestUsedE2EE = null; s.verifierSettleTimeoutMs = 1
        assertEquals("before the turn", BlockFraming.COULDNT_CHECK, s.blockFraming)
        assertNull("nothing to seal to", s.prepareTurn()?.e2eePeer)
        assertEquals("the turn is prepared, nothing has left", BlockFraming.COULDNT_CHECK, s.blockFraming)
    }

    /**
     * protects: a real refusal stays "verification failed" however much beside it couldn't be checked, and the gate's block never depends on
     * which it is (2026-12-24). Real records: one part refused, every other AMD answer busy.
     */
    @Test fun anyEvidenceBesideABusyAmdIsAFailure() = runTest {
        val busy = SnpAuth.Busy("busy"); val bad = SnpAuth.Failed("the report's signature")
        val r = Fleet().record(amd = { _, _ -> busy })
        assertTrue(r.modelCandidates!!.enclaves.all { it.snp is SnpAuth.Busy } && r.gpuSnp!!.auth is SnpAuth.Busy && r.modelSnp!!.auth is SnpAuth.Busy)
        fun check(what: String, s: ConfidentialSession, framing: BlockFraming) {
            assertEquals(what, TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(what, TrustSendPolicy.BLOCK, s.sendPolicyAfterConfirmations)
            assertTrue(what, s.degradeIsHardFailure); assertEquals(what, framing, s.blockFraming)
        }
        check("everything busy", session(r), BlockFraming.COULDNT_CHECK)
        // the fourth entry refused, behind three that nobody could check: none of the four has an id, so they read as one instance
        val refusal = ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.SnpRefused("x"), why = ModelCandidates.Why.QUOTE_INVALID, snp = bad)
        val one = r.copy(modelCandidates = r.modelCandidates.copy(enclaves = r.modelCandidates.enclaves.mapIndexed { i, e -> if (i < 3) e else e.copy(result = ModelCandidates.Result.Mismatch(refusal.why!!), snp = bad, check = refusal) }))
        check("one listed report refused", session(one), BlockFraming.FAILED)
        check("the node's report refused, the model's busy", session(r.copy(gpuSnp = SnpLeg(bad, ModelCandidates.Why.QUOTE_INVALID, null, null))), BlockFraming.FAILED)
        check("the legs name two key services", session(Fleet(nodeId = "another").record(listAmd = { _, _ -> busy })), BlockFraming.FAILED)
        check("a turn went out plain", session(r).also { it.lastRequestUsedE2EE = false }, BlockFraming.FAILED)
        check("NVIDIA said no", session(r).also { it.gpuAttestation = NrasVerification.Failed("NVIDIA attestation verdict: FAIL") }, BlockFraming.FAILED)
        check("NVIDIA's token was outside this phone's clock", session(r).also { it.gpuAttestation = NrasVerification.Failed("x", couldntCheck = true) }, BlockFraming.COULDNT_CHECK)
        check("another certificate", session(r).also { it.tlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint") }, BlockFraming.FAILED)
        check("the probe's report refused", session(r, Fleet().probe { _, _ -> bad }), BlockFraming.FAILED)
        check("a gateway boot log that differs", session(r.copy(gatewayBootLog = BootLogReplay.Mismatch(BootLogReplay.What.RTMR3))), BlockFraming.FAILED)
        check("a gateway the SDK refused", session(r.copy(gatewayCheck = ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.OtherCheckFailed("x"), why = ModelCandidates.Why.NONCE))), BlockFraming.FAILED)
        check("a gateway report that couldn't be read", session(r.copy(gatewayCheck = ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.OtherCheckFailed("x"), why = ModelCandidates.Why.LOCAL_FAULT))), BlockFraming.COULDNT_CHECK)
        // no list, and an AMD guest answered the probe: what its list would have said isn't known
        check("no list", session(r.copy(modelCandidates = null, modelCandidatesListFailed = true), Fleet().probe()), BlockFraming.COULDNT_CHECK)
        check("a guest that is not on a list that verified", session(Fleet(listed = listOf(1)).record(), Fleet().probe()), BlockFraming.FAILED)
    }

    /**
     * Round 4 (the maintainer-facing line is the review's call: AMD's line when AMD is the cause): only the listed entries busy or unreachable,
     * the read legs and the TLS probe verified. The block is unchanged; the line is AMD's, not "not listed", at the session and on the
     * probe; and with no list loaded, a probe an SEV-SNP guest answered says the list didn't load.
     */
    @Test fun onlyTheListedEntriesUncheckedSayAmdsLine() = runTest {
        for ((auth, line, why) in listOf(
            Triple(SnpAuth.Busy("amd key server is throttling requests"), ListedEnclaveReason.AMD_BUSY, ModelCandidates.Why.HARDWARE_BUSY),
            Triple(SnpAuth.Unreachable("no response from kdsintf.amd.com"), ListedEnclaveReason.AMD_UNREACHABLE, ModelCandidates.Why.HARDWARE_UNREACHABLE))) {
            val fleet = Fleet()
            val r = fleet.record(listAmd = { _, _ -> auth })
            assertTrue(r.modelSnp!!.clean && r.gpuSnp!!.clean && r.modelCandidates!!.enclaves.all { it.snp!!::class == auth::class })
            assertEquals(why, r.listUncheckedWhy)
            assertEquals(CheckFailure(FailedCheck.CHECK_UNFINISHED, line), r.snpLegFailure)
            session(r).let { s ->
                assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
                assertEquals(line, s.e2eeDegradedReason)
            }
            // the probe's guest is matched against those entries: AMD's reason, not "unlisted"
            session(r, fleet.probe()).let { s ->
                assertEquals(TlsProbeOutcome.Snp(why), s.verifyValues.tlsProbe!!.outcome)
                assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(line, s.e2eeDegradedReason)
            }
            // the node leg's guest unlisted for the same cause (no model leg to speak first): AMD's line too
            session(r.copy(modelSnp = null)).let { s -> assertTrue(r.readInstanceUnlisted); assertEquals(line, s.e2eeDegradedReason) }
        }
        // the list didn't load, and an SEV-SNP guest answered the probe: the list's line, not "not listed"
        val fleet = Fleet()
        val noList = fleet.record().copy(modelCandidates = null, modelCandidatesListFailed = true)
        session(noList, fleet.probe()).let { s ->
            assertEquals(TlsProbeOutcome.SnpUnlisted, s.verifyValues.tlsProbe!!.outcome)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(ListedEnclaveReason.LIST_FAILED, s.e2eeDegradedReason)
        }
        // evidence keeps its line: an entry that failed its own check is not AMD's
        assertNull(Fleet().record().listUncheckedWhy)
    }

    /** near.ai balances a host across guests: a leg answered by a guest that is not a listed, verified entry blocks. */
    @Test fun aLegAnsweredByAnUnlistedGuestBlocks() = runTest {
        // the list without the model leg's guest (entry 0, 1ca6…): the model leg is genuine and unlisted
        val noModelGuest = Fleet(listed = listOf(1, 2, 3))
        noModelGuest.record().let { r ->
            assertTrue(r.modelSnp!!.clean && !r.candidatesBroken && r.snpModelLegUnlisted && r.snpLegBroken)
            val s = session(r)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure)
            assertEquals(ReadEnclaveReason.NOT_LISTED, s.e2eeDegradedReason)
        }
        // the list without the node leg's and the TLS leg's guest (entry 3, de7f…)
        val noNodeGuest = Fleet(listed = listOf(0, 1, 2))
        val r = noNodeGuest.record()
        assertTrue(r.gpuSnp!!.clean && r.readInstanceUnlisted)
        session(r).let { s -> assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(ReadEnclaveReason.NOT_LISTED, s.e2eeDegradedReason) }
        // the TLS probe's guest is matched to the list by the session: verified on its own, failed against this record
        val probe = noNodeGuest.probe()
        assertEquals(TlsProbeOutcome.Verified, probe.outcome)
        val full = Fleet().record()
        val listedWithout = full.copy(modelCandidates = full.modelCandidates!!.copy(enclaves = full.modelCandidates.enclaves.filter { it.instanceID != probe.snpInstanceId }), gpuNodeReport = null, gpuSnp = null)
        session(listedWithout, probe).let { s ->
            assertTrue(s.tlsAttestation is TlsAttestation.Failed)
            assertEquals(TlsProbeOutcome.SnpUnlisted, s.verifyValues.tlsProbe!!.outcome)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        }
        // listed, but that entry is not clean: not a verified guest either
        val unclean = full.copy(modelCandidates = full.modelCandidates.copy(enclaves = full.modelCandidates.enclaves.map {
            if (it.instanceID == full.modelSnp!!.instanceId) it.copy(result = ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE)) else it }))
        assertTrue(unclean.snpModelLegUnlisted)
    }

    /** The TLS probe on an SEV-SNP guest: every binding its TDX twin has, under AMD's signature; nothing short of all of them verifies. */
    @Test fun theTlsProbeHoldsEveryBindingOrFails() = runTest {
        val fleet = Fleet()
        suspend fun outcome(body: (ByteArray) -> JsonObject, cert: ByteArray? = TlsKit.certDer, amd: SnpHardwareCheck? = SnpSynth.amd, nonce: String? = null): TlsProbeOutcome =
            TlsAttestationVerifier(TlsProbe { url -> TlsProbeResult(200, body(nonceOf(url)).toString().toByteArray(), cert) }, snp = { amd }, nowSecs = { LEGS_AT },
                nonces = { nonce ?: AttestationService.randomNonce() }).check(DIRECT).outcome
        assertEquals(TlsProbeOutcome.Verified, outcome(fleet::tls))
        // the verdict-only form has no list to match the guest to: it fails rather than pass unmatched
        assertTrue(TlsAttestationVerifier(TlsProbe { url -> TlsProbeResult(200, fleet.tls(nonceOf(url)).toString().toByteArray(), TlsKit.certDer) }, snp = { SnpSynth.amd },
            nowSecs = { LEGS_AT }).verify(DIRECT) is TlsAttestation.Failed)
        // the connection presents another certificate than the attested one
        assertEquals(TlsProbeOutcome.LiveCertDiffers, outcome({ n -> JsonObject(fleet.tls(n) + ("tls_cert_fingerprint" to JsonPrimitive("00".repeat(32)))) }))
        assertEquals(TlsProbeOutcome.NoCertCaptured, outcome(fleet::tls, cert = null))
        // the attested fingerprint is the live one, but the report binds another (the node leg's report, which binds the address alone)
        assertEquals(TlsProbeOutcome.Snp(ModelCandidates.Why.KEY_NOT_IN_QUOTE), outcome({ n -> JsonObject(fleet.node(n) + ("tls_cert_fingerprint" to JsonPrimitive(TlsKit.tlsCertFingerprint))) }))
        // a replay: the report echoes another probe's nonce
        assertEquals(TlsProbeOutcome.Snp(ModelCandidates.Why.NONCE), outcome({ fleet.tls(ByteArray(32) { 9 }) }))
        // a report AMD didn't sign, and AMD not answering: both fail the probe (hard), never "couldn't check, ask"
        assertEquals(TlsProbeOutcome.Snp(ModelCandidates.Why.QUOTE_INVALID), outcome(fleet::tls, amd = { _, _ -> SnpAuth.Failed("invalid SNP report signature") }))
        val down = outcome(fleet::tls, amd = { _, _ -> SnpAuth.Unreachable("no response") })
        assertEquals(TlsProbeOutcome.Snp(ModelCandidates.Why.HARDWARE_UNREACHABLE), down)
        assertTrue(down.verification is TlsAttestation.Failed)
        // no key service in the probe's signed launch, as served today: the probe verifies (the session holds it to the list's)
        assertEquals(TlsProbeOutcome.Verified, outcome(Fleet(legId = null)::tls))
        // with no AMD check wired the probe reads TDX only: an SNP answer has no quote to parse, and fails
        assertEquals(TlsProbeOutcome.QuoteUnparseable, outcome(fleet::tls, amd = null))
        // the session's lines for a failed SNP probe
        val record = fleet.record()
        session(record, fleet.probe { _, _ -> SnpAuth.Unreachable("no response") }).let { s ->
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure); assertEquals(AMD_LINE, s.e2eeDegradedReason)
        }
        session(record, fleet.probe { _, _ -> SnpAuth.Failed("invalid SNP report signature") }).let { s ->
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue(s.degradeIsHardFailure); assertEquals(AMD_REPORT_LINE, s.e2eeDegradedReason)
        }
    }

    /**
     * A check that couldn't be done for the read leg's AMD report (the verifier failing here, a stale list, AMD's collateral unusable) is
     * the orange couldn't-check state in the summary and a FLAG in the run, as AMD not answering is; it blocks all the same (security
     * review of, 2026-12-19: each was a failure's red and FAIL).
     */
    @Test fun anAmdCheckThatCouldntBeDoneIsAFlagNotAFailure() = runTest {
        val today = Fleet(listIds = List(4) { null }, legId = null)
        for ((auth, line) in listOf(
            SnpAuth.Fault("deadline exceeded") to ListedEnclaveReason.AMD_LOCAL_FAULT,
            SnpAuth.RevocationUnchecked("AMD CRL outside validity period") to ListedEnclaveReason.AMD_CRL_STALE,
            SnpAuth.CollateralUnusable("invalid PEM certificate") to ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE,
            // : AMD reached but rate-limiting the chip's certificate
            SnpAuth.Busy("HTTP 429 from kdsintf.amd.com") to ListedEnclaveReason.AMD_BUSY)) {
            val s = session(today.record(SnpHardwareCheck { _, _ -> auth }))
            val sum = summary(s)
            assertEquals("$auth", StepState.UNCHECKED, sum.snpState)
            assertEquals(line, sum.snpDetail)
            val step = sum.verificationRun.flatMap { it.steps }.single { it.detail == line }
            assertEquals("$auth", RunStepStatus.FLAG, step.status)
            assertEquals("$auth blocks", TrustSendPolicy.BLOCK, s.sendPolicy)
        }
    }

}
