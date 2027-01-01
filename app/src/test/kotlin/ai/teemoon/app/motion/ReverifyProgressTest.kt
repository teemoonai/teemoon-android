// ports: teemoonTests (iOS port pending (1.2.2); while a user re-verify's fetch runs, the title lock breathes as
//        "verifying" and the trust page's re-verify shows its progress and is disabled; no new strings)
package ai.teemoon.app.motion

import ai.teemoon.app.*
import org.junit.After
import ai.teemoon.confidential.NoNetwork
import ai.teemoon.confidential.ProvenanceService
import java.io.IOException
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.SealedModels
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
class ReverifyProgressTest {
    // A fallback to a live client fails the test (testFixtures NoNetwork)
    @After fun noNetwork() = NoNetwork.check()
    @Before fun offline() {
        NoNetwork.install()
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
    }

    @Test fun theSnapshotCarriesTheReverifyWhileItsFetchRuns() = runTest {
        val t0 = Instant.now()
        val p = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
        var slow = false
        val s = ConfidentialSession(this, { p }, credentialFor = { "" }, warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" },
                fetchRecord = { _, _, model, _, _ -> if (slow) delay(500); AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = t0) },
                verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() }, now = { t0 }))
        runCurrent()
        assertFalse(trustSnapshot(s, p).reverifying)
        slow = true
        s.reverify(); runCurrent()
        assertTrue(trustSnapshot(s, p).reverifying)
        advanceTimeBy(600); runCurrent()
        assertFalse(trustSnapshot(s, p).reverifying)
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun theTitleLockBreathesWhileAReverifyRuns() {
        // the existing "verifying" breath, on every closed lock the title draws for an attested chat
        for (tone in listOf(TrustTone.OK, TrustTone.VERIFYING, TrustTone.FAILED, TrustTone.ADVISORY))
            assertTrue("$tone", TitleLockBreath.of(tone, reverifying = true, sealed = true))
        // a plain chat draws no lock, re-verify or not
        assertFalse(TitleLockBreath.of(TrustTone.NEUTRAL, reverifying = true, sealed = true))
        assertFalse(TitleLockBreath.of(null, reverifying = true, sealed = true))
        // without a re-verify, only verifying breathes (unchanged)
        assertEquals(listOf(false, true, false, false, false),
            listOf(TrustTone.OK, TrustTone.VERIFYING, TrustTone.FAILED, TrustTone.ADVISORY, TrustTone.NEUTRAL).map { TitleLockBreath.of(it, reverifying = false, sealed = true) })
    }

    /** An unsealed advisory chat draws the OPEN lock: a re-verify must never close it, a closed lock claims the seal. */
    @Test fun theOpenLockStaysOpenWhileAReverifyRuns() {
        assertFalse(TitleLockBreath.of(TrustTone.ADVISORY, reverifying = true, sealed = false))
    }
}
