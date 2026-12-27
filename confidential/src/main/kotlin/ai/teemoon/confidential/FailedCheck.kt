// android-only for now: Android leads this slice (1.2.2, #131; the maintainer's call, 2026-12-17). iOS port pending (1.2.2).
// The kinds, the eight everyday sentences and the two kind rules are iOS's (teemoon/Confidential/VerifyFailure.swift, iOS port pending
// (1.2.2)): one reason table on both platforms. Change a sentence there and here together, never here alone.
// Display only. Nothing here is read by the send gate: `e2eeDegradedReason`, `sendPolicy` and the confirmation key are untouched,
// and ReverifyAttemptTest.theGateReadsNothingOfTheAttempt holds the gate still across an attempt.
package ai.teemoon.confidential

import java.time.Instant

/**
 * The one check a held send names (iOS VerifyFailure.Kind, the same nineteen in the same order). The everyday trust page reads
 * [CheckFailure.plain] in two places, the header and the step under "your message", so the two can never name different checks (#131:
 * the header said a listed enclave failed while the step said the model's key wasn't available).
 *
 * [sentence] is the everyday sentence, final for 1.2.2 (the maintainer's wording, 2026-12-17): each claims only what the failed
 * check shows, and none says who is at fault. null: the ask's line is already one plain sentence, and it is shown as it is. Expected
 * and seen values stay in the expert view.
 */
enum class FailedCheck(val sentence: String?) {
    NEAR_UNREACHABLE("couldn't reach near.ai to check this model."),
    NODE_REFUSED("near.ai's enclave for this model turned the check away."),
    NODE_MISROUTED("near.ai answered the check for a different model."),
    NO_HOST(null),
    KEY_REJECTED(null),
    LIST_NOT_LOADED(null),
    LISTED_QUOTE("an enclave on near.ai's list for this model failed its hardware check."),
    LISTED_ENCLAVE(null),
    READ_QUOTE("this model's enclave failed its hardware check."),
    CODE_MISMATCH("what this model's enclave runs doesn't match its own record."),
    NOT_LISTED(null),
    GPU_EVIDENCE("the GPU evidence near.ai sent failed NVIDIA's check."),
    GATEWAY_CERTIFICATE(null),
    NODE_CERTIFICATE(null),
    NONCE("the enclave's answer wasn't made for this check, so it may be a replay."),
    KEY_NOT_BOUND(null),
    KEY_UNAVAILABLE(null),
    /** A check that couldn't run (a third party didn't answer, or it failed inside teemoon): the line says which. */
    CHECK_UNFINISHED(null),
    /** The last send's own seal failure; the line is the sender's. */
    SEND_FAILED(null);

    /**
     * The check never came to an answer: nobody answered it, the answer was for something else, near.ai's list didn't load, or it
     * couldn't run. Nothing was found wrong and nothing was confirmed. The paused header read this until the final round of 1.2.2;
     * its ending now follows the question alone (TrustVerdict.PAUSED_UNFINISHED_TAIL: no send row, whatever the check), and nothing
     * in the app reads this any more. Kept as the kind rule it is (TrustVerdictTest holds the five); iOS port pending (1.2.2).
     */
    val unfinished: Boolean get() = this == NEAR_UNREACHABLE || this == NODE_REFUSED || this == NODE_MISROUTED || this == LIST_NOT_LOADED || this == CHECK_UNFINISHED

