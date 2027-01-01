// ports: teemoon/Views/Chat/TrustLadderView.swift (iOS v1.3.2; the `.task(id: session.attestationState)` timer and
//        the hero's reset on re-verify, TrustLadderView+Hero.swift (iOS v1.3.2))
package ai.teemoon.app

import ai.teemoon.confidential.ConfidentialSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * TrustLadderView's "can't reach verifier" timer. iOS re-runs it on every change of `attestationState`: it clears
 * `timedOut`, arms ONLY while the session awaits its first record, and after 8 s — if the first record still has not
 * come — says the verifier is unreachable. Once a record is in, VERIFYING is the provenance sweep, and a slow sweep is
 * not an unreachable verifier (ConfidentialSession.awaitsFirstRecord).
 *
 * Until 2026-10-02 Android never set the flag: every `timedOut` branch in AttestationSummary was unreachable, and a
 * session whose verifier never answered read "verifying" forever.
 */
object VerifierTimeout {
    const val AFTER_MS = 8_000L

    /**
     * Follows [session] for as long as the caller lives. The timer runs only once no check is running any more
     * ([ConfidentialSession.firstCheckEndedWithNoRecord]; android leads, iOS port pending (1.2.2)): it counted from the check's start,
     * so a near.ai that took 9 s read "timed out" while its check went on, and then passed. A check that ends in a failure needs no
     * timer: the session says so at once (DEGRADED).
     */
    suspend fun follow(session: ConfidentialSession, setTimedOut: (Boolean) -> Unit) =
        session.changes.map { session.firstCheckEndedWithNoRecord }.distinctUntilChanged()
            .collectLatest { run({ session.firstCheckEndedWithNoRecord }, setTimedOut) }

    /** One run of the timer; cancelled by [follow] when the answer changes, as `.task(id:)` cancels. */
    suspend fun run(endedWithNoRecord: () -> Boolean, setTimedOut: (Boolean) -> Unit) {
        setTimedOut(false)
        if (!endedWithNoRecord()) return
        delay(AFTER_MS)
        if (endedWithNoRecord()) setTimedOut(true)
    }
}
