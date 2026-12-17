// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; 1.1.2: Input.sealedE2EEVersion, the sealed step's version phrase)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; release/1.1.2 99a4ed54: drawn, "end-to-end" with U+2011 hyphens where the caption is drawn)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; 1.1.2: the headline speaks for hardware and key only; reviewWarns; unpublishedButSealed is gone)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; the maintainer 2026-11-20: the reviewed hero is 'encrypted to <model>'s enclave key · <quant>')
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; design review: sealedStatus, the sealed row's mark follows the listed enclaves)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; 1.1.1 audit A9, card trust-copy-sweep-111 v4: heroTitle, heroSubtitle and the sealed row name the enclave key, no 'only it can read')
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; everything but TrustSendPolicy, which is its own file)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; heroTitle / heroSubtitle: a reviewed leak outranks a provenance gap)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; chipMode: a mismatch stays on the chip through a provenance sweep)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; 1.1.1 audit A7: Input.listedEnclaves); before that (key-custody copy: KeyCustodyCopy.kt makes the sealed / signed sentences)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; trust-leaks-wording: AuditedSealText, heroTitle, heroSubtitle, auditClaim)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; AmbiguousPathCopy.finding is final and ends "may apply", the maintainer 2026-12-16; kit exposurescope 0.3.1)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; backlog #7: AuditedSealText.sealedOnTheWayIn, AmbiguousPathCopy, heroSubtitle's ambiguous branch)
package ai.teemoon.confidential

/**
 * Worst-verdict rollup for the model node (trust-audit-claim, the maintainer 2026-11-06; iOS's rules). Any `leaks` wins.
 * Green only when every relevant page is covered, its class is known, and it is private or a qualified pass; a
 * compromisable page gives the caveat; a missing or unknown class (null) is a gap, never dropped.
 */
enum class EverydayAuditState { LEAKS, REVIEWED, REVIEWED_WITH_CAVEAT, INCOMPLETE }

/** trust-leaks-wording (the maintainer 2026-11-06): "only you … can read" is claimed only over a reviewed build. */
object AuditedSealText {
    const val NOT_REVIEWED = "sealed to the model's hardware on the way in. not everything that handles it inside has been reviewed — see below."
    /**
     * A COMPROMISABLE review (EverydayAuditState.REVIEWED_WITH_CAVEAT; iOS reviewedWithCaveat): the review found code that could
     * expose the message, so the warning names that finding instead of "not everything … reviewed", on the chat hero and the
     * attestation summary header alike. NOT_REVIEWED stays for unreviewed images, incomplete reviews and LEAKS with no exposure.
     */
    const val REVIEWED_WITH_CAVEAT = "sealed to the model's hardware on the way in. teemoon's review found code inside that could expose it — see below."  // Approved by the maintainer 2026-11-26 ("All ok", android session)
    const val LEAKS_LEAD = "sealed to the model's hardware on the way in. a review of this exact build found:"
    const val SEALED_ON_THE_WAY_IN = "sealed to the model's hardware on the way in."
}

/**
 * The audit row and hero on a path that isn't resolved, or that this record can't be traced from (PathTrace.Untraceable), in place of a
 * path-scoped finding's sentence (pm 2026-12-11, option b). Final wording (the maintainer 2026-12-16): change it only here, with his go; kit
 * exposurescope pins it (ambiguousCopy, 0.3.1).
 */
object AmbiguousPathCopy {
    const val FINDING = "couldn't trace which services handle this chat on this node; a finding elsewhere on it may apply"
}

/** running-manager-unreviewed (the maintainer, 2026-11-06): an unreviewed running manager means not everything is reviewed; a leak stays a leak. */
fun withRunningManager(state: EverydayAuditState?, managerUnreviewed: Boolean): EverydayAuditState? =
    if (managerUnreviewed && (state == EverydayAuditState.REVIEWED || state == EverydayAuditState.REVIEWED_WITH_CAVEAT)) EverydayAuditState.INCOMPLETE else state

