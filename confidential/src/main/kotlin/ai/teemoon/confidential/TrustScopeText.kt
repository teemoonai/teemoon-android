// backlog #108 round 4 (kit sendgate 0.9.11; iOS drafts in conformance/vendor/strings.json at the iOS repo, an earlier commit): the recipe row by the one framing value, the known-mismatch row, the too-large line.
// backlog #108 round 3 (1.2.2, kit sendgate 0.9.10): follows teemoon/Confidential/TrustScopeText.swift at the iOS repo, an earlier commit AS handoff/108/108-android.md AND conformance/strings.json
//        THERE GIVE IT; the Swift was not read here. runningMismatchUnsignedBanner ends "sending is blocked."; runningMismatchCheckingBanner; fileMismatchUnconfirmed; the checking ask. Wording approved by the maintainer, 2026-12-17.
// backlog #108 (1.2.2): follows teemoon/Confidential/TrustScopeText.swift at the iOS repo, an earlier commit AS handoff/108-android.md DESCRIBES IT; the Swift was not read here.
//        runningMismatchUnsignedBanner's new text is UnboundRunning.REASON; the unconfirmed ask's title and body. Wording approved by the maintainer, 2026-12-17. No port sha is claimed: ports.json carries this as a note until the Swift at 901bed6 is read and the pair is bumped.
// ports: teemoon/Confidential/TrustScopeText.swift (iOS v1.3.0; 1.1.2 final wording: bootRecordMissingBanner — a missing boot record is not a mismatch)
// ports: teemoon/Confidential/TrustScopeText.swift (iOS v1.3.0; 1.1.2: bootLogLine(.absent) reads broken, wording unchanged: it blocks the send)
// ports: teemoon/Confidential/TrustScopeText.swift (iOS v1.3.0; the approved lines and which result gets which), with
//        TrustScope.managerRow (iOS v1.3.0); runningRows draws activeRunning as RecipeCardView.swift (iOS v1.3.0)
package ai.teemoon.confidential

/**
 * Trust scope's words, as approved on the review page (near-trust-scope, the maintainer 2026-11-06), and which line each result
 * gets — pure, so the choice is tested and both platforms map the same results the same way. Change the words only
 * through the review page.
 */
object TrustScopeText {
    /**
     * near.ai rejected the key the attestation and the enclave list were asked with (1.1.2, the maintainer 2026-11-26; iOS does the
     * same fix in parallel). The session's typed reason is [AttestationFetchFailure.KEY_REJECTED]; these are its words, in one place
     * so the final text swaps in one edit. None is approved yet.
     */
    object KeyRejected {
        /** The trust sheet's reason line ([ConfidentialSession.e2eeDegradedReason]). */
        // approved: the maintainer 2026-11-26, typed in android ("Go"); same text as iOS
        const val REASON = "near.ai rejected this key, so teemoon couldn't check its enclaves."
        /** The send's question: fix key or don't send, no retry. */
        // approved: the maintainer 2026-11-26, typed in android ("Go"); same text as iOS
        const val ASK_TITLE = "near.ai rejected this key"
        // approved: the maintainer, 2026-12-26
        const val ASK_MESSAGE = "near.ai rejected your saved API key. teemoon couldn't check near.ai's secure enclaves, so nothing was sent. update the key to check again."
        /** The action that opens the setup's key form. */
        // approved: the maintainer 2026-11-26, typed in android ("Go"); same text as iOS
        const val FIX_KEY = "fix key"
    }

