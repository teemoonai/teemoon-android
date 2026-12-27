// android-only for now: Android leads (1.2.2; the maintainer's call, 2026-12-17). iOS port pending (1.2.2).
//
// protects: — the everyday header and the step under "your message" named different causes at once (header: a listed enclave
// failed verification; step: the model's key wasn't available), seen by the maintainer on a near.ai model. One failure, one sentence,
// said in both places. The kinds and the eight everyday sentences are iOS's table (teemoon/Confidential/VerifyFailure.swift, iOS port
// pending (1.2.2)): one reason table on both platforms, and every kind without a sentence shows the ask's own line.
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FailedCheckTest {
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject

    private fun paused(failure: CheckFailure, keyBound: Boolean?, hard: Boolean = true) = TrustVerdict.make(TrustVerdict.Input(
        attestationState = AttestationState.DEGRADED, requiresConfirmation = true, degradeIsHardFailure = hard, modelName = "DeepSeek-V4.1",
        providerDisplayName = "near.ai", e2eeKeyBound = keyBound, deviceBoundary = "your phone", deviceSubject = "your phone",
        e2eeDegradedReason = failure.line, failure = failure))

    /** iOS's table, word for word, full stop included; final (the maintainer's wording, 2026-12-17). A change here is a change on both platforms. */
    private val sentences = mapOf(
        FailedCheck.NEAR_UNREACHABLE to "couldn't reach near.ai to check this model.",
        FailedCheck.NODE_REFUSED to "near.ai's enclave for this model turned the check away.",
        FailedCheck.NODE_MISROUTED to "near.ai answered the check for a different model.",
        FailedCheck.LISTED_QUOTE to "an enclave on near.ai's list for this model failed its hardware check.",
        FailedCheck.READ_QUOTE to "this model's enclave failed its hardware check.",
        FailedCheck.CODE_MISMATCH to "what this model's enclave runs doesn't match its own record.",
        FailedCheck.GPU_EVIDENCE to "the GPU evidence near.ai sent failed NVIDIA's check.",
        FailedCheck.NONCE to "the enclave's answer wasn't made for this check, so it may be a replay.")

    @Test fun theKindsAreIOSsNineteen() {
        assertEquals(listOf("NEAR_UNREACHABLE", "NODE_REFUSED", "NODE_MISROUTED", "NO_HOST", "KEY_REJECTED", "LIST_NOT_LOADED", "LISTED_QUOTE",
            "LISTED_ENCLAVE", "READ_QUOTE", "CODE_MISMATCH", "NOT_LISTED", "GPU_EVIDENCE", "GATEWAY_CERTIFICATE", "NODE_CERTIFICATE", "NONCE",
            "KEY_NOT_BOUND", "KEY_UNAVAILABLE", "CHECK_UNFINISHED", "SEND_FAILED"), FailedCheck.entries.map { it.name })
    }

    @Test fun theEightKindsWithASentenceSayIOSsAndNoOtherKindHasOne() {
        for (check in FailedCheck.entries) assertEquals("$check", sentences[check], check.sentence)
        assertEquals("the running code couldn't be traced to public source.", FailedCheck.CODE_NOT_TRACED)
    }

    @Test fun theHeaderAndTheStepNameTheSameCheck() {
        // the pair the maintainer saw: a listed enclave failed, and the read report carried no key binding
        val failure = CheckFailure(FailedCheck.LISTED_QUOTE, ListedEnclaveReason.ENCLAVE_FAILED)
        val v = paused(failure, keyBound = null)
        val step = v.everydayLadder.single { it.id == "sealed" }
        assertEquals("sending is blocked. an enclave on near.ai's list for this model failed its hardware check.", v.heroSubtitle)
        assertEquals("an enclave on near.ai's list for this model failed its hardware check.", step.detail)
        assertFalse("the step named another cause than the header", "wasn't available" in step.detail)
    }

    @Test fun everyKindSaysOneSentenceInBothPlaces() {
        for (check in FailedCheck.entries) for (keyBound in listOf(null, false)) {
            val failure = CheckFailure(check, "the ask's own line for $check.")
            val v = paused(failure, keyBound)
            val step = v.everydayLadder.single { it.id == "sealed" }
            assertEquals("$check header", "sending is blocked. ${failure.plain}", v.heroSubtitle)
            // a key that isn't in its quote has the step's own words, which name no other check (the maintainer 2026-12-26)
            assertEquals("$check step", if (keyBound == false) "nothing was sent. your phone couldn't confirm DeepSeek-V4.1's key." else failure.plain, step.detail)
        }
    }

    /** No new sentence for the eleven other kinds: the ask's line, as the sendgate kit pins it, unchanged. */
    @Test fun aKindWithNoSentenceShowsTheAsksOwnLine() {
        for (check in FailedCheck.entries.filter { it !in sentences }) {
            val failure = CheckFailure(check, ReadEnclaveReason.KEY_NOT_BOUND)
            assertEquals("$check", ReadEnclaveReason.KEY_NOT_BOUND, failure.plain)
        }
        assertEquals("the server rejected the request (http 502).", CheckFailure(FailedCheck.SEND_FAILED, "the server rejected the request (http 502).").plain)
    }

    /**
     * beside (1.2.2, where the two lines met; iOS port pending (1.2.2)): an unconfirmed block, and one whose log's check is
     * still out, have ONE wording on every surface (kit sendgate unboundCasesRule). Their kind therefore has no sentence of its own, so the
     * header and the step show the gate's line. CODE_MISMATCH's sentence would say the enclave "doesn't match its own record", which is
     * what an unconfirmed block may not claim. Red on the merge until the kind was chosen: the table still named the line removed.
     */
    @Test fun anUnconfirmedOrCheckingBlockKeepsItsOneWording() {
        for ((line, framing, tail) in listOf(
            Triple(TrustScopeText.UnboundRunning.REASON, BlockFraming.UNCONFIRMED, TrustScopeText.UnboundRunning.HERO_TAIL),
            Triple(TrustScopeText.UnboundRunning.CHECKING_REASON, BlockFraming.CHECKING, TrustScopeText.UnboundRunning.CHECKING_HERO_TAIL))) {
            val check = FailedCheck.ofLine(line)
            assertEquals(line, FailedCheck.CHECK_UNFINISHED, check)
            val failure = CheckFailure(check!!, line)
            assertEquals(line, failure.plain)
            val v = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, degradeIsHardFailure = true,
                modelName = "DeepSeek-V4.1", providerDisplayName = "near.ai", deviceBoundary = "your phone", deviceSubject = "your phone",
                e2eeDegradedReason = line, failure = failure, blockFraming = framing))
            val said = line.removeSuffix(" sending is blocked.")
            assertEquals("$framing header", "sending is blocked. $said $tail", v.heroSubtitle)
            assertEquals("$framing step", said, v.everydayLadder.single { it.id == "sealed" }.detail)
        }
    }

    /** The session's own answer for both listed cases of an unconfirmed block: the one line, under the kind with no sentence. */
    @Test fun aListedEnclavesUnconfirmedMismatchNamesTheOneLine() {
        for (onRead in listOf(true, false)) {
            val s = SendGateRuleTest().also { it.offline() }.listedUnboundRunningMismatch(onReadInstance = onRead)
            assertEquals("read copy $onRead", CheckFailure(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.REASON), s.checkFailure())
        }
    }

    /**
     * beside : when a listed entry fails its own check, the gate names that entry's line and leaves a listed log's
     * unconfirmed running mismatch out (e2eeDegradedReason, countUnconfirmedRunning = false). The kind must follow the same reading, or
     * the unconfirmed mismatch renames the failed check: a listed quote that failed read as the generic listed-enclave kind.
     */
    @Test fun aListedLogsUnconfirmedMismatchDoesNotRenameTheFailedCheck() {
        val s = SendGateRuleTest().also { it.offline() }.listedUnboundRunningMismatch(onReadInstance = false)
        val record = s.attestation!!
        val listed = record.modelCandidates!!
        val other = listed.enclaves.indexOfLast { !record.isReadInstance(it.instanceID) }
        s.attestation = record.copy(modelCandidates = listed.copy(enclaves = listed.enclaves.mapIndexed { i, e ->
            if (i == other) e.copy(result = ModelCandidates.Result.Mismatch(ModelCandidates.Why.QUOTE_INVALID)) else e }))
        assertEquals("precondition: the gate names the entry's own failure", ListedEnclaveReason.ENCLAVE_FAILED, s.e2eeDegradedReason)
        assertEquals(BlockFraming.FAILED, s.blockFraming)
        assertEquals(FailedCheck.LISTED_QUOTE, s.checkFailure()?.check)
    }

    @Test fun everyReasonLineInTheKitHasAKind() {
        val lines = kit.getValue("vectors").jsonArray.mapNotNull { it.jsonObject["reasonLine"]?.jsonPrimitive?.content }.toSet()
        assertTrue("${lines.size} reason lines in the vendored kit", lines.size >= 22)
        val unnamed = lines.filter { FailedCheck.ofLine(it) == null }
        assertEquals("reason lines the gate can give that fall through to the sender's kind", emptyList<String>(), unnamed)
    }

    /** The lines that name one check each. The two that don't ("couldn't reach…", "an enclave near.ai lists… failed") are read off the record below. */
    @Test fun theLinesMapToTheirKinds() {
        assertEquals(FailedCheck.NO_HOST, FailedCheck.ofLine("near.ai lists no confidential host for this model yet."))
        assertEquals(FailedCheck.KEY_REJECTED, FailedCheck.ofLine(TrustScopeText.KeyRejected.REASON))
        assertEquals(FailedCheck.LIST_NOT_LOADED, FailedCheck.ofLine(ListedEnclaveReason.LIST_FAILED))
        assertEquals(FailedCheck.LISTED_ENCLAVE, FailedCheck.ofLine(ListedEnclaveReason.OTHER_KEY))
        assertEquals(FailedCheck.LISTED_ENCLAVE, FailedCheck.ofLine(ListedEnclaveReason.OTHER_KEY_SERVICE))
        assertEquals(FailedCheck.LISTED_ENCLAVE, FailedCheck.ofLine(ListedEnclaveReason.BOOT_LOG))
        assertEquals(FailedCheck.NOT_LISTED, FailedCheck.ofLine(ReadEnclaveReason.NOT_LISTED))
        assertEquals(FailedCheck.READ_QUOTE, FailedCheck.ofLine(ReadEnclaveReason.DCAP))
        assertEquals(FailedCheck.READ_QUOTE, FailedCheck.ofLine(ReadEnclaveReason.QUOTE_FAILED))
        assertEquals(FailedCheck.CODE_MISMATCH, FailedCheck.ofLine(ReadEnclaveReason.CODE))
        assertEquals(FailedCheck.CODE_MISMATCH, FailedCheck.ofLine(NearTrustScope.BOOT_LOG_BROKEN))
        assertEquals(FailedCheck.GPU_EVIDENCE, FailedCheck.ofLine("NVIDIA GPU attestation failed verification."))
        assertEquals(FailedCheck.GATEWAY_CERTIFICATE, FailedCheck.ofLine(GatewayTLSBinding.REASON_LINE))
        assertEquals(FailedCheck.NODE_CERTIFICATE, FailedCheck.ofLine("the model node's tls certificate doesn't match its attestation."))
        assertEquals(FailedCheck.NONCE, FailedCheck.ofLine(ReadEnclaveReason.NONCE))
        assertEquals(FailedCheck.KEY_NOT_BOUND, FailedCheck.ofLine(ReadEnclaveReason.KEY_NOT_BOUND))
        assertEquals(FailedCheck.KEY_UNAVAILABLE, FailedCheck.ofLine("the model's encryption key is unavailable."))
        // a check that couldn't run: a third party didn't answer, or it failed inside teemoon
        for (line in listOf(ConfidentialSession.INTEL_UNREACHABLE, ConfidentialSession.VERIFIER_ERROR, ConfidentialSession.VERIFIER_BROKE,
            NrasVerification.EVIDENCE_ABSENT, "teemoon couldn't finish NVIDIA's GPU check.", GatewayNoEvidence.REASON_LINE,
            "teemoon couldn't check the model node's tls certificate (unreachable).", KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.UNFINISHED),
            TrustScopeText.BOOT_RECORD_MISSING_BANNER, ConfidentialSession.TIER_REASON))
            assertEquals(line, FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(line))
        assertNull("a line the gate doesn't own is the sender's", FailedCheck.ofLine("the server rejected the request (http 502)."))
    }

    /** iOS kind(gpuLeg:): the kind the record kept picks the sentence; none kept reads as unreachable. */
    @Test fun theGpuLegsKindPicksTheSentence() {
        assertEquals(FailedCheck.NODE_REFUSED, FailedCheck.ofGpuLeg(GpuLegFailure.Rejected(403)))
        assertEquals(FailedCheck.NODE_MISROUTED, FailedCheck.ofGpuLeg(GpuLegFailure.Misrouted))
        assertEquals(FailedCheck.NEAR_UNREACHABLE, FailedCheck.ofGpuLeg(GpuLegFailure.Unreachable))
        assertEquals(FailedCheck.NEAR_UNREACHABLE, FailedCheck.ofGpuLeg(null))
    }

    /** iOS kind(candidates:), every mismatch on the read enclave's own entry and on another's. */
    @Test fun aListedEntrysMismatchPicksTheKind() {
        val expected = mapOf(
            ModelCandidates.Why.QUOTE_INVALID to (FailedCheck.READ_QUOTE to FailedCheck.LISTED_QUOTE),
            ModelCandidates.Why.QUOTE_POLICY to (FailedCheck.READ_QUOTE to FailedCheck.LISTED_QUOTE),
            ModelCandidates.Why.KEY_NOT_IN_QUOTE to (FailedCheck.KEY_NOT_BOUND to FailedCheck.LISTED_ENCLAVE),
            ModelCandidates.Why.KEY_DIFFERS to (FailedCheck.KEY_NOT_BOUND to FailedCheck.LISTED_ENCLAVE),
            ModelCandidates.Why.NONCE to (FailedCheck.NONCE to FailedCheck.LISTED_ENCLAVE),
            ModelCandidates.Why.MR_CONFIG to (FailedCheck.CODE_MISMATCH to FailedCheck.LISTED_ENCLAVE),
            ModelCandidates.Why.BOOT_LOG to (FailedCheck.CODE_MISMATCH to FailedCheck.LISTED_ENCLAVE),
            ModelCandidates.Why.KEY_PROVIDER_DIFFERS to (FailedCheck.LISTED_ENCLAVE to FailedCheck.LISTED_ENCLAVE),
            // AMD SEV-SNP: no quote at all names the list; AMD not answering, and a processor teemoon has no floor for, are checks that couldn't run
            ModelCandidates.Why.NO_QUOTE to (FailedCheck.LISTED_ENCLAVE to FailedCheck.LISTED_ENCLAVE),
            ModelCandidates.Why.HARDWARE_UNREACHABLE to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED),
            ModelCandidates.Why.UNKNOWN_CPU to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED),
            // near.ai's verifier could not run on this phone (round 2): a check that couldn't run, never a failed quote
            ModelCandidates.Why.LOCAL_FAULT to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED),
            // near.ai's verifier cannot run on this phone at all (§11): the same, under the phone's own line
            ModelCandidates.Why.ENGINE_UNAVAILABLE to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED),
            // AMD's revocation list outside its window after a fresh fetch (round 4): a check that couldn't finish
            ModelCandidates.Why.REVOCATION_UNCHECKED to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED),
            // AMD's list or a certificate the phone fetched could not be used (security review of, 2026-12-19): couldn't finish
            ModelCandidates.Why.COLLATERAL_UNUSABLE to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED),
            ModelCandidates.Why.HARDWARE_BUSY to (FailedCheck.CHECK_UNFINISHED to FailedCheck.CHECK_UNFINISHED))
        for (why in ModelCandidates.Why.entries) {
            val (read, other) = expected.getValue(why)
            assertEquals("$why on the read enclave's entry", read, FailedCheck.ofListed(why, read = true))
            assertEquals("$why on another entry", other, FailedCheck.ofListed(why, read = false))
        }
    }

    /**
     * The AMD SEV-SNP reasons are the gate's own lines, so each has a kind: never the sender's. A report AMD refuses is a
     * failed hardware quote; AMD's key server not answering and a processor with no firmware floor are checks that couldn't run, and
     * show their own line.
     */
    @Test fun theAmdLinesMapToTheirKinds() {
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ListedEnclaveReason.AMD_UNREACHABLE))
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ListedEnclaveReason.AMD_UNKNOWN_CPU))
        assertEquals(FailedCheck.READ_QUOTE, FailedCheck.ofLine(ListedEnclaveReason.AMD_REPORT_FAILED))
        assertEquals(FailedCheck.LISTED_ENCLAVE, FailedCheck.ofLine(ListedEnclaveReason.NO_TDX_QUOTE))
        // the key-service split among AMD reports has its own line (2026-12-17) and keeps the kind the list's line gave it
        assertEquals(FailedCheck.LISTED_ENCLAVE, FailedCheck.ofLine(ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE))
    }

    private fun snpLeg(auth: SnpAuth, why: ModelCandidates.Why?) = SnpLeg(auth, why, AttestationRecord.preview.modelEd25519PubKey!! + ByteArray(32), null)
    private fun amdSession(record: AttestationRecord) = SendGateRuleTest().also { it.offline() }.baselineSession(record)

    /** On a session: the header and the step read one failure, and it is the AMD cause in both, never "the model's key wasn't available". */
    @Test fun anAmdFailureIsOneCheckInTheHeaderAndTheStep() {
        val cases = listOf(
            Triple(snpLeg(SnpAuth.Unreachable("no response"), ModelCandidates.Why.HARDWARE_UNREACHABLE), FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.AMD_UNREACHABLE),
            // : AMD reached but rate-limiting the chip's certificate: its own line, the same kind, and it blocks
            Triple(snpLeg(SnpAuth.Busy("HTTP 429 from kdsintf.amd.com"), ModelCandidates.Why.HARDWARE_BUSY), FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.AMD_BUSY),
            Triple(snpLeg(SnpAuth.Failed("invalid SNP report signature"), ModelCandidates.Why.QUOTE_INVALID), FailedCheck.READ_QUOTE, ListedEnclaveReason.AMD_REPORT_FAILED),
            Triple(snpLeg(SnpAuth.Failed(SnpReport.UNKNOWN_CPU), ModelCandidates.Why.UNKNOWN_CPU), FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.AMD_UNKNOWN_CPU))
        for ((leg, kind, line) in cases) {
            val s = amdSession(AttestationRecord.preview.copy(modelSnp = leg, modelQuoteVerification = leg.verification, modelIntelQuote = ""))
            val failure = s.checkFailure()
            assertEquals(CheckFailure(kind, line), failure)
            val v = paused(failure!!, keyBound = null)
            assertEquals("$kind header", "sending is blocked. ${failure.plain}", v.heroSubtitle)
            assertEquals("$kind step", failure.plain, v.everydayLadder.single { it.id == "sealed" }.detail)
            assertFalse(Regex("intel|tdx|dcap", RegexOption.IGNORE_CASE).containsMatchIn(failure.plain))
        }
        // a listed AMD entry: the list's line, the list's kind
        val listedDown = ModelCandidates.Listed(listOf(ModelCandidates.Enclave("", "c", "a", null, null, ModelCandidates.Result.Mismatch(ModelCandidates.Why.HARDWARE_UNREACHABLE), snp = SnpAuth.Unreachable("no response"))))
        AttestationRecord.preview.copy(modelCandidates = listedDown).let { record ->
            assertEquals(ListedEnclaveReason.AMD_UNREACHABLE, record.candidatesReason)
            assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofCandidates(record))
            assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(record.candidatesReason!!))
        }
    }

    /** "tried again" compares KINDS: AMD still not answering is the same result; AMD answering and refusing the report is a new reason. */
    @Test fun triedAgainComparesTheAmdKinds() {
        val at = java.time.Instant.ofEpochSecond(1_797_502_080L)
        val down = CheckFailure(FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.AMD_UNREACHABLE)
        val refused = CheckFailure(FailedCheck.READ_QUOTE, ListedEnclaveReason.AMD_REPORT_FAILED)
        assertEquals(ReverifyStatus.Tried(at, null), ReverifyStatus.of(false, false, ReverifyAttempt(at, down), down))
        assertEquals(ReverifyStatus.Tried(at, "this model's enclave failed its hardware check"), ReverifyStatus.of(false, false, ReverifyAttempt(at, down), refused))
        assertEquals(ReverifyStatus.Tried(at, "teemoon couldn't reach AMD to check the hardware"), ReverifyStatus.of(false, false, ReverifyAttempt(at, refused), down))
    }

    private val provider = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)
    private fun session() = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider },
        services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = SealedModels(InMemorySealedModelStore()))
    private fun id(i: Int) = "i$i".toByteArray().joinToString("") { "%02x".format(it) }
    private fun listed(vararg results: ModelCandidates.Result) =
        ModelCandidates.Listed(results.mapIndexed { i, r -> ModelCandidates.Enclave(id(i), "c$i", "a", null, null, r) })

    /** The ask's line is one for all three; the sentence is the kind the record kept. No record at all is near.ai unreachable. */
    @Test fun theUnreachedLineReadsTheKindOffTheRecord() {
        val line = "couldn't reach the attestation server."
        val none = session().apply { attestation = null; attestationFetchFailed = true }
        assertEquals(CheckFailure(FailedCheck.NEAR_UNREACHABLE, line), none.checkFailure())
        val kinds = listOf(null to FailedCheck.NEAR_UNREACHABLE, GpuLegFailure.Unreachable to FailedCheck.NEAR_UNREACHABLE,
            GpuLegFailure.Rejected(401) to FailedCheck.NODE_REFUSED, GpuLegFailure.Misrouted to FailedCheck.NODE_MISROUTED)
        for ((kept, kind) in kinds) {
            val s = session()
            s.attestation = AttestationRecord.preview.copy(modelCandidates = listed(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean),
                modelCandidatesListFailed = false, gpuNodeReport = null, gpuIntelQuote = null, fetchedAt = java.time.Instant.now(), gpuNodeFailure = kept)
            assertEquals("$kept", CheckFailure(kind, line), s.checkFailure())
        }
    }

    /** "an enclave near.ai lists… failed verification." is one line for a quote and for anything else: the first failing entry says which. */
    @Test fun theListedLineReadsTheKindOffTheFirstFailingEntry() {
        fun kindWith(why: ModelCandidates.Why): FailedCheck = FailedCheck.ofCandidates(AttestationRecord.preview.copy(
            modelCandidates = listed(ModelCandidates.Result.Clean, ModelCandidates.Result.Mismatch(why), ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE))))
        assertEquals(FailedCheck.LISTED_QUOTE, kindWith(ModelCandidates.Why.QUOTE_INVALID))
        assertEquals(FailedCheck.LISTED_QUOTE, kindWith(ModelCandidates.Why.QUOTE_POLICY))
        assertEquals(FailedCheck.LISTED_ENCLAVE, kindWith(ModelCandidates.Why.MR_CONFIG))
        assertEquals("no failing entry", FailedCheck.LISTED_ENCLAVE, FailedCheck.ofCandidates(AttestationRecord.preview.copy(modelCandidates = listed(ModelCandidates.Result.Clean))))
        assertEquals("no list", FailedCheck.LISTED_ENCLAVE, FailedCheck.ofCandidates(AttestationRecord.preview.copy(modelCandidates = null)))
    }

    /** Nothing the gate doesn't hold a send for is a failed check: a reply mismatch and untraced code keep their own places on the page. */
    @Test fun withNoReasonLineThereIsNoFailedCheck() {
        val s = session()
        assertNull(s.e2eeDegradedReason)
        assertNull(s.checkFailure())
    }

    /** The everyday code step, when the running code has no trace to public source: iOS's sentence. Never the header's. */
    @Test fun theCodeStepSaysIOSsNotTracedSentence() {
        val v = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, modelName = "GLM-5.1", e2eeKeyBound = true,
            provenanceState = StepState.STUCK, provenanceDetail = "cloud-api: GitHub 404"))
        assertEquals(FailedCheck.CODE_NOT_TRACED, v.everydayLadder.single { it.id == "identity" }.detail)
        assertFalse(v.heroSubtitle, FailedCheck.CODE_NOT_TRACED in v.heroSubtitle)
    }

    /** Without a failure on the input the header gives the hold's own reason, and the step says the same (2026-12-25). */
    @Test fun withNoFailureTheStepSaysTheHoldsReason() {
        val v = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, degradeIsHardFailure = true,
            modelName = "GLM-5.1", e2eeKeyBound = null, e2eeDegradedReason = ListedEnclaveReason.ENCLAVE_FAILED))
        assertEquals("sending is blocked. ${ListedEnclaveReason.ENCLAVE_FAILED}", v.heroSubtitle)
        assertEquals(ListedEnclaveReason.ENCLAVE_FAILED, v.everydayLadder.single { it.id == "sealed" }.detail)
    }
}
