// ports: teemoon/Views/Chat/TranscriptCollectionView.swift (iOS v1.2.1; the follow contract: the 50 pt interruption rule, the 40 ms
//        pin floor, armSettle / armHold, the drag callbacks) and docs/TRANSCRIPT_ANCHOR.md (phase A slack / phase B pin) — as a
//        pure policy the Compose transcript drives; the formulas it consumes are Transcript.kt
package ai.teemoon.app

/**
 * What the transcript should do with its scroll offset this frame, and the
 * state that decides it. Pure and stepped by the screen: it never touches a
 * list. The follow contract, each rule with its receipt on iOS:
 *  - a real drag >50 pt away from the end stops the follow for the turn; a
 *    tap does not; a sub-50 pt nudge does not; the next send re-arms it;
 *    scrolling back to within 50 pt of the end resumes it.
 *  - pins are coalesced in REAL TIME (≥40 ms): chained immediate updates
 *    never yield the run loop.
 *  - a turn start arms a 0.6 s settle that lands in phase A (the prompt near
 *    the top, slack below); a turn end arms 1.0 s of settle, or — for a
 *    reader who left — a 1.0 s HOLD of the absolute offset so the hand-off
 *    cannot move them.
 */
class TranscriptFollow(private val now: () -> Double) {
    var generating = false; private set
    var interrupted = false; private set
    private var settleUntil = 0.0
    /** When the settle armed now ends (the follow's clock); read by its tests. */
    internal val settleEndsAt: Double get() = settleUntil
    private var holdY: Double? = null
    private var holdUntil = 0.0
    private var dragAnchorY = 0.0
    private var isUserDriving = false
    private var lastPinAt = -1.0

    /** ChatGeneration.scrollInterrupted, mirrored out so the chip and the composer can read it. */
    var onInterruptionChanged: ((Boolean) -> Unit)? = null

    fun update(generating: Boolean) {
        val turnStarted = generating && !this.generating
        val turnEnded = !generating && this.generating
        this.generating = generating
        // A new turn supersedes the previous hand-off's hold: the send is the user's own decision to return to the end.
        // ChatGeneration resets scrollInterrupted when a generation starts — scrolling away kills the follow FOR THAT TURN,
        // and a send from up in the history re-arms it (LongThreadStreamingUITests.testTheFollowReArmsOnTheNextSend).
        if (turnStarted) { releaseHold(); setInterrupted(false); armSettle(SETTLE_AT_START); lastPinAt = -1.0 }
        if (turnEnded) { if (interrupted) armHold(HOLD_AT_END) else armSettle(SETTLE_AT_END) }
    }

    /** Extended, never shortened (iOS): a turn start inside the last turn's end settle keeps that settle's end. */
    private fun armSettle(seconds: Double) { settleUntil = maxOf(settleUntil, now() + seconds) }
    private var currentOffset = 0.0
    private fun armHold(seconds: Double) { holdY = currentOffset; holdUntil = now() + seconds }
    private fun releaseHold() { holdY = null; holdUntil = 0.0 }

    /** The intent this frame — TranscriptViewport.resolve over the arms above. */
    fun intent(): TranscriptViewport = TranscriptViewport.resolve(generating, interrupted, now(), settleUntil, holdY, holdUntil)

    /** Whether a pin may fire now (the 40 ms floor); records the pin when it may. */
    fun mayPin(mode: PinMode): Boolean {
        if (mode == PinMode.IMMEDIATE) { lastPinAt = now(); return true }
        val waited = now() - lastPinAt
        if (lastPinAt >= 0 && waited < MIN_PIN_INTERVAL) return false
        lastPinAt = now(); return true
    }

    // MARK: - the scroll callbacks (UIScrollViewDelegate, in order)

    fun onDragBegan(offsetY: Double) { isUserDriving = true; dragAnchorY = offsetY; settleUntil = 0.0; releaseHold() }

