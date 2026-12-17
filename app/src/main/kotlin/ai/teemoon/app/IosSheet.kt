package ai.teemoon.app

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onPlaced

// android-only: the iOS 26 sheet, measured on the tag's captures rather than Material's fixed half detent.
//   floating: 8pt side and bottom insets at rest (edge to edge at the large detent), corners concentric with the screen's, the medium detent puts the sheet top at 47.5% of the
//   screen and the large at 8.3%; the bottom edge stays put while the top moves. Material's ModalBottomSheet
//   offers only "50% of the container" and no custom detent, which is why "browse near.ai" fell off the half
//   sheet here and not on iOS.

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.Dp
import kotlin.math.sqrt
import kotlinx.coroutines.Job

/**
 * The bottom safe-area a sheet's scrolling content must end above. The sheet consumes the navigation-bar inset (its own
 * frame is placed over the home-indicator area, as UIKit's is), so a page's `navigationBarsPadding()` reads zero inside
 * it — and every sheet page's last lines ended under the gesture bar and the 44dp corner, unreachable by scrolling
 * (the trust sheet, both rungs, Pixel 10 Pro 2026-09-24). iOS's scroll views add the safe area below their content.
 * Zero outside a sheet, where the page's own inset padding already applies.
 */
val LocalSheetBottomInset = compositionLocalOf { 0.dp }

/** The end of a sheet page's scrolling content: the sheet's safe area plus [extra] (the document's own bottom padding). */
@Composable
fun SheetScrollEnd(extra: Dp = 0.dp) {
    Spacer(Modifier.height(LocalSheetBottomInset.current + extra))
}

/**
 * How far a sheet at [top] has risen toward the large detent, 0..1: the presenter's recede (UIKit recedes it at the large
 * detent only). Measured from where the sheet rests, never above medium: the where sheet rests at two thirds (WHERE) and
 * the first run higher still, and measured from medium the chat receded a third of the way with the sheet at rest (the
 * design review of 31373b33). A sheet that opens full recedes all the way.
 */
internal fun sheetLift(top: Float, tops: List<Float>): Float {
    val base = tops.first().coerceAtMost(SheetDetents.MEDIUM).takeIf { it > SheetDetents.LARGE } ?: SheetDetents.MEDIUM
    return ((base - top) / (base - SheetDetents.LARGE)).coerceIn(0f, 1f)
}

object SheetDetents {
    const val MEDIUM = 0.475f
    const val LARGE = 0.083f
    /**
     * The where sheet's partial detent (and its levels page's): about two thirds of the screen (the maintainer 2026-11-13, "Ok
     * make bigger"; iOS leaves .medium for about 0.66), so 4-5 model rows show under the header at default size.
     */
    const val WHERE = 0.34f
    /** WhereSheetView's first run: `.fraction(0.76)` of the large detent. */
    const val FIRST_RUN = 0.327f
}

/**
 * A sheet with explicit detents. [tops] are the resting positions offered (fractions of the screen height, smaller
 * is taller); the sheet opens at the first one. Drag, scrim tap and a downward fling past the lowest detent call
 * [onDismiss]; the caller drops [visible] and the sheet animates out. Inner scrollables expand the sheet before
 * they scroll, and collapse it when they are scrolled back to their top, as UIKit's do.
 */
