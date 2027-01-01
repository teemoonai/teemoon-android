// ports: teemoon/Confidential/ConfidentialSession.swift (iOS v1.3.2; 1.2.1 audit FIX 2: chatPathTrace; android-only chatPathWalking)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS v1.3.2; adopt() clears a recorded unsealed turn's block and reason, never a turn in flight)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; readNodeUnreachedAsks; a read report that never came degrades softly, reads "couldn't reach the attestation server.", binds nothing and blocks)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift, +Verifiers.swift, ConfidentialSession.swift (iOS v1.3.2)
//        (refreshOnReturn; the TLS probe started beside the fetch, taken at adopt for its own attempt)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS port pending (1.2.2); the directory reload on a user re-verify or a
//        record with no GPU-node report; cause 4: a failed latest fetch is asked again on return)
// ports: teemoon/Confidential/ConfidentialSession.swift (iOS port pending (1.2.2); reverifying; a re-verify
//        waits for its own fetch, a switch's included, bounded by that fetch's timeouts: reverifyOutcome)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift, ConfidentialSession.swift (iOS port pending (1.2.2); adopt() takes a failed reply off the lock,
//        clearedMismatchCount, sessionMismatchTotal; a switch zeroes both)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS v1.3.2; kit sendgate 0.9.1: refetchBeforeAsk, the composer's refetch before its confirm/block ask; here refetchFailedBeforeAsk)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift, ConfidentialSession.swift (iOS v1.3.2; 1.1.2, kit sendgate 0.9.0 sendRefetch: sendRefetches; an unavailable failure is asked again at once, only keyRejected waits out the interval; e2eeKey ends when the fetch fails).
// 1.2.2 (kit sendgate 0.9.11): follows the iOS repo, an earlier commit AS ITS ANDROID HANDOFF NOTE DESCRIBES IT; the Swift was not read here. The known mismatch is
//        stored and loaded before the first gate read (KnownMismatches.kt), blocks with no record, ends only on evidence as strong as the finding, is worded by the log that found it,
//        and outranks the tier-downgrade ask; android-only: noteFetched and the adopt-time settle (Android and L4). No port sha is claimed (ports.json note).
// 1.2.2 (kit sendgate 0.9.10): follows teemoon/Confidential/ConfidentialSession+Verdict.swift, +Verifiers.swift at the iOS repo, an earlier commit AS ITS ANDROID HANDOFF NOTE
//        DESCRIBES THEM; the Swift was not read here. blockFraming (failed / unconfirmed / checking), the one value every surface words a block from; a running-file or recipe
//        mismatch already found stays a hard block across a refresh until a fresh comparison matches (knownRunning, the recipe's kept mismatch). No port sha is claimed (ports.json note).
// 1.2.2 (kit sendgate 0.9.9): follows teemoon/Confidential/ConfidentialSession+Verdict.swift at the iOS repo, an earlier commit AS ITS ANDROID HANDOFF NOTE DESCRIBES IT; the Swift
//        was not read here. blockIsUnconfirmedEvidence: degradeIsHardFailure with an unbound log's running mismatch counted, and false without it; the compose pass fetches a
//        not-bound log's files too. No port sha is claimed: ports.json carries this as a note until the Swift at 901bed6 is read and the pair is bumped.
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.2 final wording: an unnamed or unlisted read enclave reads ReadEnclaveReason.NOT_LISTED; readScopeReason's boot absent is NearTrustScope.hardBreakReason)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.2: instance ids from the replayed boot log; an unnamed or unlisted read enclave reads its line before the listed lines)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift, +Verifiers.swift (iOS v1.3.2; 1.1.2: the read enclave's listed copy reads its own line for every check)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.2: the read enclave must be one near.ai lists, else block)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.2: every reason line about the read enclave's listed copy is the read enclave's own, one rule: readScopeReason)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.2: the read enclave's own boot log absent blocks; listedScopeBroken drops its own boot-absent clause)
// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS v1.3.2; 1.1.2: retryVerification rides a refetch already in flight)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.2: a listed copy of the read enclave with no boot log names the read enclave's boot line)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift, +Verifiers.swift, ConfidentialSession.swift, KeyCustodyCopy.swift, ModelCandidates.swift (iOS v1.3.2; 1.1.2: the send gate is the near.ai SDK's rule; provenance, the running comparison's outages, cap and budget are information only)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.1 audit integ read item 8: e2eeDegradedReason: the stale-unrefreshable record is named right after the missing-attestation guard, before every other cause)
// ports: teemoon/Confidential/RunningPairCheck.swift + TrustScope.swift (iOS v1.3.2; 1.1.1 audit cut review item 3: verifyComposeFiles gives each action log one FetchBudget)
// ports: teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; 1.1.1 audit integ read item 5: verifyDCAP never throws: a verifier that throws leaves every quote, the listed ones too, unchecked)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.1 audit integ read item 3: e2eeDegradedReason: teemoon-fault lines (GPU, TLS), no-evidence, listed verdicts, the GPU own, the TLS own, in iOS order)
// ports: teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; a listed NVIDIA couldn't-check is ListedInconclusive)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; a listed enclave's unchecked DCAP reads the A7 unfinished line; an unchecked read leg keeps the Intel line)
// ports: teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; a listed NVIDIA rejection is ListedFailed(nvidia))
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; enclaveListFailedAsks)
// ports: teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; a listed enclave's NVIDIA rejection is recorded as the A10 line)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; e2eeDegradedReason names a listed enclave's DCAP, NVIDIA, action-log, boot-log and list failures; the read enclave keeps its own lines)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; 1.1.1: a model key with no readable quote is a hard failure; its reason is the unbound-key line)
//        teemoon/Confidential/ConfidentialSession.swift (iOS v1.3.2; e2eeKey and attestationOutcome poll to their deadline)
//        teemoon/Confidential/ConfidentialSession.swift, +Verdict.swift, +Refresh.swift (iOS v1.3.2; S30: sendPending, pendingKind,
//        provenancePending, staleRefetchPending, provenanceUncheckedAsks, chipState, the pending confirm reasons)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2)
//        teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS v1.3.2; adopt: the record and its verifiers in one step)
//        teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; a sealed session reads VERIFYING until provenance settles)
//        teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; provenanceSettled, with a run token)
//        teemoon/Confidential/ConfidentialSession.swift (iOS v1.3.2; verdictsPending / settleVerifiers / abandonTurn; prepareTurn settles)
//        teemoon/Confidential/ConfidentialSession.swift (iOS v1.3.2; verdictsPending is attested-only)
//        teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS v1.3.2; clearDerivedState drops the verifier handles)
//        teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS v1.3.2; directHostMissing; a failed fetch retried once a minute)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; e2eeDegradedReason names the directory)
//        teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; an inconclusive pass keeps the last verdict)
//        TEEContext / prepareTurn / finishTurn / canSeal are here since the E2EE row landed; NOT here:
//        the Xcode-preview / -DesignTour process flags. The UITEST_SEED_ATTESTATION door is read here, through the
//        constructor's [TrustSeedSource] (seededDegraded for "degraded", plantsPendingVerifier for "verifyingPending",
//        f2fb40b); its only writer is UiTestTrustSeeds in app/src/seeding (1.2.0 audit, 2026-12-08: no settable field ships).
//        teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; verifyGpu checks every listed enclave's GPU evidence)
//        teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.3.2; the listed scopes resolve their chat path against record.gpuNodeHost)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift, +Verifiers.swift, ConfidentialSession.swift (iOS v1.3.2; listedNearScopes, listedScopeBroken, listedScopeEvidenceAbsent)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; C3a: candidatesBroken degrades and is hard; modelCandidatesListFailed asks)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; incidentWarning, incidentKnownImages: ConfidentialSessionIncidentWarning.kt; state only, nothing renders it)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; + d2d70d45: sendPolicy's downgrade guard first; rememberConfirmation accepts it; hasConfirmed false while owed; see TierDowngrade.kt)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; iOS release/1.1.1; in 1.2.0: rule 7, attestationState and e2eeDegradedReason read gatewayUnchecked)
//        teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.3.2; gatewayEvidenceBroken); ConfidentialSession.swift, +Refresh.swift (iOS v1.3.2; recordNeedsRefetch, gatewayPinRefused)
//        teemoon/Confidential/ConfidentialSession.swift, +Refresh.swift, +Verifiers.swift, TrustVerdict.swift (iOS v1.3.2; verifyValues per context,
//        each verifier's typed outcome beside its verdict, the fetch's leg log, rememberIfPassing; display only, the verdict section never reads them)
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

/**
 * The attested, end-to-end-encrypted inference session — the app's core
 * concept, as one type. Owns the attestation lifecycle for the active
 * provider, the E2EE availability state machine, and the per-session
 * verification history. What that state *means* is the verdict section
 * below; fetch is the refresh section; the four post-fetch checks are the
 * verifiers section.
 *
 * A main-scope state holder: mutate and read it from one thread (the UI's),
 * and give it that thread's [scope]. Every service it calls out to is a seam
 * on [Services], so the session runs offline in tests and degrades honestly
 * where a service is not ported yet.
 */
