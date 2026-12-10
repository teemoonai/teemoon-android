// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.2.0; refetchBeforeAsk, GateRefetch, refetchingBeforeAsk), teemoon/Views/Chat/ChatView.swift (iOS v1.2.0)
//        (presentSend's again, generate(reread:), retry(reread:)): the composer's confirm/block tap asks near.ai again before its ask
//        (sendgate.json sendRefetchRule 0.9.1; after-112 B_nearai). A state holder, so it is tested on the JVM (SendRefetchGateTest,
//        ComposerRefetchKitTest); ChatScreen holds one per chat, as it holds a ReverifyGate.
package ai.teemoon.app

import ai.teemoon.chat.SendPrep
import ai.teemoon.confidential.TrustSendPolicy
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * When a send, retry or Think Harder would draw a CONFIRM or BLOCK ask and [Port.due] says the last fetch failed as unavailable,
 * ask near.ai again first, then re-run the tap ONCE with the gate read from the session: a key saved offline, the first send online,
 * asked the generic ask from the offline answer (iOS had the rule in prepareTurn only, which a CONFIRM never reaches).
 */
class SendRefetchGate(private val scope: CoroutineScope, private val port: Port) {
    interface Port {
        /** ConfidentialSession.sendRefetchDue: the rule says ask near.ai again (iOS: refetchBeforeAsk's guard). */
        fun due(): Boolean
        /** ConfidentialSession.refetchFailedBeforeAsk (10 s): ask near.ai once and wait for that answer. */
        suspend fun refetch()
        /** The gate now, from the session (sendPolicyAfterConfirmations), not a composition's copy. */
        fun policy(): TrustSendPolicy
        /** The selected place, "provider id|model" (iOS compares attestedContext), null with none. */
        fun context(): String?
    }

    /** iOS refetchingBeforeAsk: a tap's refetch is out, and a second tap meanwhile is dropped. */
    var running = false
        private set

    /**
     * True: the tap is the gate's to finish. [retireHeldRetry]: the held retry is the ask's to answer, so the re-read retires it and
     * holds it again if it still asks (iOS pendingRetry = nil); a switch retires it too. [again] re-runs the tap with the gate as it
     * reads then, never refetching on that re-read.
     */
    fun first(prep: SendPrep, refetched: Boolean, retireHeldRetry: () -> Unit, again: (TrustSendPolicy) -> Unit): Boolean {
        if (refetched || (prep != SendPrep.CONFIRM_E2EE && prep != SendPrep.BLOCKED_E2EE)) return false
        if (running) return true
        if (!port.due()) return false
        running = true
        val context = port.context()
        scope.launch {
            // the finally is iOS's defer: a refetch that throws must not leave every later ask dropped (audit of c172a4bd)
            // A throw is caught and the tap falls through to the gate's ask, as iOS's refetch can't throw: rememberCoroutineScope has no
            // handler, so an escaping exception would crash the app (audit of c184dcf6). The re-read gate decides; nothing is sent here.
            try {
                port.refetch()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                running = false
            }
            retireHeldRetry()
            // the user switched place during the wait: the old tap neither asks nor re-runs, and the draft stays (audit of c172a4bd)
            if (port.context() != context) return@launch
            again(port.policy())
        }
        return true
    }
}
