// Jump to the latest message (1.1.2; the planning notes). The maintainer 2026-11-26 picked variant B from the rendered
// variants (throwaway/jump-variants (iOS v1.3.0), never merged): a round chevron button centred 8dp above the composer,
// 44dp growing to 56dp at font 2.0, the transcript fading into the ground under it while it shows, no dot. Android
// leads this visible change (the 2026-11-20 trial); iOS ports it from this commit and settles its own motion.
package ai.teemoon.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// approved: the maintainer 2026-11-27, in pm ("jump to latest", final both apps; the planning notes DECISION, one-go rule)
const val JUMP_TO_LATEST_LABEL = "jump to latest"

/**
 * When the button shows (pm: "appears when the last message's bottom is more than about one screen below the
 * viewport; hides at the bottom"). One step of hysteresis so it does not flicker on the way down: it APPEARS past one
 * viewport and, once up, STAYS until the end is back in view — within the follow's own 50dp interruption threshold
 * (TranscriptFollow.INTERRUPTION_THRESHOLD), which is also where the follow re-attaches — so a reader scrolling back
 * down can still take the jump.
 */
class JumpToLatestState {
    var visible by mutableStateOf(false); private set

    /**
     * [distanceFromEndDp]: how far the last row's bottom is below the visible end (Double.MAX_VALUE when not laid out).
     * [hasRows]: the chat has a message row at all. "Not laid out = far" holds only then: an empty chat (first open) has
     * no last row, and read as far it showed the button over nothing (2026-11-26).
     */
    fun onGeometry(distanceFromEndDp: Double, viewportDp: Double, hasRows: Boolean = true) {
        visible = when {
            // the glide's own frames read "far" all the way down: they must not bring it back (the Pixel clip, 2026-11-29)
            jumping != 0 -> false
            !hasRows -> false
            distanceFromEndDp <= AT_END_DP -> false
            distanceFromEndDp > viewportDp * APPEAR_SCREENS -> true
            else -> visible
        }
    }

    /** The jump under way (its token), 0 when none: from the tap until its glide ends or is cancelled. */
    private var jumping = 0
    private var jumps = 0

    /**
     * The tap: the button goes at once (the list is on its way to the end, where the follow re-attaches) and stays down
     * until [onJumpEnded] with the token returned here. A token, not a flag: a second tap cancels the first glide, and that
     * glide's end arrives AFTER the second tap — it must not end the second jump.
     */
    fun onTap(): Int { visible = false; jumping = ++jumps; return jumping }

    /** The glide of [jump] ended (landed, or cancelled by a drag or another tap); the next geometry decides again. */
    fun onJumpEnded(jump: Int) { if (jumping == jump) jumping = 0 }

    companion object {
        const val APPEAR_SCREENS = 1.0
        const val AT_END_DP = TranscriptFollow.INTERRUPTION_THRESHOLD
    }
}

/** The geometry the pick fixed (the review's round 2, measured by JumpToLatestTest and the snapshots). */
object JumpToLatestGeometry {
    /** The disc's bottom above the composer panel's top. */
    val GAP = 8.dp
    /**
     * The disc's right edge from the screen's right: the composer block's 16dp side padding + the row's 8dp edge, so it
     * lines up with the send button's (the maintainer's pick, pm 2026-11-28, "Right-aligned (Recommended)").
     */
    val RIGHT_INSET = 16.dp + ComposerSpacing.ROW_EDGE

    /** 44dp at the default size, 12dp more per step of font scale, capped at 56dp (font 2.0). */
    fun disc(fontScale: Float): Dp = (44f + (fontScale - 1f) * 12f).coerceIn(44f, 56f).dp
    /** Never under Android's 48dp minimum. */
    fun target(fontScale: Float): Dp = maxOf(48.dp, disc(fontScale))
}

