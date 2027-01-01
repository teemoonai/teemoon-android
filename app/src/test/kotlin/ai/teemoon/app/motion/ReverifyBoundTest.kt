// ports: teemoonTests (iOS port pending (1.2.2); a re-verify waits for the fetch it started
//        before it shows a verdict, a switch's fetch included, bounded only by that fetch's own timeouts, with its progress showing)
//
// iOS leads the logic. Android capped the alert's re-verify at 10 s (afterReverify's attestationOutcome(10_000)),
// so a fetch still running at 10 s — near.ai slow or down: its legs' own timeouts and retries run to about a minute — was answered from the
// record the re-verify was meant to replace. The clock here is the test scheduler's, so a deadline on it is reached as it would be on device.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.NoNetwork
import ai.teemoon.confidential.ProvenanceService
import ai.teemoon.confidential.SealedModels
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// Robolectric, not plain JUnit: the first touch of ProvenanceService builds its live default client, and in a JVM where a Robolectric
// test ran before (the whole :app suite) OkHttp takes the Android platform, whose classes a plain test doesn't have: the six tests of
// these two classes failed with NoClassDefFoundError (conscrypt TrustManagerImpl) in the full run while passing alone.
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class)
class ReverifyBoundTest {
    @Before fun offline() {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }
    @After fun down() { Dispatchers.resetMain(); NoNetwork.check() }

    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
    private val t0: Instant = Instant.parse("2026-12-15T12:00:00Z")
    private var fetch: suspend (String) -> AttestationRecord = { model -> record(model, t0) }
    private fun record(model: String, at: Instant) = AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = at)

    private fun TestScope.session() = ConfidentialSession(this, { provider }, credentialFor = { "" }, warn = {},
        sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" },
            fetchRecord = { _, _, model, _, _ -> fetch(model) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
            // the session's clock is the scheduler's: a 10 s deadline on it passes when 10 s of virtual time do
            now = { t0.plusMillis(testScheduler.currentTime) }))

    private fun TestScope.vm(s: ConfidentialSession): ChatViewModel {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        return ChatViewModel(provider = { provider }, credential = { "" }, session = s,
            makeTransport = { _, _, _, _ -> throw AssertionError("a re-verify's wait sends nothing") })
    }

    @Test fun aReverifyWhoseFetchOutlastsTenSecondsShowsNoVerdictUntilItEnds() = runTest {
        val s = session(); runCurrent()
        val vm = vm(s)
        val fresh = t0.plusSeconds(40)
        fetch = { model -> delay(40_000); record(model, fresh) }   // near.ai slow: the legs' own timeouts, not a cap of ours
        val captured = vm.reverifyCapture()
        s.reverify(); runCurrent()
        var answered = false
        val waiter = launch { vm.afterReverify(wasHardBlock = false, captured = captured); answered = true }
        advanceTimeBy(10_500); runCurrent()
        assertFalse("the re-verify showed a verdict at 10 s while its own fetch was still running", answered)
        assertTrue("the re-verify's progress stopped showing before its fetch ended", s.reverifying)
        advanceTimeBy(20_000); runCurrent()
        assertFalse("answered at 30 s, before its fetch ended", answered)
        advanceTimeBy(10_000); runCurrent()
        assertTrue("the wait never saw its fetch end", answered)
        assertFalse(s.reverifying)
        assertEquals("the verdict is the re-verify's own record", fresh, s.attestation?.fetchedAt)
        waiter.cancel(); s.clearDerivedState(resetCounts = true)
    }

    /**
     * The alert's "retry check" joins a fetch already in flight for this chat rather than starting a second
     * (ConfidentialSession.retryVerification). It waits for that fetch the same way, and its progress shows the same way.
     */
    @Test fun aRetryThatJoinsAFetchInFlightWaitsForItAndShowsItsProgress() = runTest {
        val s = session(); runCurrent()
        val vm = vm(s)
        val fresh = t0.plusSeconds(40)
        fetch = { model -> delay(40_000); record(model, fresh) }
        s.refreshAttestation(keepExisting = true); runCurrent()   // a return's or a staleness refetch, not a re-verify
        assertFalse(s.reverifying)
        val captured = vm.reverifyCapture()
        s.retryVerification(); runCurrent()
        assertTrue("the retry joined the fetch in flight but showed no progress", s.reverifying)
        var answered = false
        val waiter = launch { vm.afterReverify(wasHardBlock = false, captured = captured); answered = true }
        advanceTimeBy(30_000); runCurrent()
        assertFalse(answered)
        assertTrue(s.reverifying)
        advanceTimeBy(11_000); runCurrent()
        assertTrue(answered)
        assertFalse(s.reverifying)
        assertEquals(fresh, s.attestation?.fetchedAt)
        waiter.cancel(); s.clearDerivedState(resetCounts = true)
    }

    @Test fun aReverifyWhoseFetchFailsLateAnswersWhenItFails() = runTest {
        val s = session(); runCurrent()
        val vm = vm(s)
        fetch = { _ -> delay(55_000); throw IOException("near.ai down: every leg ran out its timeouts") }
        val captured = vm.reverifyCapture()
        s.reverify(); runCurrent()
        var answered = false
        val waiter = launch { vm.afterReverify(wasHardBlock = false, captured = captured); answered = true }
        advanceTimeBy(54_000); runCurrent()
        assertFalse("answered before the failing fetch ended", answered)
        assertTrue(s.reverifying)
        advanceTimeBy(2_000); runCurrent()
        assertTrue(answered)
        assertTrue(s.attestationFetchFailed)
        assertEquals("a stale key is better than plaintext: the record is kept", t0, s.attestation?.fetchedAt)
        waiter.cancel(); s.clearDerivedState(resetCounts = true)
    }
}