@Composable
fun IosSheet(
    visible: Boolean, tops: List<Float>, onDismiss: () -> Unit, grabber: Boolean, scrimAlpha: Float = 0.45f,
    containerColor: Color,
    /**
     * How far the sheet has risen from where it rests toward the large detent, 0..1 ([sheetLift]), written as it moves. UIKit
     * scales the presenting view down and pushes it under the sheet's top edge at the large detent (the chat's bar
     * is not visible above a large sheet on the tag); the presenter reads this to do the same.
     */
    lift: MutableFloatState? = null,
    /**
     * A back gesture's progress on this sheet, 0..1 (smoothed by the caller): the sheet narrows and sinks with it, as
     * Material 3's bottom sheet previews its dismissal; released, the sheet leaves as narrow as the finger left it.
     */
    back: () -> Float = { 0f },
    /** Names this sheet's settles in a system trace (NavTrace): `<traceLabel>:open`, `:close` or `:detent`. */
    traceLabel: String = "sheet",
    /** Drawn at its first detent from the first frame, with no rise (the snapshot tests' at-rest sheet). */
    atRest: Boolean = false,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val screenPx = with(density) { maxHeight.toPx() }
        val margin = with(density) { 8.dp.toPx() }
        val anchors = tops.sorted().map { it * screenPx }          // tallest first
        val hiddenPx = screenPx
        val scope = rememberCoroutineScope()
        var shown by remember { mutableStateOf(atRest && visible) }
        val settleSpec = Motion.spatial<Float>()
        // THE FINGER MOVES THE SHEET SYNCHRONOUSLY; only a settle animates. Each drag delta used to launch its own
        // `snapTo` coroutine: a delta landed a frame late about every tenth frame (a stall, then a double step) and the
        // first ones stepped backwards. And the settle started from rest: onPreFling settled with the fling's velocity,
        // then onPostFling settled AGAIN with zero and cancelled it — a flick reached y 297, snapped back 163 px and crept
        // up from a standstill (Pixel 10 Pro at 60 fps, 2026-10-06). UIKit carries the release velocity into the spring.
        val motion = remember { SheetMotion(if (atRest && visible) anchors.last() else hiddenPx) }

        fun nearest(y: Float, velocity: Float): Float {
            // a decisive fling goes one detent in its direction; otherwise the closest resting position, hidden included
            val rest = anchors + hiddenPx
            val current = rest.minByOrNull { abs(it - y) } ?: hiddenPx
            if (abs(velocity) > 1600f) {
                val idx = rest.indexOf(current)
                return if (velocity > 0) rest.getOrElse(idx + 1) { hiddenPx } else rest.getOrElse(idx - 1) { rest.first() }
            }
            return current
        }
        /** One spring to [target], from where the sheet is and how fast it is moving (px/s, down positive). */
        fun animateTo(target: Float, velocity: Float = 0f, then: () -> Unit = {}) {
            motion.job?.cancel()
            // A critically damped spring overshoots its target when it starts faster than ω·distance (ω = √stiffness), and
            // the clamp then stopped it dead at the detent. Capped there, the release speed carries into a deceleration
            // that lands on the detent (measured against the iOS sheet: a flick at rest in ~250 ms against 291, a 0.7 s
            // drag in 861 against 868 — close enough; the stiffness is Compose's, not tuned to UIKit's).
            val toward = (target - motion.y) * velocity > 0
            val cap = sqrt(SHEET_STIFFNESS) * abs(target - motion.y)
            val v0 = if (toward) velocity.coerceIn(-cap, cap) else velocity
            val label = traceLabel + when { target >= hiddenPx -> ":close"; motion.y >= hiddenPx -> ":open"; else -> ":detent" }
            motion.job = scope.launch {
                val cookie = NavTrace.begin(label)
                try { animate(motion.y, target, v0, settleSpec) { v, _ -> motion.y = v.coerceIn(anchors.first(), hiddenPx) } }
                finally { NavTrace.end(label, cookie) }
                then()
            }
        }
        fun settle(velocity: Float) {
            val target = nearest(motion.y, velocity)
            animateTo(target, velocity) { if (target >= hiddenPx) { shown = false; onDismiss() } }
        }
        fun dragBy(delta: Float) { motion.job?.cancel(); motion.y = (motion.y + delta).coerceIn(anchors.first(), hiddenPx) }

        LaunchedEffect(visible) {
            // a user drag is the only thing that cancels these now (a field focusing itself — bringIntoView — is not user
            // input and never reaches the sheet), so the open always ends at its detent rather than parked half-way
            if (visible) { shown = true; if (motion.y != anchors.last()) animateTo(anchors.last()) }   // in from the bottom to the first (lowest) detent
            else if (shown) animateTo(hiddenPx) { shown = false }
        }
        // a committed back gesture's shrink carries into the exit (Material's preview continues; the caller's progress
        // springs back to 0 as the route changes, and the sheet re-widened while it sank: design review of f57ea4f5)
        // read in composition, and the last value while visible held: in the frame the sheet is let go the caller's
        // progress is already 0
        val backNow = back()
        val heldBack = remember { mutableFloatStateOf(0f) }
        if (visible) SideEffect { heldBack.floatValue = backNow }
        val shownBack = if (visible) backNow else heldBack.floatValue
        if (lift != null) {
            LaunchedEffect(tops, screenPx) { snapshotFlow { motion.y }.collect { y -> lift.floatValue = sheetLift(y / screenPx, tops) } }
        }
        if (!shown && !visible) return@BoxWithConstraints

        val progress = ((hiddenPx - motion.y) / (hiddenPx - anchors.last())).coerceIn(0f, 1f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrimAlpha * progress))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { animateTo(hiddenPx) { shown = false; onDismiss() } }
            .testTag("sheet.scrim").semantics { contentDescription = A11yLabels.DISMISS_SHEET; motionAlpha = scrimAlpha * progress })

        val drag = rememberDraggableState { delta -> dragBy(delta) }
        val visibleNow by rememberUpdatedState(visible)   // the connection is remembered once; read the live flag
        val nested = remember {
            object : NestedScrollConnection {
                /** The sheet took this gesture's scroll, so its fling is the sheet's too — settled once, in onPreFling. */
                var sheetTookScroll = false
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    // only the user's finger moves the sheet: a bringIntoView (a field taking focus) or a programmatic scroll is
                    // not a drag, and a sheet on its way out ignores everything
                    if (source != NestedScrollSource.UserInput || !visibleNow) return Offset.Zero
                    // scrolling up while the sheet can still rise: the sheet takes it
                    if (available.y < 0 && motion.y > anchors.first()) {
                        val take = maxOf(available.y, anchors.first() - motion.y)
                        dragBy(take); sheetTookScroll = true; return Offset(0f, take)
                    }
                    return Offset.Zero
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || !visibleNow) return Offset.Zero
                    // scrolling down with the child at its top: the sheet comes down
                    if (available.y > 0) { dragBy(available.y); sheetTookScroll = true; return Offset(0f, available.y) }
                    return Offset.Zero
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!visibleNow) return Velocity.Zero
                    val resting = anchors.any { abs(it - motion.y) < 1f }
                    val took = sheetTookScroll; sheetTookScroll = false
                    // the sheet is between detents: the whole fling is its settle, and the list does not fling under it
                    if (took || !resting) { settle(available.y); return available }
                    return Velocity.Zero
                }
                // a fling the list ran (the sheet resting at a detent the whole gesture) is not the sheet's to settle; only
                // what the list left over at its top edge — pulled down past it — moves the sheet
                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    if (!visibleNow || available.y <= 0f || motion.job?.isActive == true) return Velocity.Zero
                    settle(available.y); return available
                }
            }
        }
        val topPx = motion.y
        // The sheet carries its own ground AND its theme pattern, anchored to its top edge, so a drag moves the dots with it
        // (the maintainer via pm 2026-12-09: "Ios actually looks like a sheet is pulled but android doesnt"). The ground is
        // [containerColor], opaque; the pattern is the page's themePattern, which reads this frame (ThemeDecor.kt).
        val patternFrame = remember { SheetPatternFrame(top = SHEET_CONTENT_TOP) }
        // the bottom edge sits 8pt above the screen's bottom, over the home-indicator area (measured: 0.99 of the screen on the
        // tag; subtracting the gesture-nav inset here left every Android sheet ~23pt short)
        // iOS 26's frame (the where sheet's reference, iOS, private notes): at its resting detent
        // the sheet floats 8pt in from each side with corners concentric with the screen's (~53pt on the iPhone); dragged to the
        // large detent it widens to the screen's edges, the corners still the screen's. Here the side inset follows the rise
        // (sheetLift) and the corner is the display's own radius less the inset (Android 12+ reports it), else 52dp (44 at rest,
        // the value measured on the tag before the display's radius was read).
        val rise = sheetLift(topPx / screenPx, tops)
        val sideInset = SHEET_SIDE_INSET * (1f - rise)
        val corner = (screenCorner() - sideInset).coerceAtLeast(0.dp)
        // the header's buttons nest in this corner (SheetButtons): read through a state so the bar re-lays, not recomposes
        val cornerNow = remember { mutableStateOf(corner) }
        SideEffect { cornerNow.value = corner }   // applied before this frame's layout
        val readCorner = remember { { cornerNow.value } }
        // the bottom inset goes with the sides: edge to edge at the large detent reaches the screen's bottom too
        val heightDp = with(density) { (screenPx - topPx - margin * (1f - rise)).coerceAtLeast(0f).toDp() }
        Box(
            Modifier.fillMaxWidth().align(Alignment.TopCenter)
                .offset { IntOffset(0, topPx.roundToInt()) }
                .graphicsLayer {
                    val p = shownBack
                    if (p > 0f) {
                        scaleX = 1f - SHEET_BACK_SHRINK_X.toPx() / size.width * p
                        scaleY = 1f - SHEET_BACK_SHRINK_Y.toPx() / size.height * p
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                }
                .testTag("sheet")
                .padding(horizontal = sideInset)
                .height(heightDp)
                // the pattern's anchor: the sheet's own frame, so its dots travel with it (LocalSheetPatternFrame)
                .onPlaced { patternFrame.coords = it }
                // Android's native circular corner, not ContinuousCornerShape: HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; a continuous Path cost ~4-5 ms of COMMAND_ISSUE a frame in scrolling sheets and lists (private notes). The maintainer 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown" (docs/ANDROID_NATIVE.md). The ground is drawn in the shape too, so its edge is anti-aliased; the clip trims the content
                // and the theme pattern under it
                .clip(RoundedCornerShape(corner))
                .background(containerColor, RoundedCornerShape(corner))
                .draggable(drag, Orientation.Vertical, enabled = visible, onDragStopped = { v -> settle(v) })
                .nestedScroll(nested)
                .consumeWindowInsets(WindowInsets.statusBars).consumeWindowInsets(WindowInsets.navigationBars),
        ) {
            Box(Modifier.fillMaxSize()) {
                // read RAW here, before the consumption below reaches the content: that is the height a page must end above
                val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
                CompositionLocalProvider(LocalSheetBottomInset provides navBottom, LocalSheetPatternFrame provides patternFrame, LocalSheetCorner provides readCorner) {
                    // ONE inset, grabber or not: on iOS 26 a sheet's bar title sits ~27pt under its top edge either way. 18/6
                    // put the chats title 2dp low and every settings page's 10dp high (parity capture, 2026-10-05).
                    Box(Modifier.fillMaxSize().padding(top = SHEET_CONTENT_TOP)) { content() }
                }
                // the grabber as iOS 26 draws it, measured on the where sheet's still (iOS): ~57 x 3.5pt, its top 6pt under the
                // sheet's edge; a fixed width, not a share of the sheet's (10% drew 39dp on a Pixel)
                if (grabber) Box(Modifier.align(Alignment.TopCenter).padding(top = 6.dp).height(GRABBER_H).width(GRABBER_W).clip(RoundedCornerShape(GRABBER_H / 2)).background(TeemoonColors.tertiaryLabel.copy(alpha = 0.5f)).testTag("sheet.grabber"))
            }
        }
    }
}

