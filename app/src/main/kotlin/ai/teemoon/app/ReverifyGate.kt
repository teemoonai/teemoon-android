// android-only: the half of iOS ChatView.retryE2EEAndGenerate that lives in the screen — what the send alert does once a
// Re-verify's wait is over — as a state holder, so it is tested on the JVM (ChatScreen holds one per chat).
package ai.teemoon.app

/**
 * The gates the user raises (a send, retry or think harder the gate stopped) and what a Re-verify does when its wait
 * ends. It acts only for the gate it was tapped on: a newer gate raised meanwhile decides, or its message would go
 * twice — the re-verify sending the composer, then the newer alert's "send anyway" (iOS's 1.0.6 finding, pm 2026-11-07).
 */
class ReverifyGate {
    private var epoch = 0

    /** The user raised a new gate. */
    fun raised() { epoch++ }

    /** What a Re-verify's wait carries: the gate it was tapped on, and the tap ([SendTap]). */
    class Ticket internal constructor(internal val epoch: Int, internal val tap: SendTap)

    /** Re-verify was tapped: [tap] is the place and the message it is for. */
    fun tapped(tap: SendTap): Ticket = Ticket(epoch, tap)

    enum class Then { SHOW_BLOCKED, SHOW_ASK, RESEND_RETRY, SEND_COMPOSER, NOTHING }

    /**
     * What to do with [after] (ChatViewModel.afterReverify) for the gate [ticket] was tapped on; [gatedRetry]: a retry is kept.
     * [now]: the place and the message as the wait ends. Another place, model or key: nothing, not even the alert, which would
     * read the new place's gate under the old one's tap. The wait ends early on a switch (the fetch is cancelled), so a draft was
     * sent to the place just picked, with no tap on it. A draft or question changed since is never sent; its alert still shows.
     * [onScreen]: the app is in front (the chat screen's lifecycle is RESUMED; a chat that was left has no wait any more, its
     * scope is gone). A re-verify can take a minute, and a clean one sends: with the app in the background the user is not looking
     * at what would go, so nothing is sent, and the draft or the question's retry is where it was (1.2.2 review).
     */
    fun then(after: ChatViewModel.AfterReverify?, ticket: Ticket, now: SendTap, gatedRetry: Boolean, onScreen: Boolean = true): Then {
        if (epoch != ticket.epoch || !ticket.tap.samePlace(now)) return Then.NOTHING
        return when (after) {
            ChatViewModel.AfterReverify.BLOCKED -> Then.SHOW_BLOCKED
            ChatViewModel.AfterReverify.ASK -> Then.SHOW_ASK
            ChatViewModel.AfterReverify.GO -> if (!ticket.tap.stands(now) || !onScreen) Then.NOTHING else if (gatedRetry) Then.RESEND_RETRY else Then.SEND_COMPOSER
            null -> Then.NOTHING
        }
    }
}
