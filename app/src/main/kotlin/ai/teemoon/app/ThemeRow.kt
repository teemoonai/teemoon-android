// design: Android leads (1.2.0 quick theme switch). The maintainer 2026-12-03 in pm: "i like the idea of selecting creature sitting on
//         the composer but the animations aren't delightful", then "row" (pm's row picker v3, the spec copy
//         the planning notes; decision log the planning notes). It replaces the
//         Animal Crossing wheel (ThemeWheel.kt, 2026-12-02). Then, testing the dev install 2026-12-03 18:45: "Long press on
//         character should show the row of characters". iOS builds the same row in parallel and settles its own motion.
//
// A long press (HOLD_MS) on the jump character: it crouches, and every theme's character pops up from behind the composer
// across its top edge, in equal slots, each at its own seat depth (the animals 22% hidden, the moon 45%), in a wave out
// from the finger, each with a squash and stretch. Sliding along the row: the nearest slot hops, wiggles and shows its
// name on a label kept on the screen, its neighbours lean in, the chat re-themes live through a colour crossfade
// (ThemeRowHost), a firm tick for each character crossed, no closer than 20 ms (RowTicks, iOS); no scrim, blur or zoom. The lift keeps the pick: the others duck back
// in a wave, the pick double-hops with sparkles and hops along the edge home to the seat (ThemeRowRelease, iOS's
// close). A lift on the starting character, or away, saves nothing, and the same close plays for the start. While open, the
// row bobs out of phase. Reduce Motion: fades only. TalkBack keeps the
// character's next / previous theme actions (JumpCharacterTarget).
//
// The STICKY row (#13, 2026-12-12; since the maintainer's call of 2026-12-20 a tap always jumps to the latest, so only
// TalkBack opens it, by activating the character where the jump is not offered): this row in place, with the same motion
// and look, and it stays up (a sticky session, ThemeRowSession.sticky). It closes on a tap on a theme (saved, the same close
// as a lift), a tap on the character again (in its slot: it keeps nothing), or a tap anywhere outside the row. The outside
// tap is the row's: ThemeRowHost lays a catcher over the whole app while the sticky row is up, so the tap only closes it
// and never reaches a link, a button or the composer under it (variant D's rule, without D's scrim: still no scrim, blur
// or zoom). System Back closes it too. TalkBack: the row is a pane ("theme"), each slot an item named as the theme cards name it. No words of its own: the label is the theme's approved
// name (ThemeId.label). No paws (the maintainer 2026-12-03: "i think it looks better without paws but still behind composer").
//
// The mock's numbers (its CSS keyframes and curves) are ThemeRowMotion's; its 44px character in a 46.7px slot is FILL.
//
// Drawing: the row is drawn over the whole app by ThemeRowHost at the root (so the crossfade's picture of the app never
// holds the row), clipped to what is above the composer panel's top edge and outside the panel (ThemeRowGeometry.visible):
// exactly what the opaque panel would leave of a character drawn behind it, so nothing of the row is ever over the send
// button. Every frame is read in the draw and placement phases only: a frame of the row's motion recomposes nothing.
// Each character is rasterised once per open (RowArt) and moved by its own layer's transform and alpha, as iOS's row
// (fix/120-row-frame-cost: the row had drawn its seven vectors every frame; ThemeRowFrameCostTest).
package ai.teemoon.app

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

// ── the geometry (pure: the tests, the smoke tour and iOS read the same numbers) ──────────────────────────────────────

object ThemeRowGeometry {
    /** The sparkles' colour: the pick's accent in the mode shown (iOS: `theme.accentColor`, its accentText). */
    fun sparkleColor(t: ThemeSpec, dark: Boolean): Color = (if (dark) t.dark else t.light).accentText
    /** A character fills this share of its slot's width (the mock: 44px in a 46.7px slot), never more than its size in the chat. */
    const val FILL = 0.94f
    /** The finger travels this far from the press before the row follows it: a held finger's jitter never picks a slot (iOS JumpPress.slop, 10 pt; pm 2026-12-03). */
    val SLOP = 10.dp
    /** The slot under the finger hops this high and grows to [HOVER_SCALE] (about its foot). */
    val HOP = 16.dp
    const val HOVER_SCALE = 1.3f
    /** The neighbours lean toward it: the next ones [LEAN_NEAR]°, the ones after [LEAN_FAR]°, rising [LEAN_LIFT] as they lean. */
    const val LEAN_NEAR = 10f
    const val LEAN_FAR = 4f
    val LEAN_LIFT = 3.dp
    /** The name label: [LABEL_GAP] above the hopped character, at least [LABEL_EDGE] from either side of the screen. */
    val LABEL_GAP = 14.dp
    val LABEL_EDGE = 6.dp
    /** The idle bob while the row is open: up [BOB] and back. */
    val BOB = 3.dp
    /** The lift's double hop and the hop home along the edge. */
    val HOP_ONE = 26.dp
    val HOP_TWO = 18.dp
    val HOME_ARC = 34.dp

    /** Slot [i]'s centre: [count] equal slots across the panel ([left], [width]). */
    fun slotCentre(i: Int, left: Float, width: Float, count: Int): Float = left + width / count * (i + 0.5f)
    /** The slot nearest [x] (the one it is in): every x picks one, the ends clamp. */
    fun slot(x: Float, left: Float, width: Float, count: Int): Int =
        floor((x - left) / (width / count)).toInt().coerceIn(0, count - 1)

