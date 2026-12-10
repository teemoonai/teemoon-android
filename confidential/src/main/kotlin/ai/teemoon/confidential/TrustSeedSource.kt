package ai.teemoon.confidential

// Android-only (no Swift source): the one door a seeded launch has into the session's verdict (1.2.0 audit LOW,
// 2026-12-08). iOS's ConfidentialSession.SeededAttestation / UITEST_SEED_ATTESTATION are DEBUG-only and compiled out of
// the store build. Here the session held them as public vars (uiTestSeed, uiTestSeededDegraded,
// uiTestPlantsPendingVerifier, uiTestServices), and with R8 off they and their readers shipped in every release dex after
// 11788f45 took the writers out: one future release writer would have overridden the verdict silently. Now the session
// only READS a TrustSeedSource handed to its constructor. Main holds the read side and [None]; the mutable implementation
// (UiTestTrustSeeds) is app/src/seeding's, compiled into debug and the measured build types only, so a store build has
// no writer and no settable field (NoTrustOverrideFieldsTest; tools/check_release_seeds.py (c) and (e)).

/**
 * What a seeded launch forces on the session. Every member answers "nothing forced" by default, and [None] is what the
 * store build and every test that does not seed pass. After changing what it answers, the writer calls
 * [ConfidentialSession.trustSeedsChanged] so the session drops what a refresh already started.
 */
interface TrustSeedSource {
    /**
     * ConfidentialSession.SeededAttestation (iOS): a FORCED verdict for product E2E only. The trust states a journey has
     * to assert — sending blocked, a reply that didn't check out, E2EE unavailable — need a server that fails in one
     * specific way, so without this door only the happy path was ever walked. It answers attestationState,
     * degradeIsHardFailure and effectiveMismatchCount directly; with [Verdict.suppressLiveAttestation] no real record (so
     * no E2EE peer) can ever land while the verdict still says OK — the fail-closed refusal's forcing state.
     */
    val verdict: Verdict? get() = null

    /**
     * UITEST_SEED_ATTESTATION=degraded (iOS): no fetch, the record stays empty and the fetch reads as failed, so the
     * state is DEGRADED (soft) and the first send asks.
     */
    val seededDegraded: Boolean get() = false

    /**
     * UITEST_SEED_ATTESTATION=verifyingPending (iOS): no fetch, and a TLS verifier handle that never answers is
     * planted on the attested session — the state a provider switch must clear. NVIDIA, 2026-09-12: a cancelled near.ai
     * probe left behind read as "verification still running" on a plain-TLS provider.
     */
    val plantsPendingVerifier: Boolean get() = false

    /**
     * Android-only (SendGlideJankTest): seams that replay a recorded near.ai record, its DCAP answer and its compose files
     * with small delays and no network, so a device test measures the trust work a send starts. Null: the constructor's
     * seams answer.
     */
    val replayServices: ConfidentialSession.Services? get() = null

    data class Verdict(val state: AttestationState, val hardFailure: Boolean = false, val mismatchCount: Int = 0, val suppressLiveAttestation: Boolean = false)

    /** Nothing forced: the store build's only source, and the constructor's default. */
    object None : TrustSeedSource
}