    companion object {
        /**
         * Final, 1.2.2 (the maintainer's wording, 2026-12-17): the everyday code step when the running code has no trace to public source (iOS VerifyFailure.codeNotTraced).
         * Never in the header: the headline does not speak for the code check.
         */
        const val CODE_NOT_TRACED = "the running code couldn't be traced to public source."

        /** The ask's line for no record, a stale one, and a GPU-node leg that gave no report: one line, three kinds (sendgate readNodeRule). */
        const val UNREACHED_LINE = "couldn't reach the attestation server."

        /** The GPU-node leg gave no report: the kind it kept picks the sentence (iOS kind(gpuLeg:)). The ask's line is one for all three. */
        fun ofGpuLeg(failure: GpuLegFailure?): FailedCheck = when (failure) {
            is GpuLegFailure.Rejected -> NODE_REFUSED
            GpuLegFailure.Misrouted -> NODE_MISROUTED
            GpuLegFailure.Unreachable, null -> NEAR_UNREACHABLE
        }

        /** One listed entry's mismatch, on the read enclave's own entry ([read]) or on another's (iOS kind(candidates:), its switch). */
        fun ofListed(why: ModelCandidates.Why, read: Boolean): FailedCheck = when (why) {
            ModelCandidates.Why.QUOTE_INVALID, ModelCandidates.Why.QUOTE_POLICY -> if (read) READ_QUOTE else LISTED_QUOTE
            ModelCandidates.Why.KEY_NOT_IN_QUOTE, ModelCandidates.Why.KEY_DIFFERS -> if (read) KEY_NOT_BOUND else LISTED_ENCLAVE
            ModelCandidates.Why.NONCE -> if (read) NONCE else LISTED_ENCLAVE
            ModelCandidates.Why.MR_CONFIG, ModelCandidates.Why.BOOT_LOG -> if (read) CODE_MISMATCH else LISTED_ENCLAVE
            // no quote and no report this build reads: such an entry names no instance, so it is the list's either way (#130)
            ModelCandidates.Why.KEY_PROVIDER_DIFFERS, ModelCandidates.Why.NO_QUOTE -> LISTED_ENCLAVE
            // AMD SEV-SNP (#130): AMD's key server gave no answer, or the processor is one teemoon has no firmware floor for. The check
            // couldn't run; the line says which. It still blocks: the kind is what the page says, never what the gate does.
            ModelCandidates.Why.HARDWARE_UNREACHABLE, ModelCandidates.Why.UNKNOWN_CPU, ModelCandidates.Why.LOCAL_FAULT, ModelCandidates.Why.ENGINE_UNAVAILABLE,
            ModelCandidates.Why.REVOCATION_UNCHECKED, ModelCandidates.Why.COLLATERAL_UNUSABLE, ModelCandidates.Why.HARDWARE_BUSY -> CHECK_UNFINISHED
        }

        /** The first listed entry that failed [ModelCandidates.check], as [AttestationRecord.candidatesReason] picks it (iOS kind(candidates:)). */
        fun ofCandidates(record: AttestationRecord): FailedCheck {
            val bad = ModelCandidates.instances(record.modelCandidates?.enclaves ?: emptyList()).firstOrNull { it.result != ModelCandidates.Result.Clean }
            val mismatch = bad?.result as? ModelCandidates.Result.Mismatch ?: return LISTED_ENCLAVE
            return ofListed(mismatch.why, read = record.isReadInstance(bad.instanceID))
        }

        /**
         * The kit vectors' map (FailedCheckTest holds every sendgate `reasonLine` to a kind): never the gate's, which types each line where
         * it chooses it ([ConfidentialSession.e2eeDegradedBlock]). The kind for a reason line that names one check, keyed on the lines' own constants where
         * they have one. null: the line isn't the gate's own, so it is the sender's ([SEND_FAILED]). [UNREACHED_LINE] and the listed-enclave
         * line stand for more than one kind and are narrowed off the record ([ConfidentialSession.checkFailure]); here they give their
         * widest kind. FailedCheckTest holds every `reasonLine` in the vendored sendgate kit to a kind.
         */
        fun ofLine(line: String): FailedCheck? = when (line) {
            UNREACHED_LINE -> NEAR_UNREACHABLE
            "near.ai lists no confidential host for this model yet." -> NO_HOST
            TrustScopeText.KeyRejected.REASON -> KEY_REJECTED
            ListedEnclaveReason.LIST_FAILED -> LIST_NOT_LOADED
            ListedEnclaveReason.ENCLAVE_FAILED, ListedEnclaveReason.BOOT_LOG, ListedEnclaveReason.OTHER_KEY, ListedEnclaveReason.OTHER_KEY_SERVICE,
            // the key-service split among AMD reports (#130, the maintainer's wording 2026-12-17): its own line, the same kind as before it had one
            ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE,
            ListedEnclaveReason.NO_TDX_QUOTE -> LISTED_ENCLAVE
            // AMD SEV-SNP (#130). A report AMD's chain refuses is a failed hardware quote: the read enclave's here, and a listed entry's is
            // read off the record ([ConfidentialSession.checkFailure]). iOS port pending (1.2.2).
            ListedEnclaveReason.AMD_REPORT_FAILED -> READ_QUOTE
            ListedEnclaveReason.AMD_UNREACHABLE, ListedEnclaveReason.AMD_UNKNOWN_CPU -> CHECK_UNFINISHED
            // near.ai's verifier could not run on this phone (#137 round 2): a check that couldn't run, said as a fault here (drafts)
            ListedEnclaveReason.AMD_LOCAL_FAULT, ConfidentialSession.DCAP_LOCAL_FAULT -> CHECK_UNFINISHED
            // near.ai's verifier cannot run on this phone at all (#137 §11; draft line): a check that couldn't run
            ListedEnclaveReason.ENGINE_UNAVAILABLE -> CHECK_UNFINISHED
            // AMD's revocation list outside its window after a fresh fetch (round 4): a check that couldn't finish (draft line)
            ListedEnclaveReason.AMD_CRL_STALE -> CHECK_UNFINISHED
            // a revocation list (Intel's, or AMD's) or AMD's certificates that couldn't be used: checks that couldn't finish (draft lines,
            // security review of #137, 2026-12-19)
            ConfidentialSession.INTEL_CRL_STALE, ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE -> CHECK_UNFINISHED
            // AMD's key server rate-limiting the chip's certificate (#155): a check that couldn't finish yet
            ListedEnclaveReason.AMD_BUSY -> CHECK_UNFINISHED
            ReadEnclaveReason.NOT_LISTED -> NOT_LISTED
            ReadEnclaveReason.DCAP, ReadEnclaveReason.QUOTE_FAILED -> READ_QUOTE
            // the read enclave's code against its own record: the manifest, its boot log, its action log, its recipe
            ReadEnclaveReason.CODE, NearTrustScope.BOOT_LOG_BROKEN, NearTrustScope.ACTION_LOG_BROKEN,
            NearTrustScope.RECIPE_UNVERIFIED -> CODE_MISMATCH
            // backlog #108 beside #131 (1.2.2; iOS port pending (1.2.2)): a running file that doesn't match a log no hardware confirms, or one whose
            // log's check is still out. The line is the one wording every surface shows for that block (ConfidentialSession.blockFraming), so
            // the kind must be one with no sentence of its own: CODE_MISMATCH's would say "doesn't match its own record", the claim an
            // unconfirmed block may not make. Until #108 the unbound form of the recipe line stood here as CODE_MISMATCH.
            // The can't-recheck line is the same kind (iOS names this no-sentence kind runningUnconfirmed; the display is the same).
            TrustScopeText.UnboundRunning.REASON, TrustScopeText.UnboundRunning.CHECKING_REASON,
            TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON -> CHECK_UNFINISHED
            "NVIDIA GPU attestation failed verification." -> GPU_EVIDENCE
            // the gateway's own evidence. Its boot log has no kind on iOS's list; no sentence is claimed for it, its line is shown
            GatewayTLSBinding.REASON_LINE, GatewayBootLog.REASON_LINE -> GATEWAY_CERTIFICATE
            "the model node's tls certificate doesn't match its attestation." -> NODE_CERTIFICATE
            ReadEnclaveReason.NONCE -> NONCE
            ReadEnclaveReason.KEY_NOT_BOUND -> KEY_NOT_BOUND
            "the model's encryption key is unavailable." -> KEY_UNAVAILABLE
            // a check that couldn't run: someone didn't answer or didn't send what it needs, or it broke inside teemoon. A boot record
            // near.ai didn't send is one of these, never a mismatch
            ConfidentialSession.INTEL_UNREACHABLE, ConfidentialSession.VERIFIER_ERROR, ConfidentialSession.VERIFIER_BROKE,
            NrasVerification.EVIDENCE_ABSENT, NrasVerification.UNREACHABLE,
            GatewayNoEvidence.REASON_LINE, "teemoon couldn't check the model node's tls certificate (unreachable).",
            KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.UNFINISHED), TrustScopeText.BOOT_RECORD_MISSING_BANNER,
            ConfidentialSession.TIER_REASON -> CHECK_UNFINISHED
            else -> null
        }
    }
}