    /** The held finger is away once it is more than this above the row's top: the start shows again (pm 2026-12-06, iOS's spec). */
    val CANCEL_ABOVE = 60.dp
    /**
     * The row's top: a [size] character standing whole on the panel's top [edge] (the tallest seat; a peeker shows less), and
     * never below [pressY], the press that opened the row: that finger is on the character, so its own height is never
     * "above the row" (c012cb6a cancelled a slide at the press's height on the Pixel's smoke tour, axolotl light, with the
     * edge and size read from clipped boxes another node measured).
     */
    fun rowTop(edge: Float, size: Float, pressY: Float = Float.MAX_VALUE): Float = minOf(edge - size, pressY)
    /**
     * The press that opened the row, still down at [p] (root px): the slot under its x, at ANY height from [cancelAbove]
     * over [rowTop] down to the screen's bottom (over the composer, the keyboard, the nav bar); null — away: the start shows
     * again until the finger comes back — once it is higher than that, or off either side of the [windowWidth]-wide window. The maintainer 2026-12-06 via pm: "if i
     * long press i have to also shift up to see the selections bounce": a thumb held low, or slid down so it no longer
     * covers the row, must keep picking by x alone.
     */
    fun slotAt(p: Offset, panel: Rect, rowTop: Float, cancelAbove: Float, windowWidth: Float, count: Int): Int? =
        if (p.y < rowTop - cancelAbove || p.x < 0f || p.x > windowWidth) null else slot(p.x, panel.left, panel.width, count)
    /** A character's size in the row: its size in the chat now ([current]), never wider than its slot allows. */
    fun size(current: Float, width: Float, count: Int): Float = minOf(current, width / count * FILL)
    /** The foot (the box's bottom) of a [size] character at its seat: [fraction] of it above the panel's top [edge]. */
    fun restFoot(edge: Float, size: Float, fraction: Float): Float = edge + size * (1f - fraction)
    /** Behind the panel: its top past the panel's corner, so nothing of it shows beside the corner either. */
    fun hiddenFoot(edge: Float, size: Float, radius: Float): Float = edge + radius + size
    /** How far slot [i] leans with [hover] under the finger (positive: clockwise, toward the right). */
    fun lean(i: Int, hover: Int): Float = when (i - hover) {
        1 -> -LEAN_NEAR; -1 -> LEAN_NEAR; 2 -> -LEAN_FAR; -2 -> LEAN_FAR; else -> 0f
    }
    /** The label's left: centred on [centre], kept [edge] inside both sides of a [screen]-wide window. */
    fun labelLeft(centre: Float, labelWidth: Float, screen: Float, edge: Float): Float =
        (centre - labelWidth / 2f).coerceIn(edge, maxOf(edge, screen - labelWidth - edge))
    /** The label's bottom: [gap] above the top of the hovered character (at [restFoot], hopped [hop], grown to [HOVER_SCALE]). */
    fun labelBottom(restFoot: Float, size: Float, hop: Float, gap: Float): Float = restFoot - hop - size * HOVER_SCALE - gap
    /**
     * A tap's slot on the sticky row (#13): the slot under [p] (root px) when it is on the row's band — over the [panel]'s
     * width, from its top edge up to a [size] character hopped [hop] and grown to [HOVER_SCALE] — else null (outside: the tap
     * closes the row). Below the edge is the composer, never the row.
     */
    fun tapSlot(p: Offset, panel: Rect, size: Float, hop: Float, count: Int): Int? =
        if (panel.width <= 0f || p.x < panel.left || p.x > panel.right || p.y > panel.top || p.y < panel.top - size * HOVER_SCALE - hop) null
        else slot(p.x, panel.left, panel.width, count)

    /**
     * Where the row draws: above the panel's top edge, and beside the panel down to its corners' depth, never on the panel
     * ([panel] and its corner [radius]). What an opaque panel leaves of a character behind it; the send button is inside it.
     */
    fun visible(panel: Rect, radius: Float, width: Float): Path {
        val above = Path().apply { addRect(Rect(0f, -10_000f, width, panel.top + radius)) }
        val onPanel = continuousRectPath(panel, radius)   // the panel's own shape (ContinuousCornerShape)
        return Path().apply { op(above, onPanel, PathOperation.Difference) }
    }
    /** Whether the point is in [visible]'s region (the tests' check, without a Path). */
    fun drawsAt(p: Offset, panel: Rect, radius: Float): Boolean {
        if (p.y >= panel.top + radius) return false
        if (!panel.contains(p)) return true
        return !continuousRectContains(panel, radius, p)
    }
}

/** The row's motion: the mock's keyframes, ms and curves (CSS cubic-bezier). Reduce Motion fades in [FADE_IN_MS] and out in [FADE_OUT_MS]. */
object ThemeRowMotion {
    /**
     * The long press that opens the row: 0.2 s (iOS, variant/row-hold-0.2: the maintainer 2026-12-07 felt the mock's 260 ms
     * as long). A tap stays a tap (released before it), and a move past the touch slop before it is a scroll, never the row.
     */
    const val HOLD_MS = 200
    /** The character crouches before the others come. */
    const val CROUCH_MS = 200
    /** It moves from the seat into its slot. */
    const val TO_SLOT_MS = 380
    val TO_SLOT = Curve(0.3f, 1.4f, 0.5f, 1f)
    /** The others pop up, [POP_STAGGER_MS] apart going out from the finger, with an overshoot; each squashes and stretches over [SQUISH_MS]. */
    const val POP_MS = 460
    val POP = Curve(0.2f, 1.7f, 0.45f, 1f)
    const val POP_STAGGER_MS = 45
    const val SQUISH_MS = 380
    /** From the pop's start until the row is settled (bobbing, the first hover shown). */
    const val SETTLE_MS = 480 + POP_STAGGER_MS * 7
    /** The slot under the finger hops and wiggles; the one left settles back and lands. */
    const val HOVER_MS = 260
    val HOVER = Curve(0.3f, 1.5f, 0.5f, 1f)
    const val WIGGLE_MS = 420
    const val BACK_MS = 320
    const val LEAN_MS = 220
    val LEAN = Curve(0.3f, 1.6f, 0.5f, 1f)
    const val LABEL_MS = 260
    const val LABEL_OUT_MS = 150
    /** The bob: slot i's period BOB_MS + i × BOB_STEP_MS, started i × BOB_PHASE_MS in, so no two move together. */
    const val BOB_MS = 1800
    const val BOB_STEP_MS = 90
    const val BOB_PHASE_MS = 230
    /** The lift: the others squash and duck back in a wave out from the pick. */
    const val DUCK_STAGGER_MS = 35
    const val DUCK_SQUASH_MS = 120
    const val DUCK_DELAY_MS = 90
    const val DUCK_MS = 260
    val DUCK = Curve(0.5f, 0f, 0.9f, 0.5f)
    /** The pick's double hop (up, down; up, down) and the hop home. */
    const val UP_ONE_MS = 200
    const val DOWN_ONE_MS = 180
    const val UP_TWO_MS = 170
    const val DOWN_TWO_MS = 160
    val UP = Curve(0.2f, 0.8f, 0.4f, 1f)
    val DOWN = Curve(0.6f, 0f, 0.9f, 0.6f)
    const val HOME_MS = 420
    val HOME = Curve(0.42f, 0f, 0.58f, 1f)
    const val SPARKLE_MS = 620
    /** The pick's sparkles: these glyphs, as text (iOS's ThemeRowMotion.sparkles, the mock's), 13sp, in the pick's accent. */
    val SPARKLES = listOf("✦", "♥", "✦", "✧", "♥")
    val SPARKLE_SIZE = 13.sp
    /** The chat's colours crossfading on each re-theme (ThemeRowHost): one picture, faded out over 0.2 s ease-in-out (iOS's
     *  TranscriptViewController.crossfade: ThemeRowMotion.themeFade, .curveEaseInOut). */
    const val CROSSFADE_MS = 200
    val CROSSFADE = Curve(0.42f, 0f, 0.58f, 1f)
    /** The crossfade's picture of the app, at most this long: past it the re-theme goes without a crossfade. */
    const val CAPTURE_MS = 120L
    const val FADE_IN_MS = 200
    const val FADE_OUT_MS = 180
    val EASE_OUT = Curve(0f, 0f, 0.58f, 1f)
    val LINEAR = Curve(0f, 0f, 1f, 1f)

