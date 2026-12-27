// kit sendgate 0.9.10 (the iOS repo, an earlier commit, round 3): the 34 `unboundCases` rows and `unboundReasonLines`, everyUnboundCaseGivesItsPolicyAskTitleAndReason. Written from
//        handoff/108/108-android.md; iOS's SendGateRuleTests at aee1923 was not read here. The `known` rows go through adopt(), the refresh itself.
// kit sendgate 0.9.9 (the iOS repo, an earlier commit): the `unbound/` vectors (a binding of notBound, or of unchecked beside a running outcome) are not built here.
//        Their report and the bytes a fetch answers come from UnboundRunningEvidence, and the session's own DCAP step, compose-file pass and NearTrustScope.from()
//        make the scope: `nearScopeOverride` is never set for them. UnboundRunningGateTest holds what each one compared.
// ports: teemoonTests/VerifyValuesTests.swift (iOS, not in its public tree; baselineSessionWithStore: the harness session with a last-passing store, as iOS plants providers.lastPassing)
// ports: teemoonTests/SendGateRuleTests.swift (iOS port pending (1.2.2);, kit 0.9.9: readInstance unreachedRejected / unreachedMisrouted, outage/read-node-rejected-4xx and outage/read-node-misrouted); (iOS v1.3.0;, kit 0.9.5: readInstance unreached — no read report beside a loaded list — the unavailable alert for a soft block, the-read-node-unreached listed row); (iOS v1.3.0; 1.1.2, kit 0.8.0 from b04a6ae7: applyNearFetch, the alert names listFailed only without keyRejectedAsks, the vector's ask); (iOS v1.3.0; 1.1.2: a dstack-shaped read report, ids as hex labels, the claimsAnotherID / noQuoteBesideListedBootAbsent / liveList vectors); (iOS v1.3.0; 1.1.2: the *OnReadInstance vectors for every listed check, empty/blank listed ids, listedStates readInstance); (iOS v1.3.0; 1.1.2: readInstance vectors; the baseline's read enclave is the first listed); (iOS v1.3.0; 1.1.2: the four *OnReadInstance vectors); (iOS v1.3.0; 1.1.2: private notes; aReadEnclaveWithNoBootLogBlocksWithItsOwnReason); (iOS v1.3.0; 1.1.2: evidence beside a failed list is the blocked alert, green on arrival); (iOS v1.3.0; listedScope bootAbsentOnReadInstance); (iOS v1.3.0; 1.1.2 trust simplification, kit 0.7.0: the SDK's rule; landsAfterSend, listedStates, the new change keys, alert listFailed)
// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.3.0; 1.1.1 audit A13: candidates keyProviderDiffers, kit 0.6.7); (iOS v1.3.0; 1.1.1 audit A4: the listedScope changes, kit 0.6.6); (iOS v1.3.0; 1.1.1 audit A2/A1: aForgedListedEnclaveBlocks, aListedEnclavesDCAPGatesLikeTheModelLegs, kit 0.6.5
//        evidence/listed-enclave-dcap-rejected + outage/listed-enclave-intel-pcs; aForgedFirstEnclaveBlocksWhileIntelCannotBeReached is
//        aForgedFirstEnclaveWithIntelUnreachableBlocksWithNoAsk here, same scenario, Android's name)
//        teemoonTests/SendGateRuleTests.swift (iOS v1.3.0; 1.1.1: aModelKeyWithNoQuoteBlocks, keyWithNoQuote, kit 0.6.3 evidence/model-key-no-quote)
//        teemoonTests/SendGateRuleTests.swift (iOS v1.3.0; 1.2.0 gateway pin: gwTls/gwBoot kit atoms (sendgate 0.9.2, 6d21c052), aGatewayCertificateItsQuoteDoesNotCoverBlocks, aGatewayBootLogMismatchBlocks, noGatewayEvidenceAsksBeforeASealedSend)
//        teemoonTests/SendGateRuleTests.swift (iOS v1.3.0; everyVectorGivesItsPolicyAndAlert, aSealHoldingSoftStateNeverOffersSendUnencrypted,
//        aConfirmIsAskedOncePerRecordAndReason; the settle-timeout table and the audits tripwire are the app's, SendGateTimeoutTest)
//        + everyNVIDIAAndTLSCaseHasItsClass and the nras/tls malformed|teemoon vectors (iOS v1.3.0; kit 0.5.10)
//
// near-send-gate-rule (the maintainer 2026-11-06), run from conformance/sendgate.json so both platforms hold the same table:
// outages (Intel PCS, NVIDIA, the TLS probe, GitHub, near.ai) ask or pass, never block; every evidence case blocks; a
// seal-holding soft state never reaches "send without encryption".
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class SendGateRuleTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    @Before internal fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val baselineScope = NearTrustScope(DeployLogBinding.Bound, BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)

    /** The evidence the last session was built from when its change is an unbound/ one, else null: what was asked of the fetcher (UnboundRunningGateTest). */
    internal var lastEvidence: UnboundRunningEvidence? = null

    /** The kit's baseline — a fully verified near.ai record — then the vector's one change. */
    private fun session(change: Map<String, String>): ConfidentialSession = session(change, AttestationRecord.preview)

    /** protects: kit 0.9.14 endedAskRule: in every vector that asks, the checks have ended with a line to say (the app's E2EEAsk.ended says it), and the send would be sealed. */
    @Test fun everySoftVectorHasEndedWithALineToSay() {
        offline()
        val soft = vectors.filter { it.getValue("alert").jsonPrimitive.content == "stillChecking" }
        assertEquals(20, soft.size)
        for (v in soft) { val name = v.getValue("name").jsonPrimitive.content
            val s = sessionWith(v.getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content })
            assertTrue(name, !s.sendPending && s.softButSealed && s.sendPolicy == TrustSendPolicy.CONFIRM && s.e2eeDegradedReason != null) }
    }

    /** ModelCandidatesGateTest's baseline (iOS builds it from SendGateRuleTests.upToDate): the kit's record, [record] in place of the preview. */
    internal fun baselineSession(record: AttestationRecord): ConfidentialSession = session(emptyMap(), record)

    /** The kit's baseline with [change] applied, as the vectors build it; DegradedClaimsTest sweeps the summary of each. */
    internal fun sessionWith(change: Map<String, String>): ConfidentialSession = session(change)

    /** The kit's baseline on a session that writes its last passing record to [store] (VerifyValuesTest). */
    internal fun baselineSessionWithStore(store: LastPassingStore): ConfidentialSession = session(emptyMap(), AttestationRecord.preview, store)

    private fun pair(check: ComposeFileCheck) = ComposeFilePair("c", "f", "s", null, listOf("proxy"), check)

    /** [viaScope] (kit 0.9.10 unboundCases, "states at the gate"): the change's binding and running set on the scope, for a cell the evidence doesn't build. */
    private fun session(change: Map<String, String>, record: AttestationRecord, lastPassing: LastPassingStore? = null, viaScope: Boolean = false): ConfidentialSession {
        val stale = change["refetch"] == "failedStale"
        val now = if (stale) record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1) else record.fetchedAt
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        // 0.9.9: an unbound/ vector's binding and running files go through the session itself (never a scope set here)
        val evidence = if (viaScope) null else UnboundRunningEvidence.of(change)
        lastEvidence = evidence
        val seam = UnboundRunningEvidence.Seam()
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { now }, verifyDcap = seam.verifyDcap), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()),
            lastPassingStore = lastPassing)
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        var dcap = RecordDcapVerification(gateway = upToDate, model = upToDate)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        var scope = baselineScope
        var noReadScope = false   // no node quote: the read trust scope never runs
        for ((key, value) in change.filterKeys { evidence == null || it !in setOf("binding", "running") }) when (key to value) {
            // as DcapVerifier answers a collateral fetch that failed: exercises the classification, not a hand-made verdict
            "dcap" to "unchecked" -> dcap = dcap.copy(model = DcapVerifier.collateralUnavailable(IOException("pcs unreachable")))
            "dcap" to "failed" -> dcap = dcap.copy(model = DcapVerification.Failed("signature invalid"))
            "dcap" to "revoked" -> dcap = dcap.copy(model = DcapVerification.Verified(DcapTcbStatus.REVOKED, "", ""))
            "nras" to "inconclusive" -> s.gpuAttestation = NrasVerification.Inconclusive("NRAS unreachable")
            "nras" to "failed" -> s.gpuAttestation = NrasVerification.Failed("NVIDIA rejected the evidence")
            // kit 0.5.9 (near-gate-nvidia-tls-split): malformed evidence is hard; teemoon's own fault is soft, with the approved line
            "nras" to "malformed" -> s.gpuAttestation = NrasVerification.Failed("GPU evidence payload unparseable")
            "nras" to "teemoon" -> s.gpuAttestation = NrasVerification.Inconclusive(NrasVerification.TEEMOON_FAULT)
            "tls" to "inconclusive" -> s.tlsAttestation = TlsAttestation.Inconclusive("probe unreachable")
            "tls" to "failed" -> s.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch")
            "tls" to "malformed" -> s.tlsAttestation = TlsAttestation.Failed("attestation response missing TLS fields")
            "tls" to "teemoon" -> s.tlsAttestation = TlsAttestation.Inconclusive(NrasVerification.TEEMOON_FAULT)
            "binding" to "unchecked" -> scope = scope.copy(deployLogBinding = DeployLogBinding.Unchecked)
            // kit 0.9.10 unboundCases: a log with no compose-manager quote as a state at the gate, and a record that gives no read scope
            "binding" to "notBound" -> scope = scope.copy(deployLogBinding = DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG))
            "binding" to "none" -> noReadScope = true
            "running" to "verified" -> scope = scope.copy(composeFiles = listOf(pair(ComposeFileCheck.Matches)))
            "binding" to "mismatch" -> scope = scope.copy(deployLogBinding = DeployLogBinding.Mismatch(DeployLogBinding.Check.ACTIONS_HASH))
            "boot" to "mismatch" -> scope = scope.copy(bootLogReplay = BootLogReplay.Mismatch(BootLogReplay.What.RTMR3))
            "boot" to "absent" -> scope = scope.copy(bootLogReplay = BootLogReplay.Absent)
            "running" to "inconclusive" -> scope = scope.copy(composeFiles = listOf(pair(ComposeFileCheck.Inconclusive)))
            "running" to "unpublished" -> scope = scope.copy(composeFiles = listOf(pair(ComposeFileCheck.Unpublished)))
            "running" to "mismatch" -> scope = scope.copy(composeFiles = listOf(pair(ComposeFileCheck.Mismatch("0".repeat(64)))))
            // 1.1.2: the per-log fetch budget spent, the pair cap and an ambiguous chat path are information only
            "running" to "budgetSpent" -> scope = scope.copy(composeFiles = listOf(pair(ComposeFileCheck.Inconclusive)))
            "running" to "notFetched" -> scope = scope.copy(composeFiles = listOf(pair(ComposeFileCheck.NotFetched)))
            "chatPath" to "ambiguous" -> scope = scope.copy(chatPath = ChatPath.Result.Ambiguous("two services serve this host"))
            "refetch" to "failedStale" -> s.attestationFetchFailed = true
            // F1 (iOS's TLA+ model, 2026-11-06): the unpublished launcher every near.ai model carries today, beside any change
            "image" to "failed" -> s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(
                ImageRef("nearaidev/compose-manager-launcher", "a".repeat(64)), ImageProvenance.Unverified(ImageProvenance.Reason.MalformedBundle("signature invalid")))), emptyList())
            "image" to "unpublished" -> s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(
                ImageRef("nearaidev/compose-manager-launcher", "d".repeat(64)), ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404")))), emptyList())
            // kit 0.5.13: the model recipe's hash mismatch (alone, and beside an unpublished image)
            "recipe" to "mismatch" -> s.modelLayerVerification = ModelLayerVerification.HASH_MISMATCH
            // kit 0.6.1 (S37): each through the check itself, on today's glm-5.3-flash quotes (iOS's captured reports)
            "quote" to "debug" -> { val q = LiveGlm53Reports.load().let { it.s(it.model, "intel_quote") }
                dcap = dcap.copy(model = DcapVerification.Failed(QuoteChecks.failure(LiveGlm53Reports.withDebugBit(q))!!)) }
            "reportData" to "mismatch" -> { val r = LiveGlm53Reports.load()
                dcap = dcap.copy(gateway = DcapVerification.Failed(QuoteChecks.failure(r.s(r.gateway, "gateway_attestation", "intel_quote"),
                    LiveGlm53Reports.flipped(r.s(r.gateway, "gateway_attestation", "report_data")))!!)) }
            "modelMrConfig" to "mismatch" -> s.attestation = record.copy(modelComposeManifest = "services: {}")
            // kit 0.6.4 (C3a, iOS release/1.1.1-patch 7814a0fd, a pick of fe3fa623): the listed enclaves (ModelCandidatesTest runs the checks themselves on the live list)
            // An empty or over-cap list is a list that didn't load (AttestationServiceTest runs the fetch).
            "candidates" to "listFailed", "candidates" to "listEmpty", "candidates" to "listOverCap" -> s.attestation = record.copy(modelCandidatesListFailed = true)
            "candidates" to "mismatch", "candidates" to "keyDiffers", "candidates" to "keyProviderDiffers" -> {
                val bad = when (value) { "keyDiffers" -> ModelCandidates.Why.KEY_DIFFERS; "keyProviderDiffers" -> ModelCandidates.Why.KEY_PROVIDER_DIFFERS; else -> ModelCandidates.Why.MR_CONFIG }
                s.attestation = record.copy(modelCandidates = ModelCandidatesTest.listedFor(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Mismatch(bad), ModelCandidates.Result.Clean)))
            }
            // kit 0.6.5 (iOS, 1.1.1 audit A1): a listed enclave's own DCAP verdict, beside an up-to-date one
            "listedDcap" to "failed" -> dcap = dcap.copy(listed = listOf(upToDate, DcapVerification.Failed("signature invalid")))
            "listedDcap" to "unchecked" -> dcap = dcap.copy(listed = listOf(upToDate, DcapVerification.Unchecked("collateral: pcs unreachable")))
            // kit 0.7.0 (1.1.2): a TCB outside the SDK's allow-list fails the quote; the failing one is the second of three
            "listedDcap" to "tcbRelaunchAdvised" -> dcap = dcap.copy(listed = listOf(upToDate, DcapVerification.Verified(DcapTcbStatus.OTHER, "", ""), upToDate))
            // The read enclave's own instance, listed (slot 2): each listed check failing on it (iOS)
            "listedDcap" to "failedOnReadInstance" -> { s.attestation = readListedSecond(record, listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean))
                dcap = dcap.copy(listed = listOf(upToDate, DcapVerification.Failed("signature invalid"))) }
            "listedNras" to "failedOnReadInstance", "listedNras" to "inconclusiveOnReadInstance" -> { s.attestation = readListedSecond(record, listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean))
                val nvidia = if (value.startsWith("failed")) NrasVerification.Failed("NVIDIA rejected the evidence") else NrasVerification.Inconclusive("NRAS unreachable")
                s.gpuAttestation = NrasVerification.worst(listOf(NrasVerification.Verified, NrasVerification.listed(NrasVerification.Verified, false), NrasVerification.listed(nvidia, true))) }
            "listedEntry" to "quoteInvalidOnReadInstance", "listedEntry" to "keyNotInQuoteOnReadInstance", "listedEntry" to "nonceOnReadInstance", "listedEntry" to "quotePolicyOnReadInstance",
            "listedEntry" to "mrConfigOnReadInstance", "listedEntry" to "keyDiffersOnReadInstance", "listedEntry" to "keyProviderDiffersOnReadInstance" -> {
                val why = when (value.removeSuffix("OnReadInstance")) { "quoteInvalid" -> ModelCandidates.Why.QUOTE_INVALID; "keyNotInQuote" -> ModelCandidates.Why.KEY_NOT_IN_QUOTE
                    "nonce" -> ModelCandidates.Why.NONCE; "quotePolicy" -> ModelCandidates.Why.QUOTE_POLICY; "mrConfig" -> ModelCandidates.Why.MR_CONFIG
                    "keyDiffers" -> ModelCandidates.Why.KEY_DIFFERS; else -> ModelCandidates.Why.KEY_PROVIDER_DIFFERS }
                s.attestation = readListedSecond(record, listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Mismatch(why)))
            }
            "listedDcap" to "secondOfThreeFailed" -> {
                s.attestation = record.copy(modelCandidates = ModelCandidatesTest.listedFor(List(3) { ModelCandidates.Result.Clean }))
                dcap = dcap.copy(listed = listOf(upToDate, DcapVerification.Failed("signature invalid"), upToDate))
            }
            "listedNras" to "failed" -> s.gpuAttestation = NrasVerification.ListedFailed("NVIDIA rejected the evidence")
            "listedNras" to "inconclusive" -> s.gpuAttestation = NrasVerification.ListedInconclusive("NRAS unreachable")
            "listedNras" to "absent" -> s.gpuAttestation = NrasVerification.ListedInconclusive(NrasVerification.EVIDENCE_ABSENT)
            // Each per-entry check itself runs on the live list in ModelCandidatesTest; here the gate reads its result.
            "listedEntry" to "debugTd", "listedEntry" to "advertisedReportData", "listedEntry" to "mrConfig", "listedEntry" to "nonce", "listedEntry" to "keyNotInQuote" -> {
                val bad = when (value) { "debugTd", "advertisedReportData" -> ModelCandidates.Why.QUOTE_POLICY; "mrConfig" -> ModelCandidates.Why.MR_CONFIG
                    "nonce" -> ModelCandidates.Why.NONCE; else -> ModelCandidates.Why.KEY_NOT_IN_QUOTE }
                s.attestation = record.copy(modelCandidates = ModelCandidatesTest.listedFor(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Mismatch(bad), ModelCandidates.Result.Clean)))
            }
            // The same instance listed twice: it counts once, and a failing copy fails it.
            "listedDuplicate" to "secondCopyFails", "listedDuplicate" to "bothPass" ->
                // The read enclave is i1: the duplicated i0 is another enclave (on the read one it reads its own line)
                s.attestation = record.copy(modelCandidates = duplicated(if (value == "secondCopyFails") ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE) else ModelCandidates.Result.Clean),
                    gpuNodeReport = readReport("i1"))
            // kit 0.6.6 (iOS, 1.1.1 audit A4): a listed enclave's trust scope, beside a clean one. The list is the live one with its second
            // entry edited to the vector's outcome, and the session builds the scopes itself (1.1.1 audit: no listed-scopes override in the gate).
            // 1.1.2 (iOS): the read enclave's own instance, listed, with no boot log: the read enclave's line, never "another enclave".
            // The read enclave's own instance, listed (slot 2): any line about it is the read enclave's, never "another enclave" (iOS).
            "listedScope" to "bootAbsentOnReadInstance", "listedScope" to "bindingMismatchOnReadInstance", "listedScope" to "bootMismatchOnReadInstance" -> {
                val entry = when (value) { "bindingMismatchOnReadInstance" -> ListedNearScopeTest.Companion.Entry.BINDING_MISMATCH
                    "bootMismatchOnReadInstance" -> ListedNearScopeTest.Companion.Entry.BOOT_MISMATCH; else -> ListedNearScopeTest.Companion.Entry.BOOT_ABSENT }
                val (l, d) = ListedNearScopeTest.liveList(listOf(ListedNearScopeTest.Companion.Entry.CLEAN, entry), dcap)
                s.attestation = record.copy(modelCandidates = labelled(l), gpuNodeReport = readReport("i1")); dcap = d
            }
            "listedScope" to "runningMismatchOnReadInstance" -> {
                val (l, d, fetched) = KeyCustodyListedUnfinishedRowsTest().listedWithARunningMismatch(dcap)
                s.attestation = record.copy(modelCandidates = labelled(l), gpuNodeReport = readReport("i1")); dcap = d; s.composeFileFetches = fetched
            }
            // The SDK seals only to a listed entry that passed: the read enclave must be one of the listed instances (iOS).
            // An entry with no instance_id parses to "": a read report naming "" or blanks is never that entry (iOS)
            "readInstance" to "emptyBesideEmptyListed", "readInstance" to "blankBesideBlankListed" -> {
                val id = if (value.startsWith("empty")) "" else " "
                s.attestation = record.copy(modelCandidates = ModelCandidates.Listed(listOf(id to "c0", iid("i1") to "c1", iid("i2") to "c2").map { (i, c) ->
                    ModelCandidates.Enclave(i, c, "a", null, null, ModelCandidates.Result.Clean) }), gpuNodeReport = readReport(id))
            }
            "readInstance" to "listed", "readInstance" to "unlisted", "readInstance" to "unnamed" -> s.attestation = record.copy(
                modelCandidates = ModelCandidatesTest.listedFor(List(3) { ModelCandidates.Result.Clean }),
                gpuNodeReport = readReport(when (value) { "listed" -> "i1"; "unlisted" -> "i9"; else -> null }))
            // The read report's unsigned info.instance_id names another instance than its boot log replays to (iOS).
            "readInstance" to "claimsAnotherID" -> s.attestation = record.copy(modelCandidates = ModelCandidatesTest.listedFor(List(3) { ModelCandidates.Result.Clean }),
                gpuNodeReport = readReport("i0", claimed = iid("i9")))
            // The direct GPU-node leg gave no report (fetchGPUData null) beside a loaded list: no read trust scope either (kit 0.9.5, iOS).
            //  (kit 0.9.9): the same leg kept with its failure kind (AttestationService.fetch's gpuNodeFailure); the gate reads none of it.
            "readInstance" to "unreached", "readInstance" to "unreachedRejected", "readInstance" to "unreachedMisrouted" -> {
                s.attestation = record.copy(modelCandidates = ModelCandidatesTest.listedFor(List(3) { ModelCandidates.Result.Clean }),
                    gpuNodeReport = null, gpuIntelQuote = null, gpuNodeFailure = when (value) {
                        "unreachedRejected" -> GpuLegFailure.Rejected(403); "unreachedMisrouted" -> GpuLegFailure.Misrouted; else -> GpuLegFailure.Unreachable })
                noReadScope = true
            }
            // A read report with no node quote (no replayed id, no read trust scope) beside its listed copy (by the unsigned field) with no boot log (audit via android).
            "readInstance" to "noQuoteBesideListedBootAbsent" -> {
                val (l, d) = ListedNearScopeTest.liveList(listOf(ListedNearScopeTest.Companion.Entry.CLEAN, ListedNearScopeTest.Companion.Entry.BOOT_ABSENT), dcap)
                s.attestation = record.copy(modelCandidates = labelled(l), gpuNodeReport = readReport("i1", quote = false), gpuIntelQuote = null); dcap = d
                noReadScope = true
            }
            // Ids through ModelCandidates.enclaves on the live list's real quotes and boot logs (the 2026-11-19 capture).
            "liveList" to "entryClaimsAnotherID", "liveList" to "entryClaimsTheReadID", "liveList" to "readFromBootLog" -> {
                val c = LiveCandidates.load()
                fun claiming(entry: JsonObject, id: String) = JsonObject(entry + ("info" to JsonObject(entry.getValue("info").jsonObject + ("instance_id" to JsonPrimitive(id)))))
                val elsewhere = iid("i9")   // an id no listed boot log carries
                val list = c.list.toMutableList()
                when (value) { "entryClaimsAnotherID" -> list[2] = claiming(list[2], "0".repeat(40)); "entryClaimsTheReadID" -> list[1] = claiming(list[1], elsewhere) }
                val listed = ModelCandidates.enclaves(JsonObject(mapOf("model_attestations" to kotlinx.serialization.json.JsonArray(list))).toString().toByteArray(), c.nonce, c.key)!!
                s.attestation = record.copy(modelCandidates = listed, gpuNodeReport = dstackReport(if (value == "entryClaimsTheReadID") elsewhere else listed.enclaves.first().instanceID))
            }
            // The read enclave's own listed entry fails its boot-log check: the read enclave's line.
            "candidates" to "bootLogOnReadInstance" -> s.attestation = record.copy(
                modelCandidates = ModelCandidatesTest.listedFor(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG), ModelCandidates.Result.Clean)),
                gpuNodeReport = readReport("i1"))
            "listedScope" to "runningMismatch" -> {
                val (l, d, fetched) = KeyCustodyListedUnfinishedRowsTest().listedWithARunningMismatch(dcap)
                s.attestation = record.copy(modelCandidates = l); dcap = d; s.composeFileFetches = fetched
            }
            "listedScope" to "bindingMismatch", "listedScope" to "bootMismatch", "listedScope" to "bindingUnchecked", "listedScope" to "bootAbsent", "listedScope" to "bindingNotBound" -> {
                val bad = when (value) {
                    "bindingMismatch" -> ListedNearScopeTest.Companion.Entry.BINDING_MISMATCH
                    "bootMismatch" -> ListedNearScopeTest.Companion.Entry.BOOT_MISMATCH
                    "bindingUnchecked" -> ListedNearScopeTest.Companion.Entry.BINDING_UNCHECKED
                    "bindingNotBound" -> ListedNearScopeTest.Companion.Entry.NO_MANAGER_QUOTE
                    else -> ListedNearScopeTest.Companion.Entry.BOOT_ABSENT
                }
                val (l, d) = ListedNearScopeTest.liveList(listOf(ListedNearScopeTest.Companion.Entry.CLEAN, bad), dcap)
                s.attestation = record.copy(modelCandidates = l); dcap = d
            }
            // kit 0.9.2 (iOS, the 1.2.0 gateway pin): the gateway's TLS key and boot log. A fingerprint the bound preview quote
            // doesn't commit to, a leg that left it out, and a boot log that doesn't replay: evidence, block
            "gwTls" to "mismatch" -> s.attestation = record.copy(gatewayTLS = GatewayTLSEvidence(fingerprint = "ab".repeat(32), peerSPKI = "ab".repeat(32)))
            "gwTls" to "absent" -> s.attestation = record.copy(gatewayTLS = GatewayTLSEvidence(fingerprint = null, peerSPKI = "ab".repeat(32)))
            // kit 0.9.2 outage/gateway-no-evidence (rule 7, iOS): the gateway leg never answered, so there is no gateway evidence at all
            "gwTls" to "none" -> s.attestation = record.copy(gatewayTLS = null)
            "gwBoot" to "mismatch" -> s.attestation = record.copy(gatewayBootLog = BootLogReplay.Mismatch(BootLogReplay.What.RTMR3))
            // kit 0.6.3 (1.1.1, iOS release/1.1.1-patch e2f62bcc, a pick of 05a4d9a0): the model key kept, the model quote gone — what a report with a key and no readable quote parses to
            "modelQuote" to "absent" -> s.attestation = keyWithNoQuote()
            "nras" to "absent" -> { val r = record.copy(modelIntelQuote = "aa", nvidiaPayload = null); s.attestation = r; s.verifyGpu(r) }
            // kit 0.6.0 (S30): the provenance lookup ended without an answer (T2b, GitHub or Docker Hub unreachable)
            "image" to "inconclusive" -> { s.imageProvenance = null; s.provenanceUnchecked = true }
            "audit" to "leaks" -> Unit   // nothing in the gate reads the audits index (SendGateTimeoutTest's tripwire)
            // kit 0.5.8: Intel answers every request but one, which gets the status — through the real DCAP verifier
            else -> if (key == "pcs") dcap = dcap.copy(model = intelAnswering(value.substringBefore(':'), value.substringAfter(':').toInt()))
                else if (key == "nearFetch") Unit   // after the loop: it marks whichever record the other changes left (iOS)
                else if (key == "modelKey" || key == "modelName") Unit   // 0.9.3: after the loop, keyAbsent (iOS SendGateRuleTests: ("modelKey","absent"), ("modelName","absent"))
                else throw AssertionError("unknown change $key=$value")
        }
        // The baseline's read enclave is one near.ai lists (the first), unless the vector is about that (iOS).
        s.attestation?.let { a -> if ("readInstance" !in change && a.gpuNodeReport == null) a.modelCandidates?.enclaves?.firstOrNull()?.let { s.attestation = a.copy(gpuNodeReport = dstackReport(it.instanceID)) } }
        change["nearFetch"]?.let { applyNearFetch(it, s) }
        // 0.9.3: no key from the model leg (none served, or a report that didn't name the model): what fetch() builds (iOS SendGateRuleTests.keyAbsent)
        if (change["modelKey"] == "absent" || change["modelName"] == "absent") s.attestation = keyAbsent(s.attestation ?: AttestationRecord.preview)
        if (evidence != null) {
            evidence.run(s, seam, evidence.on(s.attestation ?: record), dcap)
            return s
        }
        s.dcapVerification = dcap
        s.nearScopeOverride = if (noReadScope) null else scope
        return s
    }

    /**
     * (kit 0.9.9 leaves these two to the platforms; handoff/108-android.md "Checks on your side"): a LISTED enclave whose action log
     * no hardware confirms (no compose-manager quote) runs a file that doesn't hash to that log's pin. [onReadInstance]: that entry is the read
     * enclave's own listed copy (slot 2), else another enclave (the read one is slot 1). As listedScope/runningMismatch: the session builds the
     * listed scopes itself (NearTrustScope.from() through ModelCandidates.trustScopes) from the entries and what the (c) fetch wrote.
     */
    internal fun listedUnboundRunningMismatch(onReadInstance: Boolean, read: NearTrustScope? = null): ConfidentialSession {
        val s = session(emptyMap())
        read?.let { s.nearScopeOverride = it }
        val (l, d, fetched) = KeyCustodyListedUnfinishedRowsTest().listedWithARunningMismatch(s.dcapVerification!!, unboundSecond = true)
        s.attestation = s.attestation!!.copy(modelCandidates = labelled(l), gpuNodeReport = readReport(if (onReadInstance) "i1" else "i0"))
        s.dcapVerification = d; s.composeFileFetches = fetched
        return s
    }

    /**
     * `leg:status:keyed|keyless` (kit 0.8.0; iOS SendGateRuleTests.applyNearFetch (iOS v1.3.0)): what AttestationService.fetch leaves when
     * near.ai answers `status` on `leg` — report (the gateway's own report), list (the enclave list), gateway (both), all (no leg gave
     * evidence, so no record: AttestationKeyRejected or a plain failure). NearKeyRejectedTest runs the fetch itself on each.
     */
    private fun applyNearFetch(value: String, s: ConfidentialSession) {
        val parts = value.split(':')
        val status = parts.getOrNull(1)?.toIntOrNull()
        if (parts.size != 3 || status == null || parts[2] !in setOf("keyed", "keyless")) throw AssertionError("bad nearFetch $value")
        val rejected = AttestationFetchFailure.of(status, keyed = parts[2] == "keyed") == AttestationFetchFailure.KEY_REJECTED
        when (parts[0]) {
            "all" -> { s.attestation = null; s.attestationFetchFailed = true; s.attestationKeyRejected = rejected }
            "report", "list", "gateway" -> {
                var record = s.attestation ?: AttestationRecord.preview
                if (parts[0] != "report") record = record.copy(modelCandidates = null, modelCandidatesListFailed = true)
                s.attestation = record.copy(keyRejected = record.keyRejected || rejected)
            }
            else -> throw AssertionError("unknown nearFetch leg $value")
        }
    }

    /** The record as fetch() leaves it when the model leg gave no key: no key, no model quote, no list asked (iOS keyAbsent). */
    private fun keyAbsent(r: AttestationRecord) = r.copy(modelOSImageHash = null, modelEd25519PubKey = null, modelQuoteVerification = null, modelIntelQuote = null,
        modelCandidates = null, modelCandidatesListFailed = false)

    /** Instance i0 listed twice, then i1: the second copy's result is [second] (iOS SendGateRuleTests.duplicated). */
    private fun duplicated(second: ModelCandidates.Result) = ModelCandidates.Listed(listOf(iid("i0") to ModelCandidates.Result.Clean, iid("i0") to second, iid("i1") to ModelCandidates.Result.Clean).map { (id, r) ->
        ModelCandidates.Enclave(id, "c", "a", null, null, r) })

    /** A live list whose entries are named by harness labels i0, i1, ... (their boot logs replay to dstack's own ids, which a hand-edited entry loses). */
    private fun labelled(l: ModelCandidates.Listed) = l.copy(enclaves = l.enclaves.mapIndexed { i, e -> e.copy(instanceID = iid("i$i")) })

    /** [record] listing [results] with its read enclave the second listed (i1). */
    private fun readListedSecond(record: AttestationRecord, results: List<ModelCandidates.Result>) =
        record.copy(modelCandidates = ModelCandidatesTest.listedFor(results), gpuNodeReport = readReport("i1"))

    /** A harness label as the id dstack's boot log carries (hex of its bytes); a blank label stays blank (no instance-id event is blank). iOS iid. */
    internal fun iid(label: String): String = if (label.isBlank()) label else label.toByteArray().joinToString("") { "%02x".format(it) }

    /**
     * The read record's GPU-node report as dstack serves it (iOS readReport, 07303728): an RTMR3 `instance-id` event for [id] and `system-ready` after it (hex; none when null, blank or
     * not hex) in `info.tcb_info.event_log`, the node quote (`intel_quote`) whose RTMR3 the log replays to unless [replays] is false (none when [quote] is
     * false), and the unsigned `info.instance_id` ([claimed], by default [id] itself).
     */
    internal fun dstackReport(id: String?, claimed: String? = id, replays: Boolean = true, quote: Boolean = true): JsonObject {
        fun sha384(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-384").digest(b)
        val rows = mutableListOf<kotlinx.serialization.json.JsonElement>(); val digests = mutableListOf<ByteArray>()
        val payload = id?.takeIf { it.isNotBlank() }?.let { it.removePrefix("0x").hexToBytesOrNull() }?.takeIf { it.isNotEmpty() }
        if (payload != null) {
            val type = 134_217_729L
            for ((name, value) in listOf("instance-id" to payload, "system-ready" to ByteArray(0))) {
                val digest = Rtmr3Replay.digest(Rtmr3Replay.Entry(3, type, ByteArray(0), name, value))
                digests += digest
                rows += JsonObject(mapOf("imr" to JsonPrimitive(3), "event_type" to JsonPrimitive(type), "digest" to JsonPrimitive(digest.toHex()),
                    "event" to JsonPrimitive(name), "event_payload" to JsonPrimitive(value.toHex())))
            }
        }
        val rtmr3 = if (replays) digests.fold(ByteArray(48)) { acc, d -> sha384(acc + d) } else ByteArray(48) { 0xEE.toByte() }
        // a minimal parseable TDX v4 quote: header (version 4, ECDSA, TDX), a 584-byte body carrying the RTMR3, and a 128-byte signature block
        val body = ByteArray(48 + 584 + 4 + 128).also {
            it[0] = 4; it[2] = 2; it[4] = 0x81.toByte(); rtmr3.copyInto(it, 48 + 472); it[48 + 584] = 128.toByte()
        }
        val info = buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("tcb_info", JsonObject(mapOf("event_log" to kotlinx.serialization.json.JsonArray(rows))))
            claimed?.let { put("instance_id", JsonPrimitive(it)) }
        }
        return JsonObject(buildMap { put("info", JsonObject(info)); if (quote) put("intel_quote", JsonPrimitive(body.toHex())) })
    }

    /** [dstackReport] for a harness label (iOS readReport(iid(label))); a null label names none. */
    internal fun readReport(label: String?, claimed: String? = null, replays: Boolean = true, quote: Boolean = true): JsonObject =
        dstackReport(label?.let(::iid), claimed ?: label?.let(::iid), replays, quote)

    /** The preview record with its model key kept and no model quote (iOS SendGateRuleTests.keyWithNoQuote). */
    private fun keyWithNoQuote() = AttestationRecord.preview.copy(modelQuoteVerification = null, modelIntelQuote = null)

    /**
     * 1.1.2 (iOS, AppStateTests; audit on Android 3919): the READ enclave's own boot log absent blocks, like a listed one's (one rule, the
     * SDK's), with the read enclave's own line. The record lists no copy of the read instance, so nothing but the read scope can say it. Before:
     * `severity` rated Absent SOFT, `nearScopeBroken` read only HARD and only listed scopes' absent evidence degraded, so the send was ALLOWED
     * with no reason. The unreadable-report fallback (not bound, no boot log) blocks too.
     */
    @Test fun aReadEnclaveWithNoBootLogBlocksWithItsOwnReason() {
        val s = session(mapOf("boot" to "absent"))
        assertEquals("precondition: no listed copy of the read instance", null, s.attestation?.modelCandidates)
        assertTrue(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        // missing is not a mismatch (iOS AppStateTests): its own line, never the boot-log mismatch line
        assertEquals(TrustScopeText.BOOT_RECORD_MISSING_BANNER, s.e2eeDegradedReason)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        // the hero the expert view opens on reads broken, not advisory
        assertEquals(TrustVerdict.make(TrustVerdict.Input(attestationState = s.attestationState, requiresConfirmation = s.requiresE2EEConfirmation,
            degradeIsHardFailure = s.degradeIsHardFailure, modelName = "glm")).chipMode, TrustChipMode.HARD_BLOCK)
        // iOS's `notBound` + `absent` fallback for a report teemoon couldn't read
        val unread = session(emptyMap())
        unread.nearScopeOverride = NearTrustScope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), BootLogReplay.Absent, null, emptyList(), LauncherIndex.NotChecked)
        assertEquals(TrustSendPolicy.BLOCK, unread.sendPolicy)
        assertEquals(TrustScopeText.BOOT_RECORD_MISSING_BANNER, unread.e2eeDegradedReason)
        // not bound and unpublished alone still never block
        val ok = session(emptyMap())
        ok.nearScopeOverride = NearTrustScope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), BootLogReplay.Matches, null,
            listOf(), LauncherIndex.NotChecked, composeFiles = listOf(ComposeFilePair("c", "f", "s", null, listOf("proxy"), ComposeFileCheck.Unpublished)))
        assertEquals(TrustSendPolicy.ALLOW, ok.sendPolicy)
    }

    /** Audit v1.1.0-6c5f7a2 LOW: a key no quote proves blocks, and is never the "still checking" ask with send anyway. */
    @Test fun aModelKeyWithNoQuoteBlocks() {
        val s = session(mapOf("modelQuote" to "absent"))
        assertEquals(32, s.attestation?.modelEd25519PubKey?.size)
        assertTrue(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals("the encryption key isn't bound to verified hardware.", s.e2eeDegradedReason)
    }

    /** 1.1.1 audit A2/A1 (iOS aForgedListedEnclaveBlocks): a listed enclave whose quote is signed by a key it carries itself blocks the send, through the gate. */
    @Test fun aForgedListedEnclaveBlocks() {
        val f = ForgedSibling.load()
        val s = session(emptyMap())
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        s.attestation = s.attestation!!.copy(modelCandidates = ModelCandidates.enclaves(f.listBody, f.nonce, f.sealedKey))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertTrue(s.degradeIsHardFailure)
    }

    /** 1.1.1 audit A1 (iOS): a listed enclave's DCAP verdict gates like the model leg's: failure blocks, couldn't-check asks. */
    @Test fun aListedEnclavesDcapGatesLikeTheModelLegs() {
        val failed = session(mapOf("listedDcap" to "failed"))
        assertEquals(TrustSendPolicy.BLOCK, failed.sendPolicy)
        assertTrue(failed.degradeIsHardFailure)
        val unchecked = session(mapOf("listedDcap" to "unchecked"))
        assertEquals(session(mapOf("dcap" to "unchecked")).sendPolicy, unchecked.sendPolicy)
        assertTrue(!unchecked.degradeIsHardFailure)
    }

    /**
     * The 1.1.1 audit's case (b): the FIRST enclave's quote forged (report_data = the record's own model key, re-signed by
     * a key the forger holds, Intel's chain copied) while Intel is unreachable (DCAP Unchecked: the soft outage that asks
     * "still checking" and lets a tap seal). It must block with no ask: the local verifier sees the attestation key is not
     * the one the PCK-signed QE report binds, so the key is not bound to verified hardware.
     */
    @Test fun aForgedFirstEnclaveWithIntelUnreachableBlocksWithNoAsk() {
        val record = AttestationRecord.preview
        val genuine = LiveCandidates.load().list[0].getValue("intel_quote").jsonPrimitive.content.removePrefix("0x").hexToBytes()
        val forged = ForgedQuote.forge(genuine, record.modelEd25519PubKey!!, ByteArray(32))
        val s = baselineSession(record.copy(modelQuoteVerification = TdxQuoteVerifier.verify(forged),
            modelIntelQuote = forged.joinToString("") { "%02x".format(it) }))
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = DcapVerification.Unchecked("collateral: pcs unreachable"))
        assertEquals("precondition: the forged quote carries the record's key", true, s.attestation?.e2eeKeyInModelReportData)
        assertTrue(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals("blocked", alert(s))
    }

    /** C1: a gateway whose quote doesn't cover its TLS key, or that left the key out when asked, blocks. */
    @Test fun aGatewayCertificateItsQuoteDoesNotCoverBlocks() {
        for (change in listOf(mapOf("gwTls" to "mismatch"), mapOf("gwTls" to "absent"))) {
            val s = session(change)
            assertEquals("$change", AttestationState.DEGRADED, s.attestationState)
            assertTrue("$change", s.degradeIsHardFailure)
            assertEquals("$change", TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals("$change", GatewayTLSBinding.REASON_LINE, s.e2eeDegradedReason)
        }
    }

    /** Rule 7 (1.2.0): no gateway evidence asks once per record, softly, with its own sheet; never a silent unpinned send. */
    @Test fun noGatewayEvidenceAsksBeforeASealedSend() {
        val s = session(mapOf("gwTls" to "none"))
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertTrue(!s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy)
        assertEquals(GatewayNoEvidence.REASON_LINE, s.e2eeDegradedReason)
        val ask = s.gatewayUncheckedAsk
        assertEquals(GatewayNoEvidence.TITLE, ask?.title)
        assertEquals(GatewayNoEvidence.MESSAGE, ask?.message)
        s.rememberConfirmation(pending = false)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicyAfterConfirmations)
    }

    /** A gateway leg that answered with no readable quote is no evidence too: the same ask, never a silent send. */
    @Test fun aGatewayLegWithNoQuoteAsksAsNoEvidence() {
        val s = session(emptyMap())
        s.attestation = s.attestation!!.copy(quoteVerification = null)
        assertEquals(null, s.attestation!!.gatewayTLSBinding)
        assertTrue(s.gatewayUnchecked)
        assertNotEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    /**
     * Audit LOW (iOS audit, relayed by release 2026-12-09): the pin comes only from a gateway quote whose on-device verification passed.
     * The binding read report_data without asking whether the quote verified: an unverified quote gave a pin. It gives none now, so rule 7 asks.
     */
    @Test fun anUnverifiedGatewayQuoteGivesNoPin() {
        val s = session(emptyMap())
        val qv = s.attestation!!.quoteVerification!!
        s.attestation = s.attestation!!.copy(quoteVerification = TdxVerificationResult(qv.measurements, signatureValid = false, certChainValid = qv.certChainValid, certChainError = "bad signature"))
        assertEquals(null, s.attestation!!.gatewayTLSBinding)
        assertEquals(null, TeeContext("https://x", "m", "k", s.attestation!!, null, null).pinnedFingerprint)
        assertTrue(s.gatewayUnchecked)
        assertNotEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    /** A hard break outranks the ask: evidence against the gateway blocks and never offers "send anyway". */
    @Test fun aHardBreakNeverShowsTheNoEvidenceAsk() {
        val s = session(mapOf("gwTls" to "mismatch"))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(null, s.gatewayUncheckedAsk)
    }

    /** The baseline record's gateway is bound: no ask, and the chat is pinned. */
    @Test fun theBaselineGatewayIsBound() {
        val s = session(emptyMap())
        assertEquals(GatewayTLSBinding.Bound, s.attestation?.gatewayTLSBinding)
        assertTrue(!s.gatewayUnchecked)
        assertEquals(null, s.gatewayUncheckedAsk)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    /** C2: the gateway's boot log against its own quote, as the model node's. */
    @Test fun aGatewayBootLogMismatchBlocks() {
        val s = session(mapOf("gwBoot" to "mismatch"))
        assertTrue(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(GatewayBootLog.REASON_LINE, s.e2eeDegradedReason)
    }

    /** The kit's endpoints, as the URLs the snapshot answers name them. */
    private fun endpointOf(url: String) = when {
        "/tcb?" in url -> "tcb"; "/pckcrl" in url -> "pckcrl"; "/qe/identity" in url -> "qeIdentity"; "RootCA" in url || "rootcacrl" in url -> "rootCrl"; else -> "?"
    }

    /** The quote's DCAP verdict when Intel answers [endpoint] with [status] (-1: no response) and everything else from the kit's snapshot. */
    private fun intelAnswering(endpoint: String, status: Int): DcapVerification {
        val snapshot = KitFixtures.StubHttp()
        val http = CollateralHttpClient { url ->
            if (endpointOf(url) == endpoint) { val u = java.net.URI(url); throw CollateralHttpException(status, u.host, u.path) }
            snapshot.get(url)
        }
        val verifier = DcapVerifier(IntelPcsCollateralProvider(http = http), engine = { _, _, _ -> error("the collateral is incomplete; dcap-qvl is never reached") })
        return kotlinx.coroutines.runBlocking { verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs) }
    }

    /** kit 0.5.8's pcsStatus table: every endpoint × status, through the real verifier (iOS everyIntelStatusHasItsClass). */
    @Test fun everyIntelStatusHasItsClass() {
        val rows = kit.getValue("pcsStatus").jsonArray.map { it.jsonObject }
        assertEquals(52, rows.size)
        for (r in rows) {
            val endpoint = r.getValue("endpoint").jsonPrimitive.content; val status = r.getValue("status").jsonPrimitive.content.toInt()
            val got = intelAnswering(endpoint, status)
            val cls = when { got.isUnchecked -> "unchecked"; got.isHardFailure -> "hard"; else -> "verified" }
            assertEquals("$endpoint $status", r.getValue("class").jsonPrimitive.content, cls)
        }
    }

    // MARK: kit 0.9.11 unboundCases ( rounds 3 and 4)

    private fun JsonObject.cell(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A session the test drives through adopt(), the refresh itself: its DCAP answer and its recipe fetch are the stage's. */
    private inner class Refreshed(val record: AttestationRecord = AttestationRecord.preview, val store: KnownMismatchStore = InMemoryKnownMismatchStore()) {
        val home = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        /** The active provider and model: [home], until a row or a test switches away (kit 0.9.13 `beside: switchedAwayAndBack`). */
        var provider = home
        val seam = UnboundRunningEvidence.Seam()
        /** The recipe's fetch for the adopt that follows; null: this record's recipe is not asked for. */
        var layer: (suspend () -> ModelLayerFetch)? = null
        /** The models once sent to sealed (kit 0.9.11 `beside: tierDowngraded` arms this record's). */
        val sealed = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        val session = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }, verifyDcap = seam.verifyDcap,
                fetchModelLayerManifest = { _, _, _ -> layer?.invoke() ?: ModelLayerFetch.FetchFailed },
                verifyManifests = { ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList()) },
                knownMismatches = store),
            sealedModels = sealed)
        private var adopted = 0

        /** adopt(): what a fetched record goes through, the first time and on every refresh. [e]'s report is the read enclave's, its fetcher GitHub's. */
        fun adopt(e: UnboundRunningEvidence, recipe: AttestationRecord.() -> AttestationRecord = { this }) {
            ProvenanceService.default = e.service
            seam.answer = RecordDcapVerification(gateway = upToDate, model = upToDate, gpu = upToDate, manager = e.manager)
            // a new record each time: its own fetch time, the same provider and model
            session.adopt(e.on(record.copy(fetchedAt = record.fetchedAt.plusSeconds(adopted.toLong())).let { if (layer == null) it.copy(modelComposeCommit = null) else it.recipe() }), provider)
            adopted += 1
            session.lastRequestUsedE2EE = true; session.gpuAttestation = NrasVerification.Verified; session.tlsAttestation = TlsAttestation.Verified
        }

        /**
         * The app was quit and reopened (kit 0.9.13 `beside: noRecord`: "as after a relaunch"). A new session for the same provider and model: nothing of the one before it
         * is in memory, and what it found is in [store] (the app's is a file, KnownMismatchStoreTest). Before round 4 the known mismatch was
         * in memory only, so this session started knowing nothing.
         */
        fun relaunched(): Refreshed = Refreshed(record, store)
    }

    private val notBoundAlone = mapOf("binding" to "notBound")
    private val recipeMismatch: suspend () -> ModelLayerFetch = { ModelLayerFetch.HashMismatch("a".repeat(64), "b".repeat(64)) }
    /** Kit 0.9.11 `tooLarge`: the recipe file is over 512 KB and was not read. */
    private fun recipeTooLarge(): ModelLayerFetch = ModelLayerFetch.TooLarge

    /**
     * A `known` + `after` row (F1, fail closed across a refresh), through the refresh itself: the first record is adopted and its comparison
     * finds the mismatch (a running file, fetched, under a log with no compose-manager quote or under the bound live log, as `foundUnder`
     * says; or the recipe, fetched), then a NEW record is adopted and its own comparison answers as `after` says. [sameRecipe]: the refreshed
     * record names the same recipe file, or another commit's. Kit 0.9.11: `foundUnder` is the binding of the log that found the file (default
     * the row's binding; notBound when that is in flight or there is none); `after: notNamed | notNamedPastCap | notFetched | tooLarge`;
     * `beside: listFailed | tierDowngraded`. Kit 0.9.13 (iOS's round 5): `beside: logAbsent | switchedAwayAndBack | noRecord |
     * tierDowngradedNeverSealed`; the `relaunched` cell is gone from the kit (each platform's own relaunch test pins it: KnownMismatchSessionTest).
     */
    private fun refreshed(row: JsonObject, sameRecipe: Boolean): ConfidentialSession {
        val known = row.cell("known")!!; val after = row.cell("after")!!; val binding = row.cell("binding")!!
        val beside = row.cell("beside")
        var r = Refreshed()
        val never = kotlinx.coroutines.CompletableDeferred<Unit>()
        val otherFile = mapOf("binding" to "notBound", "running" to "verified")
        if (known == "running") {
            val foundUnder = row.cell("foundUnder") ?: if (binding == "bound") "bound" else "notBound"
            r.adopt(UnboundRunningEvidence.build(mapOf("binding" to foundUnder, "running" to "mismatch")))
            assertTrue("${row.cell("name")}: precondition, the first record's running file mismatches", r.session.nearScope!!.runningMismatch && r.session.sendPolicy == TrustSendPolicy.BLOCK)
            assertEquals("${row.cell("name")}: precondition, the log that found it", foundUnder == "bound", r.session.nearScope!!.deployLogBinding == DeployLogBinding.Bound)
            if (beside == "noRecord") {
                // the app is reopened and near.ai has not answered (or the fetch failed): no record at all, and the finding is in the store
                check(binding == "none" && after == "pending") { "a noRecord row this builder doesn't make: $row" }
                return r.relaunched().session.also { assertEquals("${row.cell("name")}: precondition, no record", null, it.attestation) }
            }
            if (beside == "switchedAwayAndBack") {
                // another model is picked, then this one again: each switch clears as refreshAttestation does on a context change
                r.provider = r.home.copy(model = "another-model"); r.session.clearDerivedState(resetCounts = true)
                assertEquals("${row.cell("name")}: precondition, the other model knows nothing", false, r.session.knownMismatchStands)
                r.provider = r.home; r.session.clearDerivedState(resetCounts = true)
            }
            if (beside == "logAbsent") {
                // the refreshed record: the read log is bound and names another file, read and matching; near.ai lists two enclaves, the
                // first with a bound log whose files match, the second serving no compose-manager attestation, so no action log at all.
                // A state at the gate for the read scope (the live log's own bytes are not in this repo); the listed scopes are the session's.
                check(binding == "bound" && after == "notNamed") { "a logAbsent row this builder doesn't make: $row" }
                val s = r.session
                val (l, d, fetched) = KeyCustodyListedUnfinishedRowsTest().listedWithAnAbsentLog(s.dcapVerification!!)
                s.nearScopeOverride = baselineScope.copy(composeFiles = listOf(ComposeFilePair("c".repeat(40), "prod/other.yaml", "s", null, listOf("proxy"), ComposeFileCheck.Matches)))
                s.attestation = s.attestation!!.let { it.copy(fetchedAt = it.fetchedAt.plusSeconds(1), modelCandidates = labelled(l), gpuNodeReport = readReport("i0")) }
                s.dcapVerification = d; s.composeFileFetches = fetched
                val listed = s.listedNearScopes!!
                assertTrue("${row.cell("name")}: precondition, the first listed log is bound and its files match: ${listed[0]}",
                    listed[0].deployLogBinding == DeployLogBinding.Bound && listed[0].composeFiles.isNotEmpty() && listed[0].composeFiles.all { it.check == ComposeFileCheck.Matches })
                assertTrue("${row.cell("name")}: precondition, the second listed enclave served no action log", listed[1].logAbsent && listed[1].composeFiles.isEmpty())
                return s
            }
            if (beside == "listFailed") {
                // near.ai's enclave list failed on the refresh, under a log (a) binds that names another file, read and matching: a state at the
                // gate (the live log's own bytes are not in this repo, so no fetcher can make its files match)
                check(binding == "bound" && after == "notNamed") { "a listFailed row this builder doesn't make: $row" }
                val s = r.session
                s.nearScopeOverride = baselineScope.copy(composeFiles = listOf(ComposeFilePair("c".repeat(40), "prod/other.yaml", "s", null, listOf("proxy"), ComposeFileCheck.Matches)))
                s.attestation = s.attestation!!.let { it.copy(fetchedAt = it.fetchedAt.plusSeconds(1), modelCandidatesListFailed = true) }
                s.dcapVerification = s.dcapVerification   // Intel has answered for this record: what is known is settled against it
                return s
            }
            if (binding == "inFlight") r.seam.hold = never
            r.adopt(when {
                // the bound live log again, its files not back yet
                binding == "bound" -> UnboundRunningEvidence.build(mapOf("binding" to "bound", "running" to "mismatch"), hold = never)
                // the refreshed log names another file; its fetch is not back, fails, or answers the pinned bytes
                after == "pending" -> UnboundRunningEvidence.build(otherFile, firstFile = 1, hold = never.takeIf { binding != "inFlight" })
                after == "inconclusive" -> UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "inconclusive"), firstFile = 1)
                after == "verified" || after == "notNamed" -> UnboundRunningEvidence.build(otherFile, firstFile = 1)
                // eleven other files: the newest ten are read and match, the eleventh is past the cap
                after == "notNamedPastCap" -> UnboundRunningEvidence.build(otherFile, firstFile = 1, count = ComposeFiles.CAP + 1)
                // the known file is still named, as the oldest of eleven: past the cap, not fetched
                after == "notFetched" -> UnboundRunningEvidence.build(otherFile, firstFile = 0, count = ComposeFiles.CAP + 1)
                // the same log again: the same file still doesn't hash to its pin
                after == "mismatch" -> UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "mismatch"))
                else -> throw AssertionError("unknown after $after")
            })
            if (after == "notNamedPastCap" || after == "notFetched") assertTrue("${row.cell("name")}: precondition, a row is past the cap",
                r.session.nearScope!!.composeFiles.count { it.check == ComposeFileCheck.NotFetched } == 1 && r.session.nearScope!!.composeFiles.count { it.check == ComposeFileCheck.Matches } == ComposeFiles.CAP)
            if (beside == "tierDowngraded" || beside == "tierDowngradedNeverSealed") {
                // near.ai's tier list now says the model runs outside its own enclaves; it was sent to sealed before, or never was
                val model = r.provider.model
                if (beside == "tierDowngraded") r.sealed.arm(model)
                NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))
                assertEquals("${row.cell("name")}: precondition, the tier-downgrade ask is owed only for a model once sent to sealed", beside == "tierDowngraded", r.session.sealedModelWentPlain)
                assertTrue("${row.cell("name")}: precondition, the model is no longer attestable", ProviderCapability.ATTESTATION !in r.session.activeProvider!!.capabilities)
            } else check(beside == null || beside == "switchedAwayAndBack") { "unknown beside $beside" }
        } else {
            check(known == "recipe" && binding == "notBound" && beside == null) { "unknown known/binding $known/$binding" }
            r.layer = recipeMismatch
            r.adopt(UnboundRunningEvidence.build(notBoundAlone))
            assertTrue("${row.cell("name")}: precondition, the first record's recipe mismatches", r.session.modelComposeIntegrityFailed && r.session.sendPolicy == TrustSendPolicy.BLOCK)
            r.layer = when (after) {
                "pending" -> { -> never.await(); ModelLayerFetch.FetchFailed }
                "fetchFailed" -> { -> ModelLayerFetch.FetchFailed }
                "tooLarge" -> recipeTooLarge().let { tooLarge -> { -> tooLarge } }
                "verified" -> { -> ModelLayerFetch.Verified("services:\n  proxy:\n    image: nearaidev/vllm-proxy\n") }
                else -> throw AssertionError("unknown after $after")
            }
            r.adopt(UnboundRunningEvidence.build(notBoundAlone)) { if (sameRecipe) this else copy(modelComposeCommit = "d".repeat(40)) }
        }
        return r.session
    }

    /** `binding: inFlight` with no refresh (recipe/scope-in-flight): the recipe's mismatch is in, Intel's answer for the read scope is not. */
    private fun scopeInFlight(row: JsonObject): ConfidentialSession {
        check(row.cell("recipe") == "mismatch" && row.cell("running") == null) { "an in-flight row this builder doesn't make: $row" }
        val r = Refreshed()
        r.layer = recipeMismatch
        r.seam.hold = kotlinx.coroutines.CompletableDeferred()
        r.adopt(UnboundRunningEvidence.build(notBoundAlone))
        return r.session
    }

    /**
     * One `unboundCases` row as sessions at the gate (kit 0.9.10 unboundCasesRule), each with a label. A binding of notBound or unchecked beside
     * a mismatch goes through the report, the fetcher and NearTrustScope.from() where UnboundRunningEvidence builds it; the other cells are
     * states at the gate; a `known` row goes through the refresh itself ([refreshed]).
     */
    private fun unboundCase(row: JsonObject): List<Pair<String, ConfidentialSession>> {
        val name = row.cell("name")!!
        val binding = row.cell("binding")!!
        if (row.cell("known") != null) return if (row.cell("known") == "recipe") listOf(true, false).map { "$name (${if (it) "the same recipe file" else "a recipe at another commit"})" to refreshed(row, it) }
            else listOf(name to refreshed(row, true))
        if (binding == "inFlight") return listOf(name to scopeInFlight(row))
        row.cell("listed")?.let { listed ->
            return listOf(name to when (listed) {
                "readCopyUnboundMismatch" -> listedUnboundRunningMismatch(onReadInstance = true,
                    read = baselineScope.copy(deployLogBinding = DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), composeFiles = listOf(pair(ComposeFileCheck.Mismatch("0".repeat(64))))))
                "otherUnboundMismatch" -> listedUnboundRunningMismatch(onReadInstance = false)
                "otherBoundMismatch" -> session(mapOf("listedScope" to "runningMismatch"))
                else -> throw AssertionError("unknown listed $listed")
            })
        }
        val beside = row.cell("beside")
        // kit 0.9.11 recipe/too-large: the recipe is over 512 KB and was not read, set on the session below
        val recipeTooLarge = row.cell("recipe") == "tooLarge"
        val change = buildMap {
            if (binding != "bound") put("binding", binding)
            row.cell("boot")?.let { put("boot", it) }; row.cell("running")?.let { put("running", it) }; row.cell("recipe")?.takeIf { !recipeTooLarge }?.let { put("recipe", it) }
            when (beside) {
                "tlsFailed" -> put("tls", "failed"); "nrasFailed" -> put("nras", "failed"); "listedEntryFailed" -> put("candidates", "mismatch")
                "staleRefetchFailed" -> put("refetch", "failedStale"); "nonce", "sentPlain", null -> Unit
                else -> throw AssertionError("unknown beside $beside")
            }
        }
        // through from() where the evidence builds the cell; a boot cell, a listed entry and a non-mismatch outcome on the live log are states at the gate
        val viaScope = "boot" in change || "candidates" in change || (binding == "unchecked" && change["running"] != "mismatch")
        if ((row["landsAfterSend"] as? JsonPrimitive)?.content == "true") {
            // the fetch is still out when the first send goes; its answer lands after it
            val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
            val r = Refreshed()
            r.adopt(UnboundRunningEvidence.build(change, hold = hold))
            assertEquals("$name: the first send went out", TrustSendPolicy.ALLOW, r.session.sendPolicy)
            hold.complete(Unit)
            return listOf(name to r.session)
        }
        val s = session(change, AttestationRecord.preview, viaScope = viaScope)
        if (recipeTooLarge) s.modelLayerVerification = ModelLayerVerification.TOO_LARGE
        when (beside) {
            "nonce" -> s.attestation = s.attestation!!.let { a -> a.copy(gatewayNonce = "11".repeat(32)) }.also { assertEquals("$name: precondition, the nonce is not echoed", false, it.nonceEchoed) }
            "sentPlain" -> s.lastRequestUsedE2EE = false
        }
        return listOf(name to s)
    }

    /**
     * protects: one unbound-log rule on both platforms (the ), round 5 M1 (kit 0.9.13 unboundCasesRule: "a provider or model
     * switch no longer deletes a known mismatch. Entries stay stored per (provider id, model); switching away and back restores the block,
     * and only a matching comparison in that context ends it"). The known mismatch is about one provider and model: the other model is not
     * blocked by it, and coming back finds it again, with the store the app wires and with none. Rewritten for 0.9.13: it was
     * aProviderOrModelSwitchDropsAKnownMismatch, which pinned 0.9.10's "A provider or model switch drops it" — picking another model and
     * coming back sent, with the comparison still out.
     */
    @Test fun aSwitchAwayAndBackRestoresAKnownMismatch() {
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val before = ProvenanceService.default
        try {
            val r = Refreshed()
            r.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "mismatch")))
            assertEquals(TrustSendPolicy.BLOCK, r.session.sendPolicy)
            val found = r.store.load("${r.home.id}|${r.home.model}")
            assertEquals("precondition: the finding is stored for its provider and model", 1, found.files.size)
            // away: the other model knows nothing, and what was found stays stored for the model that was left
            r.provider = r.home.copy(model = "another-model"); r.session.clearDerivedState(resetCounts = true)
            assertEquals("the other model is not blocked by it", false, r.session.knownMismatchStands)
            assertEquals("the switch deleted nothing", found, r.store.load("${r.home.id}|${r.home.model}"))
            assertTrue(r.store.load("${r.home.id}|another-model").isEmpty)
            // and back: the block stands before any record, and with a record whose comparison is still out
            r.provider = r.home; r.session.clearDerivedState(resetCounts = true)
            assertTrue("back on the model, the finding stands again", r.session.knownMismatchStands)
            assertEquals(TrustSendPolicy.BLOCK, r.session.sendPolicy)
            r.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "verified"), firstFile = 1, hold = kotlinx.coroutines.CompletableDeferred()))
            assertEquals(TrustSendPolicy.BLOCK, r.session.sendPolicy)
            assertEquals(BlockFraming.UNCONFIRMED, r.session.blockFraming)
            // only a matching comparison in that context ends it: the same file, fetched and matching
            r.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "verified")))
            assertEquals(TrustSendPolicy.ALLOW, r.session.sendPolicy)
            assertTrue("the matching comparison ended it in the store too", r.store.load("${r.home.id}|${r.home.model}").isEmpty)
        } finally { ProvenanceService.default = before }
    }

    /**
     * protects: one unbound-log rule on both platforms (the ), round 5 M4 (iOS ConfidentialSession.sendPolicy: "Block
     * first: a known mismatch for this provider and model blocks every send, plain included, with or without a record, whether or not the
     * model is still attested or was ever sealed. Never move this down."). A state the kit's rows don't reach: near.ai serves no
     * confidential endpoint for the model any more, so the session reads as a plain model's — and the known mismatch must still block,
     * worded by the finding.
     */
    @Test fun aKnownMismatchBlocksFirstWhateverElseIsTrue() {
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val before = ProvenanceService.default
        try {
            for (foundUnder in listOf("notBound", "bound")) {
                val r = Refreshed()
                r.adopt(UnboundRunningEvidence.build(mapOf("binding" to foundUnder, "running" to "mismatch")))
                assertEquals(TrustSendPolicy.BLOCK, r.session.sendPolicy)
                val s = r.relaunched().session
                s.noConfidentialEndpoint = true
                assertEquals("precondition: the session reads as a plain model's", AttestationState.NONE, s.attestationState)
                assertEquals("$foundUnder: the block comes first", TrustSendPolicy.BLOCK, s.sendPolicy)
                assertEquals(TrustSendPolicy.BLOCK, s.sendPolicyAfterConfirmations)
                assertEquals(foundUnder, if (foundUnder == "bound") BlockFraming.FAILED else BlockFraming.UNCONFIRMED, s.blockFraming)
                assertEquals(foundUnder, if (foundUnder == "bound") NearTrustScope.RECIPE_UNVERIFIED else TrustScopeText.UnboundRunning.REASON, s.e2eeDegradedReason)
            }
        } finally { ProvenanceService.default = before }
    }

    /** The block's wording, one word (kit `ask`): the session's one value, ConfidentialSession.blockFraming. */
    private fun askOf(s: ConfidentialSession): String = when (s.blockFraming) {
        null -> if (s.sendPolicy == TrustSendPolicy.BLOCK) alert(s) else "none"
        BlockFraming.FAILED -> "failed"; BlockFraming.UNCONFIRMED -> "unconfirmed"; BlockFraming.CHECKING -> "checking"
        // kit 0.9.13 tier-downgrade rows: a demoted model's standing block is its own framing (iOS BlockFraming.cannotRecheck)
        BlockFraming.CANNOT_RECHECK -> "cannotRecheck"
        // no kit word yet (android leads, 2026-12-24): no row of the kit's is one
        BlockFraming.COULDNT_CHECK -> "couldntCheck"
    }

    /** The title chip's caption for the session (app TrustPresentation: chipCaption over chipMode, with the session's framing). */
    private fun titleOf(s: ConfidentialSession): String {
        val mode = TrustVerdict.chipMode(TrustVerdict.Input(attestationState = s.attestationState, requiresConfirmation = s.requiresE2EEConfirmation, degradeIsHardFailure = s.degradeIsHardFailure))
        return TrustVerdict.chipCaption(mode, s.attestationState, s.softButSealed, s.blockFraming)
    }

    /**
     * protects: one unbound-log rule on both platforms (the ), rounds 3 to 5: the kit's 49 `unboundCases` rows, each one's policy,
     * its `ask` (the block's wording, read from the session), the title that wording gives (the title chip's caption; audit M1: the chip said
     * "verification failed" on an unconfirmed block) and its reason line from `unboundReasonLines`.
     */
    @Test fun everyUnboundCaseGivesItsPolicyAskTitleAndReason() {
        val rows = kit.getValue("unboundCases").jsonArray.map { it.jsonObject }
        assertEquals("kit 0.9.13's unboundCases", 49, rows.size)
        val lines = kit.getValue("unboundReasonLines").jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals("kit 0.9.13's unboundReasonLines", 13, lines.size)
        val titles = mapOf("failed" to "check failed, sending blocked", "unconfirmed" to "can't confirm running code", "checking" to "still checking near.ai's hardware")
        val wrong = mutableListOf<String>(); var red = 0
        val before = ProvenanceService.default
        try {
            for (row in rows) {
                // the tier is known, as for a model that has sent before: nothing but the row's own cells is pending (the tier row demotes it)
                NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
                val at = wrong.size
                val sessions = try { unboundCase(row) } catch (e: Throwable) { wrong += "${row.cell("name")}: not built: $e"; emptyList() }
                for ((name, s) in sessions) {
                    val policy = policyName(s.sendPolicy); val ask = askOf(s)
                    // a block is worded only when it is a hard one or a known mismatch stands (iOS standingBlock: a block the record can't
                    // speak for), and every such one is worded
                    if ((s.blockFraming != null) != (s.degradeIsHardFailure || s.knownMismatchStands)) wrong += "$name: framing ${s.blockFraming} with hard ${s.degradeIsHardFailure}, known ${s.knownMismatchStands}"
                    if (policy != row.cell("policy")) wrong += "$name: policy $policy, kit ${row.cell("policy")}"
                    if (ask != row.cell("ask")) wrong += "$name: ask $ask, kit ${row.cell("ask")}"
                    titles[row.cell("ask")]?.let { if (titleOf(s) != it) wrong += "$name: title \"${titleOf(s)}\", kit ask ${row.cell("ask")} is \"$it\"" }
                    // a block is never "send anyway", whatever it is called
                    if (row.cell("policy") == "block" && s.sendPolicyAfterConfirmations != TrustSendPolicy.BLOCK) wrong += "$name: a confirmation lets the block through"
                    // kit 0.9.11: the block outranks the tier-downgrade ask, so "send without encryption" is never offered
                    if (row.cell("beside")?.startsWith("tierDowngraded") == true && s.tierDowngradeAsk != null) wrong += "$name: the tier-downgrade ask is offered: ${s.tierDowngradeAsk?.title}"
                    val key = row.cell("reason") ?: continue   // null: the kit pins no line (beside/sent-plain)
                    val want = if (key == "none") null else lines[key] ?: throw AssertionError("$name: no reason line $key in the kit")
                    if (s.e2eeDegradedReason != want) wrong += "$name: reason ${s.e2eeDegradedReason}, kit $key: $want"
                }
                if (wrong.size > at) red += 1
            }
        } finally { ProvenanceService.default = before }
        assertTrue("${rows.size - red}/${rows.size} unboundCases rows pass; ${wrong.size} red lines:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }


    internal fun alert(s: ConfidentialSession) = when (s.sendPolicy) {
        TrustSendPolicy.ALLOW -> "none"
        // 0.8.0: a rejected key outranks the failed list (the list was asked with the same key), as E2EEAsk.make ranks them.
        // 0.9.5: a soft block that is neither the key nor the list (the read node unreached) is the unavailable ask (iOS).
        TrustSendPolicy.BLOCK -> if (s.keyRejectedAsks || s.degradeIsHardFailure) "blocked" else if (s.enclaveListFailedAsks) "listFailed" else "unavailable"
        TrustSendPolicy.CONFIRM -> if (s.softButSealed) "stillChecking" else "unavailable"
    }
    internal fun policyName(p: TrustSendPolicy) = when (p) { TrustSendPolicy.ALLOW -> "allow"; TrustSendPolicy.CONFIRM -> "confirm"; TrustSendPolicy.BLOCK -> "block" }
    private val vectors = kit.getValue("vectors").jsonArray.map { it.jsonObject }
    private fun change(v: kotlinx.serialization.json.JsonObject) = v.getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content }

    @Test fun everyVectorGivesItsPolicyAndAlert() {
        // kit 0.9.12: 123, the cut's outage/read-node-rejected-4xx and outage/read-node-misrouted (iOS port pending (1.2.2)) and the seven unbound/ vectors
        assertTrue("${vectors.size} vectors: the vendored kit is older than 0.9.12", vectors.size >= 123)
        for (name in listOf("outage/read-node-rejected-4xx", "outage/read-node-misrouted", "unbound/running-mismatch", "unbound/log-unchecked-running-mismatch"))
            assertTrue("$name is not in the vendored kit", vectors.any { it.getValue("name").jsonPrimitive.content == name })
        // every vector is read before one fails, so a red run names all of them
        val wrong = mutableListOf<String>()
        for (v in vectors) {
            val name = v.getValue("name").jsonPrimitive.content
            val s = session(change(v))
            val got = "${policyName(s.sendPolicy)}/${alert(s)}"
            val want = "${v.getValue("policy").jsonPrimitive.content}/${v.getValue("alert").jsonPrimitive.content}"
            if (got != want) wrong += "$name: $got, kit $want"
            // kit 0.5.11: the degraded reason a vector pins (the teemoon-fault line)
            v["reasonLine"]?.jsonPrimitive?.content?.let { if (it != s.e2eeDegradedReason) wrong += "$name reason: ${s.e2eeDegradedReason}, kit $it" }
            // kit 0.8.0: the ask ChatScreen shows. E2EEAsk.make (app; KeyRejectedAskTest) gives fix key · don't send, never retry,
            // exactly when keyRejectedAsks holds (it already needs !degradeIsHardFailure, so evidence keeps its own blocked ask)
            val wantsFixKey = v["ask"]?.jsonPrimitive?.content == "fixKey"
            // kit 0.9.9: `unconfirmed` is the block ask of an unbound log's running mismatch; SendGateChoicesKitTest (app) reads the ask itself
            v["ask"]?.jsonPrimitive?.content?.let { if (it != "fixKey" && it != "unconfirmed" && it != "notConfirmed") wrong += "$name: unknown ask $it" }
            if (s.keyRejectedAsks != wantsFixKey) wrong += "$name ask: ${if (s.keyRejectedAsks) "fixKey" else "none"}, kit ${if (wantsFixKey) "fixKey" else "none"}"
            // kit 0.9.9: exactly the vectors that say `ask: unconfirmed` block on unconfirmed evidence alone (E2EEAsk.make's unconfirmedEvidence)
            val wantsUnconfirmed = v["ask"]?.jsonPrimitive?.content == "unconfirmed"
            if ((s.blockFraming == BlockFraming.UNCONFIRMED) != wantsUnconfirmed) wrong += "$name ask: ${s.blockFraming}, kit unconfirmed $wantsUnconfirmed"
            // no vector's scope is in flight, and a block that is not unconfirmed is a failed one
            if (s.blockFraming == BlockFraming.CHECKING || (s.degradeIsHardFailure && s.blockFraming == null)) wrong += "$name: framing ${s.blockFraming}"
        }
        assertTrue("${wrong.size} vectors red:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /**
     * 1.1.2 audit amendment (iOS evidenceThatLandsAfterASendBlocksTheNextOne): the running comparison never holds a send, but a mismatch
     * it finds after one degrades the session, so the next send blocks like any late evidence. On Android (c) is computed on read from
     * the fetches, so the late mismatch lands on the scope the session already reads.
     */
    @Test fun evidenceThatLandsAfterASendBlocksTheNextOne() {
        val late = vectors.filter { it["landsAfterSend"]?.jsonPrimitive?.content == "true" }
        assertTrue(late.isNotEmpty())
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        for (v in late) {
            val name = v.getValue("name").jsonPrimitive.content
            val s = session(emptyMap())
            assertEquals("$name: the first send went out", TrustSendPolicy.ALLOW, s.sendPolicy)
            assertTrue("$name: nothing pending", !s.sendPending)
            s.lastRequestUsedE2EE = true
            val landed = session(change(v))
            s.nearScopeOverride = landed.nearScope
            s.modelLayerVerification = landed.modelLayerVerification
            assertEquals("$name: the next send", v.getValue("policy").jsonPrimitive.content, policyName(s.sendPolicy))
        }
    }

    /** 1.1.2 listedStates: the five Listed states from the hardware and key checks only, never GitHub (iOS everyListedStateRowGivesItsState). */
    @Test fun everyListedStateRowGivesItsState() {
        val rows = kit.getValue("listedStates").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 23)
        for (row in rows) {
            val i = row.getValue("inputs").jsonObject
            fun strings(k: String) = i[k]?.jsonArray?.map { it.jsonPrimitive.content }
            val entries = strings("entries") ?: listOf("clean", "clean", "clean")
            val results = entries.map { if (it == "clean") ModelCandidates.Result.Clean else ModelCandidates.Result.Mismatch(when (it) {
                "mrConfig" -> ModelCandidates.Why.MR_CONFIG; "nonce" -> ModelCandidates.Why.NONCE; else -> throw AssertionError("unknown entry $it") }) }
            val ids = (strings("instances") ?: results.indices.map { "i$it" }).map(::iid)
            val record = AttestationRecord.preview.copy(
                modelCandidates = ModelCandidates.Listed(ids.zip(results).map { (id, r) -> ModelCandidates.Enclave(id, "c", "a", null, null, r) }),
                modelCandidatesListFailed = i["listFailed"]?.jsonPrimitive?.content == "true")
            val dcap = RecordDcapVerification(listed = (strings("dcap") ?: listOf("ok", "ok", "ok")).map {
                when (it) { "failed" -> DcapVerification.Failed("signature invalid"); "unchecked" -> DcapVerification.Unchecked("collateral: pcs unreachable"); else -> upToDate } })
            val gpu = when (i["gpu"]?.jsonPrimitive?.content) {
                "listedFailed" -> NrasVerification.ListedFailed("NVIDIA rejected the evidence"); "listedInconclusive" -> NrasVerification.ListedInconclusive("NRAS unreachable"); else -> NrasVerification.Verified }
            fun pair(check: ComposeFileCheck) = ComposeFilePair("c", "f", "s", null, listOf("proxy"), check)
            fun scope(token: String): NearTrustScope {
                val clean = baselineScope
                return when (token) {
                    "ok" -> clean
                    "bindingMismatch" -> clean.copy(deployLogBinding = DeployLogBinding.Mismatch(DeployLogBinding.Check.ACTIONS_HASH))
                    "bootMismatch" -> clean.copy(bootLogReplay = BootLogReplay.Mismatch(BootLogReplay.What.RTMR3))
                    "bootAbsent" -> clean.copy(bootLogReplay = BootLogReplay.Absent)
                    "bindingUnchecked" -> clean.copy(deployLogBinding = DeployLogBinding.Unchecked)
                    "bindingNotBound" -> clean.copy(deployLogBinding = DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG))
                    "runningMismatch" -> clean.copy(composeFiles = listOf(pair(ComposeFileCheck.Mismatch("0".repeat(64)))))
                    "runningInconclusive" -> clean.copy(composeFiles = listOf(pair(ComposeFileCheck.Inconclusive)))
                    "runningNotFetched" -> clean.copy(composeFiles = listOf(pair(ComposeFileCheck.NotFetched)))
                    "runningUnpublished" -> clean.copy(composeFiles = listOf(pair(ComposeFileCheck.Unpublished)))
                    else -> throw AssertionError("unknown scope $token")
                }
            }
            val readOf = i["readInstance"]?.jsonPrimitive?.content
            val withRead = record.copy(gpuNodeReport = if (readOf == "unreached") null
                else dstackReport(if (readOf == "unnamed") null else if (readOf == "unlisted") iid("i9") else ids.first()))
            val scopes = if (i["scopesMissing"]?.jsonPrimitive?.content == "true") null else (strings("scopes") ?: results.map { "ok" }).map(::scope)
            val got = KeyCustodyCopy.listed(if (i["record"]?.jsonPrimitive?.content == "false") null else withRead, dcap, gpu, scopes)
            assertEquals(row.getValue("name").jsonPrimitive.content, row.getValue("listed").jsonPrimitive.content, when (got) { KeyCustodyCopy.Listed.LIST_FAILED -> "listFailed"; else -> got.name.lowercase() })
        }
    }

    /**
     * F1, found by iOS's TLA+ trust model (2026-11-06): an unpublished image skipped the ask whenever the key looked bound,
     * so a hard break or a PCS outage beside it went out unasked on iOS. Every near.ai model carries the unpublished
     * launcher today, so every vector must keep its policy with it added: hard stays BLOCK, soft stays CONFIRM.
     */
    @Test fun anUnpublishedImageNeverSoftensAnotherVerdict() {
        for (v in vectors) {
            val name = v.getValue("name").jsonPrimitive.content
            val want = v.getValue("policy").jsonPrimitive.content
            if ("image" in change(v)) continue   // the image is the vector's own change (0.6.0 outage/provenance-lookup)
            val got = policyName(session(change(v) + ("image" to "unpublished")).sendPolicy)
            if (want == "allow") continue   // the baseline vectors: the unpublished image alone neither asks nor blocks
            assertEquals("$name with an unpublished image", want, got)
        }
    }

    /**
     * near-gate-nvidia-tls-split (the maintainer 2026-11-06, iOS + a09537fe): every nrasTlsCases row, run through the
     * real verifier, lands in its class. outage = soft with its own reason, evidence = hard, teemoon = soft with the
     * approved fault line.
     */
    @Test fun everyNvidiaAndTlsCaseHasItsClass() = kotlinx.coroutines.runBlocking {
        fun stub(response: String?) = NrasHttpClient { _, _ -> response?.toByteArray() ?: throw IOException("unreachable") }
        fun keys(data: String?) = NrasKeySource { data?.toByteArray() ?: throw IOException("keys unreachable") }
        fun nras(response: String?, keySource: NrasKeySource = keys(NrasKit.jwks)) = NrasService(stub(response), keySource, now = { NrasKit.verifiedAt })
        suspend fun nrasResult(name: String): NrasVerification? = when (name) {
            "nras-unreachable" -> nras(null).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "jwks-unreachable" -> nras(NrasKit.nrasResponse, keys(null)).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "payload-unparseable" -> nras(NrasKit.nrasResponse).verify("not json", NrasKit.requestNonce)
            "response-unrecognised" -> nras("{}").verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "token-unrecognised" -> nras("""[["JWT","not-a-token"],{}]""").verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "signing-key-unknown-after-refetch" -> {
                val refreshes = mutableListOf<Boolean>()
                val r = nras(NrasKit.nrasResponse, NrasKeySource { refresh -> refreshes += refresh; """{"keys":[]}""".toByteArray() })
                    .verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
                assertEquals("NVIDIA's key set is refetched once before giving up", 1, refreshes.count { it })
                r
            }
            "nonce-not-recorded" -> nras(NrasKit.nrasResponse).verify(NrasKit.nvidiaPayload, null)
            // kit 0.6.1 (S37 B4): a model node that sent no GPU evidence, through the session's own verifyGpu
            "payload-absent" -> ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { Provider.nearAI }, services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
                .also { it.verifyGpu(AttestationRecord.preview.copy(modelIntelQuote = "aa", nvidiaPayload = null)) }.gpuAttestation
            else -> null
        }
        fun tlsResult(name: String): TlsAttestation? = when (name) {
            "response-missing-fields" -> TlsAttestationVerifier.verifyResponse("""{"signing_address":"0x00"}""".toByteArray(), TlsKit.certDer, TlsKit.nonce).first
            "quote-unparseable" -> TlsAttestationVerifier.verifyBindings("00", TlsKit.signingAddress, TlsKit.signingAlgo, TlsKit.tlsCertFingerprint, TlsKit.certDer, TlsKit.nonce)
            "address-or-fingerprint-encoding" -> TlsAttestationVerifier.verifyBindings(TlsKit.intelQuote, "0xzz", TlsKit.signingAlgo, TlsKit.tlsCertFingerprint, TlsKit.certDer, TlsKit.nonce)
            "certificate-not-captured" -> TlsAttestationVerifier.verifyResponse("{}".toByteArray(), null, TlsKit.nonce).first
            "certificate-malformed" -> TlsAttestationVerifier.verifyBindings(TlsKit.intelQuote, TlsKit.signingAddress, TlsKit.signingAlgo, TlsKit.tlsCertFingerprint,
                byteArrayOf(0x30, 0x03, 0x02), TlsKit.nonce)
            "quote-unchecked" -> TlsAttestationVerifier.withQuoteCheck(TlsAttestation.Verified, DcapVerification.Unchecked("collateral: pcs unreachable"))
            else -> null
        }
        fun klass(hard: Boolean, reason: String?) = if (hard) "evidence" else if (reason == NrasVerification.TEEMOON_FAULT) "teemoon" else "outage"
        val rows = kit.getValue("nrasTlsCases").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 13)
        for (row in rows) {
            val check = row.getValue("check").jsonPrimitive.content; val case = row.getValue("case").jsonPrimitive.content
            val got = when (check) {
                "nras" -> nrasResult(case)?.let { r ->
                    assertTrue(case, !r.isVerified)
                    klass(r.isHardFailure, (r as? NrasVerification.Failed)?.reason ?: (r as? NrasVerification.Inconclusive)?.reason)
                }
                "tls" -> tlsResult(case)?.let { r -> assertTrue(case, r.isUnverified); klass(r.isHardFailure, r.reason) }
                else -> null
            } ?: throw AssertionError("no driver for $check/$case")
            assertEquals("$check/$case", row.getValue("class").jsonPrimitive.content, got)
        }
    }

    /**
     * 0.9.3 modelNameRule (iOS everyModelNameRowGivesItsKey): a model report gives a key only when it names the requested model.
     */
    @Test fun everyModelNameRowGivesItsKey() = kotlinx.coroutines.test.runTest {
        val rows = kit.getValue("modelName").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 5)
        for (row in rows) {
            val name = row.getValue("name").jsonPrimitive.content
            val report = kotlinx.serialization.json.buildJsonObject {
                put("signing_public_key", JsonPrimitive("ab".repeat(32)))
                row.getValue("reportModelName").let { if (it !is kotlinx.serialization.json.JsonNull) put("model_name", it) }
            }.toString()
            val got = AttestationService.fetchModelAttestation("https://cloud-api.near.ai/v1", true, row.getValue("requestedModel").jsonPrimitive.content, "sk", 1, "gateway", { _, _ -> 200 to report.encodeToByteArray() })
            assertEquals(name, row.getValue("key").jsonPrimitive.content, if (got?.ed25519PubKey == null) "absent" else "present")
        }
    }

    @Test fun aSealHoldingSoftStateNeverOffersSendUnencrypted() {
        for (v in vectors.filter { it.getValue("policy").jsonPrimitive.content == "confirm" }) {
            val name = v.getValue("name").jsonPrimitive.content
            val s = session(change(v))
            if (s.currentTeeContext()?.e2eePeer != null) {
                assertNotEquals("$name reached 'couldn't lock this message'", "unavailable", alert(s))
            } else {
                // No key: nothing can be sent, so the ask never offers to send without encryption (0.9.3; the ask's buttons are SendChoicesTest's and SendGateChoicesKitTest's).
                assertEquals("$name: an unsealed confirm is the unavailable ask", v.getValue("alert").jsonPrimitive.content, "unavailable")
            }
        }
    }

    @Test fun aConfirmIsAskedOncePerRecordAndReason() {
        val s = session(mapOf("dcap" to "unchecked"))
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicyAfterConfirmations)
        s.rememberConfirmation(pending = false)
        assertEquals("the same record and reason don't ask again", TrustSendPolicy.ALLOW, s.sendPolicyAfterConfirmations)
        s.gpuAttestation = NrasVerification.Inconclusive("NRAS unreachable")
        s.dcapVerification = RecordDcapVerification(model = upToDate)
        assertEquals("a different reason asks again", TrustSendPolicy.CONFIRM, s.sendPolicyAfterConfirmations)
    }

    /** iOS's warning: a non-hard DCAP outcome must not fall through to verified anywhere. */
    @Test fun anUncheckedQuoteNeverReadsVerified() {
        val s = session(mapOf("dcap" to "unchecked"))
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertTrue(!s.e2eeBindingIntact)
        assertEquals(ConfidentialSession.INTEL_UNREACHABLE, s.e2eeDegradedReason)
        val tls = TlsAttestationVerifier.withQuoteCheck(TlsAttestation.Verified, DcapVerifier.collateralUnavailable(IOException("pcs unreachable")))
        assertTrue("TLS over an unchecked quote is inconclusive, not verified", tls is TlsAttestation.Inconclusive)
        // what stays hard: an unparseable quote, a missing PCK chain, anything unrecognised
        for (e in listOf(CollateralException.QuoteUnreadable("bad"), CollateralException.QuoteMissingPckChain, IllegalStateException("?")))
            assertTrue("$e must stay hard", DcapVerifier.collateralUnavailable(e).isHardFailure)
        for (e in listOf(CollateralHttpException(503, "api.trustedservices.intel.com", "/tcb"), CollateralException.MissingHeader("TCB-Info-Issuer-Chain"), CollateralException.MalformedResponse("tcb")))
            assertTrue("$e is couldn't-check", DcapVerifier.collateralUnavailable(e).isUnchecked)
    }

    /**
     * iOS: a quote whose fields can't name its collateral is a fault in the quote, not in Intel — hard. On
     * Android the URL is always well formed (fmspc is hex of the certificate's bytes, ca one of two words), so the
     * check is the FMSPC's length: anything but 6 bytes names collateral Intel can only 404, which would ride the
     * outage path.
     */
    @Test fun aQuoteThatCannotNameItsCollateralStaysHard() {
        assertTrue(DcapVerifier.collateralUnavailable(CollateralException.QuoteFieldsInvalid("fmspc")).isHardFailure)
        PckCertInfo.requireCollateralFields("00906ED50000", "processor")
        for ((fmspc, ca) in listOf("00906ED5" to "processor", "00906ED500000000" to "platform", "00906ED50000" to "other"))
            assertTrue("$fmspc/$ca", runCatching { PckCertInfo.requireCollateralFields(fmspc, ca) }.exceptionOrNull() is CollateralException.QuoteFieldsInvalid)
    }

    /**
     * the maintainer 2026-11-06 ("yes block"): Intel answering 404 for a well-formed FMSPC is evidence against the quote — hard.
     * Only the network (an IOException, a timeout, no response), a 5xx, a 429 and an unreadable answer are an outage.
     */
    @Test fun intelsNotFoundIsEvidenceAndOnlyAnOutageIsUnchecked() {
        fun http(status: Int, path: String = "/tdx/certification/v4/tcb") = DcapVerifier.collateralUnavailable(CollateralHttpException(status, "api.trustedservices.intel.com", path))
        assertTrue(http(404).isHardFailure); assertTrue(http(404, "/sgx/certification/v4/pckcrl").isHardFailure)
        // a 404 on what Intel serves everyone (QE identity, the root CRL) is Intel's problem, not the quote's
        assertTrue(http(404, "/tdx/certification/v4/qe/identity").isUnchecked); assertTrue(http(404, "/sgx/certification/v4/rootcacrl").isUnchecked)
        // the maintainer: 400/422 is hard only for a request built from the quote's own fields (the tcb by FMSPC, the PCK CRL
        // by CA) — QuoteFieldsInvalid's family; on any other endpoint it isn't the quote's doing.
        assertTrue(http(400).isHardFailure); assertTrue(http(422, "/sgx/certification/v4/pckcrl").isHardFailure)
        assertTrue(http(400, "/tdx/certification/v4/qe/identity").isUnchecked)
        // access and transport refused outside our control stay outages: never a block (the maintainer's rule)
        for (status in listOf(-1, 401, 403, 408, 429, 500, 502, 503, 504)) assertTrue("$status is an outage", http(status).isUnchecked)
        assertTrue(DcapVerifier.collateralUnavailable(java.net.SocketTimeoutException("timeout")).isUnchecked)
    }
}
