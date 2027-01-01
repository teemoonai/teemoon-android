// 1.2.2 (kit sendgate 0.9.10): follows teemoon/Confidential/TrustVerdict.swift at the iOS repo, an earlier commit AS ITS ANDROID HANDOFF NOTE DESCRIBES IT; the Swift was not
//        read here. BlockFraming, Input.blockFraming: the title chip's caption and the hero's last sentence follow the block's one wording. No port sha is claimed (ports.json note).
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; 1.1.2: Input.sealedE2EEVersion, the sealed step's version phrase)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; release/1.1.2 99a4ed54: drawn, "end-to-end" with U+2011 hyphens where the caption is drawn)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; 1.1.2: the headline speaks for hardware and key only; reviewWarns; unpublishedButSealed is gone)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; the reviewed hero is 'encrypted to <model>'s enclave key · <quant>')
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; design review: sealedStatus, the sealed row's mark follows the listed enclaves)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; card trust-copy-sweep-111 v4: heroTitle, heroSubtitle and the sealed row name the enclave key, no 'only it can read')
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; everything but TrustSendPolicy, which is its own file)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; heroTitle / heroSubtitle: a reviewed leak outranks a provenance gap)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; chipMode: a mismatch stays on the chip through a provenance sweep)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; Input.listedEnclaves); before that (key-custody copy: KeyCustodyCopy.kt makes the sealed / signed sentences)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; trust-leaks-wording: AuditedSealText, heroTitle, heroSubtitle, auditClaim)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; AmbiguousPathCopy.finding is final and ends; kit exposurescope 0.3.1)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; AuditedSealText.sealedOnTheWayIn, AmbiguousPathCopy, heroSubtitle's ambiguous branch)
package ai.teemoon.confidential

/**
 * Worst-verdict rollup for the model node (trust-audit-claim; iOS's rules). Any `leaks` wins.
 * Green only when every relevant page is covered, its class is known, and it is private or a qualified pass; a
 * compromisable page gives the caveat; a missing or unknown class (null) is a gap, never dropped.
 */
enum class EverydayAuditState { LEAKS, REVIEWED, REVIEWED_WITH_CAVEAT, INCOMPLETE }

/** trust-leaks-wording: "only you … can read" is claimed only over a reviewed build. */
object AuditedSealText {
    const val NOT_REVIEWED = "sealed to the model's hardware on the way in. not everything that handles it inside has been audited — see below."
    /**
     * A COMPROMISABLE review (EverydayAuditState.REVIEWED_WITH_CAVEAT; iOS reviewedWithCaveat): the review found code that could
     * expose the message, so the warning names that finding instead of "not everything … reviewed", on the chat hero and the
     * attestation summary header alike. NOT_REVIEWED stays for unreviewed images, incomplete reviews and LEAKS with no exposure.
     */
    const val REVIEWED_WITH_CAVEAT = "sealed to the model's hardware on the way in. teemoon's AI-assisted fable miniaudit found code inside that could expose it — see below."  // approved wording
    const val LEAKS_LEAD = "sealed to the model's hardware on the way in. teemoon's AI-assisted fable miniaudit of this exact build found:"
    const val SEALED_ON_THE_WAY_IN = "sealed to the model's hardware on the way in."
}

/**
 * The audit row and hero on a path that isn't resolved, or that this record can't be traced from (PathTrace.Untraceable), in place of a
 * path-scoped finding's sentence (option b). Final wording: change it only here, with a new approval; kit
 * exposurescope pins it (ambiguousCopy, 0.3.1).
 */
object AmbiguousPathCopy {
    const val FINDING = "couldn't trace which services handle this chat on this node; a finding elsewhere on it may apply"
}

/** running-manager-unreviewed: an unreviewed running manager means not everything is reviewed; a leak stays a leak. */
fun withRunningManager(state: EverydayAuditState?, managerUnreviewed: Boolean): EverydayAuditState? =
    if (managerUnreviewed && (state == EverydayAuditState.REVIEWED || state == EverydayAuditState.REVIEWED_WITH_CAVEAT)) EverydayAuditState.INCOMPLETE else state

