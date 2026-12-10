// ports: teemoon/Settings/ThemeRowPicker.swift (iOS v1.2.0; ThemeRowPicker.close(at:), closesAt, sparkles(at:), Tween's
//        peak, RowSquish.land/.duck), teemoon/Views/Chat/JumpCharacterView.swift (iOS v1.2.0; :84, the row stays up until
//        closesAt, then the jump character draws at home), teemoon/Settings/JumpCharacter.swift (iOS v1.2.0; :423,
//        releaseRow: the pick is saved; back on the start the preview ends and nothing is saved). Release semantics as at
//        iOS release/1.1.2 c406bd37 (a lift during the opening closes at once; ThemeRowFeelTests.aSlideDuringTheOpeningPicks).
//
// The row's close, as pure motion (ThemeRowReleaseTest): every slot's pose at each ms after the lift. The maintainer 2026-12-08 (via
// pm): "Android also doesnt have the animation after selecting character in row where it cutely hops or moves to the correct
// position". The motion was settled on iOS; this is its values, one for one (pt → dp).
//
// - The pick double-hops where it is (up 26, down; up 18, down: 0.71 s), lands with a squash after each descent, and
//   sparkles from the first landing. Then, only if its seat is more than 4 dp away, it hops home along the edge in 0.42 s:
//   x eased, the foot eased plus a TRIANGULAR 34 dp peak at the middle (iOS Tween: peak·(1−|2p−1|), added to the eased
//   value: the mock's arc; a sine would round the top the mock keeps pointed), its size eased to the seat's, and a third
//   landing. Close to home already, it takes no trip: the jump character draws at home once the close ends.
// - The others, each after |i − pick| × 35 ms (a wave out from the pick): a duck squash (0.12 s, LINEAR, the one squash
//   that is), then 90 ms later the foot drops to hidden (the row size + 6: the top 6 under the edge) and, as it ends, the
//   alpha cuts to 0 in one step.
// - Lean and lift are zeroed at the lift, and the bob stops (it is the open row's only): iOS sets them, it eases nothing.
// - The label fades out over 0.15 s from the lift.
// - The close is the same whether the lift keeps a theme or not: back on the start (no slide, a jitter within the slop,
//   out and back, away) the start plays the whole close in place and goes home; the caller restores the theme and saves
//   nothing (JumpCharacter.swift:423). A cancel that only ducked the others read as nothing happening.
// - Reduce Motion: nothing hops, squashes or sparkles; the others fade out linearly over 0.18 s; the pick is at home at once.
// - [closesAt]: the end of every track, and of the last landing's squash. The row draws until then; the jump character
//   takes over at home after (the seat stays hidden while the row is up).
package ai.teemoon.app

import androidx.compose.ui.util.lerp
import kotlin.math.abs

/**
 * The close from a lift on [pick] (the start, when nothing is kept): [slotX] each slot's centre, [rest] each slot's foot at
 * its seat depth, [hidden] the foot behind the panel, all in the motion's own space (the panel's top edge at 0, px);
 * [from] every slot's pose at the lift; [dp] px per dp. The seat ([Home]) is read per frame: the kept theme's seat lands
 * as the lift recomposes the chat.
 */
