// ports: teemoonTests/ThemeRowPickerTests.swift (iOS v1.3.0; theCloseWavesOutFromThePick, liftingOnTheStartKeepsTheTheme,
//        awayShowsTheStartAndTheLiftKeepsTheTheme, liftingElsewhereCommits, reduceMotionFadesOnly,
//        theCurvesOvershootAsTheMocksDo), teemoonTests/ThemeRowFeelTests.swift (iOS v1.3.0; aSlideDuringTheOpeningPicks);
//        the motion under test is teemoon/Settings/ThemeRowPicker.swift (iOS v1.3.0).
//
// The row's close (ThemeRowRelease.kt) as pure motion, and the session's release rule (ThemeRowSession): the maintainer 2026-12-08
// (via review), "Android also doesnt have the animation after selecting character in row where it cutely hops or moves to the
// correct position". iOS's values one for one (pt → dp): the double hop with its land squashes, the sparkles from the first
// landing, the hop home with its triangular 34 dp peak (only when the seat is more than 4 dp away), the others' duck-and-drop
// wave to the row size + 6, closesAt; the same close for a lift that keeps nothing; Reduce Motion fades only and puts the
// pick at home at once. The screen is ThemeRowTest's.
package ai.teemoon.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ThemeRowReleaseTest {
    private val n = Themes.all.size
    /** 2 px a dp; a 370 dp panel (iOS's test layout), the row size 44 dp, the edge at 0. */
    private val d = 2f
    private val width = 370 * d
    private val size = 44 * d
    private val slotX = (0 until n).map { ThemeRowGeometry.slotCentre(it, 0f, width, n) }
    private val rest = Themes.all.map { ThemeRowGeometry.restFoot(0f, size, JumpCharacterGeometry.fraction(it.character!!)) }
    private val hidden = size + ThemeRowRelease.HIDDEN_BELOW * d
    /** The seat at the panel's right end: a 62 dp animal, its foot sunk as in the chat. */
    private val home = ThemeRowRelease.Home(x = width - 40 * d, foot = 14 * d, k = 62f / 44f)

    private fun settled(hover: Int) = (0 until n).map { i ->
        if (i == hover) RowPose(slotX[i], rest[i] - ThemeRowGeometry.HOP.value * d, sx = 1.3f, sy = 1.3f, alpha = 1f)
        else RowPose(slotX[i], rest[i], rot = ThemeRowGeometry.lean(i, hover), lift = if (ThemeRowGeometry.lean(i, hover) != 0f) -3 * d else 0f, alpha = 1f)
    }
    private fun close(pick: Int, reduceMotion: Boolean = false, from: List<RowPose> = settled(pick)) =
        ThemeRowRelease(pick, slotX, rest, hidden, from, reduceMotion, d)

    @Test fun theCloseWavesOutFromThePick() {
        assertEquals(listOf(175, 140, 105, 70, 35, 0, 35), (0 until n).map { ThemeRowRelease.closeDelay(it, 5) })
        val c = close(5)
        for (i in 0 until n) if (i != 5) {
            val delay = ThemeRowRelease.closeDelay(i, 5).toFloat()
            val leave = delay + ThemeRowMotion.DUCK_DELAY_MS
            // the duck squash first, linear over 0.12 s: half way, half of (1.12, 0.86)
            val half = c.pose(i, delay + ThemeRowMotion.DUCK_SQUASH_MS / 2f, home)
            assertEquals("$i ducks", 1.06f, half.sx, 0.002f); assertEquals(0.93f, half.sy, 0.002f)
            assertEquals("$i left early", rest[i], c.pose(i, leave - 1f, home).foot, 0.01f)
            assertTrue("$i did not drop", c.pose(i, leave + 100f, home).foot > rest[i])
            val end = leave + ThemeRowMotion.DUCK_MS
            assertEquals("$i shows until its drop ends", 1f, c.pose(i, end - 1f, home).alpha, 0f)
            assertEquals("$i hides at the row size + 6", hidden, c.pose(i, end, home).foot, 0.01f)
            assertEquals("$i still shows", 0f, c.pose(i, end + 1f, home).alpha, 0f)
            assertEquals("$i: the lean is gone at once", 0f, c.pose(i, 0f, home).rot, 0f)
            assertEquals("$i: the lean's lift is gone at once", 0f, c.pose(i, 0f, home).lift, 0f)
        }
        // the pick hops twice in place (26, then 18), each landing squashed, then hops home
        val pick = (0..1600).map { c.pose(5, it.toFloat(), home) }
        assertTrue("it hopped 26 dp", pick.take(380).minOf { it.foot } <= rest[5] - 26 * d + 0.5f)
        assertEquals("in its slot while it hops", slotX[5], pick[500].cx, 0.01f)
        assertEquals("the first hop's top", rest[5] - 26 * d, pick[200].foot, 0.5f)
        assertEquals("back on its seat", rest[5], pick[380].foot, 0.01f)
        assertEquals("the second hop's top", rest[5] - 18 * d, pick[550].foot, 0.5f)
        assertEquals("the hover's 1.3 is gone at once", 1f, pick[0].sx, 0f)
        for (land in listOf(380, 710, 1130)) {
            val squash = c.pose(5, land + 0.4f * ThemeRowMotion.SQUISH_MS / 1f, home)
            assertTrue("a land squash at $land: ${squash.sx}", squash.sx > 1.05f && squash.sy < 0.95f)
        }
        assertEquals(listOf(380f, 710f, 1130f), c.landings(home))
        assertEquals("home", home.x, pick[1600].cx, 0.01f)
        assertEquals("home size", home.k, pick[1600].k, 1e-4f)
        assertEquals("home foot", home.foot, pick[1600].foot, 0.01f)
        assertTrue("sparkles at +0.48 s", c.sparkle(480f) in 0f..1f)
        assertTrue("no sparkles before the first landing", c.sparkle(379f) < 0f)
        assertTrue("closesAt ${c.closesAt(home)} > 1.13 s", c.closesAt(home) > 1130f)
        assertEquals("the last landing's squash ends it", 1130f + ThemeRowMotion.SQUISH_MS, c.closesAt(home), 0.01f)
        assertEquals("the label is gone at 0.15 s", 0f, c.labelAlpha(150f), 0f)
    }

    /** The hop home: x and size eased together, the foot eased plus a triangular 34 dp peak (iOS Tween.peak). */
    @Test fun theHopHomeArcsAsATriangle() {
        val c = close(1)
        for (step in 1..19) {
            val u = step / 20f
            val ms = ThemeRowRelease.HOPS_END + u * ThemeRowMotion.HOME_MS
            val p = ThemeRowMotion.HOME.easing.transform(u)
            val pose = c.pose(1, ms, home)
            assertEquals("x at $u", slotX[1] + (home.x - slotX[1]) * p, pose.cx, 0.05f)
            assertEquals("k at $u", 1f + (home.k - 1f) * p, pose.k, 1e-3f)
            assertEquals("the foot at $u", rest[1] + (home.foot - rest[1]) * p - 34 * d * (1f - abs(2 * p - 1)), pose.foot, 0.05f)
        }
    }

    /** Within 4 dp of its seat, the pick takes no trip home and lands twice; the jump character takes over at home. */
    @Test fun nearItsSeatThePickTakesNoTripHome() {
        val near = home.copy(x = slotX[6] + 3.9f * d)
        val c = close(6)
        assertFalse(c.trips(near))
        assertEquals(listOf(380f, 710f), c.landings(near))
        assertEquals(710f + ThemeRowMotion.SQUISH_MS, c.closesAt(near), 0.01f)
        assertEquals("stays in its slot", slotX[6], c.pose(6, 1_000f, near).cx, 0.01f)
        assertEquals("on its seat in the row", rest[6], c.pose(6, 1_000f, near).foot, 0.01f)
        assertTrue(c.trips(home.copy(x = slotX[6] + 4.1f * d)))
    }

    /** A lift that keeps nothing plays the whole close: the start hops twice and sparkles in place, then goes home. */
    @Test fun liftingOnTheStartKeepsTheTheme() {
        // no slide
        val still = ThemeRowSession(start = 3, count = n, downX = 300f, slopPx = 10 * d)
        assertFalse(still.commits)
        // a finger's jitter never leaves the start
        val jitter = ThemeRowSession(start = 3, count = n, downX = 300f, slopPx = 10 * d)
        assertFalse(jitter.move(306f, 0f, width))
        assertEquals(3, jitter.hover); assertFalse(jitter.commits)
        // out and back
        val back = ThemeRowSession(start = 3, count = n, downX = slotX[3], slopPx = 10 * d)
        back.move(slotX[1], 0f, width); back.move(slotX[3], 0f, width)
        assertFalse(back.commits)
        // the close still plays, for the start
        val c = close(3)
        val feet = (0..1600).map { c.pose(3, it.toFloat(), home).foot }
        assertTrue("the start hopped 26 dp", feet.minOrNull()!! <= rest[3] - 26 * d + 0.5f)
        assertTrue("it sparkled", c.sparkle(500f) >= 0f)
        assertEquals("then home", home.x, c.pose(3, c.closesAt(home), home).cx, 0.01f)
    }

    /** Away (far above the row, or off its sides): the start shows again, the lift keeps the theme; back, x leads again. */
    @Test fun awayShowsTheStartAndTheLiftKeepsTheTheme() {
        val panel = Rect(16 * d, 1500f, 16 * d + width, 1600f)
        val top = panel.top - size; val cancel = 60 * d; val window = 402 * d
        val x = { i: Int -> ThemeRowGeometry.slotCentre(i, panel.left, panel.width, n) }
        val far = { i: Int -> Offset(x(i), top - cancel - 1f) }
        val p = ThemeRowSession(start = 0, count = n, downX = x(6), slopPx = 10 * d)
        assertEquals(true, p.track(Offset(x(4), panel.top), panel, top, cancel, window)); assertEquals(4, p.hover)
        assertEquals("away: one change, back to the start", true, p.track(far(4), panel, top, cancel, window)); assertEquals(0, p.hover)
        assertEquals("still away: no change", false, p.track(far(2), panel, top, cancel, window))
        assertFalse(p.commits)
        val q = ThemeRowSession(start = 0, count = n, downX = x(6), slopPx = 10 * d)
        q.track(far(4), panel, top, cancel, window)
        assertEquals("back from away, x leads again", true, q.track(Offset(x(3), panel.top), panel, top, cancel, window))
        assertEquals(3, q.hover); assertTrue(q.commits)
    }

    @Test fun liftingElsewhereCommits() {
        val p = ThemeRowSession(start = 0, count = n, downX = slotX[6], slopPx = 10 * d)
        assertTrue(p.move(slotX[4], 0f, width))
        assertTrue(p.commits); assertEquals(4, p.hover)
    }

    /** iOS ThemeRowFeelTests: the row takes the finger at the hold; a slide during the opening is tracked and kept. */
    @Test fun aSlideDuringTheOpeningPicks() {
        val p = ThemeRowSession(start = 2, count = n, downX = slotX[2], slopPx = 10 * d)
        assertFalse(p.settled)
        assertTrue("a slide during the opening was dropped", p.move(slotX[5], 0f, width))
        assertEquals(5, p.hover); assertTrue(p.commits)
    }

    /** Reduce Motion: the others fade out linearly over 0.18 s; nothing hops, squashes or sparkles; the pick is home at once. */
    @Test fun reduceMotionFadesOnly() {
        val from = (0 until n).map { RowPose(slotX[it], rest[it], alpha = 1f) }
        val c = close(4, reduceMotion = true, from = from)
        for (ms in 0..400 step 4) for (i in 0 until n) if (i != 4) {
            val s = c.pose(i, ms.toFloat(), home)
            assertTrue("$i moved: $s", s.sx == 1f && s.sy == 1f && s.rot == 0f && s.foot == rest[i] && s.cx == slotX[i])
        }
        assertEquals("a linear fade", 0.5f, c.pose(0, ThemeRowMotion.FADE_OUT_MS / 2f, home).alpha, 0.001f)
        assertEquals(0f, c.pose(0, ThemeRowMotion.FADE_OUT_MS.toFloat(), home).alpha, 0f)
        // the pick is home at once
        val at0 = c.pose(4, 0f, home)
        assertEquals(home.x, at0.cx, 0f); assertEquals(home.foot, at0.foot, 0f); assertEquals(home.k, at0.k, 0f)
        assertTrue("no sparkles", (0..1200).all { c.sparkle(it.toFloat()) < 0f })
        assertTrue(c.landings(home).isEmpty())
        assertEquals(ThemeRowMotion.FADE_OUT_MS.toFloat(), c.closesAt(home), 0f)
    }

    /** iOS RowSquish.pose: one easing over the whole play, then linear between the keyframes; the duck is linear. */
    @Test fun theSquashEasesThePlayOnceThenGoesLinear() {
        for (p in listOf(0.1f, 0.2f, 0.3f)) {
            val e = ThemeRowMotion.EASE_OUT.easing.transform(p)
            // the land's first keyframe is at 0.4: (1, 1) → (1.16, 0.86)
            if (e < 0.4f) assertEquals("land at $p", 1f + 0.16f * e / 0.4f, ThemeRowMotion.at(ThemeRowMotion.LAND, p).sx, 1e-4f)
        }
        assertEquals("the duck is linear", 1.06f, ThemeRowMotion.at(ThemeRowMotion.DUCK_SQUASH, 0.5f, ThemeRowMotion.LINEAR).sx, 1e-4f)
        for (keys in listOf(ThemeRowMotion.CROUCH, ThemeRowMotion.POP_SQUISH, ThemeRowMotion.LAND)) {
            assertEquals(1f, ThemeRowMotion.at(keys, 0f).sx, 0f); assertEquals(1f, ThemeRowMotion.at(keys, 1f).sy, 0f)
        }
    }

    @Test fun theCurvesOvershootAsTheMocksDo() {
        val pop = (0..100).map { ThemeRowMotion.POP.easing.transform(it / 100f) }
        assertTrue("the pop overshoots its seat", pop.maxOrNull()!! > 1.1f)
        assertEquals(0.5f, ThemeRowMotion.HOME.easing.transform(0.5f), 1e-4f)
        assertEquals(0.3f, ThemeRowMotion.LINEAR.easing.transform(0.3f), 1e-4f)
        // the pick's hops: the ups rise fast, the downs fall slow-then-fast
        assertTrue(ThemeRowMotion.UP.easing.transform(0.5f) > 0.7f && ThemeRowMotion.DOWN.easing.transform(0.5f) < 0.3f)
    }
}