fun everydayAuditState(classes: List<AuditVerdictClass?>, allTouchersCovered: Boolean): EverydayAuditState {
    if (AuditVerdictClass.LEAKS in classes) return EverydayAuditState.LEAKS
    if (!allTouchersCovered || classes.isEmpty() || classes.any { it == null || it == AuditVerdictClass.INCONCLUSIVE }) return EverydayAuditState.INCOMPLETE
    return if (AuditVerdictClass.COMPROMISABLE in classes) EverydayAuditState.REVIEWED_WITH_CAVEAT else EverydayAuditState.REVIEWED
}

/**
 * The neutral pointer: where the running-code comparison and teemoon's reviews went, and that they
 * don't change who holds the key. Approved wording.
 */
object EverydayPointerCopy {
    const val TITLE = "code inside the enclave"
    const val DETAIL = "see the code and teemoon's fable miniaudits in expert view. they don't change who holds the key."
}

/** One everyday chain claim. The view maps this onto its chain node. */
data class TrustClaim(
    val id: String,
    val status: Status,
    val title: String,
    val detail: String,
    val jumpTitle: String? = null,
    val jumpTarget: String? = null,
    val jumpAtEveryday: Boolean = false,
    /** A second short part of the same step. */
    val part: TrustPart? = null,
) {
    /** [NOT_CHECKED]: grey, no claim. The signed step while a reply of the open chat has no verified signature, or there is none yet. */
    enum class Status { ORIGIN, OK, ALERT, INFO, FAIL, PENDING, NOT_CHECKED }
}

/**
 * The wording of a hard block, ONE value for every surface: the ask, the title chip, the hero, the refusal after prepare and the trust
 * sheet's row (kit sendgate 0.9.10 unboundCasesRule `ask`; iOS ConfidentialSession.blockFraming). The send is blocked
 * the same way under all three; only the words differ.
 *
 * FAILED: "verification failed", with the tamper sentence. Any hardware-established or failed evidence gives it, and it outranks the others.
 * UNCONFIRMED: the block's only evidence is a running file (or the model recipe) that doesn't hash to what an action log says ran, and no
 * hardware confirms that log. Never "verification failed", never tampering.
 * CHECKING: the same evidence while the read scope's verdict is still in flight: the still-checking title, and no claim about the log's
 * binding either way. Once the scope lands the block is UNCONFIRMED or FAILED for good.
 */
enum class BlockFraming {
    FAILED, UNCONFIRMED, CHECKING,
    /**
     * A known mismatch on a model near.ai no longer serves attested (iOS BlockFraming.cannotRecheck, kit sendgate
     * 0.9.13 `ask: cannotRecheck`): no comparison can run, so no retry is offered and the line names the way out, another model.
     */
    CANNOT_RECHECK,
    /**
     * Nothing was found against the enclaves: a check couldn't be done (a service didn't answer or was busy, or the verifier couldn't run
     * here) and nothing may be sealed without it. Blocked as the others are, with no "send anyway"; never "verification failed", and drawn in
     * the couldn't-check colour. Any evidence beside it makes the block FAILED or UNCONFIRMED. iOS port pending (1.2.2).
     */
    COULDNT_CHECK,
}

/**
 * Title-block / chip display mode. Richer than [AttestationState] so a red
 * integrity break never collapses into the same orange as a benign degrade.
 */
enum class TrustChipMode {
    VERIFIED, VERIFYING, SOFT_DEGRADE, HARD_BLOCK, MISMATCH,
    ON_DEVICE, SELF_HOSTED, NONE,
}

/**
 * The everyday security sentences — hero, title-block caption, send policy,
 * and the five-node chain — as a plain value. The trust ladder, the E2EE title
 * block and the chat view model read this. They do not author the claims.
 *
 * Inputs are plain values (never ConfidentialSession) so the quotes a
 * reviewer will copy can be unit-tested.
 */
