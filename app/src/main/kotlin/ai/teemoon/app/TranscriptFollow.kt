// ports: teemoon/Views/Chat/TranscriptCollectionView.swift (iOS v1.3.0; the follow contract: the 50 pt interruption rule, the 40 ms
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

    /** The reader opened or closed a section after the turn: their place, so what is left of the settle no longer pins the end. */
    fun onDisclosure() { settleUntil = 0.0 }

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
 * android-only (#113, the maintainer 2026-12-16: "the screen jumping around a few lines when generation is happening especially at end
 * of generation", DeepSeek on near.ai): how one phase-B pin moves the transcript, given how far the end is below its rest
 * ([deltaDp]) and whether a glide is still moving. Each rule is a jump the replay measured (StreamJumpReplayTest):
 *  - A GLIDE IN FLIGHT IS NOT CUT SHORT. The next chunk's pin found the glide's last few dp left (under START_THRESHOLD), cancelled
 *    it and snapped them: a 7–10 dp step after three 3 dp ones, once per wrapped line of every streamed reply. A pin under the
 *    retarget distance now lets the glide finish (a burst over it still retargets, as FollowGlide says).
 *  - THE HAND-OFF GLIDES. The settle pin snapped whatever the turn's end left below the composer in one frame: the glide's
 *    remainder (13.5 dp), the final markdown's height (a closed fence 84.5 dp, a table 44.5 dp), the developer card (244 dp).
 *    It now glides like the live follow: a wrap-sized move over FollowGlide's 0.12 s, a card-sized one (over JUMP_THRESHOLD)
 *    over its 0.40 s smoothstep. A glide still in flight at the hand-off is RE-AIMED at the whole remaining distance from where
 *    it stands (no step, a new target): standing back for it left the end under the composer when the glide had been aimed
 *    before the card landed and the settle's next pass came after its window (216 dp short in the replay). iOS snaps the
 *    settle pin (TranscriptView: "settle and thread-open still snap"); the thread-open window still does here (ChatScreen's
 *    landing window, not this).
 */
object FollowStep {
    enum class Kind { NONE, SNAP, GLIDE, JUMP_GLIDE }

    fun of(deltaDp: Double, mode: PinMode, glideInFlight: Boolean): Kind {
        if (deltaDp <= 0 || mode == PinMode.OFF) return Kind.NONE
        if (deltaDp <= FollowGlide.START_THRESHOLD) return if (glideInFlight) Kind.NONE else Kind.SNAP
        if (glideInFlight && mode == PinMode.THROTTLED && !FollowGlide.shouldRetarget(deltaDp)) return Kind.NONE
        if (mode == PinMode.IMMEDIATE && FollowGlide.isJump(deltaDp)) return Kind.JUMP_GLIDE
        return Kind.GLIDE
    }
}

/**
 * android-only (#113): the live follow's glide, OWNED by the transcript as iOS's display-link write is (FollowGlide), stepped
 * once a frame by the screen. A burst that retargets RE-AIMS it: the whole remaining distance, from where the list stands,
 * over a fresh [FollowGlide.FOLLOW_GLIDE_DURATION] — with no dead frame. Retargeting by cancelling animateScrollBy and
 * launching another cost the new animation's first frame (an animation does not move on the frame it starts): when a stream
 * outran the glide — a table row or a burst of near.ai chunks every frame or two — the follow moved on every OTHER frame,
 * 10 dp, 0, 9 dp, 0 (the replay's table and think cases), a 30 Hz judder. Pure: distances in px, time in seconds.
 */
class FollowGlider {
    private var remaining = 0.0
    private var timeLeft = 0.0
    val active: Boolean get() = remaining != 0.0

    /** Glide [distance] from here over [duration]: a new glide, or the one in flight re-aimed. */
    fun aim(distance: Double, duration: Double) { remaining = distance; timeLeft = duration }

    /** The scroll for a frame [dt] seconds after the last one: the linear share of what is left; the rest on the last frame. */
    fun step(dt: Double): Double {
        if (remaining == 0.0) return 0.0
        val s = if (dt >= timeLeft) remaining else remaining * dt / timeLeft
        timeLeft -= dt; remaining -= s
        if (timeLeft <= 0) remaining = 0.0
        return s
    }

    fun stop() { remaining = 0.0; timeLeft = 0.0 }

    companion object {
        /** The first frame of a glide has no previous frame to measure from: a 60 Hz frame. */
        const val FIRST_FRAME = 1.0 / 60
    }
}

/**
 * android-only (#113): the reasoning block folds when the turn ends (AssistantMessageView), and the lazy list holds the reply
 * row's TOP. A reader whose view starts below the block — scrolled up into the answer, or following a reply taller than the
 * screen — saw everything under it slide up by the block's height in one frame (−748.5 dp in the replay, a reasoning section
 * of a few paragraphs). The fold reports itself here first; when the block lies wholly above the list's first visible pixel
 * and its row is the first one shown, the row's scroll offset drops by what the fold takes, in the same measure pass, so the
 * answer stays where the reader is looking. A block the reader can still see folds in place, as before.
 */
object ThinkFoldAnchor {
    /** The row's new first-visible offset (px), or null to leave the list alone. */
    fun offsetAfterFold(rowIsFirstVisible: Boolean, firstVisibleOffset: Int, blockBottom: Float, viewportTop: Float, lostPx: Int): Int? {
        if (!rowIsFirstVisible || lostPx <= 0 || blockBottom > viewportTop) return null
        return maxOf(0, firstVisibleOffset - lostPx)
    }
}

/**
 * The room a failure card leaves under its question on a retry (iOS CardRoomLeft, docs/MOTION.md): the question stays where it was from the tap
 * until the reply has filled that room; what a short reply, or a second failure, leaves of it goes in one short ride once the turn has
 * landed. Pure, in px from the question's foot down: [below] reaches the visible end as it stood at the tap.
 */
class CardRoom(val question: Pair<Int, String>, below: Int, val since: Long) {
    var below = below; private set

    /**
     * The slack to keep under the rows on this layout: [ink] is what is drawn under the question (its gaps included), [seen] how far the
     * visible end is below the question's foot. A reader who scrolls ([driven]) gives back what they leave behind, and is never pulled:
     * the room always reaches the end they look at. [SPARE] more than that, for a row that gets shorter by a line in between (the chip,
     * then one word): a list is clamped in the layout itself, before anything can be put back.
     */
    fun slack(ink: Int, seen: Int, driven: Boolean, spare: Int): Int {
        if (driven) below = minOf(below, seen).coerceAtLeast(0)
        return (maxOf(below + spare, seen) - ink).coerceAtLeast(0)
    }

    /** The reply has filled it. */
    fun filled(ink: Int, seen: Int): Boolean = ink >= maxOf(below, seen)

    companion object {
        /** How long it waits for the turn: a tap may have to ask first. */
        const val GRACE_MS = 1_000L
        /** How much of the question stays under the title, however tall the card was. */
        const val QUESTION_SHOWN_DP = 44f
        const val SPARE_DP = 32f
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