    /**
     * Backlog #108 (1.2.2; the iOS repo, an earlier commit, kit sendgate 0.9.9 `unboundRunningRule`): a running file doesn't hash to what an action log
     * says ran, and no hardware confirms that log (no compose-manager quote, or Intel couldn't be asked about it). The send is blocked, and the
     * words say the evidence is unconfirmed, never that verification failed or that anything was tampered with.
     *
     * Approved by the maintainer, 2026-12-17: iOS's text, the same on both platforms (iOS conformance/strings.json at aee1923). The kit's
     * `unboundReasonLines` pins [REASON] and [CHECKING_REASON] on both sides.
     *
     * Round 3 (kit sendgate 0.9.10 unboundCasesRule): ONE value decides which of these every surface shows, [ConfidentialSession.blockFraming]
     * (iOS ConfidentialSession.blockFraming): the ask, the title chip, the hero, the refusal after prepare and the trust sheet's row.
     */
    object UnboundRunning {
        /** The reason line of an unconfirmed block ([ConfidentialSession.e2eeDegradedReason]); iOS TrustScopeText.runningMismatchUnsignedBanner. */
        // approved: the maintainer, 2026-12-26
        const val REASON = "a running file doesn't match near.ai's log, and hardware didn't confirm that log. sending is blocked."
        /** The reason line while the read scope is still in flight: no claim about the log's binding either way. iOS runningMismatchCheckingBanner. */
        // approved: the maintainer, 2026-12-17; iOS's draft at aee1923, kit sendgate 0.9.10 unboundReasonLines.checking
        const val CHECKING_REASON = "a running file doesn't match near.ai's action log, and teemoon is still checking whether hardware confirms that log. sending is blocked."
        /** The send's question and the title chip (kit `ask: unconfirmed`): retry check or don't send. iOS E2EESendChoice.unconfirmedTitle. */
        // approved: the maintainer, 2026-12-26
        const val ASK_TITLE = "can't confirm running code"
        /** The title while the read scope is in flight (kit `ask: checking`): iOS's existing E2EESendChoice.stillCheckingTitle, reused. */
        const val CHECKING_TITLE = "still checking near.ai's hardware"
        // approved: the maintainer, 2026-12-17; iOS's drafts at aee1923 (E2EESendChoice.unconfirmedMessage, checkingMessage): the reason line, then what to do
        const val ASK_MESSAGE = "$REASON retry to check again."
        const val CHECKING_MESSAGE = "$CHECKING_REASON try again in a moment."
        /** The hero's last sentence after the reason line (iOS TrustVerdict.heroSubtitle). */
        // approved: the maintainer, 2026-12-17; iOS's drafts at aee1923
        const val HERO_TAIL = "retry to check again."
        const val CHECKING_HERO_TAIL = "try again in a moment."
        /** The refusal when the block lands while a message is being prepared (iOS ChatViewModel.postPrepareRefusal). */
        // approved: the maintainer, 2026-12-17; iOS's draft at aee1923
        const val POST_PREPARE_REFUSAL = "teemoon couldn't confirm what's running while preparing this message, so nothing was sent. re-verify from the lock icon."
        /** The trust sheet's row for the file that doesn't match (iOS TrustScopeText.fileMismatchUnconfirmed). */
        // approved: the maintainer, 2026-12-17; iOS's draft at aee1923
        const val FILE_MISMATCH_UNCONFIRMED = "✗ does not match the action log, and that log isn't confirmed by hardware"
        /**
         * The same row while the read scope is in flight (round 4, kit sendgate 0.9.11: "no surface's checking text says 'isn't confirmed by
         * hardware'"; Android audit round 3, L1; iOS TrustScopeText.fileMismatchChecking): the mismatch, and no claim about the log.
         */
        // approved: the maintainer, 2026-12-17; iOS's draft at d484bce2 (conformance/strings.json trust.trust_scope_text.file_mismatch_checking)
        const val FILE_MISMATCH_CHECKING = "✗ does not match the action log"
        /** A recipe mismatch known from before, its own row (kit sendgate 0.9.11; iOS TrustScopeText.recipeKnownMismatch). */
        // approved: the maintainer, 2026-12-17; iOS's draft at d484bce2 (trust.trust_scope_text.recipe_known_mismatch)
        const val RECIPE_KNOWN_MISMATCH = "✗ did not match the action log when last read — not re-read yet, sending stays blocked"
        /** The recipe file is over 512 KB and was not read (kit sendgate 0.9.11 unboundReasonLines.recipeTooLarge; Android audit round 3, L6; iOS TrustScopeText.recipeTooLarge). */
        // approved: the maintainer, 2026-12-17; iOS's draft at d484bce2 (trust.trust_scope_text.recipe_too_large)
        const val RECIPE_TOO_LARGE = "recipe file too large to check on this device"
        /**
         * The one line of a block on a model near.ai has demoted while a mismatch already found stands (kit sendgate 0.9.13
         * unboundReasonLines.cannotRecheck; [cannotRecheckAsks]): what was found, why it can't be checked again, and the way out.
         */
        // approved: the maintainer, 2026-12-26
        const val CANNOT_RECHECK_REASON = "a running file didn't match near.ai's log. near.ai no longer serves this model where teemoon can recheck it. sending is blocked. switch models to keep chatting."
        /** The ask's title and the title chip for [BlockFraming.CANNOT_RECHECK] (iOS E2EESendChoice.cannotRecheckTitle). */
        // approved: the maintainer, 2026-12-26
        const val CANNOT_RECHECK_TITLE = "can't check this model again"
        /** The refusal after prepare while the read scope is in flight (iOS ChatViewModel.postPrepareRefusal, the existing still-running line). */
        const val CHECKING_POST_PREPARE_REFUSAL = "verification is still running, so nothing was sent. try again in a moment."