class ConfidentialSession(
    private val scope: CoroutineScope,
    /** ProviderStore.activeProvider — the store itself waits on credentials. */
    private val activeProviderSource: () -> Provider?,
    /** ProviderStore.credential(for:). */
    private val credentialFor: (Provider) -> String = { "" },
    services: Services = Services(),
    /** Where iOS writes its log lines. */
    private val warn: (String) -> Unit = {},
    /** near.ai models a request went out sealed to (item 1, TIER_DOWNGRADE.md). */
    val sealedModels: SealedModels,
    /**
     * What a seeded launch forces (TrustSeedSource): read here, never set here. The store build passes [TrustSeedSource.None]
     * (AppState, through src/seedingOff's LaunchSeeding); only src/seeding has a writer. 1.2.0 audit, 2026-12-08.
     */
    private val trustSeeds: TrustSeedSource = TrustSeedSource.None,
    /** The re-verify card's last passing records (docs/REVERIFY.md); null when not wired (tests, previews). Display only. */
    private val lastPassingStore: LastPassingStore? = null,
    /** Places held after a wrong reply signature; the transport's own gate reads the same ones. */
    val signatureHolds: SignatureHolds = SignatureHolds.shared,
) {
    private val baseServices = services

    /**
     * Whether the app is in front ([AppFront]): a part of a check cut off while it was away runs once more on the return, for the same
     * record, and reads "checking" until then. The activity calls these on stop and start.
     */
    private val front = AppFront()
    fun leftFront() = front.left()
    fun cameToFront() = front.returned()

    /** The seams in use: the constructor's, or the seeds' replay (TrustSeedSource.replayServices) while a seeded launch replays a recorded record. */
    private val services: Services get() = trustSeeds.replayServices ?: baseServices

    /**
     * The network and verification seams. A null verifier means the service is
     * NOT WIRED (tests, and AppState before the services land): its result stays pending (null), and a missing attestation
     * fetch fails CLOSED — the record never lands, so the state reads
     * degraded rather than inventing a verdict.
     */
    class Services(
        /** near.ai's live /endpoints directory — `EndpointDirectory.shared.directBase(forModel:)`. */
        val directBase: suspend (model: String) -> String? = { NearAIModelCatalog.endpointDirectory.directBase(it) },
        /**
         * near.ai's directory asked again now (`EndpointDirectory.reload`), before a user re-verify's fetch or one that
         * replaces a record with no GPU-node report. Null: not wired (tests, previews); the app passes the shared directory's.
         */
        val reloadDirectory: (suspend () -> Unit)? = null,
        /** Whether near.ai's directory didn't answer and no older copy of it is here (`EndpointDirectory.unreached`): "no host" then says nothing of the model. */
        val directoryUnreached: () -> Boolean = { false },
        /** The directory asked again at once, for a check that replaces one it ended (`EndpointDirectory.reload(now)`): a tap on send, a return to the app. */
        val askDirectoryNow: (suspend () -> Unit)? = null,
        /** `AttestationService.fetch(baseURL:apiKey:model:providerID:gpuNodeURL:)`. */
        val fetchRecord: (suspend (baseUrl: String, apiKey: String, model: String, providerID: String, gpuNodeUrl: String) -> AttestationRecord)? = AttestationService.recordFetcher(),
        /** `ProvenanceService.fetchModelLayerManifest(path:commit:expectedSHA256:)`. */
        val fetchModelLayerManifest: (suspend (path: String, commit: String, expectedSha256: String) -> ModelLayerFetch)? = { path, commit, sha -> ProvenanceService.default.fetchModelLayerManifest(path, commit, sha) },
        /** `ProvenanceService.verifyManifests` over (host, manifest) pairs. */
        val verifyManifests: (suspend (List<Pair<String, String>>) -> ManifestProvenance)? = { ProvenanceService.default.verifyManifests(it) },
        /** `PlaintextExposure.scoped(_:toModel:)`. */
        val scopeManifest: (inner: String, model: String?) -> String = { inner, model -> PlaintextExposure.scoped(inner, model) },
        /** `ModelArtifact.parse(fromComposeYAML:servingModel:)`. */
        val parseArtifact: (yaml: String, model: String?) -> ModelArtifact? = { yaml, model -> ModelArtifact.parse(yaml, model) },
        /** `DCAPService.verify(record:)`. */
        val verifyDcap: (suspend (AttestationRecord) -> RecordDcapVerification)? = null,
        /** `NRASService.verify(payloadJSON:expectedNonceHex:)`. */
        val verifyNras: (suspend (payloadJson: String, expectedNonceHex: String?) -> NrasVerification)? = null,
        /** `TLSAttestationVerifier.verify(directBaseURL:)`. */
        val verifyTls: (suspend (directBaseUrl: String) -> TlsAttestation)? = null,
        /**
         * The typed seams (part 2, iOS `check`): `DCAPService.check(record:)`, `NRASService.check`, `TLSAttestationVerifier.check`.
         * When set they replace the matching `verify*` seam; the session reads each one's `verification` for the verdict, exactly the
         * verdict `verify*` gives, and keeps the outcome in [verifyValues] for display only.
         */
        val checkDcap: (suspend (AttestationRecord) -> RecordDcapOutcome)? = null,
        val checkNras: (suspend (payloadJson: String, expectedNonceHex: String?) -> NrasOutcome)? = null,
        val checkTls: (suspend (directBaseUrl: String) -> TlsProbeCheck)? = null,
        /** What near.ai's SDK last said of each check, for the trust page alone. Null: not wired (tests, previews). */
        val nearFailures: NearFailureLog? = null,
        /** Previews and capture harnesses must not fetch (iOS reads process flags; here the host says so). */
        val skipLiveAttestation: Boolean = false,
        val now: () -> Instant = { Instant.now() },
        /**
         * The boot clock a record's age is also read on (docs/SDK_ADOPTION.md section 4), in ms: a wall clock set back must not make
         * an old record young. AppState passes SystemClock.elapsedRealtime, which counts deep sleep; the default does not, and the wall
         * clock covers that. Either past the age is past it ([recordExpired]).
         */
        val bootClockMs: () -> Long = { System.nanoTime() / 1_000_000 },
        /**
         * near.ai's tier list, asked for again with each attestation while it has never been seen: a keyless GET of
         * /v1/models that records the tiers (NearAIModelCatalog.fetchLive). Null: not wired (tests, previews).
         */
        val fetchTiers: (suspend () -> Boolean)? = null,
        /**
         * [TIER_DEADLINE_MS] (iOS VerdictDeadline(after:)). Null only for a test of the window BEFORE the deadline that
         * runs the scheduler to idle: advanceUntilIdle would cross any deadline, however long.
         */
        val tierDeadlineMs: Long? = TIER_DEADLINE_MS,
        /**
         * Where the session's own derivations run (android-only, the send glide 2026-12-06): the near.ai trust scopes
         * ([NearTrustScope.fromDcap]: tcb_info's re-parse, the boot-log SHA replay, [ComposeManagerBinding.check], once per
         * enclave) and the model layer's scoping and artifact parse over its ~50 KB YAML. AppState passes Dispatchers.Default;
         * null runs them on the session's own scope, so a virtual-time test's scheduler still drives every step.
         */
        val offMainWork: kotlinx.coroutines.CoroutineDispatcher? = null,
        /** The compose-file publish window's clock, in ms (android-only; a test holds it still). */
        val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
        /**
         * Where the known mismatches outlive the process (kit sendgate 0.9.11 `relaunched`):
         * AppState passes a [FileKnownMismatchStore]. Null: memory only, as before (tests, previews).
         */
        val knownMismatches: KnownMismatchStore? = null,
        /**
         * near.ai's saved copy of the directory, read without waiting: what a check starts on when there is one (docs/SDK_ADOPTION.md,
         * section 3.1). [directBase] is still asked, beside it. Null: not wired, or no copy, and the check waits for [directBase] as before.
         */
        val savedDirectBase: suspend (model: String) -> String? = { null },
        /**
         * Android-only: loads near.ai's verifier modules ahead of their first verify, when a refresh for a near.ai
         * setup starts its fetch. AppState passes [NearSdkVerifiers.warmUp], which verifies nothing (it only reads, pin-checks and
         * parses the modules, as the first verify would). Null: not wired (tests, previews).
         */
        val warmVerifiers: (() -> Unit)? = null,
    )

    /**
     * Attestation record for the currently active near.ai provider. null while
     * loading or when the active provider doesn't support attestation.
     *
     * READ GATE: the getter refuses to expose a record fetched for a different
     * (provider, model) than the currently active one. After three distinct
     * stale-display bugs (missed trigger, keepExisting trap, adoption race),
     * the invariant lives at the type level: no matter which refresh path or
     * task ordering slips through, a mismatched record reads as null — the UI
     * shows "verifying" and the E2EE context can never seal to a stale key.
     * Records without a model stamp (legacy/tests) gate on provider id alone.
     */
    var attestation: AttestationRecord?
        get() {
            val rec = attestationStored ?: return null
            // Design-tour fixtures plant a full verified record; the live
            // (provider, model) read gate would hide it when the preset's default
            // model differs from the fixture stamp.
            val p = activeProviderSource() ?: return null
            if (rec.providerID != p.id) return null
            val model = rec.model
            if (model != null && model != p.model) return null
            return rec
        }
        set(value) { stampAge(value); attestationStored = value; touch(); if (value != null) activeProviderSource()?.let(::watchTier) }
    /** Backing storage; the public accessor applies the read gate. */
    private var attestationStored: AttestationRecord? = null

    private fun stampAge(value: AttestationRecord?) {
        if (value == null || value.askedAtBootMs != null) return
        val sameFetch = attestationStored?.takeIf { recordKeyOf(it) == recordKeyOf(value) }
        value.askedAtBootMs = sameFetch?.askedAtBootMs
            ?: (services.bootClockMs() - (services.now().toEpochMilli() - value.fetchedAt.toEpochMilli()).coerceAtLeast(0))
    }

    /** [record] is past [ATTESTATION_MAX_AGE_SECONDS], on the wall clock or on the boot clock. */
    fun recordExpired(record: AttestationRecord): Boolean =
        services.now().epochSecond - record.fetchedAt.epochSecond > ATTESTATION_MAX_AGE_SECONDS ||
            record.askedAtBootMs?.let { services.bootClockMs() - it > (ATTESTATION_MAX_AGE_SECONDS + 1) * 1000 } == true

    /** The held record is past its age: read again at the last gate and between a turn's rounds. False with no record. */
    val heldRecordExpired: Boolean get() = attestation?.let(::recordExpired) == true

    /** A send refused the held record's gateway pin since it was adopted: no later round of a running turn is sealed to it. */
    val heldRecordPinRefused: Boolean get() = attestation?.let { pinRefusedRecordKey == recordKeyOf(it) } == true

    /**
     * Bumps on every mutation of the session's observable state — iOS is
     * `@Observable`; Compose collects this and re-reads the snapshot. The
     * value is a counter, never the state itself.
     */
    // sentBeforeConfirmed settle state (settleDue): declared before anything that touches, since init does
    private val awaitingSettle = LinkedHashSet<String>()
    /** Those of [awaitingSettle] whose checks ended without an answer, said once: a later failure or pass of the same record still reaches them. */
    private val saidUnsettled = HashSet<String>()
    /** E2EE messages held while their record was pending: counted on a pass, never on a hard fail (countsAsE2EE). */
    private val heldE2EE = HashMap<String, Int>()
    /** Records that failed, or were replaced before they were confirmed: a reply that went out marked on one never counts. */
    private val neverConfirmed = HashSet<String>()
    /** How a record a reply was marked on settled, "pass" or "hardFail" alone, until another reply is marked on it. Read off the main thread too ([settledOutcome]). */
    private val settled = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()
    private fun touch() { if (writing > 0) { wroteInStep = true; return }; _changes.value += 1; settleDue(); if (CheckTimes.log != null) noteEveryCheckIn() }
    /** The end of [CheckTimes]' lines for a record: nothing holds a send any more. Debug builds only. */
    private var checksInFor: String? = null
    private fun noteEveryCheckIn() {
        val key = attestation?.let(::recordKeyOf) ?: return
        if (key != checksInFor && !sendPending) { checksInFor = key; CheckTimes.at("every check in, ${attestationState.name.lowercase()},") }
    }

    /** Depth of [oneStep], and whether anything was written inside it. */
    private var writing = 0
    private var wroteInStep = false
    /**
     * Several writes that belong together, announced once, after the last. A collector of [changes] on the main thread runs INSIDE the write
     * that announces (Dispatchers.Main.immediate): the send's gate watch read the new record beside the verdict, the compose files and the
     * scopes of the one before it, a state that never was, and derived its scopes there (SendGlideJankTest, 2026-12-23).
     */
    private inline fun <T> oneStep(writes: () -> T): T {
        writing += 1
        try { return writes() } finally { writing -= 1; if (writing == 0 && wroteInStep) { wroteInStep = false; touch() } }
    }

    /** Set to true when the attestation fetch fails, so the UI can stop showing a spinner. */
    var attestationFetchFailed = false
        set(value) { field = value; touch() }
    /** The last fetch threw [AttestationKeyRejected]: near.ai rejected the key, nothing else was learned (1.1.2). */
    var attestationKeyRejected = false
        set(value) { field = value; touch() }
    /**
     * The server answered; near.ai's directory just lists no confidential
     * host for this model. Distinct from unreachable, and retried.
     */
    var directHostMissing = false
        set(value) { field = value; touch() }
    /** The last check ended because near.ai's directory didn't answer: near.ai wasn't reached, which is not "no host" ([directHostMissing]). */
    var directoryUnreached = false
        private set(value) { field = value; touch() }
    /** When the last attestation fetch was started — the pre-send retry's clock. */
    var attestationAttemptedAt: Instant? = null
    /**
     * DEBUG seeding only: the session as a fresh process has it. The app's AppState is the process's (one engine), so
     * a seeded journey would otherwise inherit the last journey's verdicts, flags and attested context — and with the
     * same context the next refresh keeps them ("not end-to-end encrypted" carried into the next near.ai journey).
     */
    fun uiTestReset() {
        attestationJob?.cancel(); attestationJob = null
        clearDerivedState(resetCounts = true)
        attestationFetchFailed = false; attestationKeyRejected = false; directHostMissing = false; directoryUnreached = false; noConfidentialEndpoint = false; attestationAttemptedAt = null
        lastRequestUsedE2EE = null; lastSealedE2EEVersion = null; lastE2EEFailReason = null; attestedContext = null
        touch()
    }

    /**
     * The seeds' writer (UiTestTrustSeeds, src/seeding) changed what [trustSeeds] answers: drop what a refresh already
     * started when the new seeds forbid a live record. AppState's init refreshes the saved setup before seeding, and on a
     * fast network a near.ai record from the previous journey landed first (Pixel, 2026-10-02). With
     * [TrustSeedSource.None] (every store launch) it only re-reads.
     */
    fun trustSeedsChanged() {
        if (trustSeeds.verdict?.suppressLiveAttestation == true || trustSeeds.plantsPendingVerifier) {
            attestationJob?.cancel(); clearDerivedState(resetCounts = true)
        }
        touch()
    }

    /**
     * true when the active model is classified attestable but near.ai serves
     * no confidential endpoint for it (absent from the /endpoints directory —
     * e.g. a retired model like deepseek-v3.2). It can't be attested, so rather
     * than stalling on "verifying" then failing closed, it's treated as a plain
     * non-attestable model (state NONE, no lock, no send block).
     */
    var noConfidentialEndpoint = false
        set(value) { field = value; touch() }

    /** Whether the most recent completed request used application-layer E2EE. null = no request yet. */
    var lastRequestUsedE2EE: Boolean? = null
        set(value) { field = value; touch() }
    /** The E2EE version the last sealed request carried (its X-Encryption-Version); null when it went out unsealed or none went. */
    var lastSealedE2EEVersion: String? = null
        set(value) { field = value; touch() }
    /** Brief reason when [lastRequestUsedE2EE] is false (e.g. "Server rejected key (HTTP 421)"). */
    var lastE2EEFailReason: String? = null
        set(value) { field = value; touch() }

    /** Responses in this session whose TEE signature was verified. */
    var verifiedResponseCount = 0
        set(value) { field = value; touch() }
    /**
     * Replies whose signature check failed under the record in use: the lock and the hero read this ([effectiveMismatchCount]).
     * Only [adopt] and a provider or model switch may zero it; a later reply that checks out must not.
     */
    var mismatchedResponseCount = 0
        set(value) { field = value; touch() }
    /** Failed replies [adopt] took off the lock. The shared report still counts them ([sessionMismatchTotal]); no screen names them (1.2.2 parity). */
    var clearedMismatchCount = 0
        set(value) { field = value; touch() }
    /** Every reply that failed its check for this provider and model since the last switch, on the lock or off it. */
    val sessionMismatchTotal: Int get() = mismatchedResponseCount + clearedMismatchCount
    /** Responses accepted via gateway trust only — the signer was not individually attested, so NOT counted as verified. */
    var gatewayTrustResponseCount = 0
        set(value) { field = value; touch() }
    /** Messages (sent + received) in this session that used E2EE. */
    var e2eeMessageCount = 0
        set(value) { field = value; touch() }

    /** Image-provenance result for the active attestation's manifest. null = not yet checked. A definitive Incomplete degrades. */
    var imageProvenance: ManifestProvenance? = null
        set(value) { field = value; touch() }
    /**
     * No image could be checked: the record's provenance pass settled inconclusive (GitHub 403/429, the network) with no
     * earlier verdict for this record to keep. The seal is fine — the chip and the send are unchanged; the trust screen
     * says so (trust-provenance-unchecked).
     */
    var provenanceUnchecked: Boolean = false
        set(value) { field = value; touch() }
    /** What [imageProvenance] was computed for: an inconclusive re-check keeps it only for the same record. */
    private var provenanceKey: String? = null
    /**
     * Verdict of the model-layer (inner) compose hash check (null = not attempted). HASH_MISMATCH degrades; FETCH_FAILED and TOO_LARGE are
     * advisory. A mismatch already known for this provider and model ([knownRecipe]) reads HASH_MISMATCH whatever this record's own
     * comparison has said so far ([recipePass]): it stands until a fresh comparison ends it ([settleKnownRecipe]).
     */
    var modelLayerVerification: ModelLayerVerification?
        get() { ensureKnownLoaded(); return if (knownRecipe != null) ModelLayerVerification.HASH_MISMATCH else recipePass }
        set(value) { recipePass = value; touch() }
    /** This record's own comparison of the recipe: null while it is out, or when the record names none. */
    private var recipePass: ModelLayerVerification? = null
    /**
     * The trust sheet's own row for a recipe mismatch known from before (kit sendgate 0.9.11: "a known mismatch is its own row"; iOS
     * TrustScopeText.recipeKnownMismatch): it stands, and this record's own comparison has not found it again — it is out, failed, too
     * large to read, or matched under a log weaker than the one that found it.
     */
    val recipeMismatchCarried: Boolean get() { ensureKnownLoaded(); return knownRecipe != null && recipePass != ModelLayerVerification.HASH_MISMATCH }
    /** How the trust sheet's recipe card words a mismatch: by the one framing value, a known mismatch as its own row. */
    val recipeRow: RecipeRow get() = RecipeRow(blockFraming, recipeMismatchCarried)

    /**
     * The running recipe (inner compose) failed its on-device hash check against
     * the signed action log — the launched config is NOT what was pinned. An
     * adversarial integrity break, distinct from a transient fetch failure.
     * Fail-closed: this degrades the session (see [attestationState]).
     */
    val modelComposeIntegrityFailed: Boolean get() = modelLayerVerification == ModelLayerVerification.HASH_MISMATCH

    /**
     * The recipe was found not to hash to the action log's pin, for this provider and model: it stands across a refresh and a
     * restart (persisted with [knownRunning]). [KnownRecipe.bound]: found under a log (a) bound.
     */
    private var knownRecipe: KnownRecipe? = null

    /** (a) has bound the read enclave's log, by Intel's answer for THIS record: never the verdict of the record before it. */
    private val readLogBound: Boolean
        get() = dcapVerification != null && dcapIsForRecord && nearScope?.deployLogBinding == DeployLogBinding.Bound

    /**
     * [knownRecipe] against this record's own comparison ([recipePass]). A mismatch found again is known, and bound once a bound log pins
     * it. What ends one (kit sendgate 0.9.10 `after: verified`, 0.9.11 "Ending needs evidence as strong as the finding"): this record's
     * recipe, fetched, hashes to its pin — and when a bound log found the mismatch, the log pinning it now is bound too, which is known only
     * once Intel has answered for this record. A fetch failure, a fetch still out, a file too large to read (`after: tooLarge`), a record
     * that names no recipe and a match under a log no hardware confirms never end it; a provider or model switch drops it.
     */
    private fun settleKnownRecipe() {
        ensureKnownLoaded()
        val k = knownRecipe
        when (recipePass) {
            ModelLayerVerification.HASH_MISMATCH -> if (k == null || (!k.bound && readLogBound)) setKnown(knownRunning, KnownRecipe(bound = readLogBound))
            ModelLayerVerification.VERIFIED -> if (k != null && (!k.bound || readLogBound)) setKnown(knownRunning, null)
            else -> Unit
        }
    }
    /**
     * The hash-verified model-layer (inner) compose YAML text itself — the
     * document compose-manager actually launched inside the model enclave. In
     * production THIS is the document that names the engine + E2EE proxy; the
     * outer `gpuNodeComposeManifest` is the management harness only. Ephemeral.
     */
    var modelLayerManifest: String? = null
        set(value) { field = value; modelLayerIsCut = false; touch() }
    /** [modelLayerManifest] is a longer file cut to the requested model ([PlaintextExposure.scoped]). */
    var modelLayerIsCut: Boolean = false
        private set
    /** The pinned model artifact parsed from that hash-verified YAML (null = not parsed / not available). Ephemeral. */
    var modelArtifact: ModelArtifact? = null
        set(value) { field = value; touch() }


    /** Real DCAP verification (dcap-qvl) outcome for the active record's quotes. null = not yet checked; a hard failure degrades. */
    var dcapVerification: RecordDcapVerification? = null
        set(value) { field = value; dcapRecord = null; touch() }
    /**
     * The record the session's own DCAP pass answered for ([verifyDcap]); null when the verdict was written directly (a test, a seed) or
     * there is none. Between a refreshed record's adoption and Intel's answer for it the verdict in hand is the record's before it: nothing
     * about the NEW record's log is settled from that (Android).
     */
    private var dcapRecord: AttestationRecord? = null
    private val dcapIsForRecord: Boolean get() = dcapRecord == null || dcapRecord === attestation

    /**
     * The 1.1.0 near.ai trust scope over the GPU node's report (NearTrustScope): null without one. (a) or
     * (b) mismatch is a hard break and degrades like a DCAP hard failure; not bound / absent is soft, shown, never a
     * degrade. Kept for the record and DCAP verdict it was computed from: the getters below read it on every frame.
     *
     * A field read (android-only, the send glide 2026-12-06): the session derives its scopes on [Services.offMainWork] when
     * an input changes (the record's adoption, the DCAP answer, a batch of compose files) and publishes them WITH those
     * inputs, in one change, so a read on the main thread finds them derived. Before, every read after a change re-ran
     * fromDcap — tcb_info's parse, the boot-log replay, the binding check, once per enclave — on the main thread, and
     * each of up to ~99 compose-file writes cleared the cache, during the send's scroll glide.
     *
     * No read derives (2026-12-23): with [Services.offMainWork] set, as in the app, an input set whose scopes are not published reads null
     * here AND [scopesPending], which holds the send as a verdict still out does. Never the scopes of other inputs.
     */
    val nearScope: NearTrustScope?
        get() {
            nearScopeOverride?.let { return it }
            val att = attestation ?: return null
            return scopesFor(att)?.near
        }
    /** Tests only: a scope as the send-gate vectors state it, in place of one computed from a report (iOS sets trustScope). */
    internal var nearScopeOverride: NearTrustScope? = null

    /** The scopes derived for one (record, DCAP verdict, compose fetches, bodies), matched by identity: every input is immutable. */
    private class DerivedScopes(
        val att: AttestationRecord, val dcap: RecordDcapVerification?,
        val fetches: Map<Pair<String, String>, ComposeFileFetch>, val bodies: Map<DeployLog.Source, String>,
        val near: NearTrustScope?, val listed: List<NearTrustScope>?,
    ) {
        fun isFor(a: AttestationRecord, d: RecordDcapVerification?, f: Map<Pair<String, String>, ComposeFileFetch>, b: Map<DeployLog.Source, String>) =
            att === a && dcap === d && fetches === f && bodies === b
    }
    /** What the session published, derived off the main thread. */
    private var derivedScopes: DerivedScopes? = null
    /** What a read derived in a session without [Services.offMainWork] (a virtual-time test's direct write): never replaces [derivedScopes]. */
    private var readScopes: DerivedScopes? = null
    /** Derives what a read found unpublished, off the main thread. One at a time: it ends on the inputs that hold when it ends. */
    private var scopesJob: Job? = null

    /**
     * Test seam (android-only): called each time the scopes are derived, with true when the derivation ran inside a read
     * of the session's state (the caller's thread) rather than in a publish on [Services.offMainWork].
     */
    internal var onScopesDerived: ((onRead: Boolean) -> Unit)? = null

    private fun scopesFor(att: AttestationRecord): DerivedScopes? {
        val dcap = dcapVerification; val fetches = composeFileFetches; val bodies = composeBodies
        derivedScopes?.let { if (it.isFor(att, dcap, fetches, bodies)) return it }
        if (services.offMainWork != null) { publishScopes(); return null }
        readScopes?.let { if (it.isFor(att, dcap, fetches, bodies)) return it }
        return deriveScopes(att, dcap, fetches, bodies, onRead = true).also { readScopes = it }
    }

    /**
     * The scopes of what the session holds now are not derived yet: the read enclave's and the listed ones' are unknown, so nothing may be
     * said or sent on them ([verdictsPending]). Every writer publishes its scopes in its own step, so the app never reads true here; if one
     * is added that doesn't, the send waits for [publishScopes] instead of going out on a missing or an older verdict.
     */
    private val scopesPending: Boolean get() = services.offMainWork != null && nearScopeOverride == null && attestation?.let { scopesFor(it) == null } == true

    private fun publishScopes() {
        if (scopesJob?.isActive == true) return
        scopesJob = scope.launch {
            while (true) {
                val att = attestation ?: return@launch
                val derived = scopesOf(att, dcapVerification, { it })
                if (attestation === att && derived.dcap === dcapVerification) { derivedScopes = derived; touch(); return@launch }
            }
        }
    }

    /**
     * [att]'s scopes under [dcap], derived off the main thread over the compose files held when it ENDS, as [held] keeps them: a batch
     * published meanwhile is derived again. Nothing suspends between its end and the caller's write.
     */
    private suspend fun scopesOf(att: AttestationRecord, dcap: RecordDcapVerification?,
                                 held: (Map<Pair<String, String>, ComposeFileFetch>) -> Map<Pair<String, String>, ComposeFileFetch>): DerivedScopes {
        while (true) {
            val fetches = composeFileFetches; val bodies = composeBodies
            val derived = CheckTimes.timed("the trust scopes derived") { offMain { deriveScopes(att, dcap, held(fetches), bodies) } }
            if (composeFileFetches === fetches && composeBodies === bodies) return derived
        }
    }

    /** Pure over its arguments: safe on any thread. [nearScope] and [listedNearScopes] as their getters computed them. */
    private fun deriveScopes(att: AttestationRecord, dcap: RecordDcapVerification?, fetches: Map<Pair<String, String>, ComposeFileFetch>,
                             bodies: Map<DeployLog.Source, String>, onRead: Boolean = false): DerivedScopes {
        onScopesDerived?.invoke(onRead)
        val near = computeNearScope(att, dcap, fetches, bodies)
        val listed = att.modelCandidates?.takeIf { it.enclaves.isNotEmpty() }?.let { list ->
            if (dcap == null || dcap.listed.size != list.enclaves.size || dcap.listedManagers.size != list.enclaves.size) null
            else ModelCandidates.trustScopes(list, dcap, fetches, bodies, att.gpuNodeHost)
        }
        return DerivedScopes(att, dcap, fetches, bodies, near, listed)
    }

    /** [Services.offMainWork] as a context to start work on; the scope's own when the session has none (virtual-time tests). */
    private val offMainContext: kotlin.coroutines.CoroutineContext get() = services.offMainWork ?: kotlin.coroutines.EmptyCoroutineContext
    /** [block] on [Services.offMainWork], or here when the session has none (virtual-time tests). */
    private suspend fun <T> offMain(block: () -> T): T = services.offMainWork?.let { kotlinx.coroutines.withContext(it) { block() } } ?: block()

    /** The running revisions' files, hash-checked, for the chat path and the answering proxy; kept across a refresh (content-addressed), reset on a switch. */
    var composeBodies: Map<DeployLog.Source, String>
        get() = composeBodiesValue
        set(value) { composeBodiesValue = value; touch() }
    private var composeBodiesValue: Map<DeployLog.Source, String> = emptyMap()

    /** (c)'s fetches, by (commit, file); digests are kept across a refresh ([verifyDcap]), everything is reset on a switch. */
    var composeFileFetches: Map<Pair<String, String>, ComposeFileFetch>
        get() = composeFileFetchesValue
        set(value) { composeFileFetchesValue = value; touch() }
    private var composeFileFetchesValue: Map<Pair<String, String>, ComposeFileFetch> = emptyMap()

    /** One change for a batch of (c)'s fetches, their bodies and the scopes derived from them (android-only, see [nearScope]). */
    private fun publishCompose(fetches: Map<Pair<String, String>, ComposeFileFetch>, bodies: Map<DeployLog.Source, String>, derived: DerivedScopes) {
        derivedScopes = derived
        composeFileFetchesValue = fetches; composeBodiesValue = bodies
        knownRunningNow()   // a mismatch this batch found is remembered from here on, whoever reads the gate next
        settleKnownRecipe()
        touch()
    }

    /**
     * Fail closed across a refresh (kit sendgate 0.9.10 `known` +
     * `after`, formal KnownMismatchSurvivesRefresh): the running files found NOT to hash to what an action log pins for them, on the read
     * enclave or a listed one, for this provider and model. A mismatch already found stays a hard block when the record is refreshed. Only a
     * fresh comparison that matches ends it ([KnownMismatches.stillKnown]): the file now hashes to its pin, or the logs no longer name it and everything they
     * name was read and matched. A fetch failure, a timeout, a spent budget, a 404, a body over the size cap, a comparison still out and a new
     * record never clear it; a provider or model switch drops it ([clearDerivedState]).
     *
     * Before this the block lived only in the scopes derived from the CURRENT record: the digests were kept across a refresh ([verifyDcap]),
     * so the same log blocked again, but a refreshed record whose log named another file — or none — showed no mismatch while its own
     * comparison was still out or had failed, and the next sealed send went out. Whoever serves an unbound log chooses when it changes.
     */
    private var knownRunning: Set<KnownFile> = emptySet()
    /** [KnownMismatches.overflow] for this provider and model: files found past the bound, never dropped. */
    private var knownOverflow: Boolean? = null
    /** The derived scopes [knownRunning] was last settled against: one pass per change, not one per read. */
    private var knownSettledFor: DerivedScopes? = null
    /**
     * The provider id and model [knownRunning] and [knownRecipe] are about ("<id>|<model>"), and whether the store was read for it. Round 4
     * (kit sendgate 0.9.11 `relaunched`; Android): both are written to [Services.knownMismatches] on every change and
     * read back before the first gate read after launch ([ensureKnownLoaded]), so a process death no longer ends the block.
     */
    private var knownContext: String? = null
    private var knownLoaded = false
    /**
     * Where what is known is kept per context. The app's is a file ([Services.knownMismatches]); a session given none keeps them in memory
     * for its own life, so a switch away and back restores the block there too (kit sendgate 0.9.13 `beside: switchedAwayAndBack`).
     */
    private val knownStore: KnownMismatchStore = services.knownMismatches ?: InMemoryKnownMismatchStore()
    /** Counts the times the known set was dropped: a compose pass that outlives a switch never writes into the next context. */
    private var knownEpoch = 0

    /**
     * Reads what is stored for the active provider and model, once, before anything reads the known set: the gate, the state, the recipe's
     * verdict. Before the first refresh the context is the active provider's own; a switch reloads ([clearDerivedState]).
     */
    private fun ensureKnownLoaded() {
        if (knownLoaded) return
        val context = attestedContext ?: activeProviderSource()?.let { "${it.id}|${it.model}" } ?: return
        knownLoaded = true; knownContext = context
        val stored = knownStore.load(context)
        knownRunning = KnownMismatches.merged(knownRunning + stored.files)
        stored.overflow?.let { knownOverflow = (knownOverflow ?: false) || it }
        knownRecipe = knownRecipe ?: stored.recipe
        if (!stored.isEmpty) warn("[known] loaded ${stored.files.size} running file(s)${if (stored.recipe != null) " and the recipe" else ""} already found not to match")
    }

    /** The one writer of the known set: memory, then the store, in the same step, so no gate read sees a block a crash would forget. */
    private fun setKnown(files: Set<KnownFile>, recipe: KnownRecipe?, overflow: Boolean? = knownOverflow) {
        if (files == knownRunning && recipe == knownRecipe && overflow == knownOverflow) return
        knownRunning = files; knownRecipe = recipe; knownOverflow = overflow
        knownContext?.let { knownStore.save(it, KnownMismatches(files, recipe, overflow)) }
    }

    /**
     * A provider or model switch: what was known is about the context being left. It leaves MEMORY and stays in the store (kit sendgate
     * 0.9.13 unboundCasesRule, `switch/away-and-back-restores`: "a provider or model switch no longer deletes a known mismatch.
     * Entries stay stored per (provider id, model); switching away and back restores the block, and only a matching comparison in that
     * context ends it"). The next read loads the new context's. Until 0.9.13 the switch saved the empty set for the context it left (0.9.10
     * "A provider or model switch drops it"), so picking another model and coming back was a way past the block.
     */
    private fun dropKnown() {
        knownRunning = emptySet(); knownRecipe = null; knownOverflow = null
        knownSettledFor = null; knownLoaded = false; knownContext = null; knownEpoch += 1
    }

    /**
     * [knownRunning], settled against the comparison under the current record ([KnownMismatches.stillKnown]). With no record, or while
     * Intel's answer for it is still out, nothing was compared afresh, so nothing ends the block and what is known stands. The same while
     * the verdict in hand is the record's before this one (the refreshed log was settled under the old verdict,
     * so a block could end before Intel answered for the new record).
     */
    private fun knownRunningNow(): Set<KnownFile> {
        ensureKnownLoaded()
        val att = attestation ?: return knownRunning
        if (dcapVerification == null || !dcapIsForRecord) return knownRunning
        // not derived yet: nothing was compared afresh, so what is known stands
        val derived = scopesFor(att) ?: if (nearScopeOverride == null) return knownRunning else null
        if (nearScopeOverride == null && derived === knownSettledFor) return knownRunning
        val listed = listedNearScopes
        // Item 0 (kit sendgate 0.9.11 refresh/list-failed-does-not-end): a list that failed or is absent, or whose scopes are not derived
        // yet, is not "every log read": the file may be named by a log not seen, so not being named ends nothing
        val everyLogSeen = !att.modelCandidatesListFailed && (att.modelCandidates?.enclaves.isNullOrEmpty() || listed != null)
        val settled = KnownMismatches.settled(KnownMismatches(knownRunning, knownRecipe, knownOverflow), listOfNotNull(nearScope) + listed.orEmpty(), everyLogSeen)
        setKnown(settled.files, knownRecipe, settled.overflow)
        knownSettledFor = derived
        return knownRunning
    }

    /** A running file's mismatch is known for this provider and model, whatever the current record's own comparison says so far. */
    private val knownRunningMismatch: Boolean get() = knownRunningNow().isNotEmpty() || knownOverflow != null

    /**
     * A mismatch already found stands for the ACTIVE provider and model: a running file's, or the recipe's. Read by the gate where no
     * record's state can say it: with no record at all (a relaunch while near.ai is unreachable), and for a model near.ai's tier list has
     * since demoted ([sendPolicy]: the block outranks the tier-downgrade ask, kit sendgate 0.9.11 tier-downgrade/known-mismatch).
     */
    val knownMismatchStands: Boolean
        get() {
            val p = activeProviderSource() ?: return false
            val files = knownRunningNow()
            return knownContext == "${p.id}|${p.model}" && (files.isNotEmpty() || knownRecipe != null || knownOverflow != null)
        }

    /**
     * The known running files that count as evidence for the block's wording (kit sendgate 0.9.11): a file a BOUND log found is failed
     * evidence whatever the current scope says, including while it is in flight; one found under a log no hardware confirms is unconfirmed
     * evidence ([countUnconfirmed]). Until round 4 a known file was worded by the CURRENT read scope's binding, so a list that failed
     * beside a bound log called an unbound log's finding "verification failed" (refresh/list-failed-does-not-end), and a bound log's
     * finding read "still checking" while the next scope was out (refresh/found-bound-scope-in-flight).
     */
    private fun knownRunningHard(countUnconfirmed: Boolean): Boolean {
        val known = knownRunningNow()
        return known.any { it.bound } || knownOverflow == true || (countUnconfirmed && (known.isNotEmpty() || knownOverflow != null))
    }

    /**
     * A file a bound log found that no bound scope of the current record shows: the block's evidence on its own, with the signed-log line.
     * One a bound scope shows now is worded by that scope (the read enclave's line, or a listed enclave's own).
     */
    private val carriedBoundMismatch: Boolean
        get() {
            val known = knownRunningNow().filter { it.bound }
            // files past the bound that a bound log found are listed nowhere, so no scope can show them
            if (knownOverflow == true) return true
            if (known.isEmpty()) return false
            val shown = (listOfNotNull(nearScope) + listedNearScopes.orEmpty()).filter { it.deployLogBinding == DeployLogBinding.Bound }
                .flatMap { it.composeFiles }.filter { it.check is ComposeFileCheck.Mismatch }
            return known.any { k -> shown.none { it.commit == k.commit && it.file == k.file } }
        }

    /**
     * A digest the pass has fetched but not yet published (the [COMPOSE_PUBLISH_MS] window) was lost when a
     * refresh landed first — the fetcher had found the mismatch, the session never learned it, and a refreshed log naming another file
     * sent. A fetched digest that isn't what [scope]'s log pins for the file is known from the moment it is fetched, before the pass asks
     * whether it still speaks for the record. Exactly the rows the scope would show as a mismatch once published ([ComposeFiles.pairs]).
     */
    private fun noteFetched(epoch: Int, scope: NearTrustScope, commit: String, file: String, got: ComposeFileFetch) {
        if (epoch != knownEpoch || got !is ComposeFileFetch.Digest) return
        val bound = scope.deployLogBinding == DeployLogBinding.Bound
        val found = ComposeFiles.pairs(scope.comparedRunning, mapOf((commit to file) to got))
            .filter { it.commit == commit && it.file == file && it.check is ComposeFileCheck.Mismatch }
            .map { KnownFile(it.commit, it.file, it.fileSHA256, bound) }
        // no change is announced here: the batch's publish, or the refresh that preempts it, is the change, and the gate reads the set itself
        if (found.isNotEmpty()) KnownMismatches.bounded(knownRunning, KnownMismatches.merged(knownRunning + found), knownOverflow).let { setKnown(it.files, knownRecipe, it.overflow) }
    }
    private var composeFilesJob: Job? = null
    /**
     * (c)'s pass for the current record may still set a chat path (android-only). Not [composeFilesRunning]: the pass's last
     * publish is read while its job is still active, and nothing is touched after it, so the job's own state would read "in flight" for good.
     * The running pass's token, from its start until just before its last publish, or its end; a cancelled pass never clears a newer one's.
     */
    private var composeWalk: Any? = null
    private val composeWalkRunning: Boolean get() = composeWalk != null
    /** Something this attempt still waits on may trace the chat path: Intel's verdict (a) binds on, or (c)'s fetches. Display only, never the gate. */
    val chatPathWalking: Boolean get() = dcapPending || composeWalkRunning || scopesPending
    /**
     * The read enclave's chat-path trace (iOS ConfidentialSession.chatPathTrace (iOS v1.3.2)). No scope: no node report or quote, so it is never
     * traced (iOS: no scope and no task; Android derives the scope with the record, so there is no "scope still fetched" state).
     */
    val chatPathTrace: PathTrace
        get() = nearScope?.pathTrace(attestation?.gpuNodeHost, chatPathWalking) ?: if (scopesPending) PathTrace.Pending else PathTrace.Untraceable
    /** Tests: (c)'s fetches for this record are still running. */
    internal val composeFilesRunning: Boolean get() = composeFilesJob?.isActive == true
    /**
     * (c), the running-code comparison: information only (iOS runningComparisonTask, 1.1.2). Nothing that holds a send may read
     * [composeFilesJob]: (a) and (b) are computed from the DCAP answer alone, so they never wait on these GitHub fetches, and a
     * mismatch (c) finds after a send is read by [nearScope] and [listedNearScopes] at once, so it blocks the NEXT send.
     */

    /** The read enclave's scope and each listed enclave's whose action log (a) has bound: only those name anything as running. */
    private fun boundScopes(): List<NearTrustScope> =
        (listOfNotNull(nearScope) + listedNearScopes.orEmpty()).filter { it.deployLogBinding == DeployLogBinding.Bound }

    /** [boundScopes] with each one's place among the read scope and the listed ones: the key of its log's [FetchBudget]. */
    private fun boundScopesIndexed(): List<IndexedValue<NearTrustScope>> =
        (listOfNotNull(nearScope) + listedNearScopes.orEmpty()).withIndex().filter { it.value.deployLogBinding == DeployLogBinding.Bound }

    /**
     * The scopes whose log names files to fetch and hash-check, with the same index as [boundScopesIndexed] (one [FetchBudget] per log):
     * every bound one, and since 1.2.2 every other one whose log names a file (kit sendgate 0.9.9 unboundRunningRule; iOS
     * TrustScope.running (iOS v1.3.2) checks the pairs whatever `bound` is). 1.2.1 passed over a log that wasn't bound, so a running file that
     * doesn't hash to what an unbound log says ran was never fetched, never found, and the send went out.
     */
    private fun comparedScopesIndexed(): List<IndexedValue<NearTrustScope>> =
        (listOfNotNull(nearScope) + listedNearScopes.orEmpty()).withIndex().filter {
            it.value.deployLogBinding == DeployLogBinding.Bound || it.value.wholeFileSources.isNotEmpty() || it.value.comparedRunning.isNotEmpty()
        }

    /**
     * Fetches (c)'s pairs once (a) has its verdict, for the read enclave and every listed one (A4). A log (a) bound, and a log no hardware
     * confirms: the whole files' names and the pairs, with the same cap and the same budget. Only a bound log names anything
     * as running on the sheet, and only a bound log's bodies are read for the chat path.
     */
    private fun verifyComposeFiles() {
        composeFilesJob?.cancel()
        composeWalk = null
        val firstScopes = comparedScopesIndexed().ifEmpty { return }
        val att = attestation ?: return
        val dcap = dcapVerification
        // the pass's last step published a change of its own: its completion needs no second one
        var endedOnPublish = false
        val pass = Any()
        composeWalk = pass
        composeFilesJob = scope.launch {
            afterNvidia()
            if (!isActive || attestation !== att) return@launch
            // One budget per action log (iOS, 1.1.1 audit cut review item 3: each listed enclave's TrustScope.run fetched its
            // whole-file sources, pairs and bodies uncapped, so N listed enclaves multiplied the keyless raw.githubusercontent.com
            // fetches; 200 is about twice the 99 files the largest live log names). The three stages below draw on the log's one budget.
            // Over it a file is couldn't-check, never a pass and never cached. This session's fetched map is shared by every log (a file at a commit
            // is one file), so a log whose budget is spent leaves a file another log can still fetch; what no log could read is marked Failed at the end.
            val budgets = HashMap<Int, FetchBudget>()
            val overBudget = LinkedHashSet<Pair<String, String>>()
            // Batched (android-only, the send glide 2026-12-06): each landed file was its own write, and so its own change — up to ~99
            // during a send's scroll glide, each one re-deriving the scopes on the main thread. Files that land wait here and are
            // published together, with the scopes derived from them off the main thread, at each stage's end and at most every
            // [COMPOSE_PUBLISH_MS] between. A file waiting reads as not fetched yet, as it did before it landed: nothing reads
            // checked sooner, and a mismatch still blocks the next send once published.
            val landed = LinkedHashMap<Pair<String, String>, ComposeFileFetch>()
            val epoch = knownEpoch
            var publishedAt = services.monotonicMs()
            /** False when this pass no longer speaks for the record: nothing is written. */
            suspend fun publish(bodies: Map<DeployLog.Source, String>? = null): Boolean {
                if (landed.isEmpty() && bodies == null) return true
                val fetches = if (landed.isEmpty()) composeFileFetches else composeFileFetches + landed
                val newBodies = bodies ?: composeBodies
                val derived = offMain { deriveScopes(att, dcap, fetches, newBodies) }
                if (!isActive || attestation !== att) return false
                landed.clear(); publishedAt = services.monotonicMs()
                publishCompose(fetches, newBodies, derived)
                return true
            }
            suspend fun fetch(logAt: Int, sc: NearTrustScope, commit: String, file: String): Boolean {
                if ((commit to file) in composeFileFetches || (commit to file) in landed) return true
                val budget = budgets.getOrPut(logAt) { FetchBudget() }
                val got = ProvenanceService.default.fetchComposeFile(commit, file, budget)
                // before the record check: a mismatch this fetch found is known even if a refresh has landed meanwhile
                noteFetched(epoch, sc, commit, file, got)
                if (!isActive || attestation !== att) return false
                if (got == ComposeFileFetch.Failed && budget.spent()) { overBudget += commit to file; return true }
                landed[commit to file] = got
                return services.monotonicMs() - publishedAt < COMPOSE_PUBLISH_MS || publish()
            }
            // Audit's rule A (2026-11-06): every newest whole file first — the walk reads its service names from them,
            // and the whole log is walked — then the reported pairs, newest first, up to the cap; the rest "not fetched".
            for ((at, sc) in firstScopes) for (src in sc.wholeFileSources.distinct()) if (!fetch(at, sc, src.commit, src.file)) return@launch
            // the walk reads the whole files' service names: they are published before it
            if (!publish()) return@launch
            val walked = comparedScopesIndexed().ifEmpty { return@launch }
            for ((at, sc) in walked) for ((commit, file) in ComposeFiles.toFetch(sc.comparedRunning).distinct()) if (!fetch(at, sc, commit, file)) return@launch
            if (!publish()) return@launch
            // The chat path and the answering proxy read the running revisions' bodies (iOS), the read enclave's and every bound listed
            // one's (A5: a list entry carries no host, so each resolves its path against the host the app connects to, att.gpuNodeHost).
            // Bound only, as before: no path is walked from a log no hardware confirms, so no body is read for one.
            val bodies = HashMap<DeployLog.Source, String>()
            var any = false
            for ((at, sc) in boundScopesIndexed()) for (src in sc.runningServices.mapNotNull(ChatPath::sourceOf).distinct()) {
                any = true
                if (src !in bodies) ProvenanceService.default.fetchComposeBody(src, budgets.getOrPut(at) { FetchBudget() })?.let { bodies[src] = it }
                if (!isActive || attestation !== att) return@launch
            }
            // A file no log had budget left for: couldn't-check, so it reads inconclusive, not as still running.
            overBudget.filter { it !in composeFileFetches && it !in landed }.forEach { landed[it] = ComposeFileFetch.Failed }
            if (landed.isEmpty() && !any) return@launch
            // The walk has answered: what this publish derives is read with nothing in flight, so a path still null — every body's
            // fetch failed — is untraceable, not pending. Before the publish: no change follows it.
            if (composeWalk === pass) composeWalk = null
            endedOnPublish = publish(if (any) bodies else null)
        // the end of the pending window is a change: the gate and settleDue re-read, and a path nothing traced stops reading pending
        }.also { it.invokeOnCompletion { if (composeWalk === pass) composeWalk = null; if (!endedOnPublish) touch() } }
    }

    private fun computeNearScope(att: AttestationRecord, dcap: RecordDcapVerification?, fetches: Map<Pair<String, String>, ComposeFileFetch>,
                                 bodies: Map<DeployLog.Source, String>): NearTrustScope? {
        val report = att.gpuNodeReport ?: return null
        val nonce = att.gpuNonce ?: return null
        // As iOS's verifyTrustScope: no node quote, no scope (1.1.2: with the boot log's absence a block, a scope with no quote to replay against would read it)
        // An SEV-SNP node has no RTMR3 to replay: what the replay proves its launch digest and HOST_DATA prove, and the fetch ran them
        // ([SnpLeg]). Clean under AMD's signature reads as a boot record that matches; anything else as none, which blocks (1.2.2).
        att.gpuSnp?.takeIf { att.gpuIntelQuote.isNullOrEmpty() }?.let { leg ->
            return NearTrustScope.fromDcap(report, nonce, null, dcap?.gpu, dcap?.manager, fetches, bodies, att.gpuNodeHost)
                .copy(bootLogReplay = if (leg.clean) BootLogReplay.Matches else BootLogReplay.Absent)
        }
        if (att.gpuIntelQuote.isNullOrEmpty()) return null
        return NearTrustScope.fromDcap(report, nonce, att.gpuIntelQuote, dcap?.gpu, dcap?.manager, fetches, bodies, att.gpuNodeHost)
    }

    /**
     * The read enclave's trust scope on each enclave near.ai listed, in list order (iOS listedTrustScopes): every
     * listed enclave holds the sealed key. Null until the DCAP pass has answered for every listed quote and its compose manager's,
     * and when there is no list. Derived and published with [nearScope], from the same inputs.
     */
    val listedNearScopes: List<NearTrustScope>?
        get() {
            val att = attestation ?: return null
            // as before: no DCAP verdict, no list — answered without a derivation
            if (dcapVerification == null || att.modelCandidates?.enclaves.isNullOrEmpty()) return null
            return scopesFor(att)?.listed
        }

    /**
     * A listed enclave failed (a) or (b), sent no boot log (the SDK's rule, `severity` counts it since 0788e2a4), or runs a file that doesn't hash to its pin: evidence, as
     * the read one's (A4). No compose-manager attestation passes. Other running rows never reach here (1.1.2).
     */
    private val listedScopeBroken: Boolean get() = listedNearScopes?.any { it.severity == NearTrustScope.Severity.HARD } == true

    private val nearScopeBroken: Boolean get() = nearScope?.severity == NearTrustScope.Severity.HARD

    /**
     * [nearScopeBroken] || [listedScopeBroken], with the unconfirmed evidence counted or left out (kit sendgate 0.9.9): a running
     * file that doesn't match a log no hardware confirms, on the read enclave or on ANY listed one. Round 3 (kit 0.9.10
     * listed/other-unbound-mismatch): another listed enclave's unbound mismatch is unconfirmed too — until then it was
     * counted as a failure, with "an enclave near.ai lists for this model failed verification." and the verification-failed ask, though no
     * hardware confirms that enclave's log either.
     */
    private fun scopesBroken(countUnconfirmed: Boolean, countCouldntCheck: Boolean = true): Boolean {
        val att = attestation
        // an AMD report nobody could check has no boot record read for it: that absence is the same couldn't-check, not evidence of its own
        fun broken(scope: NearTrustScope, amdUnfinished: Boolean): Boolean {
            val read = if (!countCouldntCheck && amdUnfinished && scope.bootLogReplay is BootLogReplay.Absent) scope.copy(bootLogReplay = BootLogReplay.Matches) else scope
            return read.severity(countUnconfirmed, countCouldntCheck) == NearTrustScope.Severity.HARD
        }
        if (nearScope?.let { broken(it, att?.gpuSnp?.unfinished == true) } == true) return true
        val listed = att?.modelCandidates?.enclaves.orEmpty()
        return listedNearScopes.orEmpty().withIndex().any { (i, scope) -> broken(scope, listed.getOrNull(i)?.let { it.snp != null && it.unfinished } == true) }
    }

    /**
     * The model recipe's pin is the action log's: under a log (a) has not bound, a recipe that doesn't hash to it is the same unconfirmed
     * evidence as a running file's (iOS shares the line and the ask, handoff/108-android.md). It blocked before 1.2.2 too
     * ([modelComposeIntegrityFailed]); only what it is called changes.
     */
    private val modelRecipeUnconfirmed: Boolean get() = modelComposeIntegrityFailed && nearScope?.deployLogBinding != DeployLogBinding.Bound
    /** NVIDIA NRAS outcome for the record's GPU evidence. null = not yet checked or no GPU evidence; Failed degrades. */
    var gpuAttestation: NrasVerification? = null
        set(value) { field = value; touch() }
    /** TLS-attestation outcome. null = not yet checked; Failed degrades; NotPerformed is neutral. */
    var tlsAttestation: TlsAttestation? = null
        set(value) { field = value; touch() }
    /**
     * The raw values the re-verify card shows for this context (docs/REVERIFY.md): each verifier's typed outcome, the fetch's legs,
     * the probe's keys, the recipe digests. Display only: nothing in the verdict section reads it (VerifyValuesGateGuardTest).
     * Cleared on a provider or model switch, as every derived value is.
     */
    var verifyValues = VerifyValues()
        set(value) { field = value; touch() }
    /** The record whose passing run was last written to the last-passing file. In memory only. */
    private var lastPassingMark: String? = null

    private var provenanceJob: Job? = null
    /**
     * False from the moment a provenance pass starts until it has written its
     * result (or given up as inconclusive). While false with a job alive, a
     * session that is otherwise sealed reads VERIFYING, not OK — so the header
     * never goes green and then orange (1102bc8: green at 1.4 s, orange at 4.5 s).
     */
    var provenanceSettled = true
        private set(value) { field = value; touch() }
    /** Identifies the pass that owns [provenanceSettled]: a cancelled pass finishing late must not mark a newer one settled. */
    private var provenanceRun = Any()
    private var dcapJob: Job? = null
    private var nrasJob: Job? = null
    private var tlsJob: Job? = null
    /**
     * The model node's TLS probe, started beside the record fetch (iOS TLSHeadStart (iOS v1.3.2)): [adopt] hands it to
     * [verifyTls] for its own (context, attempt) only; until then [tlsJob] is unset and the gate reads nothing of it.
     */
    internal val tlsHeadStart = TlsHeadStart(scope)
    internal var attestationJob: Job? = null

    /**
     * The (provider, model) the current attestation-derived state belongs to.
     * A change means a real switch → every derived field must be reset so the
     * previous model's name/images/verdict can't bleed into the new selection.
     */
    internal var attestedContext: String? = null

    init {
        // a tier list that lands from anywhere (the catalogue, the heal, the keyless load below) re-reads the verdict
        val me = java.lang.ref.WeakReference(this)
        NearAIModelCatalog.onTiersRecorded { me.get()?.let { s -> s.scope.launch { s.touch() } } }
        // a hold changed: the chip and the question read it again, and a place newly held is checked at once
        signatureHolds.onChange { held -> me.get()?.let { s -> s.scope.launch { s.touch(); if (held != null && held.equals(s.activeProviderSource()?.model, ignoreCase = true)) s.runSignatureCheck() } } }
        refreshAttestation()
    }

    // MARK: Verdict deadline (teemoon-ios VerdictDeadline.swift (iOS v1.3.2), the tier half)
    // The model: TLA+ TeemoonTrust, TierTimeout with fairness (liveness: TeemoonTrust_tier.cfg; safety:
    // TeemoonTrust_tier_safety.cfg); MAPPING's TierResolve row is the keyless fetch. The 20 s caps the
    // tier ONLY — every other leg keeps its own bounded timeout (iOS's commit also caps them; deliberately not ported).

    /** The model whose tier is being watched, and the one still unknown at the deadline (can't check, soft). */
    private var tierModel: String? = null
    private var tierGaveUpOn: String? = null
    private var tierLoadJob: kotlinx.coroutines.Job? = null
    private var tierTimerJob: kotlinx.coroutines.Job? = null

    /**
     * near.ai's tier was still unknown at [TIER_DEADLINE_MS]: can't check, never "verifying…" forever. Soft — out of
     * [verdictsPending], the send asks.
     */
    val tierGaveUp: Boolean
        get() {
            val provider = activeProviderSource() ?: return false
            if (ProviderCapability.ATTESTATION !in provider.capabilities) return false
            return tierGaveUpOn == provider.model && NearAIModelCatalog.confidentiality(provider.model) == NearAIModelCatalog.Confidentiality.UNKNOWN
        }

    /**
     * Loads near.ai's tier list for an unknown tier and starts its deadline. Independent of a key, the heal and UI-test
     * seeding: without it the tier stays unknown and the chat reads "verifying…" forever (the 1.1.0 regression).
     */
    private fun watchTier(provider: Provider) {
        if (ProviderCapability.ATTESTATION !in provider.capabilities) return
        val model = provider.model
        if (NearAIModelCatalog.confidentiality(model) != NearAIModelCatalog.Confidentiality.UNKNOWN) return
        if (tierModel != model) {
            tierLoadJob?.cancel(); tierTimerJob?.cancel(); tierLoadJob = null; tierTimerJob = null
            tierGaveUpOn = null; tierModel = model
        }
        val load = services.fetchTiers
        if (tierLoadJob == null && load != null) tierLoadJob = scope.launch {
            for (attempt in 0..TIER_RETRY_DELAYS_MS.size) {
                if (attempt > 0) delay(TIER_RETRY_DELAYS_MS[attempt - 1])
                if (runCatching { load() }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; false }) { touch(); break }
                warn("[tier] near.ai tier list attempt ${attempt + 1} failed")
            }
            if (tierModel == model) tierLoadJob = null
        }
        // Once given up, a re-verify reloads the list but the chip does not go back to "verifying…".
        val deadline = services.tierDeadlineMs ?: return
        if (tierTimerJob != null || tierGaveUpOn == model) return
        tierTimerJob = scope.launch {
            delay(deadline)
            if (tierModel == model && NearAIModelCatalog.confidentiality(model) == NearAIModelCatalog.Confidentiality.UNKNOWN) {
                warn("[tier] $model still unknown after the deadline — can't check")
                tierGaveUpOn = model; touch()
            }
            tierTimerJob = null
        }
    }

    // MARK: Request lifecycle

    /** The provider this session is currently attesting. */
    val activeProvider: Provider? get() = activeProviderSource()

    /** For the trust page alone ([TrustPageErrors]). */
    val nearFailures: NearFailureLog = services.nearFailures ?: NearFailureLog()

    /** The session's clock, for [incidentWarning] (ConfidentialSessionIncidentWarning.kt, the counterpart of iOS's +Verdict extension). */
    internal fun clockNow(): Instant = services.now()

    /** Key the TLS verifier sends to the model's direct host. */
    fun credential(forProvider: Provider): String = credentialFor(forProvider)

    // MARK: TEE context (ConfidentialSession.swift 178–203)

    /** Whether a request can be sealed right now: an attesting provider, a gated record, and a usable peer. */
    val canSeal: Boolean get() = currentPeerExists()

    /** The context for one attested request — the only place the derivation lives. */
    fun currentTeeContext(): TeeContext? = currentTeeContext(apiKey = null)

    /**
     * The context once more, for a request that waited since [previous] was derived: from the record the gate reads NOW, never
     * the older one, whose key may be the one near.ai rotated away. [previous] lends only its API key, already opened for this
     * turn (each read is a Keystore round trip on the main thread); the caller has checked that the place and its key are the
     * same. iOS port pending (1.2.2).
     */
    fun freshTeeContext(previous: TeeContext?): TeeContext? = currentTeeContext(apiKey = previous?.apiKey)?.also { if (previous?.requestLeft == true) it.noteRequestLeaves() }

    private fun currentTeeContext(apiKey: String?): TeeContext? {
        val provider = activeProviderSource() ?: return null
        if (ProviderCapability.ATTESTATION !in provider.capabilities) return null
        val record = attestation ?: return null
        // near.ai only: the transport arms the model through this when it seals a request (iOS)
        return TeeContext.from(provider, apiKey ?: credentialFor(provider), record, warn)?.also { if (provider.isNearAI) { it.sealedModels = sealedModels; it.setupID = provider.id; it.staleKeys = staleKeys } }
    }

    /**
     * Whether the current context carries an E2EE peer: the same derivation, without the API key. The peer comes from
     * the record alone, and the chip, the alert and the composer ask this on every recomposition — each ask decrypted
     * the key from the Android Keystore on the main thread (1.5 s across one chat open, verification and a send on the
     * Pixel 10 Pro, 2026-11-07). Only a request reads the key.
     */
    private fun currentPeerExists(): Boolean {
        // TeeContext.from's own conditions, and the model key's conversion, without making the peer: the chip, the alert
        // and the composer read canSeal on every recomposition, and each read drew a fresh random client key.
        // A SEND still derives its own peer in prepareTurn (one peer per send, never per record).
        val provider = activeProviderSource() ?: return false
        if (ProviderCapability.ATTESTATION !in provider.capabilities || provider.openAIBaseUrl == null) return false
        return attestation?.modelKeyUsable == true
    }

    /**
     * One turn: refresh a stale record, wait for the E2EE key if this provider
     * attests, derive the context, and open the bookkeeping. The view model
     * must not write E2EE fields itself.
     */
    suspend fun prepareTurn(place: Provider? = null): TeeContext? {
        // The turn was composed for [place]; a switch since then must not open a request on the provider now selected
        // (T3, 2026-11-06: the gate read the new provider while the turn went to the old one). No context: an
        // attested place then refuses before the wire (SendGate, NoSeal).
        if (place != null && !ownsTurn(place)) { warn("[turn] ${place.id} is no longer selected — opening nothing"); return null }
        refreshAttestationIfStale()
        val provider = activeProviderSource()
        if (provider != null && ProviderCapability.ATTESTATION in provider.capabilities) {
            val key = e2eeKey(waitingUpToMs = 15_000)
            // A verdict still in flight reads as neutral in `attestationState`,
            // so a send in that window went out on an unsettled gate — on the
            // phone, every other message to a host whose TLS check fails
            // (iOS, 2026-09-09). Settle first; the caller re-reads `sendPolicy`.
            // Only with a key: without one nothing can be sealed, the send can only be refused (SendGate, NoSeal), and no
            // verdict changes that. The settle ran all the same, 15 s more while near.ai's tier list had not been seen (a fresh
            // install), and the refusal came 30 s after the tap (1.2.2; iOS port pending (1.2.2)). Nothing suspends from here to the
            // context below, and the session runs on one thread: a key that lands after the wait is not this turn's.
            if (key != null) settleVerifiers(waitingUpToMs = verifierSettleTimeoutMs)
        }
        val context = currentTeeContext()
        beginRequest(expectingE2EE = context?.e2eePeer != null)
        return context
    }

    /** How long [prepareTurn] holds a send for the DCAP, GPU and TLS verdicts of a refresh that is still running. Tests shorten it. */
    var verifierSettleTimeoutMs: Long = 15_000

    /**
     * The first record has not arrived: the only state in which a silent
     * verifier is news. Once a record is in, VERIFYING is the provenance
     * sweep, and a slow sweep is not an unreachable verifier.
     */
    val awaitsFirstRecord: Boolean get() = attestationState == AttestationState.VERIFYING && attestation == null

    /**
     * ...and no check is running that could still bring it (1.2.2; iOS port pending (1.2.2)). The fetch has its own bounds, up to about
     * a minute when near.ai is slow, and ends in a record or in [attestationFetchFailed]; until it does, the check is running, not timed out.
     */
    /** near.ai is being asked and no record is here: the send's question says "still checking". Never once that ask has failed. */
    val noRecordYet: Boolean get() = attestation == null && attestationFetchInFlight && attestationJob?.isCancelled == false && !attestationFetchFailed
    val firstCheckEndedWithNoRecord: Boolean get() = awaitsFirstRecord && !(attestationFetchInFlight && attestationJob?.isCancelled == false)

    /**
     * What a send waits for in [prepareTurn] (end-to-end encryption looks like theater if
     * the status shows verifying and the message still goes out; iOS): a hardware verdict, a stale record's refetch or the
     * near.ai tier. It asks "still checking near.ai's hardware" at the settle timeout. Image provenance and (c) never hold a send
     * (1.1.2, iOS). TLA+ NothingPendingAtSend.
     */
    enum class PendingKind { HARDWARE }

    val pendingKind: PendingKind? get() = if (verdictsPending) PendingKind.HARDWARE else null

    /** The current attestation fetch has not finished; read by [staleRefetchPending]. */
    var attestationFetchInFlight = false
        private set(value) { field = value; touch() }
    private var attestationAttempt = 0

    /**
     * A record past [ATTESTATION_MAX_AGE_SECONDS] whose refetch is in flight: a send now would seal to the old key while
     * the new record's checks are about to run — the Pixel's 15:07:30 send, which went out at once and left the chip on
     * "verifying" for its whole reply.
     */
    val staleRefetchPending: Boolean
        get() {
            if (!attestationFetchInFlight || attestationJob?.isCancelled != false) return false
            val record = attestation ?: return false
            return recordNeedsRefetch(record)
        }

    /** The record whose gateway pin a send refused: refetched before the next send, never a hard verdict. */
    private var pinRefusedRecordKey: String? = null

    /** Past [ATTESTATION_MAX_AGE_SECONDS], or the record whose gateway pin a send refused (near.ai renewed its key). */
    fun recordNeedsRefetch(record: AttestationRecord): Boolean = recordExpired(record) || pinRefusedRecordKey == recordKeyOf(record) || staleKeys.holdsEveryKeyOf(record)

    val staleKeys = StaleKeys()

    /**
     * "Send anyway" was given for the held record after it passed its age ([confirmationKey] keeps that answer apart): the last gate and the
     * later rounds of a turn that passed the gate on it do not refuse for its age again. Read it with the gate, never after a wait.
     */
    fun ageAccepted(pending: Boolean): Boolean = heldRecordExpired && hasConfirmed(pending)

    /**
     * A send's pin was refused before any byte (formal GatewayPin Send, refused branch): nothing went out, so the turn is
     * not "sent unsealed", and the record is refetched before the next send. Never set a hard flag here.
     */
    fun gatewayPinRefused(place: Provider? = null, requestBytesWritten: Boolean = false) {
        if (place != null && !ownsTurn(place)) return
        // Neither unsealed nor sealed: the turn sent nothing (1.2.0; iOS clears lastRequestUsedE2EE). B1's arming
        // (TeeContext.noteSealedRequest) already ran as the request was handed over, and stays: it only adds a later ask.
        // Bytes were written before the refusal (iOS round 20c, 2026-12-18): something may have left sealed, and the rows
        // stay marked — so "last request used E2EE" stays as the request set it, consistent with them. The record is still
        // marked for refetch either way.
        if (!requestBytesWritten) { lastRequestUsedE2EE = null; lastSealedE2EEVersion = null }
        pinRefusedRecordKey = attestation?.let(::recordKeyOf)
        touch()   // told as every other change is: whoever watches the gate while a request is sealed must read it
    }

    /** Every pending kind: the gate, the marks and the chip read this, never [verdictsPending] alone. */
    val sendPending: Boolean get() = pendingKind != null

    /**
     * What the chip reads; the gate reads [attestationState]. Once "send anyway" answered a pending ask for this record
     * a send may leave while it runs, so the chip must not read verifying (TLA+ ChipNeverVerifyingAtSend): hardware
     * pending reads "encrypted · hardware not confirmed".
     */
    val chipState: AttestationState
        get() {
            val state = attestationState
            if (state != AttestationState.VERIFYING) return state
            if (pendingKind == null) return state
            if (!hasConfirmed(pending = true)) return state
            return AttestationState.DEGRADED
        }

    /**
     * The title's "encrypted · hardware not confirmed" (trust-caption-sealed): a soft state that asks, or a pending one
     * answered with "send anyway", whose send is still sealed and whose last request didn't go out plain.
     */
    val sealedButHardwareUnconfirmed: Boolean
        get() {
            val asksAboutHardware = sendPolicy == TrustSendPolicy.CONFIRM
            val answeredWhileChecking = chipState == AttestationState.DEGRADED && attestationState == AttestationState.VERIFYING
            return (asksAboutHardware || answeredWhileChecking) && softButSealed && lastRequestUsedE2EE != false
        }

    /**
     * The hardware kind of pending: a DCAP (which carries the trust scope's (a) and (b)), GPU (NRAS) or TLS verdict not in
     * yet, a stale record's refetch, or the near.ai tier still unknown. Image provenance and (c) never count (1.1.2).
     */
    val verdictsPending: Boolean
        get() {
            // Only an attested send has verdicts to wait for. A plain-TLS provider
            // (NVIDIA, iOS 2026-09-12) was refused with "verification is still
            // running" because a verifier cancelled on the previous near.ai
            // session still counted here.
            val provider = activeProviderSource()
            if (provider == null || ProviderCapability.ATTESTATION !in provider.capabilities) return false
            return (dcapJob != null && dcapVerification == null) ||
                (nrasJob != null && gpuAttestation == null) ||
                (tlsJob != null && tlsAttestation == null) ||
                scopesPending ||
                staleRefetchPending ||
                (NearAIModelCatalog.confidentiality(provider.model) == NearAIModelCatalog.Confidentiality.UNKNOWN && !tierGaveUp)
        }

    /** Intel's DCAP verdict has been asked and has not answered (an enclave's seal waits on it: trust-pending-state). */
    val dcapPending: Boolean get() = dcapJob != null && dcapVerification == null

    /** The TLS check has been asked and has not answered (the transport row shows it as checking: trust-pending-state Q2). */
    val tlsPending: Boolean get() = tlsJob != null && tlsAttestation == null

    /** The held record is blocked by what is known of it, and no newer record is on its way. */
    private val blockStands: Boolean
        get() = !(attestationFetchInFlight && attestationJob?.isCancelled == false) && sendPolicy == TrustSendPolicy.BLOCK &&
            blockFraming != BlockFraming.CHECKING

    /** Every check of the record in hand has ended and the send is clear: a trust question over it asks nothing any more. */
    val checkedClean: Boolean
        get() = attestation != null && activeProviderSource()?.let { ProviderCapability.ATTESTATION in it.capabilities } == true && !sendPending && sendPolicy == TrustSendPolicy.ALLOW

    /**
     * Waits until no hard-block-capable verdict is pending, or [waitingUpToMs].
     * Counted in polls rather than read off a wall clock, so a virtual-time test
     * waits the same bounded number of steps a phone does. A block no verdict still out can lift ends it too: the title says "blocked"
     * by then, and a held message said "waiting for verification" for up to 15 s more (2026-12-24). Nothing goes on such a block.
     */
    suspend fun settleVerifiers(waitingUpToMs: Long) {
        repeat((waitingUpToMs / SETTLE_POLL_MS).toInt().coerceAtLeast(1)) {
            if (!sendPending || blockStands) return
            delay(SETTLE_POLL_MS)
        }
    }

    /**
     * Nothing was sent: a refusal before the wire. Must not read as an
     * unsealed request — `beginRequest(expectingE2EE = false)` followed by an
     * outcome did, and once the key arrived `degradeIsHardFailure` called it
     * plaintext-went-out, a hard block only a provider switch cleared.
     */
    fun abandonTurn(reason: String?) {
        if (leftUnsealed) return
        lastRequestUsedE2EE = null
        lastSealedE2EEVersion = null
        lastE2EEFailReason = reason
    }

    /**
     * Optimistically records that a sealed request is starting; the actual
     * outcome arrives via [recordRequestOutcome]. With nothing to seal to
     * nothing is recorded: the turn has sent nothing, and "went out
     * unencrypted" is evidence ([degradeIsHardFailure]). Until 2026-12-24 a
     * held message read "verification failed" from it. What an earlier
     * request did stays; [unsealedRequestLeaves] is where this one's is written.
     */
    fun beginRequest(expectingE2EE: Boolean) {
        if (leftUnsealed) return
        lastRequestUsedE2EE = if (expectingE2EE) true else null
        lastE2EEFailReason = null
    }

    /** A request really left unsealed under the held record: evidence until a new one ([adopt]). Preparing, refusing or giving up a turn sends nothing: none says it, none takes it back. */
    private val leftUnsealed: Boolean
        get() = lastRequestUsedE2EE == false && attestation != null && activeProviderSource()?.let { ProviderCapability.ATTESTATION in it.capabilities } == true

    /** A turn's request is handed to the network without a seal: from here it counts as one, whatever becomes of it. */
    fun unsealedRequestLeaves() { lastRequestUsedE2EE = false }

    /** Whether [place] — the provider and model a turn was sent to — is still the one selected. */
    fun ownsTurn(place: Provider): Boolean = activeProviderSource()?.let { it.id == place.id && it.model == place.model } == true

    /** What a failed request reports back: the HTTP status, if any, and its user-facing line. */
    data class RequestError(val httpStatus: Int?, val userMessage: String,
        /** The turn's gateway pin refused the connection (GatewayPinRefused): nothing was sent (1.2.0, iOS). */
        val gatewayPinRefused: Boolean = false,
        /** ...after request bytes were written (GatewayPinRefused.requestBytesWritten): not "nothing was sent". */
        val requestBytesWritten: Boolean = false)

    /**
     * Records the actual outcome of a completed request: whether E2EE was
     * active on the wire ([isE2EEActive], null when no request completed), the
     * session message count, and a human-readable reason when E2EE failed.
     * [sentOn]: the record of the reply's own mark ([sentBeforeConfirmedMark]), null for one that went out over a confirmed record. The held record may be another by now.
     */
    fun recordRequestOutcome(isE2EEActive: Boolean?, error: RequestError?, requestHeaders: Map<String, String>? = null, sentOn: String? = null) {
        if (isE2EEActive != null) {
            lastRequestUsedE2EE = isE2EEActive
            lastSealedE2EEVersion = if (isE2EEActive) E2EEVersionCopy.version(requestHeaders) else null
            // one sent + one received; a reply sent while its record was still being checked counts only once that
            // record passes, and never once it failed (SentBeforeConfirmed.countsAsE2EE)
            if (isE2EEActive) when (sentOn) {
                null -> e2eeMessageCount += 2
                in neverConfirmed -> Unit
                in awaitingSettle -> heldE2EE[sentOn] = (heldE2EE[sentOn] ?: 0) + 2
                else -> e2eeMessageCount += 2
            }
        }
        if (lastRequestUsedE2EE != true && error != null) {
            lastE2EEFailReason = error.httpStatus?.let { "the server rejected the request (http $it)." } ?: error.userMessage
        }
    }

    /** Records the outcome of one response's signature verification in the session history counters. */
    fun recordVerification(verification: ResponseVerification) {
        when (verification) {
            is ResponseVerification.Verified -> verifiedResponseCount += 1
            is ResponseVerification.Unverified -> when (verification.reason) {
                is ResponseVerification.UnverifiedReason.GatewayTrustOnly -> gatewayTrustResponseCount += 1
                is ResponseVerification.UnverifiedReason.SignatureMismatch -> mismatchedResponseCount += 1
                is ResponseVerification.UnverifiedReason.ContentMismatch -> mismatchedResponseCount += 1
                else -> Unit
            }
        }
    }

    private class ReplySignature(val place: Provider) { var stored = false; var verified = false }
    /** This session's replies by chat, and whether each one's signature was verified. For the "signed" step alone: the lock and the gate never read it. */
    private val replySigned = HashMap<String, HashMap<String, ReplySignature>>()

    /** [reply]'s signature check answered, whichever place is active by now. Anything but verified stays unverified. */
    fun signatureAnswered(verification: ResponseVerification, reply: String, place: Provider, chat: String) {
        if (verification !is ResponseVerification.Verified) return
        replySigned.getOrPut(chat, ::HashMap).getOrPut(reply) { ReplySignature(place) }.verified = true; touch()
    }

    /** [reply] is in its chat: it counts from here, with or without a signature. [rows]: the chat's messages now; one that is gone (retried, deleted) doesn't count. */
    fun replyEnded(reply: String, place: Provider, chat: String, rows: Set<String>) {
        val replies = replySigned.getOrPut(chat, ::HashMap)
        replies.entries.removeAll { it.value.stored && it.key !in rows }
        replies.getOrPut(reply) { ReplySignature(place) }.stored = true; touch()
    }

    /** [chat]'s replies from the model in use, this session: null, none; DONE, each one's signature was verified; PENDING, one has none (not fetched yet, or never came). */
    fun replySignatures(chat: String?): StepState? {
        val replies = replySigned[chat ?: return null]?.values.orEmpty().filter { it.stored && ownsTurn(it.place) }
        return if (replies.isEmpty()) null else if (replies.all { it.verified }) StepState.DONE else StepState.PENDING
    }

    /**
     * Close the turn. Outcome and (optional) signature check are recorded here
     * so the view-model does not increment counters.
     */
    fun finishTurn(isE2EEActive: Boolean?, error: RequestError?, verification: ResponseVerification?, place: Provider? = null, requestHeaders: Map<String, String>? = null,
                   /** As [recordRequestOutcome]'s. */ sentOn: String? = null) {
        // A turn that ends after a switch books nothing on the provider now selected: B never earned A's "E2EE used",
        // its message count or its verified responses (T3, 2026-11-06).
        if (place != null && !ownsTurn(place)) { warn("[turn] ${place.id} finished after a switch — not booked"); return }
        recordRequestOutcome(isE2EEActive, error, requestHeaders, sentOn)
        attestation?.takeIf(staleKeys::holdsAny)?.let { refreshAttestation(keepExisting = true) }
        // After the outcome, before anything reads the turn's E2EE flag: a refused pin sent nothing (1.2.0, iOS).
        if (error?.gatewayPinRefused == true) gatewayPinRefused(place, requestBytesWritten = error.requestBytesWritten)
        verification?.let { recordVerification(it) }
    }

    // MARK: Awaitable operations

    /**
     * The model's Ed25519 E2EE key, waiting up to [timeoutMs] for the in-flight
     * attestation fetch (which retries with backoff — the model TEE may be
     * cold-starting). Returns null if the key is still unavailable.
     * The limit is elapsed time, not the wall clock's: a clock set back during the wait made it that much longer (1.2.2;
     * iOS port pending (1.2.2)). Elapsed time stops while the phone sleeps, as the fetch it waits for does.
     */
    suspend fun e2eeKey(waitingUpToMs: Long): NearSealedKey? {
        // Poll, never `attestationJob?.join()`: a hung fetch would outlast the deadline (iOS; found here).
        withTimeoutOrNull(waitingUpToMs) {
            while (attestation?.sealedKey == null) {
                // A fetch that failed brings no key: the ask is due now (iOS, sendgate.json `sendRefetchRule`).
                if (attestationFetchFailed && !attestationFetchInFlight) break
                // the key comes with the record (2026-12-22): one that has none, and no check running, has none to wait for
                if (attestation != null && attestationJob != null && !attestationFetchInFlight) break
                delay(250)
            }
        }
        return attestation?.sealedKey
    }

    /**
     * Waits (up to [waitingUpToMs]) until the current refresh produced a record
     * or failed, so callers can react to the outcome instead of polling fields.
     */
    suspend fun attestationOutcome(waitingUpToMs: Long) {
        // elapsed time, as [e2eeKey]'s: a clock set back never makes the wait longer
        withTimeoutOrNull(waitingUpToMs) {
            while (true) {
                // Not while a fetch is in flight (iOS port pending (1.2.2); formal ReverifyReadsItsOwnFetch): a re-verify keeps
                // the old record on screen, so "a record is there" answered at once with the verdict the re-verify was meant to replace.
                if (attestationFetchInFlight && attestationJob?.isCancelled == false) { delay(250); continue }
                if (attestation != null || attestationFetchFailed) break
                delay(250)
            }
        }
    }

    /**
     * A user re-verify's wait (iOS port pending (1.2.2); iOS leads logic): until no fetch is in
     * flight, the one the re-verify started or the one that replaced it (a switch's fetch included), with no deadline of its own. The fetch
     * is what bounds it: every leg has its own timeout and retry budget (AttestationService: 15 s calls, 3 tries, the model leg's wait), about
     * a minute when near.ai is down, and [reverifying] shows the progress meanwhile. A cap here (Android's 10 s) answered a re-verify still
     * running from the record it was meant to replace. A cancelled job with nothing replacing it ends the wait: nothing will land.
     */
    suspend fun reverifyOutcome() {
        while (attestationFetchInFlight && attestationJob?.isCancelled == false) delay(250)
    }

    // MARK: Attestation lifecycle (ConfidentialSession+Refresh.swift)

    /**
     * Cancels any in-flight fetch and starts a new one if the active provider
     * supports attestation. When [keepExisting] is true, the current record
     * stays visible while the fresh one loads (the "verify now" button, so the
     * sheet doesn't flash to a loading state).
     */
    fun refreshAttestation(keepExisting: Boolean = false, userReverify: Boolean = false) {
        // Previews and capture harnesses must never touch the network: the
        // attestation pipeline (gateway + racing model fetch, Intel PCS,
        // GitHub, NVIDIA) would hang the sandbox, and a near.ai outage during a
        // tour run stamped "(refresh failed)" onto the verified-ladder screenshot.
        // back at a place held while another was open: its check was still to be made
        if (signatureHold?.phase == SignatureHold.Phase.DUE) scope.launch { kotlinx.coroutines.yield(); runSignatureCheck() }
        if (services.skipLiveAttestation) return
        // The DEBUG door iOS has (UITEST_SEED_ATTESTATION=degraded): no fetch, the record stays empty and the fetch
        // reads as failed, so the state is DEGRADED (soft) and the first send asks. Only the seeding build's
        // TrustSeedSource answers it; the store build's is None.
        if (trustSeeds.seededDegraded) { attestationJob?.cancel(); attestation = null; attestationFetchFailed = true; touch(); return }
        // e2eeUnavailable: no live fetch, so no Ed25519 key and no E2EE peer, while the seeded verdict answers OK
        if (trustSeeds.verdict?.suppressLiveAttestation == true) { attestationJob?.cancel(); touch(); return }
        if (trustSeeds.plantsPendingVerifier) {
            if (tlsJob == null && activeProviderSource()?.let { ProviderCapability.ATTESTATION in it.capabilities } == true)
                tlsJob = scope.launch { delay(600_000) }
            touch(); return
        }
        // Display only: what had failed before this fetch, read before the failed-fetch flags are cleared below. A refresh that
        // replaces a fetch in flight keeps the one before it: mid-fetch the flags are already clear and would read as "nothing had failed".
        if (!attestationFetchInFlight) failedBeforeFetch = checkFailure()
        if (userReverify && !(userReverifyPending && attestationFetchInFlight)) reverifyBefore = failedBeforeFetch
        attestationJob?.cancel()
        againJob?.cancel(); againJob = null; endJob?.cancel(); returnedMeanwhile = false; againTries = 0
        tlsHeadStart.cancel()   // the replaced fetch's probe answers nobody (iOS: start() cancels it, or take() for another attempt)
        // a re-verify in progress carries to the fetch that replaces its own; set again only if a fetch starts below
        val carriesReverify = userReverify || (userReverifyPending && attestationFetchInFlight)
        userReverifyPending = false
        attestationFetchInFlight = false
        attestationAttempt += 1
        attestationFetchFailed = false
        attestationKeyRejected = false
        // One refresh's answer, not the session's: a later refresh that fails must read DEGRADED, not NONE.
        noConfidentialEndpoint = false
        // A genuine provider *or model* switch must reset every piece of
        // attestation-derived state — otherwise the previous model's name,
        // images, drift and verdict bleed into the new selection. This clear
        // fires on a context change REGARDLESS of keepExisting: keepExisting
        // only preserves state for the SAME context (re-verify, staleness,
        // foreground refreshes). Gating it on !keepExisting was a trap — the
        // first keepExisting refresh after a switch (the re-verify button, the
        // pre-send staleness check) recorded the new context without clearing,
        // so no later refresh ever saw a change, and the old model's state
        // stuck permanently (observed: GLM-5.1 → 5.2 still showing 5.1).
        val provider = activeProviderSource()
        provider?.let(::watchTier)
        val context = provider?.let { "${it.id}|${it.model}" }
        warn("[refresh] context ${attestedContext ?: "nil"} -> ${context ?: "nil"} keepExisting=$keepExisting")
        // iOS port pending (1.2.2): near.ai's directory is asked again, inside its hour's cache, before a user re-verify
        // and before a refetch that replaces a record whose GPU-node leg gave no report. That record is the sign of a stale host: the
        // directory had moved the model, the GPU leg kept asking the old host, and "couldn't reach the attestation server" survived
        // every re-verify until a relaunch. Read before the switch clear below: on a switch nothing of this context is replaced.
        val replacing = if (context == attestedContext) attestation else null
        val reloadDirectory = userReverify || (replacing != null && replacing.gpuNodeReport == null)
        // the check before this one ended for want of the directory: it is asked now, not a minute after it failed
        val directoryNow = context == attestedContext && directoryUnreached
        // The first refresh after launch is not a switch: what the store holds for this provider and model stays.
        // Leaving a context drops what was known about it, from memory and from the store.
        ensureKnownLoaded()
        val launch = attestedContext == null && (knownContext == null || knownContext == context)
        if (context != attestedContext) clearDerivedState(resetCounts = true, keepKnown = launch)
        // another place was opened: a "send" not yet taken stays behind
        if (attestedContext != context) signatureHolds.revokeReleases()
        attestedContext = context
        // what is known is the new context's from here on, read before anything asks the gate about it
        if (knownContext != context) { knownLoaded = false; knownContext = null; knownRunning = emptySet(); knownRecipe = null; knownOverflow = null; knownSettledFor = null }
        ensureKnownLoaded()
        if (provider == null || ProviderCapability.ATTESTATION !in provider.capabilities) {
            attestation = null
            return
        }
        val base = provider.openAIBaseUrl ?: run { attestation = null; return }
        // the modules load beside the fetch, not after it (Services.warmVerifiers; once per process, decides nothing)
        if (provider.isNearAI) services.warmVerifiers?.invoke()
        val provID = provider.id
        val apiKey = credentialFor(provider)
        directHostMissing = false; directoryUnreached = false
        attestationAttemptedAt = services.now()
        val attempt = attestationAttempt
        userReverifyPending = carriesReverify
        attestationFetchInFlight = true
        val legLog = FetchLegLog()
        val gpu = gpuSeam()?.let { ask -> GpuAnswers(scope, offMainContext, ask) }
        var adopted = false
        attestationJob = scope.launch {
          try {
            // Adopt results only while this job still speaks for the CURRENT
            // (provider, model): a cancelled-but-completing fetch from the
            // previous selection must never write its record back over the
            // fresh state (the second half of the switch-staleness bug — the
            // context clear alone can't stop an in-flight task that is already
            // past its last cancellation checkpoint).
            try {
                // near.ai's live /endpoints directory is the only host map:
                // without the model's direct host the model-enclave manifest is
                // never fetched and the E2EE key cannot bind to the node.
                // The saved copy starts the check, and the directory is asked beside it (docs/SDK_ADOPTION.md, section 3.1). A stale copy can
                // only mis-aim the node's own report and the TLS probe, never a key: the key comes from the gateway's list. When the directory
                // names another host, those two run again there; after the adopt, one refetch does it.
                // The reload first: its own 60 s floor after a failed fetch holds; a failed reload keeps the last good map.
                val saved = services.savedDirectBase(provider.model)
                if (!isActive || attestedContext != context) return@launch
                suspend fun directory(): String? = CheckTimes.timed("near.ai's directory") {
                    if (directoryNow) services.askDirectoryNow?.invoke() else if (reloadDirectory) services.reloadDirectory?.invoke(); services.directBase(provider.model) }
                val moved = if (saved == null) null else async { try { directory()?.takeIf { it != saved } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { warn("[refresh] the directory: $e"); null } }
                // No saved copy (a first check): the gateway's report and the list need no direct host, so they are asked for beside the directory
                // and only the node's own legs wait for it. A model it lists no host for ends below as before, and what was asked is dropped. Not when
                // the directory is asked again first ([reloadDirectory]): that check replaces a record, and its order stays.
                val asked = if (saved == null && !reloadDirectory) CompletableDeferred<String?>() else null
                val early = asked?.let { host -> async { runCatching { fetchRecord(base, apiKey, provider, "", legLog, linksFor(gpu, null) { host.await() }) } } }
                var gpuNodeUrl = saved ?: try { directory().also { asked?.complete(it) } } catch (e: Throwable) { early?.cancel(); throw e }
                if (!isActive || attestedContext != context) return@launch
                if (gpuNodeUrl == null) {
                    // See [outcomeWhenNoDirectHost].
                    // NONE — "ordinary model, nothing to verify" — is honest ONLY
                    // for a tier that claims no encryption: proxied, or attested
                    // third-party, neither of which has a confidential endpoint by
                    // design.
                    //
                    // An OWN-FLEET model with no host is unexplained: a cold
                    // directory, a failed fetch, or a gap in the published map.
                    // All three mean "couldn't check", and NONE there sends in the
                    // clear under a row that says end-to-end encrypted. Degrade
                    // instead, so the send asks first.
                    early?.cancel()
                    val outcome = outcomeWhenNoDirectHost(provider.model)
                    if (!isActive || attestedContext != context) return@launch
                    if (outcome == MissingHostOutcome.DEGRADED) {
                        warn("[refresh] no direct host for own-fleet model=${provider.model} — degraded, not NONE")
                        attestation = null
                        attestationFetchFailed = true
                        // a directory that didn't answer lists nothing: near.ai wasn't reached
                        if (services.directoryUnreached()) directoryUnreached = true else directHostMissing = true
                        return@launch
                    }
                    noConfidentialEndpoint = true
                    attestation = null
                    return@launch
                }
                noConfidentialEndpoint = false
                // Beside the fetch, not after it: the probe needs only the direct host, the one this record is fetched
                // from. `adopt` takes it for this attempt; a fetch that adopts nothing cancels it (finally, below). A probe that
                // finished early is read in the step right after adopt, as a fast probe always could be.
                // Either seam starts it: the app sets only the typed one (checkTls), so a head start keyed on verifyTls alone never ran there.
                fun probe(host: String) = tlsSeam()?.let { seam -> tlsHeadStart.start(context, attempt) { probeTls(seam, host) } }
                probe(gpuNodeUrl)
                val watch = moved?.let { launch {
                    val host = it.await() ?: return@launch
                    if (attestationAttempt != attempt) return@launch
                    warn("[refresh] near.ai's directory moved ${provider.model} to $host")
                    if (adopted) refreshAttestation(keepExisting = true) else { gpuNodeUrl = host; probe(host) }
                } }
                warn("[refresh] fetching model=${provider.model} gpuNode=$gpuNodeUrl")
                // each leg's answers are noted while this log is bound (display only); NVIDIA is asked the moment the list lands
                val record = early?.await()?.getOrThrow() ?: fetchRecord(base, apiKey, provider, gpuNodeUrl, legLog, linksFor(gpu, moved?.let { m -> { m.await() } }))
                if (!isActive || attestedContext != context || trustSeeds.seededDegraded) {
                    warn("Discarding stale attestation result (context switched mid-fetch)")
                    return@launch
                }
                verifyValues = verifyValues.copy(fetch = legLog.snapshot)
                // the record's scopes before its DCAP answer, derived off the main thread (android-only, see nearScope): adopt reads them as a field
                // and the trust ladder's parses of its own manifest, before the model layer lands (EnclaveGrouping.warmParses)
                // over the compose files that stay when it is adopted ([verifyDcap]): derived over none, the first read after the adopt missed
                offMain { EnclaveGrouping(record, null, null, null).warmParses(); record.warmReads() }
                val derived = scopesOf(record, null, ::keptFetches)
                if (!isActive || attestedContext != context || trustSeeds.seededDegraded) {
                    warn("Discarding stale attestation result (context switched mid-fetch)")
                    return@launch
                }
                warn("[refresh] adopting record model=${record.model ?: "nil"} composePath=${record.modelComposePath ?: "nil"}")
                adopted = true
                CheckTimes.at("the record adopted")
                adopt(record, provider, gpuNodeUrl, gpu, derived)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                warn("Attestation fetch failed: $e")
                if (!isActive || attestedContext != context) return@launch
                verifyValues = verifyValues.copy(fetch = legLog.snapshot)
                // Keep the cached record for E2EE — a stale key is better than plaintext.
                if (attestation?.providerID == provID) warn("Keeping cached attestation")
                // typed, never read off the message (1.1.2): near.ai rejected the key, so no retry with it can pass
                attestationKeyRejected = AttestationFetchFailure.of(e) == AttestationFetchFailure.KEY_REJECTED
                attestationFetchFailed = true
            }
          } finally {
            if (attestationAttempt == attempt) {
                // Display only: a user re-verify whose fetch ran to its end, record or failure, is an attempt with a time. Set before
                // the in-flight flag's touch, so the snapshot that first reads "not re-verifying" already has it. A cancelled fetch isn't one.
                // A later fetch nobody asked for (a return, staleness) that ran to its end replaces it: the line speaks of the latest check.
                if (isActive) lastReverify = if (userReverifyPending) ReverifyAttempt(services.now(), reverifyBefore) else null
                userReverifyPending = false; attestationFetchInFlight = false
            }
            // Discarded (switch), empty, failed or cancelled: no record adopted, so its probe and NVIDIA's answers write no verdict. After an
            // adopt, take() already emptied the slot and this is a no-op.
            tlsHeadStart.cancel(attempt)
            if (!adopted) gpu?.cancel()
            // the network came back while a fetch that then failed was out: nothing else would ask again
            if (isActive && !adopted && attestationAttempt == attempt && attestationFetchFailed) checkEnded(attempt)
          }
        }
    }

    private fun linksFor(gpu: GpuAnswers<GpuAnswer>?, movedHost: (suspend () -> String?)?, nodeHost: (suspend () -> String?)? = null) =
        FetchLinks(onList = { payloads, nonce -> gpu?.let { g -> payloads.forEach { g.of(it, nonce) } } }, movedHost = movedHost, nodeHost = nodeHost)

    private suspend fun fetchRecord(base: String, apiKey: String, provider: Provider, node: String, legLog: FetchLegLog, links: FetchLinks): AttestationRecord {
        val fetch = services.fetchRecord ?: throw IllegalStateException("AttestationService is not ported — no record can be fetched; failing closed")
        val askedAtBootMs = services.bootClockMs()
        return CheckTimes.timed("the record fetched and checked") { withContext(legLog + links + front) { fetch(base, apiKey, provider.model, provider.id, node) } }
            .also { it.askedAtBootMs = askedAtBootMs }
    }

    /**
     * Resets all attestation-derived display state on a provider/model switch
     * so nothing from the previous selection bleeds into the new one. Cancels
     * the in-flight verify jobs too. Counts are per-context, so they reset on a
     * real switch but not on an in-place re-verify (keepExisting).
     */
    fun clearDerivedState(resetCounts: Boolean, keepKnown: Boolean = false) = oneStep {
        provenanceJob?.cancel()
        // Cancel AND drop the handles: a cancelled verifier never answers, and
        // a handle with no answer reads as a verdict still pending.
        againJob?.cancel(); againJob = null; endJob?.cancel(); endJob = null; returnedMeanwhile = false; againTries = 0
        dcapJob?.cancel(); dcapJob = null
        composeFilesJob?.cancel(); composeFilesJob = null; composeWalk = null; composeFileFetches = emptyMap(); composeBodies = emptyMap()
        scopesJob?.cancel(); derivedScopes = null; readScopes = null
        // a known mismatch is about one provider and model: a switch takes it out of memory and leaves it stored, so coming back restores
        // it (kit sendgate 0.9.13; until then the switch deleted it).
        // [keepKnown]: the first refresh after launch, which is no switch — what was stored for this context still stands.
        if (keepKnown) knownSettledFor = null else dropKnown()
        nrasJob?.cancel(); nrasJob = null
        tlsJob?.cancel(); tlsJob = null
        tlsHeadStart.cancel()
        attestation = null
        noConfidentialEndpoint = false
        directHostMissing = false; directoryUnreached = false
        modelArtifact = null
        imageProvenance = null
        provenanceUnchecked = false
        recipePass = null
        modelLayerManifest = null
        dcapVerification = null
        gpuAttestation = null
        tlsAttestation = null
        verifyValues = VerifyValues()
        lastRequestUsedE2EE = null
        lastSealedE2EEVersion = null
        lastE2EEFailReason = null
        if (resetCounts) {
            // a re-verify attempt is this provider and model's: a switch shows none
            lastReverify = null; reverifyBefore = null; failedBeforeFetch = null
            verifiedResponseCount = 0
            mismatchedResponseCount = 0
            clearedMismatchCount = 0
            gatewayTrustResponseCount = 0
        }
    }

    /**
     * Refetches attestation if the current record is older than
     * [ATTESTATION_MAX_AGE_SECONDS] or if the Ed25519 key is missing (e.g. the
     * model TEE was cold-starting during the initial fetch). Called before each
     * generation to keep the Ed25519 key fresh.
     */
    /**
     * The trust sheet's re-verify (iOS port pending (1.2.2)): the same refresh as before, keeping the record on screen,
     * but a USER re-verify: near.ai's directory is asked again before the host is resolved ([Services.reloadDirectory]).
     */
    fun reverify() = refreshAttestation(keepExisting = true, userReverify = true)

    /**
     * A user re-verify ([reverify], [retryVerification]) asked, and a fetch is still in flight (iOS port pending (1.2.2);
     * TLA+ TeemoonTrust ReverifyDone is guarded on ~fetching). The trust page's re-verify shows the small progress indicator and
     * is disabled, the title lock breathes as it does while verifying. Display only: no gate reads it, so the send block is the same
     * with it on or off. A refresh that replaces the re-verify's fetch (staleness, a return) carries it: the re-verify is done when NO
     * fetch is in flight, not when its own was cancelled.
     */
    val reverifying: Boolean get() = userReverifyPending && attestationFetchInFlight && attestationJob?.isCancelled == false
    private var userReverifyPending = false

    /**
     * The last user re-verify whose fetch ended, for this provider and model (#131; Android leads, iOS port pending (1.2.2)). The trust
     * page's status line reads it ([ReverifyStatus]): the time it ended and what had failed when it was asked, so a second failure
     * doesn't look like nothing happened. Display only: no gate reads it, and it is gone on a switch ([clearDerivedState]).
     */
    var lastReverify: ReverifyAttempt? = null
        private set
    private var reverifyBefore: CheckFailure? = null
    private var failedBeforeFetch: CheckFailure? = null

    /**
     * The send ask's "retry check" (1.1.2, iOS): a refetch already in flight for this provider and model answers it. Never
     * start a second on top (each asks near.ai for a fresh record and list, and cancels the one in flight). A provider or model switch,
     * and a retry with nothing in flight, still refetch. The trust sheet's "re-verify" stays [refreshAttestation].
     */
    fun retryVerification() {
        val context = activeProviderSource()?.let { "${it.id}|${it.model}" }
        // Joined, not restarted: the retry waits for this fetch (reverifyOutcome), so it shows as the re-verify it is
        if (attestationFetchInFlight && attestationJob?.isCancelled == false && context == attestedContext) {
            if (!userReverifyPending) reverifyBefore = failedBeforeFetch   // what had failed before the fetch the retry joins
            userReverifyPending = true; touch(); return
        }
        // a user's retry is a user re-verify: the directory is asked again first
        refreshAttestation(keepExisting = true, userReverify = true)
    }

    /**
     * The composer's confirm/block ask (sendgate.json `sendRefetchRule` 0.9.1; iOS ConfidentialSession.refetchBeforeAsk (iOS v1.3.2)): when
     * [sendRefetches] says so, ask near.ai once and wait for that answer, a record or a failure, or a switch, up to [waitingUpToMs]. True:
     * the caller re-reads the gate, once (TLA+ KeyRejectedFirstSend). Before it a CONFIRM or BLOCK never reached [prepareTurn], so
     * the first send after a key saved offline asked from the offline answer (after-112 B_nearai routes 1 and 2, 2026-11-27).
     */
    suspend fun refetchFailedBeforeAsk(waitingUpToMs: Long): Boolean {
        if (!sendRefetchDue) return false
        val context = attestedContext
        refreshAttestation()
        // counted in polls (iOS: 100 ms sleeps against a deadline), so a virtual-time test waits the same bounded number of steps
        repeat((waitingUpToMs / SETTLE_POLL_MS).toInt().coerceAtLeast(1)) {
            if (attestedContext != context || attestation != null || attestationFetchFailed) return true
            delay(SETTLE_POLL_MS)
        }
        return true
    }

    /** [sendRefetches] over this session, for an attested provider: the composer reads it before it asks. */
    val sendRefetchDue: Boolean
        get() = activeProviderSource()?.let { ProviderCapability.ATTESTATION in it.capabilities } == true && sendRefetchRule

    private val sendRefetchRule: Boolean
        get() = sendRefetches(hasRecord = attestation != null, lastFetchFailed = attestationFetchFailed,
        keyRejected = attestationKeyRejected, secondsSinceAttempt = attestationAttemptedAt?.let { services.now().epochSecond - it.epochSecond })

    /**
     * The app came back to the foreground, or the network came back (1.1.2 device review, Pixel 81c12253 shots 09-10): a record that
     * failed as unavailable is asked for again, so the header stops reading the offline answer without a manual re-verify. The send
     * path already refetches before it asks (sendgate 0.9.1 sendRefetchRule); this is the display's half. Only a failed fetch with
     * nothing in flight acts, through [returnRefetches]: near.ai's rejection of the key still waits out its interval, and a latest
     * fetch that passed is left alone. A record cached beside the failure no longer stops it. Event-driven, never a
     * polling loop.
     *
     * Android leads this: iOS release/1.1.2 has no foreground or connectivity refetch (teemoonApp's scenePhase only warms the
     * downloader; NetworkPathObserver feeds the download gate), so the same stale header is there too.
     */
    fun refetchUnavailable() {
        if (attestationFetchInFlight && attestationJob?.isCancelled == false || endJob?.isActive == true) { returnedMeanwhile = true; return }
        // a record that came while a service did not (Intel, AMD, NVIDIA, near.ai's list, the node): the check is made again, unless one is waiting out a busy service
        if (!attestationFetchFailed) { if (againJob?.isActive != true && unreached() != null) checkAgain(); return }
        // iOS port pending (1.2.2); formal RefetchAfterFailedFetch: a failed latest fetch is asked again whether or not a
        // record is cached. refreshAttestationIfStale read only staleness once a record existed, so a refetch that failed beside a
        // record still in its age was never asked again and "couldn't reach the attestation server" stood until a relaunch.
        if (returnRefetchRule) refreshAttestation(keepExisting = true)
    }

    /** [returnRefetches] over this session. */
    private val returnRefetchRule: Boolean
        get() = returnRefetches(lastFetchFailed = attestationFetchFailed, keyRejected = attestationKeyRejected,
            secondsSinceAttempt = attestationAttemptedAt?.let { services.now().epochSecond - it.epochSecond })

    /**
     * A return to the foreground or a share arriving (iOS ConfidentialSession+Refresh.refreshOnReturn (iOS v1.3.2)): the
     * refetch the next send's [prepareTurn] would start, started now. A record over [ATTESTATION_MAX_AGE_SECONDS] old, or one with no
     * key, is asked for again ([refreshAttestationIfStale]'s rule); with no record only [refetchUnavailable]'s failed-fetch rule acts.
     * Once per return, never on a timer; a fetch in flight is never doubled. The gate is unchanged: the send still waits on the same
     * fetch and verdicts, it just finds them further along. A shared photo has no typing to hide a fetch started at the tap.
     */
    fun refreshOnReturn() {
        if (attestationFetchInFlight && attestationJob?.isCancelled == false) return
        // a failed latest fetch first, record or not: its rule, including a rejected key's interval, is refetchUnavailable's
        if (attestationFetchFailed || attestation == null || unreached() != null) { refetchUnavailable(); return }
        refreshAttestationIfStale()
    }

    fun refreshAttestationIfStale() {
        val record = attestation ?: run {
            // A failed fetch is retried, at most once a minute: a directory
            // that lagged the catalogue, or a server that was down, must not
            // stay degraded until a provider switch (iOS).
            // 1.1.2 (iOS, sendgate.json sendRefetchRule): an unreachable answer is retried at once, since it may be stale (a key
            // saved offline); only near.ai's own rejection of the key waits out the interval ([sendRefetches]).
            if (sendRefetchRule) refreshAttestation()
            return
        }
        // Never start over a refetch that is still out: one slower than the gap between two sends would never land (security review, 2026-12-23).
        if (attestationFetchInFlight && attestationJob?.isCancelled == false) return
        val age = services.now().epochSecond - record.fetchedAt.epochSecond
        val keyMissing = record.sealedKey == null
        if (recordNeedsRefetch(record) || keyMissing) {
            warn("Attestation refetch: ${if (keyMissing) "encryption key missing" else "stale (${age}s old)"}")
            refreshAttestation(keepExisting = true)
        }
    }

    // MARK: The four post-fetch checks (ConfidentialSession+Verifiers.swift)

    /**
     * Verifies image provenance for the record's manifests (async, off the
     * attestation fetch). Fail-closed: any fetch/verify failure yields an
     * Incomplete result, which degrades the security state. Skipped when there
     * is no manifest to check.
     */
    fun verifyImageProvenance(record: AttestationRecord) {
        provenanceJob?.cancel()
        // A transient pass keeps this, for the same record only; only evidence replaces it. A re-verify that landed
        // on another node showed the old node's digests (T2, 2026-11-06; iOS provenanceKey).
        val key = provenanceKey(record)
        val previous = if (provenanceKey == key) imageProvenance else null
        // A recipe mismatch is evidence: it stands across a refresh (audit LOW, iOS audit relayed by release 2026-12-09). Reset to null,
        // the next sealed send went out while the recipe was fetched again (provenance never holds a send), and a transient re-fetch
        // left it green.
        // Round 3 (kit sendgate 0.9.10 `known: recipe`): it stands for this provider and model whatever the
        // refreshed record names — until then a record naming the recipe at another commit, or another node's manifests, was "a new
        // identity judged afresh" and dropped the block while its own fetch was out or failed. Only a fresh comparison that MATCHES ends
        // it (ModelLayerFetch.Verified below; until then a verified re-fetch of the same file was ignored too). A fetch failure, a fetch
        // still out and a record with no recipe to compare never do; a provider or model switch does (clearDerivedState).
        // Round 4 (kit sendgate 0.9.11): the mismatch is [knownRecipe], stored with the known running files, so it survives a restart too;
        // the pass below writes only its own result ([recipePass]) and [settleKnownRecipe] says whether that ends what is known.
        settleKnownRecipe()
        imageProvenance = null
        provenanceUnchecked = false
        provenanceKey = key
        modelLayerVerification = null
        verifyValues = verifyValues.copy(recipe = null)
        modelLayerManifest = null
        modelArtifact = null
        provenanceSettled = true
        // Both attested container sets: the gateway CVM's manifest and the
        // model node's own manifest (the enclave that reads plaintext).
        val manifests = listOf("gateway" to (record.composeManifest ?: ""), "model" to (record.gpuNodeComposeManifest ?: ""))
            .filter { it.second.isNotEmpty() }
        if (manifests.isEmpty() && record.modelComposeCommit == null) return
        val verifyManifests = services.verifyManifests ?: return   // ProvenanceService not ported: stays pending
        provenanceSettled = false
        val run = Any()
        provenanceRun = run
        provenanceJob = scope.launch {
          try {
            afterNvidia()
            if (!isActive) return@launch
            val all = ArrayList(manifests)
            var layerVerification: ModelLayerVerification? = null
            var recipe: RecipeDigests? = null
            // The inference layer: fetch the model YAML at the attested
            // commit/path and hash-check it against the pinned value — extending
            // per-image provenance one level down. The three outcomes are
            // distinct: a HashMismatch is fail-closed (degrades via
            // modelComposeIntegrityFailed); a FetchFailed is transient (advisory
            // only, never a tamper accusation).
            val path = record.modelComposePath; val commit = record.modelComposeCommit; val sha = record.modelFileHash
            val fetchLayer = services.fetchModelLayerManifest
            if (path != null && commit != null && sha != null && fetchLayer != null) {
                when (val fetched = fetchLayer(path, commit, sha)) {
                    is ModelLayerFetch.Verified -> {
                        layerVerification = ModelLayerVerification.VERIFIED
                        recipe = RecipeDigests(pinned = sha, fetched = sha, commit = commit, path = path)
                        // Scope a COMBINED node's compose to the REQUESTED model for
                        // display: near.ai reuses one node for several models, but the
                        // E2EE proxy routes YOUR request only to YOUR model's server,
                        // so the co-located servers never receive your plaintext.
                        // Hash verification already passed on the FULL attested inner;
                        // the scoped view is a subset of that same document.
                        // Both read the whole ~50 KB YAML: off the main thread (android-only, the send glide 2026-12-06).
                        // And the trust ladder's parses of it (EnclaveGrouping.warmParses, the send glide 2026-12-07): the snapshot on the
                        // main thread finds them kept when the manifest is published below.
                        val (scopedInner, artifact) = offMain {
                            val inner = services.scopeManifest(fetched.yaml, record.model)
                            EnclaveGrouping(record, null, inner, null, modelLayerIsCut = inner != fetched.yaml).warmParses()
                            inner to services.parseArtifact(inner, record.model)
                        }
                        // The manifest is ALWAYS kept: identity was already established
                        // by the verified served model_name, so the compose is only
                        // DISPLAY enrichment. If the selected artifact doesn't serve the
                        // requested model, adopt NO artifact (never the wrong model —
                        // the original DeepSeek-shows-Qwen bug) but STILL keep the
                        // manifest so the panel stays complete.
                        all.add("model" to scopedInner)
                        if (isActive) {
                            modelLayerManifest = scopedInner; modelLayerIsCut = scopedInner != fetched.yaml
                            modelArtifact = if (artifact != null && !NearAIModelCatalog.differentVendor(artifact.servedName, record.model)) artifact else null
                        }
                    }
                    is ModelLayerFetch.HashMismatch -> {
                        // Adversarial: the recipe on disk is NOT what the action log
                        // pinned. Do NOT add it to the provenance set — the session
                        // fails closed via modelComposeIntegrityFailed, so the
                        // outer-only provenance can't read as a benign AllVerified.
                        layerVerification = ModelLayerVerification.HASH_MISMATCH
                        recipe = RecipeDigests(pinned = fetched.expected, fetched = fetched.got, commit = commit, path = path)
                        warn("[provenance] INTEGRITY BREAK — inner compose hash mismatch (pinned ${fetched.expected}, got ${fetched.got}) — degrading fail-closed")
                    }
                    ModelLayerFetch.FetchFailed -> {
                        layerVerification = ModelLayerVerification.FETCH_FAILED
                        recipe = RecipeDigests(pinned = sha, fetched = null, commit = commit, path = path)
                    }
                    // over 512 KB: reached, not read. Its own outcome (kit sendgate 0.9.11 `recipe: tooLarge`): never a
                    // mismatch, never "transient", and it never ends a known mismatch
                    ModelLayerFetch.TooLarge -> {
                        layerVerification = ModelLayerVerification.TOO_LARGE
                        recipe = RecipeDigests(pinned = sha, fetched = null, commit = commit, path = path)
                    }
                }
                // Publish the recipe verdict IMMEDIATELY (before the slow per-image
                // sweep below). A detected hash mismatch must degrade fail-closed the
                // instant it's known — not render green for the seconds the sweep
                // takes, and never be dropped if this job is cancelled mid-sweep.
                if (isActive) {
                    verifyValues = verifyValues.copy(recipe = recipe)
                    recipePass = layerVerification; settleKnownRecipe(); touch()
                }
            }
            val result = CheckTimes.timed("image provenance (holds nothing)") { verifyManifests(all) }
            if (!isActive) return@launch
            recipePass = layerVerification; settleKnownRecipe(); touch()
            if (result.isInconclusive) {
                // Rate limit / network trouble only — no negative evidence. Keep the
                // last verdict instead of degrading or dropping back to pending (iOS
                // fbedb79: a rate-limited re-sweep blanked a verified sheet); the
                // next refresh retries.
                warn("[provenance] inconclusive (transient fetch errors only) — keeping this record's last verdict")
                imageProvenance = previous
                provenanceUnchecked = previous == null
                return@launch
            }
            // A pass over no near.ai image vouches for nothing: read it as ProvenanceService's own fail-closed answer
            // for a manifest with none.
            imageProvenance = if (result is ManifestProvenance.AllVerified && result.verified.isEmpty())
                ManifestProvenance.Incomplete(emptyList(), emptyList(), result.thirdParty) else result
          } finally {
            if (provenanceRun === run) provenanceSettled = true
          }
        }
    }

    /** The manifests and the model layer a provenance verdict is about. Another node gives another key (iOS provenanceKey). */
    internal fun provenanceKey(record: AttestationRecord): String =
        AttestationRecord.sha256Hex(listOf(record.composeManifest ?: "", record.gpuNodeComposeManifest ?: "", record.modelComposePath ?: "",
            record.modelComposeCommit ?: "", record.modelFileHash ?: "").joinToString("\u001F"))

    /**
     * Never split this with a suspension: [verdictsPending] only sees a launched job, so a record without its
     * verifiers would let a send through (iOS).
     */
    fun adopt(record: AttestationRecord, provider: Provider, directBase: String? = null) = adopt(record, provider, directBase, null, null)

    /**
     * [derived]: [record]'s scopes before Intel's answer, over the compose files that stay. They are published in this step, after the
     * record they belong to: written before it, they took the held record's place while that one was still read ([knownRunningNow] below).
     */
    private fun adopt(record: AttestationRecord, provider: Provider, directBase: String?, gpu: GpuAnswers<GpuAnswer>?, derived: DerivedScopes?) = oneStep {
        // An unsealed turn's block belongs to the record it went out under; the new record's verdicts gate new sends (iOS).
        // Its reply keeps its own mark (Message.isE2EE). Never clear `true`: a turn may be in flight.
        if (lastRequestUsedE2EE == false) {
            lastRequestUsedE2EE = null
            lastE2EEFailReason = null
        }
        // A failed reply reddens the record it was checked under; this record's own verdicts colour the lock from here (
        // iOS TLA+ TeemoonTrust ReplyMismatchOnItsRecordOnly). Until 1.2.2 only a provider or model switch zeroed the count, so one
        // reply that failed its signature check kept "a reply didn't check out" on every chat with that model for the life of the
        // process: a re-verify fetched and checked a new record and the lock stayed red, and only a relaunch brought it back.
        // It fails closed. The verdicts below start over, so the lock reads verifying until this record has earned its own; a fetch
        // that failed adopts nothing and clears nothing; the failed reply stays counted ([clearedMismatchCount]). The send gate never
        // read the count, before or after.
        clearedMismatchCount += mismatchedResponseCount
        mismatchedResponseCount = 0
        // What is known is settled against the record and the verdict it was found under, BEFORE the new record
        // is in place. It was settled in verifyDcap, after `attestation = record`, with the old record's verdict still in hand: a refreshed
        // log naming only files whose digests were already held and matching dropped the block before Intel had answered for it.
        knownRunningNow(); settleKnownRecipe()
        attestation = record
        val nvidia = CompletableDeferred<Unit>().also { nvidiaAnswered = it }
        verifyImageProvenance(record)
        verifyDcap(record, derived)
        verifyGpu(record, gpu)
        nrasJob?.invokeOnCompletion { nvidia.complete(Unit) } ?: nvidia.complete(Unit)
        verifyTls(provider, directBase, headStart = tlsHeadStart.take(attestedContext, attestationAttempt))
        val attempt = attestationAttempt; val checks = listOfNotNull(dcapJob, nrasJob, tlsJob)
        endJob?.cancel()
        endJob = scope.launch { checks.forEach { it.join() }; checkEnded(attempt) }
    }

    // MARK: A check that couldn't reach a service is made again ([CheckAgain]; 2026-12-24)

    /** How often the check has run again by itself since anything else started one; and what waits for the running one's end, and for the next. */
    private var againTries = 0
    private var endJob: Job? = null
    private var againJob: Job? = null
    /** The network came back while a check was running: if that one ends on a service it couldn't reach, it was asked too early. */
    private var returnedMeanwhile = false

    /** What the last finished check ended on for want of an answer; null when it passed, found evidence, near.ai refused the key, or one is running. Evidence is never asked away. */
    private fun unreached(): Unreached? {
        val p = activeProviderSource() ?: return null
        if (ProviderCapability.ATTESTATION !in p.capabilities || attestationKeyRejected || knownMismatchStands) return null
        val att = attestation ?: return if (attestationFetchFailed) Unreached(null) else null
        if (att.keyRejected || hardFailure(countUnconfirmed = true, countCouldntCheck = false)) return null
        // worded as a check that couldn't be done since 2026-12-25, and still not asked for again by itself
        if (att.modelCandidates?.enclaves.orEmpty().any { it.servedUnusable && it.check?.outcome == NearSdk.Outcome.HARD }) return null
        return if (attestationFetchFailed) Unreached(null) else Unreached.of(att, dcapVerification, gpuAttestation, tlsAttestation, noGateway = gatewayUnchecked)
    }

    /** The check of [attempt] is over, with a record or without. */
    private fun checkEnded(attempt: Int) {
        if (attestationAttempt != attempt) return
        val early = returnedMeanwhile; returnedMeanwhile = false
        val unreached = unreached() ?: run { againTries = 0; return }
        if (early) { checkAgain(); return }
        val wait = CheckAgain.waitMs(unreached, againTries) ?: return
        warn("[refresh] a service was busy: the check runs again in $wait ms")
        againJob?.cancel()
        againJob = scope.launch {
            delay(wait)
            front.untilInFront()
            if (attestationAttempt != attempt || unreached() == null) return@launch
            val tried = againTries + 1
            againJob = null   // this one: the refresh cancels what waits
            checkAgain(); againTries = tried
        }
    }

    /** The same check as any refresh, for the same place: what is known stays, and blocks, until its own answers are in. */
    private fun checkAgain() = refreshAttestation(keepExisting = true)

    /** NVIDIA's part of the adopted record has ended, with a verdict or without. Complete for a record nothing adopted. */
    private var nvidiaAnswered: CompletableDeferred<Unit> = CompletableDeferred(Unit)

    /**
     * GitHub is asked after NVIDIA has answered for the record, or [GITHUB_WAITS_MS] on: what it tells holds no send, and up to 60 small
     * requests ran beside, and before, the few the verdict waits for (2026-12-24). Well inside the send's own wait
     * ([verifierSettleTimeoutMs]), so a check NVIDIA doesn't answer still has the files compared by the time it asks.
     */
    private suspend fun afterNvidia() { val answered = nvidiaAnswered; withTimeoutOrNull(GITHUB_WAITS_MS) { answered.await() } }

    /** Runs real DCAP verification over the record's quotes. Fail-closed: a hard failure degrades via [attestationState]. */
    fun verifyDcap(record: AttestationRecord) = verifyDcap(record, null)

    /** What of (c)'s fetches a refresh keeps: digests (content-addressed); a fetch that failed is asked again. */
    private fun keptFetches(held: Map<Pair<String, String>, ComposeFileFetch>) = held.filterValues { it is ComposeFileFetch.Digest }

    private fun verifyDcap(record: AttestationRecord, adopted: DerivedScopes?) {
        dcapJob?.cancel(); dcapJob = null   // as verifyGpu: a cancelled job left behind reads as pending forever
        // from here to Intel's answer nothing is compared afresh: what is known stands ([knownRunningNow] settles nothing without a verdict
        // for this record; adopt settled against the record before it)
        dcapVerification = null
        verifyValues = verifyValues.copy(dcap = null)
        // (c)'s fetched digests survive a refresh (audit LOW, iOS audit relayed by release 2026-12-09): a file at a commit is
        // content-addressed, so its digest still holds, and a running-file mismatch blocks the next sealed send as soon as the
        // refreshed hardware verdict lands, instead of reading "not fetched yet" until GitHub answers again. A fetch that failed
        // is asked again; a provider or model switch still clears everything (clearDerivedState).
        composeFilesJob?.cancel(); composeWalk = null; composeFileFetches = adopted?.fetches ?: keptFetches(composeFileFetches)
        if (adopted != null) derivedScopes = adopted
        val typed = services.checkDcap
        val legacy = services.verifyDcap
        if (typed == null && legacy == null) return
        dcapJob = scope.launch {
            // the typed seam answers the same verdict (`verification`); its outcome lands beside it, for display only
            var outcome: RecordDcapOutcome? = null
            val service: suspend (AttestationRecord) -> RecordDcapVerification =
                if (typed != null) { r -> front.leg({ o -> o.legs.any { it.second is DcapOutcome.CollateralOutage } }) { typed(r) }.also { outcome = it }.verification } else legacy!!
            // A verifier that throws still answers (sweep): no verdict read pending forever. Fail-closed,
            // as an unreachable collateral already is.
            val result = try { CheckTimes.timed("the quotes' checks after the adopt") { service(record) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                // our bug is not evidence: couldn't check, soft (near-send-gate-rule reverses trust-verifier-error's "hard")
                // 1.1.1 audit integ read, item 5 (iOS ConfidentialSession+Verifiers.swift (iOS v1.3.2): DCAPService.verify never throws, a quote it can't
                // check is unchecked): EVERY quote of the record is unchecked, the listed enclaves' too, so the listed state reads "couldn't finish"
                // at once and never "checking" until the verdict deadline.
                warn("[dcap] verifier threw: $e"); couldntCheckEveryQuote(record)
            }
            if (!isActive) return@launch
            // The scopes this verdict decides, derived off the main thread and published with it (android-only, see nearScope). The
            // verdict stays pending until both are ready: dcapVerification is still null, so nothing reads checked sooner.
            val derived = scopesOf(record, result, { it })
            if (!isActive) return@launch
            oneStep {
                derivedScopes = derived
                verifyValues = verifyValues.copy(dcap = outcome)
                dcapVerification = result
                dcapRecord = record   // after the setter, which clears it: this verdict is the session's own answer for [record]
                knownRunningNow(); settleKnownRecipe()
            }
            if (result.hasHardFailure) warn(result.couldntCheck?.let { "[dcap] couldn't check ${it.joinToString { k -> k.name.lowercase() }}: sending stays blocked" } ?: "[dcap] hard failure — degrading session")
            // the manager quote's verdict is what (a) waited on: the log's compose files can be compared now, off the gate (1.1.2), whatever
            // that verdict made of the log (a log no hardware confirms is compared too)
            verifyComposeFiles()
            touch()
        }
    }

    private fun couldntCheckEveryQuote(record: AttestationRecord): RecordDcapVerification {
        val unchecked = DcapVerification.Unchecked(VERIFIER_ERROR)
        val enclaves = record.modelCandidates?.enclaves ?: emptyList()
        return RecordDcapVerification(
            gateway = unchecked,
            model = unchecked.takeIf { record.modelIntelQuote?.isNotEmpty() == true },
            gpu = unchecked.takeIf { record.gpuIntelQuote?.isNotEmpty() == true },
            listed = enclaves.map { unchecked },
            listedManagers = enclaves.map { e ->
                val cm = e.report?.get("compose_manager_attestation") as? kotlinx.serialization.json.JsonObject
                unchecked.takeIf { (cm?.get("quote") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { q -> q.isString } != null }
            })
    }

    /** Verifies the record's GPU evidence against NVIDIA NRAS. Skipped when there is no nvidia_payload; fail-closed once evidence exists. */
    fun verifyGpu(record: AttestationRecord) = verifyGpu(record, null)

    /** [started]: the answers asked for when the list landed ([GpuAnswers]); what they hold is not asked again. */
    private fun verifyGpu(record: AttestationRecord, started: GpuAnswers<GpuAnswer>?) {
        // cancel AND drop the handle (F2, iOS's TLA+ model): a record with no GPU evidence returns below, and a kept
        // cancelled job never answers — verdictsPending read it as NVIDIA still checking, "verifying" forever
        nrasJob?.cancel(); nrasJob = null
        gpuAttestation = null
        verifyValues = verifyValues.copy(nras = emptyMap())
        // A model node that answered with no nvidia_payload couldn't be checked (S37 B4): soft, never verified, about this record
        val payload = record.nvidiaPayload?.takeIf { it.isNotEmpty() }
        val modelAbsent = payload == null && (record.modelIntelQuote?.isNotEmpty() == true || record.modelSnp != null)
        // Every enclave near.ai lists holds the sealed key, so each one's GPU evidence is checked like the model leg's.
        val listed = record.modelCandidates?.enclaves?.map { it.nvidiaPayload to record.isReadInstance(it.instanceID) } ?: emptyList()
        val listNonce = record.modelCandidates?.nonce
        if (payload == null && listed.isEmpty()) {
            started?.cancel()
            if (modelAbsent) {
                verifyValues = verifyValues.copy(nras = mapOf(VerifyLeg.Model to NrasOutcome.EvidenceAbsent))
                gpuAttestation = NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT)
            }
            return
        }
        val ask = gpuSeam() ?: return
        val nonce = record.modelNonce
        val answers = started ?: GpuAnswers(scope, offMainContext, ask)
        nrasJob = scope.launch {
            // the model's entry is one of the list's: the same evidence and nonce, one request
            suspend fun check(p: String, n: String?): GpuAnswer = answers.of(p, n).await()
            try {
            // In parallel, read back in input order (model leg first): the verdict is the worst, the reason shown stays stable.
            // Each slot keeps its leg: the model leg, then the n-th listed enclave.
            val slots = coroutineScope {
                val model = payload?.let { async { VerifyLeg.Model to check(it, nonce) } }
                val others = listed.mapIndexed { i, (p, isRead) -> async {
                    // A10: a listed enclave's verdict names the listed enclave, never the read one; the read enclave's own entry keeps its own (183c36e4)
                    val (verdict, outcome) = if (p.isNullOrEmpty()) NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT) to NrasOutcome.EvidenceAbsent
                        else check(p, listNonce)
                    VerifyLeg.Listed(i + 1) to (NrasVerification.listed(verdict, isRead) to outcome)
                } }
                listOfNotNull(model?.await()) + others.awaitAll()
            }
            if (!isActive) return@launch
            val results = slots.map { it.second.first }
            val recorded = LinkedHashMap<VerifyLeg, NrasOutcome>()
            if (modelAbsent) recorded[VerifyLeg.Model] = NrasOutcome.EvidenceAbsent
            for ((leg, answer) in slots) answer.second?.let { recorded[leg] = it }
            verifyValues = verifyValues.copy(nras = recorded)
            gpuAttestation = NrasVerification.worst((if (modelAbsent) listOf(NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT)) else emptyList()) + results)
            } finally { if (!isActive) answers.cancel() }
        }
    }

    /**
     * NVIDIA's check through whichever seam is set; null with neither. A throw is not NVIDIA's verdict: inconclusive (soft), never pending
     * forever. It has no catalogue row: nothing is recorded for it. The typed seam answers the same verdict (`verification`); its outcome is
     * kept beside it, for display only.
     */
    private fun gpuSeam(): (suspend (payload: String, nonce: String?) -> GpuAnswer)? {
        val typed = services.checkNras; val legacy = services.verifyNras
        if (typed == null && legacy == null) return null
        return { p, n -> CheckTimes.timed("nvidia asked and its answer checked") { front.leg({ (_, o) -> ((o as? NrasOutcome.Unreachable)?.status ?: (o as? NrasOutcome.JwksUnreachable)?.status) is TransportStatus.Transport }) {
            try { if (typed != null) typed(p, n).let { it.verification to it } else legacy!!(p, n) to null }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { warn("[nras] verifier threw: $e"); NrasVerification.Inconclusive(VERIFIER_ERROR) to null }
        } } }
    }

    /**
     * Verifies that HTTPS terminates inside the model TEE. Runs against the
     * model's authoritative direct host; when the model has no direct host, TLS
     * attestation isn't applicable (NotPerformed). Fail-closed: Failed degrades.
     */
    fun verifyTls(provider: Provider, resolvedDirectBase: String? = null, headStart: kotlinx.coroutines.Deferred<TlsProbeRun>? = null) {
        tlsJob?.cancel(); tlsJob = null   // as verifyGpu: a cancelled job left behind reads as pending forever
        tlsAttestation = null
        verifyValues = verifyValues.copy(tlsProbe = null)
        val seam = tlsSeam() ?: run { headStart?.cancel(); return }
        val model = provider.model
        tlsJob = scope.launch {
            val (result, probe) = if (headStart != null) {
                // The same probe, started beside this record's fetch on the same host ([TlsHeadStart]); cancelled with this job.
                // It ran through the same seam (typed or legacy) as the branch below, so its probe values are the same values.
                try { headStart.await() } finally { if (!isActive) headStart.cancel() }
            } else {
                // The host the record was fetched from, when there is one (T4, 2026-11-06): asking the directory a second
                // time could answer "no host", and NotPerformed hid the TLS section and let the chip go green unchecked.
                val directBase = resolvedDirectBase ?: services.directBase(model)
                if (!isActive) return@launch
                if (directBase == null) {
                    verifyValues = verifyValues.copy(tlsProbe = TlsProbeCheck(TlsProbeOutcome.NotPerformed))
                    tlsAttestation = TlsAttestation.NotPerformed; return@launch
                }
                probeTls(seam, directBase)
            }
            if (!isActive) return@launch
            // An SEV-SNP guest answered the probe: near.ai balances a host across guests, so it must be one the record lists and
            // teemoon verified. No such entry, or no list: the probe fails (1.2.2). And it must name the key service the list names,
            // none included (rule A): named on the probe's guest and not the list, or the reverse, fails.
            val settled = probe?.takeIf { it.snp && it.outcome == TlsProbeOutcome.Verified }?.let { p ->
                val listed = attestation?.modelCandidates?.enclaves.orEmpty()
                val id = p.snpInstanceId?.takeIf { it.isNotBlank() }
                // unmatched because a listed entry's check couldn't finish: that cause, not "unlisted". The probe fails either way
                if (id == null || listed.none { it.instanceID == id && it.result == ModelCandidates.Result.Clean })
                    p.copy(outcome = attestation?.listUncheckedWhy?.let { TlsProbeOutcome.Snp(it) } ?: TlsProbeOutcome.SnpUnlisted)
                else if (!ModelCandidates.sameKeyServiceAsList(listed.first(), p.snpKeyProviderId)) p.copy(outcome = TlsProbeOutcome.Snp(ModelCandidates.Why.KEY_PROVIDER_DIFFERS))
                else null
            }
            val verdict = settled?.verification ?: result
            verifyValues = verifyValues.copy(tlsProbe = settled ?: probe)
            tlsAttestation = verdict
            if (verdict is TlsAttestation.Failed) warn("[tls] failed — ${verdict.reason}")
            // Inconclusive degrades the verdict too ("attestation unreachable"); it deserves a line as much as a failure.
            if (verdict is TlsAttestation.Inconclusive) warn("[tls] inconclusive — ${verdict.reason}")
        }
    }

    /**
     * Writes the last passing record (docs/REVERIFY.md) once per record, only for a settled verdict with every check passed
     * ([LastPassingRule.isOk], read by the trust snapshot). Never read back into a verdict or a gate; no IP, nonce, key or content.
     */
    fun rememberIfPassing(isOk: Boolean, provider: Provider?) {
        if (!isOk || verdictsPending) return
        val record = attestation ?: return
        val p = provider ?: return
        if (record.providerID != p.id) return
        val host = p.openAIBaseUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: return
        // held: nothing reads the file yet, so nothing is written — not even the mark below
        val store = lastPassingStore?.takeIf { it.recording } ?: return
        val mark = "${record.fetchedAt.epochSecond}.${record.fetchedAt.nano}|${record.gatewayNonce ?: ""}"
        if (lastPassingMark == mark) return
        lastPassingMark = mark
        val entry = LastPassing.of(record, verifyValues, dcapVerification, services.now().toEpochMilli() / 1000.0)
        val model = p.model
        // off the main thread: a small file, written once per passing record
        // under the ticket of now: a delete-all or a provider removal before it runs voids it
        val ticket = store.ticket()
        scope.launch(kotlinx.coroutines.Dispatchers.Default) { store.record(entry, host, model, ticket) }
    }

    /**
     * The TLS seam the session probes through: the typed one (part 2) when set — it answers the same verdict
     * (`verification`) and keeps its probe values beside it, for display only — else the legacy one, which keeps none. Null when
     * neither is set. One choice for both the head start and [verifyTls], so both probe the same way.
     */
    private fun tlsSeam(): (suspend (String) -> TlsProbeRun)? {
        services.checkTls?.let { typed -> return { url -> typed(url).let { TlsProbeRun(it.verification, it) } } }
        services.verifyTls?.let { legacy -> return { url -> TlsProbeRun(legacy(url), null) } }
        return null
    }

    /**
     * One probe of [directBase]. No credential is passed: the probe is deliberately unauthenticated — it rides an any-trust
     * connection whose peer is only verified AFTER the fact. A throw is not a fingerprint mismatch: inconclusive (soft), never
     * pending forever — and never thrown out of the head start's async, which would fail the session's scope. A throw has no
     * catalogue row: nothing is recorded.
     */
    private suspend fun probeTls(seam: suspend (String) -> TlsProbeRun, directBase: String): TlsProbeRun = front.leg({ it.probe?.let { p ->
        (p.outcome == TlsProbeOutcome.RequestFailed && p.status is TransportStatus.Transport) || p.outcome is TlsProbeOutcome.QuoteUnchecked ||
            p.outcome == TlsProbeOutcome.Snp(ModelCandidates.Why.HARDWARE_UNREACHABLE) } == true }) {
        try { seam(directBase) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            warn("[tls] verifier threw: $e"); TlsProbeRun(TlsAttestation.Inconclusive(VERIFIER_ERROR), null)
        }
    }


    // MARK: What the session means (ConfidentialSession+Verdict.swift)

    /** Title / ladder mismatch count. */
    /** The open place's hold after a wrong reply signature; null when it has none, or the place is not near.ai's. */
    val signatureHold: SignatureHold? get() = activeProviderSource()?.takeIf { it.isNearAI }?.let { signatureHolds.hold(it.model) }

    /** The hold while it has something to ask: not once "send" was tapped and the turn hasn't taken it yet. */
    val signatureCard: SignatureHold? get() = signatureHold?.takeIf { activeProviderSource()?.let { p -> !signatureHolds.hasRelease(p.model) } == true }

    /** "don't send" or "retry check" on any question: an unused "send" goes with it. */
    fun revokeSignatureRelease() { signatureHolds.revokeReleases() }

    /** The card's "send". */
    fun releaseSignatureHold() { activeProviderSource()?.let { signatureHolds.release(it.model) }; touch() }

    fun checkSignatureAgain() { scope.launch { runSignatureCheck() } }

    /** Makes the check for the open place, when it is held and wants one: at once after the mismatch, on return to the place, and on "check again". */
    private suspend fun runSignatureCheck() {
        val provider = activeProviderSource() ?: return
        if (!provider.isNearAI || !signatureHolds.checkStarted(provider.model)) return
        // no longer attested (near.ai moved the model): nothing to check, and the card offers another model
        if (ProviderCapability.ATTESTATION !in provider.capabilities) { signatureHolds.checkEnded(provider.model, SignatureHold.Check.UNFINISHED); touch(); return }
        touch()
        val heldAt = services.now()
        refreshAttestation()
        attestationJob?.join()
        settleVerifiers(verifierSettleTimeoutMs)
        // by model, not by setup: another setup of the held model opened meanwhile is still this place
        if (activeProviderSource()?.let { it.isNearAI && it.model.equals(provider.model, ignoreCase = true) } != true) signatureHolds.checkAbandoned(provider.model)
        // a record asked for after the mismatch, never the one in hand
        else signatureHolds.checkEnded(provider.model, SignatureHold.check(
            askedAfter = attestation?.let { !it.fetchedAt.isBefore(heldAt) } == true,
            fetchFailed = attestationFetchFailed || attestationKeyRejected,
            hardFailure = degradeIsHardFailure, pending = sendPending,
            policy = sendPolicy, sealable = currentTeeContext()?.e2eePeer != null))
        touch()
    }

    /** The policy the composer asks with while the open place is held: a held place raises its card before anything else. */
    val composerPolicy: TrustSendPolicy get() = if (signatureCard != null) TrustSendPolicy.BLOCK else sendPolicyAfterConfirmations

    val effectiveMismatchCount: Int get() = trustSeeds.verdict?.mismatchCount?.takeIf { it > 0 } ?: mismatchedResponseCount

    /**
     * Combined security state derived from attestation + E2EE status.
     *
     * NO PLATFORM GUARD HERE, DELIBERATELY. This whole computation once sat
     * inside `#if os(iOS)` with an `#else return .none`, so on macOS every
     * fail-closed check below did not run and every provider reported "nothing
     * to attest" while the UI looked like it had checked. Nothing in here is
     * platform-specific: it reads model state and returns an enum. An app
     * whose stated value is verified confidential inference must not silently
     * answer NONE on a platform it ships.
     */
    val attestationState: AttestationState
        get() {
            trustSeeds.verdict?.let { return it.state }
            val provider = activeProviderSource()
            if (provider == null || ProviderCapability.ATTESTATION !in provider.capabilities) return AttestationState.NONE
            // near.ai serves no confidential endpoint for this model — it can't be
            // attested, so present it as a plain non-attestable model rather than
            // spinning on "verifying" forever.
            if (noConfidentialEndpoint) return AttestationState.NONE
            // Round 4 (kit sendgate 0.9.11 `relaunched`): a mismatch already found for this provider and model stands with no record too —
            // after a restart, before or without near.ai's answer. Never "verifying" (whose timeout offers "send anyway"), and never the
            // soft "couldn't reach" ask.
            val attestation = attestation ?: return if (attestationFetchFailed || knownMismatchStands) AttestationState.DEGRADED else AttestationState.VERIFYING
            // Fail-closed: if the manifest we were shown does not match what the
            // enclave actually booted, the code identity is broken regardless of E2EE.
            if (attestation.codeIdentityVerified == false) return AttestationState.DEGRADED
            // The gateway's quote doesn't cover the key it serves, or its boot log contradicts its quote.
            if (attestation.gatewayEvidenceBroken) return AttestationState.DEGRADED
            // Fail-closed: the running recipe (inner compose) did not match the hash
            // the signed action log pinned. A transient fetch failure deliberately
            // does NOT reach here, so a GitHub blip never masquerades as tamper.
            if (modelComposeIntegrityFailed) return AttestationState.DEGRADED
            // Image provenance is information only (1.1.2, iOS): never add it back here.
            // Fail-closed: real DCAP verification is the authoritative quote verdict.
            // A hard failure breaks the hardware root of trust. Out-of-date TCB is
            // flagged in the sheet, not degraded (matching near.ai's own verifier).
            if (dcapVerification?.hasHardFailure == true) return AttestationState.DEGRADED
            // Fail-closed: the action log or the boot log does not bind to the model's hardware (NearTrustScope (a)/(b)).
            if (nearScopeBroken || listedScopeBroken) return AttestationState.DEGRADED
            // Fail-closed across a refresh: a running file already found not to match, until a fresh comparison matches.
            if (knownRunningMismatch) return AttestationState.DEGRADED
            // Fail-closed: a quote that does not echo our request nonce may be a replay.
            if (attestation.nonceEchoed == false) return AttestationState.DEGRADED
            // C3a: a listed enclave holding the same key failed a check, or the read enclave isn't one near.ai lists (1.1.2).
            if (attestation.candidatesBroken || attestation.readInstanceBroken || attestation.snpLegBroken) return AttestationState.DEGRADED
            // Fail-closed: GPU evidence that didn't verify — whether NVIDIA rejected
            // it (hard) or NRAS was unreachable (inconclusive) — breaks the GPU half
            // of the trust chain either way. Both degrade; only a genuine rejection
            // is HARD (see degradeIsHardFailure). null = in flight.
            if (gpuAttestation?.isHardFailure == true || gpuAttestation is NrasVerification.Inconclusive || gpuAttestation is NrasVerification.ListedInconclusive) return AttestationState.DEGRADED
            // Fail-closed: TLS attestation that didn't verify — a fingerprint mismatch
            // (hard, possible MITM) or an unreachable check (inconclusive). NotPerformed
            // (no direct host) is neutral; null = in flight.
            if (tlsAttestation?.isUnverified == true) return AttestationState.DEGRADED
            // Intel couldn't be asked about a quote: soft, the send asks (near-send-gate-rule, iOS couldntCheckHardware).
            if (couldntCheckHardware) return AttestationState.DEGRADED
            // near.ai's tier list never came: can't check, soft, the send asks (TLA+ TierTimeout, iOS).
            if (tierGaveUp) return AttestationState.DEGRADED
            // Rule 7 (1.2.0, iOS): no gateway evidence, so no pin for the chat: soft, the send asks (formal GatewayPin NoSilentUnpinnedSend).
            if (gatewayUnchecked) return AttestationState.DEGRADED
            // C3a: the list of enclaves holding the key never came, came empty or over the cap: no sealed send ([sendPolicy]).
            if (attestation.modelCandidatesListFailed) return AttestationState.DEGRADED
            // The read node's report never came: nothing names the read enclave, so no sealed send ([sendPolicy]; iOS).
            if (attestation.readReportUnreached) return AttestationState.DEGRADED
            // 1.1.2: near.ai rejected the key the record was asked with: soft, and no send ([keyRejectedAsks]).
            if (attestation.keyRejected) return AttestationState.DEGRADED
            // Fail-closed: a present-but-malformed key is a broken E2EE promise, not
            // "no E2EE expected". Both e2eeDegradedReason and e2eeBindingIntact
            // require 32 bytes; without this gate a wrong-length key with a verified
            // model quote read as OK (green chip) because e2eeKeyBoundToModelTEE
            // returns null — not false — when the length is wrong.
            // A record past its age whose refetch failed is no longer vouched for: soft, never green forever
            // (trust-stale-record).
            if (recordStaleUnconfirmed) return AttestationState.DEGRADED
            val key = attestation.sealedKey
            if (key != null) {
                // After a request: reflect actual result.
                if (lastRequestUsedE2EE == false) return AttestationState.DEGRADED
                // E2EE key must be cryptographically bound to a verified model TEE.
                val mqv = attestation.modelQuoteVerification
                if (mqv != null) {
                    if (!mqv.isVerified) return AttestationState.DEGRADED
                    if (attestation.e2eeKeyBoundToModelTEE == false) return AttestationState.DEGRADED
                    // A DCAP, NRAS or TLS verdict asked for and not answered is not a pass (T1, 2026-11-06): OK said
                    // "confirmed by Intel and NVIDIA" before either had answered. Same send gate: prepareTurn settles.
                    if (verdictsPending) return AttestationState.VERIFYING
                    // The near.ai tier is still unknown: it could resolve to third-party and the send go plain, so never
                    // "verified" yet (iOS; chip-verifying-until-tier-known). verdictsPending
                    // holds the send. A belt: no state reaches it with the tier UNKNOWN — still unknown, verdictsPending
                    // returned VERIFYING above; given up, tierGaveUp returned DEGRADED earlier — so it is an equivalent mutant
                    // (audit, 05c07fa), kept as iOS keeps it; the invariant is held by TierDeadlineTest.
                    if (activeProviderSource()?.let { NearAIModelCatalog.confidentiality(it.model) } == NearAIModelCatalog.Confidentiality.UNKNOWN)
                        return AttestationState.VERIFYING
                    return AttestationState.OK
                }
                // No model attestation available — can't confirm E2EE key provenance.
                return AttestationState.DEGRADED
            }
            // Attestation available but no Ed25519 key — TEE verified, no E2EE possible.
            return AttestationState.DEGRADED
        }

    /**
     * Human-readable reason why E2EE is not available. Non-null only when the
     * provider supports attestation but E2EE cannot be established. Mirrors
     * every degrade condition in [attestationState] so the alert names the
     * actual cause — an unexplained block gets misattributed to whatever flag
     * happens to be visible (e.g. an out-of-date TCB, which deliberately does
     * NOT degrade).
     */
    val e2eeDegradedReason: String? get() = e2eeDegradedBlock?.line

    /**
     * [e2eeDegradedReason] with its failed check's kind, both chosen at the same place: the kind
     * travels beside the line, so no surface reads a kind back off the copy ([FailedCheck.ofLine] is the kit vectors' map, not the
     * gate's). [checkFailure] returns this.
     */
    val e2eeDegradedBlock: CheckFailure?
        get() {
            fun f(check: FailedCheck, line: String) = CheckFailure(check, line)
            val provider = activeProviderSource()
            // Round 5 (iOS ConfidentialSession.e2eeDegradedReason): a standing block the record can't speak for — none came, the model is
            // no longer attested, or near.ai serves no confidential endpoint for it. The line is the known finding's, never "couldn't
            // reach the attestation server"; before the capability guard a demoted model no longer passes.
            if (knownMismatchStands && !hardFailure(countUnconfirmed = true)) return when (blockFraming) {
                BlockFraming.CANNOT_RECHECK -> f(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON)
                BlockFraming.FAILED -> f(FailedCheck.CODE_MISMATCH, NearTrustScope.RECIPE_UNVERIFIED)
                else -> f(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.REASON)
            }
            if (provider == null || ProviderCapability.ATTESTATION !in provider.capabilities) return null
            // 1.1.2: the key is the cause, so it is named first. keyRejectedAsks excludes a hard break, which keeps its own line.
            if (keyRejectedAsks) return f(FailedCheck.KEY_REJECTED, TrustScopeText.KeyRejected.REASON)
            // Round 3 (kit sendgate 0.9.10): an unconfirmed or checking block carries only its own reason line, never an unrelated one
            // such as a failed refetch's; a failed block names the OTHER evidence's own line, so the unconfirmed causes are left out below.
            when (blockFraming) {
                BlockFraming.UNCONFIRMED -> return f(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.REASON)
                BlockFraming.CHECKING -> return f(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.CHECKING_REASON)
                BlockFraming.CANNOT_RECHECK -> return f(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON)
                BlockFraming.FAILED, BlockFraming.COULDNT_CHECK, null -> Unit
            }
            val attestation = attestation ?: return when {
                // a failed block with no record: a bound log's finding stands (the unconfirmed one returned above)
                knownRunningHard(countUnconfirmed = false) -> f(FailedCheck.CODE_MISMATCH, NearTrustScope.RECIPE_UNVERIFIED)
                directoryUnreached -> f(FailedCheck.CHECK_UNFINISHED, NO_ADDRESS)
                directHostMissing -> f(FailedCheck.NO_HOST, "near.ai lists no confidential host for this model yet.")
                // no record: near.ai itself gave nothing
                attestationFetchFailed -> f(FailedCheck.NEAR_UNREACHABLE, FailedCheck.UNREACHED_LINE)
                else -> null // still loading
            }
            // A block that has evidence names it, before a service that was busy or a check that couldn't be made: the title, the question and the trust page all read this
            // (2026-12-24; sendgate-legs.json `together`). Anything else is named in the order below.
            val causes = causes(attestation)
            // an AMD processor teemoon has no floor for is refused, not left unchecked: its own line, never Intel's below it
            val unknownCpu = f(FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.AMD_UNKNOWN_CPU)
            return (if (blockFraming == BlockFraming.FAILED) causes.firstOrNull { it.isEvidence || it == unknownCpu } else null) ?: causes.firstOrNull()
        }

    /** What stands against the send, in the order it is named. Lazy: only as far as it is read. */
    private fun causes(attestation: AttestationRecord): Sequence<CheckFailure> = sequence {
            fun f(check: FailedCheck, line: String) = CheckFailure(check, line)
            // 1.1.1 audit integ read item 8 (iOS ConfidentialSession+Verdict.swift (iOS v1.3.2): recordIsStaleAndUnrefreshable, right after the
            // missing-attestation guard): a record past its age whose refetch failed is named before any other cause. attestationState and
            // sendPolicy still read recordStaleUnconfirmed where they did; only the reason's place moved.
            if (recordStaleUnconfirmed) yield(f(FailedCheck.NEAR_UNREACHABLE, FailedCheck.UNREACHED_LINE))
            // An SEV-SNP read leg names its own cause before the Intel lines below: its verdict is AMD's, never "intel dcap" (1.2.2)
            attestation.snpLegFailure?.let { yield(it) }
            // an SEV-SNP guest answered the probe and there is no list to find it on: the list didn't load, not "not listed".
            // Read from the verdict, as every gate reads the probe
            if (attestation.modelCandidatesListFailed && (tlsAttestation as? TlsAttestation.Failed)?.reason == ReadEnclaveReason.TLS_SNP_UNLISTED)
                yield(f(FailedCheck.LIST_NOT_LOADED, ListedEnclaveReason.LIST_FAILED))
            else snpTlsFailure?.let { yield(it) }
            dcapVerification?.takeIf { it.hasHardFailure }?.let { dcap ->
                // a check that couldn't be done is said as that, never as a quote that failed: the verifier failing on this
                // phone, a revocation list outside its window, AMD's collateral unusable, alone or together (once
                // a listed enclave's stale AMD list read "an enclave failed"). Any evidence among them keeps evidence's line.
                val unfinished = dcap.couldntCheckLine
                if (unfinished != null) yield(f(FailedCheck.CHECK_UNFINISHED, unfinished)) else {
                    fun DcapVerification?.isEvidence() = this?.isHardFailure == true && (this as? DcapVerification.Failed)?.couldntCheck == null
                    // a listed enclave's rejection names the listed enclave, never the read one (A10)
                    // the read enclave's own listed copy failing DCAP is the read enclave's line too (iOS)
                    val listedIDs = attestation.modelCandidates?.enclaves?.map { it.instanceID } ?: emptyList()
                    val readListedFailed = listedIDs.zip(dcap.listed).any { (id, v) -> attestation.isReadInstance(id) && v.isEvidence() }
                    val readLegFailed = readListedFailed || listOf(dcap.gateway, dcap.model, dcap.gpu).any { it.isEvidence() }
                    // every listed hard failure is an entry the list's own check found with no quote to verify: say that, not "failed verification" (1.2.2)
                    val noQuote = ModelCandidates.Result.Mismatch(ModelCandidates.Why.NO_QUOTE)
                    val quoteless = attestation.modelCandidates?.enclaves.orEmpty().zip(dcap.listed).filter { (_, v) -> v.isHardFailure }
                        .let { failed -> failed.isNotEmpty() && failed.all { (e, _) -> e.result == noQuote && e.snp == null } }
                    // a listed quote that failed DCAP: the list's quote
                    yield(if (readLegFailed) f(FailedCheck.READ_QUOTE, ReadEnclaveReason.DCAP) else if (quoteless) f(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.NO_TDX_QUOTE)
                        else f(FailedCheck.LISTED_QUOTE, ListedEnclaveReason.ENCLAVE_FAILED))
                }
            }
            if (attestation.codeIdentityVerified == false) yield(f(FailedCheck.CODE_MISMATCH, ReadEnclaveReason.CODE))
            if (attestation.gatewayTLSBinding is GatewayTLSBinding.Mismatch) yield(f(FailedCheck.GATEWAY_CERTIFICATE, GatewayTLSBinding.REASON_LINE))
            if (attestation.gatewayBootLog is BootLogReplay.Mismatch) yield(f(FailedCheck.GATEWAY_CERTIFICATE, GatewayBootLog.REASON_LINE))
            // near.ai's SDK refused the gateway's report for something teemoon's own reading above passed
            if (attestation.gatewayBindingBroken) attestation.gatewayReportFailure?.let { yield(it) }
            nearScope?.hardBreak(countUnconfirmedRunning = false)?.let { yield(it) }
            // a known mismatch a bound log found, which no bound scope shows now: the signed-log line (kit refresh/running-bound-pending,
            // 0.9.11 refresh/weaker-log-does-not-end, refresh/found-bound-scope-in-flight)
            if (carriedBoundMismatch) yield(f(FailedCheck.CODE_MISMATCH, NearTrustScope.RECIPE_UNVERIFIED))
            // The read report's unsigned instance id contradicts its boot log: the read enclave's boot line (1.1.2, iOS)
            if (attestation.readInstanceIDContradicted) yield(f(FailedCheck.CODE_MISMATCH, NearTrustScope.BOOT_LOG_BROKEN))
            // Before the listed lines: with the read enclave unnamed or unlisted, no listed entry can be called "another enclave".
            // Its own line since iOS (before it borrowed QUOTE_FAILED, the closest existing one).
            // round 4: unlisted because a listed entry's check couldn't finish (AMD busy, unreachable...): that cause's line. Display only
            if (attestation.readInstanceUnlisted) yield(attestation.listUncheckedWhy?.let(ReadEnclaveReason::snpFailure) ?: f(FailedCheck.NOT_LISTED, ReadEnclaveReason.NOT_LISTED))
            // The read enclave listed: every line about its copy is the read enclave's own, never "another enclave" (1.1.2, iOS):
            // the read scope's reason ([NearTrustScope.hardBreakReason], iOS readScopeReason) for the listed scope whose instance is the read record's.
            val listedIDs = attestation.modelCandidates?.enclaves?.map { it.instanceID } ?: emptyList()
            val listedEnclaves = attestation.modelCandidates?.enclaves.orEmpty()
            listedNearScopes.orEmpty().forEachIndexed { i, sc ->
                // An SEV-SNP entry that failed its own check has no boot record read for it (trustScopes): the check's line below
                // ([AttestationRecord.candidatesReason]) names the cause, never the generic "failed verification" of a missing record (1.2.2)
                if (listedEnclaves.getOrNull(i)?.let { it.snp != null && it.result != ModelCandidates.Result.Clean } == true) return@forEachIndexed
                val own = if (i < listedIDs.size && attestation.isReadInstance(listedIDs[i])) sc.hardBreak(countUnconfirmedRunning = false) else null
                (own ?: sc.listedHardBreak(countUnconfirmedRunning = false))?.let { yield(it) }
            }
            // before (a) binds the log it may not be called signed (near-trust-scope v4): then it is the unconfirmed line,
            // which [blockFraming] returned above when it is the block's only evidence, and which never stands in for other evidence's line
            if (modelComposeIntegrityFailed && !modelRecipeUnconfirmed) yield(f(FailedCheck.CODE_MISMATCH, NearTrustScope.RECIPE_UNVERIFIED))
            if (attestation.nonceEchoed == false) yield(f(FailedCheck.NONCE, ReadEnclaveReason.NONCE))
            // the first listed entry that failed its own check names the kind, as it names the line
            attestation.candidatesReason?.let { yield(f(FailedCheck.ofCandidates(attestation), it)) }
            // the gateway's report couldn't be checked, or its quote failed (the hardware verdict above says so too, once it is in)
            attestation.gatewayReportFailure?.let { yield(it) }
            // NVIDIA's answer couldn't be checked (this phone's clock, or a check that broke off here): it blocks, so it comes before what only asks, and never "failed" (D9, 2026-12-22)
            gpuAttestation?.takeIf { it.blocksUnchecked }?.let { yield(f(FailedCheck.CHECK_UNFINISHED, it.reason!!)) }
            if (couldntCheckHardware) {
                // Only listed quotes unchecked: name the listed enclaves, never the read one's Intel line (iOS).
                val readLegUnchecked = dcapVerification?.let { d -> listOf(d.gateway, d.model, d.gpu).any { it?.isUnchecked == true } } == true ||
                    nearScope?.deployLogBinding == DeployLogBinding.Unchecked || listedNearScopes?.any { it.deployLogBinding == DeployLogBinding.Unchecked } == true
                if (!readLegUnchecked) yield(f(FailedCheck.CHECK_UNFINISHED, KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.UNFINISHED)))
                // our verifier broke: our bug, not the hardware's (trust-hardware-fail-lines), and not an outage either
                if (dcapVerification?.uncheckedReason == VERIFIER_ERROR) yield(f(FailedCheck.CHECK_UNFINISHED, VERIFIER_BROKE))
                yield(f(FailedCheck.CHECK_UNFINISHED, INTEL_UNREACHABLE))
            }
            // 1.1.1 audit integ read, item 3 (iOS ConfidentialSession+Verdict.swift (iOS v1.3.2) e2eeDegradedReason): iOS's order, so the text and
            // the confirmation key's reason half agree when a listed GPU verdict and a read-leg fault coincide: teemoon's own fault on the GPU leg,
            // then on the TLS leg, then no GPU evidence sent, then the listed verdicts, then the GPU's own, then the TLS leg's own.
            // teemoon's own fault is never called an outage: the approved fault line, as the row says
            val gpu = gpuAttestation; val tls = tlsAttestation
            if (gpu is NrasVerification.Inconclusive && gpu.reason == NrasVerification.TEEMOON_FAULT) yield(f(FailedCheck.CHECK_UNFINISHED, VERIFIER_ERROR))
            // A1: the probe is of the model node's certificate, never the chat's connection (iOS)
            if (tls is TlsAttestation.Inconclusive && tls.reason == NrasVerification.TEEMOON_FAULT) yield(f(FailedCheck.CHECK_UNFINISHED, VERIFIER_ERROR))
            // no GPU evidence was sent (S37 B4): nothing was unreachable, so never "(service unreachable)"
            if (gpu is NrasVerification.Inconclusive && gpu.reason == NrasVerification.EVIDENCE_ABSENT) yield(f(FailedCheck.CHECK_UNFINISHED, NrasVerification.EVIDENCE_ABSENT))
            // a listed enclave's NVIDIA rejection reads the listed enclave's line (A10); the read enclave's own keeps its own
            if (gpu is NrasVerification.ListedFailed) yield(f(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.ENCLAVE_FAILED))
            if (gpu is NrasVerification.ListedInconclusive) yield(f(FailedCheck.CHECK_UNFINISHED, KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.UNFINISHED)))
            if (gpu != null && !gpu.isVerified && !gpu.blocksUnchecked) yield(if (gpu.isHardFailure) f(FailedCheck.GPU_EVIDENCE, "NVIDIA GPU attestation failed verification.")
                else f(FailedCheck.CHECK_UNFINISHED, NrasVerification.UNREACHABLE))
            // the probe's quote couldn't be checked: the line a record's quote gets for the same cause, never "doesn't match"
            (tls as? TlsAttestation.Failed)?.couldntCheck?.let { kind -> yield(f(FailedCheck.CHECK_UNFINISHED, RecordDcapVerification(gpu = DcapVerification.Failed(tls.reason, kind)).couldntCheckLine!!)) }
            if (tls != null && tls.isUnverified && !tls.unfinished(attestation)) yield(if (tls.isHardFailure) f(FailedCheck.NODE_CERTIFICATE, "the model node's tls certificate doesn't match its attestation.")
                else f(FailedCheck.CHECK_UNFINISHED, "teemoon couldn't check the model node's tls certificate (unreachable)."))
            // the sender's own words: the sender's failure, whatever they say
            if (lastRequestUsedE2EE == false) lastE2EEFailReason?.let { yield(f(FailedCheck.SEND_FAILED, it)) }
            val key = attestation.sealedKey
            // the list is where the key comes from (2026-12-22): without it, that is what is missing
            if (key == null && attestation.modelCandidatesListFailed) yield(f(FailedCheck.LIST_NOT_LOADED, ListedEnclaveReason.LIST_FAILED))
            if (key == null || !attestation.modelKeyUsable) yield(f(FailedCheck.KEY_UNAVAILABLE, "the model's encryption key is unavailable."))
            // a key with no quote the parser could read is unproven, evidence (iOS release/1.1.1-patch e2f62bcc, a pick of 05a4d9a0): the same line as an unbound key
            val mqv = attestation.modelQuoteVerification
            if (mqv == null) yield(f(FailedCheck.KEY_NOT_BOUND, ReadEnclaveReason.KEY_NOT_BOUND)) else if (!mqv.isVerified && attestation.modelSnp?.unfinished != true) yield(f(FailedCheck.READ_QUOTE, ReadEnclaveReason.QUOTE_FAILED))
            // with an AMD leg nobody could check only what its report carries speaks against the key
            if (attestation.e2eeKeyBoundToModelTEE == false && (attestation.modelSnp?.unfinished != true || attestation.e2eeKeyInModelReportData == false)) yield(f(FailedCheck.KEY_NOT_BOUND, ReadEnclaveReason.KEY_NOT_BOUND))
            // LAST: GPU/TLS hard failures and a missing key name themselves first (iOS verify-deadline)
            if (attestation.modelCandidatesListFailed) yield(f(FailedCheck.LIST_NOT_LOADED, ListedEnclaveReason.LIST_FAILED))
            // the read node's leg never answered: what that leg kept names the kind
            if (attestation.readReportUnreached) yield(f(FailedCheck.ofGpuLeg(attestation.gpuNodeFailure), FailedCheck.UNREACHED_LINE))
            // The mildest reasons: last, so they never mask a worse one in the hero (rule 7, iOS)
            if (gatewayUnchecked) yield(f(FailedCheck.CHECK_UNFINISHED, GatewayNoEvidence.REASON_LINE))
            if (tierGaveUp) yield(f(FailedCheck.CHECK_UNFINISHED, TIER_REASON))
        }

    /** The TLS probe's own line when an SEV-SNP guest answered it and its report, or its place on the list, failed (1.2.2). */
    private val snpTlsReason: String? get() = ReadEnclaveReason.tlsSnp(tlsAttestation)
    /** [snpTlsReason] with its kind: the probe's guest is the read enclave's, so its report failing is the read enclave's quote. */
    private val snpTlsFailure: CheckFailure? get() = ReadEnclaveReason.tlsSnpFailure(tlsAttestation)

    /**
     * near.ai's enclave list failed, came empty or over the cap: no sealed send, the ask offers re-verify or don't send (1.1.2, iOS
     * b6159eb0). near.ai controls the list and is the party checked, so a hard break or a tier flip to plain
     * keeps its own ask, and nothing here is "send anyway".
     */
    val enclaveListFailedAsks: Boolean
        get() = attestation?.modelCandidatesListFailed == true && !degradeIsHardFailure && !sealedModelWentPlain

    /** The read node's report never came beside a loaded list: no send, the ask offers re-verify or don't send (iOS). */
    val readNodeUnreachedAsks: Boolean
        get() = attestation?.readReportUnreached == true && !degradeIsHardFailure && !sealedModelWentPlain

    /** near.ai rejected the key the record was fetched with: no send, the ask offers fix key or don't send (1.1.2). */
    val keyRejectedAsks: Boolean
        get() {
            val provider = activeProviderSource()
            if (provider == null || ProviderCapability.ATTESTATION !in provider.capabilities) return false
            return (attestationKeyRejected || attestation?.keyRejected == true) && !degradeIsHardFailure && !sealedModelWentPlain
        }

    /** The record is older than [ATTESTATION_MAX_AGE_SECONDS] and the refetch that should replace it failed. */
    val recordStaleUnconfirmed: Boolean
        get() {
            val record = attestation ?: return false
            return attestationFetchFailed && recordExpired(record)
        }

    /**
     * Key bound to a verified model TEE; GPU/TLS not in an unverified state.
     * Internal, not private: the attestation sheet's hero copy needs the same
     * signal ([AttestationSummary.e2eeIntact]) so a degrade whose send is still
     * sealed does not announce "E2EE is unavailable".
     */
    val e2eeBindingIntact: Boolean
        get() {
            val att = attestation ?: return false
            if (dcapVerification?.hasHardFailure == true) return false
            // not hard is not verified: a quote Intel couldn't check binds nothing (near-send-gate-rule)
            if (couldntCheckHardware) return false
            if (nearScopeBroken || listedScopeBroken || knownRunningMismatch) return false
            // the model recipe's hash mismatch is evidence (degradeIsHardFailure counts it): never an intact binding.
            // Shipped 1.0.6 missed it here, so an unpublished image beside it sent unasked (audit's F1 addendum).
            if (modelComposeIntegrityFailed) return false
            if (att.codeIdentityVerified == false) return false
            if (att.nonceEchoed == false) return false
            if (att.candidatesBroken || att.readInstanceBroken || att.snpLegBroken || att.readReportUnreached) return false
            if (att.sealedKey == null) return false
            if (att.modelQuoteVerification?.isVerified != true) return false
            if (att.e2eeKeyBoundToModelTEE == false) return false
            if (gpuAttestation?.isHardFailure == true || gpuAttestation is NrasVerification.Inconclusive || gpuAttestation is NrasVerification.ListedInconclusive) return false
            if (tlsAttestation?.isUnverified == true) return false
            return true
        }

    /**
     * Whether the current degrade is a HARD, adversarial integrity break
     * (tamper, replay, MITM, an unbound/unverified key) as opposed to a
     * transient/operational condition (verifier unreachable, an image still
     * tracing to source). Drives the red-vs-orange hero tier: a hard break must
     * render RED, never as a benign advisory. False whenever the session isn't
     * degraded, or the only cause is soft.
     */
    val degradeIsHardFailure: Boolean get() = hardFailure(countUnconfirmed = true)

    /**
     * How a hard block is worded, the ONE value every surface reads (kit sendgate 0.9.10 unboundCasesRule `ask`; iOS
     * ConfidentialSession.blockFraming): the ask (app E2EEAsk.make), the title chip and the hero (TrustVerdict.Input.blockFraming), the
     * refusal after prepare (app SendRefusalCopy.blocked), the trust sheet's recipe row and [e2eeDegradedReason]. null: no hard block.
     *
     * The send is blocked all the same ([degradeIsHardFailure], [sendPolicy]); this only chooses the words.
     * - FAILED outranks the others: any other evidence beside the unconfirmed one (TLS, NVIDIA, the nonce, a listed entry, a turn sent
     *   plain, a missing or mismatching boot record, a log its own quote contradicts) makes it FAILED, and the reason is that evidence's line.
     * - UNCONFIRMED: the block's only evidence is a running file, or the model recipe, that doesn't hash to what an action log says ran,
     *   where no hardware confirms that log — on the read enclave, on any listed one, or known from before a refresh. Never "verification
     *   failed", never tampering.
     * - CHECKING: that same evidence while Intel's answer for the read scope is still out ([readScopeInFlight]). It never claims the log is
     *   unconfirmed or signed before (a) has its verdict; once the scope lands the block is UNCONFIRMED or FAILED for good.
     * - COULDNT_CHECK: no evidence at all, only a check that couldn't be done and blocks.
     * A seeded verdict names no cause: FAILED when it is hard.
     *
     * Until round 3 this was blockIsUnconfirmedEvidence, read by the ask alone: the chip and the refusal after prepare said "verification
     * failed" on an unconfirmed block (Android), and a block found while the scope was in flight claimed the log was unconfirmed.
     */
    val blockFraming: BlockFraming?
        get() {
            if (!hardFailure(countUnconfirmed = true)) {
                // Round 5 (iOS blockFraming): a standing block the record can't speak for. On a model near.ai no longer serves attested
                // nothing can be compared again (CANNOT_RECHECK); else it is worded by the log that found it.
                if (trustSeeds.verdict != null || !knownMismatchStands) return null
                val p = activeProviderSource()
                if (p == null || ProviderCapability.ATTESTATION !in p.capabilities) return BlockFraming.CANNOT_RECHECK
                return if (knownRunningHard(countUnconfirmed = false)) BlockFraming.FAILED else BlockFraming.UNCONFIRMED
            }
            // any evidence first, then the unconfirmed kind; what is left is a check that couldn't be done (2026-12-24: AMD's 429 and airplane mode
            // read "verification failed", though every reading under it had said it couldn't be checked)
            if (trustSeeds.verdict != null || hardFailure(countUnconfirmed = false, countCouldntCheck = false)) return BlockFraming.FAILED
            if (!hardFailure(countUnconfirmed = true, countCouldntCheck = false)) return BlockFraming.COULDNT_CHECK
            return if (readScopeInFlight) BlockFraming.CHECKING else BlockFraming.UNCONFIRMED
        }

    /** The record has a read scope and Intel's answer for it is not in: (a) has no verdict yet, so nothing may say which way the log's binding went. */
    private val readScopeInFlight: Boolean get() = dcapPending && nearScope != null

    /**
     * [countCouldntCheck] false counts evidence alone, for the block's words ([blockFraming]) and whether the check runs again by itself
     * ([unreached]); never for the gate ([degradeIsHardFailure]). A clause that names nothing it couldn't check counts as evidence either way.
     */
    private fun hardFailure(countUnconfirmed: Boolean, countCouldntCheck: Boolean = true): Boolean {
        trustSeeds.verdict?.let { return it.hardFailure }
        if (attestationState != AttestationState.DEGRADED) return false
        // no record (a relaunch): a mismatch already found is the block's evidence on its own. The recipe's is unconfirmed there, as with
        // no read scope (kit recipe/no-scope)
        // near.ai's directory didn't answer: nothing says where the model's enclave is, so no send, and no evidence
        val att = attestation ?: return knownRunningHard(countUnconfirmed) || (countUnconfirmed && knownMismatchStands) || (countCouldntCheck && directoryUnreached)
        if (att.codeIdentityVerified == false) return true
        if (att.gatewayEvidenceBroken && (countCouldntCheck || !att.gatewayUnfinished)) return true
        if (modelComposeIntegrityFailed && (countUnconfirmed || !modelRecipeUnconfirmed)) return true
        dcapVerification?.let { if (it.hasHardFailure && (countCouldntCheck || it.couldntCheck == null)) return true }
        if (scopesBroken(countUnconfirmed, countCouldntCheck)) return true
        // a running file's mismatch known from before a refresh or a restart: a hard block until a fresh comparison ends it (rounds 3, 4).
        // Failed evidence when a bound log found it, unconfirmed otherwise — by the log that found it, not the current one.
        if (knownRunningHard(countUnconfirmed)) return true
        if (att.nonceEchoed == false) return true
        if ((att.candidatesBroken || att.readInstanceBroken || att.snpLegBroken) && (countCouldntCheck || att.enclaveEvidence)) return true
        // HARD only for a genuine negative verdict (NVIDIA rejection / nonce
        // replay; TLS fingerprint mismatch). An unreachable NRAS/TLS check is
        // Inconclusive → soft: it still degrades, but must never be branded
        // tamper/MITM with a no-bypass block.
        gpuAttestation?.let { if (it.isHardFailure && (countCouldntCheck || !it.blocksUnchecked)) return true }
        tlsAttestation?.let { if (it.isHardFailure && (countCouldntCheck || !it.unfinished(att))) return true }
        if (att.sealedKey != null) {
            // Plaintext went out unsealed, or the key isn't bound to a verified
            // model TEE — both are hard breaks of the E2EE guarantee.
            if (lastRequestUsedE2EE == false) return true
            // A key no readable quote proves is unproven: whoever answered chose it. Never "still checking" (1.1.0 audit LOW, iOS release/1.1.1-patch e2f62bcc, a pick of 05a4d9a0).
            // An AMD leg nobody could check reads as a quote that didn't verify; a key its report doesn't carry is evidence all the same
            if (!countCouldntCheck && att.modelSnp?.unfinished == true) return att.e2eeKeyInModelReportData == false
            val mqv = att.modelQuoteVerification ?: return true
            if (!mqv.isVerified) return true
            if (att.e2eeKeyBoundToModelTEE == false) return true
        }
        // Remaining degrades — no Ed25519 key, a couldn't-check, or model attestation
        // simply unavailable — are advisory.
        return false
    }

    /**
     * THE send gate, canonical. ALLOW sends; CONFIRM requires the user to see
     * the degrade and choose; BLOCK refuses outright. Every entry point that
     * can start a generation must consult THIS property; a second derivation
     * is exactly how the Siri/Shortcuts intent bypassed the gate on iOS.
     */
    val sendPolicy: TrustSendPolicy
        get() {
            // Item 1 (iOS): the capability guard is exactly where a demoted model falls out of the gate, so this comes first.
            // Round 4 (kit sendgate 0.9.11 tier-downgrade/known-mismatch): a standing block outranks the tier-downgrade ask. Until then a
            // tier list that demoted the model turned a known mismatch's block into "send without encryption".
            // Block first (iOS sendPolicy, `standingBlock`; kit 0.9.13 tier-downgrade/known-mismatch,
            // tier-downgrade/never-sealed-known-mismatch, no-record/*): a known mismatch for this provider and model blocks every send,
            // plain included, with or without a record, whether or not the model is still attested or was ever sealed. Never move this
            // down. Until then a demoted model never sent to sealed fell out of the gate at the capability guard, and a model with no
            // confidential endpoint read as a plain one: the next turn went out with the mismatch still standing.
            if (trustSeeds.verdict == null && knownMismatchStands) return TrustSendPolicy.BLOCK
            if (sealedModelWentPlain) return TrustSendPolicy.CONFIRM
            // 1.1.2: near.ai rejected the key: nothing sends, the ask is fix key or don't send
            if (keyRejectedAsks) return TrustSendPolicy.BLOCK
            val policy = TrustVerdict.sendPolicy(requiresConfirmation = requiresE2EEConfirmation, hardFailure = degradeIsHardFailure)
            // near.ai controls the list and is the party checked: a list that didn't load is never "send anyway" (the SDK's rule, 1.1.2).
            // The same for a read node that never answered: nothing names the enclave the send would reach (iOS).
            return if (policy == TrustSendPolicy.CONFIRM && (enclaveListFailedAsks || readNodeUnreachedAsks)) TrustSendPolicy.BLOCK else policy
        }

    /** DCAP couldn't fetch or read Intel's collateral for a quote, or (a) couldn't for the compose manager's (iOS). */
    val couldntCheckHardware: Boolean
        get() = dcapVerification?.hasUnchecked == true || nearScope?.deployLogBinding == DeployLogBinding.Unchecked
            || listedNearScopes?.any { it.deployLogBinding == DeployLogBinding.Unchecked } == true

    /**
     * A soft state in which the send would still go out sealed — the same peer the send seals to: the "still checking
     * near.ai's hardware" confirm, never "send without encryption" (near-send-gate-rule). The
     * predicate is the send's own, not [e2eeBindingIntact].
     */
    val softButSealed: Boolean
        get() = !degradeIsHardFailure && currentPeerExists()

    /**
     * The sent-before-confirmed mark for a reply sent sealed NOW (MessageEntity.sentBeforeConfirmed)
     * "pending|<recordKey>" while anything is still pending for this record ([sendPending]); "unconfirmed|<recordKey>" when a check
     * ended without an answer and the user sent anyway (such a reply had no mark); else null.
     * recordKey = "<fetchedAt epoch ms>|<gatewayNonce ?: gpuNonce, lowercase hex>". Resolved per record later (phase 3).
     */
    fun sentBeforeConfirmedMark(sealed: Boolean): String? {
        if (!sealed) return null
        val pending = sendPending
        if (!pending && sendPolicy != TrustSendPolicy.CONFIRM) return null
        val key = recordKeyOf(attestation ?: return null)
        awaitingSettle += key
        neverConfirmed -= key; settled -= key   // what it said of an earlier reply was said to that one
        if (!pending) saidUnsettled += key
        return if (pending) "pending|$key" else "unconfirmed|$key"
    }

    private fun recordKeyOf(att: AttestationRecord) = "${att.fetchedAt.toEpochMilli()}|${(att.gatewayNonce ?: att.gpuNonce ?: "").lowercase()}"

    /**
     * reply-machine.json sentBeforeConfirmedResolution, the trust side: a record a reply was sent on while its hard
     * verdicts were pending says how they settled — "pass", "hardFail", or "unsettled" (an outage, or the record was
     * replaced before they answered: the mark stays; while the record is
     * held, a later failure or pass is said too). The app rewrites the stored marks (SentBeforeConfirmed).
     */
    var onRecordSettled: ((recordKey: String, outcome: String) -> Unit)? = null

    /**
     * What [onRecordSettled] last said of [recordKey], "pass" or "hardFail", else null. For a reply that was still being written then: its own end writes its row, and must write
     * the mark as it is by now (reply-machine.json `counting`).
     */
    fun settledOutcome(recordKey: String): String? = settled[recordKey]

    private fun settleDue() {
        if (awaitingSettle.isEmpty()) return
        val current = attestation?.let(::recordKeyOf)
        // Losing the attestation capability (an unknown tier resolving to third-party) is not a verdict (F5, iOS):
        // verdictsPending reads false then with the checks still running, and the policy reads allow.
        val attests = activeProviderSource()?.let { ProviderCapability.ATTESTATION in it.capabilities } == true
        for (key in awaitingSettle.toList()) {
            // the record's own verdicts, whatever provider is selected now: a switch away is not a pass
            val outstanding = (dcapJob != null && dcapVerification == null) || (nrasJob != null && gpuAttestation == null) || (tlsJob != null && tlsAttestation == null) ||
                // S30: the pending window ends only when nothing is pending (iOS: settles on sendPending)
                (attests && sendPending)
            if (key == current && attests && outstanding) continue
            // iOS settleSentBeforeConfirmed: hard is degradeIsHardFailure — every hard check, trust scope included (it read
            // only DCAP, NVIDIA and TLS, so a broken scope cleared the mark); a pass is the policy reading allow; anything
            // else (an outage, a soft state) leaves the mark pending.
            val outcome = if (key != current || !attests) "unsettled" else settleOutcome(sendPolicy, if (degradeIsHardFailure) blockFraming else null)
            if (outcome == "unsettled" && key == current && attests) { if (saidUnsettled.add(key)) onRecordSettled?.invoke(key, outcome); continue }
            awaitingSettle -= key; saidUnsettled -= key
            val held = heldE2EE.remove(key) ?: 0
            if (outcome == "pass") e2eeMessageCount += held
            if (outcome != "pass") neverConfirmed += key
            if (outcome != "unsettled") settled[key] = outcome   // before anyone is told: a reply that ends now reads it
            onRecordSettled?.invoke(key, outcome)
        }
    }

    /** (record, reason) pairs the user has already said "send anyway" to. */
    internal val confirmedDegrades = HashSet<String>()   // internal: TierDowngradeTest plants the post-flip key
    /** How many (record, reason) answers are remembered: read-only, so the app's tests can see that an answer wrote none. */
    val confirmedDegradeCount: Int get() = confirmedDegrades.size

    /** One confirm per (record, reason): the record is its fetch time and nonce; a pending confirm is its own reason. */
    fun confirmationKey(pending: Boolean): String? {
        val att = attestation ?: return null
        // Past its hour a record is another thing to answer for: never let a "send anyway" given before cover it. Until 2026-12-23 the answer to
        // the fresh record's still-checking ask was found again while its refetch was out, and the send left unasked, sealed to the old record.
        val record = "${att.fetchedAt.toEpochMilli()}|${att.gatewayNonce ?: att.gpuNonce ?: ""}${if (recordExpired(att)) "|past its hour" else ""}"
        // F4 strict (iOS, sendgate.json 0.5.15): a couldn't-check already known (policy
        // confirm) is what the ask answers, even while other checks run — one answer covers the record. "pending" only when
        // nothing is known yet.
        val reason = if (pending && sendPolicy != TrustSendPolicy.CONFIRM) "pending" else e2eeDegradedReason ?: ""
        return "$record|$reason"
    }
    fun hasConfirmed(pending: Boolean): Boolean {
        // iOS: the tier-downgrade ask is answered only by its own "send without encryption"
        // (SealedModels.accept). A tier flip clears neither the record nor confirmedDegrades, so an earlier "send anyway" on the
        // held record must never count; what kept it shut was only that the key's reason half moves.
        if (sealedModelWentPlain) return false
        return confirmationKey(pending)?.let { it in confirmedDegrades } ?: false
    }
    fun rememberConfirmation(pending: Boolean, downgradeAskShown: Boolean = false) {   // false by default: only the downgrade ask's own answer says true
        // "send without encryption" to a downgrade: the consent is the id's removal, asked once per downgrade (item 1).
        // 1.1.1 audit cut review item 1: the answer carries WHICH ask was shown. The tier can flip to plain while a soft,
        // list-failed or still-checking ask is open, and that ask's "send anyway" is not this consent: nothing is remembered,
        // the model stays armed, and the downgrade ask is what the next send shows.
        if (sealedModelWentPlain) { if (downgradeAskShown) acceptPlainModel(); return }
        confirmationKey(pending)?.let { confirmedDegrades += it; touch() }
    }
    /**
     * The downgrade ask's own answer ("send without encryption"), and nothing else: the active model's id leaves the sealed
     * list. Audit line/112: it never touches confirmedDegrades — consent to a downgrade is per model, a soft degrade's is per
     * (record, reason), and one answer must never stand for the other. A no-op unless the downgrade is owed.
     */
    fun acceptPlainModel() {
        if (!sealedModelWentPlain) return
        // no consent to a plain send while a known mismatch stands: that ask is not shown ([tierDowngradeAsk]), so no answer is its own
        if (knownMismatchStands) return
        // R1: on a Messages setup the consent is that setup's own and the model stays armed for the others ([SealedModels.accept])
        activeProvider?.let { sealedModels.accept(it); touch() }
    }

    /** The policy the composer asks with: a confirm already given for this record and reason doesn't ask again. */
    val sendPolicyAfterConfirmations: TrustSendPolicy
        get() = if (sendPolicy == TrustSendPolicy.CONFIRM && hasConfirmed(pending = false)) TrustSendPolicy.ALLOW else sendPolicy

    /** Whether sending a message requires user confirmation because E2EE is expected but cannot be established. */
    val requiresE2EEConfirmation: Boolean
        get() {
            val provider = activeProviderSource()
            if (provider == null || ProviderCapability.ATTESTATION !in provider.capabilities) return false
            return attestationState == AttestationState.DEGRADED
        }

    /** What it means when near.ai publishes no direct host for the model. */
    enum class MissingHostOutcome { DEGRADED, ORDINARY }

    companion object {
        /** [KnownMismatches.stillKnown]: what ends a mismatch already found, and what never does. */
        internal fun stillKnown(known: Set<KnownFile>, scopes: List<NearTrustScope>, everyLogSeen: Boolean): Set<KnownFile> =
            KnownMismatches.stillKnown(known, scopes, everyLogSeen)

        private const val SETTLE_POLL_MS = 100L
        /** (c)'s landed files are published at each stage's end and at most this often between (android-only, the send glide). */
        internal const val COMPOSE_PUBLISH_MS = 250L
        /**
         * How long an unknown near.ai tier may hold the verdict (the same on both apps): past it
         * the state settles to the soft degrade, where the send asks, instead of "verifying" forever.
         */
        const val TIER_DEADLINE_MS = 20_000L
        /** The keyless tier list's retries after its first try (iOS VerdictDeadline.tierRetryDelays). */
        private val TIER_RETRY_DELAYS_MS = listOf(2_000L, 4_000L)
        /**
         * What a record's checks say of the replies marked on it, once they have ended (reply-machine.json `settles`, kit 0.6.7). Only evidence of a failure is one: a block
         * worded as unconfirmed, still checking or couldn't check leaves the mark as it is.
         */
        internal fun settleOutcome(policy: TrustSendPolicy, framing: BlockFraming?): String =
            if (policy == TrustSendPolicy.BLOCK && framing == BlockFraming.FAILED) "hardFail" else if (policy == TrustSendPolicy.ALLOW) "pass" else "unsettled"
        /** How long GitHub's lookups wait for NVIDIA's answer ([afterNvidia]). */
        const val GITHUB_WAITS_MS = 5_000L
        /** Approved 2026-12-26, the iPhone's words: a new install, and near.ai's directory doesn't answer. */
        const val NO_ADDRESS = "near.ai's address list didn't answer, so teemoon couldn't reach this model's secure enclave."
        /** The degrade reason, and the ask's body, when the tier list never came (iOS VerdictDeadline.tierReason; the verify card). */
        const val TIER_REASON = "near.ai's model list didn't load, so teemoon couldn't confirm this model runs on its own hardware."

        /** Maximum age before the Ed25519 key is considered stale and refetched. */
        /**
         * How long a record is used without a new check: an hour, on the wall clock and the boot clock ([recordExpired]), as near.ai's own SDK
         * keeps one (docs/SDK_ADOPTION.md, D4; it was 10 minutes; iOS port pending (1.2.2)). Longer than
         * 10 minutes only because the age is read again at the last gate and before every later round.
         */
        const val ATTESTATION_MAX_AGE_SECONDS: Long = 3_600
        /**
         * A verifier that threw (trust-verifier-error): its reason line. The raw exception goes to
         * the log only — it is our failure, not evidence, and it names nothing the reader can check.
         */
        const val VERIFIER_ERROR = "this check failed inside teemoon, so it proves nothing."
        /** The hero's cause when the DCAP verifier threw (after "sending is blocked."). */
        const val VERIFIER_BROKE = "a hardware check broke inside teemoon."
        /**
         * DRAFT, not yet approved (the wording follows iOS's draft, SNPDraftCopy on the iOS branch, iOS port
         * pending (1.2.2)): near.ai's verifier could not check an Intel quote on this phone. It blocks; it says nothing about the hardware.
         */
        const val DCAP_LOCAL_FAULT = "couldn't check this Intel hardware quote on this phone."
        /** [DCAP_LOCAL_FAULT] as a quote's reason (the DCAP row and failureReason), without its full stop. */
        const val DCAP_LOCAL_FAULT_REASON = "couldn't check this Intel hardware quote on this phone"
        /**
         * DRAFT, not yet approved (iOS port pending (1.2.2)): Intel's revocation list in
         * the collateral this phone fetched was outside its window (CrlExpired). The phone's date and time are the likely cause, as for
         * AMD's ([ListedEnclaveReason.AMD_CRL_STALE]). It blocks; it says nothing about the hardware.
         */
        const val INTEL_CRL_STALE = "couldn't check Intel's revocation list (check this phone's date and time)."
        /** near-send-gate-words: the cause when Intel couldn't be asked about a quote. */
        const val INTEL_UNREACHABLE = "teemoon couldn't reach Intel to check the hardware."
        const val ATTESTATION_RETRY_INTERVAL_SECONDS: Long = 60

        /**
         * sendgate.json `sendRefetch` (kit 0.9.0; iOS ConfidentialSession.sendRefetches (iOS v1.3.2)): whether a send with no record asks
         * near.ai again before it asks the user. [secondsSinceAttempt] null: never attempted.
         */
        fun sendRefetches(hasRecord: Boolean, lastFetchFailed: Boolean, keyRejected: Boolean, secondsSinceAttempt: Long?): Boolean {
            if (hasRecord || !lastFetchFailed) return false
            // An unreachable answer may be stale (a key saved offline): never ask the user from it. Only near.ai's own
            // rejection of the key waits out the interval, since the same key gets the same answer.
            if (!keyRejected) return true
            return secondsSinceAttempt?.let { it > ATTESTATION_RETRY_INTERVAL_SECONDS } ?: true
        }

        /**
         * Whether a return (to the foreground, or of the network) asks near.ai again after a failed fetch (iOS
         * formal Return, RefetchAfterFailedFetch). [sendRefetches]'s rule without its record clause: a failed latest
         * fetch is asked again beside a cached record too. near.ai's rejection of the key still waits out
         * [ATTESTATION_RETRY_INTERVAL_SECONDS] (the same key gets the same answer); an unreachable answer is asked again at once.
         */
        fun returnRefetches(lastFetchFailed: Boolean, keyRejected: Boolean, secondsSinceAttempt: Long?): Boolean =
            sendRefetches(hasRecord = false, lastFetchFailed = lastFetchFailed, keyRejected = keyRejected, secondsSinceAttempt = secondsSinceAttempt)

        /**
         * ORDINARY is honest only for a tier that claims no encryption. An
         * own-fleet model with no host is unexplained — cold directory, failed
         * fetch, or a gap in the published map — and all three are "couldn't
         * check", which must not read as "nothing to encrypt".
         *
         * An id the guess does not know is UNKNOWN (iOS), and it degrades
         * too. That is the safe direction: it asks.
         */
        fun outcomeWhenNoDirectHost(model: String): MissingHostOutcome = when (NearAIModelCatalog.confidentiality(model)) {
            NearAIModelCatalog.Confidentiality.TEE_OWN, NearAIModelCatalog.Confidentiality.UNKNOWN -> MissingHostOutcome.DEGRADED
            NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY, NearAIModelCatalog.Confidentiality.PROXIED -> MissingHostOutcome.ORDINARY
        }
    }
}