    /** A keyframe: at [at] (0..1) the body's x and y scale and its turn (degrees). */
    data class Key(val at: Float, val sx: Float, val sy: Float, val rot: Float = 0f)
    val CROUCH = listOf(Key(0f, 1f, 1f), Key(0.6f, 1.14f, 0.82f), Key(1f, 1f, 1f))
    val POP_SQUISH = listOf(Key(0f, 1f, 1f), Key(0.35f, 0.82f, 1.2f), Key(0.7f, 1.18f, 0.84f), Key(0.85f, 0.96f, 1.04f), Key(1f, 1f, 1f))
    val LAND = listOf(Key(0f, 1f, 1f), Key(0.4f, 1.16f, 0.86f), Key(0.75f, 0.97f, 1.03f), Key(1f, 1f, 1f))
    val WIGGLE = listOf(Key(0f, 1.3f, 1.3f, 0f), Key(0.25f, 1.24f, 1.36f, -9f), Key(0.5f, 1.36f, 1.24f, 8f), Key(0.75f, 1.3f, 1.3f, -4f), Key(1f, 1.3f, 1.3f, 0f))
    val DUCK_SQUASH = listOf(Key(0f, 1f, 1f), Key(1f, 1.12f, 0.86f))

    /**
     * [keys] at [p]: [curve] once over the whole play, then linear between the keyframes (iOS RowSquish.pose at 1cac9c86;
     * the duck's curve is [LINEAR], every other squash's [EASE_OUT]). Until 2026-12-08 this eased each segment, as CSS
     * applies a keyframe animation's timing function; the motion is iOS's, so its rule wins.
     */
    fun at(keys: List<Key>, p: Float, curve: Curve = EASE_OUT): Key {
        val q = p.coerceIn(0f, 1f)
        val e = ThemeRowRelease.ease(curve, q)
        val j = keys.indexOfFirst { it.at >= e }
        if (j <= 0) return keys[0].copy(at = q)
        val a = keys[j - 1]; val b = keys[j]
        val t = (e - a.at) / (b.at - a.at)
        return Key(q, lerp(a.sx, b.sx, t), lerp(a.sy, b.sy, t), lerp(a.rot, b.rot, t))
    }

    /** Slot [i]'s bob (0 at rest, −1 at the top) at [ms] since the row settled. */
    fun bob(i: Int, ms: Long): Float {
        val period = BOB_MS + i * BOB_STEP_MS
        val phase = ((ms + i * BOB_PHASE_MS) % period).toFloat() / period
        return -(0.5f - 0.5f * cos(2f * PI.toFloat() * phase))
    }
}

/** What the row's frame knows: the panel, its corner, the seat (all in the row's own px), the row's character size. */
class ThemeRowFrame(val panel: Rect, val radius: Float, val home: Rect, val size: Float, val width: Float, val count: Int,
    private val fractions: List<Float>, private val density: Float) {
    val edge get() = panel.top
    fun centre(i: Int) = ThemeRowGeometry.slotCentre(i, panel.left, panel.width, count)
    fun restFoot(i: Int) = ThemeRowGeometry.restFoot(edge, size, fractions[i])
    val hiddenFoot get() = ThemeRowGeometry.hiddenFoot(edge, size, radius)
    /** Where the close drops the others: the row size + 6, their top 6 dp under the edge (iOS ThemeRowLayout.hidden); their alpha cuts to 0 there. */
    val closeHidden get() = edge + size + px(ThemeRowRelease.HIDDEN_BELOW.dp)
    /** The seat: the character there at its size in the chat, its foot where the jump character's is. */
    val homeCentre get() = home.center.x
    val homeFoot get() = home.bottom
    val homeScale get() = if (size > 0f) home.width / size else 1f
    fun px(dp: androidx.compose.ui.unit.Dp) = dp.value * density
    val visible: Path by lazy { ThemeRowGeometry.visible(panel, radius, width) }
    /** The panel's rounded rect, the part of [visible]'s top strip the row never draws on. */
    val panelRound: Path by lazy { continuousRectPath(panel, radius) }
    /** The same frame with the panel's top edge at 0 (the motion's own space). */
    fun onEdge() = ThemeRowFrame(panel.translate(0f, -panel.top), radius, home.translate(0f, -panel.top), size, width, count, fractions, density)

    /** Slot [i] settled with [hover] under the finger (the open row between motions; Reduce Motion's only pose). */
    fun settled(i: Int, hover: Int, still: Boolean): RowPose {
        val rest = RowPose(centre(i), restFoot(i))
        if (still || hover < 0) return rest
        if (i == hover) return rest.copy(foot = rest.foot - px(ThemeRowGeometry.HOP), sx = ThemeRowGeometry.HOVER_SCALE, sy = ThemeRowGeometry.HOVER_SCALE)
        val lean = ThemeRowGeometry.lean(i, hover)
        return if (lean == 0f) rest else rest.copy(rot = lean, lift = -px(ThemeRowGeometry.LEAN_LIFT))
    }
}

/** One slot's pose: its foot's centre ([cx], [foot]), its size's scale [k], the body's squash, turn and lift, and alpha. */
data class RowPose(val cx: Float, val foot: Float, val k: Float = 1f, val sx: Float = 1f, val sy: Float = 1f,
    val rot: Float = 0f, val lift: Float = 0f, val alpha: Float = 1f)

// ── the session (one long press) ──────────────────────────────────────────────────────────────────────────────────────

/** Where the row sits: the composer panel and the seated character, root px, written as they are laid out (ChatScreen). */
@Stable
class ThemeRowAnchor {
    var panel by mutableStateOf(Rect.Zero)
    var radius by mutableFloatStateOf(0f)
    var home by mutableStateOf(Rect.Zero)
}

/**
 * One long press's row: the slot it began on ([start]), the slot under the finger ([hover]), and how it ended. [settledFor]
 * opens it already settled (a snapshot, a still), with nothing to animate. [sticky]: a tap's row (#13), with no finger on
 * it: it stays up until [pick] or [dismiss].
 */
@Stable
class ThemeRowSession(val start: Int, val count: Int, private val downX: Float, private val slopPx: Float, val settledFor: Boolean = false,
    val sticky: Boolean = false) {
    enum class Phase { OPEN, PICKED, CANCELLED }
    var hover by mutableIntStateOf(start); private set
    var phase by mutableStateOf(Phase.OPEN); internal set
    /** The row is up and following the finger (the pop-up has ended). */
    var settled by mutableStateOf(settledFor); internal set
    private var moved = false
    /** The characters the finger has crossed so far, skips counted (iOS ThemeRowPicker.crossed): the ticks' input (RowTicks). */
    var crossed = 0; private set

    /** The finger at [x] (root px) over a panel spanning [left]..[left] + [width]; true when the slot under it changed. */
    fun move(x: Float, left: Float, width: Float): Boolean {
        if (width <= 0f) return false
        if (!moved && abs(x - downX) < slopPx) return false
        moved = true
        val h = ThemeRowGeometry.slot(x, left, width, count)
        if (h == hover) return false
        crossed += abs(h - hover)
        hover = h; return true
    }
    /**
     * The finger at [p] (root px): true when the slot under it changed (past the slop, as [move]); out of the reach of
     * [ThemeRowGeometry.slotAt] (away) the slot is the start's.
     */
    fun track(p: Offset, panel: Rect, rowTop: Float, cancelAbove: Float, windowWidth: Float): Boolean {
        if (ThemeRowGeometry.slotAt(p, panel, rowTop, cancelAbove, windowWidth, count) == null) {
            // away (iOS ThemeRowPicker.move(away:)): the start shows again, one change, so the lift keeps the theme;
            // the row keeps the finger, and back over the row x leads again
            if (hover == start) return false
            crossed += abs(hover - start)
            hover = start; return true
        }
        return move(p.x, panel.left, panel.width)
    }
    /** The lift keeps a slot other than the one it began on; on the start it changes nothing. */
    val commits: Boolean get() = hover != start
    /**
     * A tap on slot [i] of the sticky row (#13): another theme is picked (the close plays for it); the start — the character
     * again, in its slot — keeps nothing and closes, as a lift on the start does.
     */
    fun pick(i: Int) {
        if (phase != Phase.OPEN) return
        hover = i.coerceIn(0, count - 1)
        phase = if (hover != start) Phase.PICKED else Phase.CANCELLED
    }
    /** A tap outside the sticky row: it closes and keeps nothing. */
    fun dismiss() { if (phase == Phase.OPEN) { hover = start; phase = Phase.CANCELLED } }

    companion object {
        /** A row already up with [hover] under the finger: the snapshots' and the stills'; [sticky], a tap's row (#13). */
        fun settled(start: Int, count: Int, hover: Int, sticky: Boolean = false) =
            ThemeRowSession(start, count, 0f, 0f, settledFor = true, sticky = sticky).also { it.hover = hover; it.moved = true }
    }
}