        /**
         * The trust sheet's row for a recipe (or running file) that doesn't match, worded by the ONE value ([ConfidentialSession.blockFraming];
         * kit sendgate 0.9.11: "The trust sheet's recipe row is worded by the same framing"). Round 3 chose it by the log's binding, so while
         * the scope was in flight it said the log "isn't confirmed by hardware" beside a chip, hero and ask that said "still checking".
         * null (no hard block is worded, e.g. a row drawn for a listed enclave) reads as the failed row.
         */
        fun fileMismatch(framing: BlockFraming?): String = when (framing) {
            BlockFraming.UNCONFIRMED -> FILE_MISMATCH_UNCONFIRMED
            // no claim about the log either way (iOS TrustScopeText.recipeMismatch: .checking, .cannotRecheck)
            BlockFraming.CHECKING, BlockFraming.CANNOT_RECHECK -> FILE_MISMATCH_CHECKING
            BlockFraming.FAILED, BlockFraming.COULDNT_CHECK, null -> TrustScopeText.FILE_MISMATCH
        }
    }

        // (a)
    const val ACTION_LOG_BOUND = "action log tied to hardware ✓"
    /** A3 (the maintainer 2026-11-08; iOS): "signed" or "attested" action log only once (a) binds it. */
    fun measuredBindingNote(b: DeployLogBinding?): String =
        if (b == DeployLogBinding.Bound) MeasuredConfig.BINDING_NOTE
        else "parsed live from the inner compose — pinned by the action log and hash-checked on this device. the CPU's boot measurement alone does not cover this file."
    fun recipeDeclaresCaption(b: DeployLogBinding?): String =
        if (b == DeployLogBinding.Bound) "the images the signed action log’s recipe declares." else "the images the action log’s recipe declares."
    // Approved 2026-12-26 (the maintainer, "Use this text").
    const val RECIPE_NAMES = "the images named in the running recipe: engine, proxy and telemetry sidecars."
    /** After either caption, and only once the file was read and matched: before that, and after a mismatch, nothing says it was checked. */
    fun recipeChecked(device: String): String = " teemoon checked the recipe file against its `file_sha256` on $device."
    /** One line for every binding: even a bound log can pin no recipe. */
    const val NO_ACTION_LOG_DETAIL = "the action log pins no engine + proxy recipe for this enclave, so it can’t be hash-checked on this device — it isn’t pinned by anything you can verify here."
    const val ACTION_LOG_BOUND_DETAIL = "the compose manager's own quote signs this log, inside the model's enclave."
    const val ACTION_LOG_NOT_BOUND = "near.ai gave no signed record of what runs on this enclave, so the list below is what near.ai reports, not proven."  // Approved by the maintainer 2026-11-26 ("All ok", android session)
    /** DRAFT (security review of #137, 2026-12-19): the compose manager's quote couldn't be checked on this phone. It blocks the send. */
    const val ACTION_LOG_COULDNT_CHECK = "action log not checked: the compose manager's quote couldn't be checked on this phone."
    const val ACTION_LOG_NOT_BOUND_SHORT = "action log not bound"
    const val ACTION_LOG_MISMATCH = "action log doesn't match its quote. do not trust."
    fun actionLogMismatchDetail(check: DeployLogBinding.Check): String = when (check) {
        DeployLogBinding.Check.QUOTE -> "the quote didn't verify."
        DeployLogBinding.Check.ACTIONS_HASH -> "the log was changed after it was signed."
        DeployLogBinding.Check.NONCE -> "the quote answers a different request."
        DeployLogBinding.Check.SAME_TD -> "the quote comes from a different enclave."
        DeployLogBinding.Check.TCB_DIFFERS -> "the two quotes disagree about the hardware's patch level."
    }