data class TrustVerdict(
    val sendPolicy: TrustSendPolicy,
    val heroTitle: String,
    val heroSubtitle: String,
    val chipMode: TrustChipMode,
    val chipCaption: String,
    val everydayClaims: List<TrustClaim>,
    /**
     * 1.1.2 everyday rung (1B; android leads, iOS ports from this commit): the chain the everyday
     * screen draws. The running-code comparison ("the enclave reports the published …", and a review that doesn't warn) is information
     * and lives in the expert view; a FAILED code check stays, because a red step is never information (fail loud).
     */
    val everydayLadder: List<TrustClaim> = everydayClaims,
    /**
     * The one slot under the chain, set apart by a hairline (1B): a LEAKS or COMPROMISABLE review on the chat path, else the
     * neutral pointer to the expert view. A provider incident is NOT here: it is the card above the proof (3A), shown once
     * (audit 2026-11-26); with both, the card is the incident and the slot the review. null when there is nothing to attest.
     */
    val everydayFoot: TrustClaim? = null,
    /** The header's cause while a send is held ([heldCause]): the expert key step says it too when only another check holds the send. */
    val heldCause: String? = null,
) {
    data class Input(
        val attestationState: AttestationState,
        val requiresConfirmation: Boolean = false,
        val degradeIsHardFailure: Boolean = false,
        val mismatchedResponseCount: Int = 0,
        val modelName: String = "",
        val encryption: NearEncryption? = null,
        val quant: String? = null,
        val providerDisplayName: String = "",
        val isLocal: Boolean = false,
        val isSelfHosted: Boolean = false,
        val e2eeKeyBound: Boolean? = null,
        /** No image could be checked just now (trust-provenance-unchecked): the header says so; the chip doesn't change. */
        val provenanceUnchecked: Boolean = false,
        /** DCAP or NVIDIA still checking: the seal step reads checking, not proven (trust-pending-state Q4). */
        val hardwareChecksPending: Boolean = false,
        val listedEnclaves: KeyCustodyCopy.Listed = KeyCustodyCopy.Listed.CHECKING,
        /** [AttestationSummary.keyProven]: only another check holds the send, and the sealed step keeps its own title. */
        val keyProven: Boolean = false,
        /** [AttestationSummary.keyUnfinished]: under a hold the step says the key isn't confirmed. */
        val keyUnfinished: NearHome? = null,
        /** [AttestationSummary.keyUncheckedLine]: nobody could check the report the key came with, which is no evidence against it. */
        val keyUnchecked: Boolean = false,
        val provenanceState: StepState? = null,
        val provenanceDetail: String = "",
        val responseSigState: StepState? = null,
        val hasSigningAddress: Boolean = false,
        val quantDrift: Boolean = false,
        val auditState: EverydayAuditState? = null,
        val deviceBoundary: String = "",
        val deviceSubject: String = "",
        val e2eeDegradedReason: String? = null,
        /** A LEAKS review's own exposure summary (modelNodeAudit); null when the index has none. */
        val leaksExposure: String? = null,
        /** `ConfidentialSession.lastSealedE2EEVersion`: the E2EE version the chat's last sealed send used. */
        val sealedE2EEVersion: String? = null,
        /**
         * The check that failed ([ConfidentialSession.checkFailure]; Android leads, iOS port pending (1.2.2)). When set, the paused
         * header and the "sealed" step both show [CheckFailure.plain], so they cannot name different checks. null keeps the lines as they were.
         */
        val failure: CheckFailure? = null,
        /**
         * [ConfidentialSession.blockFraming]: how a hard block is worded. null with [degradeIsHardFailure] reads FAILED,
         * the wording every hard block had before; nothing but the session sets the other two.
         */
        val blockFraming: BlockFraming? = null,
        /**
         * Whether the send gate's question for this state offers a send ("send anyway"): false when it is retry check or
         * don't send only (1.2.2). The presentation sets it from the question it will draw, so the header cannot promise a
         * confirmation the sheet does not offer. iOS port pending (1.2.2).
         */
        val sendOffered: Boolean = true,
        /** [AttestationSummary.hasStartScript]: the everyday lines about the build and its review speak of the listed programs only. iOS port pending (1.2.2). */
        val startScript: Boolean = false,
        /** Where the open place's hold for a wrong reply signature stands; null without one. The lock and the hero read this, not the count. */
        val signatureHold: SignatureHold.Phase? = null,
        /** [SignatureHold.replies] while the place is held, else 0: the "signed replies" step says them. */
        val heldReplies: Int = 0,
    ) {
        /** Something was found, unlike a block over a check that couldn't be done. */
        internal val isEvidence: Boolean get() = degradeIsHardFailure && blockFraming != BlockFraming.COULDNT_CHECK
    }

    companion object {
        fun sendPolicy(requiresConfirmation: Boolean, hardFailure: Boolean): TrustSendPolicy {
            if (!requiresConfirmation) return TrustSendPolicy.ALLOW
            return if (hardFailure) TrustSendPolicy.BLOCK else TrustSendPolicy.CONFIRM
        }

        fun chipMode(input: Input): TrustChipMode {
            if (input.degradeIsHardFailure) return TrustChipMode.HARD_BLOCK
            if (input.signatureHold != null) return TrustChipMode.HARD_BLOCK
            // A sealed session that is re-sweeping provenance reads VERIFYING (1102bc8);
            // a reply that failed its check must not vanish for the sweep.
            if (input.mismatchedResponseCount > 0 &&
                (input.attestationState == AttestationState.OK || input.attestationState == AttestationState.VERIFYING)) return TrustChipMode.MISMATCH
            return when (input.attestationState) {
                AttestationState.OK -> TrustChipMode.VERIFIED
                AttestationState.VERIFYING -> TrustChipMode.VERIFYING
                AttestationState.DEGRADED -> TrustChipMode.SOFT_DEGRADE
                AttestationState.NONE ->
                    if (input.isLocal) TrustChipMode.ON_DEVICE
                    else if (input.isSelfHosted) TrustChipMode.SELF_HOSTED
                    else TrustChipMode.NONE
            }
        }

        /** The hard block's caption and ask title when a check failed ([BlockFraming.FAILED]); iOS E2EESendChoice.blockedCaption. */
        const val HARD_BLOCK_CAPTION = "check failed, sending blocked"
        /** The caption and the question's title for [BlockFraming.COULDNT_CHECK]. Approved 2026-12-26. */
        const val COULDNT_CHECK_CAPTION = "couldn't finish the check"

        /** A couldn't-check block's cause and what the send waits for; */
        fun couldntCheck(cause: String): String = "$cause $PAUSED_UNFINISHED_TAIL"

        /** trust-caption-sealed: a soft state in which the send would still go out sealed. */
        const val SEALED_UNCONFIRMED_CAPTION = "encrypted · hardware not confirmed"

        /**
         * The caption as drawn: "end-to-end" never breaks across the title pill's two lines, so its hyphens are U+2011
         * NON-BREAKING HYPHEN (iOS TrustVerdict.drawn, 990416cb, merged into release/1.1.2 as 99a4ed54). The same visible text;
         * the caption itself (chipCaption, the chip's label) stays plain, and so do TalkBack and the tests that find it by its
         * words, as VoiceOver keeps the plain text on iOS. Only the drawing site calls this.
         */
        fun drawn(caption: String): String = caption.replace("end-to-end", "end\u2011to\u2011end")

        /**
         * [framing]: the hard block's wording (the chip said "verification failed" on a block whose
         * only evidence is unconfirmed). The same titles the ask shows.
         */
        fun chipCaption(mode: TrustChipMode, state: AttestationState, softButSealed: Boolean = false, framing: BlockFraming? = null): String =
            when (mode) {
                TrustChipMode.HARD_BLOCK -> when (framing) {
                    BlockFraming.UNCONFIRMED -> TrustScopeText.UnboundRunning.ASK_TITLE
                    BlockFraming.CHECKING -> TrustScopeText.UnboundRunning.CHECKING_TITLE
                    BlockFraming.CANNOT_RECHECK -> TrustScopeText.UnboundRunning.CANNOT_RECHECK_TITLE
                    BlockFraming.COULDNT_CHECK -> COULDNT_CHECK_CAPTION
                    BlockFraming.FAILED, null -> HARD_BLOCK_CAPTION
                }
                TrustChipMode.MISMATCH -> "a reply didn’t check out"
                TrustChipMode.ON_DEVICE -> "on this device"
                TrustChipMode.SELF_HOSTED -> "on your own machine"
                TrustChipMode.VERIFIED -> state.caption
                TrustChipMode.VERIFYING -> state.caption
                TrustChipMode.SOFT_DEGRADE ->
                    if (softButSealed) SEALED_UNCONFIRMED_CAPTION else state.caption
                TrustChipMode.NONE -> state.caption
            }

        /**
         * The sealed step's mark, everyday row and expert "bound" node alike (iOS, design review 2026-11-20).
         * Never green beside a listed-enclaves sentence that says otherwise; ALERT is the ladder's soft couldn't-check.
         */
        fun sealedStatus(hardwareChecksPending: Boolean, listed: KeyCustodyCopy.Listed): TrustClaim.Status = when (listed) {
            KeyCustodyCopy.Listed.CHECKED -> if (hardwareChecksPending) TrustClaim.Status.PENDING else TrustClaim.Status.OK
            KeyCustodyCopy.Listed.CHECKING -> TrustClaim.Status.PENDING
            KeyCustodyCopy.Listed.LIST_FAILED, KeyCustodyCopy.Listed.UNFINISHED -> TrustClaim.Status.ALERT
            KeyCustodyCopy.Listed.FAILED -> TrustClaim.Status.FAIL
        }

        fun make(input: Input): TrustVerdict {
            val policy = sendPolicy(
                requiresConfirmation = input.requiresConfirmation,
                hardFailure = input.degradeIsHardFailure,
            )
            val mode = chipMode(input)
            return TrustVerdict(
                sendPolicy = policy,
                heroTitle = heroTitle(input, paused = input.requiresConfirmation),
                heroSubtitle = heroSubtitle(input, paused = input.requiresConfirmation),
                chipMode = mode,
                chipCaption = if (input.signatureHold != null && !input.degradeIsHardFailure) SignatureHoldCopy.LOCK
                    else chipCaption(mode, input.attestationState, framing = input.blockFraming),
                everydayClaims = everydayClaims(input),
                everydayLadder = everydayLadder(input),
                everydayFoot = everydayFoot(input),
                heldCause = heldCause(input),
            )
        }

        /** 1B: the everyday chain without the running-code comparison; a failed code check keeps its red step. */
        private fun everydayLadder(input: Input): List<TrustClaim> = everydayClaims(input).filter { c ->
            when (c.id) {
                "identity" -> c.status == TrustClaim.Status.FAIL
                "audit" -> false   // a warning review moves to the foot slot; any other review is expert information
                else -> true
            }
        }

        /** 1B's slot: the review warning, else the pointer. Same verdict the expert view shows. */
        private fun everydayFoot(input: Input): TrustClaim? {
            if (input.attestationState == AttestationState.NONE || input.isLocal || input.isSelfHosted) return null
            if (reviewWarns(input.auditState)) {
                // the review's own claim, in the warning register: COMPROMISABLE was INFO beside the chain; alone in the slot it warns
                return auditClaim(input.auditState, input.leaksExposure, input.startScript)?.copy(status = TrustClaim.Status.ALERT)
            }
            // an incident is the card above the proof (3A), shown once: never the slot too (audit, 2026-11-26)
            return TrustClaim("pointer", TrustClaim.Status.INFO, title = EverydayPointerCopy.TITLE, detail = EverydayPointerCopy.DETAIL,
                jumpTitle = "see the proof", jumpTarget = "expert", jumpAtEveryday = true)
        }

        /** The one review result the everyday headline still reads (owner, 2026-11-24): never provenance, running files or "reviewed". */
        fun reviewWarns(state: EverydayAuditState?): Boolean = state == EverydayAuditState.LEAKS || state == EverydayAuditState.REVIEWED_WITH_CAVEAT

        fun repliesDidNotCheckOut(count: Int): String = if (count == 1) "one reply didn't check out" else "$count replies didn't check out"

        private fun heroTitle(input: Input, paused: Boolean): String {
            if (input.signatureHold != null && !input.degradeIsHardFailure) return SignatureHoldCopy.LOCK
            if (input.attestationState == AttestationState.VERIFYING) return "verifying…"
            // "paused" only where the question offers a send
            if (paused) return if (input.degradeIsHardFailure || !input.sendOffered) "sending blocked" else "sending paused"
            if (input.mismatchedResponseCount > 0) {
                return repliesDidNotCheckOut(input.mismatchedResponseCount)
            }
            val label = input.quant?.let { "${input.modelName} · $it" } ?: input.modelName
            // 1.1.2 (iOS): the headline speaks for hardware and key only. A LEAKS or COMPROMISABLE review keeps its warning.
            if (reviewWarns(input.auditState)) return "encrypted to $label"
            // The possessive goes on the model, never the quant ("GLM-5.1 · AWQ's enclave key"; iOS).
            return "encrypted to ${input.modelName}'s enclave key" + (input.quant?.let { " · $it" } ?: "")
        }

        private fun heroSubtitle(input: Input, paused: Boolean): String {
            if (input.signatureHold != null && !input.degradeIsHardFailure) return SignatureHoldCopy.state(input.signatureHold)
            if (input.attestationState == AttestationState.VERIFYING) {
                return "confirming this conversation runs inside ${input.modelName}'s sealed hardware."
            }
            if (paused) {
                // what happens to a send first, then the failed check's one sentence, the same the "sealed" step shows
                val cause = heldCause(input) ?: "end-to-end encryption isn't established."
                val lead = if (!input.degradeIsHardFailure) (if (input.sendOffered) PAUSED_LEAD else UNFINISHED_LEAD)
                    else if (input.blockFraming == BlockFraming.COULDNT_CHECK) UNFINISHED_LEAD else BLOCKED_LEAD
                val tail = when (input.blockFraming.takeIf { input.degradeIsHardFailure }) {
                    BlockFraming.UNCONFIRMED -> " ${TrustScopeText.UnboundRunning.HERO_TAIL}"
                    BlockFraming.CHECKING -> " ${TrustScopeText.UnboundRunning.CHECKING_HERO_TAIL}"
                    else -> ""   // CANNOT_RECHECK's cause names the way out; nothing re-verifies (iOS heroSubtitle)
                }
                return "$lead $cause$tail"
            }
            if (input.mismatchedResponseCount > 0) {
                val phrase = if (input.mismatchedResponseCount == 1) "one reply failed its" else "${input.mismatchedResponseCount} replies failed their"
                return "$phrase signature check. your chat is still locked to ${input.modelName}."
            }
            if (input.auditState == EverydayAuditState.LEAKS) {
                // AmbiguousPathCopy is no reviewer's finding: never after LEAKS_LEAD.
                if (input.leaksExposure == AmbiguousPathCopy.FINDING) return "${AuditedSealText.SEALED_ON_THE_WAY_IN} ${AmbiguousPathCopy.FINDING}."
                return input.leaksExposure?.let { "${AuditedSealText.LEAKS_LEAD} $it" } ?: AuditedSealText.NOT_REVIEWED
            }
            // LEAKS returned above, so the warning left is COMPROMISABLE (iOS reviewedWithCaveat).
            if (reviewWarns(input.auditState)) return AuditedSealText.REVIEWED_WITH_CAVEAT
            val locked = "locked to ${input.modelName}'s key."
            return if (input.encryption == NearEncryption.POST_QUANTUM) locked else "$locked near.ai's key service picks which secure enclaves get it."
        }

        /** The header's first sentence under a block, and under a hold with nothing found against near.ai: the send waits for a check. Approved wording. */
        const val BLOCKED_LEAD = "sending is blocked."
        const val UNFINISHED_LEAD = "nothing is sent yet."
        /** Paused, and the question offers a send: the confirmation is a row of the sheet. */
        const val PAUSED_LEAD = "nothing is sent without your confirmation."
        /** The question's sentence for a check that couldn't finish (app E2EEAsk): what the send waits for. DRAFT (2026-12-17). */
        const val PAUSED_UNFINISHED_TAIL = "nothing is sent until the check finishes."
        /** What a reason line says of the send by itself: the header says it first, once. */
        private val OF_THE_SEND = listOf(" $BLOCKED_LEAD", " $PAUSED_UNFINISHED_TAIL", " nothing is sent.")

        private fun everydayClaims(input: Input): List<TrustClaim> {
            val verifying = input.attestationState == AttestationState.VERIFYING
            val model = input.modelName
            val nodes = ArrayList<TrustClaim>()

            nodes.add(TrustClaim("msg", TrustClaim.Status.ORIGIN, title = "your message", detail = "starts on ${input.deviceBoundary}."))

            // a held send: the step says the header's sentence, never a second cause of its own (2026-12-25), and not what the send waits for
            val held = heldCause(input)
            nodes.add(when (input.e2eeKeyBound) {
                // under a hold, never grey: a held page says at its first step what holds it. Red only where a quote that proves the key is refused, or
                // the key is; a proven key that another check holds the send on is orange, whatever that check found
                true -> when {
                    held != null && input.keyProven -> TrustClaim("sealed", TrustClaim.Status.ALERT, title = KeyCustodyCopy.sealedTitle(model), detail = held)
                    held != null -> unproven(input)
                    else -> TrustClaim("sealed", sealedStatus(input.hardwareChecksPending, input.listedEnclaves),
                        title = KeyCustodyCopy.sealedTitle(model),
                        detail = KeyCustodyCopy.sealedStep(input.encryption, device = input.deviceSubject, model = model, e2eeVersion = input.sealedE2EEVersion, listed = input.listedEnclaves),
                        part = KeyCustodyCopy.sealedPart(input.encryption, input.listedEnclaves, held = input.requiresConfirmation))
                }
                // the mark is the end of the check the step names: red for evidence, the couldn't-check's own for one nobody could finish (2026-12-25)
                false -> if (held != null) unproven(input) else TrustClaim("sealed", if (input.keyUnchecked && !input.isEvidence) TrustClaim.Status.ALERT else TrustClaim.Status.FAIL,
                    title = KeyCustodyCopy.LOCK_FAILED,
                    detail = KeyCustodyCopy.lockRefused(input.deviceSubject, model))
                // no key and nothing in flight (a fetch that failed, or a record without one): the soft couldn't-check, in the expert
                // chain's own words for a missing key (TrustChain.expert's "target" node). A spinner here sat beside "could not verify"
                // (1.1.2 device review, Pixel 81c12253 shot 02). Android leads this fix; iOS release/1.1.2 still shows .pending here.
                null -> if (input.attestationState == AttestationState.DEGRADED) TrustClaim("sealed", if (input.isEvidence) TrustClaim.Status.FAIL else TrustClaim.Status.ALERT,
                    title = KeyCustodyCopy.LOCK_FAILED,
                    detail = held ?: "$model's key wasn't available, so nothing was sealed to it.")
                else TrustClaim("sealed", TrustClaim.Status.PENDING,
                    title = "locking this chat to $model",
                    detail = KeyCustodyCopy.sealingPending(model))
            })

            nodes.add(when (input.provenanceState) {
                // in place of the spinner: GitHub didn't answer, nothing was checked (trust-provenance-unchecked)
                StepState.UNCHECKED -> TrustClaim("identity", TrustClaim.Status.ALERT, title = if (input.provenanceDetail == PROVENANCE_UNREAD_STEP) PROVENANCE_UNREAD_STEP else PROVENANCE_UNCHECKED_STEP, detail = "")
                StepState.STUCK -> TrustClaim("identity", TrustClaim.Status.FAIL,
                    title = "couldn't confirm it's the published $model",
                    // The everyday sentence (iOS VerifyFailure.codeNotTraced); which image and why stay in the expert chain and the proof run
                    detail = FailedCheck.CODE_NOT_TRACED)
                StepState.DONE -> TrustClaim("identity", TrustClaim.Status.OK,
                    title = RunningCodeDraftCopy.claimTitle(model),
                    // DRAFT words beside a start script (2026-12-23), here and in [auditClaim]
                    detail = if (input.startScript) RunningCodeDraftCopy.CLAIM_WITH_SCRIPT else RunningCodeDraftCopy.CLAIM)
                else -> TrustClaim("identity", TrustClaim.Status.PENDING,
                    title = RunningCodeDraftCopy.checking(model),
                    detail = "the model checks out — one code check is still finishing.")
            })

            auditClaim(input.auditState, input.leaksExposure, input.startScript)?.let { nodes.add(it) }

            if (input.quantDrift) {
                nodes.add(TrustClaim("drift", TrustClaim.Status.INFO,
                    title = "it's more compressed than the name says",
                    detail = "answers may be slightly lower quality than the full-size model — your privacy isn't affected."))
            }

            if (input.hasSigningAddress || verifying || input.heldReplies > 0) {
                val signedDetail = KeyCustodyCopy.replySigned(model)
                nodes.add(when (input.responseSigState) {
                    StepState.STUCK -> TrustClaim("signed", TrustClaim.Status.FAIL,
                        title = if (input.heldReplies > 0) repliesDidNotCheckOut(input.heldReplies) else "a reply didn't come back signed",
                        detail = KeyCustodyCopy.replySignatureFailed(model, input.heldReplies))
                    StepState.DONE -> TrustClaim("signed", TrustClaim.Status.OK,
                        title = KeyCustodyCopy.replySignedTitle(model),
                        detail = signedDetail)
                    // never a pass before the open chat's replies were all verified (2026-12-27); one that couldn't be fetched, or only the gateway's, is none
                    else -> TrustClaim("signed", if (verifying) TrustClaim.Status.PENDING else TrustClaim.Status.NOT_CHECKED,
                        title = if (verifying) "checking each reply's signature" else KeyCustodyCopy.signedReplies,
                        detail = if (verifying) "still confirming — not yet green." else if (input.responseSigState == null) KeyCustodyCopy.noSignedReplies else KeyCustodyCopy.waitingForSignedReply)
                })
            }

            return nodes
        }

        /** A held key that nothing proves, or not yet: red for evidence; orange for a check that is out, and then a send may still be offered. */
        private fun unproven(input: Input): TrustClaim =
            if (input.sendOffered && !input.degradeIsHardFailure) TrustClaim("sealed", TrustClaim.Status.ALERT, title = KeyCustodyCopy.unconfirmedTitle(input.modelName),
                detail = input.keyUnfinished?.waits ?: KeyCustodyCopy.listedSentence(input.listedEnclaves))
            else TrustClaim("sealed", if (input.isEvidence && input.keyUnfinished == null) TrustClaim.Status.FAIL else TrustClaim.Status.ALERT,
                title = KeyCustodyCopy.LOCK_FAILED, detail = KeyCustodyCopy.lockRefused(input.deviceSubject, input.modelName))

        /**
         * The paused header's cause: the failed check's one sentence, only for the failure the gate itself names (its line is the
         * hold's own reason), so nothing names a milder one; else that reason. The sealed step says the same.
         */
        /** What a held send waits for or was refused for, for the key's step of both views. */
        fun heldCause(input: Input): String? = if (input.requiresConfirmation) headerCause(input)?.let { OF_THE_SEND.fold(it) { line, said -> line.replace(said, "") } } else null
        private fun headerCause(input: Input): String? = input.failure?.takeIf { it.line == input.e2eeDegradedReason }?.plain ?: input.e2eeDegradedReason

        /** Approved wording. */
        private const val AUDIT_INCOMPLETE = "fable miniaudit incomplete"

        private fun auditClaim(state: EverydayAuditState?, leaksExposure: String?, startScript: Boolean): TrustClaim? = when (state) {
            null -> null
            // The reviewer's own sentence; with none recorded, the not-reviewed words (trust-leaks-wording).
            EverydayAuditState.LEAKS -> TrustClaim("audit", TrustClaim.Status.ALERT,
                title = leaksExposure ?: AUDIT_INCOMPLETE,
                // only the true sentence: "your messages are copied … near.ai's monitoring systems can see what you type" was
                // the blanket claim the entry removed, untrue where chat never passes the leaking service
                detail = "The seal still protects your message on the way in; this is about what happens after it's unlocked.",
                jumpTitle = "see the proof", jumpTarget = "known code", jumpAtEveryday = true)
            EverydayAuditState.REVIEWED -> TrustClaim("audit", TrustClaim.Status.OK,
                // as the ones with a catch, below (2026-12-26)
                title = if (startScript) "fable miniaudit of the listed programs done" else "fable miniaudit done",
                detail = if (startScript) "teemoon's AI-assisted fable miniaudit found none of the listed programs copying messages. this doesn't cover the start script."
                    else "teemoon's AI-assisted fable miniaudit found nothing copying messages here.",
                jumpTitle = "see the proof", jumpTarget = "known code", jumpAtEveryday = true)
            EverydayAuditState.REVIEWED_WITH_CAVEAT -> TrustClaim("audit", TrustClaim.Status.INFO,
                title = if (startScript) "fable miniaudit of the listed programs done, with a catch" else "fable miniaudit done, with a catch",
                detail = if (startScript) "teemoon's AI-assisted fable miniaudit found none of the listed programs copying messages. near.ai operators could still change the setup. this doesn't cover the start script."
                    else "teemoon's AI-assisted fable miniaudit found nothing copying messages here. near.ai operators could still change the setup.",
                jumpTitle = "see the proof", jumpTarget = "known code", jumpAtEveryday = true)
            EverydayAuditState.INCOMPLETE -> TrustClaim("audit", TrustClaim.Status.INFO,
                title = AUDIT_INCOMPLETE,
                detail = "some code that can read your message has no fable miniaudit yet. that's a gap, not an all-clear.")
        }
    }
}