/** The row's pose per slot (a readout for the motion check, as the character's: written only while MotionReadout is on). */
val ThemeRowSlotPose = SemanticsPropertyKey<RowPose>("ThemeRowSlotPose")
var SemanticsPropertyReceiver.themeRowSlotPose by ThemeRowSlotPose

/** The host's draw passes and its recordings of the app into the crossfade's layer, counted for the frame-budget check (IdlePerFrameTest). */
object ThemeRowHostDraws {
    @Volatile var draws: Int = 0
    @Volatile var records: Int = 0
    /** The crossfade pictures taken (one per re-theme). */
    @Volatile var pictures: Int = 0
    /** The last crossfade picture's size (px). */
    @Volatile var lastCapture: androidx.compose.ui.unit.IntSize = androidx.compose.ui.unit.IntSize.Zero
    /** While [FrameCostArms.trace]: when each crossfade picture was recorded (System.nanoTime), for the device test's frames. */
    val recordTimes: MutableList<Long> = java.util.Collections.synchronizedList(ArrayList())
}

/**
 * The device frame test's A/B arms (ThemeRowSlideJankTest, fix/120-row-frame-cost): each takes one cost out so the
 * render thread's steady COMMAND_ISSUE can be attributed on a phone. Test hooks only: set by the instrumentation before it
 * launches the activity, false in every app run, so the app draws exactly as shipped unless a test sets one.
 * - [edgeSolid]: the chat's edges drawn SOLID (no title / composer RenderEffect blur), as the high-contrast fallback draws them;
 * - [noCrossfade]: no colour crossfade (no picture, no fade layer): a slot change re-themes at once;
 * - [noRowClip]: the row's characters drawn without the clip to what is above the panel;
 * - [opaquePanel]: the composer panel SOLID (its ground, no glass over the transcript);
 * - [trace]: the picture's record times ([ThemeRowHostDraws.recordTimes]) and the palette's reads ([paletteReads]) counted.
 */
object FrameCostArms {
    @Volatile var edgeSolid = false
    @Volatile var noCrossfade = false
    @Volatile var noRowClip = false
    /** The composer panel drawn opaque (SOLID: no glass over the transcript), to see whether the app under it is re-issued. */
    @Volatile var opaquePanel = false
    @Volatile var trace = false
    /** Compositions that read the palette (TeemoonColors.palette), while [trace]. */
    @Volatile var paletteReads = 0
}

/**
 * The row's own cost, counted for the frame-cost checks (ThemeRowFrameCostTest on the JVM, ThemeRowSlideJankTest on a device):
 * its compositions (the row's body and its label's), and each character drawn from its vector (a VectorPainter's draw) or
 * rasterised to a bitmap. Plain counters: written as the row composes and draws, never read by the app.
 */
object ThemeRowFrameCost {
    @Volatile var compositions: Int = 0
    @Volatile var vectorDraws: Int = 0
    @Volatile var rasters: Int = 0
    /** The slots' readout boxes placed (a layout pass over the row's nodes). */
    @Volatile var placements: Int = 0
}

// ── the host: the app and the row over it; the crossfade over the transcript ───────────────────────────────────────────

/**
 * The root's wrap (MainActivity, inside [LocalThemeSwitcher]): the app, and the row over it. The colour crossfade is the
 * transcript's ([ThemeCrossfadeBox], as iOS's), never the whole app's: the app draws straight through here, row or no row
 * (49a9d250 recorded the whole app into a layer on every draw of the host; IdlePerFrameTest.theClosedRowRecordsNoLayerPerFrame).
 */
@Composable
fun ThemeRowHost(content: @Composable () -> Unit) {
    val switcher = LocalThemeSwitcher.current
    val origin = remember { arrayOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin[0] = it.positionInRoot() }) {
        Box(Modifier.fillMaxSize().drawWithContent { ThemeRowHostDraws.draws++; drawContent() }) { content() }
        val s = switcher?.row
        // system Back while the sticky row is up (pm 2026-12-12, Android convention): it closes the row, keeps nothing and
        // goes no further (no navigation under it); with the row shut, Back is the app's again
        BackHandler(enabled = s != null && s.sticky && s.phase == ThemeRowSession.Phase.OPEN) { switcher?.closeRow() }
        // the sticky row's catcher (#13): over the whole app while a tap's row is up. Every touch is the row's: a tap on a
        // character picks it (the character itself, in its slot, keeps nothing), anything else only closes the row; nothing
        // under it sees the down, a move or the up (the outside tap is swallowed: no link, button or composer fires). No
        // drawing: no scrim, blur or zoom.
        if (s != null && s.sticky && s.phase == ThemeRowSession.Phase.OPEN) Box(Modifier.fillMaxSize().testTag("themeRow.catcher").pointerInput(s) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                var lift: Offset? = null
                while (true) {
                    val e = awaitPointerEvent()
                    e.changes.forEach { it.consume() }
                    val c = e.changes.firstOrNull { it.id == down.id }
                    if (c == null) break
                    if (!c.pressed) { lift = c.position; break }
                }
                if (s.phase != ThemeRowSession.Phase.OPEN) return@awaitEachGesture
                val at = down.position + origin[0]
                val a = switcher.anchor
                val slot = ThemeRowGeometry.tapSlot(at, a.panel, ThemeRowGeometry.size(a.home.width, a.panel.width, Themes.all.size),
                    ThemeRowGeometry.HOP.toPx(), Themes.all.size)
                val tapped = lift != null && (lift - down.position).getDistance() <= viewConfiguration.touchSlop
                if (slot != null && tapped) switcher.pickFromRow(slot) else switcher.closeRow()
            }
        })
        if (s != null) ThemeRow(s, switcher)
    }
}