    // (b)
    /** Approved: the maintainer 2026-12-26. Which report it is about, beside an error about near.ai's list entry or under a quote that doesn't stand. */
    const val BOOT_LOG_NODES_OWN = "in the machine's own report, the boot log matches its quote."
    const val BOOT_LOG_MEASURED = "boot log matches quote ✓"
    const val BOOT_LOG_MEASURED_DETAIL = "rtmr3 replay matches the reported compose file and guest OS."
    const val BOOT_LOG_ABSENT = "boot event log missing: the compose file matches its hash, but that hash isn't tied to the quote."
    const val BOOT_LOG_MISMATCH = "boot event log doesn't match the quote. do not trust."
    /** The read enclave sent no boot record (iOS bootRecordMissingBanner, bc242b9a). A missing boot record is not a mismatch: never show
     *  [NearTrustScope.BOOT_LOG_BROKEN] for it. It still blocks the send (the SDK's rule, 1.1.2), so the line says nothing is sent. */
    const val BOOT_RECORD_MISSING_BANNER = "near.ai didn't send this enclave's boot record, so teemoon can't check how it started. nothing is sent."  // Approved by the maintainer 2026-11-26 ("Text ok", android session)
    const val OS_IMAGE_IN_QUOTE_SUFFIX = " · reported in the quote"

    // (2)
    const val RUNNING_PER_ACTION_LOG_SUFFIX = " · running per the action log"
    fun composeManagerDiffers(declared: String, running: String) = "declared sha256:${declared.take(8)} · running sha256:${running.take(8)}"
    const val COMPOSE_MANAGER_DIFFERS_DETAIL = "the action log names the running compose manager. the measured launcher only requires near.ai's signature on it, so this image isn't measured."
    const val COMPOSE_MANAGER_NO_START = "no start recorded in the action log: showing the declared image."
    /** running-manager-unreviewed (the maintainer approved, 2026-11-06): the running manager has no review of its own. */
    const val RUNNING_MANAGER_UNREVIEWED = "running manager unaudited: teemoon has no fable miniaudit of this build yet."

    // (c)
    const val RUNNING_HEADER = "running now, per the action log"
    fun runningRow(service: String, file: String, commit: String) = "$service · $file @ ${commit.take(7)}"
    fun runningCaption(tag: String, since: String) = "$tag · since $since"
    const val RUNNING_FOOTER = "what the action log names as up, not a container list. a full restart may have removed services the log can't show."
    const val NOT_FETCHED = "not fetched"
    /** trust-running-undecidable (the maintainer 2026-11-06): the log can't say whether this row is still up. */
    const val UNDECIDABLE = "the action log can't tell whether this is still running"
    const val UNDECIDABLE_DETAIL = "a later full redeploy of another model may have removed it"
    const val NOT_PUBLISHED_AT_COMMIT = "not published at this commit: near.ai's compose-files repo has no such file, so it can't be checked."
    // Reused as-is from the recipe card.
    const val FILE_VERIFIED = "verified on this device ✓"
    const val FILE_MISMATCH = "✗ does not match the action log — recipe unverified, do not trust"
    const val FILE_UNREACHABLE = "source unreachable — could not verify (transient)"

    // (d)
    fun launcherViaIndex(index: String) = "attested via its linux/amd64 index ${index.take(8)}"
    const val LAUNCHER_CHECKING = "finding the launcher's published index…"
    const val LAUNCHER_NOT_FOUND = "not in any index near.ai published"

    // Which line each result gets.

