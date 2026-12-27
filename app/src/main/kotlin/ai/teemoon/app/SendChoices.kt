// kit sendgate 0.9.13 (round 5 M3, M4, `ask: cannotRecheck`): follows teemoon/Presentation/SendChoices.swift as the iOS round-5 diff gives it (iOS port pending (1.2.2), so no port sha is claimed): E2EEAsk.make words BlockFraming.CANNOT_RECHECK — iOS's title, the kit's line, don't send only.
// backlog #108 round 4 (kit sendgate 0.9.11 `ask: unavailable`, tier-downgrade/known-mismatch): E2EEAsk.make(standingBlock), as handoff/108/108-android.md describes iOS; the Swift was not read here.
// backlog #108 round 3 (kit sendgate 0.9.10 `ask`: failed | unconfirmed | checking): follows teemoon/Presentation/SendChoices.swift at the iOS repo, an earlier commit AS handoff/108/108-android.md
//        DESCRIBES IT; the Swift was not read here. E2EEAsk.make reads the session's one value, blockFraming; the checking ask. DRAFT wording. No port sha is claimed (ports.json note).
// backlog #108 (1.2.2, kit sendgate 0.9.9 `ask: unconfirmed`): follows teemoon/Presentation/SendChoices.swift at the iOS repo, an earlier commit AS handoff/108-android.md DESCRIBES IT; the Swift was
//        not read here. A block whose only evidence is an unbound log's running mismatch asks "can't confirm what's running", retry check or don't send. DRAFT wording. No port sha is claimed: ports.json carries this as a note until the Swift at 901bed6 is read and the pair is bumped.
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; backlog #11: E2EEAsk.make's readNodeUnreached, the unavailable ask with retry check or don't send; UNAVAILABLE_TITLE)
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; sendgate 0.9.3, the maintainer 2026-12-04 "Remove it": a hard break and the no-key ask offer retry check or don't send; "send without encryption" stays only on the tier-downgrade ask)
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; 1.1.2: the provenance asks are gone; a failed list is no sealed send, so retry or don't send; E2EEAsk.make drops provenanceUnchecked and provenanceBlocked)
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; 1.1.1 audit integ read item 6: E2EEAsk.make: tier-unchecked before provenance-unchecked and only when softButSealed (tierGaveUp is deadlinePassed))
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; the maintainer 2026-11-20: A8 says retry check)
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; 1.1.1 audit A8: the failed-list ask (listFailed title, message, choices) and E2EEAsk.make's enclaveListFailed)
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0; 1.1.1 audit A9: the can't-seal message)
// ports: teemoon/Presentation/SendChoices.swift (iOS v1.3.0); E2EEAsk and the provenance questions (iOS v1.3.0; S30)
//        teemoon/Confidential/TierDowngrade.swift (iOS v1.3.0; the tier-downgrade sheet; ChatView.e2eeAsk's first line)
//
// The three-way questions, in order, the way out last. Shown as action sheets on iOS and bottom sheets on Android
// (UI audit, pm 2026-10-25; AlertFor draws three actions as a sheet); SendChoicesTest pins the order and the words.
package ai.teemoon.app

sealed interface E2EESendChoice {
    data object RetryVerification : E2EESendChoice
    data class SendAnyway(val stillEncrypted: Boolean) : E2EESendChoice
    /**
     * A plain row that keeps the draft. iOS 26.5 hid its role-.cancel button when the sheet became a popover, leaving
     * an unlabelled tap outside as the only safe exit (the maintainer via pm, 2026-10-30); both platforms now name the way out.
     */
    data object DontSend : E2EESendChoice
    /** The hardware isn't confirmed but the seal holds (near-send-gate-rule, the maintainer 2026-11-06; iOS sendSealedUnconfirmed). */
    data object SendSealedUnconfirmed : E2EESendChoice
    /** The still-checking question's way out: keeps the draft, sends nothing. */
    data object Wait : E2EESendChoice
    /** near.ai rejected the key (1.1.2): opens the setup's key form. Nothing is sent; there is no retry with the same key. */
    data object FixKey : E2EESendChoice