/**
 * The colour crossfade, over the TRANSCRIPT only (iOS TranscriptViewController.crossfade at 1b95aace: a snapshot of the
 * transcript's view, faded out over it in [ThemeRowMotion.CROSSFADE_MS]; the title bar and the composer re-colour at
 * once). ChatScreen wraps its transcript in it; it installs [ThemeSwitcher.crossfade]: a re-theme takes one picture of
 * [content] (the transcript and its edges), runs the re-theme, and fades the picture out over the re-themed transcript, in
 * the draw phase only, no recomposition per frame. Where no transcript is up there is no crossfade: the re-theme applies
 * at once. Until 2026-12-07 the root's host took the picture of the whole app (fix/120-row-frame-cost: on the Pixel's
 * release build ~30% of the frames over 16.6 ms during a slide came with that picture).
 *
 * One picture per re-theme: [content] goes through the layer only while a crossfade waits for its picture — the frame that
 * draws it into it — and straight through on every other frame. A crossfade lets a frame draw through the layer before it
 * takes the picture, so the picture is the transcript as it is, then re-themes under it.
 */
@Composable
fun ThemeCrossfadeBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val switcher = LocalThemeSwitcher.current
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    var ghost by remember { mutableStateOf<ImageBitmap?>(null) }
    val fade = remember { Animatable(0f) }
    val motion = Motion
    val job = remember { arrayOfNulls<Job>(1) }
    // a crossfade waiting for its picture: the layer records only while it is set (read in the draw phase only)
    var capturing by remember { mutableStateOf(false) }
    // whether the last draw went through the layer (a plain array: written in the draw phase, never observed)
    val live = remember { booleanArrayOf(false) }
    DisposableEffect(switcher) {
        if (FrameCostArms.noCrossfade) { switcher?.crossfade = null; return@DisposableEffect onDispose { } }
        val mine: (() -> Boolean, () -> Unit) -> Unit = { wanted, apply ->
            job[0]?.cancel()
            job[0] = scope.launch {
                capturing = true
                try {
                    // the layer has not held the transcript since the last picture: let one frame draw through it first (the
                    // second wait lets that frame's draw happen), then the layer keeps that recording: the next frames draw
                    // straight through again while its picture is taken (2026-12-07: they recorded it a second time)
                    if (!live[0]) { withFrameMillis { }; withFrameMillis { } }
                    capturing = false
                    val shot = try { withTimeoutOrNull(ThemeRowMotion.CAPTURE_MS) { layer.toImageBitmap() } }
                        catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                    if (!wanted()) return@launch
                    if (shot != null) { ThemeRowHostDraws.pictures++; ThemeRowHostDraws.lastCapture = androidx.compose.ui.unit.IntSize(shot.width, shot.height); ghost = shot; fade.snapTo(1f) }
                    apply()
                    if (shot != null) try { fade.animateTo(0f, motion.row(ThemeRowMotion.CROSSFADE_MS, ThemeRowMotion.CROSSFADE)) } finally { ghost = null }
                } finally { if (job[0] === coroutineContext[Job]) capturing = false }   // a newer crossfade's flag is its own
            }
        }
        switcher?.crossfade = mine
        onDispose { if (switcher?.crossfade === mine) switcher.crossfade = null }
    }
    Box(modifier) {
        Box(Modifier.fillMaxSize().drawWithContent {
            val record = capturing
            live[0] = record
            if (record) {
                // counted per draw that records (a software layer replays its block for a picture: that is not a recording)
                ThemeRowHostDraws.records++; if (FrameCostArms.trace) ThemeRowHostDraws.recordTimes += System.nanoTime()
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            } else drawContent()
        }) { content() }
        // the picture over the transcript, in its own layer: its fade is the layer's alpha, so a frame of the fade re-records nothing
        Box(Modifier.matchParentSize().graphicsLayer { alpha = fade.value }.drawBehind { ghost?.let { drawImage(it) } })
    }
}

// ── the row ───────────────────────────────────────────────────────────────────────────────────────────────────────────

/** Every slot's live pose and the label, the sparkles and the bob: snapshot state written per frame, read only to draw. */
private class RowState(n: Int) {
    val cx = List(n) { mutableFloatStateOf(0f) }; val foot = List(n) { mutableFloatStateOf(0f) }; val k = List(n) { mutableFloatStateOf(1f) }
    val sx = List(n) { mutableFloatStateOf(1f) }; val sy = List(n) { mutableFloatStateOf(1f) }
    val rot = List(n) { mutableFloatStateOf(0f) }; val lift = List(n) { mutableFloatStateOf(0f) }; val alpha = List(n) { mutableFloatStateOf(0f) }
    var label by mutableIntStateOf(-1)
    var labelAlpha by mutableFloatStateOf(0f); var labelScale by mutableFloatStateOf(1f)
    var bobMs by mutableLongStateOf(0L); var bobGain by mutableFloatStateOf(0f)
    var sparkle by mutableFloatStateOf(-1f); var sparkleAt by mutableStateOf(Offset.Zero); var sparkleColor by mutableStateOf(Color.White)
    var top by mutableIntStateOf(-1)   // drawn last (the hovered one, the pick)
    fun pose(i: Int) = RowPose(cx[i].floatValue, foot[i].floatValue, k[i].floatValue, sx[i].floatValue, sy[i].floatValue, rot[i].floatValue, lift[i].floatValue, alpha[i].floatValue)
    fun set(i: Int, p: RowPose) { cx[i].floatValue = p.cx; foot[i].floatValue = p.foot; k[i].floatValue = p.k; sx[i].floatValue = p.sx; sy[i].floatValue = p.sy; rot[i].floatValue = p.rot; lift[i].floatValue = p.lift; alpha[i].floatValue = p.alpha }
}

/** The row's motion: one job per slot and channel (its place, its squash, its turn), a new motion cancelling the old. */
private class RowAnimator(private val st: RowState, private val motion: MotionSpecs, private val scope: CoroutineScope) {
    private enum class Ch { POS, SQUASH, TURN, ALPHA, LABEL }
    private val jobs = HashMap<Pair<Int, Ch>, Job>()

    private suspend fun drive(ms: Int, curve: Curve, delayMs: Int = 0, block: (Float) -> Unit) {
        Animatable(0f).animateTo(1f, motion.row(ms, curve, delayMs)) { block(value) }
    }
    private fun on(i: Int, vararg chs: Ch, body: suspend () -> Unit): Job {
        chs.forEach { jobs.remove(i to it)?.cancel() }
        val j = scope.launch { body() }
        chs.forEach { jobs[i to it] = j }
        return j
    }
    fun cancelAll() { jobs.values.forEach { it.cancel() }; jobs.clear() }

