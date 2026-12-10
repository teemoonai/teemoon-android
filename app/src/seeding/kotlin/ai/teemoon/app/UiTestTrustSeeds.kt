package ai.teemoon.app

// Android-only (no Swift source): the mutable side of the session's trust seeds (TrustSeedSource), moved out of
// ConfidentialSession for the 1.2.0 audit's LOW (2026-12-08). iOS's SeededAttestation is DEBUG-only; this source set is
// Android's DEBUG, so a store build compiles neither this object nor anything that writes a seed
// (tools/check_release_seeds.py (c) and (e) read that from the APK / AAB).

import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.TrustSeedSource

/**
 * What a seeded launch forces on the session: LaunchSeeding writes it after `uiTestReset`, TrustReplaySeeding its
 * replayed seams, then `session.trustSeedsChanged()`. The process's one AppState reads it through LaunchSeeding.trustSeeds.
 */
object UiTestTrustSeeds : TrustSeedSource {
    @Volatile override var verdict: TrustSeedSource.Verdict? = null
    @Volatile override var seededDegraded = false
    @Volatile override var plantsPendingVerifier = false
    @Volatile override var replayServices: ConfidentialSession.Services? = null

    /** A seeded launch starts from nothing: the last journey's seeds never answer the next. */
    fun clear() { verdict = null; seededDegraded = false; plantsPendingVerifier = false; replayServices = null }

    /**
     * UITEST_SEED_ATTESTATION's values, as iOS reads them ("degraded" and "verifyingPending" keep their own doors:
     * [seededDegraded], [plantsPendingVerifier]). Any other value forces nothing.
     */
    fun verdictOf(raw: String?): TrustSeedSource.Verdict? = when (raw) {
        "ok" -> TrustSeedSource.Verdict(AttestationState.OK)
        "verifying" -> TrustSeedSource.Verdict(AttestationState.VERIFYING)
        "hardFailure" -> TrustSeedSource.Verdict(AttestationState.DEGRADED, hardFailure = true)
        "none" -> TrustSeedSource.Verdict(AttestationState.NONE)
        "mismatch" -> TrustSeedSource.Verdict(AttestationState.OK, mismatchCount = 1)
        "e2eeUnavailable" -> TrustSeedSource.Verdict(AttestationState.OK, suppressLiveAttestation = true)
        else -> null
    }
}
