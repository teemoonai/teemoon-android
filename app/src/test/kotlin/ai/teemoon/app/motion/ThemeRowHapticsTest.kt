// The row's haptic ticks, ported from iOS RowTickTests at db87b81b (feat/character-haptic). The maintainer 2026-12-07 (in review):
// "haptic each pass over a character, so many haptics as someone chooses on the row". One tick per character the finger
// crosses, fast slides included; never closer than RowTicks.MIN_GAP_MS (a buzz); at most RowTicks.BACKLOG owed, each
// owed tick expiring RowTicks.OWED_FOR_MS after its crossing (a tick never trails the finger); none inside one slot, none
// on a tap; nothing with the haptics setting off. Robolectric, the motion JVM: real pointer events at 120 Hz with their
// own times (the ticks' clock).
package ai.teemoon.app.motion

import ai.teemoon.app.MotionReadout
import ai.teemoon.app.RowTicks
import ai.teemoon.app.ThemeRowHaptics
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class ThemeRowHapticsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }
    private var y = 0f
    private var calls0 = 0

    @Before fun asTheAppRuns() { MotionReadout.on = false }

    /** The row open on teemoon (slot 0), the finger on slot 0's centre; the tick counters zeroed. */
    private fun open() {
        c.open(Themes.TEEMOON)
        c.press()
        y = c.target().fetchSemanticsNode().boundsInRoot.center.y
        to(c.slotX(0), 8); c.step(100)
        calls0 = ThemeRowHaptics.calls; ThemeRowHaptics.firedAt.clear()
    }
    private fun ticks() = ThemeRowHaptics.calls - calls0
    /** The held finger to root x [x], [delayMs] after the last event. */
    private fun to(x: Float, delayMs: Long) {
        val origin = c.target().fetchSemanticsNode().positionInRoot
        c.target().performTouchInput { moveTo(Offset(x, y) - origin, delayMs) }
    }
    /** Slot 0 to slot 6 at [dpPerS], one event every 8 ms (120 Hz), as iOS's slide(speed:). */
    private fun slide(dpPerS: Float) {
        val x1 = c.slotX(6); var x = c.slotX(0); val step = dpPerS * rule.density.density / 120f
        while (x < x1) { x = minOf(x1, x + step); to(x, 8) }
        c.step(100)
    }

    @Test fun aSlowSlideTicksOncePerCharacter() {
        open(); slide(300f)
        assertEquals("six characters crossed", 6, ticks())
    }

    /** A quick flick (2000 dp/s, a slot every ~27 ms) still ticks for each character. */
    @Test fun aFastSlideTicksForEachCharacterCrossed() {
        open(); slide(2_000f)
        assertEquals("six characters crossed", 6, ticks())
    }

    /** A jump over three slots in one event owes two more ticks, played 20 ms apart while the finger moves on. */
    @Test fun aJumpPlaysAtMostTwoOwedTicks() {
        open()
        to(c.slotX(3), 8)   // three crossed at once: one now, two owed, capped at BACKLOG
        repeat(4) { k -> to(c.slotX(3) + 1f + k, 8) }   // inside slot 3, 8 ms apart, for 32 ms
        c.step(100)
        val times = ThemeRowHaptics.firedAt.toList()
        println("aJumpPlaysAtMostTwoOwedTicks: ${ticks()} ticks at $times")
        assertEquals("one tick for the jump and one owed (the backlog holds two)", 2, ticks())
    }

    /** An owed tick expires 50 ms after its crossing: a finger that rests after a jump does not tick again. */
    @Test fun anOwedTickExpires() {
        open()
        to(c.slotX(3), 8)
        to(c.slotX(3) + 1f, 60)   // the next event 60 ms later: the owed ticks are gone
        to(c.slotX(3) + 2f, 30)
        c.step(100)
        assertEquals("only the jump's own tick", 1, ticks())
    }

    @Test fun ticksNeverBuzz() {
        open()
        to(c.slotX(3), 8); to(c.slotX(3) + 1f, 8)
        val x0 = c.slotX(3); val x1 = c.slotX(6); var x = x0
        while (x < x1) { x = minOf(x1, x + 6_000f * rule.density.density / 120f); to(x, 8) }
        c.step(100)
        val gaps = ThemeRowHaptics.firedAt.toList().zipWithNext { a, b -> b - a }
        assertTrue("no ticks", ticks() > 0)
        assertTrue("ticks closer than ${RowTicks.MIN_GAP_MS} ms: $gaps", gaps.all { it >= RowTicks.MIN_GAP_MS })
    }

    @Test fun movingInsideOneSlotIsSilent() {
        open()
        to(c.slotX(2), 8); c.step(100)
        val after = ticks()
        for (k in 0 until 30) to(c.slotX(2) - 6f + (k % 12), 8)
        c.step(100)
        assertEquals(after, ticks())
    }

    @Test fun theTickIsTheFirmClickAndOnlyThat() {
        open(); slide(300f)
        val types = c.haptics.types.toSet()
        assertEquals("the row's only haptic is ${RowTicks.TICK}", setOf(RowTicks.TICK), types)
    }

    /** The pure rule, iOS's RowTicks.due: running crossings in, a tick or not out. */
    @Test fun theRule() {
        val r = RowTicks()
        assertTrue("one crossed", r.due(crossed = 1, atMs = 1_000))
        assertTrue("three more at once: one now", r.due(crossed = 4, atMs = 1_030))
        assertTrue("the owed one (the backlog of two holds the jump's tick and one more), 20 ms on", r.due(crossed = 4, atMs = 1_050))
        assertTrue("none left", !r.due(crossed = 4, atMs = 1_070))
        assertTrue("a jump of three at 2 s: a tick", r.due(crossed = 7, atMs = 2_000))
        assertTrue("its owed tick expires 50 ms after the crossing", !r.due(crossed = 7, atMs = 2_060))
        assertTrue("a tick never comes within 20 ms of the last", r.due(crossed = 8, atMs = 3_000) && !r.due(crossed = 9, atMs = 3_010) && r.due(crossed = 9, atMs = 3_020))
    }
}