    fun move(i: Int, toCx: Float, toFoot: Float, ms: Int, curve: Curve, delayMs: Int = 0, toK: Float? = null) = on(i, Ch.POS) { moveNow(i, toCx, toFoot, ms, curve, delayMs, toK) }
    suspend fun moveNow(i: Int, toCx: Float, toFoot: Float, ms: Int, curve: Curve, delayMs: Int = 0, toK: Float? = null) {
        val x0 = st.cx[i].floatValue; val f0 = st.foot[i].floatValue; val k0 = st.k[i].floatValue
        drive(ms, curve, delayMs) { t -> st.cx[i].floatValue = lerp(x0, toCx, t); st.foot[i].floatValue = lerp(f0, toFoot, t); if (toK != null) st.k[i].floatValue = lerp(k0, toK, t) }
    }
    fun keys(i: Int, keys: List<ThemeRowMotion.Key>, ms: Int, delayMs: Int = 0, turn: Boolean = false) =
        on(i, *(if (turn) arrayOf(Ch.SQUASH, Ch.TURN) else arrayOf(Ch.SQUASH))) { keysNow(i, keys, ms, delayMs, turn) }
    suspend fun keysNow(i: Int, keys: List<ThemeRowMotion.Key>, ms: Int, delayMs: Int = 0, turn: Boolean = false) {
        val lift0 = st.lift[i].floatValue
        drive(ms, ThemeRowMotion.LINEAR, delayMs) { t -> val k = ThemeRowMotion.at(keys, t); st.sx[i].floatValue = k.sx; st.sy[i].floatValue = k.sy
            if (turn) { st.rot[i].floatValue = k.rot; st.lift[i].floatValue = lerp(lift0, 0f, t) } }
    }
    fun lean(i: Int, deg: Float, liftPx: Float) = on(i, Ch.TURN) {
        val r0 = st.rot[i].floatValue; val l0 = st.lift[i].floatValue
        drive(ThemeRowMotion.LEAN_MS, ThemeRowMotion.LEAN) { t -> st.rot[i].floatValue = lerp(r0, deg, t); st.lift[i].floatValue = lerp(l0, liftPx, t) }
    }
    fun fade(i: Int, to: Float, ms: Int, delayMs: Int = 0) = on(i, Ch.ALPHA) { val a0 = st.alpha[i].floatValue; drive(ms, ThemeRowMotion.LINEAR, delayMs) { t -> st.alpha[i].floatValue = lerp(a0, to, t) } }
    fun label(i: Int, still: Boolean) = on(-1, Ch.LABEL) {
        st.label = i
        if (still) { st.labelScale = 1f; val a0 = st.labelAlpha; drive(ThemeRowMotion.LABEL_MS, ThemeRowMotion.LINEAR) { t -> st.labelAlpha = lerp(a0, 1f, t) }; return@on }
        // the mock's pop: from 0.6 and clear, past 1.08 at 60%, to 1
        drive(ThemeRowMotion.LABEL_MS, ThemeRowMotion.EASE_OUT) { t -> st.labelAlpha = (t / 0.6f).coerceAtMost(1f)
            st.labelScale = if (t < 0.6f) lerp(0.6f, 1.08f, t / 0.6f) else lerp(1.08f, 1f, (t - 0.6f) / 0.4f) }
    }
}

/** The geometry now: the anchor in the row's own px, the row's size fixed at the open ([sizeAt]). */
private fun frameOf(anchor: ThemeRowAnchor, origin: Offset, width: Float, count: Int, fractions: List<Float>, density: Float, sizeAt: Float?): ThemeRowFrame? {
    val p = anchor.panel; val h = anchor.home
    if (p.width <= 0f || h.width <= 0f || width <= 0f) return null
    val panel = p.translate(-origin); val home = h.translate(-origin)
    val size = sizeAt ?: ThemeRowGeometry.size(home.width, panel.width, count)
    return ThemeRowFrame(panel, anchor.radius, home, size, width, count, fractions, density)
}

/**
 * The frame, made again only when what it is made of changes (the anchor, the row's box, the size fixed at the open): every
 * character's layer reads it each frame, and its clip path ([ThemeRowFrame.visible], a path difference) is built once per
 * frame object, not once per frame. Reading it still observes the anchor's and the width's state, as [frameOf] does.
 */
private class FrameMemo(private val count: Int, private val fractions: List<Float>, private val density: Float) {
    private var panel = Rect.Zero; private var radius = -1f; private var home = Rect.Zero; private var origin = Offset.Zero
    private var width = -1f; private var sizeAt: Float? = null; private var last: ThemeRowFrame? = null
    fun of(anchor: ThemeRowAnchor, origin: Offset, width: Float, sizeAt: Float?): ThemeRowFrame? {
        val p = anchor.panel; val r = anchor.radius; val h = anchor.home
        if (last != null && p == panel && r == radius && h == home && origin == this.origin && width == this.width && sizeAt == this.sizeAt) return last
        panel = p; radius = r; home = h; this.origin = origin; this.width = width; this.sizeAt = sizeAt
        last = frameOf(anchor, origin, width, count, fractions, density, sizeAt)
        return last
    }
}

/**
 * Each character's picture, rasterised once per open (iOS's fix: the art drawn once, then only moved): its vector at the
 * row's size (fixed at the open) with its part (the shiba's ears, at its rest alpha) and, dark, its glow, into a bitmap the
 * size the vector painter's own cache would take. Every frame after draws that bitmap through a layer that moves, turns,
 * squashes and fades it; nothing is drawn from a vector again until the size, the density or the mode changes.
 */
private class RowArt(private val n: Int) {
    private val bitmaps = arrayOfNulls<ImageBitmap>(n)
    private var size = -1f; private var dark = false; private var density = 0f
    fun of(i: Int, size: Float, dark: Boolean, density: Float, draw: DrawScope.(Size) -> Unit): ImageBitmap {
        if (size != this.size || dark != this.dark || density != this.density) { bitmaps.fill(null); this.size = size; this.dark = dark; this.density = density }
        bitmaps[i]?.let { return it }
        val px = kotlin.math.ceil(size).toInt().coerceAtLeast(1)
        val b = ImageBitmap(px, px)
        androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(androidx.compose.ui.unit.Density(density), androidx.compose.ui.unit.LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(b), Size(px.toFloat(), px.toFloat())) { draw(Size(size, size)) }
        ThemeRowFrameCost.rasters++
        bitmaps[i] = b
        return b
    }
}