/**
 * One failed check (iOS VerifyFailure): its kind, and the send ask's line for it ([line], the sendgate kit's reasonLine: never reworded
 * for the trust page; the alert and the expert view show it). [plain] is the everyday sentence, header and step alike.
 */
data class CheckFailure(val check: FailedCheck, val line: String,
    /** The everyday sentence of the SDK's error behind this failure, where it says more than the kind's ([TrustPageErrors.said]). Set only for the trust page: never read it in a gate. */
    val said: String? = null) {
    val plain: String get() = said ?: check.sentence ?: line
    /** Something was found against the enclaves or the send, unlike a check that never came to an answer. */
    val isEvidence: Boolean get() = !check.unfinished && check !in setOf(FailedCheck.NO_HOST, FailedCheck.KEY_REJECTED, FailedCheck.KEY_UNAVAILABLE)
}

/**
 * The session's failed check, or null when the gate names nothing (nothing failed, or nothing is known yet). The line and its kind are
 * chosen together, in the gate's own order, where the line is chosen ([ConfidentialSession.e2eeDegradedBlock]; security review of #137,
 * 2026-12-19): no kind is read back off the copy. Until then the kind was matched from the line ([FailedCheck.ofLine]), with the
 * unreached and listed-enclave lines narrowed off the record afterwards.
 */