    fun actionLogLine(b: DeployLogBinding?, proof: CardProof = CardProof()): TrustScopeLine? = when (b) {
        null -> null
        DeployLogBinding.Bound -> TrustScopeLine(ACTION_LOG_BOUND, ACTION_LOG_BOUND_DETAIL, TrustScopeLine.Tone.PROVEN).onlyWhere(proof.actionLog)
        is DeployLogBinding.NotBound -> TrustScopeLine(ACTION_LOG_NOT_BOUND, null, TrustScopeLine.Tone.CAUTION)
        DeployLogBinding.Unchecked -> TrustScopeLine(NearTrustScope.ACTION_LOG_NOT_CHECKED, null, TrustScopeLine.Tone.CAUTION)
        // DRAFT (security review of #137, 2026-12-19): the manager quote couldn't be checked on this phone; it blocks, and says nothing against the log
        is DeployLogBinding.CouldntCheck -> TrustScopeLine(ACTION_LOG_COULDNT_CHECK, NearTrustScope.couldntCheckFailure(b.kind).line, TrustScopeLine.Tone.CAUTION)
        is DeployLogBinding.Mismatch -> TrustScopeLine(ACTION_LOG_MISMATCH, actionLogMismatchDetail(b.check), TrustScopeLine.Tone.BROKEN)
    }

    fun bootLogLine(b: BootLogReplay?, proof: CardProof = CardProof()): TrustScopeLine? = when (b) {
        null -> null
        BootLogReplay.Matches -> if (proof.bootLog) TrustScopeLine(BOOT_LOG_MEASURED, BOOT_LOG_MEASURED_DETAIL, TrustScopeLine.Tone.PROVEN)
            else TrustScopeLine(BOOT_LOG_NODES_OWN, BOOT_LOG_MEASURED_DETAIL, TrustScopeLine.Tone.QUIET)
        BootLogReplay.Absent -> TrustScopeLine(BOOT_LOG_ABSENT, null, TrustScopeLine.Tone.BROKEN)   // it blocks the send (NearTrustScope.severity, 1.1.2)
        is BootLogReplay.Mismatch -> TrustScopeLine(BOOT_LOG_MISMATCH, null, TrustScopeLine.Tone.BROKEN)
    }

    /** Appended to the guest OS's os_image value when the boot log replays to the quote: what the guest reported, not a build teemoon checked. */
    fun osImageSuffix(b: BootLogReplay?) = if (b == BootLogReplay.Matches) OS_IMAGE_IN_QUOTE_SUFFIX else ""

    /** The compose manager's row: what the action log says is running. Nothing from an unbound log. */
    fun composeManagerLine(seat: ComposeManagerSeat?, proof: CardProof = CardProof()): TrustScopeLine? {
        if (seat == null || seat.source == ComposeManagerSeat.Source.DECLARED_ONLY) return null
        val running = seat.running ?: return TrustScopeLine(COMPOSE_MANAGER_NO_START, null, TrustScopeLine.Tone.CAUTION)
        // never green when they differ: the running manager isn't measured
        if (running != seat.declared) return TrustScopeLine(composeManagerDiffers(seat.declared, running), COMPOSE_MANAGER_DIFFERS_DETAIL, TrustScopeLine.Tone.CAUTION)
        return TrustScopeLine(RUNNING_PER_ACTION_LOG_SUFFIX.drop(3), null, TrustScopeLine.Tone.PROVEN).onlyWhere(proof.actionLog)
    }

    /**
     * One (c) row: a service, its file at its commit, and its file's check. [state] is null while the file is being
     * fetched; [liveness] is set when the log can't decide whether the row is still running.
     */
    data class RunningRowText(val title: String, val caption: String?, val state: TrustScopeLine?, val liveness: TrustScopeLine? = null)

