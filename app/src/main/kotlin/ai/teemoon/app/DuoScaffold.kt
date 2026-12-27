// design: #35 A2, "the sidebar idiom" (docs/design/35-unfolded-videos/A2/README.md on design/35-unfolded-variants (iOS v1.3.0);
// The maintainer "Accept a2", 2026-12-15) — ANDROID LEADS; iOS builds the same spec as a NavigationSplitView (ports.json).
//
// The expanded-width composables: the split (ListDetailPaneScaffold, our fold driving a single-pane directive), the
// sidebar toggle and compose glyphs and the where popover (V2's surfaces are DuoSurfaces.kt). The pure half is DuoLayout.kt.
//
// THE POPOVER (AND #35 V2's INSPECTOR, COLUMNS AND ATTACH CARD, DuoSurfaces.kt) ARE DRAWN IN THE ROOT'S OWN WINDOW, as every sheet here is (IosSheet): a `Popup` or `Dialog`
// window would be the one surface the root's predictive back, its accessibility rule (the chat under a dialog is scenery)
// and the Paparazzi goldens cannot reach. The popover dims nothing and swallows nothing: a tap outside it closes it and
// still lands where it fell (the list stays usable; A2 README 7).
@file:OptIn(ExperimentalMaterial3AdaptiveApi::class)

package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlin.math.roundToInt

/**
 * The sidebar toggle at expanded width, in place of the ≡ (the list is on screen; A2 README 1). Where it sits (pm call 6,
 * 2026-12-18): at the top band's LEADING EDGE — the sidebar's header while the list shows; folded, the chat bar's leading
 * group, with compose ([onNew]) beside it, since the sidebar's compose went with the list. Settings is the chat bar's
 * trailing item in both states, on the band's line; nothing floats on its own.
 */
@Stable
class SidebarToggle internal constructor(val folded: Boolean, val onToggle: () -> Unit, val onNew: (() -> Unit)? = null) {
    val glyph: ImageVector get() = if (folded) SidebarGlyphs.leftPanelOpen else SidebarGlyphs.leftPanelClose
    val label: String get() = if (folded) SidebarGlyphs.SHOW else SidebarGlyphs.HIDE
}

/** Where the where chip is, in root pixels: the popover rises from it. Written by ChatScreen, read by the root. */
@Stable
class WhereChipAnchor internal constructor() { var bounds by mutableStateOf<Rect?>(null) }

/** Set by [DuoPanes] for the chat pane; null (a phone) keeps the chat's ≡. */
internal val LocalSidebarToggle = compositionLocalOf<SidebarToggle?> { null }
/** The chat pane's gutter that centres its transcript and composer in [DuoLayout.columnWidth], outside its 24 dp edges; 0 on a phone. */
internal val LocalReadingGutter = compositionLocalOf { 0.dp }
/** The where chip's anchor at expanded width; null on a phone (nothing measures it). */
internal val LocalWhereAnchor = staticCompositionLocalOf<WhereChipAnchor?> { null }

/**
 * The chrome's hairline glyphs for the split, 1.5 dp round strokes to sit with LightGlyphs. Material Symbols'
 * left_panel_close / left_panel_open are in the extended set, not core (A2 README, Android), so they are drawn here at the
 * chrome's weight; the compose glyph is iOS's square.and.pencil at the same weight (the header compose button is an
 * iOS-shaped choice the maintainer accepted; docs/ANDROID_NATIVE.md).
 */
internal object SidebarGlyphs {
    const val HIDE = "hide chats"
    const val SHOW = "show chats"
    const val NEW_CHAT = "new chat"