class ThemeRowRelease(
    val pick: Int,
    private val slotX: List<Float>,
    private val rest: List<Float>,
    private val hidden: Float,
    private val from: List<RowPose>,
    val reduceMotion: Boolean,
    private val dp: Float,
    private val labelFrom: Float = 1f,
) {
    /** The seat: the jump character's centre, foot and size (as a scale of the row's size). */
    data class Home(val x: Float, val foot: Float, val k: Float)

    private val n = slotX.size

    /** The pick hops home only when its seat is more than [TRIP_MIN] away (iOS: `abs(home − x) > 4`). */
    fun trips(home: Home): Boolean = !reduceMotion && abs(home.x - slotX[pick]) > TRIP_MIN * dp

    /** The pick's landings (each plays [ThemeRowMotion.LAND]): after the first descent, the double hop's end, home. */
    fun landings(home: Home): List<Float> = when {
        reduceMotion -> emptyList()
        trips(home) -> listOf(FIRST_LAND, HOPS_END, HOPS_END + ThemeRowMotion.HOME_MS)
        else -> listOf(FIRST_LAND, HOPS_END)
    }

    /** When the close has ended and the row can go (ms after the lift). */
    fun closesAt(home: Home): Float {
        if (reduceMotion) return ThemeRowMotion.FADE_OUT_MS.toFloat()
        val others = (0 until n).filter { it != pick }.maxOfOrNull { closeDelay(it, pick) + ThemeRowMotion.DUCK_DELAY_MS + ThemeRowMotion.DUCK_MS }?.toFloat() ?: 0f
        val pickEnd = if (trips(home)) HOPS_END + ThemeRowMotion.HOME_MS else HOPS_END
        return maxOf(others, pickEnd, landings(home).last() + ThemeRowMotion.SQUISH_MS)
    }

    /** The sparkles' eased progress (0..1) at [ms], or −1 when none show. */
    fun sparkle(ms: Float): Float {
        if (reduceMotion || ms < FIRST_LAND || ms >= FIRST_LAND + ThemeRowMotion.SPARKLE_MS) return -1f
        return ease(ThemeRowMotion.EASE_OUT, (ms - FIRST_LAND) / ThemeRowMotion.SPARKLE_MS)
    }

    /** The label's alpha: from where it was, out over [ThemeRowMotion.LABEL_OUT_MS]. */
    fun labelAlpha(ms: Float): Float = lerp(labelFrom, 0f, (ms / ThemeRowMotion.LABEL_OUT_MS).coerceIn(0f, 1f))

    /** Slot [i]'s pose [ms] after the lift. Lean, lift and the hover's 1.3 are gone at once. */
    fun pose(i: Int, ms: Float, home: Home): RowPose = if (i == pick) pickPose(ms, home) else otherPose(i, ms)

    private fun otherPose(i: Int, ms: Float): RowPose {
        val f = from[i]
        if (reduceMotion) return RowPose(f.cx, f.foot, f.k, alpha = lerp(f.alpha, 0f, (ms / ThemeRowMotion.FADE_OUT_MS).coerceIn(0f, 1f)))
        val d = closeDelay(i, pick).toFloat()
        val leave = d + ThemeRowMotion.DUCK_DELAY_MS
        val end = leave + ThemeRowMotion.DUCK_MS
        val foot = tweenValue(f.foot, hidden, ms, leave, ThemeRowMotion.DUCK_MS.toFloat(), ThemeRowMotion.DUCK)
        val sq = if (ms >= d && ms < d + ThemeRowMotion.DUCK_SQUASH_MS)
            ThemeRowMotion.at(ThemeRowMotion.DUCK_SQUASH, (ms - d) / ThemeRowMotion.DUCK_SQUASH_MS, ThemeRowMotion.LINEAR) else null
        // the alpha cuts to 0 in one step as the drop ends (iOS: opacity.go(to: 0, at: foot.end, duration: 0))
        return RowPose(f.cx, foot, f.k, sx = sq?.sx ?: 1f, sy = sq?.sy ?: 1f, alpha = if (ms >= end) 0f else 1f)
    }

    private fun pickPose(ms: Float, home: Home): RowPose {
        val f = from[pick]
        if (reduceMotion) return RowPose(home.x, home.foot, home.k, alpha = 1f)
        val r = rest[pick]
        val x0 = slotX[pick]
        // a lift during the opening: the pick still finishes its way to its slot (iOS's x and size tracks run on)
        var x = tweenValue(f.cx, x0, ms, 0f, ThemeRowMotion.TO_SLOT_MS.toFloat(), ThemeRowMotion.TO_SLOT)
        var k = tweenValue(f.k, 1f, ms, 0f, ThemeRowMotion.TO_SLOT_MS.toFloat(), ThemeRowMotion.TO_SLOT)
        // the double hop in place: from wherever the foot was (the hovered hop's 16), each leg from the last one's end
        var foot = when {
            ms < UP_ONE_END -> tweenValue(f.foot, r - ThemeRowGeometry.HOP_ONE.value * dp, ms, 0f, ThemeRowMotion.UP_ONE_MS.toFloat(), ThemeRowMotion.UP)
            ms < FIRST_LAND -> tweenValue(r - ThemeRowGeometry.HOP_ONE.value * dp, r, ms, UP_ONE_END, ThemeRowMotion.DOWN_ONE_MS.toFloat(), ThemeRowMotion.DOWN)
            ms < UP_TWO_END -> tweenValue(r, r - ThemeRowGeometry.HOP_TWO.value * dp, ms, FIRST_LAND, ThemeRowMotion.UP_TWO_MS.toFloat(), ThemeRowMotion.UP)
            else -> tweenValue(r - ThemeRowGeometry.HOP_TWO.value * dp, r, ms, UP_TWO_END, ThemeRowMotion.DOWN_TWO_MS.toFloat(), ThemeRowMotion.DOWN)
        }
        if (trips(home) && ms >= HOPS_END) {
            val p = ease(ThemeRowMotion.HOME, ((ms - HOPS_END) / ThemeRowMotion.HOME_MS).coerceIn(0f, 1f))
            x = lerp(x0, home.x, p)
            foot = lerp(r, home.foot, p) - ThemeRowGeometry.HOME_ARC.value * dp * (1f - abs(2f * p - 1f))
            k = lerp(1f, home.k, p)
        }
        val landing = landings(home).lastOrNull { ms >= it && ms < it + ThemeRowMotion.SQUISH_MS }
        val sq = landing?.let { ThemeRowMotion.at(ThemeRowMotion.LAND, (ms - it) / ThemeRowMotion.SQUISH_MS) }
        return RowPose(x, foot, k, sx = sq?.sx ?: 1f, sy = sq?.sy ?: 1f, alpha = 1f)
    }

    companion object {
        /** dp: closer than this, the pick takes no trip home. */
        const val TRIP_MIN = 4f
        /** The others' hidden foot below the edge: the row size + 6 (iOS ThemeRowLayout.hidden: the top 6 pt under the edge). */
        const val HIDDEN_BELOW = 6f
        private const val UP_ONE_END = ThemeRowMotion.UP_ONE_MS.toFloat()
        /** The first landing: up and down once (0.38 s); the sparkles start here. */
        const val FIRST_LAND = (ThemeRowMotion.UP_ONE_MS + ThemeRowMotion.DOWN_ONE_MS).toFloat()
        private const val UP_TWO_END = FIRST_LAND + ThemeRowMotion.UP_TWO_MS
        /** The double hop's end (0.71 s): the second landing, and the trip home's start. */
        const val HOPS_END = FIRST_LAND + ThemeRowMotion.UP_TWO_MS + ThemeRowMotion.DOWN_TWO_MS
        /** The wave out from the pick (iOS ThemeRowMotion.closeDelay): 35 ms a slot. */
        fun closeDelay(i: Int, pick: Int): Int = abs(i - pick) * ThemeRowMotion.DUCK_STAGGER_MS

        fun ease(c: Curve, p: Float): Float = if (p <= 0f) 0f else if (p >= 1f) 1f else c.easing.transform(p)
        /** iOS Tween.value: [from] before [start], [to] after its end, the curve between. */
        fun tweenValue(from: Float, to: Float, ms: Float, start: Float, dur: Float, c: Curve): Float =
            if (ms <= start) from else if (dur <= 0f || ms >= start + dur) to else lerp(from, to, ease(c, (ms - start) / dur))
    }
}
