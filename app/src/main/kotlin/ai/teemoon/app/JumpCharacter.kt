// design: Android leads (1.2.0 jump characters; via pm 2026-11-30). The maintainer: "Should we have the cat or other icon act as the
//         scroll to latest button instead and provide a cute animation when pressed?", "we would need something similar to
//         the cat in all themes", "Like the danish cookie can, a coconut, etc"; variant A (the badge cue) picked for the
//         first look. Then: "Also the interaction to change themes should be easier ... What if long press cat or other
//         icon and drag left and right allows quick retheming?" (pm's spec: the character always at the composer's corner;
//         a long press opens a strip of every theme, a drag re-themes live, the release saves, back to the start cancels).
//         iOS ports from this commit and settles its own motion.
//         Then (the maintainer 2026-12-01): "the animations for the characters should indicate that you can press it to scroll to
//         bottom, so i dont think they should animate when its already at the bottom. animating after touching either at
//         the bottom or not is fine. there's also a chevron visible on the android next to the character that shouldnt be
//         there". pm's spec: the beckon (the bob) runs only while the jump is available; every tap plays the reaction; the
//         badge is gone (the beckon is the cue); under Reduce Motion a static pose ([JumpReactions.cue]) stands in for it.
//         Then: "some of the character like the moon are covered by the composer. is that correct? it looks weird". pm's
//         spec: the characters are buttons now, so each is drawn WHOLE, IN FRONT of the composer, sitting on its top edge;
//         the whole character is the target; never over the send button or the chips. No reaction goes behind the panel
//         any more: where one dropped behind it, it now presses down on the edge like a button and springs back.
//         Then (the maintainer 2026-12-02, "Yes" via pm): the long press opens the Animal Crossing theme wheel, not the strip. Then
//         (the maintainer 2026-12-03, "row"; and testing the dev install: "Long press on character should show the row of
//         characters"): the long press opens the row along the composer (ThemeRow.kt), which replaces the wheel.
//         Then (the maintainer's pick 2026-12-01, via pm): "animals PEEK, objects stand WHOLE"; of the creatures' old look, "It used
//         to be half hidden by the composer which was nice". The seat is theme data (ThemeCharacter.seat): a peeker is drawn
//         BENEATH the composer, its top MascotPlacement.PEEK above the edge and the rest covered by the opaque panel (never
//         clipped by a box of its own); a stander as above. Either way the target is the part above the edge.
//         Then (the maintainer 2026-12-02, via pm: "Original idle everywhere" + "Keep the original face"; superseding 2026-12-01's "no
//         animation at the bottom"): the first version's idle runs at ALL times, at the bottom too: the mascot's bob
//         (ThemeDecor.kt 1a060ad6, ThemeMascotImage: 3dp each way over 2.4 s, eased), now on every character, lifted so it
//         travels 0..−2×BOB and the foot never goes below the edge. Scrolled up, the beckon ADDS motion only (a hop-hop over the
//         bob, [JumpReactions.beckon]); the face is the drawable's own in every frame (no character ever had another face, a
//         blink or moving z's: the nap cat's z's are in its drawing). Reduce Motion: no idle, and the still cue while the jump
//         is available.
//
// The character is theme DATA (ThemeSpec.character): a drawable, a tap reaction and a seat. Nothing here names a theme. It
// sits on the composer's top edge at its right corner, standing whole in front of it or peeking from behind it (the
// composer block reserves the strip above the edge, so no transcript text is ever under it), and is the jump-to-latest control when the jump would
// show (JumpToLatestState's rule, unchanged): it beckons, a tap takes the same jump as the plain button and plays the
// theme's reaction. In a mascot theme the mascot IS the character (one composable). On a trust surface there is none: the
// plain button (themeDecorAllowed).
package ai.teemoon.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

// ── the words ───────────────────────────────────────────────────────────────────────────────────────────────────────

/**
 * The quick theme switch's TalkBack actions. Final: the maintainer 2026-11-30, AskUserQuestion "Yes, as written". The
 * row itself shows only the approved theme names (ThemeId.label), and an action announces the name.
 */
object ThemeSwitchCopy {
    const val NEXT = "next theme"
    const val PREVIOUS = "previous theme"
}

// ── the geometry ────────────────────────────────────────────────────────────────────────────────────────────────────

object JumpCharacterGeometry {
    /** The touch target is never under Android's 48dp minimum, however little of the character shows. */
    val TARGET_MIN = 48.dp

