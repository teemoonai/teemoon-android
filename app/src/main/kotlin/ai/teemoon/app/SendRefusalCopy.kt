// Ported from teemoon/Chat/SendRefusalCopy.swift (iOS port pending (1.3.2))
package ai.teemoon.app

import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.confidential.BlockFraming
import ai.teemoon.confidential.SendRefusal
import ai.teemoon.confidential.SendRefusal.Moment
import ai.teemoon.confidential.SendRefusal.Reason
import ai.teemoon.confidential.TrustScopeText

object SendRefusalCopy {
    const val CHECKS_CHANGED = "verification changed while preparing this message, so nothing was sent. send again to review it."
    const val CHECKS_CHANGED_MID_TURN = "end-to-end encryption unavailable"
    const val STILL_RUNNING = "verification is still running, so nothing was sent. try again in a moment."
    const val NO_SEAL = "end-to-end encryption couldn't be set up, so nothing was sent. try again. if it keeps happening, re-verify from the lock icon."
    const val COULDNT_CHECK = "teemoon couldn't finish its check, so nothing was sent. tap the lock icon to check again."
    const val ENGINE_BUSY = "another chat is still answering, so this wasn't sent. retry it when that one's done."

    fun blocked(framing: BlockFraming?): String = when (framing) {
        BlockFraming.CANNOT_RECHECK -> "${TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON} nothing was sent."
        BlockFraming.UNCONFIRMED -> TrustScopeText.UnboundRunning.POST_PREPARE_REFUSAL
        BlockFraming.CHECKING -> TrustScopeText.UnboundRunning.CHECKING_POST_PREPARE_REFUSAL
        BlockFraming.COULDNT_CHECK, null -> COULDNT_CHECK
        BlockFraming.FAILED -> "verification failed while preparing this message, so nothing was sent. re-verify from the lock icon."
    }

    fun chat(refusal: SendRefusal): String = chat(refusal.reason, refusal.moment)

    fun chat(reason: Reason, moment: Moment): String = when (moment) {
        Moment.BEFORE_FIRST -> beforeFirst(reason)
        Moment.BETWEEN_REQUESTS -> later(reason, place = ReplyMarkerCopy.CUT_SHORT, checks = CHECKS_CHANGED_MID_TURN)
        Moment.BEFORE_RETRY -> later(reason, place = BusyCopy.PLACE_CHANGED, checks = BusyCopy.CHECKS_CHANGED)
    }

    private fun beforeFirst(reason: Reason): String = when (reason) {
        Reason.MissingModel, Reason.ImagesNotSeen, Reason.PlaceChanged, Reason.HeldForSignature, Reason.NoLongerEncrypted -> HeldSendMachine.Copy.NOT_SENT
        Reason.EngineBusy -> ENGINE_BUSY
        Reason.NoSeal -> NO_SEAL
        Reason.ChecksChanged -> CHECKS_CHANGED
        Reason.StillRunning -> STILL_RUNNING
        Reason.KeyRejected -> COULDNT_CHECK
        is Reason.Blocked -> blocked(reason.framing)
        is Reason.HardFailure -> blocked(reason.framing)
    }

    private fun later(reason: Reason, place: String, checks: String): String = when (reason) {
        Reason.PlaceChanged -> place
        is Reason.HardFailure -> E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = reason.cause, framing = reason.framing).message
        Reason.KeyRejected -> TrustScopeText.KeyRejected.REASON
        Reason.MissingModel, Reason.ImagesNotSeen, Reason.EngineBusy, Reason.HeldForSignature, Reason.NoSeal, Reason.NoLongerEncrypted,
        Reason.ChecksChanged, Reason.StillRunning, is Reason.Blocked -> checks
    }
}
