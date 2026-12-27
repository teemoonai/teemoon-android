// protects: "couldn't check is never failed" and "the check runs again by itself" (2026-12-24, an emulator run: AMD's 429 and ten seconds of
// airplane mode both read "verification failed" and stayed so for as long as anyone looked). The block itself never moves: nothing here may send.
package ai.teemoon.confidential

import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CheckAgainTest {
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf(AttestationRecord.preview.model!! to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }
    @After fun down() = NearAIModelCatalog.resetTierCache()

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private var provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = AttestationRecord.preview.model!!)
    private var fetches = 0
    private val clean get() = AttestationRecord.preview.copy(providerID = provider.id, model = provider.model, fetchedAt = Instant.now())
    private var fetch: suspend () -> AttestationRecord = { clean }
    private var gpu: NrasVerification = NrasVerification.Verified
    private var tls: TlsAttestation = TlsAttestation.Verified

    /** AMD's answer about a listed report ([NearReports.failed] makes the same of a real one: SnpReadLegTest). */
    private fun amd(reason: String, wait: Long? = null) = if (reason == "busy") ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.SnpBusy("x"), why = ModelCandidates.Why.HARDWARE_BUSY, retryAfterMs = wait ?: 0)
        else ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.SnpUnreachable("x"), why = ModelCandidates.Why.HARDWARE_UNREACHABLE)
    private fun intel(leg: NearSdk.Leg, reason: String = "unreachable") = NearReports.failed(NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE,
        mapOf("service" to "intel_pcs", "collateral" to "pck_crl", "reason" to reason), isRetryable = true), null, leg)
    private val refused = NearReports.failed(NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED), null, NearSdk.Leg.LISTED)

    /** A record whose list has one entry the SDK answered [check] for. */
    private fun listing(check: ReportCheck): AttestationRecord = clean.copy(gpuNodeReport = SendGateRuleTest().readReport("i0"),
        modelCandidates = ModelCandidates.Listed(List(2) { i -> ModelCandidates.Enclave(SendGateRuleTest().iid("i$i"), "c", "a", null, null,
            if (i == 1) ModelCandidates.Result.Mismatch(check.why!!) else ModelCandidates.Result.Clean, quoteHex = "ab0$i", check = check.takeIf { i == 1 }) }, "aa"))

    /** The same list with no check attached: every quote verifies, and entry [at] has [result]. */
    private fun listed(at: Int, result: ModelCandidates.Result): AttestationRecord = listing(refused).let { r -> r.copy(modelCandidates = (r.modelCandidates as ModelCandidates.Listed).let { l ->
        l.copy(enclaves = l.enclaves.mapIndexed { i, e -> if (i == at) e.copy(result = result, check = null) else e }) }) }

    private fun session(scope: CoroutineScope) = ConfidentialSession(scope, { provider }, credentialFor = { "k" }, sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" }, fetchRecord = { _, _, _, _, _ -> fetches++; fetch() },
            verifyDcap = { r -> RecordDcapVerification(gateway = r.gatewayCheck?.dcap?.verification ?: upToDate, model = upToDate,
                listed = r.modelCandidates?.enclaves.orEmpty().map { it.check?.dcap?.verification ?: upToDate }) },
            verifyNras = { _, _ -> gpu }, verifyTls = { tls }))
    private fun TestScope.checked(record: () -> AttestationRecord): ConfidentialSession { fetches = 0; fetch = { record() }; return session(backgroundScope).also { it.refreshAttestation(); runCurrent(); assertEquals(1, fetches) } }

    private fun assertBlockedNotFailed(what: String, s: ConfidentialSession, names: String) {
        assertEquals(what, TrustSendPolicy.BLOCK, s.sendPolicy)
        s.rememberConfirmation(pending = false)
        assertEquals("$what: a send anyway opened it", TrustSendPolicy.BLOCK, s.sendPolicyAfterConfirmations)
        assertEquals(what, BlockFraming.COULDNT_CHECK, s.blockFraming)
        assertTrue("$what: ${s.e2eeDegradedReason}", names in s.e2eeDegradedReason!!)
        val v = TrustVerdict.make(TrustVerdict.Input(attestationState = s.attestationState, requiresConfirmation = true, degradeIsHardFailure = true,
            e2eeDegradedReason = s.e2eeDegradedReason, failure = s.checkFailure(), sendOffered = false, blockFraming = s.blockFraming))
        assertEquals("couldn't finish the check", v.chipCaption)
        assertTrue(v.heroSubtitle, v.heroSubtitle.startsWith("nothing is sent yet. ") && v.heroSubtitle.split(" is sent ").size == 2)
        assertFalse(v.heroSubtitle, "verif" in v.heroSubtitle)
        assertEquals(AttestationSummary.HeaderSeverity.ADVISORY, AttestationSummary.of(s, provider).headerSeverity)
    }

    @Test fun aServiceThatIsBusyOrOutOfReachBlocksAndIsNamedAndNeverReadsFailed() = runTest {
        assertBlockedNotFailed("AMD busy", checked { listing(amd("busy", 10_000)) }, "AMD's server is busy")
        // AMD's outage is a soft reading that the listed entry turns into the block: the line is the hardware check's
        checked { listing(amd("unreachable")) }.let { s -> assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(BlockFraming.COULDNT_CHECK, s.blockFraming); assertEquals(FailedCheck.CHECK_UNFINISHED, s.checkFailure()!!.check) }
        assertBlockedNotFailed("Intel out of reach for the list", checked { listing(intel(NearSdk.Leg.LISTED)) }, "couldn't reach Intel")
        // airplane mode in the middle of a first check, as it was logged: the gateway's report came, Intel's answer and the list did not
        tls = TlsAttestation.Inconclusive("TLS attestation request failed")
        assertBlockedNotFailed("airplane mode", checked { clean.copy(gatewayCheck = intel(NearSdk.Leg.GATEWAY), modelCandidatesListFailed = true, modelEd25519PubKey = null,
            modelQuoteVerification = null, modelIntelQuote = null, nvidiaPayload = null) }, "couldn't reach Intel")
    }

    @Test fun aRealRefusalStaysFailedAndIsNeverAskedAway() = runTest {
        val evidence = mapOf<String, () -> AttestationRecord>("a listed quote refused" to { listing(refused) }, "a boot log that differs, beside a busy AMD" to { listing(amd("busy", 10_000)).copy(gatewayBootLog = BootLogReplay.Mismatch(BootLogReplay.What.RTMR3)) },
            // Intel and AMD vouch for these: only the comparison with the list speaks against them
            "a listed enclave that answered another nonce" to { listed(1, ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE)) },
            "the enclave that answered is not on the list" to { listed(1, ModelCandidates.Result.Clean).copy(gpuNodeReport = SendGateRuleTest().readReport("i9")) })
        for ((what, record) in evidence) {
            val s = checked(record)
            assertEquals(what, BlockFraming.FAILED, s.blockFraming); assertEquals(what, TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(what, AttestationSummary.HeaderSeverity.FAILED, AttestationSummary.of(s, provider).headerSeverity)
            advanceTimeBy(3_600_000); s.refetchUnavailable(); s.refreshOnReturn(); runCurrent()
            assertEquals("$what: asked again", 1, fetches)
        }
    }

    @Test fun aBusyServiceIsAskedAgainAfterItsWaitAFewTimesThenOnAReturn() = runTest {
        val s = checked { listing(amd("busy", 12_000)) }
        // its own wait, then the back-off, which is longer
        for ((n, wait) in listOf(12_000L, 20_000L, 40_000L).withIndex()) {
            advanceTimeBy(wait - 1); runCurrent(); assertEquals("before its wait was over", n + 1, fetches)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
            advanceTimeBy(1); runCurrent(); assertEquals("after ${wait} ms", n + 2, fetches)
        }
        advanceTimeBy(24 * 3_600_000L); runCurrent()
        assertEquals("three times by itself, no more", 4, fetches)
        s.refreshOnReturn(); runCurrent(); assertEquals("the app came back", 5, fetches)
        // a return while it waits leaves the busy service alone
        s.refreshOnReturn(); s.refetchUnavailable(); runCurrent(); assertEquals(5, fetches)
        fetch = { listing(amd("busy")).copy(modelCandidates = null, gpuNodeReport = null) }
        advanceTimeBy(12_000); runCurrent()
        assertEquals("answered this time", 6, fetches); assertEquals(AttestationState.OK, s.attestationState); assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        advanceTimeBy(3_600_000); s.refetchUnavailable(); runCurrent(); assertEquals("a check that passed is left alone", 6, fetches)
    }

    @Test fun aWaitTooLongIsNotWaitedOutHere() = runTest {
        val s = checked { listing(amd("busy", CheckAgain.LONGEST_MS + 1)) }
        advanceTimeBy(24 * 3_600_000L); runCurrent(); assertEquals(1, fetches)
        s.reverify(); runCurrent(); assertEquals("the person asks", 2, fetches)
    }

    @Test fun theNetworkComingBackAsksAgainAndOnlyThen() = runTest {
        for ((what, u) in mapOf("Intel" to { listing(intel(NearSdk.Leg.LISTED)) }, "AMD" to { listing(amd("timeout")) }, "near.ai's list" to { clean.copy(modelCandidatesListFailed = true) })) {
            val s = checked(u)
            advanceTimeBy(3_600_000 / 2); runCurrent(); assertEquals("$what: on a timer", 1, fetches)
            s.refetchUnavailable(); runCurrent(); assertEquals(what, 2, fetches)
        }
        gpu = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
        val s = checked { clean.copy(nvidiaPayload = "{}") }
        assertEquals("NVIDIA out of reach asks, as before", TrustSendPolicy.CONFIRM, s.sendPolicy)
        s.refetchUnavailable(); runCurrent(); assertEquals(2, fetches)
        gpu = NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT)
        val absent = checked { clean.copy(nvidiaPayload = "{}") }
        absent.refetchUnavailable(); runCurrent(); assertEquals("no network brings what near.ai didn't send", 1, fetches)
    }

    /** The network is back while the check that lost it is still running: that check ends on what it couldn't reach, and nothing else would ask again. */
    @Test fun aReturnDuringTheCheckIsNotLost() = runTest {
        for (ends in listOf<() -> AttestationRecord>({ listing(intel(NearSdk.Leg.LISTED)) }, { throw IOException("no evidence") })) {
            fetches = 0; val slow = CompletableDeferred<Unit>(); fetch = { slow.await(); ends() }
            val s = session(backgroundScope); s.refreshAttestation(); runCurrent()
            s.refetchUnavailable(); runCurrent(); assertEquals("a fetch in flight is not doubled", 1, fetches)
            slow.complete(Unit); fetch = { clean }; runCurrent()
            assertEquals(2, fetches); assertEquals(AttestationState.OK, s.attestationState)
        }
    }

    @Test fun theWaitEndsWithThePlaceAndHoldsWhileTheAppIsAway() = runTest {
        val s = checked { listing(amd("busy", 10_000)) }
        s.leftFront(); advanceTimeBy(600_000); runCurrent(); assertEquals("asked from the background", 1, fetches)
        s.cameToFront(); runCurrent(); assertEquals(2, fetches)
        provider = Provider(id = "p-home", name = "home", endpoint = "http://192.168.1.2:1234/v1", model = "m"); s.refreshAttestation(); runCurrent()
        advanceTimeBy(600_000); runCurrent(); assertEquals("another place was asked about this one's", 2, fetches)
    }

    /** A reply sent while the check was still running, whose check then couldn't be done: "sent while … still being checked" stays true, "failed" would not be. */
    @Test fun aReplysMarkSaysFailedOnlyOfEvidence() = runTest {
        for ((check, outcome) in listOf(amd("busy", 10_000) to "unsettled", refused to "hardFail")) {
            val answer = CompletableDeferred<Unit>(); val settled = ArrayList<String>()
            fetch = { clean }
            val s = ConfidentialSession(backgroundScope, { provider }, sealedModels = SealedModels(InMemorySealedModelStore()), services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" }, fetchRecord = { _, _, _, _, _ -> clean },
                verifyDcap = { answer.await(); RecordDcapVerification(gateway = upToDate, model = check.dcap.verification) }, verifyTls = { TlsAttestation.Verified }))
            s.onRecordSettled = { _, o -> settled += o }
            s.refreshAttestation(); runCurrent()
            assertTrue(s.sentBeforeConfirmedMark(sealed = true) != null)
            answer.complete(Unit); runCurrent()
            assertEquals(listOf(outcome), settled)
        }
    }

    @Test fun whatNoWaitCuresIsNotAWait() {
        assertNull(Unreached.of(listing(NearReports.failed(NearAIException(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE), null, NearSdk.Leg.LISTED)), null, NrasVerification.Verified, TlsAttestation.Verified, noGateway = false))
        assertNull(Unreached.of(clean, RecordDcapVerification(gateway = DcapVerification.Unchecked(ConfidentialSession.VERIFIER_ERROR)), NrasVerification.Verified, TlsAttestation.Inconclusive(NrasVerification.TEEMOON_FAULT), noGateway = false))
        assertEquals(Unreached(10_000), Unreached.of(listing(amd("busy", 10_000)), null, null, null, noGateway = false))
        assertEquals(Unreached(0), Unreached.of(listing(amd("busy")), null, null, null, noGateway = false))
        assertEquals(Unreached(null), Unreached.of(listing(amd("timeout")), null, null, null, noGateway = false))
    }
}
