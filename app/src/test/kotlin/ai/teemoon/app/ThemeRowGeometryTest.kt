// The theme row's geometry and session (ThemeRow.kt; the maintainer's pick, the row picker v3, 2026-12-03), pure: seven equal slots
// span the panel and every x picks the slot it is in; each character sits at its own seat depth (the animals 22% below the
// edge, the moon 45%); the row's size comes from the character's size now, never wider than a slot; the label stays on the
// screen at both ends; the row never draws on the panel (the send button is inside it); the neighbours lean toward the
// hovered slot; a session follows the finger only past the slop, ticks once per slot change and keeps only a slot other than
// its start (away shows the start again); the mock's keyframes start and end at rest; the bob stays above the seat. The screen is ThemeRowTest's.
package ai.teemoon.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeRowGeometryTest {
    private val n = Themes.all.size
    /** A 412dp phone at xhdpi (2 px a dp): the composer panel 16dp in from each side. */
    private val d = 2f
    private val panel = Rect(16 * d, 1500f, (412 - 16) * d, 1500f + 56 * d)
    private val radius = 24 * d

    @Test fun sevenEqualSlotsSpanThePanel() {
        assertEquals(7, n)
        val centres = (0 until n).map { ThemeRowGeometry.slotCentre(it, panel.left, panel.width, n) }
        val step = panel.width / n
        for (i in 1 until n) assertEquals("slot $i is as wide as the others", step, centres[i] - centres[i - 1], 0.01f)
        assertEquals("the first slot starts at the panel's left", panel.left, centres.first() - step / 2, 0.01f)
        assertEquals("the last slot ends at the panel's right", panel.right, centres.last() + step / 2, 0.01f)
        // every x picks the slot it is in; past either end, the end slot
        for (i in 0 until n) {
            assertEquals(i, ThemeRowGeometry.slot(centres[i], panel.left, panel.width, n))
            assertEquals(i, ThemeRowGeometry.slot(centres[i] - step / 2 + 0.5f, panel.left, panel.width, n))
            assertEquals(i, ThemeRowGeometry.slot(centres[i] + step / 2 - 0.5f, panel.left, panel.width, n))
        }
        assertEquals(0, ThemeRowGeometry.slot(-500f, panel.left, panel.width, n))
        assertEquals(n - 1, ThemeRowGeometry.slot(5_000f, panel.left, panel.width, n))
    }

    @Test fun theRowsSizeIsTheCharactersNeverWiderThanItsSlot() {
        val step = panel.width / n
        // a chat's 62dp animal on a 380dp panel: the slot (54dp) is the limit
        assertEquals(step * ThemeRowGeometry.FILL, ThemeRowGeometry.size(62 * d, panel.width, n), 0.01f)
        // the empty chat's 118dp moon: still the slot (the size the character has now, whatever the keyboard does)
        assertEquals(step * ThemeRowGeometry.FILL, ThemeRowGeometry.size(118 * d, panel.width, n), 0.01f)
        // a character smaller than its slot keeps its own size
        assertEquals(30 * d, ThemeRowGeometry.size(30 * d, panel.width, n), 0.01f)
        assertTrue("neighbours never touch at rest", ThemeRowGeometry.size(200 * d, panel.width, n) < step)
    }

    @Test fun eachSitsAtItsSeatDepth() {
        val fractions = Themes.all.map { JumpCharacterGeometry.fraction(it.character!!) }
        val f = frame(home = Rect(300 * d, 1400f, 362 * d, 1400f + 62 * d), fractions = fractions)
        for ((i, t) in Themes.all.withIndex()) {
            val p = f.settled(i, hover = -1, still = false)
            val hidden = (p.foot - panel.top) / f.size
            val expected = if (t.id == ThemeId.TEEMOON) 0.45f else 0.22f
            assertEquals("${t.name}: hidden below the panel's top edge", expected, hidden, 0.02f)
            assertEquals("${t.name}: in its slot", f.centre(i), p.cx, 0.01f)
        }
        // the pop starts with each wholly behind the panel, past its corner's depth
        assertTrue(f.hiddenFoot - f.size >= panel.top + radius - 0.01f)
        for (x in listOf(panel.left + 1f, panel.left + radius / 2, panel.center.x, panel.right - 1f))
            assertFalse("a hidden character shows at $x", ThemeRowGeometry.drawsAt(Offset(x, f.hiddenFoot - f.size + 0.5f), panel, radius))
    }

    @Test fun theRowNeverDrawsOnThePanel() {
        val send = Rect(panel.right - 8 * d - 36 * d, panel.bottom - 8 * d - 36 * d, panel.right - 8 * d, panel.bottom - 8 * d)
        for (y in 0..(send.height.toInt()) step 4) for (x in 0..(send.width.toInt()) step 4)
            assertFalse("the send button's pixel ($x, $y) is drawable", ThemeRowGeometry.drawsAt(Offset(send.left + x, send.top + y), panel, radius))
        assertTrue("above the edge it draws", ThemeRowGeometry.drawsAt(Offset(panel.center.x, panel.top - 1f), panel, radius))
        assertFalse("on the panel it does not", ThemeRowGeometry.drawsAt(Offset(panel.center.x, panel.top + 1f), panel, radius))
        assertTrue("beside the corner's curve it does", ThemeRowGeometry.drawsAt(Offset(panel.left + 1f, panel.top + 2f), panel, radius))
        assertFalse("below the corners' depth it never does", ThemeRowGeometry.drawsAt(Offset(panel.left - 4f, panel.top + radius + 1f), panel, radius))
    }

    @Test fun theLabelStaysOnTheScreenAtBothEnds() {
        val screen = 412 * d; val edge = 6 * d
        for (w in listOf(60f * d, 140f * d, 300f * d)) {
            val first = ThemeRowGeometry.labelLeft(ThemeRowGeometry.slotCentre(0, panel.left, panel.width, n), w, screen, edge)
            val last = ThemeRowGeometry.labelLeft(ThemeRowGeometry.slotCentre(n - 1, panel.left, panel.width, n), w, screen, edge)
            assertTrue("$w: the first's label starts at $first", first >= edge - 0.01f)
            assertTrue("$w: the last's label ends at ${last + w}", last + w <= screen - edge + 0.01f)
        }
        // in the middle, centred on its slot
        val mid = ThemeRowGeometry.slotCentre(3, panel.left, panel.width, n)
        assertEquals(mid - 40 * d, ThemeRowGeometry.labelLeft(mid, 80 * d, screen, edge), 0.01f)
        // above the hopped, grown character, and so above the panel
        val f = frame()
        val bottom = ThemeRowGeometry.labelBottom(f.restFoot(3), f.size, f.px(ThemeRowGeometry.HOP), f.px(ThemeRowGeometry.LABEL_GAP))
        val hopped = f.settled(3, hover = 3, still = false)
        assertTrue("the label clears the hopped character's top", bottom <= hopped.foot - f.size * hopped.sy - 0.01f)
    }

    @Test fun theNeighboursLeanTowardTheHoveredSlot() {
        assertEquals(10f, ThemeRowGeometry.lean(2, 3)); assertEquals(-10f, ThemeRowGeometry.lean(4, 3))
        assertEquals(4f, ThemeRowGeometry.lean(1, 3)); assertEquals(-4f, ThemeRowGeometry.lean(5, 3))
        assertEquals(0f, ThemeRowGeometry.lean(0, 3)); assertEquals(0f, ThemeRowGeometry.lean(3, 3))
        val f = frame()
        val hovered = f.settled(3, 3, still = false)
        assertEquals("it hops", f.restFoot(3) - f.px(ThemeRowGeometry.HOP), hovered.foot, 0.01f)
        assertEquals(ThemeRowGeometry.HOVER_SCALE, hovered.sx, 0f)
        assertEquals("a neighbour rises as it leans", -f.px(ThemeRowGeometry.LEAN_LIFT), f.settled(2, 3, still = false).lift, 0.01f)
        // Reduce Motion: nothing hops, grows or leans
        for (i in 0 until n) assertEquals(RowPose(f.centre(i), f.restFoot(i)), f.settled(i, 3, still = true))
    }

    @Test fun aSessionFollowsTheFingerPastTheSlopAndKeepsOnlyANewSlot() {
        val step = panel.width / n
        val down = panel.right - 40 * d   // the seat, over the last slot
        val s = ThemeRowSession(start = 2, count = n, downX = down, slopPx = 8 * d)
        assertEquals(2, s.hover); assertFalse(s.commits)
        assertFalse("a held finger's jitter picks nothing", s.move(down - 7 * d, panel.left, panel.width)); assertEquals(2, s.hover)
        assertTrue("past the slop, the slot under the finger", s.move(down - 9 * d, panel.left, panel.width)); assertEquals(n - 1, s.hover); assertTrue(s.commits)
        assertFalse("the same slot: no tick", s.move(down - 10 * d, panel.left, panel.width))
        var ticks = 0
        for (i in (n - 2) downTo 0) if (s.move(ThemeRowGeometry.slotCentre(i, panel.left, panel.width, n), panel.left, panel.width)) ticks++
        assertEquals("one tick per slot crossed", n - 1, ticks)
        assertTrue(s.move(panel.left + step * 2.5f, panel.left, panel.width)); assertFalse("back on the start keeps nothing", s.commits)
        assertFalse("an unmeasured panel picks nothing", ThemeRowSession(0, n, 0f, 0f).move(100f, 0f, 0f))
    }

    /**
     * pm 2026-12-06 (the maintainer: "if i long press i have to also shift up to see the selections bounce"): the held finger picks by
     * x alone at any height from the row's top down to the screen's bottom; only more than 60dp above the row's top, or off
     * the window's side, cancels.
     */
    @Test fun theHeldFingerPicksByXAtAnyHeightBelowTheRowAndCancelsOnlyFarAboveOrOffTheSide() {
        val window = 412 * d; val screenBottom = 915 * d
        val size = ThemeRowGeometry.size(62 * d, panel.width, n)
        val top = ThemeRowGeometry.rowTop(panel.top, size)
        assertEquals("the row's top: a whole character on the edge", panel.top - size, top, 0.01f)
        val cancel = 60 * d
        assertEquals(60f, ThemeRowGeometry.CANCEL_ABOVE.value, 0f)
        val heights = listOf(top - cancel, top - cancel / 2, top, panel.top - 1, panel.top, panel.top + 6 * d, panel.center.y, panel.bottom,
            panel.bottom + 120 * d, screenBottom - 1)
        for (i in 0 until n) for (y in heights) {
            val x = ThemeRowGeometry.slotCentre(i, panel.left, panel.width, n)
            assertEquals("slot $i at y $y (row top $top)", i, ThemeRowGeometry.slotAt(Offset(x, y), panel, top, cancel, window, n))
        }
        // the margins beside the panel pick the end slots, as before
        assertEquals(0, ThemeRowGeometry.slotAt(Offset(1f, panel.bottom), panel, top, cancel, window, n))
        assertEquals(n - 1, ThemeRowGeometry.slotAt(Offset(window - 1f, panel.bottom), panel, top, cancel, window, n))
        // cancels: more than 60dp above the row's top, or off either side of the window
        assertEquals(null, ThemeRowGeometry.slotAt(Offset(panel.center.x, top - cancel - 1f), panel, top, cancel, window, n))
        assertEquals(null, ThemeRowGeometry.slotAt(Offset(panel.center.x, 0f), panel, top, cancel, window, n))
        assertEquals(null, ThemeRowGeometry.slotAt(Offset(-1f, panel.top), panel, top, cancel, window, n))
        assertEquals(null, ThemeRowGeometry.slotAt(Offset(window + 1f, panel.top), panel, top, cancel, window, n))
        // the session: a slide along the composer's middle picks; once cancelled it keeps nothing new
        val s = ThemeRowSession(start = 2, count = n, downX = ThemeRowGeometry.slotCentre(2, panel.left, panel.width, n), slopPx = 10 * d)
        assertEquals(true, s.track(Offset(ThemeRowGeometry.slotCentre(5, panel.left, panel.width, n), panel.center.y), panel, top, cancel, window))
        assertEquals(5, s.hover)
        // away (iOS ThemeRowPicker.move(away:)): the start shows again, one change; the row keeps the finger
        assertEquals(true, s.track(Offset(ThemeRowGeometry.slotCentre(1, panel.left, panel.width, n), top - cancel - 1f), panel, top, cancel, window))
        assertEquals("away shows the start", 2, s.hover)
    }

    /**
     * c012cb6a's Pixel smoke tour (axolotl light -> mochi, the slide at the press's height) saved nothing: the row's top came
     * from boxes measured elsewhere (clipped boundsInRoot). The press that opened the row is on the character, so its own
     * height is never above the row, whatever the boxes say: the row's top is at most the press's y.
     */
    @Test fun thePressHeightNeverCancels() {
        val window = 412 * d; val cancel = 60 * d; val size = 50 * d
        for (pressY in listOf(panel.top - 30 * d, panel.top - 120 * d, panel.top - 400 * d)) {
            val top = ThemeRowGeometry.rowTop(panel.top, size, pressY)
            assertTrue("the row's top is at most the press's y", top <= pressY)
            for (i in 0 until n) assertEquals("slot $i at the press's height $pressY", i,
                ThemeRowGeometry.slotAt(Offset(ThemeRowGeometry.slotCentre(i, panel.left, panel.width, n), pressY), panel, top, cancel, window, n))
            assertEquals("still cancels 60dp over that", null, ThemeRowGeometry.slotAt(Offset(panel.center.x, top - cancel - 1f), panel, top, cancel, window, n))
        }
        assertEquals("a press low on the character: the whole character's top", panel.top - size, ThemeRowGeometry.rowTop(panel.top, size, panel.top - 10 * d), 0.01f)
    }

    @Test fun theKeyframesStartAndEndAtRestAndTheBobStaysAboveTheSeat() {
        for (keys in listOf(ThemeRowMotion.CROUCH, ThemeRowMotion.POP_SQUISH, ThemeRowMotion.LAND)) {
            assertEquals(ThemeRowMotion.Key(0f, 1f, 1f), ThemeRowMotion.at(keys, 0f))
            assertEquals(ThemeRowMotion.Key(1f, 1f, 1f), ThemeRowMotion.at(keys, 1f))
        }
        // at each keyframe's own offset of the play (iOS RowSquish.pose: the keyframes are on the eased play, linear between)
        assertEquals(1.2f, ThemeRowMotion.at(ThemeRowMotion.POP_SQUISH, 0.35f, ThemeRowMotion.LINEAR).sy, 0.001f)   // the stretch
        assertEquals(0.84f, ThemeRowMotion.at(ThemeRowMotion.POP_SQUISH, 0.7f, ThemeRowMotion.LINEAR).sy, 0.001f)   // the squash
        assertEquals(-9f, ThemeRowMotion.at(ThemeRowMotion.WIGGLE, 0.25f, ThemeRowMotion.LINEAR).rot, 0.001f)
        for (i in 0 until n) for (ms in 0L..6_000L step 37) assertTrue(ThemeRowMotion.bob(i, ms) in -1f..0f)
        // out of phase: never all at the same height
        for (ms in 0L..4_000L step 100) assertTrue((0 until n).map { ThemeRowMotion.bob(it, ms) }.distinct().size > 1)
    }

    private fun frame(home: Rect = Rect(330 * d, 1400f, 392 * d, 1400f + 62 * d),
        fractions: List<Float> = List(n) { 0.78f }) =
        ThemeRowFrame(panel, radius, home, ThemeRowGeometry.size(home.width, panel.width, n), 412 * d, n, fractions, d)

    /** #13: a tap on the sticky row picks the slot under it on the band above the panel's top; anywhere else is outside. */
    @Test fun aTapsSlotIsOnTheBandAboveThePanel() {
        val panel = Rect(16f, 800f, 396f, 900f); val size = 50f; val hop = 16f
        assertEquals(0, ThemeRowGeometry.tapSlot(Offset(20f, 790f), panel, size, hop, 7))
        assertEquals(6, ThemeRowGeometry.tapSlot(Offset(395f, 760f), panel, size, hop, 7))
        assertEquals(3, ThemeRowGeometry.tapSlot(Offset(206f, 800f), panel, size, hop, 7))
        org.junit.Assert.assertNull("on the composer", ThemeRowGeometry.tapSlot(Offset(206f, 801f), panel, size, hop, 7))
        org.junit.Assert.assertNull("above the hopped one", ThemeRowGeometry.tapSlot(Offset(206f, 800f - size * ThemeRowGeometry.HOVER_SCALE - hop - 1f), panel, size, hop, 7))
        org.junit.Assert.assertNull("beside the panel", ThemeRowGeometry.tapSlot(Offset(10f, 790f), panel, size, hop, 7))
    }
}
