package ai.teemoon.app

// Android-only (no Swift source): the seeding source set's trust seeds (UiTestTrustSeeds), which the session reads only
// through TrustSeedSource since the 1.2.0 audit's LOW (2026-12-08). The debug unit tests compile src/seeding.

import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.SealedModelStore
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TrustSeedSource
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiTestTrustSeedsTest {
    @After fun clear() = UiTestTrustSeeds.clear()

    @Test fun theSeedValuesMapAsIosReadsThem() {
        assertEquals(TrustSeedSource.Verdict(AttestationState.DEGRADED, hardFailure = true), UiTestTrustSeeds.verdictOf("hardFailure"))
        assertEquals(TrustSeedSource.Verdict(AttestationState.OK, mismatchCount = 1), UiTestTrustSeeds.verdictOf("mismatch"))
        assertEquals(TrustSeedSource.Verdict(AttestationState.OK, suppressLiveAttestation = true), UiTestTrustSeeds.verdictOf("e2eeUnavailable"))
        assertNull(UiTestTrustSeeds.verdictOf("degraded"))   // its own door, seededDegraded
        assertNull(UiTestTrustSeeds.verdictOf("anything-else"))
    }

    /** The seeding build's session answers what the seeds force, and clearing them gives the real computation back. */
    @Test fun aSessionOnTheSeedsAnswersTheForcedVerdict() {
        val store = object : SealedModelStore { override fun read(): Set<String>? = null; override fun write(ids: Set<String>?) {} }
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { null as Provider? },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = SealedModels(store), trustSeeds = LaunchSeeding.trustSeeds)
        UiTestTrustSeeds.verdict = UiTestTrustSeeds.verdictOf("hardFailure"); s.trustSeedsChanged()
        assertEquals(AttestationState.DEGRADED, s.attestationState); assertEquals(true, s.degradeIsHardFailure)
        UiTestTrustSeeds.clear(); s.uiTestReset()
        assertEquals(AttestationState.NONE, s.attestationState)
    }
}
