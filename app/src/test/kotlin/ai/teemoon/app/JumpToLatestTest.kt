// Jump to the latest message (1.1.2): the show/hide rule, the follow's half of the tap, the picked sizes and contrast.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JumpToLatestTest {
    private val vp = 700.0

    @Test fun hiddenAtTheBottom() { val j = JumpToLatestState(); j.onGeometry(0.0, vp); assertFalse(j.visible) }

    @Test fun hiddenWithinOneScreen() { val j = JumpToLatestState(); j.onGeometry(vp * 0.9, vp); assertFalse(j.visible) }

    @Test fun appearsPastOneScreen() { val j = JumpToLatestState(); j.onGeometry(vp + 1, vp); assertTrue(j.visible) }

    @Test fun theLastRowNotLaidOutCountsAsFar() { val j = JumpToLatestState(); j.onGeometry(Double.MAX_VALUE, vp); assertTrue(j.visible) }

    /** An empty chat (first open, no messages) has no last row: nothing to jump to, so the button never shows (bug 2026-11-26). */
    @Test fun anEmptyChatNeverShowsIt() {
        val j = JumpToLatestState()
        j.onGeometry(Double.MAX_VALUE, vp, hasRows = false); assertFalse(j.visible)
        // and a chat cleared while it showed hides it
        j.onGeometry(vp * 3, vp); assertTrue(j.visible)
        j.onGeometry(Double.MAX_VALUE, vp, hasRows = false); assertFalse(j.visible)
    }

    @Test fun staysOnTheWayDownUntilTheEndIsInView() {
        val j = JumpToLatestState(); j.onGeometry(vp * 2, vp)
        j.onGeometry(vp * 0.5, vp); assertTrue(j.visible)
        j.onGeometry(TranscriptFollow.INTERRUPTION_THRESHOLD, vp); assertFalse(j.visible)
    }

    @Test fun theTapHidesItAtOnce() { val j = JumpToLatestState(); j.onGeometry(vp * 3, vp); j.onTap(); assertFalse(j.visible) }

    /** While the jump glides (the tap until its glide ends or is cancelled) the glide's own geometry never brings it back. */
    @Test fun itStaysDownWhileTheJumpGlides() {
        val j = JumpToLatestState(); j.onGeometry(vp * 3, vp)
        val jump = j.onTap()
        j.onGeometry(vp * 2, vp); assertFalse(j.visible)
        j.onGeometry(Double.MAX_VALUE, vp); assertFalse(j.visible)
        j.onJumpEnded(jump)
        j.onGeometry(vp * 2, vp); assertTrue("a jump that ended away from the end (cancelled by a drag) shows it again", j.visible)
    }

    /** A second tap before the first glide's end: the first glide's end (its cancellation) does not end the second jump. */
    @Test fun aStaleJumpsEndDoesNotEndTheNextOne() {
        val j = JumpToLatestState(); j.onGeometry(vp * 3, vp)
        val first = j.onTap(); j.onTap()
        j.onJumpEnded(first)
        j.onGeometry(vp * 2, vp); assertFalse(j.visible)
    }

    /** The follow's half of the tap: a drag away mid-reply interrupts it; arriving at the end re-attaches it. */
    @Test fun arrivingAtTheEndReattachesTheFollow() {
        var t = 0.0
        val f = TranscriptFollow { t }
        f.update(generating = true)
        f.onDragBegan(1000.0); f.onScrolled(400.0, 2000.0, userDriving = true); f.onDragEnded()
        assertTrue(f.interrupted)
        t += 1.0
        f.onScrolled(2400.0, 0.0, userDriving = false)
        assertFalse(f.interrupted)
        assertTrue(f.intent() is TranscriptViewport.PinToEnd)
    }

    /** The button hides exactly where the follow re-attaches: one threshold, so a hidden button means a following chat. */
    @Test fun theButtonHidesWhereTheFollowReattaches() = assertEquals(TranscriptFollow.INTERRUPTION_THRESHOLD, JumpToLatestState.AT_END_DP, 0.0)

    // ── size and contrast (the review's round 2) ─────────────────────────────────────────────────────────────────────

    @Test fun fortyFourAtTheDefaultSizeGrowingToFiftySixAtTwo() {
        assertEquals(44f, JumpToLatestGeometry.disc(1f).value, 0.01f)
        assertEquals(50f, JumpToLatestGeometry.disc(1.5f).value, 0.01f)
        assertEquals(56f, JumpToLatestGeometry.disc(2f).value, 0.01f)
        assertEquals(56f, JumpToLatestGeometry.disc(3f).value, 0.01f)
        assertEquals(44f, JumpToLatestGeometry.disc(0.85f).value, 0.01f)
    }

    @Test fun theTouchTargetIsNeverUnder48() { for (f in listOf(0.85f, 1f, 1.3f, 2f)) assertTrue(JumpToLatestGeometry.target(f).value >= 48f) }

    /** The solid band reaches the disc's top: nothing of the transcript behind any part of the disc. */

    private fun contrast(a: Color, b: Color): Double {   // PaletteContrastTest's
        val (la, lb) = a.luminance().toDouble() to b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** WCAG 1.4.11: the control's boundary (its edge) 3:1 on the black ground; the glyph on the fill held at 4.5. */
    @Test fun darkTheEdgeReadsOnBlackAndTheGlyphOnTheFill() {
        val d = TeemoonPalette.dark(AppTintColor.ORANGE)
        assertTrue("edge on black ${contrast(JumpDark.edge, d.background)}", contrast(JumpDark.edge, d.background) >= 3.0)
        assertTrue("glyph on fill ${contrast(d.label, JumpDark.fill)}", contrast(d.label, JumpDark.fill) >= 4.5)
    }

    /** Light: the solid Lift surface (no see-through) and the label glyph on it. The hairline is exempt, as Lift's are. */
    @Test fun lightTheGlyphReadsOnTheSolidSurface() {
        val l = TeemoonPalette.light(AppTintColor.ORANGE)
        assertEquals(1f, LightStyle.LIFT.surface.alpha, 0f)
        assertTrue("glyph on surface ${contrast(l.label, LightStyle.LIFT.surface)}", contrast(l.label, LightStyle.LIFT.surface) >= 4.5)
    }
}