/**
 * Dark's raised disc: the elevated fill (#3A3A3C, iOS's elevated tertiary) and a 1dp edge in systemGray2 (#636366). The
 * fill alone is 1.9:1 on black; the EDGE is the control's boundary, 3:1 or better on the black ground (WCAG 1.4.11), and
 * the white glyph reads at 11:1 on the fill. JumpToLatestTest pins all three. Light draws Lift's floating surface.
 */
object JumpDark {
    val fill = Color(0xFF3A3A3C)
    val edge = Color(0xFF636366)
    val edgeWidth = 1.dp
}

/**
 * The button, laid at the bottom of the chat's root box with its disc [GAP] above [bottom] (the composer panel's top),
 * at the right, its right edge on the send button's. It FLOATS over the transcript: no band behind it, the text runs on
 * around and behind it, and its own solid surface keeps it legible (Lift's floating surface in light, [JumpDark] in dark).
 * The maintainer's pick, pm 2026-11-28 ("Right-aligned (Recommended)", the jump-float variants). Before it, a solid band with a
 * 32dp gradient sat under a centred button; the chat's own 12dp edge fade above the composer is separate and stays.
 */
@Composable
fun BoxScope.JumpToLatestLayer(visible: Boolean, bottom: Dp, onClick: () -> Unit) {
    val fs = LocalDensity.current.fontScale
    val slack = (JumpToLatestGeometry.target(fs) - JumpToLatestGeometry.disc(fs)) / 2
    JumpToLatestButton(visible, onClick, Modifier.align(Alignment.BottomEnd)
        .padding(end = (JumpToLatestGeometry.RIGHT_INSET - slack).coerceAtLeast(0.dp), bottom = (bottom + JumpToLatestGeometry.GAP - slack).coerceAtLeast(0.dp)))
}

/** The button: fades and scales in and out (M3's enter/exit; iOS settles its own motion). */
@Composable
fun JumpToLatestButton(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val fs = LocalDensity.current.fontScale
    val disc = JumpToLatestGeometry.disc(fs)
    val motion = Motion
    AnimatedVisibility(visible, modifier,
        // under Reduce Motion it fades only: no scale (Motion.still)
        enter = fadeIn(motion.fadeIn()) + if (motion.still) androidx.compose.animation.EnterTransition.None else scaleIn(motion.fadeIn(), initialScale = 0.8f),
        exit = fadeOut(motion.fadeOut()) + if (motion.still) androidx.compose.animation.ExitTransition.None else scaleOut(motion.fadeOut(), targetScale = 0.8f)) {
        Box(Modifier.size(JumpToLatestGeometry.target(fs)).clip(CircleShape).clickable(onClick = onClick).testTag("chat.jumpToLatest")
            .semantics { contentDescription = JUMP_TO_LATEST_LABEL }, contentAlignment = Alignment.Center) {
            // light: the composer's own surface (Lift: white, 10dp elevation in the cool shadow, the 0.5dp hairline), so
            // the two read as one family; dark: the raised fill and its edge
            // a theme's raised rung and edge (TeemoonPalette.sheetRaised / raisedEdge); the default's are JumpDark's
            val p = TeemoonColors.palette
            val surface = if (LocalLightStyle.current != null) Modifier.size(disc).floatingSurface(CircleShape, p.sheetRaised)
                else Modifier.size(disc).clip(CircleShape).background(p.sheetRaised).border(JumpDark.edgeWidth, p.raisedEdge, CircleShape)
            Box(surface.testTag("chat.jumpToLatest.disc"), contentAlignment = Alignment.Center) { Chevron(disc * 0.4f, TeemoonColors.label) }
        }
    }
}

@Composable
internal fun Chevron(size: Dp, color: Color) = Canvas(Modifier.size(size)) {
    val w = 2.dp.toPx(); val sw = this.size.width; val sh = this.size.height
    drawPath(Path().apply { moveTo(sw * 0.16f, sh * 0.34f); lineTo(sw / 2, sh * 0.68f); lineTo(sw * 0.84f, sh * 0.34f) },
        color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
