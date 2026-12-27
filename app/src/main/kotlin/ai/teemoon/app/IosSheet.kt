package ai.teemoon.app

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.layout
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf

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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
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
    // how far the window's bottom is below this sheet's frame (px): what the keyboard covers of the window is not all the sheet's
    val belowFrame = remember { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize().onPlaced { c -> belowFrame.intValue = (c.findRootCoordinates().size.height - c.boundsInWindow().bottom).roundToInt().coerceAtLeast(0) }) {
        val density = LocalDensity.current
        val screenPx = with(density) { maxHeight.toPx() }
        val margin = with(density) { 8.dp.toPx() }
        val screenNow by rememberUpdatedState(screenPx)            // a turn or a resized window changes it under a remembered gesture
        val anchors = tops.sorted()                                // shares of the screen's height, tallest first
        val anchorsNow by rememberUpdatedState(anchors)            // the page changes them under a remembered gesture
        val scope = rememberCoroutineScope()
        var shown by remember { mutableStateOf(atRest && visible) }
        val settleSpec = Motion.spatial<Float>()
        // THE FINGER MOVES THE SHEET SYNCHRONOUSLY; only a settle animates. Each drag delta used to launch its own
        // `snapTo` coroutine: a delta landed a frame late about every tenth frame (a stall, then a double step) and the
        // first ones stepped backwards. And the settle started from rest: onPreFling settled with the fling's velocity,
        // then onPostFling settled AGAIN with zero and cancelled it — a flick reached y 297, snapped back 163 px and crept
        // up from a standstill (Pixel 10 Pro at 60 fps, 2026-10-06). UIKit carries the release velocity into the spring.
        val motion = remember { SheetMotion(if (atRest && visible) anchors.last() else CLOSED) }

        fun nearest(at: Float, velocity: Float): Float {
            // a decisive fling (px/s) goes one detent in its direction; otherwise the closest resting position, closed included
            val rest = anchorsNow + CLOSED
            val current = rest.minByOrNull { abs(it - at) } ?: CLOSED
            if (abs(velocity) > 1600f) {
                val idx = rest.indexOf(current)
                return if (velocity > 0) rest.getOrElse(idx + 1) { CLOSED } else rest.getOrElse(idx - 1) { rest.first() }
            }
            return current
        }
        // Leaving begins HERE, where the release (or the scrim's tap) decides it, not when the slide ends and onDismiss moves
        // the route: a form's key check that answered during the slide saved the setup of a sheet the user had put away (1.2.2).
        val leaving = remember { SheetLeaving() }
        remember(visible) { if (visible) leaving.set(false); visible }   // shown again: before its content's own effects read it
        /**
         * One spring to [target] (a share of the screen), from where the sheet is and how fast it is moving (px/s, down positive).
         * The spring runs in pixels, the sheet keeps the share: a screen that turns meanwhile lands it on the same resting height.
         * A sheet sent to a resting height is not leaving, whoever sent it: back during its slide out brought the page under a form
         * back up in a sheet that still read as leaving, and the next form opened from it could not save (1.2.2).
         */
        fun animateTo(target: Float, velocity: Float = 0f, then: () -> Unit = {}) {
            motion.job?.cancel()
            motion.target = target
            if (target < CLOSED) leaving.set(false)
            val px = screenNow
            val from = motion.at * px; val to = target * px
            // A critically damped spring overshoots its target when it starts faster than ω·distance (ω = √stiffness), and
            // the clamp then stopped it dead at the detent. Capped there, the release speed carries into a deceleration
            // that lands on the detent (measured against the iOS sheet: a flick at rest in ~250 ms against 291, a 0.7 s
            // drag in 861 against 868 — close enough; the stiffness is Compose's, not tuned to UIKit's).
            val toward = (to - from) * velocity > 0
            val cap = sqrt(SHEET_STIFFNESS) * abs(to - from)
            val v0 = if (toward) velocity.coerceIn(-cap, cap) else velocity
            val label = traceLabel + when { target >= CLOSED -> ":close"; motion.at >= CLOSED -> ":open"; else -> ":detent" }
            motion.job = scope.launch {
                val cookie = NavTrace.begin(label)
                try { animate(from, to, v0, settleSpec) { v, _ -> motion.at = (v / px).coerceIn(anchorsNow.first(), CLOSED) } }
                finally { NavTrace.end(label, cookie) }
                then()
            }
        }
        fun dismiss(velocity: Float = 0f) { leaving.set(true); animateTo(CLOSED, velocity) { shown = false; onDismiss() } }
        fun settle(velocity: Float) {
            val target = nearest(motion.at, velocity)
            // back to a detent: not leaving, a sheet caught again on its way out included
            if (target >= CLOSED) dismiss(velocity) else animateTo(target, velocity)
        }
        /** The finger's [delta] px. A sheet it catches on its way out has not left, from the catch: it is in the user's hand again. */
        fun dragBy(delta: Float) {
            motion.job?.cancel(); leaving.set(false)
            motion.at = (motion.at + delta / screenNow).coerceIn(anchorsNow.first(), CLOSED)
        }

        // A page that rests only at full height (a form, pushed into the where sheet at two thirds) raises the sheet as it slides in, and
        // the page it was pushed from finds the sheet where it left it. Settled in composition, so the rise is measured from the same
        // place on the frame the page changes; the effect only moves it.
        val raised = remember { RaisedFrom() }
        remember(tops) {
            // the detent it was at or on its way to, never a height between two (a row tapped while the sheet was still rising).
            // Only a sheet that was already up is raised: one that opens as the form itself (the chat asked) rises from nowhere.
            if (tops.size == 1 && visible && raised.wasUp && raised.at == null)
                raised.at = raised.tops.minByOrNull { abs(it - motion.at) }?.takeIf { it > tops[0] + 0.001f }
            // kept while the sheet is down too: a closed sheet's detents are the settings sheet's, so opening settings changes nothing
            // here, and a list cleared on the way down left a form pushed from settings at half height
            raised.tops = tops
            tops
        }
        SideEffect { raised.wasUp = visible }
        LaunchedEffect(tops, visible) {
            if (!visible) { raised.at = null; return@LaunchedEffect }   // the next opening starts afresh
            val from = raised.at
            if (from != null) { if (tops.size == 1) animateTo(anchors.first()) else { raised.at = null; animateTo(from) } }
            // resting heights that changed under a sheet (a short screen's, after a turn): it goes to the nearest one there is now
            else if (motion.target < CLOSED && anchors.none { near(it, motion.target) }) animateTo(anchors.minBy { abs(it - motion.target) })
        }
        val liftTops = raised.at?.takeIf { tops.size == 1 }?.let { listOf(it) + tops } ?: tops

        LaunchedEffect(visible) {
            // the user's finger is the only thing that cancels these (a field scrolled into view never reaches the sheet: SheetGrip),
            // so the open always ends at its detent rather than parked half-way
            if (visible) { shown = true; if (!near(motion.at, anchors.last())) animateTo(anchors.last()) }   // in from the bottom to the first (lowest) detent
            else if (shown) animateTo(CLOSED) { shown = false }
        }
        // #211: a field in a sheet resting below its top detent had little room or none above the keyboard (the web search key page,
        // half height). As on iOS, the keyboard coming up for a field in it takes the sheet to its top detent.
        val ime = WindowInsets.ime
        // only for a field in this sheet: the composer's keyboard, still going down as a sheet opens over it, took the where sheet to the top
        var focusInside by remember { mutableStateOf(false) }
        val keyboardUp by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
        // and as on iOS, a sheet the keyboard raised goes back to where it was when the keyboard or the focus leaves it, unless it was moved since
        var raisedFrom by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(keyboardUp, visible, focusInside) {
            val wants = keyboardUp && focusInside && visible && !leaving.now
            if (wants && motion.target < CLOSED && motion.target > anchorsNow.first() + 0.001f) { raisedFrom = motion.target; animateTo(anchorsNow.first()) }
            else if (!wants) raisedFrom?.let { from -> raisedFrom = null
                if (visible && !leaving.now && near(motion.target, anchorsNow.first()) && anchorsNow.any { near(it, from) }) animateTo(from) }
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
            LaunchedEffect(liftTops) { snapshotFlow { motion.at }.collect { lift.floatValue = sheetLift(it, liftTops) } }
        }
        if (!shown && !visible) return@BoxWithConstraints

        val progress = ((CLOSED - motion.at) / (CLOSED - anchors.last())).coerceIn(0f, 1f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrimAlpha * progress))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { dismiss() }
            .testTag("sheet.scrim").semantics { contentDescription = A11yLabels.DISMISS_SHEET; motionAlpha = scrimAlpha * progress })

        val drag = rememberDraggableState { delta -> dragBy(delta) }
        val visibleNow by rememberUpdatedState(visible)   // the connection is remembered once; read the live flag
        val grip = remember { SheetGrip() }
        fun resting() = near(motion.at, CLOSED) || anchorsNow.any { near(it, motion.at) }
        // The last word on a gesture: every release settles in its own handler, with its speed; a touch that moved the sheet and ended
        // without one (taken by another gesture, a content that went) is settled here two frames on. Nothing is left between heights.
        fun onFingersUp() {
            scope.launch {
                repeat(2) { withFrameNanos {} }
                if (grip.down) return@launch
                grip.moved = false
                if (visibleNow && !resting() && motion.job?.isActive != true) settle(0f)
            }
        }
        val nested = remember {
            object : NestedScrollConnection {
                /** The sheet took this gesture's scroll, so its fling is the sheet's too — settled once, in onPreFling. */
                var sheetTookScroll = false
                /**
                 * The source alone does not say whose scroll it is: Compose sends the scroll that keeps a focused field in view as
                 * UserInput too (foundation 1.12, ContentInViewNode.launchAnimation), and as the sheet slid away it shrank, the field in
                 * use went out of view, and that scroll was taken for a finger: it cancelled the slide and pulled the sheet back up,
                 * parked half-way (the emulator run, 2026-12-22).
                 */
                fun fingers(source: NestedScrollSource) = source == NestedScrollSource.UserInput && visibleNow && grip.scrolls
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    // only the user's finger moves the sheet: a bringIntoView (a field taking focus) or a programmatic scroll is
                    // not a drag, and a sheet on its way out ignores everything
                    if (!fingers(source)) return Offset.Zero
                    // scrolling up while the sheet can still rise: the sheet takes it
                    if (available.y < 0 && motion.at > anchorsNow.first()) {
                        val take = maxOf(available.y, (anchorsNow.first() - motion.at) * screenNow)
                        dragBy(take); sheetTookScroll = true; return Offset(0f, take)
                    }
                    return Offset.Zero
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (!fingers(source)) return Offset.Zero
                    // scrolling down with the child at its top: the sheet comes down
                    if (available.y > 0) { dragBy(available.y); sheetTookScroll = true; return Offset(0f, available.y) }
                    return Offset.Zero
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!visibleNow) return Velocity.Zero
                    val took = sheetTookScroll; sheetTookScroll = false
                    // the sheet is between detents: the whole fling is its settle, and the list does not fling under it (one already
                    // settling that this gesture never moved goes on where it was going)
                    if (took || (!resting() && motion.job?.isActive != true)) { settle(available.y); return available }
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
        val topPx = motion.at * screenPx
        // The sheet carries its own ground AND its theme pattern, anchored to its top edge, so a drag moves the dots with it
        // (the maintainer 2026-12-09: "Ios actually looks like a sheet is pulled but android doesnt"). The ground is
        // [containerColor], opaque; the pattern is the page's themePattern, which reads this frame (ThemeDecor.kt).
        val patternFrame = remember { SheetPatternFrame(top = SHEET_CONTENT_TOP) }
        // the bottom edge sits 8pt above the screen's bottom, over the home-indicator area (measured: 0.99 of the screen on the
        // tag; subtracting the gesture-nav inset here left every Android sheet ~23pt short)
        // iOS 26's frame (the where sheet's reference, iOS, the planning notes): at its resting detent
        // the sheet floats 8pt in from each side with corners concentric with the screen's (~53pt on the iPhone); dragged to the
        // large detent it widens to the screen's edges, the corners still the screen's. Here the side inset follows the rise
        // (sheetLift) and the corner is the display's own radius less the inset (the window reports it), else 52dp (44 at rest,
        // the value measured on the tag before the display's radius was read).
        val rise = sheetLift(motion.at, liftTops)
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
                // Android's native circular corner, not ContinuousCornerShape: HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; a continuous Path cost ~4-5 ms of COMMAND_ISSUE a frame in scrolling sheets and lists (the planning notes). The maintainer 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown" (docs/ANDROID_NATIVE.md). The ground is drawn in the shape too, so its edge is anti-aliased; the clip trims the content
                // and the theme pattern under it
                .clip(RoundedCornerShape(corner))
                .background(containerColor, RoundedCornerShape(corner))
                .sheetGrip(grip, ::onFingersUp)
                .draggable(drag, Orientation.Vertical, enabled = visible, onDragStarted = { grip.header = true }, onDragStopped = { v -> grip.header = false; settle(v) })
                .nestedScroll(nested)
                .consumeWindowInsets(WindowInsets.statusBars).consumeWindowInsets(WindowInsets.navigationBars),
        ) {
            Box(Modifier.fillMaxSize()) {
                // read RAW here, before the consumption below reaches the content: that is the height a page must end above
                val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
                CompositionLocalProvider(LocalSheetBottomInset provides navBottom, LocalSheetPatternFrame provides patternFrame, LocalSheetCorner provides readCorner, LocalSheetLeaving provides leaving) {
                    // ONE inset, grabber or not: on iOS 26 a sheet's bar title sits ~27pt under its top edge either way. 18/6
                    // put the chats title 2dp low and every settings page's 10dp high (parity capture, 2026-10-05).
                    // #211: the content ends where the keyboard begins. A page's own imePadding came up short here: the sheet consumes the
                    // navigation bar's inset, which the keyboard's includes, so a focused field was scrolled to an edge under the keys.
                    // Measured in layout from the keyboard and this frame (the sheet ends `margin` above its box's bottom, less as it rises).
                    val bottomGap = margin * (1f - rise)
                    Box(Modifier.fillMaxSize().layout { m, c ->
                        val pad = if (!focusInside) 0 else (ime.getBottom(this) - belowFrame.intValue - bottomGap).roundToInt().coerceIn(0, c.maxHeight)
                        val placeable = m.measure(c.copy(minHeight = (c.minHeight - pad).coerceAtLeast(0), maxHeight = c.maxHeight - pad))
                        layout(c.maxWidth, c.maxHeight) { placeable.place(0, 0) }
                    }.onFocusChanged { focusInside = it.hasFocus }.consumeWindowInsets(WindowInsets.ime).padding(top = SHEET_CONTENT_TOP)) { content() }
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

/** The display's corner radius (the top-left rounded corner the window reports), else 52dp. */
@Composable
private fun screenCorner(): Dp {
    val view = androidx.compose.ui.platform.LocalView.current
    val density = LocalDensity.current
    // read each time, not remembered: the window's insets are null until the view is attached
    val px = view.rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius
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
 * Where the display reports no radius (52 − 8 = 44 at rest) it is 22. SheetButtonInsetTest holds the centres.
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

/**
 * Whether the sheet this content is in is on its way out by the user's own release or scrim tap; its host's route moves only when the
 * slide ends. Told in the same call as the release, never a frame later: a check can answer in between.
 */
internal class SheetLeaving {
    var now = false; private set
    private val listeners = LinkedHashSet<(Boolean) -> Unit>()
    fun set(leaving: Boolean) { if (now != leaving) { now = leaving; listeners.toList().forEach { it(leaving) } } }
    /** [listener] hears every change until the returned call. */
    fun listen(listener: (Boolean) -> Unit): () -> Unit { listeners += listener; return { listeners -= listener } }
}

/** The enclosing sheet's [SheetLeaving]; null outside a sheet. */
internal val LocalSheetLeaving = androidx.compose.runtime.staticCompositionLocalOf<SheetLeaving?> { null }

/** The sheet's settle spring: Compose's own medium-low stiffness, critically damped (no bounce). */
/** Motion.spatial's stiffness: the fling cap above is worked out from it. */
private const val SHEET_STIFFNESS = Spring.StiffnessMediumLow

/** Where a full-height page found its sheet, as a fraction of the screen; null when no page raised it. */
private class RaisedFrom { var at: Float? = null; /** The detents before this page's. */ var tops: List<Float> = emptyList(); /** Shown as of the last composition. */ var wasUp = false }

/** A closed sheet's top edge, as a share of the screen's height: its bottom. */
private const val CLOSED = 1f

/** The same resting height: shares under a third of a pixel apart on a 3000 px screen. */
private fun near(a: Float, b: Float) = abs(a - b) < 1e-4f

/**
 * The sheet's position and the settle in flight, if any. The position is its top edge as a SHARE of the screen's height, as the detents
 * are: a screen that turns, or a window that is resized, keeps a sheet at rest at its height. In pixels it stayed where it had been.
 */
private class SheetMotion(start: Float) {
    var at by mutableFloatStateOf(start)
    /** Where it rests, or is on its way to. */
    var target = start
    var job: Job? = null
}

/** The user's fingers on a sheet: what tells their drag from every other scroll inside it. */
private class SheetGrip {
    /** A finger is down on the sheet. */
    var down = false
    /** ...and has moved past a touch's wobble (a finger resting on a field while the keyboard comes up drags nothing). */
    var moved = false
    /** The finger drags the sheet itself, by its header: no scroll inside it is the finger's. */
    var header = false
    val scrolls get() = down && moved && !header
}

/** Keeps [grip], and says when the last finger is up. Watches only (the initial pass): it takes nothing from the content. */
private fun Modifier.sheetGrip(grip: SheetGrip, onUp: () -> Unit): Modifier = pointerInput(grip) {
    awaitPointerEventScope {
        var gone = Offset.Zero
        try {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val down = e.changes.any { it.pressed }
                // a new touch starts clean: a header drag whose end was never told (its content gone mid-drag) must not leave every later
                // scroll inside the sheet read as "not the finger's"
                if (down && !grip.down) { gone = Offset.Zero; grip.moved = false; grip.header = false }
                e.changes.firstOrNull()?.let { gone += it.positionChangeIgnoreConsumed() }
                // half the slop: a scroll starts at the whole of it, and its first delta comes in this same event
                if (down && gone.getDistance() > viewConfiguration.touchSlop / 2) grip.moved = true
                val lifted = grip.down && !down
                grip.down = down
                if (lifted) onUp()
            }
        } finally { grip.down = false }
    }
}