    private fun hairline(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = block)
        }.build()

    /** The panel outline with its left column; the chevron says which way the column goes. */
    private fun androidx.compose.ui.graphics.vector.PathBuilder.panel() {
        moveTo(5.5f, 4.5f); lineTo(18.5f, 4.5f); arcToRelative(2.5f, 2.5f, 0f, false, true, 2.5f, 2.5f); lineTo(21f, 17f)
        arcToRelative(2.5f, 2.5f, 0f, false, true, -2.5f, 2.5f); lineTo(5.5f, 19.5f); arcToRelative(2.5f, 2.5f, 0f, false, true, -2.5f, -2.5f)
        lineTo(3f, 7f); arcToRelative(2.5f, 2.5f, 0f, false, true, 2.5f, -2.5f); close()
        moveTo(9f, 4.5f); lineTo(9f, 19.5f)
    }

    val leftPanelClose: ImageVector by lazy { hairline("left_panel_close") { panel(); moveTo(16.5f, 9f); lineTo(13.5f, 12f); lineTo(16.5f, 15f) } }
    val leftPanelOpen: ImageVector by lazy { hairline("left_panel_open") { panel(); moveTo(13.5f, 9f); lineTo(16.5f, 12f); lineTo(13.5f, 15f) } }
    val compose: ImageVector by lazy {
        hairline("square.and.pencil") {
            moveTo(12f, 4.5f); lineTo(6.5f, 4.5f); arcToRelative(2.5f, 2.5f, 0f, false, false, -2.5f, 2.5f); lineTo(4f, 17.5f)
            arcToRelative(2.5f, 2.5f, 0f, false, false, 2.5f, 2.5f); lineTo(17f, 20f); arcToRelative(2.5f, 2.5f, 0f, false, false, 2.5f, -2.5f); lineTo(19.5f, 12f)
            moveTo(18.2f, 3.3f); lineTo(20.7f, 5.8f); lineTo(12.5f, 14f); lineTo(9.5f, 14.5f); lineTo(10f, 11.5f); close()
        }
    }
}

/** The sidebar's toggle and compose ([DuoPanes]' onNew, onForcedShow), for the list's header and the chat's bar alike. */
@Composable
internal fun rememberSidebarToggle(fold: SidebarFold, forceFold: Boolean, onNew: (() -> Unit)?, onForcedShow: (() -> Unit)?): SidebarToggle {
    val folded = fold.folded || forceFold
    val latestNew = androidx.compose.runtime.rememberUpdatedState(onNew)
    val latestForcedShow = androidx.compose.runtime.rememberUpdatedState(onForcedShow)
    return remember(folded, fold, onNew != null, forceFold) {
        SidebarToggle(folded, { if (forceFold && !fold.folded) latestForcedShow.value?.invoke() else fold.toggle() }, onNew?.let { { latestNew.value?.invoke() } })
    }
}

/**
 * The split at expanded width: ListDetailPaneScaffold with the list as the list pane and the chat as the detail pane.
 * The scaffold has no hide-the-list control, so [fold] drives the directive: folded is one horizontal partition and the
 * list's value Hidden, shown is two. The list is [split]'s width (320 dp, or up to a vertical hinge, which the scaffold's
 * spacer then spans). The chat pane gets its toggle and its reading gutter through [LocalSidebarToggle] / [LocalReadingGutter].
 */
@Composable
internal fun DuoPanes(fold: SidebarFold, split: DuoLayout.Split, list: @Composable () -> Unit, chat: @Composable () -> Unit, modifier: Modifier = Modifier,
                      /** Compose: the sidebar header's, and the chat bar's while the list is folded (pm call 6). */
                      onNew: (() -> Unit)? = null,
                      /** #35 V2: the inspector's presentation fold (DuoLayout.inspectorFoldsSidebar), over [fold]; never saved. */
                      forceFold: Boolean = false,
                      /** "show chats" while [forceFold] holds: the root closes the inspector, and the list comes back. */
                      onForcedShow: (() -> Unit)? = null,
                      /** False where the chat lies under the panes, in the place they leave for it ([DuoChatFrame]). */
                      ground: Boolean = true) {
    val folded = fold.folded || forceFold
    val directive = remember(folded, split) {
        PaneScaffoldDirective(maxHorizontalPartitions = if (folded) 1 else 2, horizontalPartitionSpacerSize = split.spacer,
            maxVerticalPartitions = 1, verticalPartitionSpacerSize = 0.dp, defaultPanePreferredWidth = split.list, excludedBounds = emptyList())
    }
    val value = remember(folded) {
        // primary: the detail (the chat), always shown; secondary: the list; tertiary: no extra pane
        ThreePaneScaffoldValue(primary = PaneAdaptedValue.Expanded, secondary = if (folded) PaneAdaptedValue.Hidden else PaneAdaptedValue.Expanded, tertiary = PaneAdaptedValue.Hidden)
    }
    val toggle = rememberSidebarToggle(fold, forceFold, onNew, onForcedShow)
    BoxWithConstraints(modifier.fillMaxSize().then(if (ground) Modifier.background(TeemoonColors.background) else Modifier)) {
        val window = maxWidth
        ListDetailPaneScaffold(directive = directive, value = value,
            listPane = {
                AnimatedPane(Modifier.preferredWidth(split.list).testTag("duo.list")) {
                    Box(Modifier.fillMaxSize()) {
                        // the sidebar reads the toggle too: shown, it is the header's leading item (pm call 6)
                        CompositionLocalProvider(LocalSidebarToggle provides toggle) { list() }
                        // the hairline between the panes, on the list's trailing edge: only while the sidebar's own tone is less
                        // than a visible step off the chat's (#35 sidebar tone, 2026-12-20: PaneTone never leaves it so; Apple drops it)
                        if (PaneTone.hairline(TeemoonColors.background, TeemoonColors.palette.pane().background))
                            Box(Modifier.align(Alignment.CenterEnd).width(0.5.dp).fillMaxHeight().background(TeemoonColors.separator))
                    }
                }
            },
            detailPane = {
                AnimatedPane(Modifier.testTag("duo.detail")) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        // the pane's width while the list slides: the column is centred in what the chat has
                        val pane = if (folded) window else min(maxWidth, window - split.list - split.spacer).coerceAtLeastZero()
                        CompositionLocalProvider(LocalSidebarToggle provides toggle, LocalReadingGutter provides DuoLayout.readingGutter(pane)) { chat() }
                    }
                }
            })
    }
}