    /** Every offset change; [distanceFromEnd] is how far the viewport's bottom sits above the content's end. */
    fun onScrolled(offsetY: Double, distanceFromEnd: Double, userDriving: Boolean) {
        currentOffset = offsetY
        if (distanceFromEnd <= INTERRUPTION_THRESHOLD) { setInterrupted(false); if (!userDriving) isUserDriving = false; return }
        if (!userDriving) return
        // Away from the end and travelled far enough: a decision, not a nudge.
        if (dragAnchorY - offsetY > INTERRUPTION_THRESHOLD) setInterrupted(true)
    }

    fun onDragEnded() { isUserDriving = false }

    private fun setInterrupted(value: Boolean) { if (interrupted == value) return; interrupted = value; onInterruptionChanged?.invoke(value) }

    companion object {
        const val INTERRUPTION_THRESHOLD = 50.0
        const val MIN_PIN_INTERVAL = 0.040
        const val SETTLE_AT_START = 0.6
        const val SETTLE_AT_END = 1.0
        const val HOLD_AT_END = 1.0
    }
}

/**
 * android-only (the lazy list has no contentSize to re-follow on): a reader at the transcript's end stays at it when the last
 * row — the reply and the developer card under it — grows after the turn's pin has rested (ChatScreen, FollowDebugCardTest).
 * Pure: the screen hands it the last row as two consecutive layouts saw it.
 */
object TranscriptEndGrowth {
    /** The last row on one layout: its index, its height, how far its bottom is below the room's end (px, ≤ 0 inside), and the room. */
    data class Frame(val index: Int, val size: Int, val overflow: Int, val room: Int)

    /**
     * How far to scroll (px) so the grown row's bottom is back on the room's end — the TRUE end, wherever in the band the reader
     * was; 0 for anything else: a different row (a send), a room that changed (the keyboard's own rule), a row that did not grow,
     * a reader not at the end on the layout before, or when the follow is not [free] (streaming, a glide, a finger, interrupted,
     * held). "At the end" is iOS's (TranscriptCollectionView.swift): under the follow's own 50 dp interruption band
     * ([atEndPx]), so a reader 30 dp up is followed and one 60 dp up keeps their offset.
     */
    fun scrollBy(before: Frame, now: Frame, free: Boolean, density: Double, trailing: Int = 0): Int {
        if (!free || before.index != now.index || before.room != now.room) return 0
        if (now.size < before.size) return shrinkBy(before, now, density, trailing)
        if (now.size <= before.size || before.overflow >= atEndPx(density) || now.overflow <= AT_END_SLOP_PX) return 0
        return now.overflow
    }

    /**
     * THE END SHRINKS TOO: developer mode turned off after the turn (backlog #59; iOS, the maintainer 2026-12-13: "if you turn off
     * developer card after generation, theres still a big gap where the card used to be"). The card leaves the last row, and the
     * lazy list clamps to ITS end — which is not the transcript's: after the last row stand the list's item gap and the slack
     * spacer ([trailing], px), so the reply came to rest that far above where the settle pin puts the end of a chat that never had
     * the card (16 dp at the reply's foot, DeveloperCardToggleTest). A reader at the end (the row's bottom on the room's end, or
     * inside the follow's band below it) is put back on the row's bottom: a negative scroll, never more than [trailing], so it only
     * undoes the clamp and never reaches into the anchor band, where the reserve re-sizes against the ink instead.
     */
    private fun shrinkBy(before: Frame, now: Frame, density: Double, trailing: Int): Int {
        if (before.overflow < -AT_END_SLOP_PX || before.overflow >= atEndPx(density) || now.overflow >= -AT_END_SLOP_PX) return 0
        return maxOf(now.overflow, -trailing)
    }

    /** The at-end band in px: [TranscriptFollow.INTERRUPTION_THRESHOLD] dp at [density] px a dp. */
    fun atEndPx(density: Double): Double = TranscriptFollow.INTERRUPTION_THRESHOLD * density

    /** A pixel of rounding: the settle lands the bottom on the room's end to the pixel, not below it. */
    const val AT_END_SLOP_PX = 1
}