    fun runningRow(s: RunningService, check: ComposeFileCheck, proof: CardProof = CardProof()): RunningRowText {
        val caption = s.tag?.let { runningCaption(it, (s.since ?: "").take(10)) }
        val state = when (check) {
            ComposeFileCheck.Matches -> TrustScopeLine(FILE_VERIFIED, null, TrustScopeLine.Tone.PROVEN).onlyWhere(proof.actionLog)
            is ComposeFileCheck.Mismatch -> TrustScopeLine(FILE_MISMATCH, null, TrustScopeLine.Tone.BROKEN)
            ComposeFileCheck.Unpublished -> TrustScopeLine(NOT_PUBLISHED_AT_COMMIT, null, TrustScopeLine.Tone.CAUTION)
            ComposeFileCheck.Inconclusive -> TrustScopeLine(FILE_UNREACHABLE, null, TrustScopeLine.Tone.CAUTION)
            ComposeFileCheck.NotFetched -> TrustScopeLine(NOT_FETCHED, null, TrustScopeLine.Tone.QUIET)
            ComposeFileCheck.Checking -> null   // android-only: no approved words for "being fetched"; nothing is claimed
        }
        val liveness = if (s.undecidable) TrustScopeLine(UNDECIDABLE, UNDECIDABLE_DETAIL, TrustScopeLine.Tone.CAUTION) else null
        return RunningRowText(runningRow(s.service.ifEmpty { "(whole file)" }, s.file.orEmpty(), s.commit.orEmpty()), caption, state, liveness)
    }

    /**
     * (c)'s rows in the walk's order, each with its pair's check: the sheet's ACTIVE rows (the maintainer 2026-11-08, iOS
     * 71f83846), what the log vouches for plus this chat's path. The checks themselves read every row.
     */
    fun runningRows(scope: NearTrustScope, proof: CardProof = CardProof()): List<RunningRowText> {
        val checks = scope.composeFiles.associate { it.key to it.check }
        return scope.activeRunning.mapNotNull { s ->
            val key = (s.commit ?: return@mapNotNull null) to (s.file ?: return@mapNotNull null)
            runningRow(s, checks[key] ?: ComposeFileCheck.Checking, proof)
        }
    }

    /**
     * The compose manager's row when another one runs: the declared image stays shown but unlinked — its provenance,
     * project and audit are about an image that isn't running (audit 2026-11-06; iOS TrustScope.managerRow (iOS v1.3.0))
     * — and it wears the RUNNING digest's own review when the audits have one ([pageFor], by bare digest; iOS),
     * over the running digest's pill (iOS).
     */
    /** Another manager runs and the audits have no page for its digest: the declared one's review is never borrowed. */
    fun runningManagerUnreviewed(seat: ComposeManagerSeat?, pageFor: (String) -> String?): Boolean {
        val running = seat?.running ?: return false
        return seat.source == ComposeManagerSeat.Source.DEPLOY_LOG && running != seat.declared && pageFor(running) == null
    }

    /** The orange line under that manager's row (running-manager-unreviewed). Never read by the send gate. */
    fun unreviewedManagerLine(seat: ComposeManagerSeat?, pageFor: (String) -> String?): TrustScopeLine? =
        if (runningManagerUnreviewed(seat, pageFor)) TrustScopeLine(RUNNING_MANAGER_UNREVIEWED, null, TrustScopeLine.Tone.CAUTION) else null

    fun managerRow(image: ImageEntry, seat: ComposeManagerSeat?, pageFor: (String) -> String? = { null }): ImageEntry {
        val running = seat?.running ?: return image
        if (seat.source != ComposeManagerSeat.Source.DEPLOY_LOG || running == seat.declared) return image
        return image.copy().apply {
            links = emptyList(); auditURL = pageFor(running); projectPointer = null
            // the pill shows the image the review is about; the declared one is named in the scope line only (iOS)
            digest = "sha256:${running.take(12)}…"; digestFull = "sha256:$running"
        }
    }
}

/** One trust-scope line as the screen draws it: words, an optional detail, and how sure it is. */
data class TrustScopeLine(val text: String, val detail: String?, val tone: Tone) {
    enum class Tone { PROVEN, CAUTION, BROKEN, QUIET }

    /** A proven line whose quote doesn't stand: the same words, quiet and with no tick. Every other line is as it was. */
    fun onlyWhere(proven: Boolean): TrustScopeLine = if (proven || tone != Tone.PROVEN) this else copy(text = text.removeSuffix(" ✓"), tone = Tone.QUIET)
}