fun everydayAuditState(classes: List<AuditVerdictClass?>, allTouchersCovered: Boolean): EverydayAuditState {
    if (AuditVerdictClass.LEAKS in classes) return EverydayAuditState.LEAKS
    if (!allTouchersCovered || classes.isEmpty() || classes.any { it == null || it == AuditVerdictClass.INCONCLUSIVE }) return EverydayAuditState.INCOMPLETE
    return if (AuditVerdictClass.COMPROMISABLE in classes) EverydayAuditState.REVIEWED_WITH_CAVEAT else EverydayAuditState.REVIEWED
}

/**
 * 1B's neutral pointer (the maintainer's pick, 2026-11-26): where the running-code comparison and teemoon's reviews went, and that they
 * don't change who holds the key. approved: the maintainer 2026-11-27, typed in android ("go on the strings, orange for both"; review entry trust-ui-strings-112 with his edits).
 */
object EverydayPointerCopy {
    const val TITLE = "what runs inside the enclave"
    const val DETAIL = "the running code and teemoon's reviews of it are in expert view. they don't change who holds the key."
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
) {
    enum class Status { ORIGIN, OK, ALERT, INFO, FAIL, PENDING }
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
     * 1.1.2 everyday rung (the maintainer's pick 1B, 2026-11-26; android leads, iOS ports from this commit): the chain the everyday
     * screen draws. The running-code comparison ("it's the real, published …", and a review that doesn't warn) is information
     * and lives in the expert view; a FAILED code check stays, because a red step is never information (fail loud).
     */
    val everydayLadder: List<TrustClaim> = everydayClaims,
    /**
     * The one slot under the chain, set apart by a hairline (1B): a LEAKS or COMPROMISABLE review on the chat path, else the
     * neutral pointer to the expert view. A provider incident is NOT here: it is the card above the proof (3A), shown once
     * (audit 2026-11-26); with both, the card is the incident and the slot the review. null when there is nothing to attest.
     */
    val everydayFoot: TrustClaim? = null,
) {
    data class Input(
        val attestationState: AttestationState,
        val requiresConfirmation: Boolean = false,
        val degradeIsHardFailure: Boolean = false,
        val mismatchedResponseCount: Int = 0,
        val modelName: String = "",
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
    )

    companion object {
        fun sendPolicy(requiresConfirmation: Boolean, hardFailure: Boolean): TrustSendPolicy {
            if (!requiresConfirmation) return TrustSendPolicy.ALLOW
            return if (hardFailure) TrustSendPolicy.BLOCK else TrustSendPolicy.CONFIRM
        }

        fun chipMode(input: Input): TrustChipMode {
            if (input.degradeIsHardFailure) return TrustChipMode.HARD_BLOCK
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

        /** trust-caption-sealed (the maintainer 2026-11-06): a soft state in which the send would still go out sealed. */
        const val SEALED_UNCONFIRMED_CAPTION = "encrypted · hardware not confirmed"

        /**
         * The caption as drawn: "end-to-end" never breaks across the title pill's two lines, so its hyphens are U+2011
         * NON-BREAKING HYPHEN (pm 2026-12-05; iOS TrustVerdict.drawn, 990416cb, merged into release/1.1.2 as 99a4ed54). The same visible text;
         * the caption itself (chipCaption, the chip's label) stays plain, and so do TalkBack and the tests that find it by its
         * words, as VoiceOver keeps the plain text on iOS. Only the drawing site calls this.
         */
        fun drawn(caption: String): String = caption.replace("end-to-end", "end\u2011to\u2011end")

        fun chipCaption(mode: TrustChipMode, state: AttestationState, softButSealed: Boolean = false): String =
            when (mode) {
                TrustChipMode.HARD_BLOCK -> "verification failed — sending blocked"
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
                chipCaption = chipCaption(mode, input.attestationState),
                everydayClaims = everydayClaims(input),
                everydayLadder = everydayLadder(input),
                everydayFoot = everydayFoot(input),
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
                return auditClaim(input.auditState, input.leaksExposure)?.copy(status = TrustClaim.Status.ALERT)
            }
            // an incident is the card above the proof (3A), shown once: never the slot too (audit, 2026-11-26)
            return TrustClaim("pointer", TrustClaim.Status.INFO, title = EverydayPointerCopy.TITLE, detail = EverydayPointerCopy.DETAIL,
                jumpTitle = "see the proof", jumpTarget = "expert", jumpAtEveryday = true)
        }

        /** The one review result the everyday headline still reads (owner, 2026-11-24): never provenance, running files or "reviewed". */
        fun reviewWarns(state: EverydayAuditState?): Boolean = state == EverydayAuditState.LEAKS || state == EverydayAuditState.REVIEWED_WITH_CAVEAT

        private fun heroTitle(input: Input, paused: Boolean): String {
            if (input.attestationState == AttestationState.VERIFYING) return "verifying…"
            if (paused) return if (input.degradeIsHardFailure) "sending blocked" else "sending paused"
            if (input.mismatchedResponseCount > 0) {
                return if (input.mismatchedResponseCount == 1) "one reply didn't check out"
                else "${input.mismatchedResponseCount} replies didn't check out"
            }
            val label = input.quant?.let { "${input.modelName} · $it" } ?: input.modelName
            // 1.1.2 (iOS): the headline speaks for hardware and key only. A LEAKS or COMPROMISABLE review keeps its warning.
            if (reviewWarns(input.auditState)) return "encrypted to $label"
            // The possessive goes on the model, never the quant ("GLM-5.1 · AWQ's enclave key"; iOS, the maintainer 2026-11-20).
            return "encrypted to ${input.modelName}'s enclave key" + (input.quant?.let { " · $it" } ?: "")
        }

        private fun heroSubtitle(input: Input, paused: Boolean): String {
            if (input.attestationState == AttestationState.VERIFYING) {
                return "confirming this conversation runs inside ${input.modelName}'s sealed hardware."
            }
            if (paused) {
                val cause = input.e2eeDegradedReason ?: "end-to-end encryption isn't established."
                val tail = if (input.degradeIsHardFailure) "sending is blocked until it re-verifies."
                else "nothing is sent without your confirmation."
                return "$cause $tail"
            }
            if (input.mismatchedResponseCount > 0) {
                val phrase = if (input.mismatchedResponseCount == 1) "one reply" else "${input.mismatchedResponseCount} replies"
                return "your session is still sealed and encrypted to ${input.modelName}, but $phrase couldn't be verified — read below."
            }
            if (input.auditState == EverydayAuditState.LEAKS) {
                // AmbiguousPathCopy is no reviewer's finding: never after LEAKS_LEAD.
                if (input.leaksExposure == AmbiguousPathCopy.FINDING) return "${AuditedSealText.SEALED_ON_THE_WAY_IN} ${AmbiguousPathCopy.FINDING}."
                return input.leaksExposure?.let { "${AuditedSealText.LEAKS_LEAD} $it" } ?: AuditedSealText.NOT_REVIEWED
            }
            // LEAKS returned above, so the warning left is COMPROMISABLE (iOS reviewedWithCaveat).
            if (reviewWarns(input.auditState)) return AuditedSealText.REVIEWED_WITH_CAVEAT
            return "sealed to ${input.modelName}'s enclave key. near.ai's key service decides which secure enclaves hold it."
        }

        private fun everydayClaims(input: Input): List<TrustClaim> {
            val verifying = input.attestationState == AttestationState.VERIFYING
            val model = input.modelName
            val nodes = ArrayList<TrustClaim>()

            nodes.add(TrustClaim("msg", TrustClaim.Status.ORIGIN, title = "your message", detail = "readable only here"))

            nodes.add(when (input.e2eeKeyBound) {
                true -> TrustClaim("sealed", sealedStatus(input.hardwareChecksPending, input.listedEnclaves),
                    title = "sealed to $model's enclave key",
                    detail = KeyCustodyCopy.sealedDetail(device = input.deviceBoundary, model = model, listed = input.listedEnclaves,
                        e2eeVersion = input.sealedE2EEVersion))
                false -> TrustClaim("sealed", TrustClaim.Status.FAIL,
                    title = "couldn't seal this chat",
                    detail = "${input.deviceSubject} couldn't confirm $model holds the key — so nothing has been sent.")
                // no key and nothing in flight (a fetch that failed, or a record without one): the soft couldn't-check, in the expert
                // chain's own words for a missing key (TrustChain.expert's "target" node). A spinner here sat beside "could not verify"
                // (1.1.2 device review, Pixel 81c12253 shot 02). Android leads this fix; iOS release/1.1.2 still shows .pending here.
                null -> if (input.attestationState == AttestationState.DEGRADED) TrustClaim("sealed", TrustClaim.Status.ALERT,
                    title = "couldn't lock this chat",
                    detail = "$model's key wasn't available, so nothing was sealed to it.")
                else TrustClaim("sealed", TrustClaim.Status.PENDING,
                    title = "sealing this chat to $model",
                    detail = KeyCustodyCopy.sealingPending(model))
            })

            nodes.add(when (input.provenanceState) {
                // in place of the spinner: GitHub didn't answer, nothing was checked (trust-provenance-unchecked)
                StepState.UNCHECKED -> TrustClaim("identity", TrustClaim.Status.INFO, title = PROVENANCE_UNCHECKED_STEP, detail = "")
                StepState.STUCK -> TrustClaim("identity", TrustClaim.Status.FAIL,
                    title = "couldn't confirm it's the published $model",
                    detail = input.provenanceDetail)
                StepState.DONE -> TrustClaim("identity", TrustClaim.Status.OK,
                    title = "it's the real, published $model",
                    detail = "it's the pinned, published build — checked, so a swap would show up as a mismatch.")
                else -> TrustClaim("identity", TrustClaim.Status.PENDING,
                    title = "checking it's the real, published $model",
                    detail = "the model checks out — one code check is still finishing.")
            })

            auditClaim(input.auditState, input.leaksExposure)?.let { nodes.add(it) }

            if (input.quantDrift) {
                nodes.add(TrustClaim("drift", TrustClaim.Status.INFO,
                    title = "it's more compressed than the name says",
                    detail = "answers may be slightly lower quality than the full-size model — your privacy isn't affected."))
            }

            if (input.hasSigningAddress || verifying) {
                val signedDetail = KeyCustodyCopy.replySigned(model)
                nodes.add(when (input.responseSigState) {
                    StepState.STUCK -> TrustClaim("signed", TrustClaim.Status.FAIL,
                        title = "a reply didn't come back signed",
                        detail = KeyCustodyCopy.replySignatureFailed(model))
                    StepState.DONE -> TrustClaim("signed", TrustClaim.Status.OK,
                        title = "every reply comes back signed by $model",
                        detail = signedDetail)
                    else -> TrustClaim("signed", if (verifying) TrustClaim.Status.PENDING else TrustClaim.Status.OK,
                        title = if (verifying) "checking each reply's signature" else "every reply comes back signed by $model",
                        detail = if (verifying) "still confirming — not yet green." else signedDetail)
                })
            }

            return nodes
        }

        private fun auditClaim(state: EverydayAuditState?, leaksExposure: String?): TrustClaim? = when (state) {
            null -> null
            // The reviewer's own sentence; with none recorded, the not-reviewed words (trust-leaks-wording).
            EverydayAuditState.LEAKS -> TrustClaim("audit", TrustClaim.Status.ALERT,
                title = leaksExposure ?: "not everything here has been reviewed yet",
                // only the true sentence: "your messages are copied … near.ai's monitoring systems can see what you type" was
                // the blanket claim the entry removed, untrue where chat never passes the leaking service (pm 2026-11-06)
                detail = "The seal still protects your message on the way in; this is about what happens after it's unlocked.",
                jumpTitle = "see the proof", jumpTarget = "known code", jumpAtEveryday = true)
            EverydayAuditState.REVIEWED -> TrustClaim("audit", TrustClaim.Status.OK,
                title = "the code that can read your message was reviewed",
                detail = "teemoon read the software that handles your unlocked message — in this exact setup, none of it is set to copy your words anywhere else.",
                jumpTitle = "see the proof", jumpTarget = "known code", jumpAtEveryday = true)
            EverydayAuditState.REVIEWED_WITH_CAVEAT -> TrustClaim("audit", TrustClaim.Status.INFO,
                title = "the code that can read your message was reviewed, with a catch",
                detail = "teemoon's AI-assisted review found nothing set to copy your words in this exact setup, but someone with near.ai's operator access could change that.",
                jumpTitle = "see the proof", jumpTarget = "known code", jumpAtEveryday = true)
            EverydayAuditState.INCOMPLETE -> TrustClaim("audit", TrustClaim.Status.INFO,
                title = "not everything here has been reviewed yet",
                detail = "some of the software that can see your unlocked message hasn't been reviewed — a gap in the checking, not an all-clear.")
        }
    }
}
