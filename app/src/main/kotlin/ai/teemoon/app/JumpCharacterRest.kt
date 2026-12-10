// Ported from teemoon-ios teemoon/Settings/JumpCharacter.swift (JumpCharacterModel's rest: wake, typed, rest, isMoving, bob,
// pose) at bb4d71ad (rest when idle) and de1e7d34 (typing wakes, at most once a second). The maintainer 2026-12-07 via pm: "Ok stop
// bobbing after a bit" / "Rest when idle".
//
// Why: the idle bob and the beckon were infinite transitions, so an open chat redrew the character every frame forever
// (the Pixel at 97a6da7b: an idle chat 119.8 frames/s, ChatIdleFrameRateTest). After REST_AFTER_MS with no touch, scroll,
// reply or typing, the bob and the beckon each finish the cycle they are in and stop on its boundary: their curves' seat,
// with no speed there, so stopping never snaps (4.8 s with the 2.4 s period). A wake while moving keeps the phase and only
// moves the rest out; a wake after rest restarts the clock from its seat.
//
// Times are milliseconds on one clock (the app: the frame clock, JumpCharacterArt's loop). Only `resting` and `restsAt`
// are observed State, and they change only when entering or leaving rest (or when rest(now) is asked early): a scroll
// wakes on every frame and must not recompose or redraw anything through them.
package ai.teemoon.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class JumpCharacterRest {
    /** Whether the beckon runs (the jump is available and motion is on). Plain: set by the art as it composes. */
    var jumpAvailable = false

    /** The idle's clock (the bob's t = 0) and the beckon's (its hop's t = 0); each restarts only from rest. */
    var motionStart = DISTANT_PAST; private set
    var beckonStart = DISTANT_PAST; private set
    private var lastActivity = DISTANT_PAST
    private var beckonArmed = false
    private var lastTypedWake = DISTANT_PAST

    /** When everything has come to rest (iOS: the view's task sleeps until then). */
    var restsAt by mutableLongStateOf(0L); private set
    /** At rest: the art's frame loop is stopped, so an idle chat draws no frames. */
    var resting by mutableStateOf(false); private set

    /** The first cycle boundary of a clock started at [start] at or after REST_AFTER_MS past the last activity. */
    private fun restTime(start: Long): Long {
        val due = lastActivity + REST_AFTER_MS - start
        val cycles = if (due <= 0) 0L else (due + PERIOD_MS - 1) / PERIOD_MS
        return start + cycles * PERIOD_MS
    }
    private val bobRestsAt get() = restTime(motionStart)
    private val beckonRestsAt get() = restTime(beckonStart)
    /** When the rest is due now (not observed): the frame loop asks [rest] once it has passed. */
    val dueAt: Long get() = if (jumpAvailable) maxOf(bobRestsAt, beckonRestsAt) else bobRestsAt

    /**
     * A touch, a scroll, a reply, typing, or the jump becoming available, at [now]: the rest moves out. A clock that had come
     * to rest starts again from its seat; one still moving keeps its phase.
     */
    fun wake(now: Long) {
        if (now >= bobRestsAt) motionStart = now
        if (jumpAvailable && (!beckonArmed || now >= beckonRestsAt)) beckonStart = now
        beckonArmed = jumpAvailable
        lastActivity = now
        // observed writes only when leaving rest: a scroll wakes on every frame and must not redraw the character
        if (resting) { resting = false; restsAt = dueAt }
    }

    /** The composer's text changed at [now]: typing is activity, woken at most once a second (a keystroke is not a frame's work). */
    fun typed(now: Long) {
        if (now - lastTypedWake < TYPED_WAKE_MS) return
        lastTypedWake = now
        wake(now)
    }

    /** Leaving rest ahead of the frame that applies the wake (JumpCharacterState.wake): restarts the art's loop. */
    internal fun leaveRest() { if (resting) resting = false }

    /** Asked at [restsAt] (the art: once [dueAt] has passed): at rest when nothing woke it since, else asked again later. */
    fun rest(now: Long) {
        val due = dueAt
        if (now >= due) { if (!resting) resting = true }
        else if (due != restsAt) restsAt = due
    }

    /** Whether the bob or the beckon moves at [now] (a reaction is the state's own, JumpCharacterState.playing). */
    fun isMoving(now: Long, still: Boolean): Boolean {
        if (still) return false
        return now < bobRestsAt || (jumpAvailable && now < beckonRestsAt)
    }

    /** The bob's rise (0..1 of its full height) at [now] on [curve] (ms into its clock → 0..1); 0 once it has rested. */
    fun bob(now: Long, still: Boolean = false, curve: (Long) -> Float): Float =
        if (still || now >= bobRestsAt) 0f else curve(now - motionStart)

    /** The beckon's progress (0..1 through its cycle) at [now]; a rested beckon holds its cycle's start (0), as at each loop. */
    fun beckonPhase(now: Long): Float =
        if (!jumpAvailable || now >= beckonRestsAt) 0f else ((now - beckonStart).mod(PERIOD_MS)).toFloat() / PERIOD_MS

    /** A touch on the character at [now] (iOS tap): a wake; the reaction is JumpCharacterState.play's. */
    fun tap(now: Long) = wake(now)

    companion object {
        /** iOS JumpCharacterMotion.restAfter: 4 s without activity, then the cycle in progress ends. */
        const val REST_AFTER_MS = 4_000L
        const val PERIOD_MS = MascotMotion.PERIOD_MS.toLong()
        const val TYPED_WAKE_MS = 1_000L
        /** Before the first wake (the art's first frame), so that wake always starts the clocks. */
        const val DISTANT_PAST = Long.MIN_VALUE / 4
    }
}
