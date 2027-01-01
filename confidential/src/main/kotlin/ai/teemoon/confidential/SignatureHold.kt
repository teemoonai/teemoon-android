// ports: teemoon/Confidential/SignatureHold.swift (iOS v1.3.2; SignatureHold, SignatureHoldState, SignatureHolds)
//        teemoon/Confidential/SignatureHoldCopy.swift (iOS v1.3.2)
// After a reply whose signature is wrong, nothing more goes to that place until near.ai has passed a new check and the person taps to
// send; after a second one, nothing goes at all. A verified reply clears the hold only if its signature is at least as strong as the
// failed one claims to be, and as the strongest already verified for the model since the app started: the gateway's can't clear an
// enclave's, and a failure relabelled as the gateway's can't lower the bar where enclaves have been signing. The key check made when a key is saved is never held: it carries none of the
// person's words. The states are conformance/vendor/signaturehold.json, kept in teemoon-ios, and its TLA+ SignatureHold.
// In memory only: an app start begins with a full check and no hold.
package ai.teemoon.confidential

/** One place is near.ai and a model, whichever setup names them and in whatever case the model's name is typed. */
data class SignatureHold(
    val phase: Phase,
    val cause: Cause,
    /** The signer a verified reply must be at least, to clear this ([SignatureHoldState.wrong]). */
    val needs: Signer = Signer.ENCLAVE,
    /** How many replies failed their check since the place was held: what the trust page counts while it is. */
    val replies: Int = 1,
) {
    /** Who signed, weakest first: the gateway's signature says less than the enclave's own. */
    enum class Signer {
        GATEWAY, ENCLAVE;

        companion object {
            /** Whose signature a failed one claims to be; null when its kind and its text's shape don't agree. Nobody verified it. */
            fun claimed(signature: TEEMessageSignature): Signer? = when (signature.kind) {
                TEEMessageSignature.Kind.GATEWAY -> GATEWAY.takeIf { signature.text.count { it == ':' } == 1 }
                TEEMessageSignature.Kind.PROVIDER_TEE -> ENCLAVE
                TEEMessageSignature.Kind.UNKNOWN -> null
            }
        }
    }

    /** What differed, as far as teemoon knows. */
    enum class Cause(val kit: String) {
        QUESTION_DIFFERS("questionDiffers"), REPLY_DIFFERS("replyDiffers"), BOTH_DIFFER("bothDiffer"), WRONG_SIGNER("wrongSigner"), BAD_SIGNATURE("badSignature")
    }

    enum class Phase(val kit: String) {
        /** The new check has not started: the place isn't the open one yet. */
        DUE("due"),
        CHECKING("checking"),
        /** A hard check of the new record failed. */
        FAILED("failed"),
        /** The check gave no answer. */
        UNFINISHED("unfinished"),
        /** The check passed: a tap releases one message. */
        PASSED("passed"),
        /** A second wrong signature with no verified reply between: no send is offered. */
        BLOCKED("blocked"),
    }

    enum class Check(val kit: String) { PASSED("passed"), FAILED("failed"), UNFINISHED("unfinished") }

    companion object {
        /** What a verdict says differed; null for one that is no mismatch. */
        fun cause(verification: ResponseVerification): Cause? = when (val reason = (verification as? ResponseVerification.Unverified)?.reason) {
            is ResponseVerification.UnverifiedReason.ContentMismatch -> when {
                reason.detail.startsWith("signed request hash") -> Cause.QUESTION_DIFFERS
                reason.detail.startsWith("signed response hash") -> Cause.REPLY_DIFFERS
                reason.detail.startsWith("signed request and response") -> Cause.BOTH_DIFFER
                else -> Cause.BAD_SIGNATURE
            }
            // `got` is the SDK's code for a signature that doesn't check, else the address of who signed
            is ResponseVerification.UnverifiedReason.SignatureMismatch -> if (reason.got.startsWith("signature.")) Cause.BAD_SIGNATURE else Cause.WRONG_SIGNER
            else -> null
        }

        /**
         * What the new check says, read once it ended. [askedAfter]: the record in hand was asked for after the mismatch. [policy]: the
         * send gate's own for that record. Only ALLOW passes: CONFIRM means a check couldn't be made.
         */
        fun check(askedAfter: Boolean, fetchFailed: Boolean, hardFailure: Boolean, pending: Boolean, policy: TrustSendPolicy, sealable: Boolean): Check = when {
            !askedAfter -> Check.UNFINISHED
            hardFailure -> Check.FAILED
            !fetchFailed && !pending && policy == TrustSendPolicy.ALLOW && sealable -> Check.PASSED
            else -> Check.UNFINISHED
        }
    }
}