    val label: String get() = when (this) {
        RetryVerification -> "retry check"
        // 1.1.2: no ask offers a still-encrypted send now (the provenance asks are gone), so "send anyway (still encrypted)" has no caller; the flag stays as iOS's
        is SendAnyway -> "send without encryption"
        DontSend -> "don't send"
        SendSealedUnconfirmed -> "send anyway"
        Wait -> "wait"
        FixKey -> ai.teemoon.confidential.TrustScopeText.KeyRejected.FIX_KEY
    }

    /** Red: the message leaves without the seal. Only the tier-downgrade ask offers it (0.9.3). The still-encrypted provenance-only send stays plain. */
    val isDestructive: Boolean get() = this == SendAnyway(stillEncrypted = false)

    companion object {
        /**
         * A hard break, or no verified key (ConfidentialSession's mustRefuseUnsealedSend): nothing can be sent, so never "send without
         * encryption" (iOS retryOrDontSend, 3c6a29a4). A getter, as STILL_CHECKING is.
         */
        val RETRY_OR_DONT_SEND: List<E2EESendChoice> get() = listOf(RetryVerification, DontSend)

        /** near-send-gate-words (the maintainer 2026-11-06): a soft state, or a check still running, in which the send stays sealed. */
        // 1.1.1 audit integ read, item 6: a getter, not a field. A field list built in the interface's static init holds null for a data object
        // whose own init started it (the first touch of SendSealedUnconfirmed, which the tier ask now makes first), and the sheet drew a null row.
        val STILL_CHECKING: List<E2EESendChoice> get() = listOf(SendSealedUnconfirmed, Wait)
        const val STILL_CHECKING_TITLE = "still checking near.ai's hardware"
        const val STILL_CHECKING_MESSAGE = "some checks haven't finished. if you send now, your message is locked to the model's key, but the hardware behind that key isn't confirmed yet."

        /** Approved 2026-12-26, the iPhone's words: near.ai is being asked and there is no record yet, so no key and no "send anyway". */
        const val NO_RECORD_YET_MESSAGE = "checks haven't finished, so nothing was sent. try again in a moment."

        /** A failed list is no sealed send (1.1.2), so no "send anyway" and no "wait" (iOS). */
        const val LIST_FAILED_TITLE = "couldn't load near.ai's enclave list"
        /** Title and body approved 2026-12-26. */
        const val LIST_FAILED_MESSAGE = "teemoon couldn't load near.ai's list to check the other secure enclaves holding this key. nothing was sent. retry to ask near.ai again."
        val LIST_FAILED: List<E2EESendChoice> get() = RETRY_OR_DONT_SEND

        const val UNAVAILABLE_TITLE = "couldn't lock this message"
        /** the maintainer's text, exact. The degrade's cause is not repeated here: the trust sheet names it (TrustVerdict). */
        const val UNAVAILABLE_MESSAGE = "teemoon couldn't lock this message to the model's key. nothing was sent."

        /** [cause] is the session's degrade reason; only a hard break names it — and states the policy, since there is no bypass. */
        fun message(hardFailure: Boolean, cause: String?): String {
            if (!hardFailure) return UNAVAILABLE_MESSAGE
            val named = cause ?: "end-to-end encryption couldn't be set up for this provider."
            return "$named the secure enclave may have been tampered with, or the connection intercepted. sending is blocked until this check passes."
        }
    }
}

