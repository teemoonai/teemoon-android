// backlog #108 round 3 (kit sendgate 0.9.10; the iOS repo, an earlier commit, as handoff/108/108-android.md describes it, the Swift not read here): hardBreakReason(countUnconfirmedRunning),
//        listedHardBreakReason(countUnconfirmedRunning): the line of the evidence BESIDE an unbound log's mismatch, which the unconfirmed line never stands in for.
// backlog #108 (1.2.2, kit sendgate 0.9.9): follows teemoon/Confidential/TrustScope.swift at the iOS repo, an earlier commit (fix/122-unbound-running) AS handoff/108-android.md DESCRIBES IT; the Swift
//        was not read here. running(actions:bound:…) calls pairs.check whatever `bound` is, so an unbound log's running files are fetched and hash-checked with the bound log's pairs, cap
//        and budget; a mismatch is a hard break whose line is the unconfirmed one; only the chat-path bodies and the walk need the bind. No port sha is claimed: ports.json carries this as a note until the Swift at 901bed6 is read and the pair is bumped.
// ports: teemoon/Confidential/TrustScope.swift (iOS v1.3.0; 1.2.1 audit FIX 2: pathTrace(host:); android-only `walking`, audit F2: a failed body fetch is untraceable, not pending;
//        round 3, audit of record M1: running(actions:bound:model:host:pairs:) still names what an unbound log runs: unboundRunning, the audit rollup's alone)
// ports: teemoon/Confidential/Verifiers.swift (iOS, not in its public tree; fix/121-chatpath-pending: the scope is published before chatPath, so a path not traced yet is nil; runningSection says null while no running body has landed, android-only)
// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift readScopeReason (iOS v1.3.0; hardBreakReason: boot absent reads TrustScopeText.BOOT_RECORD_MISSING_BANNER, a real mismatch keeps BOOT_LOG_BROKEN)
// ports: teemoon/Confidential/TrustScope.swift (iOS v1.3.0; 1.1.2: hardBreak counts boot == absent: the read scope and every listed scope read one rule, the SDK's)
// ports: teemoon/Confidential/TrustScope.swift (iOS v1.3.0; 1.1.1 audit integ read item 2: run(): info.tcb_info as an object or a string holding the JSON)
// ports: teemoon/Confidential/TrustScope.swift (iOS v1.3.0; 1.1.1 audit A10 (listedHardBreakReason): a listed scope's break reads the listed-enclave lines, the read scope's own are unchanged)
// ports: teemoon/Confidential/RunningPairCheck.swift (iOS v1.3.0; 1.1.1 audit cut review item 3: FetchBudget = RunningPairCheck.Budget, ComposeFiles.FETCH_BUDGET = fetchBudget)
// ports: teemoon/Confidential/TrustScope.swift (iOS v1.3.0; activeRunning: the sheet's running list is active infrastructure only;
//        runningSection)
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// The 1.1.0 near.ai trust scope as data (pm 2026-11-04, iOS trust scope draft 1): the field names iOS keeps stable on
// AttestationSummary.Input and TrustVerdict.Input. AHEAD OF iOS's code — wired to its field names, not ported from a
// commit; reconcile with that commit when it lands. No words here: the screens' lines wait on the maintainer's review page
// (near-trust-scope), and the log is "the action log" (compose_manager_attestation.actions) everywhere.

/** (a) The compose-manager quote binds the action log to the model's hardware ([ComposeManagerBinding]). */
sealed interface DeployLogBinding {
    data object Bound : DeployLogBinding
    data class NotBound(val reason: Reason) : DeployLogBinding
    data class Mismatch(val check: Check) : DeployLogBinding
    /**
     * Intel couldn't be asked about the compose manager's quote, or either side of the TCB comparison; every local
     * check (actions hash, nonce, same TD) passed. Soft, never hard: the send asks (near-send-gate-rule, iOS
     * ActionLogBinding.unchecked). Not bound, so nothing from the log is shown as pinned.
     */
    data object Unchecked : DeployLogBinding
    /**
     * The compose manager's quote couldn't be checked on this phone ([kind]: near.ai's verifier failing here, or Intel's revocation
     * list outside its window), and every local check (actions hash, nonce, same TD) passed. Unlike [Unchecked] (Intel not answering,
     * which asks) it is a hard block with no send-anyway, as the same failure on any other quote is; and unlike [Mismatch] it says
     * nothing against the log (security review of #137, 2026-12-19: it read "the action log doesn't match", and on iOS it fell to a
     * soft send-anyway). Not bound, so nothing from the log is shown as pinned.
     */
    data class CouldntCheck(val kind: DcapVerification.CouldntCheck) : DeployLogBinding

    enum class Reason { NO_LOG, CHECKING, NO_NODE_QUOTE }
    /** quote: unparseable or failed DCAP; tcbDiffers: its TCB verdict is not the node quote's (one platform, one verdict). */
    enum class Check { QUOTE, ACTIONS_HASH, NONCE, SAME_TD, TCB_DIFFERS }
}

/** (b) RTMR3's boot event log replayed against the model node quote ([Rtmr3Replay]). */
sealed interface BootLogReplay {
    data object Matches : BootLogReplay
    data object Absent : BootLogReplay
    data class Mismatch(val what: What) : BootLogReplay

