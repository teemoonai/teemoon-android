// One check of near.ai, as the session runs it over the fetch (docs/SDK_ADOPTION.md, step 5): what is asked beside what, what a trip to
// another app does to it, and what a stale saved directory can and can't do. iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import java.io.IOException

class NearCheckTest {
    init { TestEngine.install() }

    private val model = AttestationRecord.preview.model!!
    private val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model)
    private val enclaves = ModelCandidates.Listed(listOf("e1", "e2").map { ModelCandidates.Enclave(it, "c", "a", null, null, ModelCandidates.Result.Clean, nvidiaPayload = "gpu-$it") }, nonce = "n")
    /** A record whose model entry is the list's first: the same GPU evidence, the same nonce. */
    private val record = AttestationRecord.preview.copy(modelCandidates = enclaves, modelNonce = "n", nvidiaPayload = "gpu-e1")
    /** One piece of evidence and no list, so nothing but the checks themselves decides the state. */
    private val plain = AttestationRecord.preview.copy(nvidiaPayload = "gpu-e1")
    private val wentAway = NrasOutcome.Unreachable(TransportStatus.Transport("noResponse"))

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
    }
    @After fun reset() = NearAIModelCatalog.resetTierCache()

    private fun session(scope: CoroutineScope, services: ConfidentialSession.Services) = ConfidentialSession(scope, { near }, services = services, sealedModels = SealedModels(InMemorySealedModelStore()))
    private fun services(fetch: suspend (String) -> AttestationRecord, dcap: suspend (AttestationRecord) -> RecordDcapOutcome = { ok }, nras: suspend (String, String?) -> NrasOutcome = { _, _ -> NrasOutcome.Verified },
                         tls: suspend (String) -> TlsProbeCheck = { TlsProbeCheck(TlsProbeOutcome.Verified) }, saved: String? = null, directory: suspend () -> String? = { HOST }) =
        ConfidentialSession.Services(directBase = { directory() }, savedDirectBase = { saved }, fetchRecord = { _, _, _, _, host -> fetch(host) }, fetchModelLayerManifest = null, verifyManifests = null,
            checkDcap = dcap, checkNras = nras, checkTls = tls, tierDeadlineMs = null, now = { record.fetchedAt })
    private val passed = DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val ok = RecordDcapOutcome(gateway = passed, model = passed)
    private companion object { const val HOST = "https://node.example/v1"; const val MOVED = "https://moved.example/v1" }

    // MARK: NVIDIA

    // protects: verifying is faster: NVIDIA is asked while the reports' own checks run, and each piece of evidence once
    @Test fun nvidiaIsAskedWhenTheListLandsAndOncePerEvidence() = runTest {
        val asked = ArrayList<Pair<String, Long>>(); val checked = CompletableDeferred<Unit>()
        val s = session(backgroundScope, services(fetch = { FetchLinks.current()!!.onList(listOf("gpu-e1", "gpu-e2"), "n"); checked.await(); record },
            nras = { p, _ -> asked += p to testScheduler.currentTime; delay(1_000); NrasOutcome.Verified }))
        s.refreshAttestation(); runCurrent()
        assertEquals("at the list, not at the adopt", listOf("gpu-e1" to 0L, "gpu-e2" to 0L), asked)
        advanceTimeBy(1_100); assertNull("nothing reads an answer before its record", s.gpuAttestation)
        checked.complete(Unit); runCurrent()
        assertEquals(NrasVerification.Verified, s.gpuAttestation)
        assertEquals("the model's entry is one of the list's", 2, asked.size)
    }

    // protects: broken variant sdk_nvidiaInsideVerify: the record, and with it the key, never waits for NVIDIA
    @Test fun aSilentNvidiaHoldsNoRecord() = runTest {
        val s = session(backgroundScope, services(fetch = { FetchLinks.current()!!.onList(listOf("gpu-e1", "gpu-e2"), "n"); plain }, nras = { _, _ -> awaitCancellation() }))
        s.refreshAttestation(); runCurrent()
        assertTrue(s.attestation != null && s.verdictsPending && s.canSeal)
        assertEquals(AttestationState.VERIFYING, s.attestationState)
    }

    // protects: NVIDIA's answer counts only for the evidence AND the nonce of the record that is adopted (security review, 2026-12-23). A list
    // that landed and is not the one adopted (an attempt that ran out of time, asked again with a new nonce) had NVIDIA asked about the same
    // evidence under its own nonce; that answer is nobody's, and the record's evidence is asked about under the record's nonce.
    @Test fun anAnswerForAnotherNonceIsNotTheRecords() = runTest {
        val asked = ArrayList<Pair<String, String?>>()
        val s = session(backgroundScope, services(fetch = { FetchLinks.current()!!.onList(listOf("gpu-e1", "gpu-e2"), "earlier"); record },
            nras = { p, n -> asked += p to n; if (n == "n") NrasOutcome.PayloadNonce else NrasOutcome.Verified }))
        s.refreshAttestation(); runCurrent()
        assertTrue("asked under the record's own nonce: $asked", asked.containsAll(listOf("gpu-e1" to "n", "gpu-e2" to "n")))
        assertEquals("the earlier list's answer stood in for the record's", true, s.gpuAttestation?.isHardFailure)
    }

    /** A check that adopts nothing leaves no answer behind, and the next one asks for itself. */
    @Test fun aFailedFetchsAnswersAreDropped() = runTest {
        var fetches = 0; var running = 0
        val s = session(backgroundScope, services(fetch = { FetchLinks.current()!!.onList(listOf("gpu-e1"), "n"); if (++fetches == 1) throw IOException("offline") else record },
            nras = { _, _ -> running++; try { awaitCancellation() } finally { running-- } }))
        s.refreshAttestation(); runCurrent()
        assertTrue(s.attestationFetchFailed); assertEquals(0, running)
    }

    // MARK: another app in front

    // protects: nine seconds in another app left "nvidia couldn't be reached" until the person re-verified (seen on an emulator, 2026-12-22)
    @Test fun aPartCutOffWhileAwayRunsAgainOnReturnAndReadsCheckingUntilThen() = runTest {
        for (part in listOf("nvidia", "probe", "intel")) {
            var tries = 0
            val down = suspend { tries++; delay(500); tries == 1 }
            val s = session(backgroundScope, when (part) {
                "nvidia" -> services({ plain }, nras = { _, _ -> if (down()) wentAway else NrasOutcome.Verified })
                "probe" -> services({ plain }, tls = { TlsProbeCheck(if (down()) TlsProbeOutcome.RequestFailed else TlsProbeOutcome.Verified, status = TransportStatus.Transport("noResponse")) })
                else -> services({ plain }, dcap = { if (down()) ok.copy(gpu = DcapOutcome.CollateralOutage(PcsStatus(), "timed out")) else ok })
            })
            s.refreshAttestation(); runCurrent()
            s.leftFront(); advanceTimeBy(9_000); runCurrent()
            assertEquals(part, 1, tries); assertTrue("$part: still checking", s.verdictsPending); assertEquals(part, AttestationState.VERIFYING, s.attestationState)
            val kept = s.attestation
            s.cameToFront(); s.refreshOnReturn(); runCurrent()
            assertTrue("$part: checking until it ends", s.verdictsPending)
            advanceTimeBy(600); runCurrent()
            assertEquals("$part: only that part, once", 2, tries); assertTrue("$part: the same record", s.attestation === kept)
            assertFalse(part, s.verdictsPending); assertNull(part, s.e2eeDegradedReason?.takeIf { "couldn't" in it })
        }
    }

    /** The same failure with the app in front all along is what it says; an answer, whatever it says, is never asked for again. */
    @Test fun aPartThatFailedInFrontOrWasAnsweredIsNotAskedAgain() = runTest {
        var tries = 0
        val front = session(backgroundScope, services({ record }, nras = { _, _ -> tries++; wentAway }))
        front.refreshAttestation(); runCurrent()
        assertTrue(front.gpuAttestation is NrasVerification.Inconclusive)
        front.leftFront(); front.cameToFront(); runCurrent()
        assertEquals("one per evidence", 2, tries)
        tries = 0
        val answered = session(backgroundScope, services({ record }, nras = { _, _ -> tries++; delay(100); NrasOutcome.VerdictFail }))
        answered.refreshAttestation(); runCurrent(); answered.leftFront(); advanceTimeBy(200); runCurrent()
        assertTrue(answered.gpuAttestation!!.isHardFailure); assertEquals(2, tries)
    }

    /** The parts inside the fetch: near.ai's list lost while away is asked for again on the return, and the gateway's report is not. */
    @Test fun aListLostWhileAwayIsAskedForAgainInsideTheSameFetch() = runBlocking {
        val front = AppFront(); val lost = AttestAsked()
        val near = NearKit.Near { ask, n -> if (ask.leg == "list" && n < NearReports.ATTEMPTS) { lost.note("lost"); throw IOException("software caused connection abort") } else NearKit.answers(ask) }
        front.left()
        val fetch = async(Dispatchers.Default) { withContext(front) { NearKit.fetch(near) } }
        withTimeout(20_000) { while (lost.count("lost") < NearReports.ATTEMPTS) delay(20) }
        delay(100); assertFalse("the fetch ended while the app was away", fetch.isCompleted)
        front.returned()
        val r = withTimeout(20_000) { fetch.await() }
        assertFalse(r.modelCandidatesListFailed); assertEquals(1, near.count("gateway")); assertEquals(NearReports.ATTEMPTS + 1, near.count("list"))
    }

    // protects: a check counts for one hour from when it was asked, so one the phone slept through never reads as new
    @Test fun aCheckThePhoneSleptThroughIsAsOldAsItsQuestion() = runBlocking {
        val asked = record.fetchedAt; var clock = asked
        val near = NearKit.Near { ask, _ -> if (ask.leg == "list") clock = asked.plusSeconds(7_200); NearKit.answers(ask) }
        val r = AttestationService.fetch(NearKit.GATEWAY, "", NearKit.MODEL, "p", http = near.http, now = { clock }, snp = null, reports = NearKit.reports(), transport = near.transport)
        assertEquals("precondition: the phone slept", asked.plusSeconds(7_200), clock)
        assertEquals(asked, r.fetchedAt)
    }

    // protects: the hour is read on a clock nobody can set back, from when the check was asked
    @Test fun aWallClockSetBackWhileACheckSleepsDoesNotMakeItNew() = runTest {
        for ((sleptS, past) in listOf(60L to false, 7_200L to true)) {
            var wallS = 0L; var bootS = 0L; val answer = record.copy()
            val s = session(backgroundScope, ConfidentialSession.Services(directBase = { HOST }, savedDirectBase = { HOST }, fetchModelLayerManifest = null, verifyManifests = null, tierDeadlineMs = null,
                fetchRecord = { _, _, _, _, _ -> bootS = sleptS; wallS = -7_200; answer }, now = { record.fetchedAt.plusSeconds(wallS) }, bootClockMs = { bootS * 1000 }))
            s.refreshAttestation(); runCurrent()
            assertTrue("precondition: the check landed", s.attestation === answer)
            assertEquals("asleep for $sleptS s", past, s.heldRecordExpired)
        }
    }

    // MARK: the saved directory (section 3.1, wait 3)

    // protects: a check starts at once on the saved directory; a stale one re-aims the node's two parts and never the key
    @Test fun aCheckStartsOnTheSavedDirectoryAndTheNewHostTakesOver() = runTest {
        val directory = CompletableDeferred<String?>(); val fetched = CompletableDeferred<Unit>(); val hosts = ArrayList<String>(); val probed = ArrayList<String>(); val moved = ArrayList<String?>()
        val s = session(backgroundScope, services({ host -> hosts += host; if (hosts.size == 1) { moved += FetchLinks.current()!!.movedHost!!(); fetched.await() }; record },
            tls = { probed += it; TlsProbeCheck(TlsProbeOutcome.Verified) }, saved = HOST, directory = { directory.await() }))
        s.refreshAttestation(); runCurrent()
        assertEquals("nothing waits for the directory", listOf(HOST), hosts); assertEquals(listOf(HOST), probed)
        directory.complete(MOVED); runCurrent()
        assertEquals("the fetch's node part is told", listOf<String?>(MOVED), moved); assertEquals(listOf(HOST, MOVED), probed)
        fetched.complete(Unit); runCurrent()
        assertTrue(s.attestation != null); assertEquals("one fetch", 1, hosts.size)
    }

    /** The directory answering after the adopt asks once more for the record; the same host asks nothing. */
    @Test fun aDirectoryThatMovesAfterTheAdoptRefetchesOnce() = runTest {
        for ((answer, fetches) in listOf(MOVED to 2, HOST to 1, null to 1)) {
            val directory = CompletableDeferred<String?>(); val hosts = ArrayList<String>(); var saved = HOST
            val s = session(backgroundScope, ConfidentialSession.Services(directBase = { directory.await().also { if (it != null) saved = it } }, savedDirectBase = { saved },
                fetchRecord = { _, _, _, _, host -> hosts += host; record }, fetchModelLayerManifest = null, verifyManifests = null, tierDeadlineMs = null, now = { record.fetchedAt }))
            s.refreshAttestation(); runCurrent()
            assertTrue(s.attestation != null)
            directory.complete(answer); runCurrent()
            assertEquals("$answer: $hosts", fetches, hosts.size); assertEquals(answer ?: HOST, hosts.last())
        }
    }

    // protects: broken variant sdk_savedDirectoryBinds: the node's host is asked for the node's report alone, and gives no key
    @Test fun theNodesHostIsNeverAskedForAKey() = runBlocking {
        val near = NearKit.Near { ask, _ -> if (ask.leg == "node") 200 to """{"signing_address":"0xgpu","signing_public_key":"${"ab".repeat(32)}"}""".toByteArray() else if (ask.leg == "list") 503 to ByteArray(0) else NearKit.answers(ask) }
        val r = NearKit.fetch(near, node = NearKit.NODE)
        assertEquals("0xgpu", r.gpuSigningAddress); assertNull(r.modelEd25519PubKey)
        assertTrue(near.asks.filter { it.leg == "node" }.all { "signing_algo=ecdsa" in it.url })
    }
}