/** The sheet's side inset at its resting detent (none at the large detent): iOS 26's floating sheet. */
internal val SHEET_SIDE_INSET = 8.dp
internal val GRABBER_W = 57.dp
internal val GRABBER_H = 3.5.dp

/** The display's corner radius (Android 12+: the top-left rounded corner the window reports), else 52dp. */
@Composable
private fun screenCorner(): Dp {
    val view = androidx.compose.ui.platform.LocalView.current
    val density = LocalDensity.current
    // read each time, not remembered: the window's insets are null until the view is attached
    val px = if (android.os.Build.VERSION.SDK_INT >= 31)
        view.rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius else null
    return if (px != null && px > 0) with(density) { px.toDp() } else 52.dp
}

/** The content's inset under the sheet's top edge (a page's pattern fills it: [SheetPatternFrame.top]). */
internal val SHEET_CONTENT_TOP = 16.dp

/**
 * A sheet's round header buttons, concentric with its corner (backlog #63, the maintainer 2026-12-13: "in ios the corners are designed
 * so that they look correct next to each other but in android, we're using the standard rounded corner and it doesnt look
 * right next to the circle buttons"; pm's decision 2026-12-14, variant B). The corner stays the display's radius less the
 * float inset; the buttons go [inset] from the top AND the side, so a 44 dp disc's centre is the corner arc's centre (screen →
 * sheet → button, iOS's nesting). Worked out per device and per frame of a drag: at the large detent the corner is the
 * display's own and the inset grows with it, the side inset shrinking by as much, so the button stays put across the screen.
 * Below Android 12 (no display radius: 52 − 8 = 44 at rest) it is 22. SheetButtonInsetTest holds the centres.
 * The same native round rect draws the corner as before (Outline.Rounded, HWUI's fast path): only where the buttons sit moved.
 */
object SheetButtons {
    /** The header's round buttons' radius: [CircleButton] is a 44 dp disc, [PillButton] 44 tall with round ends. */
    val RADIUS = 22.dp
    /** A corner too tight to nest a button in (a display with almost no radius) keeps the 8 dp the bar always had. */
    val MIN_INSET = 8.dp
    fun inset(sheetCorner: Dp): Dp = (sheetCorner - RADIUS).coerceAtLeast(MIN_INSET)
}

/**
 * The corner of the sheet this content is in, read when the header lays out (a lambda, so a drag that moves the corner
 * re-lays the bar without recomposing it). Null outside a sheet: the chat's own bar keeps its 8 dp.
 */
internal val LocalSheetCorner = androidx.compose.runtime.staticCompositionLocalOf<(() -> Dp)?> { null }

/** The sheet's settle spring: Compose's own medium-low stiffness, critically damped (no bounce). */
/** Motion.spatial's stiffness: the fling cap above is worked out from it. */
private const val SHEET_STIFFNESS = Spring.StiffnessMediumLow

/** The sheet's position (px from the top of the screen) and the settle in flight, if any. */
private class SheetMotion(start: Float) {
    var y by mutableFloatStateOf(start)
    var job: Job? = null
}