    enum class What {
        RTMR3, EVENT_DIGEST, COMPOSE_HASH, OS_IMAGE_HASH,
        /** near.ai's SDK verified the report, and the app's own list says something else, or can't be read. */
        OTHER_READING,
    }
}

/** (2) The compose-manager seat: what the measured launch config declares, and what the action log says started. */
data class ComposeManagerSeat(val declared: String, val running: String?, val source: Source) {
    /** DEPLOY_LOG only once (a) is Bound: before that nothing from the log may be shown as pinned. */
    enum class Source { DEPLOY_LOG, DECLARED_ONLY }
}

/** (c) One row of what the action log names as up. Only the engine's and the proxy's files are fetched and hash-checked. */
/**
 * (c) One service the action log names as up. [service] "" = a whole file that couldn't be read: services unknown.
 * [undecidable]: a later up of another file whose revision lacks this name may have removed it, so the log can't say
 * whether it still runs (audit 2026-11-06, per service: DeployLog.undecidableServices).
 */
data class RunningService(val service: String, val file: String?, val fileSHA256: String?, val commit: String?, val tag: String?, val since: String?,
                          val undecidable: Boolean = false,
                          /** The log entry that attributed it (its index): liveness asks what came after (iOS). */
                          val entry: Int = 0)

/** (d) The measured launcher found through its multi-platform index ([ImageIndexResolution]). */
sealed interface LauncherIndex {
    data class ViaIndex(val indexDigest: String) : LauncherIndex
    data object NotFound : LauncherIndex
    data object Checking : LauncherIndex
    data object NotChecked : LauncherIndex
}

