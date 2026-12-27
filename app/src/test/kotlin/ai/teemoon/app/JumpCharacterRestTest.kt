// Ported from teemoon-ios teemoonTests/JumpCharacterRestTests.swift at de1e7d34 (the nine of bb4d71ad and the two typing
// tests of de1e7d34). The character rests when nobody is using the chat (the maintainer 2026-12-07 via review, "Rest when idle"): its
// idle bob and its beckon stopped only under Reduce Motion, so a chat on screen redrew the character every frame forever
// (battery, and the smoke tour's idle waits). Now both finish the cycle they are in once REST_AFTER_MS has passed with no
// touch, scroll, reply or typing, landing on their seat (the curves' zero-velocity point, so no snap), and a wake starts
// them again from there. Times in ms (iOS: seconds). The screen-level check is motion/ChatIdleRestTest.
package ai.teemoon.app

import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JumpCharacterRestTest {
    private val t0 = 1_000_000L
    private fun at(s: Double): Long = t0 + Math.round(s * 1000)
    private val curve: (Long) -> Float = { MotionSpecs.of(ThemeMotion.STANDARD).bobFraction(it) }
    /** The bob in dp, as drawn (its full rise is 2 × BOB). */
    private fun JumpCharacterRest.bobDp(now: Long, still: Boolean = false) = 2f * MascotMotion.BOB.value * bob(now, still, curve)

    private fun fresh() = JumpCharacterRest().also { it.wake(t0) }

    /** The first cycle boundary at or after REST_AFTER_MS: 4 s idle ends on the bob's second seat, 4.8 s. */
    private val restsAt: Double get() {
        val p = JumpCharacterRest.PERIOD_MS.toDouble()
        return Math.ceil(JumpCharacterRest.REST_AFTER_MS / p) * p / 1000
    }

    @Test fun anIdleChatStopsMovingAtTheEndOfTheCycleThatPassesTheRestTime() {
        val m = fresh()
        assertTrue(m.isMoving(at(1.0), still = false))
        assertTrue(m.isMoving(at(restsAt - 0.05), still = false))
        assertFalse("rests at $restsAt s", m.isMoving(at(restsAt), still = false))
        assertFalse(m.isMoving(at(60.0), still = false))
    }

    @Test fun theBobEasesOntoItsSeatWithNoSnap() {
        val m = fresh()
        val before = m.bobDp(at(restsAt) - 8)   // one frame at 120 Hz
        assertTrue("one frame before rest the bob is $before dp off its seat", kotlin.math.abs(before) < 0.05f)
        assertEquals(0f, m.bobDp(at(restsAt)), 0f)
        assertEquals(0f, m.bobDp(at(30.0)), 0f)
    }

    @Test fun aWakeAfterRestStartsFromTheSeat() {
        val m = fresh()
        m.wake(at(20.0))
        assertTrue(m.isMoving(at(20.1), still = false))
        assertTrue("the bob restarts from its seat", kotlin.math.abs(m.bobDp(at(20.0))) < 0.001f)
        assertFalse("and rests again after the same idle", m.isMoving(at(20 + restsAt), still = false))
    }

    @Test fun aWakeWhileMovingKeepsThePhaseAndPushesTheRestOut() {
        val m = fresh()
        val mid = m.bobDp(at(1.3))
        m.wake(at(1.3))
        assertEquals("a touch mid-bob never jumps it", mid, m.bobDp(at(1.3)), 0f)
        assertTrue("the rest moved out past the touch", m.isMoving(at(restsAt + 0.1), still = false))
        assertFalse(m.isMoving(at(1.3 + restsAt + MascotMotion.PERIOD_MS / 1000.0), still = false))
    }

    @Test fun theBeckonRestsTooOnItsOwnCycle() {
        val m = fresh()
        m.jumpAvailable = true
        m.wake(at(2.0))   // the jump became available: the beckon starts now
        val period = MascotMotion.PERIOD_MS / 1000.0
        assertTrue(m.isMoving(at(2 + restsAt - 0.05), still = false))
        assertFalse(m.isMoving(at(2 + restsAt + period), still = false))
        val resting = JumpCharacterState().pose(JumpReaction.TIP_AND_DROP, JumpBeckon.MOVING, m.beckonPhase(at(40.0)))
        assertEquals("at rest the beckon holds its cycle's start, as at each loop", JumpReactions.beckon(JumpReaction.TIP_AND_DROP, 0f), resting)
    }

    @Test fun aReactionStillPlaysWhileResting() {
        val m = fresh()
        m.tap(at(30.0))
        assertTrue(m.isMoving(at(30.1), still = false))
    }

    /** The art stops its frame loop on `resting`; `rest(now)` is what it calls once the rest is due. */
    @Test fun restMarksRestingOnlyWhenDueAndAWakeClearsIt() {
        val m = fresh()
        m.rest(at(1.0))
        assertFalse("too early: still moving", m.resting)
        assertEquals("and it is asked again at the real rest time", at(restsAt), m.restsAt)
        m.rest(at(restsAt))
        assertTrue(m.resting)
        m.wake(at(30.0))
        assertFalse("a touch, scroll or reply wakes it", m.resting)
    }

    /** A scroll wakes on every frame: while moving, a wake writes nothing observed. */
    @Test fun aWakeWhileMovingDoesNotRedrawTheCharacter() {
        val m = fresh()
        m.rest(at(1.0))   // the first ask schedules the real rest time
        val scheduled = m.restsAt
        var writes = 0
        val h = Snapshot.registerGlobalWriteObserver { writes++ }
        try { for (f in 0 until 60) m.wake(at(1.0 + f / 120.0)) } finally { h.dispose() }
        assertEquals("a scroll's wakes wrote observed state", 0, writes)
        assertEquals("the loop finds the later rest itself when it is due", scheduled, m.restsAt)
        // and the app's signal (JumpCharacterState.wake) writes nothing while moving either
        val s = JumpCharacterState(); s.applyPending(t0)
        var signalWrites = 0
        val h2 = Snapshot.registerGlobalWriteObserver { signalWrites++ }
        try { repeat(60) { s.wake() } } finally { h2.dispose() }
        assertEquals("the scroll signal wrote observed state", 0, signalWrites)
    }

    /** 2026-12-08: typing in the composer is someone using the screen. */
    @Test fun typingKeepsTheCharacterMoving() {
        val m = fresh()
        for (k in 0 until 50) m.typed(at(k * 0.2))
        assertTrue("ten seconds of typing and the character rested", m.isMoving(at(10.0), still = false))
    }

    /** At most one wake a second: keystrokes in between do not move the rest. */
    @Test fun typingWakesAtMostOnceASecond() {
        val m = fresh()
        m.typed(at(0.5))
        m.typed(at(0.9))   // inside the same second: no wake, so the rest is 0.5 + 4 s, on the cycle at 4.8 s
        assertTrue(m.isMoving(at(4.7), still = false))
        assertFalse("the 0.9 s keystroke pushed the rest out", m.isMoving(at(restsAt), still = false))
        m.typed(at(1.6))   // a second later: a wake
        assertTrue(m.isMoving(at(restsAt), still = false))
    }

    @Test fun reduceMotionIsUnchanged() {
        val m = fresh()
        assertFalse(m.isMoving(at(1.0), still = true))
        assertEquals(0f, m.bobDp(at(1.0), still = true), 0f)
    }
}