fun ConfidentialSession.checkFailure(): CheckFailure? = e2eeDegradedBlock

/**
 * A user re-verify that ended: when its fetch ended, and what had failed when it was asked ([before]; null when nothing had). Display
 * only, per provider and model, in memory. The trust page's status line compares [before] with the failure now, so a repeat failure
 * reads differently from the first one ([ReverifyStatus]).
 */
data class ReverifyAttempt(val endedAt: Instant, val before: CheckFailure?)

/**
 * The trust page's status line around a re-verify, as data (the view formats only the clock time, in the device's own format).
 * The words are final (the maintainer's wording, 2026-12-17).
 */
sealed interface ReverifyStatus {
    /** A user re-verify's fetch is running. */
    data object Checking : ReverifyStatus
    /** A user re-verify ended and a check still fails: [reason] is null when it is the same kind of failure as before, else the new one's sentence without its full stop. */
    data class Tried(val at: Instant, val reason: String?) : ReverifyStatus

    companion object {
        const val CHECKING = "checking again…"
        const val SAME_RESULT = "same result"

        /** "tried again 09:12 · same result", or "tried again 09:12 · <the new reason>". [time] is [Tried.at] in the device's format. */
        fun line(status: Tried, time: String): String = "tried again $time · ${status.reason ?: SAME_RESULT}"

        /**
         * What the status line shows. [reverifying] wins; then a finished attempt, but only while a check still fails and the verdict
         * has settled ([verifying] false): a re-verify that passed leaves the ordinary "checked just now" line, with no attempt on it.
         */
        fun of(reverifying: Boolean, verifying: Boolean, attempt: ReverifyAttempt?, now: CheckFailure?): ReverifyStatus? = when {
            reverifying -> Checking
            attempt == null || verifying || now == null -> null
            // the same KIND is the same result (iOS ReverifyStatus.line): [now] is read when the line is drawn, never stored at the tap
            else -> Tried(attempt.endedAt, if (now.check == attempt.before?.check) null else trimmed(now.plain))
        }

        /** A sentence inside the status line carries no full stop. */
        fun trimmed(sentence: String): String = sentence.removeSuffix(".")
    }
}
