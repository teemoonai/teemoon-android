// The iPhone's security review of 2026-12-23 (its ConfirmationPastTheHourTests, FetchRefusalAtAdoptionTests, AttestLatencyTests, NearFetchTests),
// asked of Android: each test says which promise it holds. iOS port pending (1.2.2): the iPhone has these under those names.
package ai.teemoon.confidential

import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.ClientBinding
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.VerifiedAttestation
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SendGateReviewTwinsTest {
    init { TestEngine.install() }
    private val rule = SendGateRuleTest()

    @After fun noNetwork() = NoNetwork.check()
    @Before fun offline() {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private val preview = AttestationRecord.preview
    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = preview.model ?: "zai-org/GLM-5.1-FP8")
    private val start: Instant = Instant.parse("2026-12-23T10:00:00Z")
    private var clock: Instant = start
    private var fetches = 0
    private var fetch: suspend () -> AttestationRecord = { record() }
    private var nvidia: suspend (String) -> NrasVerification = { awaitCancellation() }
    private fun record() = preview.copy(providerID = provider.id, model = provider.model, fetchedAt = clock, nvidiaPayload = "{}")

    private fun session(scope: CoroutineScope) = ConfidentialSession(scope, { provider }, credentialFor = { "k" }, warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" }, fetchRecord = { _, _, _, _, _ -> fetches++; fetch() },
            verifyDcap = { awaitCancellation() }, verifyNras = { payload, _ -> nvidia(payload) }, verifyTls = { awaitCancellation() }, now = { clock }))

    /**
     * protects: a check counts for one hour (the maintainer's call, 2026-12-22); past it a message is sealed to the old record only when the person
     * said "send anyway" to that. The answer to the fresh record's still-checking ask was found again under the same key once its refetch was
     * out, so the send left with nothing asked.
     */
    @Test fun theAnswerGivenWithinTheHourIsNotFoundPastIt() = runTest {
        val s = session(backgroundScope); runCurrent()
        for (pending in listOf(true, false)) {
            s.rememberConfirmation(pending)
            assertTrue(s.hasConfirmed(pending))
            assertFalse("nothing about its age was asked", s.ageAccepted(pending))
        }
        clock = start.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1)
        fetch = { awaitCancellation() }
        s.refreshAttestationIfStale(); runCurrent()
        assertTrue("precondition: the refetch is out, and the state asks as the fresh one's did", s.staleRefetchPending && s.sendPending)
        for (pending in listOf(true, false)) assertFalse("$pending", s.hasConfirmed(pending) || s.ageAccepted(pending))
        // the same answer, given now, is this record's past its hour, and lets its turn go on
        s.rememberConfirmation(pending = true)
        assertTrue(s.hasConfirmed(pending = true) && s.ageAccepted(pending = true))
        s.clearDerivedState(resetCounts = true)
    }

    /** protects: "a check ends in a record". A refetch slower than the gap between two sends was started over by each send, and never landed. */
    @Test fun aRefetchThatIsStillOutIsNotStartedOver() = runTest {
        val s = session(backgroundScope); runCurrent()
        assertEquals(1, fetches)
        clock = start.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1)
        val slow = CompletableDeferred<Unit>()
        fetch = { slow.await(); record() }
        repeat(3) { s.refreshAttestationIfStale(); runCurrent() }
        assertEquals("the refetch was started over", 2, fetches)
        slow.complete(Unit); runCurrent()
        assertFalse("it landed", s.heldRecordExpired)
        // the one after it is asked for as before: only one that is out is left alone
        clock = clock.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1)
        s.refreshAttestationIfStale(); runCurrent()
        assertEquals(3, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * protects: the near.ai key and a sealed message go only on a record whose gateway and every listed enclave near.ai's SDK verified (the
     * maintainer's calls, 2026-12-22). What the fetch refused is on the record, and the gate reads it there while Intel is still out for the rest.
     */
    @Test fun whatTheFetchRefusedHoldsTheSendBeforeIntelAnswers() = runTest {
        fun check(outcome: NearSdk.Outcome, dcap: DcapOutcome, why: ModelCandidates.Why) = ReportCheck(null, outcome, dcap, why = why)
        val refused = check(NearSdk.Outcome.HARD, DcapOutcome.OtherCheckFailed("planted"), ModelCandidates.Why.NONCE)
        val unread = check(NearSdk.Outcome.CANT, DcapOutcome.LocalFault("planted"), ModelCandidates.Why.LOCAL_FAULT)
fun listed(c: ReportCheck?) = ModelCandidates.Listed(List(3) { i -> ModelCandidates.Enclave(rule.iid("i$i"), "c", "a", null, null, c?.takeIf { i == 1 }?.let { ModelCandidates.Result.Mismatch(it.why!!) } ?: ModelCandidates.Result.Clean,
            quoteHex = "ab0$i", check = c?.takeIf { i == 1 }) }, "aa")
        val cases = mapOf<String, (AttestationRecord) -> AttestationRecord>(
            "nothing refused" to { it },
            "a gateway the SDK refused" to { it.copy(gatewayCheck = refused) },
            "a gateway report that couldn't be checked" to { it.copy(gatewayCheck = unread) },
            "a listed enclave Intel couldn't be asked about" to { it.copy(modelCandidates = listed(check(NearSdk.Outcome.CANT, DcapOutcome.LocalFault("intel did not answer"), ModelCandidates.Why.HARDWARE_UNREACHABLE))) },
        )
        for ((name, plant) in cases) {
            fetch = { plant(record().let { r -> r.copy(modelCandidates = listed(null), gpuNodeReport = rule.readReport("i0")) }) }
            val s = session(backgroundScope); runCurrent()
            assertNull("precondition: Intel has answered for nothing", s.dcapVerification)
            val nothing = name == "nothing refused"
            assertEquals(name, if (nothing) TrustSendPolicy.ALLOW else TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(name, nothing, s.sendPending && s.attestationState == AttestationState.VERIFYING)
            s.clearDerivedState(resetCounts = true)
        }
    }

    /** protects: a part of a check that was cut off is never "nvidia couldn't be reached" (the maintainer's call, 2026-12-22): a newer fetch for the same place leaves the held record's ask alone. */
    @Test fun aNewerFetchDoesNotEndTheHeldRecordsAsk() = runTest {
        val answer = CompletableDeferred<NrasVerification>()
        nvidia = { answer.await() }
        val s = session(backgroundScope); runCurrent()
        val held = s.attestation
        fetch = { awaitCancellation() }
        s.refreshAttestation(keepExisting = true); runCurrent()
        assertTrue("precondition: a newer fetch is out beside the held record", s.attestationFetchInFlight && s.attestation === held)
        assertNull("no answer is made up", s.gpuAttestation)
        val said = NrasVerification.Failed("nvidia said no")
        answer.complete(said); runCurrent()
        assertTrue("nvidia's own answer lands", s.gpuAttestation?.isHardFailure == true)
        s.clearDerivedState(resetCounts = true)
    }

    // MARK: the fetch

    /** protects: a check ends. One attempt at a report has a limit as a whole: an answer that never comes whole is a failed attempt, asked for again. */
    @Test fun anAnswerThatNeverComesWholeEndsTheAttemptAndIsAskedForAgain() = runTest {
        val near = NearKit.Near { _, _ -> awaitCancellation() }
        val began = testScheduler.currentTime
        assertNull(NearKit.reports().gateway(NearKit.GATEWAY, near.transport(VerifyLeg.Gateway, null)))
        assertEquals(NearReports.ATTEMPTS, near.asks.size)
        assertEquals("three limits and the two waits between", 3 * NearReports.CALL_MS + 3_000, testScheduler.currentTime - began)
    }

    /**
     * protects: the near.ai key goes only to a gateway this phone has verified, by all it checks. The app reads more of the gateway's evidence than
     * the SDK does (its boot log, its TLS key against its quote), and one it refused stayed "verified under an hour ago" for the key.
     */
    @Test fun aGatewayTheAppRefusesNoLongerGetsTheKeyAtOnce() = runBlocking {
        // the SDK's own yes to the recorded report, given again for the same report with another boot log: only teemoon's reading refuses that
        var yes: VerifiedReport? = null
        val reports = NearReports({ SdkEnvironment() }, client = NearKit.asking(), bootClockMs = { 0 }, wallClockMs = { 0 }, verifier = { env ->
            val real = NearKit.Verifier(env, NearKit::intel)
            object : ReportVerifier by real {
                override suspend fun gateway(report: AttestationReport, binding: ClientBinding): VerifiedReport = yes ?: real.gateway(report, binding).also { yes = it }
            }
        })
        var tampered = false
        val near = NearKit.Near(listFirst = true) { ask, _ -> if (ask.leg == "gateway" && tampered) 200 to Json.parseToJsonElement(String(NearKit.gateway.body)).jsonObject.let { JsonObject(it + ("gateway_attestation" to NearKit.otherBootLog(it.getValue("gateway_attestation").jsonObject))) }.toString().toByteArray() else NearKit.answers(ask) }
        assertFalse(NearKit.fetch(near, reports).gatewayEvidenceBroken)
        near.asks.clear(); tampered = true
        val refused = NearKit.fetch(near, reports)
        assertTrue("precondition: the SDK passed it and teemoon didn't", refused.gatewayCheck?.verified != null && refused.gatewayBootLog is BootLogReplay.Mismatch)
        near.asks.clear(); tampered = false
        NearKit.fetch(near, reports)
        assertEquals(listOf("list"), near.legs().filter { it.startsWith("list") })
    }
}