/** The five, as one value the session computes and the verdict and the summary read. */
data class NearTrustScope(
    val deployLogBinding: DeployLogBinding,
    val bootLogReplay: BootLogReplay,
    val composeManager: ComposeManagerSeat?,
    val runningServices: List<RunningService>,
    val launcherIndex: LauncherIndex,
    /**
     * (c) The distinct (commit, file) pairs of what the log names as up ([comparedRunning]) and what fetching each found. Whatever (a) said
     * (backlog #108, kit sendgate 0.9.9 unboundRunningRule; iOS TrustScope.running (iOS v1.3.0)): a log no hardware confirms is compared too,
     * with the same pairs, cap and budget. Until 1.2.2 this was empty until (a) bound the log.
     */
    val composeFiles: List<ComposeFilePair> = emptyList(),
    /**
     * (c) What the walk reads service names from, fetched before the pairs (the cap is the pairs'): the newest whole file
     * of each file, and every up revision (rule 3) — each source once.
     */
    val wholeFileSources: List<DeployLog.Source> = emptyList(),
    /** Which running services this chat's requests pass through, from the host the app connected to (ChatPath). */
    val chatPath: ChatPath.Result? = null,
    /** The image every running service runs, from the same files; null when any is unread, or none is running ([IncidentWarning]). */
    val runningImages: List<ImageRef>? = null,
    /**
     * What a log that is NOT bound names as up: the same walk as [runningServices], read off the report as served, for the audit rollup alone
     * ([runningSources]). Empty on a bound log, whose rows are [runningServices]. iOS `TrustScope.running(actions:bound:…)` (iOS v1.3.0) walks
     * the log whatever (a) said (only the bodies and the path need the bind), so on a path this record can't be traced from
     * (`ModelNodeAudit.onPath`'s `.untraceable`) every running revision's page still reaches the rollup. Android kept every row behind the
     * bind, so an unbound log named nothing as running: a LEAKS or COMPROMISABLE page on a running revision that no own card names never
     * reached the rollup, and the lock and hero stayed green where iOS and 1.2.0 showed orange (audit of record M1, 2026-12-16; formal
     * UntraceableCountsRunningPages). Nothing is proven by these rows: the sheet's running list ([activeRunning]) never reads them, no chat
     * path is walked from them and no body is read for one.
     *
     * Since 1.2.2 (backlog #108, pm 2026-12-16: one rule on both platforms) their files ARE fetched and hash-checked ([composeFiles]), as iOS
     * does: 1.2.1 fetched nothing for a log that wasn't bound, so it could not find a running file that doesn't hash to what the log says ran,
     * and the send went out. A forged unbound log can at worst cause a refusal (availability), never a send to an enclave nobody confirmed. A
     * whole file whose bytes don't hash to the log's pin still reads as one row with service "": the revision still counts for the rollup.
     */
    val unboundRunning: List<RunningService> = emptyList(),
    /**
     * This enclave served no action log, or one that can't be read (no compose-manager attestation, or no `actions` array in it): nothing
     * says which files it runs. Kit sendgate 0.9.13 unboundCasesRule, `beside: logAbsent` (round 5, H1): that is not every log seen, exactly
     * like a list that failed, so a file no longer being named ends no known mismatch ([KnownMismatches.stillKnown]). Read by nothing else.
     */
    val logAbsent: Boolean = false,
    /**
     * Services the newest running revision of a file names that no retained log entry attributes ([DeployLog.unattributedServices]; android
     * leads, the audit round of 2026-12-22; iOS port pending (1.2.2)). The log was pruned past the entries that created them, so nothing
     * ties what runs there to a revision. The audit rollup's alone, and only ever as a gap ("not everything here has been reviewed
     * yet"): no gate, severity, reason line or sheet row reads it. From a log that isn't bound too, as [unboundRunning] is.
     */
    val unattributedServices: List<String> = emptyList(),
) {
    /**
     * The sheet's "running now" list: active infrastructure only (the maintainer 2026-11-08, iOS) — the rows the log
     * vouches for (not undecidable) plus this chat's path; with no path, every row. Display only: the hash checks, the
     * hard break and the LEAKS rollup read [runningServices] and the path.
     */
    val activeRunning: List<RunningService> get() {
        val hops = (chatPath as? ChatPath.Result.Path)?.hops ?: return runningServices
        return runningServices.filter { r -> !r.undecidable || hops.any { it.service == r.service && it.source == ChatPath.sourceOf(r) } }
    }

    /**
     * The rows the audit rollup reads as running on this node: a bound log's, else what an unbound log names ([unboundRunning]). The rollup
     * only (iOS `scope.running` as TrustHero.modelNodeAudit and ModelNodeAudit.listedState read it); never the gate, never the sheet.
     */
    val rollupRunning: List<RunningService> get() = runningServices.ifEmpty { unboundRunning }

    /**
     * (c) The rows whose files are fetched and hash-checked: a bound log's, else what a log no hardware confirms names (backlog #108). The
     * same rows as the rollup's; the session's compose pass asks for their pairs ([ComposeFiles.toFetch]) and [composeFiles] carries the checks.
     */
    val comparedRunning: List<RunningService> get() = rollupRunning

    /** (c) A fetched file at the log's pinned commit doesn't hash to its pin. Evidence whatever (a) said; what it is called depends on (a). */
    val runningMismatch: Boolean get() = composeFiles.any { it.check is ComposeFileCheck.Mismatch }

    /** Their revisions (iOS `scope.running.map(\.service.source)`): what `ModelNodeAuditPath.onPath` adds pages for on an ambiguous or untraceable path. */
    val runningSources: List<DeployLog.Source> get() = rollupRunning.mapNotNull(ChatPath::sourceOf)

    /**
     * (c) walks only a bound log from a host: anything else can never be traced, so never read it as pending (iOS TrustScope.pathTrace (iOS v1.3.0),
     * 1.2.1 audit FIX 2). Every permanent-null cause is untraceable: an unbound or unchecked log, no actions in the report, no GPU-node host,
     * a listed enclave with no report.
     *
     * [walking] (android-only, audit F2): something this attempt still waits on may set the path — the session's (c) pass for this record, or
     * Intel's verdict that (a) binds on ([DeployLogBinding.Reason.CHECKING]). iOS's walk always answers (a file it couldn't read is .ambiguous),
     * so iOS needs no such input; Android's [runningSection] says null while no running body has landed, and a GitHub fetch that failed for
     * every body left that null for good: LEAKS read INCOMPLETE forever. Pending only while the fetch is in flight; after it, untraceable.
     */
    fun pathTrace(host: String?, walking: Boolean): PathTrace {
        chatPath?.let { return PathTrace.Traced(it) }
        if (host == null || !walking) return PathTrace.Untraceable
        return when (val b = deployLogBinding) {
            DeployLogBinding.Bound -> PathTrace.Pending
            is DeployLogBinding.NotBound -> if (b.reason == DeployLogBinding.Reason.CHECKING) PathTrace.Pending else PathTrace.Untraceable
            else -> PathTrace.Untraceable
        }
    }

    /** No compose-manager quote or no boot log: the audit rollup's coverage only (TrustPresentation's reviewed row). The gate reads the boot log itself (1.1.2). */
    val listedEvidenceAbsent: Boolean get() = deployLogBinding is DeployLogBinding.NotBound || bootLogReplay is BootLogReplay.Absent

    enum class Severity { NONE, SOFT, HARD }

    /** The session's degrade line when this scope is a hard break: (a) first, as iOS orders them. */
    val hardBreakReason: String? get() = hardBreakReason(countUnconfirmedRunning = true)

    /**
     * [hardBreakReason] with an unbound log's running mismatch counted or left out, as [severity] counts it (backlog #108 round 3, kit
     * sendgate 0.9.10: failed outranks unconfirmed and its reason names the other evidence; an unconfirmed block carries only its own line,
     * which the session says itself, [ConfidentialSession.blockFraming]). Left out, this is the line of whatever ELSE breaks the scope.
     */
    fun hardBreakReason(countUnconfirmedRunning: Boolean): String? = hardBreak(countUnconfirmedRunning)?.line

    /** [hardBreakReason] with its failed check's kind, typed where the line is chosen (security review of #137, 2026-12-19). */
    fun hardBreak(countUnconfirmedRunning: Boolean): CheckFailure? = when {
        deployLogBinding is DeployLogBinding.Mismatch -> CheckFailure(FailedCheck.CODE_MISMATCH, ACTION_LOG_BROKEN)
        bootLogReplay is BootLogReplay.Mismatch -> CheckFailure(FailedCheck.CODE_MISMATCH, BOOT_LOG_BROKEN)
        // no boot log blocks the read enclave too (1.1.2, the SDK's rule). A missing record is not a mismatch: its own line, never
        // BOOT_LOG_BROKEN (iOS bootRecordMissingBanner; until then it borrowed the mismatch line)
        bootLogReplay is BootLogReplay.Absent -> CheckFailure(FailedCheck.CHECK_UNFINISHED, TrustScopeText.BOOT_RECORD_MISSING_BANNER)
        // the signed-log line only against a log (a) bound; under a log no hardware confirms the evidence is unconfirmed, and says so (backlog #108)
        runningMismatch && deployLogBinding == DeployLogBinding.Bound -> CheckFailure(FailedCheck.CODE_MISMATCH, RECIPE_UNVERIFIED)
        runningMismatch && countUnconfirmedRunning -> CheckFailure(FailedCheck.CHECK_UNFINISHED, TrustScopeText.UnboundRunning.REASON)
        // the manager quote couldn't be checked: after the evidence above, which keeps its own line
        deployLogBinding is DeployLogBinding.CouldntCheck -> couldntCheckFailure(deployLogBinding.kind)
        else -> null
    }

    /** The same break read as a LISTED enclave's: never the read enclave's action-log, boot-log or recipe line (1.1.1 audit A10). */
    val listedHardBreakReason: String? get() = listedHardBreakReason(countUnconfirmedRunning = true)

    /** [listedHardBreakReason] with an unbound log's running mismatch counted or left out: another listed enclave's is unconfirmed too (round 3, Android audit L4). */
    fun listedHardBreakReason(countUnconfirmedRunning: Boolean): String? = listedHardBreak(countUnconfirmedRunning)?.line

    /** [listedHardBreakReason] with its kind: another enclave's break is the list's; a check that couldn't be done is unfinished. */
    fun listedHardBreak(countUnconfirmedRunning: Boolean): CheckFailure? = when {
        deployLogBinding is DeployLogBinding.Mismatch -> CheckFailure(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.ENCLAVE_FAILED)
        bootLogReplay is BootLogReplay.Mismatch -> CheckFailure(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.BOOT_LOG)
        // no boot log blocks a listed enclave too (the SDK's rule, 1.1.2); the read enclave's own line is not this one
        bootLogReplay is BootLogReplay.Absent -> CheckFailure(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.ENCLAVE_FAILED)
        runningMismatch && (countUnconfirmedRunning || deployLogBinding == DeployLogBinding.Bound) -> CheckFailure(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.ENCLAVE_FAILED)
        // never "an enclave failed": the couldn't-check line, as for the read enclave's (security review of #137, 2026-12-19)
        deployLogBinding is DeployLogBinding.CouldntCheck -> couldntCheckFailure(deployLogBinding.kind)
        else -> null
    }

    /** Evidence against the scope (a log or boot record that doesn't match, or none): HARD for a reason other than a check that couldn't be done. */
    val hardEvidence: Boolean
        get() = deployLogBinding is DeployLogBinding.Mismatch || bootLogReplay is BootLogReplay.Mismatch || bootLogReplay is BootLogReplay.Absent ||
            (runningMismatch && deployLogBinding == DeployLogBinding.Bound)

    /**
     * (a) or (b) mismatch, or no boot log (1.1.2), is a hard break (red, blocks); not bound is soft (orange, doesn't block). (d)'s
     * notFound is the existing non-blocking provenance failure and is reported there, not here.
     */
    val severity: Severity get() = severity(countUnconfirmedRunning = true)

    /**
     * [severity], with an unbound log's running mismatch counted or left out (backlog #108, kit sendgate 0.9.9; formal
     * UnboundRunMismatchBlocksUnconfirmed). Counted, it is HARD: the gate blocks, as for a bound log. Left out, this says whether anything ELSE
     * breaks the scope, which is how the session knows the block's only evidence is the unconfirmed one
     * ([ConfidentialSession.blockFraming], iOS blockFraming). A bound log's mismatch is always counted.
     * [countCouldntCheck] false leaves out a manager quote that couldn't be checked: what is left is evidence. For the block's words alone.
     */
    fun severity(countUnconfirmedRunning: Boolean, countCouldntCheck: Boolean = true): Severity = when {
        deployLogBinding is DeployLogBinding.Mismatch || bootLogReplay is BootLogReplay.Mismatch || bootLogReplay is BootLogReplay.Absent -> Severity.HARD
        runningMismatch && (countUnconfirmedRunning || deployLogBinding == DeployLogBinding.Bound) -> Severity.HARD
        // a manager quote that couldn't be checked blocks, with no send-anyway (security review of #137, 2026-12-19)
        deployLogBinding is DeployLogBinding.CouldntCheck -> if (countCouldntCheck) Severity.HARD else Severity.SOFT
        deployLogBinding is DeployLogBinding.NotBound || deployLogBinding == DeployLogBinding.Unchecked -> Severity.SOFT
        composeFiles.any { it.check == ComposeFileCheck.Unpublished } -> Severity.SOFT
        else -> Severity.NONE
    }

    companion object {
        /** The couldn't-check line and kind for a manager quote's [kind]: the same lines the record's own quotes read. */
        fun couldntCheckFailure(kind: DcapVerification.CouldntCheck): CheckFailure = CheckFailure(FailedCheck.CHECK_UNFINISHED, when (kind) {
            DcapVerification.CouldntCheck.INTEL_REVOCATION -> ConfidentialSession.INTEL_CRL_STALE
            DcapVerification.CouldntCheck.AMD_REVOCATION -> ListedEnclaveReason.AMD_CRL_STALE
            DcapVerification.CouldntCheck.AMD_COLLATERAL -> ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE
            DcapVerification.CouldntCheck.AMD_BUSY -> ListedEnclaveReason.AMD_BUSY
            DcapVerification.CouldntCheck.AMD_LOCAL_FAULT -> ListedEnclaveReason.AMD_LOCAL_FAULT
            DcapVerification.CouldntCheck.INTEL_LOCAL_FAULT -> ConfidentialSession.DCAP_LOCAL_FAULT
            DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE -> ListedEnclaveReason.ENGINE_UNAVAILABLE
            DcapVerification.CouldntCheck.INTEL_UNREACHABLE -> ConfidentialSession.INTEL_UNREACHABLE
        })

        /**
         * The degrade lines for a hard break, one per check — two banner lines, not one combined (near-trust-scope,
         * approved by the maintainer 2026-11-06T10:34Z).
         */
        const val ACTION_LOG_BROKEN = "the action log doesn't match the compose manager's hardware quote."
        const val BOOT_LOG_BROKEN = "the boot event log doesn't match the model's hardware quote."
        /**
         * (c)'s banner against a BOUND log: the recipe line the session already uses for the model layer's file (reused as-is;
         * near-trust-scope, approved 2026-11-06). Its form before (a) binds the log, which may not call it signed, was RECIPE_UNVERIFIED_UNBOUND
         * ("the running recipe doesn't match the action log, so the launched configuration is unverified."); since 1.2.2 that is
         * [TrustScopeText.UnboundRunning.REASON], as iOS replaced runningMismatchUnsignedBanner (backlog #108).
         */
        const val RECIPE_UNVERIFIED = "the running recipe doesn't match the signed action log, so the launched configuration is unverified."
        /** (a)'s approved lines when Intel couldn't check the compose manager's quote (near-send-gate-words, 2026-11-06). */
        const val ACTION_LOG_NOT_CHECKED = "action log not checked: Intel's check couldn't be completed, so the log below is what near.ai reports, not proven."
        const val ACTION_LOG_NOT_CHECKED_SHORT = "action log not checked"

        /**
         * [from] over a node quote's and a compose-manager quote's DCAP verdicts: either side of the TCB comparison unchecked is
         * not a disagreement, and an unchecked manager quote is not a failure. The read enclave's scope and each listed enclave's
         * (1.1.1 audit A4) are built through here, so the listed ones are judged exactly as the read one is.
         */
        fun fromDcap(report: JsonObject, sentNonceHex: String, nodeQuoteHex: String?, node: DcapVerification?, manager: DcapVerification?,
                     fetched: Map<Pair<String, String>, ComposeFileFetch>, bodies: Map<DeployLog.Source, String> = emptyMap(), host: String? = null): NearTrustScope {
            val managerTcb = (manager as? DcapVerification.Verified)?.tcbStatus
            val nodeTcb = (node as? DcapVerification.Verified)?.tcbStatus
            val osImageHash = ((report["info"] as? JsonObject)?.get("os_image_hash") as? JsonPrimitive)?.content
            val unchecked = manager is DcapVerification.Unchecked || (manager != null && node is DcapVerification.Unchecked)
            // the manager quote couldn't be checked here: not a failed quote (the local checks run as if it passed), a hard block of its own
            val couldntCheck = (manager as? DcapVerification.Failed)?.couldntCheck
            return from(report, sentNonceHex, nodeQuoteHex, osImageHash,
                managerDcap = if (couldntCheck != null) true else manager?.takeUnless { it.isUnchecked }?.let { !it.isHardFailure },
                tcbDiffers = managerTcb != null && nodeTcb != null && managerTcb != nodeTcb, launcherIndex = LauncherIndex.NotChecked,
                fetched = fetched, hardwareUnchecked = unchecked, bodies = bodies, host = host, managerCouldntCheck = couldntCheck)
        }

        /**
         * From the model's attestation report: [report] is one model attestation (it carries
         * compose_manager_attestation and info.tcb_info), [sentNonceHex] the nonce this session sent, [nodeQuoteHex]
         * the model node's quote. [managerDcap]: the manager quote's DCAP verdict, null while it runs; [tcbDiffers]: its
         * TCB status is not the node quote's. [bodies]: the running revisions' files, hash-checked, for the chat path
         * and the answering proxy; [host]: the model node's host this report came from.
         */
        fun from(report: JsonObject, sentNonceHex: String, nodeQuoteHex: String?, osImageHash: String?,
                 managerDcap: Boolean?, tcbDiffers: Boolean, launcherIndex: LauncherIndex,
                 fetched: Map<Pair<String, String>, ComposeFileFetch> = emptyMap(), hardwareUnchecked: Boolean = false,
                 bodies: Map<DeployLog.Source, String> = emptyMap(), host: String? = null,
                 managerCouldntCheck: DcapVerification.CouldntCheck? = null): NearTrustScope {
            val cm = report["compose_manager_attestation"] as? JsonObject
            // 1.1.1 audit integ read, item 2 (iOS TrustScope.swift (iOS v1.3.0) run()): tcb_info is an object, or a string
            // holding that object's JSON (a node that serialises it twice); read the string as the object, never as absent.
            val tcbElement = (report["info"] as? JsonObject)?.get("tcb_info")
            val tcbInfo = tcbElement as? JsonObject
                ?: (tcbElement as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val binding = deployLogBinding(cm, sentNonceHex, nodeQuoteHex, managerDcap, tcbDiffers, hardwareUnchecked)
                .let { b -> if (managerCouldntCheck != null && (b == DeployLogBinding.Bound || b == DeployLogBinding.Unchecked)) DeployLogBinding.CouldntCheck(managerCouldntCheck) else b }
            val actions = cm?.get("actions") as? JsonArray
            val bound = binding == DeployLogBinding.Bound && actions != null
            val declared = (tcbInfo?.get("app_compose") as? JsonPrimitive)?.content?.let(DeployLog::declaredManager)
            val seat = declared?.let { d ->
                if (bound) ComposeManagerSeat(d, DeployLog.runningManager(actions), ComposeManagerSeat.Source.DEPLOY_LOG)
                else ComposeManagerSeat(d, null, ComposeManagerSeat.Source.DECLARED_ONLY)
            }
            // A whole file's service names come only from a body that hashes to what the log pins for it (a down no up pins
            // is read unhashed, commit-addressed over TLS); anything else is unreadable: services unknown.
            val servicesIn = { src: DeployLog.Source ->
                (fetched[src.commit to src.file] as? ComposeFileFetch.Digest)
                    ?.takeIf { src.fileSha256.isEmpty() || it.sha256.equals(src.fileSha256, ignoreCase = true) }?.services
            }
            val model = (report["model_name"] as? JsonPrimitive)?.contentOrNull
            val (services, path) = if (bound) runningSection(actions, servicesIn, bodies, model, host) else emptyList<RunningService>() to null
            // Not bound: the log still names what runs (iOS TrustScope.running(actions:bound:…) (iOS v1.3.0), audit of record M1). No body is
            // read and no path is walked: [unboundRunning] says who may read it.
            val unbound = if (!bound && actions != null) DeployLog.runningServices(actions, servicesIn) else emptyList()
            // Backlog #108 (iOS: running(actions:bound:…) calls pairs.check whatever `bound` is; kit sendgate 0.9.9): the files the log
            // names are compared whatever (a) said — the same whole-file sources, pairs and cap. Android 1.2.1 kept both lists behind the bind,
            // so the session asked GitHub for nothing under an unbound log and a file that doesn't hash to what the log says ran could not be
            // found: the send went out (SOFT, not bound). Only the bodies, the path and the images below still need the bind.
            return NearTrustScope(binding, bootLogReplay(report, nodeQuoteHex, osImageHash), seat, services, launcherIndex,
                if (actions != null) ComposeFiles.pairs(if (bound) services else unbound, fetched) else emptyList(),
                if (actions != null) (DeployLog.wholeFileSources(actions) + DeployLog.upRevisionSources(actions)).distinct() else emptyList(),
                path, if (bound) runningImages(services, bodies) else null, unbound, logAbsent = actions == null,
                // over the rows as the scope shows them, undecidable flags included
                unattributedServices = if (actions != null) DeployLog.unattributedServices(actions, servicesIn, if (bound) services else unbound) else emptyList())
        }

        /**
         * (c) from a bound log: every running row with its liveness, and this chat's path (iOS TrustScope.runningSection
         * (iOS v1.3.0)). [servicesIn]: a whole file's service names; [bodies]: the running revisions' files, hash-checked.
         */
        fun runningSection(actions: JsonArray, servicesIn: (DeployLog.Source) -> List<String>?, bodies: Map<DeployLog.Source, String>,
                           model: String?, host: String?): Pair<List<RunningService>, ChatPath.Result?> {
            val walked = DeployLog.runningServices(actions, servicesIn)
            // The proxy that answered this report is alive: its MODEL_NAME is the report's model, matched EXACTLY — a prefix
            // also catches the -abliterated proxy (iOS).
            val alive = if (model == null) emptyList() else walked.filter { s ->
                ChatPath.sourceOf(s)?.let(bodies::get)?.let { ComposeFile.of(it)?.service(s.service)?.environment?.get("MODEL_NAME")?.text == model } == true
            }
            val undecidable = DeployLog.undecidableServices(actions, walked, servicesIn, alive)
            val services = walked.map { it.copy(undecidable = it.service.isNotEmpty() && it.service in undecidable) }
            // Not traced yet (android-only, iOS): iOS publishes the scope before chatPath, so while the bodies are fetched the path is
            // nil and the audit rollup reads a gap. Android derives both in one pass: with running revisions but none of their bodies read yet,
            // say null too, never "a running revision's file is unread" (Ambiguous: the sibling-leak orange). Once any has landed, a missing one is ambiguous.
            // That null is pending only while the fetch is in flight ([pathTrace]'s `walking`): none landed and nothing running is untraceable (audit F2).
            val sources = services.mapNotNull(ChatPath::sourceOf)
            if (sources.isNotEmpty() && sources.none { it in bodies }) return services to null
            return services to host?.let { h -> ChatPath.resolve(h, services) { bodies[it] } }
        }

        /** Every running service's image from its revision's file; null when there are none or any is unread (iOS TrustScope.runningImages (iOS v1.3.0)). */
        fun runningImages(services: List<RunningService>, bodies: Map<DeployLog.Source, String>): List<ImageRef>? {
            if (services.isEmpty()) return null
            return services.map { s -> ChatPath.sourceOf(s)?.let(bodies::get)?.let { ComposeFile.of(it)?.service(s.service)?.let(ChatPath::image) } ?: return null }
        }

        /** [ComposeManagerBinding.check]'s outcome as (a)'s field. */
        fun deployLogBinding(cm: JsonObject?, sentNonceHex: String, nodeQuoteHex: String?, dcapPassed: Boolean?, tcbDiffers: Boolean,
                             hardwareUnchecked: Boolean = false): DeployLogBinding {
            if (tcbDiffers && cm?.get("quote") != null) return DeployLogBinding.Mismatch(DeployLogBinding.Check.TCB_DIFFERS)
            // An Intel outage never reads as a mismatch: the local checks run as if the hardware passed, and still break hard.
            return when (val r = ComposeManagerBinding.check(cm, sentNonceHex, nodeQuoteHex, if (hardwareUnchecked) true else dcapPassed)) {
                is BindingCheck.Verified -> if (hardwareUnchecked) DeployLogBinding.Unchecked else DeployLogBinding.Bound
                is BindingCheck.Inconclusive -> DeployLogBinding.NotBound(when (r.reason) {
                    ComposeManagerBinding.CHECKING -> DeployLogBinding.Reason.CHECKING
                    ComposeManagerBinding.NO_NODE_QUOTE -> DeployLogBinding.Reason.NO_NODE_QUOTE
                    else -> DeployLogBinding.Reason.NO_LOG
                })
                is BindingCheck.Failed -> DeployLogBinding.Mismatch(when (r.reason) {
                    ComposeManagerBinding.ACTIONS_HASH_MISMATCH -> DeployLogBinding.Check.ACTIONS_HASH
                    ComposeManagerBinding.NONCE_MISMATCH -> DeployLogBinding.Check.NONCE
                    ComposeManagerBinding.OTHER_TD -> DeployLogBinding.Check.SAME_TD
                    else -> DeployLogBinding.Check.QUOTE
                })
            }
        }

        /** [Rtmr3Replay.check]'s outcome as (b)'s field. */
        /** [sdk]: near.ai's SDK's check of the same report. Where it verified it, its reading counts and the report's own lists must say the same ([Rtmr3Replay.result]). */
        internal fun bootLogReplay(report: JsonObject, nodeQuoteHex: String?, osImageHash: String?, sdk: ReportCheck?): BootLogReplay {
            val theirs = nodeQuoteHex?.let { runCatching { QuoteParser.parseHex(it).body.rtmr3 }.getOrNull() }?.let { Rtmr3Replay.result(sdk, report, it, osImageHash) }
            return if (theirs != null && (theirs != BootLogReplay.Matches || !Rtmr3Replay.hasLog(report))) theirs else bootLogReplay(report, nodeQuoteHex, osImageHash)
        }

        fun bootLogReplay(report: JsonObject, nodeQuoteHex: String?, osImageHash: String?): BootLogReplay =
            when (val r = Rtmr3Replay.check(report, nodeQuoteHex, osImageHash)) {
                is BindingCheck.Verified -> BootLogReplay.Matches
                is BindingCheck.Inconclusive -> BootLogReplay.Absent
                is BindingCheck.Failed -> BootLogReplay.Mismatch(when {
                    r.reason == Rtmr3Replay.COMPOSE_MISMATCH -> BootLogReplay.What.COMPOSE_HASH
                    r.reason == Rtmr3Replay.OS_MISMATCH -> BootLogReplay.What.OS_IMAGE_HASH
                    r.reason == Rtmr3Replay.OTHER_LIST_MISMATCH -> BootLogReplay.What.OTHER_READING
                    r.reason.startsWith(Rtmr3Replay.DIGEST_MISMATCH_PREFIX) -> BootLogReplay.What.EVENT_DIGEST
                    else -> BootLogReplay.What.RTMR3
                })
            }
    }
}

/**
 * (c) One distinct (commit, file) the running table attributes to a running service (audit's option A, 2026-11-04):
 * the file is fetched from near.ai's compose-files repo at that commit and must hash to the log's file_sha256.
 */
data class ComposeFilePair(val commit: String, val file: String, val fileSHA256: String, val latestUp: String?, val services: List<String>, val check: ComposeFileCheck) {
    val key: Pair<String, String> get() = commit to file
}

sealed interface ComposeFileCheck {
    data object Matches : ComposeFileCheck
    /** Hard: the file at that commit is not what the action log says ran. */
    data class Mismatch(val got: String) : ComposeFileCheck
    /** 404 at the pinned commit: orange, it can't be checked. */
    data object Unpublished : ComposeFileCheck
    /** Network or rate limit: no verdict. */
    data object Inconclusive : ComposeFileCheck
    data object Checking : ComposeFileCheck
    /** Past the cap of [ComposeFiles.CAP] pairs. */
    data object NotFetched : ComposeFileCheck
}

/** What a fetch of one compose file found: its body's digest, a 404, or nothing (network, rate limit). */
sealed interface ComposeFileFetch {
    /** The body's SHA-256, and the service names in it — what a whole-file entry's walk reads (null when not read). */
    data class Digest(val sha256: String, val services: List<String>? = null) : ComposeFileFetch
    data object NotFound : ComposeFileFetch
    data object Failed : ComposeFileFetch
}

/**
 * Fetches left for ONE action log (iOS RunningPairCheck.Budget, 9d21baba, 1.1.1 audit cut review item 3): the whole-file names, the pairs
 * and the chat path's bodies of one log draw on it together, concurrently or not. Each listed enclave's log is its own, so N listed
 * enclaves no longer multiply the keyless fetches from raw.githubusercontent.com. Only a request that would go to the network takes
 * from it: a digest or body already held is free, as iOS's cached outcome and body are. Spent, a file is couldn't-check
 * ([ComposeFileFetch.Failed], never kept on disk), never a pass.
 */
class FetchBudget(fetches: Int = ComposeFiles.FETCH_BUDGET) {
    private var left = fetches
    /** One fetch, or false once spent. */
    @Synchronized fun take(): Boolean { if (left <= 0) return false; left -= 1; return true }
    @Synchronized fun spent(): Boolean = left <= 0
}

object ComposeFiles {
    /**
     * GitHub fetches one action log may make: about twice the 99 compose files the largest live log named (2026-11-20 capture,
     * nearai_live_actionlogs_20261120.json; cold runs measured 99/8/21 served, at most 120 under 429). Over it a file is
     * couldn't-check, never a pass (iOS RunningPairCheck.fetchBudget, 9d21baba).
     */
    const val FETCH_BUDGET = 200
    /** At most this many pairs per report are fetched; the rest read "not fetched". */
    const val CAP = 10

    fun url(commit: String, file: String) = "https://raw.githubusercontent.com/$MODEL_COMPOSE_REPO/$commit/$file"

    /*
     * 1.1.1 audit B15 (iOS ActionLogReading.rawGitHubURL (iOS v1.3.0)): an action log's `commit` and `file` were spliced
     * into a GitHub URL as they came. Every URL built from them now takes only a commit of exactly 40 lowercase hex and
     * a file that is a relative path of [A-Za-z0-9._-+@~/] with no empty, `.` or `..` segment — so no leading `/`, no
     * scheme, query, fragment, `%` escape or backslash. Anything else is never put in a URL: a fetch ends as a failed
     * one does (Inconclusive — no verdict), a link is not shown. Every value in the vendored logs passes.
     */
    fun isCommit(s: String): Boolean = s.length == 40 && s.all { it in '0'..'9' || it in 'a'..'f' }
    private const val PATH_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-+@~/"
    fun isPath(s: String): Boolean = s.isNotEmpty() && s.all { it in PATH_CHARS } && s.split('/').none { it.isEmpty() || it == "." || it == ".." }
    fun fetchable(commit: String, file: String): Boolean = isCommit(commit) && isPath(file)
    /*
     * 1.1.1 audit B15 follow-up (iOS ActionLogReading.isPlainTag / ProvenanceService.composeReleaseURL (iOS v1.3.0)): the
     * log's `tag` was spliced into the release link as it came. A plain tag name such as v0.0.296 — non-empty,
     * [A-Za-z0-9._-] only, not "." or ".." — becomes a link; anything else (a '/', a scheme, query, fragment, escape,
     * whitespace) is shown in the step's text but never put in a URL. The one ref in the vendored logs with a '/' is a
     * branch name, which has no release page.
     */
    private const val TAG_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-"
    fun isPlainTag(s: String): Boolean = s.isNotEmpty() && s != "." && s != ".." && s.all { it in TAG_CHARS }
    /** The tag's release page on github.com under [isPlainTag]; null is no link. */
    fun releaseUrl(tag: String): String? =
        if (isPlainTag(tag)) "https://github.com/$MODEL_COMPOSE_REPO/releases/tag/$tag" else null
    /** The file's page on github.com, for display, under the same rule; null is no link. */
    fun blobUrl(commit: String, file: String): String? =
        if (fetchable(commit, file)) "https://github.com/$MODEL_COMPOSE_REPO/blob/$commit/$file" else null

    /** The distinct (commit, file) pairs, newest attributing compose_up first, the first [CAP] to fetch. */
    fun toFetch(services: List<RunningService>): List<Pair<String, String>> = pairs(services, emptyMap()).take(CAP).map { it.key }

    /**
     * Pairs in fetch order with their checks from [fetched]. Rows that name no commit, file or hash have nothing to fetch.
     * Rows of one pair naming different hashes can't both be right: the pair's hash is the newest row's, and an honest log
     * never splits.
     */
    fun pairs(services: List<RunningService>, fetched: Map<Pair<String, String>, ComposeFileFetch>): List<ComposeFilePair> {
        val groups = LinkedHashMap<Pair<String, String>, MutableList<RunningService>>()
        for (s in services) {
            val commit = s.commit ?: continue; val file = s.file ?: continue
            if (s.fileSHA256 == null) continue
            groups.getOrPut(commit to file) { ArrayList() } += s
        }
        // newest attributing up first; on a tie, by file (iOS pairsToCheck)
        return groups.entries.sortedWith(compareByDescending<Map.Entry<Pair<String, String>, MutableList<RunningService>>> { e -> e.value.mapNotNull { it.since }.maxOrNull().orEmpty() }
            .thenBy { it.key.second })
            .mapIndexed { i, (key, rows) ->
                val newest = rows.maxBy { it.since.orEmpty() }
                val sha = newest.fileSHA256!!.lowercase()
                val check = if (i >= CAP) ComposeFileCheck.NotFetched else when (val f = fetched[key]) {
                    null -> ComposeFileCheck.Checking
                    is ComposeFileFetch.Digest -> if (f.sha256.lowercase() == sha && rows.all { it.fileSHA256?.lowercase() == sha }) ComposeFileCheck.Matches else ComposeFileCheck.Mismatch(f.sha256)
                    ComposeFileFetch.NotFound -> ComposeFileCheck.Unpublished
                    ComposeFileFetch.Failed -> ComposeFileCheck.Inconclusive
                }
                ComposeFilePair(key.first, key.second, sha, newest.since, rows.map { it.service }, check)
            }
    }
}