@Composable
private fun ThemeRow(s: ThemeRowSession, switcher: ThemeSwitcher) {
    ThemeRowFrameCost.compositions++
    val all = Themes.all
    val n = all.size
    val motion = Motion
    val still = motion.still
    val density = LocalDensity.current.density
    val dark = TeemoonColors.palette.dark
    val st = remember(s) { RowState(n) }
    val origin = remember { arrayOf(Offset.Zero) }
    val widthPx = remember { mutableFloatStateOf(0f) }
    val sizeAt = remember(s) { arrayOfNulls<Float>(1) }
    val memo = remember(s, density) { FrameMemo(n, all.map { t -> t.character?.let { JumpCharacterGeometry.fraction(it) } ?: 1f }, density) }
    val frame: () -> ThemeRowFrame? = { memo.of(switcher.anchor, origin[0], widthPx.floatValue, sizeAt[0]) }
    // the motion works on the edge (0 = the panel's top, read again every frame where it draws): a re-theme that moves the
    // panel (a theme's font sets its height) carries the row with it, mid-motion too
    val edged: () -> ThemeRowFrame? = { frame()?.onEdge() }
    val measurer = rememberTextMeasurer()
    val glyphs = remember(measurer) { ThemeRowMotion.SPARKLES.map { measurer.measure(it, TextStyle(fontSize = ThemeRowMotion.SPARKLE_SIZE)) } }
    val painters = all.map { painterResource(it.character!!.drawable) }
    val parts = all.map { t -> t.character!!.part.takeIf { it != 0 }?.let { painterResource(it) } }
    val partAlpha = all.map { t -> JumpReactions.rest(t.character!!.reaction).partAlpha }
    // the settled row (a snapshot, a still) is drawn from the pure pose; the live one from the animated state
    val pose: (Int, ThemeRowFrame) -> RowPose = { i, f -> if (s.settledFor) f.settled(i, s.hover, still) else st.pose(i).let { it.copy(foot = it.foot + f.edge) } }

    LaunchedEffect(s) {
        if (s.settledFor) return@LaunchedEffect
        val f0 = snapshotFlow { edged() }.filterNotNull().first()
        sizeAt[0] = f0.size
        val f = edged()!!
        val a = RowAnimator(st, motion, this)
        val c = s.start
        // the seat: the character there, at its size in the chat; the others behind the panel
        for (i in 0 until n) st.set(i, if (i == c) RowPose(f.homeCentre, f.homeFoot, k = f.homeScale, alpha = 1f) else RowPose(f.centre(i), f.hiddenFoot, alpha = if (still) 0f else 1f))
        st.top = c
        // the opening; a lift during it closes the row at once, never after the wave (iOS release:
        // `if !closing { close(at: t) }`): the finger is the row's from the hold, so a slide during it is kept
        val opening = launch {
            if (still) {
                for (i in 0 until n) { st.set(i, f.settled(i, -1, true).copy(alpha = st.alpha[i].floatValue)); a.fade(i, 1f, ThemeRowMotion.FADE_IN_MS) }
                delay(ThemeRowMotion.FADE_IN_MS.toLong())
            } else {
                a.keysNow(c, ThemeRowMotion.CROUCH, ThemeRowMotion.CROUCH_MS)
                for (i in 0 until n) {
                    if (i == c) a.move(i, f.centre(i), f.restFoot(i), ThemeRowMotion.TO_SLOT_MS, ThemeRowMotion.TO_SLOT, toK = 1f)
                    else { val d = abs(i - c) * ThemeRowMotion.POP_STAGGER_MS
                        a.move(i, f.centre(i), f.restFoot(i), ThemeRowMotion.POP_MS, ThemeRowMotion.POP, d)
                        a.keys(i, ThemeRowMotion.POP_SQUISH, ThemeRowMotion.SQUISH_MS, d) }
                }
                delay(ThemeRowMotion.SETTLE_MS.toLong())
            }
        }
        val lifted = launch { snapshotFlow { s.phase }.first { it != ThemeRowSession.Phase.OPEN }; opening.cancel() }
        opening.join(); lifted.cancel()
        var bob: Job? = null
        if (s.phase == ThemeRowSession.Phase.OPEN) {
            s.settled = true
            // the bob, out of phase, from here until the lift
            if (!still) bob = launch { st.bobGain = 1f; val t0 = withFrameMillis { it }; while (true) withFrameMillis { st.bobMs = it - t0 } }
            // follow the finger: a hop, a wiggle and the label for the slot under it; the one left lands; the neighbours lean
            var shown = -1
            val follow = launch {
                snapshotFlow { s.hover }.collect { h ->
                    val g = edged() ?: return@collect
                    val old = shown; shown = h; st.top = h
                    a.label(h, still)
                    if (still) return@collect
                    for (i in 0 until n) when (i) {
                        h -> { a.move(i, g.centre(i), g.restFoot(i) - g.px(ThemeRowGeometry.HOP), ThemeRowMotion.HOVER_MS, ThemeRowMotion.HOVER); a.keys(i, ThemeRowMotion.WIGGLE, ThemeRowMotion.WIGGLE_MS, turn = true) }
                        else -> {
                            if (i == old) { a.move(i, g.centre(i), g.restFoot(i), ThemeRowMotion.BACK_MS, ThemeRowMotion.HOVER)
                                st.sx[i].floatValue = 1f; st.sy[i].floatValue = 1f; st.rot[i].floatValue = 0f; a.keys(i, ThemeRowMotion.LAND, ThemeRowMotion.SQUISH_MS) }
                            val lean = ThemeRowGeometry.lean(i, h)
                            a.lean(i, lean, if (lean == 0f) 0f else -g.px(ThemeRowGeometry.LEAN_LIFT))
                        }
                    }
                }
            }
            snapshotFlow { s.phase }.first { it != ThemeRowSession.Phase.OPEN }
            follow.cancel()
        }
        // the close (ThemeRowRelease, iOS close(at:)): the same motion whether the lift keeps a theme or not; a
        // lift that keeps nothing plays it for the start (the switcher has already restored the theme, nothing saved)
        val pick = if (s.phase == ThemeRowSession.Phase.PICKED) s.hover else s.start
        val g = edged()!!
        a.cancelAll()
        // the bob is the open row's only, and the lean and lift are zeroed: at once, as iOS sets them
        bob?.cancel(); st.bobGain = 0f
        st.top = pick
        val close = ThemeRowRelease(pick, (0 until n).map { g.centre(it) }, (0 until n).map { g.restFoot(it) }, g.closeHidden,
            (0 until n).map { st.pose(it) }, still, g.px(1.dp), st.labelAlpha)
        st.sparkleAt = Offset(g.centre(pick), g.restFoot(pick) - g.size); st.sparkleColor = ThemeRowGeometry.sparkleColor(all[pick], dark)
        // per frame until closesAt, the seat read each frame (the kept theme's seat lands as the lift recomposes the chat);
        // then the row goes and the jump character draws at home (iOS JumpCharacterView.swift:84)
        try {
            val t0 = withFrameMillis { it }
            while (true) {
                val done = withFrameMillis { now ->
                    val ms = (now - t0).toFloat()
                    val h = edged() ?: g
                    val home = ThemeRowRelease.Home(h.homeCentre, h.homeFoot, h.homeScale)
                    for (i in 0 until n) st.set(i, close.pose(i, ms, home))
                    st.sparkle = close.sparkle(ms)
                    st.labelAlpha = close.labelAlpha(ms)
                    ms >= close.closesAt(home)
                }
                if (done) break
            }
        } finally { st.sparkle = -1f }
        if (switcher.row === s) switcher.row = null
    }

    // TalkBack (#13): the tap's row is a pane, announced as it opens and as it closes (the title goes as the close begins)
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin[0] = it.positionInRoot(); widthPx.floatValue = it.size.width.toFloat() }.testTag("themeRow")
        .semantics { if (s.sticky && s.phase == ThemeRowSession.Phase.OPEN) paneTitle = ThemeCopy.THEME }) {
        // the characters: each a bitmap rasterised once (RowArt) in its own layer, and per frame only that layer's
        // translation, turn, squash and alpha change, read in the layer's block (iOS's shape): a frame of the row's motion
        // composes nothing, lays nothing out again and draws no vector. The clip is the parent's: what is above the panel.
        val art = remember(s) { RowArt(n) }
        Box(Modifier.fillMaxSize().drawWithContent {
            val f = frame() ?: return@drawWithContent
            // ThemeRowGeometry.visible's region (above the panel's corners' depth, less the rounded panel) as a rect clip and
            // a round-rect difference: Skia clips both analytically; the Path.op difference was a general path's mask (~0.4 ms
            // a frame of COMMAND_ISSUE on the Pixel, the noRowClip arm)
            if (FrameCostArms.noRowClip) drawContent()
            else clipRect(0f, -10_000f, f.width, f.panel.top + f.radius) { clipPath(f.panelRound, androidx.compose.ui.graphics.ClipOp.Difference) { this@drawWithContent.drawContent() } }
        }) {
            for (i in 0 until n) Box(Modifier.layout { m, _ ->
                val f = frame(); val px = f?.size?.let { kotlin.math.ceil(it).toInt() } ?: 0
                val pl = m.measure(Constraints.fixed(px, px))
                layout(px, px) {
                    // the hovered one (the pick) over the others: read here, so a hover change re-places, never recomposes
                    val top = if (s.settledFor) s.hover else st.top
                    pl.placeWithLayer(0, 0, zIndex = if (i == top) 1f else 0f) {
                        val g = frame()
                        if (g == null || px == 0) { alpha = 0f; return@placeWithLayer }
                        val size = g.size
                        val p = pose(i, g)
                        val bob = if (s.settledFor) 0f else ThemeRowMotion.bob(i, st.bobMs) * g.px(ThemeRowGeometry.BOB) * st.bobGain
                        // the canvas transform the row drew with: translate, then turn and scale about the foot's centre
                        translationX = p.cx - size / 2f
                        translationY = p.foot - size + p.lift + bob
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(size / 2f / px, size / px)
                        rotationZ = p.rot
                        scaleX = p.k * p.sx; scaleY = p.k * p.sy
                        alpha = p.alpha.coerceIn(0f, 1f)
                        // one bitmap per layer: its alpha goes on the draw, no offscreen buffer
                        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    }
                }
            }.drawBehind {
                val f = frame() ?: return@drawBehind
                val c = all[i].character!!
                drawImage(art.of(i, f.size, dark, density) { sz ->
                    if (c.glow != null && dark) drawCharacterGlow(c.glow, sz)
                    ThemeRowFrameCost.vectorDraws++
                    with(painters[i]) { draw(sz) }
                    parts[i]?.let { part -> with(part) { draw(sz, alpha = partAlpha[i]) } }
                })
            })
        }
        // the sparkles: drawn while they burst, over the characters, unclipped
        Canvas(Modifier.fillMaxSize()) {
            if (st.sparkle < 0f) return@Canvas
            val f = frame() ?: return@Canvas
            drawSparkles(st.sparkle, st.sparkleAt + Offset(0f, f.edge), st.sparkleColor, f, glyphs)
        }
        // each slot's place, for the tests and the smoke tour (no words: the row is a gesture; TalkBack has next / previous)
        for (i in 0 until n) Box(Modifier.layout { m, _ ->
            val f = frame(); val px = f?.size?.roundToInt() ?: 0
            val pl = m.measure(Constraints.fixed(px, px))
            layout(px, px) {
                ThemeRowFrameCost.placements++
                // as the app runs, each slot's box holds its rest place (no layout pass, no semantics change per frame:
                // the layers move the art); the motion check's readout follows the live pose
                if (f != null) { val p = if (MotionReadout.on || s.settledFor) pose(i, f) else f.settled(i, -1, still = true)
                    pl.place((p.cx - f.size / 2f).roundToInt(), (p.foot - f.size).roundToInt()) }
            }
        }.testTag("themeRow.slot.${all[i].id.stored}").semantics {
            if (MotionReadout.on) frame()?.let { themeRowSlotPose = pose(i, it) }
            // the tap's row (#13): each theme an item, named as the theme cards name it, the current one selected
            if (s.sticky) { contentDescription = ThemeCopy.a11y(all[i].name); role = Role.Button; selected = i == s.start
                onClick { switcher.pickFromRow(i); true } }
        })
        // the name, over the hovered slot, kept on the screen
        val shownLabel = if (s.settledFor) s.hover else st.label
        // (the live label's alpha and scale are RowState's, read in its placement layer; a settled row's label is whole)
        if (shownLabel >= 0) RowLabel(all[shownLabel], if (s.settledFor) null else st) { lw, lh ->
            val f = frame() ?: return@RowLabel null
            val left = ThemeRowGeometry.labelLeft(f.centre(shownLabel), lw, f.width, f.px(ThemeRowGeometry.LABEL_EDGE))
            val bottom = ThemeRowGeometry.labelBottom(f.restFoot(shownLabel), f.size, if (still) 0f else f.px(ThemeRowGeometry.HOP), f.px(ThemeRowGeometry.LABEL_GAP))
            Offset(left, bottom - lh)
        }
    }
}