    /**
     * How much of a [size] character shows above the panel, by its [seat] (theme data, ThemeCharacter.seat). STAND: all of
     * it (the maintainer 2026-12-01: "some of the character like the moon are covered by the composer ... it looks weird"), its foot
     * on the panel's top edge. PEEK: MascotPlacement.PEEK of it, the kit's mascot.peekFraction (0.78, the creatures' old look:
     * The maintainer 2026-12-01, "It used to be half hidden by the composer which was nice"), the rest behind the composer. The
     * composer block reserves this strip.
     */
    fun visible(size: Dp, seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Dp = size * fraction(seat, peek)
    /**
     * The share of the character above the panel's top edge: a peeker's [peek] (its own depth, theme data:
     * ThemeCharacter.peek, the kit's 0.78 unless the character says otherwise — teemoon's moon rises deeper), a stander's all.
     */
    fun fraction(seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Float = if (seat == CharacterSeat.PEEK) peek else 1f
    /** [character]'s share above the edge, by its seat and its own depth. */
    fun fraction(character: ThemeCharacter): Float = fraction(character.seat, character.peek)

    /**
     * The touch target, centred on the drawing, its foot on the panel's top: at least [TARGET_MIN], and wide and tall
     * enough to hold the drawing's VISIBLE part (above the panel) in every pose it stands in ([reach]): the box at rest, the
     * idle's bob at its peak, the beckon's hop on top of it and Reduce Motion's leaning cue. A peeker's hidden part is
     * under the composer and never in the target: a touch there is the composer's. iOS found a character drawn
     * outside its (zero-height) frame took no taps; here the visible drawing never leaves its target (JumpCharacterLogicTest,
     * JumpCharacterTest.aTouchAnywhereOnTheDrawingTakesTheJump, CharacterSeatTest).
     */
    fun targetWidth(size: Dp, seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Dp = maxOf(TARGET_MIN, size, (reach(size, seat, peek).first * 2).dp)
    fun targetHeight(size: Dp, seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Dp = maxOf(TARGET_MIN, visible(size, seat, peek), reach(size, seat, peek).second.dp)

    /**
     * How far the drawing's visible part reaches (dp) from the foot of its strip (the panel's top edge, [visible] below the
     * box's top): sideways (either way, from the box's centre) and up, through the standing poses (the graphicsLayer: scale
     * and turn about the pivot, then the translation). The posed box is cut at the edge (its corners above it, and where
     * its sides cross it): below the edge it is over the panel (a stander) or behind it (a peeker), not counted.
     */
    fun reach(size: Dp, seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Pair<Float, Float> {
        val s = size.value; val edge = visible(size, seat, peek).value
        var side = s / 2; var up = edge
        fun take(x: Float, y: Float) { side = maxOf(side, kotlin.math.abs(x - s / 2)); up = maxOf(up, edge - y) }
        // the idle's top, the beckon's hop over it, and the cue (the lift, the hop and the lean are every kind's)
        for ((pose, bob) in listOf(JumpPose() to -2 * MascotMotion.BOB.value, JumpPose(dy = -JumpReactions.BECKON_HOP) to -2 * MascotMotion.BOB.value,
            JumpReactions.cue(JumpReaction.TIP_AND_DROP) to 0f)) {
            val ox = pose.pivotX * s; val oy = pose.pivotY * s
            val r = Math.toRadians(pose.rotation.toDouble()); val cos = kotlin.math.cos(r).toFloat(); val sin = kotlin.math.sin(r).toFloat()
            val pts = listOf(0f to 0f, s to 0f, s to s, 0f to s).map { (cx, cy) ->   // round the box, in order
                val x = (cx - ox) * pose.scaleX; val y = (cy - oy) * pose.scaleY
                (x * cos - y * sin + ox + pose.dx * s) to (x * sin + y * cos + oy + pose.dy * s + bob)
            }
            for (i in pts.indices) {
                val (ax, ay) = pts[i]; val (bx, by) = pts[(i + 1) % pts.size]
                if (ay < edge) take(ax, ay)
                if ((ay < edge) != (by < edge)) take(ax + (bx - ax) * (edge - ay) / (by - ay), edge)
            }
        }
        return side to up
    }

    /**
     * The smallest the character's VISIBLE part draws (kit 0.1.6 engine.mascot.minSize): a stander's whole size, a peeker's
     * part above the edge (so a peeker is never under MIN_SIZE / PEEK). A character smaller by nature keeps its own size.
     */
    val MIN_SIZE get() = MascotFit.MIN_SIZE
    /** The smallest a [seat]'s character draws: its visible part is then [MIN_SIZE]. */
    fun minSize(seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Dp = MIN_SIZE / fraction(seat, peek)

    /**
     * The size the character rests at before the band's fit: its one size ([ThemeCharacter.drawn]), the same in every state.
     * pm 2026-12-05 (after the maintainer: "the moon icon (and perhaps others) is still oversized when the keyboard is showing"): the
     * empty chat draws the chat's size too (it drew a larger slot, 118dp for the moon and 96dp for the animals, which stayed
     * oversized with the keyboard up), so neither the keyboard nor the first send changes it. That keeps pm 2026-12-03's rule
     * (the maintainer on 2959b997: "Character shrinks when keyboard showing"): the keyboard never resizes the character. The target may
     * be larger than the drawing (≥48dp), the drawing is not.
     */
    fun natural(character: ThemeCharacter): Dp = character.drawn

    /**
     * The character's size when [bandDp] is what the window leaves above the composer (MascotPlacement.shows's band). It is the
     * jump and the theme switch, so it NEVER hides as a mascot did with the keyboard up (the maintainer, 2026-11-30: "with keyboard
     * showing we lose the cat etc icons on composer"): it shrinks so the band keeps MascotPlacement.MIN_BAND under its strip
     * ([visible]), down to [minSize], and below that stands at [minSize] anyway.
     */
    fun fit(natural: Dp, bandDp: Float, seat: CharacterSeat, peek: Float = MascotPlacement.PEEK): Dp {
        val room = ((bandDp - MascotPlacement.MIN_BAND.value) / fraction(seat, peek)).dp
        return minOf(natural, room).coerceAtLeast(minOf(natural, minSize(seat, peek)))
    }
}

// ── the reactions (pure: the pose at a progress, so the JVM can hold every one) ─────────────────────────────────────

/**
 * The pose of a character: offsets in its own size (+[dy] is down, toward the panel: no reaction goes below 0, the edge it
 * stands on), a rotation in degrees, scales about ([pivotX], [pivotY]) of its box, and the [part]'s own offset, rotation,
 * alpha and scale (the tin's lid, the coconut's splash).
 */
data class JumpPose(val dx: Float = 0f, val dy: Float = 0f, val rotation: Float = 0f, val scaleX: Float = 1f, val scaleY: Float = 1f,
    val pivotX: Float = 0.5f, val pivotY: Float = 1f,
    val partDy: Float = 0f, val partRotation: Float = 0f, val partAlpha: Float = 1f, val partScale: Float = 1f) {
    /** Whether anything moves (the pivot and the part's alpha are not movement). */
    val moves: Boolean get() = dx != 0f || dy != 0f || rotation != 0f || scaleX != 1f || scaleY != 1f || partDy != 0f || partRotation != 0f || partScale != 1f
}

object JumpReactions {
    /** How far a press squashes the character down onto the edge (its height, about its foot), and widens it. */
    const val PRESS = 0.2f

    /** At rest: the coconut's splash is hidden; every other part shows. */
    fun rest(kind: JumpReaction): JumpPose = if (kind == JumpReaction.BOUNCE_AND_SPLASH) JumpPose(partAlpha = 0f) else JumpPose()

    private fun seg(p: Float, a: Float, b: Float) = ((p - a) / (b - a)).coerceIn(0f, 1f)
    private fun easeIn(x: Float) = x * x
    private fun easeOut(x: Float) = 1f - (1f - x) * (1f - x)
    private fun s(x: Float) = sin(x * PI).toFloat()
    /** A press over 0..1 of [a]: squashed down onto the edge at the middle (about its foot), back to its size at the ends. */
    private fun press(a: Float, base: JumpPose) = s(a).let { base.copy(scaleY = 1f - PRESS * it, scaleX = 1f + PRESS * 0.6f * it, pivotY = 1f) }
    /** A small hop up off the edge over 0..1 of [a], [h] of its height at the top. */
    private fun hop(a: Float, h: Float, base: JumpPose) = base.copy(dy = -h * s(a))

    /**
     * The pose at [p] (0..1) through [kind]. Every reaction starts and ends at [rest], and stays on or above the edge it
     * stands on: no dy below 0, scales about the foot, and a turn about the foot's corner on the side it turns to
     * ([onTheEdge]), so no corner swings down over the composer (the send button is right under the character).
     */
    fun pose(kind: JumpReaction, p: Float): JumpPose = onTheEdge(raw(kind, p))

    /** A turn pivots on the foot's corner it turns toward (clockwise: the right one), so the box never dips below its foot. */
    private fun onTheEdge(q: JumpPose): JumpPose = when {
        q.rotation > 0f -> q.copy(pivotX = 1f, pivotY = 1f)
        q.rotation < 0f -> q.copy(pivotX = 0f, pivotY = 1f)
        else -> q
    }

    private fun raw(kind: JumpReaction, p: Float): JumpPose {
        val rest = rest(kind)
        if (p <= 0f || p >= 1f) return rest
        return when (kind) {
            // the moon tips back, rights itself, presses down on the edge and hops off it
            JumpReaction.TIP_AND_DROP -> when {
                p < 0.3f -> rest.copy(rotation = -40f * easeOut(seg(p, 0f, 0.3f)))
                p < 0.5f -> rest.copy(rotation = -40f * (1f - easeOut(seg(p, 0.3f, 0.5f))))
                p < 0.75f -> press(seg(p, 0.5f, 0.75f), rest)
                else -> hop(seg(p, 0.75f, 1f), 0.15f, rest)
            }
            // the boat bobs, sails a little to the right and back, then presses down on the edge
            JumpReaction.BOB_AND_SAIL -> when {
                p < 0.35f -> hop(seg(p, 0f, 0.35f) * 2f % 1f, 0.08f, rest)
                p < 0.7f -> seg(p, 0.35f, 0.7f).let { rest.copy(dx = 0.12f * s(it), rotation = 8f * s(it)) }
                else -> press(seg(p, 0.7f, 1f), rest)
            }
            // the ink drop stretches up, squashes down onto the edge and springs back
            JumpReaction.STRETCH_AND_DRIP -> when {
                p < 0.3f -> easeOut(seg(p, 0f, 0.3f)).let { rest.copy(scaleY = 1f + 0.35f * it, scaleX = 1f - 0.2f * it, pivotY = 1f) }
                p < 0.55f -> seg(p, 0.3f, 0.55f).let { rest.copy(scaleY = 1.35f - 0.6f * easeIn(it), scaleX = 0.8f + 0.35f * it, pivotY = 1f) }
                else -> easeOut(seg(p, 0.55f, 1f)).let { rest.copy(scaleY = 0.75f + 0.25f * it, scaleX = 1.15f - 0.15f * it, pivotY = 1f) }
            }
            // the coconut hops up, lands with a squash and a splash, and hops once more
            JumpReaction.BOUNCE_AND_SPLASH -> when {
                p < 0.2f -> rest.copy(dy = -0.25f * easeOut(seg(p, 0f, 0.2f)))
                p < 0.35f -> rest.copy(dy = -0.25f * (1f - easeIn(seg(p, 0.2f, 0.35f))))
                p < 0.5f -> seg(p, 0.35f, 0.5f).let { press(it, rest).copy(partAlpha = s(it * 0.5f), partScale = 0.6f + 0.6f * it) }
                p < 0.65f -> seg(p, 0.5f, 0.65f).let { rest.copy(partAlpha = 1f - it, partScale = 1.2f) }
                else -> hop(seg(p, 0.65f, 1f), 0.1f, rest)
            }
            JumpReaction.WAKE_HOP_PAT -> when {
                p < 0.2f -> s(seg(p, 0f, 0.2f)).let { rest.copy(scaleY = 1f + 0.08f * it, scaleX = 1f - 0.04f * it) }
                p < 0.5f -> rest.copy(dy = -0.3f * s(seg(p, 0.2f, 0.5f)))
                p < 0.65f -> s(seg(p, 0.5f, 0.65f)).let { rest.copy(scaleY = 1f - 0.14f * it, scaleX = 1f + 0.1f * it) }
                p < 0.8f -> s(seg(p, 0.65f, 0.8f)).let { rest.copy(scaleY = 1f - 0.06f * it, scaleX = 1f + 0.04f * it) }
                else -> rest
            }
            JumpReaction.SQUISH_HOP -> when {
                p < 0.2f -> seg(p, 0f, 0.2f).let { rest.copy(scaleX = 1f + 0.15f * it, scaleY = 1f - 0.15f * it) }
                p < 0.55f -> s(seg(p, 0.2f, 0.55f)).let { rest.copy(dy = -0.38f * it, scaleX = 1.15f - 0.23f * it, scaleY = 0.85f + 0.25f * it) }
                p < 0.75f -> easeOut(seg(p, 0.55f, 0.75f)).let { rest.copy(scaleX = 1.15f - 0.15f * it, scaleY = 0.85f + 0.15f * it) }
                else -> rest
            }
            JumpReaction.FLOAT_DOWN -> when {
                p < 0.35f -> seg(p, 0f, 0.35f).let { rest.copy(dy = -0.18f * easeOut(it), dx = 0.04f * s(it), rotation = 4f * s(it)) }
                else -> seg(p, 0.35f, 1f).let { b -> rest.copy(dy = -0.18f * (1f - b * b * (3f - 2f * b)), dx = -0.04f * s(b * 2f) * (1f - b), rotation = -4f * s(b * 2f) * (1f - b)) }
            }
            // the bun presses down while its steam puffs up and fades; then the steam comes back in place
            JumpReaction.STEAM_PUFF -> when {
                p < 0.3f -> seg(p, 0f, 0.3f).let { press(it, rest).copy(partDy = -0.08f * easeOut(it), partAlpha = 1f - 0.5f * it) }
                p < 0.6f -> seg(p, 0.3f, 0.6f).let { rest.copy(partDy = -0.08f - 0.1f * easeOut(it), partAlpha = 0.5f * (1f - it)) }
                else -> seg(p, 0.6f, 1f).let { rest.copy(partAlpha = easeOut(it)) }
            }
            // the frog crouches, leaps up stretched, lands with a squash
            JumpReaction.LEAP -> when {
                p < 0.2f -> s(seg(p, 0f, 0.2f) * 0.5f).let { rest.copy(scaleY = 1f - 0.14f * it, scaleX = 1f + 0.1f * it) }
                p < 0.6f -> seg(p, 0.2f, 0.6f).let { a -> rest.copy(dy = -0.4f * s(a), scaleY = 0.86f + 0.14f * a + 0.08f * s(a), scaleX = 1.1f - 0.1f * a - 0.05f * s(a)) }
                p < 0.8f -> s(seg(p, 0.6f, 0.8f)).let { rest.copy(scaleY = 1f - 0.12f * it, scaleX = 1f + 0.08f * it) }
                else -> rest
            }
            // the sloth sways slowly over to one side and back
            JumpReaction.SLOW_SWAY -> seg(p, 0f, 0.95f).let { a -> rest.copy(rotation = 10f * s(a * a * (3f - 2f * a))) }
            // the axolotl rocks side to side, three times, smaller each time
            JumpReaction.WIGGLE -> if (p < 0.85f) seg(p, 0f, 0.85f).let { a -> rest.copy(rotation = 9f * sin(a * 6f * PI).toFloat() * (1f - a)) } else rest
            // the shiba's ears flick up twice, then it hops
            JumpReaction.EAR_FLICK_HOP -> when {
                p < 0.3f -> rest.copy(partDy = -0.06f * s((seg(p, 0f, 0.3f) * 2f) % 1f))
                p < 0.45f -> press(seg(p, 0.3f, 0.45f), rest)
                p < 0.85f -> hop(seg(p, 0.45f, 0.85f), 0.25f, rest)
                else -> rest
            }
            // the rice ball is pressed down twice, the second time softer
            JumpReaction.SQUISH -> when {
                p < 0.4f -> s(seg(p, 0f, 0.4f)).let { rest.copy(scaleY = 1f - 0.18f * it, scaleX = 1f + 0.12f * it) }
                p < 0.75f -> s(seg(p, 0.4f, 0.75f)).let { rest.copy(scaleY = 1f - 0.09f * it, scaleX = 1f + 0.06f * it) }
                else -> rest
            }
            // the straw bobs up out of the lid twice, then the cup hops
            JumpReaction.STRAW_BOB -> when {
                p < 0.55f -> rest.copy(partDy = -0.12f * s((seg(p, 0f, 0.55f) * 2f) % 1f))
                p < 0.9f -> hop(seg(p, 0.55f, 0.9f), 0.12f, rest)
                else -> rest
            }
        }
    }

    /** The beckon's first hop, in the character's height (the second is [BECKON_SECOND] of it). */
    const val BECKON_HOP = 0.1f
    const val BECKON_SECOND = 0.6f

    /**
     * The beckon at [p] (0..1 through one [MascotMotion.PERIOD_MS] cycle) while the jump is available, over the idle's bob:
     * two hops up off the seat (the first [BECKON_HOP] of its height, the second smaller) in the first 40%, then rest. Motion
     * only (the maintainer 2026-12-02 via pm, "Keep the original face"): the whole character moves up; nothing scales, turns, swaps,
     * shows or hides, so its face is the original's in every frame. It never goes below the edge (dy ≤ 0).
     */
    fun beckon(kind: JumpReaction, p: Float): JumpPose {
        val rest = rest(kind)
        val h = when {
            p <= 0f || p >= 0.4f -> 0f
            p < 0.2f -> BECKON_HOP * s(seg(p, 0f, 0.2f))
            else -> BECKON_HOP * BECKON_SECOND * s(seg(p, 0.2f, 0.4f))
        }
        return if (h == 0f) rest else rest.copy(dy = -h)
    }

    /** How far [cue] stands the character up (in its own size), and how far it leans (degrees). */
    const val CUE_LIFT = 0.12f
    const val CUE_LEAN = -8f

    /**
     * Reduce Motion's stand-in for the beckon, while the jump is available: a static pose, the character stood up a little
     * out of the composer and leaning, so "there is more below" reads without anything moving. Drawn as a snap, never eased.
     */
    fun cue(kind: JumpReaction): JumpPose = rest(kind).copy(dy = -CUE_LIFT, rotation = CUE_LEAN)
}

/** The pose drawn now, read by the motion check (JumpCharacterTest). */
val JumpCharacterPose = SemanticsPropertyKey<JumpPose>("JumpCharacterPose")
var SemanticsPropertyReceiver.jumpCharacterPose by JumpCharacterPose

/**
 * What the character does to say "tap to jump", over its idle: nothing more (at the bottom), the running beckon (the hops), or
 * Reduce Motion's still cue.
 */
enum class JumpBeckon { NONE, MOVING, STILL }

/** The beckon in force and the idle bob's offset now (dp), read by the motion check (JumpCharacterTest) and the theme sweep. */
val JumpCharacterBeckon = SemanticsPropertyKey<JumpBeckon>("JumpCharacterBeckon")
var SemanticsPropertyReceiver.jumpCharacterBeckon by JumpCharacterBeckon
val JumpCharacterBob = SemanticsPropertyKey<Float>("JumpCharacterBob")
var SemanticsPropertyReceiver.jumpCharacterBob by JumpCharacterBob

/** Whether the idle (the first version's bob) runs, read by the motion check and the sweep: always, unless Reduce Motion. */
val JumpCharacterIdle = SemanticsPropertyKey<Boolean>("JumpCharacterIdle")
var SemanticsPropertyReceiver.jumpCharacterIdle by JumpCharacterIdle

/**
 * The idle runs at all times (the maintainer 2026-12-02 via pm: "Original idle everywhere"), never under Reduce Motion, and never in
 * a picture of a chat ([LocalCharacterIdles] off: the appearance grid's miniatures, a static preview).
 */
fun jumpIdles(still: Boolean, inPicture: Boolean = false): Boolean = !still && !inPicture

/** Whether a chat's character idles: on in the app's chat; the appearance grid's miniatures turn it off (ThemeGrid.kt). */
val LocalCharacterIdles = androidx.compose.runtime.staticCompositionLocalOf { true }

/**
 * The per-frame readout for the motion checks: the character's pose and bob ([JumpCharacterPose], [JumpCharacterBob],
 * [MascotBob]) and the theme row's slot poses ([ThemeRowSlotPose]) are written into semantics only while
 * [on]. Off (the app, always): those values are read only in the draw phase, so the idle neither recomposes the character
 * every frame nor changes the semantics tree every frame — which, with accessibility on (TalkBack, or the instrumentation's
 * UiAutomation), was accessibility work on every frame. The Pixel smoke on 9529634e lost two touches after the idle went
 * on at all times (fix/120-idle-per-frame, 2026-12-02). A test that reads them sets [on] before composing and clears it
 * after; nothing in the app sets it.
 */
object MotionReadout {
    /** Snapshot state, so a device check can switch it on around its readers and off again, and the chat follows. */
    var on: Boolean by mutableStateOf(false)
}

/** Every composition of [JumpCharacterArt] (a count, for the motion check's idle test: none per frame). */
object JumpCharacterCompositions {
    @Volatile var count: Int = 0
}

/** The beckon for [jumpAvailable]: none at the bottom; the hops while the jump is there; the still cue under Reduce Motion. */
fun jumpBeckon(jumpAvailable: Boolean, still: Boolean): JumpBeckon = when {
    !jumpAvailable -> JumpBeckon.NONE
    still -> JumpBeckon.STILL
    else -> JumpBeckon.MOVING
}

// ── the quick theme switch ──────────────────────────────────────────────────────────────────────────────────────────

/**
 * The theme in force, with a live preview over the saved one. The root (MainActivity) draws [shown]; [commit] saves
 * through the same setter the appearance page's theme cards use ([save] is `settings.appTheme = it`), so the switch
 * persists exactly as a pick there does.
 */
@Stable
class ThemeSwitcher(private val saved: () -> ThemeId, private val save: (ThemeId) -> Unit) {
    var preview by mutableStateOf<ThemeId?>(null); private set
    /** Bumped on every save, so a reader of [shown] recomposes even where the store itself is not observable. */
    private var saves by mutableIntStateOf(0)
    val shown: ThemeId get() { saves; return preview ?: saved() }
    /**
     * What the app draws: the saved theme, or during the row's slide the hovered theme's colours over the saved theme's
     * fonts and shape ([ThemeSpec.previewing]; iOS AppSettings.shownTokens at 1b95aace). The fonts change once, when
     * [commit] saves the pick; a cancel ends the preview and the saved theme draws whole.
     */
    /** The saved theme (the one Material's scheme is made from while a preview shows another's colours). */
    val savedSpec: ThemeSpec get() { saves; return Themes.of(saved()) }
    val shownSpec: ThemeSpec get() { saves; val s = Themes.of(saved()); return preview?.let { s.previewing(Themes.of(it)) } ?: s }
    fun preview(id: ThemeId?) { preview = id }
    /** Save [id] and end any preview: the saved theme draws from here on. */
    fun commit(id: ThemeId) { save(id); saves++; preview = null }
    /** The row a long press (or, sticky, TalkBack) on the character has open (ThemeRow.kt), drawn over the whole app by ThemeRowHost. */
    var row by mutableStateOf<ThemeRowSession?>(null)
    /** TalkBack activating the character at the end (#13): the hold's row, opened sticky (it stays up); a no-op while one is up. */
    fun openRow() {
        if (row != null) return
        val all = Themes.all
        row = ThemeRowSession(all.indexOfFirst { it.id == shown }.coerceAtLeast(0), all.size, 0f, 0f, sticky = true)
    }
    /**
     * A tap on slot [i] of the sticky row: another theme is saved through the colour crossfade (the close plays for it); the
     * start keeps nothing. Either way the row closes.
     */
    fun pickFromRow(i: Int) {
        val s = row?.takeIf { it.sticky && it.phase == ThemeRowSession.Phase.OPEN } ?: return
        s.pick(i)
        if (s.phase != ThemeRowSession.Phase.PICKED) return
        val id = Themes.all[s.hover].id
        val f = crossfade
        if (f == null) commit(id) else f({ true }) { commit(id) }
    }
    /** A tap outside the sticky row (or TalkBack activating the character again): it closes and keeps nothing. */
    fun closeRow() { row?.takeIf { it.sticky }?.dismiss() }
    /** Where the row sits: the chat's composer panel and its seated character, as they are laid out. */
    val anchor = ThemeRowAnchor()
    /**
     * The colour crossfade (ThemeRowHost installs it): takes a picture of the app, then runs the re-theme it is given and fades
     * the picture out over it; skipped when [wanted] is false by then. Null (no host): the re-theme applies at once.
     */
    var crossfade: ((wanted: () -> Boolean, apply: () -> Unit) -> Unit)? = null
    /** Preview [id] (null: back to the saved theme) through the crossfade where there is one; [wanted] guards a late one. */
    fun show(id: ThemeId?, wanted: () -> Boolean = { true }) {
        val f = crossfade
        if (f == null) preview(id) else f(wanted) { preview(id) }
    }
    /** TalkBack's "next theme" / "previous theme": the neighbour in [Themes.all] (wrapping), applied and saved. */
    fun step(by: Int): ThemeId {
        val all = Themes.all
        val i = all.indexOfFirst { it.id == saved() }.coerceAtLeast(0)
        return all[(i + by).mod(all.size)].id.also { commit(it) }
    }
}

// ports (the row's ticks): teemoon/Settings/ThemeRowPicker.swift (iOS v1.3.0; RowTicks), teemoon/Settings/JumpCharacter.swift
//         (iOS v1.3.0; moveRow: due on every move), feat/character-haptic.
/**
 * The row's haptic ticks: one per character crossed, never closer than [MIN_GAP_MS] (iOS RowTicks at db87b81b). The maintainer
 * 2026-12-07 (in pm): "haptic each pass over a character, so many haptics as someone chooses on the row"; he felt nothing
 * from iOS's .selection tick (Android's SEGMENT_TICK is its equal). [due] runs on every move of the held finger with the
 * row's running count of characters crossed ([ThemeRowSession.crossed]): a crossing is owed a tick; ticks play no closer
 * than [MIN_GAP_MS] (~50 a second: closer ticks blur into a buzz); crossings owed beyond [BACKLOG], or older than
 * [OWED_FOR_MS], are dropped — a tick must never trail the finger, so a jump over two slots never ticks again once the
 * finger rests. Moves inside one character owe nothing; a tap opens no row and so never ticks.
 *
 * The tick ([TICK]) is VIRTUAL_KEY (HapticFeedbackConstants 1; the framework plays EFFECT_CLICK): short and firm, as iOS's
 * Haptics.play() (UIImpactFeedbackGenerator .soft), never LONG_PRESS. A VibrationEffect PRIMITIVE_CLICK would need the
 * VIBRATE permission, which the app does not hold. The app's haptics setting gates the play, not the count (iOS's
 * Haptics.play guards it the same way).
 */
class RowTicks {
    private var seen = 0
    private var pending = 0
    private var last = Long.MIN_VALUE / 2
    private var crossedAt = Long.MIN_VALUE / 2

    /** [crossed] is the row's running count; true when a tick plays now ([atMs]: the pointer event's time). */
    fun due(crossed: Int, atMs: Long): Boolean {
        if (crossed > seen) crossedAt = atMs else if (atMs - crossedAt > OWED_FOR_MS) pending = 0
        pending = minOf(pending + maxOf(0, crossed - seen), BACKLOG)
        seen = crossed
        if (pending <= 0 || atMs - last < MIN_GAP_MS) return false
        pending -= 1
        last = atMs
        return true
    }

    companion object {
        const val MIN_GAP_MS = 20L
        const val BACKLOG = 2
        const val OWED_FOR_MS = 50L
        val TICK = HapticFeedbackType.VirtualKey
    }
}

/** The row's slot-change haptics, counted for the frame checks (ThemeRowHapticsTest, ThemeRowSlideJankTest): plain counters. */
object ThemeRowHaptics {
    /** Haptic calls made, and the main thread's time in them (ns). */
    @Volatile var calls: Int = 0
    @Volatile var nanos: Long = 0
    /** Each call's event time (the pointer event's uptime, ms), the last [KEEP]. */
    val firedAt: MutableList<Long> = java.util.Collections.synchronizedList(ArrayList())
    const val KEEP = 256
    fun record(atMs: Long, ns: Long) { calls++; nanos += ns; if (firedAt.size >= KEEP) firedAt.removeAt(0); firedAt += atMs }
}

/** The switcher, provided by the root; null (a snapshot, a test that names none) draws the character without the switch. */
val LocalThemeSwitcher = staticCompositionLocalOf<ThemeSwitcher?> { null }

// ── the character's state ──────────────────────────────────────────────────────────────────────────────────────────

/** Whether the tap's reaction is playing. */
@Stable
class JumpCharacterState {
    /** The idle's and the beckon's clocks and their rest ([JumpCharacterRest]). */
    val rest = JumpCharacterRest()
    /** A wake asked for since the last frame: applied on the frame clock by the art's loop. Plain fields, never State. */
    internal var pendingWake = true
    internal var pendingTyped = false

    /**
     * A touch, a scroll (user or follow), a reply starting, streaming or ending, or the jump becoming available: the
     * character moves again. While it moves this writes nothing observed (a scroll wakes every frame and must not redraw
     * the character); from rest it clears [JumpCharacterRest.resting], which starts the art's frame loop again.
     */
    fun wake() { pendingWake = true; rest.leaveRest() }
    /** The composer's text changed: a wake at most once a second ([JumpCharacterRest.typed]); no observed write while moving. */
    fun typed() { pendingTyped = true; rest.leaveRest() }
    /** The frame at [now] (ms, the frame clock): the wakes asked for since the last one. */
    internal fun applyPending(now: Long) {
        if (pendingWake) { pendingWake = false; pendingTyped = false; rest.wake(now) }
        else if (pendingTyped) { pendingTyped = false; rest.typed(now) }
    }

    internal val progress = Animatable(0f)
    var playing by mutableStateOf(false); private set
    /** The last theme name a TalkBack action announced. */
    var announced by mutableStateOf<String?>(null); internal set

    /** The tap's reaction, at the bottom or not (every touch reacts). */
    suspend fun play(motion: MotionSpecs) {
        if (motion.still) return   // Reduce Motion: the jump still happens, the character does not move
        playing = true
        try {
            progress.snapTo(0f)
            progress.animateTo(1f, motion.reaction())
        } finally { playing = false; progress.snapTo(0f) }
    }

    /** The pose drawn: the reaction's while it plays, else [beckon]'s still cue, its hop at [phase], or rest. */
    fun pose(kind: JumpReaction, beckon: JumpBeckon = JumpBeckon.NONE, phase: Float = 0f): JumpPose = when {
        playing -> JumpReactions.pose(kind, progress.value)
        beckon == JumpBeckon.STILL -> JumpReactions.cue(kind)
        beckon == JumpBeckon.MOVING -> JumpReactions.beckon(kind, phase)
        else -> JumpReactions.rest(kind)
    }
}

// ── the drawing ─────────────────────────────────────────────────────────────────────────────────────────────────────

/**
 * The character at [size], unclipped, its strip's foot on the panel's top edge. A stander (CharacterSeat.STAND) is laid AFTER
 * the composer block: it draws whole in front, and nothing of the composer is ever over it. A peeker (CharacterSeat.PEEK) is
 * laid BEFORE it: its part below the edge is drawn beneath the opaque composer, which covers it. While the chat is in use it idles
 * (the first version's bob, [MascotMotion]), at the bottom too, and rests on its seat once nobody has used it for a while
 * ([JumpCharacterRest]). [jumpAvailable]: the jump would show — the character also beckons
 * (the hops, [JumpReactions.beckon], motion only); under Reduce Motion there is no idle, and while the jump would show it stands
 * in [JumpReactions.cue]'s still pose instead (neither infinite transition is composed). Decorative: the target ([JumpCharacterTarget]) carries the label and the actions. A mascot character keeps its
 * "theme.mascot" tag. A theme change crossfades the drawing (never a slide, so Reduce Motion needs nothing more).
 */
@Composable
fun JumpCharacterArt(theme: ThemeSpec, size: Dp, jumpAvailable: Boolean, state: JumpCharacterState, modifier: Modifier = Modifier) {
    val jump = theme.character ?: return
    if (!themeDecorAllowed()) return
    val mascot = theme.characterIsMascot
    val motion = Motion
    val beckon = jumpBeckon(jumpAvailable, still = motion.still)
    val idles = jumpIdles(motion.still, inPicture = !LocalCharacterIdles.current)
    SideEffect { JumpCharacterCompositions.count++ }
    // the idle: the first version's bob (the maintainer 2026-12-02 via pm, "Original idle everywhere"), from rest up to −2×BOB and back,
    // so the first frame is the seat itself and the foot never goes below the edge. The bob, the beckon's hop and the
    // reaction's progress are State read ONLY in the draw phase (the graphicsLayer blocks below): an animation frame redraws
    // the layer and never recomposes the character ([MotionReadout]).
    // Rest when idle (the maintainer 2026-12-07, iOS): no infinite transition. A frame loop on the frame clock runs while
    // the character is awake; after JumpCharacterRest.REST_AFTER_MS with no wake the bob and the beckon each finish their
    // cycle on its seat and the loop ends: an idle chat draws no frames. A wake from rest clears `resting`, which restarts it.
    val clock = state.rest
    clock.jumpAvailable = beckon == JumpBeckon.MOVING
    val bob = remember { mutableFloatStateOf(0f) }
    val phase = remember { mutableFloatStateOf(0f) }
    val animates = idles || beckon == JumpBeckon.MOVING
    // the jump becoming available (or going) is activity; the beckon's clock restarts when it becomes available
    LaunchedEffect(beckon == JumpBeckon.MOVING) { state.wake() }
    // `resting` is read INSIDE the effect, never in this body: read here (as the effect's key) each wake from rest and each
    // rest re-ran the character — a keystroke after a pause composed it twice (ChatTypingRecomposeTest, since adc3d362).
    LaunchedEffect(animates, idles, beckon, motion) {
        if (!animates) { bob.floatValue = 0f; phase.floatValue = 0f; return@LaunchedEffect }
        snapshotFlow { clock.resting }.collectLatest { resting ->
            if (resting) { bob.floatValue = 0f; phase.floatValue = 0f; return@collectLatest }
            while (true) {
                val now = withFrameMillis { it }
                state.applyPending(now)
                bob.floatValue = if (idles) -2f * MascotMotion.BOB.value * clock.bob(now) { motion.bobFraction(it) } else 0f
                phase.floatValue = if (beckon == JumpBeckon.MOVING) clock.beckonPhase(now) else 0f
                if (now >= clock.dueAt) { clock.rest(now); if (clock.resting) break }
            }
        }
    }
    val kind = jump.reaction
    val readout = MotionReadout.on
    // the readout only (a motion check): read in composition, so it recomposes per frame as the check needs
    val seen = if (readout) state.pose(kind, beckon, phase.value) to bob.value else null
    // the seat, for the theme row (ThemeRow.kt): the row's character leaves it and comes back to it; while the row is up,
    // the row draws the character (hidden here, read in the draw phase)
    val switcher = LocalThemeSwitcher.current.takeIf { LocalCharacterIdles.current }   // the app's chat, never a miniature
    Box(modifier.size(size).then(if (switcher != null) Modifier.onGloballyPositioned { switcher.anchor.home = it.boundsInRoot() }
        .graphicsLayer { alpha = if (switcher.row != null) 0f else 1f } else Modifier).clearAndSetSemantics {
        testTag = if (mascot) "theme.mascot" else "chat.jumpCharacter.art"
        jumpCharacterBeckon = beckon; jumpCharacterIdle = idles; themeArtRes = jump.drawable
        if (seen != null) { jumpCharacterPose = seen.first; jumpCharacterBob = seen.second; if (mascot) mascotBob = seen.second }
    }) {
        Crossfade(jump, animationSpec = motion.swap(), label = "character") { j ->
            Box(Modifier.size(size).graphicsLayer {
                val pose = state.pose(kind, beckon, phase.value)
                // the idle's bob only rises (0..−2×BOB): the foot never goes below the edge it stands on
                translationX = pose.dx * this.size.width; translationY = pose.dy * this.size.height + bob.value.dp.toPx()
                rotationZ = pose.rotation; scaleX = pose.scaleX; scaleY = pose.scaleY
                transformOrigin = TransformOrigin(pose.pivotX, pose.pivotY)
            }) {
                // the dark-mode glow behind the drawing (teemoon's moon), riding its pose
                if (j.glow != null && TeemoonColors.palette.dark) GlowDisc(j.glow, Modifier.size(size))
                Image(painterResource(j.drawable), contentDescription = null, modifier = Modifier.size(size))
                // the part grows about the foot (the splash at the coconut's base), and turns about its middle (the lid)
                if (j.part != 0) Image(painterResource(j.part), contentDescription = null, modifier = Modifier.size(size).graphicsLayer {
                    val pose = state.pose(kind, beckon, phase.value)
                    translationY = pose.partDy * this.size.height; rotationZ = pose.partRotation; alpha = pose.partAlpha
                    scaleX = pose.partScale; scaleY = pose.partScale
                    transformOrigin = if (pose.partScale != 1f) TransformOrigin(0.5f, 1f) else TransformOrigin.Center
                })
            }
        }
    }
}

/**
 * [glow]'s blurred disc. A Gaussian blur of a flat disc is, at distance r from its centre, opacity × Φ((R − r) / σ) (Φ the
 * normal CDF): drawn here as a radial gradient with that profile, so it is the same on the device
 * and in the JVM's renders (layoutlib draws no RenderEffect, so Modifier.blur draws nothing there).
 */
@Composable
private fun GlowDisc(glow: CharacterGlow, modifier: Modifier) = androidx.compose.foundation.Canvas(modifier) { drawCharacterGlow(glow, this.size) }

/** [glow]'s disc in a [size] box (GlowDisc, and the theme row's characters), at [alpha] of its own opacity. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCharacterGlow(glow: CharacterGlow, size: androidx.compose.ui.geometry.Size, alpha: Float = 1f) {
    val side = minOf(size.width, size.height)
    val r = glow.radius * side; val sigma = glow.blur * side; val outer = r + 3 * sigma
    val stops = (listOf(0f) + (-6..6).map { r + it * sigma / 2 }).filter { it in 0f..outer }.distinct().sorted().map { d ->
        (d / outer) to glow.color.copy(alpha = glow.opacity * alpha * GlowProfile.phi((r - d) / sigma))
    }
    drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(*stops.toTypedArray(), center = Offset(glow.centerX * size.width, glow.centerY * size.height), radius = outer),
        radius = outer, center = Offset(glow.centerX * size.width, glow.centerY * size.height))
}

/** The standard normal CDF (Abramowitz–Stegun 7.1.26 for erf, |error| < 1.5e-7): the blurred disc's edge profile. */
internal object GlowProfile {
    fun phi(x: Float): Float {
        val z = x / kotlin.math.sqrt(2f); val t = 1f / (1f + 0.3275911f * kotlin.math.abs(z))
        val erf = 1f - (((((1.061405429f * t - 1.453152027f) * t) + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f) * t * kotlin.math.exp(-z * z)
        return 0.5f * (1f + if (z >= 0) erf else -erf)
    }
}

// ── the target (above the composer's edge) ────────────────────────────────────────────────────────────────────────────

/**
 * The character's touch target and its TalkBack node: at least 48 × 48dp, its foot on the panel's top, over the drawing's
 * visible part (never a peeker's part behind the composer).
 * - a tap: always the theme's reaction and [onJump] (the same jump as the plain button), with the jump button offered or
 *   not (the maintainer's call, 2026-12-20: tap jumps, hold opens the row, on both platforms; #13's tap-opens-the-row at the
 *   end, 2026-12-12, is gone from the touch path);
 * - a long press ([ThemeRowMotion.HOLD_MS], with a [LocalThemeSwitcher]): the theme row (ThemeRow.kt), no haptic; past
 *   [ThemeRowGeometry.SLOP] the slot nearest the finger along the composer re-themes live (through the colour crossfade),
 *   a firm tick for each character crossed, no closer than 20 ms, at most two owed ([RowTicks]), and no other haptic; the lift keeps it with a pop (drawn); a lift on the slot it began on changes nothing.
 *   The finger's x alone picks, at any height from the row's top down to the screen's bottom (a thumb held low, or slid
 *   down off the row to watch it, keeps picking); more than [ThemeRowGeometry.CANCEL_ABOVE] above the row's top, or off
 *   the window's side, is away: the start shows again, and a lift there keeps nothing; back over the row, x picks again
 *   (ThemeRowGeometry.slotAt; pm 2026-12-06; iOS move(away:));
 * - TalkBack: "jump to latest" and a click while the jump is available, else the theme's name and a click that opens the
 *   row sticky (#13's row: up until a pick, the character again, a tap outside, which ThemeRowHost's catcher swallows, or
 *   Back; activating the character again closes it; the jump is not offered at the bottom); the actions
 *   [ThemeSwitchCopy.NEXT] / [ThemeSwitchCopy.PREVIOUS] apply and save the neighbour and announce its name.
 */
@Composable
fun JumpCharacterTarget(theme: ThemeSpec, size: Dp, jumpAvailable: Boolean, onJump: () -> Unit, state: JumpCharacterState,
    hapticsEnabled: Boolean, modifier: Modifier = Modifier) {
    if (theme.character == null) return
    val switcher = LocalThemeSwitcher.current
    val motion = Motion
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val tap by rememberUpdatedState {
        state.wake()   // a tap on the character is activity (iOS JumpCharacterModel.tap)
        // A tap ALWAYS jumps, and plays the reaction (the maintainer's call, 2026-12-20, both platforms): the jump button shows
        // only past one screen from the end (JumpToLatestState), so #13's "at the end the tap opens the row" also took the
        // jump from a reader a little way up, mid-reply, who wanted the stream back. At the end the jump lands where it is
        // and the follow re-attaches. The row is the hold's (below); the sticky row is TalkBack's alone (semantics).
        onJump(); scope.launch { state.play(motion) }
    }
    val hapticsOn by rememberUpdatedState(hapticsEnabled)
    // the target's place in the root: the finger is measured in the root, the space the row draws in (ThemeRowHost)
    val origin = remember { arrayOf(Offset.Zero) }
    // the window's width (the root's), for the row's side limit (ThemeRowGeometry.slotAt)
    val rootWidth = remember { floatArrayOf(Float.MAX_VALUE) }
    val characterPx by rememberUpdatedState(with(androidx.compose.ui.platform.LocalDensity.current) { size.toPx() })
    DisposableEffect(switcher) { onDispose { switcher?.row?.let { if (it.phase == ThemeRowSession.Phase.OPEN) { switcher.preview(null); switcher.row = null } } } }
    val seat = theme.character.seat; val peek = theme.character.peek
    Box(modifier.size(JumpCharacterGeometry.targetWidth(size, seat, peek), JumpCharacterGeometry.targetHeight(size, seat, peek))
        .onGloballyPositioned { origin[0] = it.positionInRoot(); rootWidth[0] = it.findRootCoordinates().size.width.toFloat() }
        .testTag("chat.jumpCharacter")
        .semantics {
            contentDescription = if (jumpAvailable) JUMP_TO_LATEST_LABEL else theme.name
            if (jumpAvailable) { role = Role.Button; onClick { tap(); true } }
            else if (switcher != null) { role = Role.Button
                onClick { if (switcher.row?.sticky == true) switcher.closeRow() else switcher.openRow(); true } }
            if (switcher != null) customActions = listOf(
                CustomAccessibilityAction(ThemeSwitchCopy.NEXT) { state.announced = Themes.of(switcher.step(+1)).name; true },
                CustomAccessibilityAction(ThemeSwitchCopy.PREVIOUS) { state.announced = Themes.of(switcher.step(-1)).name; true })
        }
        .pointerInput(switcher) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // the touch is activity on the DOWN, not the lift (backlog #14, the maintainer 2026-12-11: "character line slow with
                // the keyboard down"): keyboard down the chat idles and the character rests, its frame loop stopped; woken
                // only by a tap's lift, the 0.2 s hold got no motion back and a long press (the row) never woke it at all.
                // Keyboard up it was awake anyway (typing, the keyboard's rise scrolling the transcript). ThemeRowKeyboardDownTest.
                state.wake()
                // 1: a tap, 2: moved away or taken, null: held past the long-press timeout
                val early = withTimeoutOrNull(ThemeRowMotion.HOLD_MS.toLong()) {
                    var r = 0
                    while (r == 0) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        r = when {
                            c == null -> 2
                            c.changedToUpIgnoreConsumed() -> { c.consume(); 1 }
                            c.isConsumed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop -> 2
                            else -> 0
                        }
                    }
                    r
                }
                if (early == 1) { tap(); return@awaitEachGesture }
                // (a row still closing from the last press takes no new one)
                if (early == 2 || switcher == null || switcher.row != null) return@awaitEachGesture
                down.consume()
                // no haptic as the row opens or on the lift: a tick only on a slot change (iOS's .sensoryFeedback(.selection,
                // trigger: slotChanges); pm 2026-12-03)
                val all = Themes.all
                val row = ThemeRowSession(all.indexOfFirst { it.id == switcher.shown }.coerceAtLeast(0), all.size,
                    down.position.x + origin[0].x, ThemeRowGeometry.SLOP.toPx())
                switcher.row = row
                val ticks = RowTicks()
                var released = false
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (c.changedToUpIgnoreConsumed()) { c.consume(); released = true; break }
                        // x alone picks, at any height from the row's top down to the screen's bottom; far above the
                        // row or off the window's side is away: the start shows again (ThemeRowGeometry.slotAt; iOS)
                        val panel = switcher.anchor.panel
                        // measured here, never from another node's clipped box: the edge is this target's own foot (it
                        // stands on the panel's top), the size the character's in the chat, and the press's height is in
                        val rowTop = ThemeRowGeometry.rowTop(origin[0].y + this.size.height,
                            ThemeRowGeometry.size(characterPx, panel.width, all.size), down.position.y + origin[0].y)
                        val moved = row.track(c.position + origin[0], panel, rowTop, ThemeRowGeometry.CANCEL_ABOVE.toPx(), rootWidth[0])
                        c.consume()
                        if (moved) switcher.show(all[row.hover].id) { row.phase == ThemeRowSession.Phase.OPEN }
                        // every move: a tick owed for each character crossed, played no closer than 20 ms (RowTicks, iOS moveRow)
                        if (ticks.due(row.crossed, c.uptimeMillis) && hapticsOn) {
                            val t = System.nanoTime(); haptic.performHapticFeedback(RowTicks.TICK); ThemeRowHaptics.record(c.uptimeMillis, System.nanoTime() - t) }
                    }
                } finally {
                    if (released && row.commits) {
                        switcher.commit(all[row.hover].id)
                        row.phase = ThemeRowSession.Phase.PICKED
                    } else { row.phase = ThemeRowSession.Phase.CANCELLED; switcher.show(null) }
                }
            }
        })
    // what a TalkBack action switched to, read out (a polite live region)
    state.announced?.let { name -> Box(Modifier.size(1.dp).testTag("chat.themeAnnounce").semantics { liveRegion = LiveRegionMode.Polite; contentDescription = name }) }
}