/** One place's history with wrong signatures. [SignatureHolds] keeps one per place and guards it. */
class SignatureHoldState {
    var hold: SignatureHold? = null
        private set
    /** Wrong signatures at this place since the app started. A request carries the number it left under. */
    var wrongs = 0
        private set
    /** The strongest signer a reply of this place was verified by since the app started; null before the first. */
    var strongest: SignatureHold.Signer? = null
        private set

    fun wrong(cause: SignatureHold.Cause, signer: SignatureHold.Signer? = null) {
        wrongs += 1
        hold = SignatureHold(if (hold == null) SignatureHold.Phase.DUE else SignatureHold.Phase.BLOCKED, cause, signer ?: SignatureHold.Signer.ENCLAVE, (hold?.replies ?: 0) + 1)
    }

    /** A verified reply clears the place only if it left after the last wrong one, through the passed check. */
    fun verified(sentUnder: Int, by: SignatureHold.Signer) {
        val best = maxOf(by, strongest ?: by)
        strongest = best
        val held = hold ?: return
        // as strong as the failed one claimed to be, and as the strongest verified here, an earlier reply's arriving late included
        if (held.phase == SignatureHold.Phase.PASSED && sentUnder == wrongs && by >= maxOf(held.needs, best)) hold = null
    }

    /** True when a check is to be made now: the first one, or "check again". */
    fun checkStarted(): Boolean {
        val held = hold ?: return false
        if (held.phase !in setOf(SignatureHold.Phase.DUE, SignatureHold.Phase.FAILED, SignatureHold.Phase.UNFINISHED)) return false
        hold = held.copy(phase = SignatureHold.Phase.CHECKING)
        return true
    }

    fun checkEnded(check: SignatureHold.Check) {
        val held = hold?.takeIf { it.phase == SignatureHold.Phase.CHECKING } ?: return
        hold = held.copy(phase = when (check) {
            SignatureHold.Check.PASSED -> SignatureHold.Phase.PASSED
            SignatureHold.Check.FAILED -> SignatureHold.Phase.FAILED
            SignatureHold.Check.UNFINISHED -> SignatureHold.Phase.UNFINISHED
        })
    }

    /** The check was for a place that was left while it ran: made again on return. */
    fun checkAbandoned() {
        val held = hold?.takeIf { it.phase == SignatureHold.Phase.CHECKING } ?: return
        hold = held.copy(phase = SignatureHold.Phase.DUE)
    }

    /** The person's tap: what one turn carries to be let through. null unless the check passed. */
    fun release(): Int? = wrongs.takeIf { hold?.phase == SignatureHold.Phase.PASSED }

    /** Whether a request may leave. [ticket]: the turn's release, null for one nobody tapped for. */
    fun admits(ticket: Int?): Boolean = hold.let { it == null || (it.phase == SignatureHold.Phase.PASSED && ticket == wrongs) }
}

/**
 * The holds of every place, by model. One for the app. The chat transport asks it before each request to near.ai and tells it each
 * reply's verdict: no caller has a gate of its own. Safe from any thread.
 */
class SignatureHolds {
    private val places = HashMap<String, SignatureHoldState>()
    private fun key(model: String) = model.lowercase(java.util.Locale.ROOT)
    private val released = HashMap<String, Int>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(held: String?) -> Unit>()

    /** [listener] hears every change, with the model that was newly held when that is the change. Returns how to stop. */
    fun onChange(listener: (held: String?) -> Unit): () -> Unit { listeners += listener; return { listeners -= listener } }
    private fun changed(held: String? = null) = listeners.forEach { it(held) }

    private fun <T> state(model: String, read: SignatureHoldState.() -> T): T = synchronized(this) { places.getOrPut(key(model), ::SignatureHoldState).read() }

    fun hold(model: String): SignatureHold? = synchronized(this) { places[key(model)]?.hold }
    /** Read as a request leaves, and handed back with its reply's verdict. */
    fun wrongs(model: String): Int = synchronized(this) { places[key(model)]?.wrongs ?: 0 }
    fun admits(model: String, ticket: Int?): Boolean = synchronized(this) { places[key(model)]?.admits(ticket) ?: true }