/** The question the send gate shows, chosen in one place so the screen only lays it out (iOS E2EEAsk (iOS v1.3.0)). */
data class E2EEAsk(val title: String, val message: String, val choices: List<E2EESendChoice>) {
    /** Whether a row of this question sends the message (sealed or not): the trust header reads it (TrustVerdict.Input.sendOffered, 1.2.2). */
    val offersSend: Boolean get() = choices.any { it is E2EESendChoice.SendAnyway || it == E2EESendChoice.SendSealedUnconfirmed }
    companion object {
        /**
         * near.ai's tier list never came within the deadline (ConfidentialSession.tierGaveUp; iOS verify-deadline; the maintainer
         * approved the verify card 2026-11-14): nothing reloads it, so no "wait".
         */
        const val TIER_GAVE_UP_TITLE = "couldn't check near.ai's hardware"

        /**
         * Item 1 (iOS, approved 2026-11-18): the sheet for a near.ai model once sent sealed that now reads plain. The words are
         * the session's ([TierDowngrade]); "send without encryption" is the destructive row, "don't send" leaves the model armed.
         */
        fun tierDowngrade(ask: ai.teemoon.confidential.TierDowngradeAsk) =
            E2EEAsk(ask.title, ask.message, listOf(E2EESendChoice.SendAnyway(stillEncrypted = false), E2EESendChoice.DontSend))

        /**
         * Rule 7 (iOS, 1.2.0; approved 2026-11-18, card gateway-no-evidence-ask v2): [send anyway | don't send]. "send anyway"
         * still seals (the model key is proven); only the connection is unpinned. The words are the session's ([ai.teemoon.confidential.GatewayNoEvidence]).
         */
        fun gatewayUnchecked(ask: ai.teemoon.confidential.TierDowngradeAsk) =
            E2EEAsk(ask.title, ask.message, listOf(E2EESendChoice.SendSealedUnconfirmed, E2EESendChoice.DontSend))

        /**
         * Approved 2026-12-26, the iPhone's words (kit sendgate 0.9.14 endedAskRule): the question once the checks ended without confirming the hardware, for a waiting
         * message and a fresh tap alike. That end's own line, then what "send anyway" would do. There is nothing left to wait for.
         */
        fun ended(cause: String) = E2EEAsk(TIER_GAVE_UP_TITLE, "$cause if you send now, your message is locked to the model's key, but the hardware behind that key isn't confirmed.",
            listOf(E2EESendChoice.SendSealedUnconfirmed, E2EESendChoice.DontSend))

        /**
         * [pendingAsk]: the kind still pending when the settle timeout asked, null when no pending ask is up. [enclaveListFailed]
         * (ConfidentialSession.enclaveListFailedAsks) outranks every soft ask, since nothing may send (1.1.2); [keyRejected]
         * (ConfidentialSession.keyRejectedAsks) outranks it. [readNodeUnreached] (ConfidentialSession.readNodeUnreachedAsks): nothing may send,
         * so never a still-checking ask (backlog #11, iOS). [framing] (ConfidentialSession.blockFraming, backlog #108 round 3, kit
         * sendgate 0.9.10 `ask`): how a hard block is worded, the same value the title chip, the hero and the refusal after prepare read.
         * UNCONFIRMED: the block's only evidence is a running file that doesn't match a log no hardware confirms; the title and body say so,
         * never "verification failed" and never tampering. CHECKING: the same while the read scope is in flight; the still-checking title and
         * no claim about the log either way. Both are still a block: retry check or don't send, never send anyway. FAILED or null is
         * the verification-failed ask. The words are the session's ([ai.teemoon.confidential.TrustScopeText.UnboundRunning]).
         * CANNOT_RECHECK (kit sendgate 0.9.13): see the first line of the body.
         */
        fun make(hardFailure: Boolean, pendingAsk: ai.teemoon.confidential.ConfidentialSession.PendingKind?,
                 softButSealed: Boolean, cause: String?, tierGaveUp: Boolean = false, enclaveListFailed: Boolean = false, keyRejected: Boolean = false,
                 readNodeUnreached: Boolean = false, framing: ai.teemoon.confidential.BlockFraming? = null,
                 /** No check is still out (ConfidentialSession.sendPending), so nothing is "still checking" ([ended]). */
                 checksEnded: Boolean = false,
                 /** near.ai is being asked and nothing has come (ConfidentialSession.noRecordYet): still checking, never "unavailable", and never a send. */
                 noRecordYet: Boolean = false): E2EEAsk {
            // Kit sendgate 0.9.13 (round 5 M3, M4; `ask: cannotRecheck`; iOS E2EEAsk.make): near.ai's tier list demoted the model while a
            // mismatch already found stands, whether or not it was ever sent to sealed. Nothing is sent, plain included. No comparison
            // can run for a demoted model, so there is no "retry check" (it would do nothing): don't send only, never "send
            // without encryption". The body is the kit's line, which names the way out. At 0.9.11 this was the unavailable ask with retry.
            // iOS's title and line, approved 2026-12-26.
            if (hardFailure && framing == ai.teemoon.confidential.BlockFraming.CANNOT_RECHECK) return E2EEAsk(ai.teemoon.confidential.TrustScopeText.UnboundRunning.CANNOT_RECHECK_TITLE,
                cause ?: ai.teemoon.confidential.TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON, listOf(E2EESendChoice.DontSend))
            if (hardFailure && framing == ai.teemoon.confidential.BlockFraming.UNCONFIRMED) return E2EEAsk(ai.teemoon.confidential.TrustScopeText.UnboundRunning.ASK_TITLE,
                ai.teemoon.confidential.TrustScopeText.UnboundRunning.ASK_MESSAGE, E2EESendChoice.RETRY_OR_DONT_SEND)
            if (hardFailure && framing == ai.teemoon.confidential.BlockFraming.CHECKING) return E2EEAsk(ai.teemoon.confidential.TrustScopeText.UnboundRunning.CHECKING_TITLE,
                ai.teemoon.confidential.TrustScopeText.UnboundRunning.CHECKING_MESSAGE, E2EESendChoice.RETRY_OR_DONT_SEND)
            // nothing was found against the enclaves: the cause, and never "verification failed" or tampering (2026-12-24). Still a block, with no send anyway
            if (hardFailure && framing == ai.teemoon.confidential.BlockFraming.COULDNT_CHECK && cause != null) return E2EEAsk(ai.teemoon.confidential.TrustVerdict.COULDNT_CHECK_CAPTION,
                "${ai.teemoon.confidential.TrustVerdict.couldntCheck(cause)} ${ai.teemoon.confidential.TrustScopeText.UnboundRunning.HERO_TAIL}", E2EESendChoice.RETRY_OR_DONT_SEND)
            // near.ai rejected the key (1.1.2, ConfidentialSession.keyRejectedAsks): before the list's ask, whose retry asks with the same key
            if (!hardFailure && keyRejected) return E2EEAsk(ai.teemoon.confidential.TrustScopeText.KeyRejected.ASK_TITLE,
                ai.teemoon.confidential.TrustScopeText.KeyRejected.ASK_MESSAGE, listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend))
            if (!hardFailure && enclaveListFailed)
                return E2EEAsk(E2EESendChoice.LIST_FAILED_TITLE, E2EESendChoice.LIST_FAILED_MESSAGE, E2EESendChoice.LIST_FAILED)
            if (!hardFailure && readNodeUnreached)
                return E2EEAsk(E2EESendChoice.UNAVAILABLE_TITLE, E2EESendChoice.UNAVAILABLE_MESSAGE, E2EESendChoice.RETRY_OR_DONT_SEND)
            if (!hardFailure && noRecordYet) return E2EEAsk(E2EESendChoice.STILL_CHECKING_TITLE, E2EESendChoice.NO_RECORD_YET_MESSAGE, E2EESendChoice.RETRY_OR_DONT_SEND)
            // 1.1.1 audit integ read, item 6 (iOS SendChoices.swift (iOS v1.3.0) E2EEAsk.make; tierGaveUp is iOS's deadlinePassed): the tier ask
            // needs a send that would still go out sealed (softButSealed)
            if (!hardFailure && pendingAsk == null && tierGaveUp && softButSealed)
                return E2EEAsk(TIER_GAVE_UP_TITLE, ai.teemoon.confidential.ConfidentialSession.TIER_REASON, listOf(E2EESendChoice.SendSealedUnconfirmed, E2EESendChoice.DontSend))
            if (!hardFailure && pendingAsk == null && checksEnded && softButSealed && cause != null) return ended(cause)
            if (!hardFailure && (pendingAsk != null || softButSealed))
                return E2EEAsk(E2EESendChoice.STILL_CHECKING_TITLE, E2EESendChoice.STILL_CHECKING_MESSAGE, E2EESendChoice.STILL_CHECKING)
            val title = if (hardFailure) ai.teemoon.confidential.TrustVerdict.HARD_BLOCK_CAPTION else E2EESendChoice.UNAVAILABLE_TITLE
            return E2EEAsk(title, E2EESendChoice.message(hardFailure, cause), E2EESendChoice.RETRY_OR_DONT_SEND)
        }
    }
}

enum class CellularDownloadChoice(val label: String) {
    DOWNLOAD_NOW("download now"), WAIT_FOR_WIFI("wait for wi-fi"), NOT_NOW("not now"),
}