private fun Dp.coerceAtLeastZero(): Dp = if (this < 0.dp) 0.dp else this

/**
 * The popover off the composer chip (#35 V2: browse models, a small picker; A2's where popover until 2026-12-19): rises from the chip (its leading edge 8 dp left of the chip's, its foot 8 dp above it), the design's
 * 400 × 460 dp or shorter when the chip sits higher, kept 8 dp inside the window. No scrim: a tap outside closes it and
 * reaches what it fell on. No X (the where sheet's close is dropped in the popover; A2 README, "fights the where sheet").
 */
@Composable
internal fun WherePopover(visible: Boolean, anchor: Rect?, onDismiss: () -> Unit,
                          /** #35 unfolded variants (debug only) reuse the popover for the model picker: its pane title and size. */
                          title: String = "where", width: Dp = DuoLayout.POPOVER_WIDTH, heightMax: Dp = DuoLayout.POPOVER_MAX_HEIGHT,
                          content: @Composable () -> Unit) {
    if (!visible) return
    // the popover's laid-out bounds in this layer's coordinates, for the outside-tap test
    var bounds by remember { mutableStateOf<Rect?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize()
        // observe, never consume: the tap that closes the popover still lands on the list or the chat under it
        .pointerInput(onDismiss) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (e.type == PointerEventType.Press) {
                        val inside = e.changes.any { c -> bounds?.contains(c.position) == true }
                        if (!inside) onDismiss()
                    }
                }
            }
        }) {
        val d = LocalDensity.current
        val margin = 8.dp
        val w = min(width, maxWidth - margin * 2)
        val chip = anchor ?: with(d) { Rect(0f, (maxHeight - 72.dp).toPx(), 0f, (maxHeight - 72.dp).toPx()) }
        val chipTop = with(d) { chip.top.toDp() }
        val h = min(heightMax, chipTop - margin * 2).let { if (it < 200.dp) min(heightMax, maxHeight - margin * 2) else it }
        val x = with(d) { (chip.left.toDp() - margin) }.coerceIn(margin, maxWidth - w - margin)
        val y = (chipTop - margin - h).coerceIn(margin, maxHeight - h - margin)
        val shape = RoundedCornerShape(16.dp)
        val elevated = TeemoonColors.palette.elevated()
        CompositionLocalProvider(LocalTeemoonPalette provides elevated) {
            Surface(Modifier.offset { with(d) { IntOffset(x.toPx().roundToInt(), y.toPx().roundToInt()) } }.size(w, h)
                .onGloballyPositioned { bounds = it.boundsInParent() }
                .shadow(24.dp, shape).semantics { paneTitle = title }.testTag("duo.popover"), shape = shape, color = TeemoonColors.groupedBackground) { content() }
        }
    }
}
