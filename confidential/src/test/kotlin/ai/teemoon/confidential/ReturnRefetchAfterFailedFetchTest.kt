// ports: teemoonTests (iOS port pending (1.2.2); an existing test; cause 4: on return (foreground or network) a failed latest fetch is asked
//        again, cached record or not; a key near.ai rejected waits out its 60 s interval; nothing stacks on a fetch in flight.
//        TLA+ TeemoonTrust Return, RefetchAfterFailedFetch, must-fail rv_returnKeepsFailed)
//
// : a refetch that failed beside a still-fresh record (still in its age) was never asked again on return: the record
// was not stale, and the failed-fetch rule only acted with no record, so "couldn't reach the attestation server" stayed.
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReturnRefetchAfterFailedFetchTest {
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
    private var clock: Instant = Instant.now()
    private var fetches = 0
    private var fetch: suspend (String) -> AttestationRecord = { model -> AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }

    private fun session(scope: CoroutineScope) = ConfidentialSession(scope, { provider }, credentialFor = { "k" }, warn = {},
        sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" },
            fetchRecord = { _, _, model, _, _ -> fetches++; fetch(model) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
            now = { clock }))

    /** A fresh record, then a refetch that failed beside it. */
    private fun failedBesideARecord(s: ConfidentialSession, failure: Exception) {
        fetch = { throw failure }
        s.refreshAttestation(keepExisting = true)
    }

    @Test fun aFailedFetchBesideAFreshRecordIsAskedAgainOnReturn() = runTest {
        val s = session(this); runCurrent()
        failedBesideARecord(s, IOException("unreachable")); runCurrent()
        assertNotNull("the record is kept beside the failure", s.attestation); assertTrue(s.attestationFetchFailed)
        assertEquals(2, fetches)
        fetch = { model -> AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }
        s.refreshOnReturn(); runCurrent()
        assertEquals("the return left the failed fetch standing", 3, fetches)
        assertFalse(s.attestationFetchFailed)
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aFailedFetchBesideAFreshRecordIsAskedAgainWhenTheNetworkReturns() = runTest {
        val s = session(this); runCurrent()
        failedBesideARecord(s, IOException("unreachable")); runCurrent()
        fetch = { model -> AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }
        s.refetchUnavailable(); runCurrent()
        assertEquals(3, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aRejectedKeyWaitsOutItsInterval() = runTest {
        val s = session(this); runCurrent()
        failedBesideARecord(s, AttestationKeyRejected(401)); runCurrent()
        assertEquals(2, fetches)
        clock = clock.plusSeconds(10)
        s.refreshOnReturn(); runCurrent()
        s.refetchUnavailable(); runCurrent()
        assertEquals("the same key gets the same answer: not asked again within the interval", 2, fetches)
        clock = clock.plusSeconds(ConfidentialSession.ATTESTATION_RETRY_INTERVAL_SECONDS)
        s.refreshOnReturn(); runCurrent()
        assertEquals(3, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun nothingStacksOnAFetchInFlight() = runTest {
        val s = session(this); runCurrent()
        failedBesideARecord(s, IOException("unreachable")); runCurrent()
        fetch = { model -> delay(500); AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }
        s.refreshOnReturn(); runCurrent()
        assertEquals(3, fetches)
        s.refreshOnReturn(); s.refetchUnavailable(); runCurrent()
        assertEquals("a second return stacked a fetch on the one in flight", 3, fetches)
        advanceTimeBy(600); runCurrent()
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aFreshRecordWhoseLastFetchPassedIsLeftAlone() = runTest {
        val s = session(this); runCurrent()
        s.refreshOnReturn(); s.refetchUnavailable(); runCurrent()
        assertEquals(1, fetches)
        s.clearDerivedState(resetCounts = true)
    }
}