@Composable
private fun RowLabel(t: ThemeSpec, live: RowState?, at: (Float, Float) -> Offset?) {
    ThemeRowFrameCost.compositions++
    val light = LocalLightStyle.current
    val plate = if (light != null) light.surface else TeemoonColors.secondaryBackground
    val edge = if (light != null) light.hairline else TeemoonColors.separator
    val shape = RoundedCornerShape(50)
    Box(Modifier.layout { m, c ->
        val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
        layout(p.width, p.height) {
            val o = at(p.width.toFloat(), p.height.toFloat()) ?: return@layout
            p.placeWithLayer(o.x.roundToInt(), o.y.roundToInt()) {
                alpha = live?.labelAlpha ?: 1f
                val k = live?.labelScale ?: 1f
                scaleX = k; scaleY = k
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            }
        }
    }.background(plate, shape).border(2.dp, edge, shape).padding(horizontal = 10.dp, vertical = 3.dp).testTag("themeRow.name")) {
        Text(t.name, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = TeemoonColors.label)
    }
}

/**
 * Five sparkles bursting from above the pick: the glyphs ✦ ♥ ✦ ✧ ♥ as text, in the pick's accent (iOS's
 * ThemeRowLabelView: each glyph's box at the pick's top centre less 6, plus its offset, scaled about its middle).
 */
private fun DrawScope.drawSparkles(p: Float, at: Offset, color: Color, f: ThemeRowFrame, glyphs: List<TextLayoutResult>) {
    for (k in glyphs.indices) {
        val a = (-150f + k * 75f) * PI.toFloat() / 180f
        val r = f.px((34 + (k % 2) * 10).dp)
        val dx = cos(a) * r; val dy = sin(a) * r - f.px(10.dp)
        val (q, scale, alpha, drop) = if (p < 0.6f) (p / 0.6f).let { listOf(it, lerp(0.3f, 1.1f, it), 1f, 0f) }
            else ((p - 0.6f) / 0.4f).let { listOf(1f, lerp(1.1f, 0.8f, it), 1f - it, f.px(8.dp) * it) }
        val g = glyphs[k]
        val topLeft = Offset(at.x - f.px(6.dp) + dx * q, at.y + dy * q - drop)
        val mid = topLeft + Offset(g.size.width / 2f, g.size.height / 2f)
        withTransform({ scale(scale, scale, pivot = mid) }) { drawText(g, color = color, topLeft = topLeft, alpha = alpha.coerceIn(0f, 1f)) }
    }
}
