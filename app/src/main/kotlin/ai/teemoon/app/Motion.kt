// The app's motion, by job (card motion-pass item 9; the planning notes §3, the maintainer 2026-11-14 "do all for
// 1.1.0"). Every animation in app/ takes one of these; none is tuned at its call site (MotionTokensTest holds that).
//
// The numbers are THEME DATA: a [ThemeMotion] on each ThemeSpec (feat/120-motion-tokens; the maintainer 2026-11-30: "Yes
// include motion settings"). For 1.2.0 every theme ships teemoon's set — Material 3's own tokens, exactly as before — and
// per-theme personality waits for signature moments (pm's call after the feel clips: "I honestly cant tell much
// difference with the sheet animations"); the feel table that was tried is kept in pm's evidence, motion/TOKENS.md. A call
// site never names a theme: it asks [Motion] (the theme's set; teemoon's on a trust surface; under Reduce Motion, no
// movement at all — fades only) or [TrustMotion] (teemoon's, always: the chat title's E2EE lock and its caption).
//
// iOS keeps the same jobs in Views/Motion.swift with the platform's own values; a job, not a number, is what the two apps
// share (the planning notes).
package ai.teemoon.app

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

// ── the tokens (theme data) ─────────────────────────────────────────────────────────────────────────────────────────

/** A cubic-bezier curve as four numbers (CSS's cubic-bezier(x1, y1, x2, y2)). */
data class Curve(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val easing: Easing get() = CubicBezierEasing(x1, y1, x2, y2)
}

/** A spring as two numbers: damping ratio (1 = no overshoot, below 1 overshoots) and stiffness. */
data class SpringTokens(val damping: Float, val stiffness: Float)

/** How a thing that appears or leaves in place moves besides its fade. */
enum class EnterStyle { FADE, SLIDE, SCALE }

/**
 * A theme's motion. Three durations ([shortMs] for leaving and swaps, [mediumMs] for arriving and in-place changes,
 * [longMs] for paragraphs and page moves); three curves (entering, exiting, standard); three springs (spatial moves and
 * resizes, the playful thumbnail, a quick follow-the-finger settle); and the enter/exit style.
 */
