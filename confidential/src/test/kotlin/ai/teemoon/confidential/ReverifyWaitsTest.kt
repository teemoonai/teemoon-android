// ports: teemoonTests (iOS port pending (1.2.2); cause 3: a re-verify ends when no fetch is in flight, and reads its own
//        fetch's answer; TLA+ TeemoonTrust ReverifyDone guarded on ~fetching, ReverifyReadsItsOwnFetch, must-fail rv_reverifyNoWait)
//
// : re-verify kept the old record on screen (keepExisting) and its wait returned as soon as A record was there, which
// was the old one: the alert's re-verify then answered from the verdict it was meant to replace.
package ai.teemoon.confidential

import org.junit.After
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReverifyWaitsTest {
    // : a fallback to a live client fails the test (testFixtures NoNetwork)
    @After fun noNetwork() = NoNetwork.check()
    @Before fun offline() {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
    private val t0: Instant = Instant.now()
    private var fetches = 0
    private var fetch: suspend (String) -> AttestationRecord = { model -> record(model, t0) }

    private fun record(model: String, at: Instant) = AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = at)

    private fun session(scope: CoroutineScope) = ConfidentialSession(scope, { provider }, credentialFor = { "" }, warn = {},
        sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" },
            fetchRecord = { _, _, model, _, _ -> fetches++; fetch(model) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
            now = { t0 }))

    @Test fun theReverifysWaitReadsItsOwnFetch() = runTest {
        val s = session(this); runCurrent()
        assertEquals(t0, s.attestation?.fetchedAt)
        val fresh = t0.plusSeconds(1)
        fetch = { model -> delay(500); record(model, fresh) }
        s.reverify(); runCurrent()
        var read: Instant? = null
        val waiter = launch { s.attestationOutcome(waitingUpToMs = 10_000); read = s.attestation?.fetchedAt }
        runCurrent()
        assertNull("the wait answered while its own fetch was in flight (the old record's verdict)", read)
        advanceTimeBy(600); runCurrent()
        assertEquals(fresh, read)
        waiter.cancel(); s.clearDerivedState(resetCounts = true)
    }

    @Test fun reverifyingHoldsUntilNoFetchIsInFlight() = runTest {
        val s = session(this); runCurrent()
        assertFalse(s.reverifying)
        fetch = { model -> delay(500); record(model, t0.plusSeconds(1)) }
        s.reverify(); runCurrent()
        assertTrue("the re-verify showed no progress while its fetch ran", s.reverifying)
        advanceTimeBy(600); runCurrent()
        assertFalse(s.attestationFetchInFlight)
        assertFalse("the re-verify outlived its fetch", s.reverifying)
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aFailedReverifyEndsAndKeepsTheRecord() = runTest {
        val s = session(this); runCurrent()
        fetch = { _ -> delay(500); throw IOException("unreachable") }
        s.reverify(); runCurrent()
        var done = false
        val waiter = launch { s.attestationOutcome(waitingUpToMs = 10_000); done = true }
        runCurrent()
        assertFalse(done)
        advanceTimeBy(600); runCurrent()
        assertTrue("the wait never saw its fetch fail", done)
        assertFalse(s.reverifying)
        assertTrue(s.attestationFetchFailed)
        assertEquals("a stale key is better than plaintext: the record is kept", t0, s.attestation?.fetchedAt)
        waiter.cancel(); s.clearDerivedState(resetCounts = true)
    }

    @Test fun anOrdinaryRefreshIsNotAReverify() = runTest {
        val s = session(this); runCurrent()
        fetch = { model -> delay(500); record(model, t0.plusSeconds(1)) }
        s.refreshAttestation(keepExisting = true); runCurrent()
        assertTrue(s.attestationFetchInFlight)
        assertFalse(s.reverifying)
        advanceTimeBy(600); s.clearDerivedState(resetCounts = true)
    }

    @Test fun theSendGateIsUnchangedWhileReverifying() = runTest {
        val s = session(this); runCurrent()
        val before = s.sendPolicy
        fetch = { model -> delay(500); record(model, t0.plusSeconds(1)) }
        s.reverify(); runCurrent()
        assertEquals("a re-verify moved the send gate", before, s.sendPolicy)
        advanceTimeBy(600); s.clearDerivedState(resetCounts = true)
    }
}