    /** [claimed]: whose signature a failed one says it is ([SignatureHold.Signer.claimed]). */
    fun note(verification: ResponseVerification, model: String, sentUnder: Int, claimed: SignatureHold.Signer? = null) {
        val cause = SignatureHold.cause(verification)
        val reason = (verification as? ResponseVerification.Unverified)?.reason
        var held: String? = null
        when {
            cause != null -> synchronized(this) {
                val state = places.getOrPut(key(model), ::SignatureHoldState)
                state.wrong(cause, claimed); released.remove(key(model))
                if (state.hold?.phase == SignatureHold.Phase.DUE) held = model
            }
            verification is ResponseVerification.Verified -> state(model) { verified(sentUnder, SignatureHold.Signer.ENCLAVE) }
            reason is ResponseVerification.UnverifiedReason.GatewayTrustOnly -> state(model) { verified(sentUnder, SignatureHold.Signer.GATEWAY) }
            else -> return
        }
        changed(held)
    }

    fun checkStarted(model: String): Boolean = state(model) { checkStarted() }.also { if (it) changed() }
    fun checkEnded(model: String, check: SignatureHold.Check) { state(model) { checkEnded(check) }; changed() }
    fun checkAbandoned(model: String) { state(model) { checkAbandoned() }; changed() }

    /** The card's "send". The turn it starts takes the release; nothing else may. */
    fun release(model: String) {
        synchronized(this) { places[key(model)]?.release()?.let { released[key(model)] = it } ?: released.remove(key(model)) }
        changed()
    }
    fun takeRelease(model: String): Int? = synchronized(this) { released.remove(key(model)) }
    /** Taken back unused: the person said no to a question, or left the place. A release is for the message in hand. */
    fun revokeReleases() { synchronized(this) { released.clear() }; changed() }
    /** Tapped, and no turn has taken it yet. */
    fun hasRelease(model: String): Boolean = synchronized(this) { released[key(model)] != null && released[key(model)] == places[key(model)]?.wrongs }

    /** Tests only: the app's holds end with its process. */
    fun forgetAll() { synchronized(this) { places.clear(); released.clear() }; changed() }

    companion object { val shared = SignatureHolds() }
}

/** The approved words, equal to conformance/vendor/signaturehold.json's `words` (a test holds them): change both or neither. */
object SignatureHoldCopy {
    const val TITLE = "a reply failed its signature check"
    private const val DEVICE = "phone"

    fun cause(cause: SignatureHold.Cause): String = when (cause) {
        SignatureHold.Cause.REPLY_DIFFERS -> "the signature near.ai sent doesn't match the reply that reached this $DEVICE."
        SignatureHold.Cause.QUESTION_DIFFERS -> "the signature near.ai sent doesn't match the message this $DEVICE sent."
        SignatureHold.Cause.BOTH_DIFFER -> "the signature near.ai sent matches neither your message nor the reply."
        SignatureHold.Cause.WRONG_SIGNER -> "the reply was signed by a key teemoon didn't find in any enclave it checked."
        SignatureHold.Cause.BAD_SIGNATURE -> "the signature on the reply doesn't check out."
    }

    const val WHY = "something may have been changed on the way, or near.ai or teemoon made a mistake. teemoon can't tell which, so it paused sending to this model."

    /** The line for where the hold stands. A check not yet started reads as one under way. */
    fun state(phase: SignatureHold.Phase): String = when (phase) {
        SignatureHold.Phase.DUE, SignatureHold.Phase.CHECKING -> "checking near.ai's secure enclaves again."
        SignatureHold.Phase.PASSED -> "near.ai passed a new check. that doesn't explain the reply."
        SignatureHold.Phase.FAILED -> "the new check failed. sending stays blocked."
        SignatureHold.Phase.UNFINISHED -> "the new check didn't finish. sending stays blocked."
        SignatureHold.Phase.BLOCKED -> "a second reply failed its signature check. teemoon stopped sending to this model."
    }

    /** The states whose card says why. Not [SignatureHold.Phase.BLOCKED]: "paused" would stand beside "stopped". */
    val PHASES_WITH_WHY: Set<SignatureHold.Phase> = SignatureHold.Phase.entries.toSet() - SignatureHold.Phase.BLOCKED

    /**
     * The card's paragraphs under where it stands, an empty line between them: what differed, then why. Where it stands goes first, on its
     * own ([state]): it changes, and must be on screen at the largest text.
     */
    fun detail(hold: SignatureHold): String = cause(hold.cause) + if (hold.phase in PHASES_WITH_WHY) "\n\n$WHY" else ""

    const val SEND = "send"
    const val DONT_SEND = "don't send"
    const val CHECK_AGAIN = "check again"
    const val CHANGE_MODEL = "change model"
    /** The lock and the hero while a place is held. */
    const val LOCK = "sending blocked"
    /** A request refused while its place is held: the failed turn's line. */
    const val REFUSED = "not sent. a reply from this model failed its signature check. open teemoon."
    /** The same between two requests of a turn that had already begun, where "not sent" would be untrue. */
    const val STOPPED = TITLE
}