data class ThemeMotion(
    val shortMs: Int, val mediumMs: Int, val longMs: Int,
    val enter: Curve, val exit: Curve, val standard: Curve,
    val spatial: SpringTokens, val playful: SpringTokens, val quick: SpringTokens,
    val style: EnterStyle,
    /** Reduce Motion: nothing moves. Every spring, slide and scale is instant; only fades keep their time (iOS's behaviour). */
    val still: Boolean = false,
) {
    /** Reduce Motion: no movement at all — fades only (durations kept; "remove animations" zeroes them too). */
    fun reduced(): ThemeMotion = copy(style = EnterStyle.FADE, still = true)

    companion object {
        private val m3Enter = Curve(0.05f, 0.7f, 0.1f, 1f)      // M3 emphasized decelerate
        private val m3Exit = Curve(0.3f, 0f, 0.8f, 0.15f)       // M3 emphasized accelerate
        private val m3Standard = Curve(0.2f, 0f, 0f, 1f)        // M3 standard
        /** A disclosure's curve (iOS easeInOut). */
        internal val easeInOut = Curve(0.42f, 0f, 0.58f, 1f)

        /** teemoon: Material 3's tokens, exactly today's (Short3 150, Short4 200, Medium2 300; the springs as they were). */
        val STANDARD = ThemeMotion(150, 200, 300, m3Enter, m3Exit, m3Standard,
            spatial = SpringTokens(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
            playful = SpringTokens(0.7f, THUMB_STIFFNESS), quick = SpringTokens(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
            style = EnterStyle.FADE)
    }
}

/** Which motion is in force: the theme's; teemoon's plain motion on a trust surface; fades only under Reduce Motion. */
object MotionSelect {
    fun of(theme: ThemeMotion, onTrustSurface: Boolean, reduce: Boolean): ThemeMotion =
        (if (onTrustSurface) ThemeMotion.STANDARD else theme).let { if (reduce) it.reduced() else it }
}

/** Reduce Motion as the system reports it (animator duration scale 0, or "remove animations"); TeemoonTheme provides it. */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** teemoon's motion, whatever the theme: the trust moments (the chat title's E2EE lock and its caption; trust screens). */
val TrustMotion: MotionSpecs
    @Composable get() = MotionSpecs.of(MotionSelect.of(ThemeMotion.STANDARD, onTrustSurface = true, reduce = LocalReduceMotion.current))

/** The motion in force here: every call site's one entry. */
val Motion: MotionSpecs
    @Composable get() = MotionSpecs.of(MotionSelect.of(LocalThemeAxes.current.motion, onTrustSurface = !themeDecorAllowed(), reduce = LocalReduceMotion.current))

// ── the jobs (the same functions as before; the numbers now come from the tokens) ────────────────────────────────

class MotionSpecs private constructor(val t: ThemeMotion) {
    private val enterE = t.enter.easing; private val exitE = t.exit.easing; private val standardE = t.standard.easing

    /** Something appears in place (a card, the retry button, a chip, a paragraph): the enter fade. */
    fun <T> fadeIn(): FiniteAnimationSpec<T> = tween(t.mediumMs, easing = enterE)
    /** Something leaves in place: the exit fade, quicker than the way in. */
    fun <T> fadeOut(): FiniteAnimationSpec<T> = tween(t.shortMs, easing = exitE)
    /** A paragraph of a streaming reply arriving: a longer fade, so reading isn't a flicker (StreamReveal). */
    fun <T> paragraph(): FiniteAnimationSpec<T> = tween(t.longMs, easing = enterE)
    /** One thing replaced by another in its place (think harder's reply, a glyph, a label): fade through, each half. */
    fun <T> swap(): FiniteAnimationSpec<T> = tween(t.shortMs, easing = standardE)
    /** A value that changes in place without coming or going (the superseded reply's dim). */
    fun <T> change(): FiniteAnimationSpec<T> = tween(t.mediumMs, easing = standardE)

    /** A card's section opening or closing (iOS `disclosure`: easeInOut 0.15 s): its height, its fade and its chevron; it resizes, so instant when still. */
    fun <T> disclosure(): FiniteAnimationSpec<T> = if (t.still) snap() else tween(t.shortMs, easing = ThemeMotion.easeInOut.easing)

    /** True under Reduce Motion: every spatial job below is instant. */
    val still: Boolean get() = t.still

    /** Something moves or resizes (a sheet, a page, the strip, the panel): the theme's spatial spring; instant when still. */
    fun <T> spatial(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (t.still) snap() else spring(dampingRatio = t.spatial.damping, stiffness = t.spatial.stiffness, visibilityThreshold = visibilityThreshold)
    /** Only a thumbnail's arrival and leaving (IMAGES.md §4d): the theme's playful spring; instant when still. */
    fun <T> playful(): FiniteAnimationSpec<T> = if (t.still) snap() else spring(dampingRatio = t.playful.damping, stiffness = t.playful.stiffness)
    /** A value that follows a finger and settles (the back gesture's offset): the quick spring; instant when still. */
    fun <T> quick(): FiniteAnimationSpec<T> = if (t.still) snap() else spring(dampingRatio = t.quick.damping, stiffness = t.quick.stiffness)

    /** The transcript following a streaming reply (FollowGlide, 0.12 s linear): a measured constant, not a feel. */
    fun <T> follow(): FiniteAnimationSpec<T> = tween((FollowGlide.FOLLOW_GLIDE_DURATION * 1000).toInt(), easing = LinearEasing)
    /** Material's shared axis X between pages: the move over [ThemeMotion.longMs], the old page out in the first 35%, the new after. */
    fun <T> axisSlide(): FiniteAnimationSpec<T> = if (t.still) snap() else tween(t.longMs, easing = standardE)
    fun <T> axisFadeOut(): FiniteAnimationSpec<T> = tween(t.longMs * 35 / 100, easing = exitE)
    fun <T> axisFadeIn(): FiniteAnimationSpec<T> = tween(t.longMs * 65 / 100, delayMillis = t.longMs * 35 / 100, easing = enterE)
    /** A page popped by a back gesture, seeked by the finger: linear, so the page stays under it (PredictiveBack). */
    fun <T> backSeek(): FiniteAnimationSpec<T> = tween(t.longMs, easing = LinearEasing)
    /** A reserve-sized move of the transcript (the send's prompt to the top): FollowGlide's measured 0.4 s smoothstep. */
    fun <T> jump(): FiniteAnimationSpec<T> = tween((FollowGlide.JUMP_GLIDE_DURATION * 1000).toInt(), easing = Easing { x -> x * x * (3 - 2 * x) })
    /** A row put back after a swipe that didn't reach its action. */
    fun <T> settle(): FiniteAnimationSpec<T> = tween(t.mediumMs, easing = standardE)
    /** The "this needs fixing" shake of a field (iOS: linear 0.4): a signal with a fixed rhythm, not a feel. */
    fun <T> shake(): FiniteAnimationSpec<T> = if (t.still) snap() else tween(SHAKE_MS, easing = LinearEasing)

    /** The import's spoke wheel turning: eight steps a turn, 0.8 s, at a constant speed (SpokeSpinner). */
    fun <T> spin(): InfiniteRepeatableSpec<T> = infiniteRepeatable(tween(SPIN_MS, easing = LinearEasing))
    /** One half of a breath (in or out), for a breath that loops while a state lasts and ends with it (VerifyingLock). */
    fun <T> breathHalf(): FiniteAnimationSpec<T> = tween(BREATH_MS, easing = standardE)
    /** A slow breath on something waiting (the activity chip, a warm model's dot): ease both ways, forever; [goneMs] into it already. */
    fun <T> breath(periodMs: Int = BREATH_MS, goneMs: Int = 0): InfiniteRepeatableSpec<T> = infiniteRepeatable(tween(periodMs, easing = standardE), RepeatMode.Reverse,
        StartOffset(goneMs % (2 * periodMs), StartOffsetType.FastForward))
    /** The character's idle (JumpCharacter.kt; MascotMotion's bob, the first version's): up and down over 2.4 s, eased both ways, at all times; none under Reduce Motion. */
    fun <T> bob(): InfiniteRepeatableSpec<T> = breath(MascotMotion.PERIOD_MS / 2)
    /**
     * [bob]'s curve at [ms] into its clock, 0..1 of the full rise: up over the first half, eased, and back down the same
     * way (Reverse), so each cycle starts and ends on the seat (0). The character's idle draws this on its own frame loop,
     * which can stop on a cycle's end (JumpCharacterRest: rest when idle).
     */
    fun bobFraction(ms: Long): Float {
        val period = MascotMotion.PERIOD_MS.toLong(); val half = period / 2
        val c = ms.mod(period)
        return standardE.transform((if (c < half) c else period - c).toFloat() / half)
    }

    /**
     * The jump character's tap reaction (JumpCharacter.kt; JumpReactions draws the pose from its progress): two long steps,
     * 600 ms in teemoon's set, linear in progress (the poses carry their own ease). None under Reduce Motion: instant.
     */
    fun <T> reaction(): FiniteAnimationSpec<T> = if (t.still) snap() else tween(t.longMs * 2, easing = LinearEasing)
    /** The reaction's length in ms (for a test or a seam that must wait it out); 0 under Reduce Motion. */
    val reactionMs: Int get() = if (t.still) 0 else t.longMs * 2

    // The theme row (ThemeRow.kt; the row picker v3, the maintainer's pick 2026-12-03): a signature moment, so its numbers are the
    // picked mock's own (its CSS keyframes' ms and cubic-bezier curves), named in ThemeRowMotion, not the theme's set. Under
    // Reduce Motion the row only fades (ThemeRowMotion.FADE_IN_MS / FADE_OUT_MS) and nothing pops, hops, leans or bobs.
    /** One of the row's motions: [ms] on [curve], after [delayMs] (the mock's fill-backwards: the start pose holds through the delay). */
    fun <T> row(ms: Int, curve: Curve, delayMs: Int = 0): FiniteAnimationSpec<T> = tween(ms, delayMs, curve.easing)

    /** Something appearing in place, in the theme's style: a fade, plus a short slide up (SLIDE) or a slight scale (SCALE). */
    fun enter(): EnterTransition = fadeIn(fadeIn()) + when (t.style) {
        EnterStyle.FADE -> EnterTransition.None
        EnterStyle.SLIDE -> slideInVertically(spatial()) { it / 4 }
        EnterStyle.SCALE -> scaleIn(spatial(), initialScale = 0.9f)
    }
    /** Something leaving in place, the way [enter] came. */
    fun exit(): ExitTransition = fadeOut(fadeOut()) + when (t.style) {
        EnterStyle.FADE -> ExitTransition.None
        EnterStyle.SLIDE -> slideOutVertically(spatial()) { it / 4 }
        EnterStyle.SCALE -> scaleOut(spatial(), targetScale = 0.9f)
    }

    companion object {
        private val cache = HashMap<ThemeMotion, MotionSpecs>()
        fun of(t: ThemeMotion): MotionSpecs = synchronized(cache) { cache.getOrPut(t) { MotionSpecs(t) } }
    }
}

/** IMAGES.md §4d's thumbnail spring: SwiftUI's `.spring(duration: 0.35, bounce: 0.3)` is damping 0.7 at (2π/0.35)². */
private const val THUMB_STIFFNESS = 322.3f
private const val SHAKE_MS = 400
private const val SPIN_MS = 800
private const val BREATH_MS = 850

/** The system's Reduce Motion: the animator duration scale at 0 (Settings ▸ Accessibility ▸ "Remove animations" sets it). */
@Composable
fun systemReducesMotion(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember(context) {
        runCatching { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

/**
 * #65 onboarding's specs (OnboardingMotion reads these; docs/flows/65-onboarding-android/MOTION.md). iOS's `.snappy` /
 * `.smooth` as no-bounce springs; Reduce Motion's crossfade a short ease that moves nothing; a row's entrance a fade with its
 * stagger delay and a rise; the detection sweep its 0.5 s.
 */
object OnboardingSpecs {
    fun <T> snappy(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    fun <T> smooth(): FiniteAnimationSpec<T> = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow)
    fun <T> crossfade(): FiniteAnimationSpec<T> = tween(CROSSFADE_MS)
    /** A staggered row's fade in, [delayMs] after the moment starts. */
    fun <T> entrance(delayMs: Int): FiniteAnimationSpec<T> = tween(CROSSFADE_MS, delayMillis = delayMs)
    /** A staggered row's rise, with its fade. */
    fun <T> rise(delayMs: Int): FiniteAnimationSpec<T> = tween((FirstRunMotion.SPRING * 1000).toInt(), delayMillis = delayMs)
    /** The key-detection sweep, top to bottom. */
    fun <T> sweep(): FiniteAnimationSpec<T> = tween((KeyDetectionTimeline.SWEEP_DURATION * 1000).toInt())
    /** The drawn paste leaving, before the found rows. */
    fun <T> leave(): FiniteAnimationSpec<T> = tween((KeyDetectionTimeline.LEAVE_DURATION * 1000).toInt())
    private const val CROSSFADE_MS = 220
}

/**
 * #35 unfolded variants (a design study, debug only; UnfoldedVariants.kt): the inspector slides in from the trailing edge,
 * ~400 ms in all, decelerating with no overshoot; the curve puts most of the move in the first ~170 ms (Apple's at regular
 * width, measured for the study).
 */
internal object UnfoldedMotion {
    const val TOTAL_MS = 400
    const val MAIN_MS = 170
    val easing: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    fun <T> inspector(): FiniteAnimationSpec<T> = tween(TOTAL_MS, easing = easing)
}
