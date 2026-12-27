// design: #35 V2, the unfolded surfaces (the design lead's pick of three variants, 2026-12-19; design/35-variants/) —
// ANDROID LEADS; iOS port pending (1.2.2).
//
// Why (a study of Apple's own apps at regular width): the unfolded app still behaved like a phone. Its composer field was
// ~42 % of a fixed 720 dp column (Apple: ~85 % of its column, "+" a separate circle outside the field, send inside it); the
// chat column only moved when the sidebar hid (Apple: the column follows the space); secondary info opens as a trailing
// INSPECTOR column (~390 dp) — the conversation narrows in place, nothing is dimmed, a circled X closes it, it survives the
// "+" menu, the keyboard and rotation; settings are two columns; the attach card hangs above "+" with no dim. Motion: the
// inspector slides in from the trailing edge, the main move ~170 ms of ~400 ms, decelerating, no overshoot (UnfoldedMotion).
//
// What goes where (DuoLayout.presentation): "who can read this?" (trust, from the title) and the where sheet (from the
// composer chip) share the inspector, which swaps its content; browse models is the popover off the chip
// (DuoScaffold.WherePopover); settings take the window as two columns. Compact width keeps today's sheets: nothing here is drawn below expanded width, and a fold turns the
// inspector back into today's trust sheet with the same content (DuoV2StateTest).
package ai.teemoon.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Layout
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * A screenshot test's measuring seam: called with a part's name ("composer.field", "chat.column", "inspector") and its
 * width in px. Only the stills supply it; [screenshotSeam] makes it inert in a release build.
 */
internal val LocalUnfoldedProbe = staticCompositionLocalOf<((String, Int) -> Unit)?> { null }

internal fun Modifier.unfoldedProbe(name: String, probe: ((String, Int) -> Unit)?): Modifier =
    screenshotSeam(probe)?.let { p -> this.onSizeChanged { p(name, it.width) } } ?: this

internal object UnfoldedLayout {
    /** The trailing inspector column (Apple's at regular width, ~390). */
    val INSPECTOR: Dp = 390.dp
    /** Settings as two columns: the category list is the wide sidebar's width; the page takes the rest. */
    val SETTINGS_LIST: Dp = DuoLayout.LIST_WIDE
    /** The attach card above "+": its width, and the gap between its foot and the composer bar's top. */
    val ATTACH_WIDTH: Dp = 360.dp
    val ATTACH_GAP: Dp = 8.dp
    /** A downward swipe this far closes the attach card. */
    val ATTACH_SWIPE: Dp = 48.dp
}

/**
 * How far the chat's edges still are from where they will rest while the list or the inspector slides, in pixels: written by [DuoChatFrame] as it
 * places the chat, read in layout by what moves with them ([slides]: the bar and the composer). The transcript does not: it is laid out for where
 * the chat will rest from the first frame, so its lines break once, under the sliding list, and never step by step (the maintainer, 2026-12-27).
 */
internal class ChatSlide {
    var left by mutableIntStateOf(0)
    var right by mutableIntStateOf(0)
    /** What the column's own gutter still differs by, each side: the composer's. */
    var gutter by mutableIntStateOf(0)
}
/** Null on a phone, and where nothing slides. */
internal val LocalChatSlide = staticCompositionLocalOf<ChatSlide?> { null }

/** At its own place in the chat, but for the slide: from the list's edge to the inspector's as they are now. [column]: on the chat's column. */
internal fun Modifier.slides(slide: ChatSlide?, column: Boolean = false): Modifier = if (slide == null) this else layout { m, c ->
    val g = if (column) slide.gutter else 0
    val left = slide.left + g; val width = (c.maxWidth - left + slide.right - g).coerceAtLeast(0)
    val p = m.measure(c.copy(minWidth = minOf(c.minWidth, width), maxWidth = width))
    layout(c.maxWidth, p.height) { p.place(left, 0) }
}

/**
 * Where the chat's edges are at expanded width: from the list's as it slides to the inspector's. States, so a list or an inspector that
 * moves on its own brings them along. Not the pane the split gives it: the split takes the list's room at once when it comes back
 * and slides the list in after, so the text jumped, and it starts a slide from the size of the window before a resize (2026-12-27).
 */
internal class ChatPlace {
    val column = ColumnSlide()
    /** The chat's pane, and what the inspector leaves of it. */
    var pane by mutableIntStateOf(0)
    var width by mutableIntStateOf(0)
    /** The list as laid out; null while it is away. [listLeft]: read by the frame, so each step of its slide places the chat again. */
    var list: LayoutCoordinates? by mutableStateOf(null)
    var listLeft by mutableFloatStateOf(0f)
    /** The list was away when the chat was last placed: its way in starts at the window's edge, also in the frame before it is composed. */
    var listAway = false
}

/** The chat's place inside the split: empty, as large as the pane leaves it. */
@Composable
internal fun ChatPlaceholder(place: ChatPlace) {
    Spacer(Modifier.fillMaxSize().layout { m, c -> place.width = c.maxWidth; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) } })
}

/**
 * The chat with the split at expanded width, or alone (the phone layout) below it.
 *
 * THE CHAT NEVER MOVES IN THE TREE: it is composed here, once, for both layouts, and the split only leaves a place for it that this
 * lays it over. It was one movable piece handed between the split's pane and the phone layout: its state went along (the draft was
 * lost on every fold before that), but the panes are compositions of their own, and on the way back out of one Compose cancelled
 * an effect running in the chat and never started it again: after a turn to landscape and back the transcript no longer held its
 * end (TurnKeepsTheComposerTest, 2026-12-22).
 *
 * [forceFold]: the inspector's presentation fold (DuoLayout.inspectorFoldsSidebar), on top of [fold]; "show chats" while it holds
 * calls [onForcedShow] (the root closes the inspector) instead.
 */
@Composable
internal fun DuoChatFrame(expanded: Boolean, fold: SidebarFold, split: DuoLayout.Split, forceFold: Boolean, inspector: (@Composable () -> Unit)?, inspectorTitle: String = "who can read this?",
                          list: @Composable () -> Unit, chat: @Composable () -> Unit, onNew: (() -> Unit)? = null, onForcedShow: (() -> Unit)? = null) {
    val place = remember { ChatPlace() }
    val slide = remember { ChatSlide() }
    val toggle = rememberSidebarToggle(fold, forceFold, onNew, onForcedShow)
    Layout(modifier = Modifier.fillMaxSize().background(TeemoonColors.background), content = {
        Box {
            if (expanded) DuoPanes(fold, split, list = {
                Box(Modifier.fillMaxSize().onGloballyPositioned { place.list = it; place.listLeft = it.positionInRoot().x }) { list() }
                DisposableEffect(place) { onDispose { place.list = null } }
            }, chat = {
                Box(Modifier.layout { m, c -> place.pane = c.maxWidth; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) } }) {
                    ChatWithInspector(inspector, inspectorTitle) { ChatPlaceholder(place) }
                }
            }, onNew = onNew, forceFold = forceFold, onForcedShow = onForcedShow, ground = false)
        }
        // composed as it is measured, so the first frame at a new width has that width's gutter
        BoxWithConstraints {
            CompositionLocalProvider(LocalSidebarToggle provides toggle.takeIf { expanded }, LocalChatSlide provides slide.takeIf { expanded },
                LocalReadingGutter provides if (expanded) DuoLayout.readingGutter(maxWidth) else LocalReadingGutter.current) { chat() }
        }
    }) { (panes, chatBox), c ->
        val p = panes.measure(c.copy(minWidth = 0, minHeight = 0))
        layout(c.maxWidth, c.maxHeight) {
            p.place(0, 0, zIndex = 1f)   // over the chat, which is as wide as its place: an inspector sliding in is never under it
            place.listLeft   // read: a list that moves on its own places the chat again
            val edge = place.list?.takeIf { it.isAttached }?.let { l -> coordinates?.localPositionOf(l, androidx.compose.ui.geometry.Offset(l.size.width.toFloat(), 0f))?.x }
            place.listAway = expanded && edge == null && (toggle.folded || place.listAway)
            // how much of the list shows, 0 to 1; a hinge's gap opens with it
            val shown = if (!expanded || place.listAway) 0f else edge?.let { (it / split.list.toPx()).coerceIn(0f, 1f) } ?: 1f
            val x = (shown * (split.list + split.spacer).toPx()).roundToInt()
            // the chat is where it will rest from the first frame; its bar and its composer are told how far the edges still are
            val restLeft = if (!expanded || toggle.folded) 0 else (split.list + split.spacer).roundToPx()
            val restRight = c.maxWidth - if (expanded && inspector != null) UnfoldedLayout.INSPECTOR.roundToPx() else 0
            val right = c.maxWidth - if (expanded) place.pane - place.width else 0
            val rest = (restRight - restLeft).coerceAtLeast(0)
            if (expanded) {
                val now = (right - x).toDp(); val to = rest.toDp()
                slide.left = x - restLeft; slide.right = right - restRight
                slide.gutter = (DuoLayout.readingGutter(now, place.column.column(now, to)) - DuoLayout.readingGutter(to)).roundToPx()
            }
            // measured only now: the scaffold measures its panes as it PLACES them, and a chat measured before that was 0 wide for a
            // pass, its title's pill then growing from nothing on every turn
            chatBox.measure(Constraints.fixed(rest, c.maxHeight)).place(restLeft, 0)
        }
    }
}

/**
 * The chat pane with an optional trailing inspector: the conversation narrows in place (no scrim, nothing dimmed) and the
 * inspector slides in from the trailing edge. [inspector] null: the chat alone. The chat reads its reading gutter from the
 * width it actually has: the transcript keeps a readable measure while the column and the composer use the width.
 */
@Composable
internal fun ChatWithInspector(inspector: (@Composable () -> Unit)?, title: String = "who can read this?", chat: @Composable () -> Unit) {
    val probe = LocalUnfoldedProbe.current
    val open = inspector != null
    // the content stays while it slides out
    var shown by remember { mutableStateOf(inspector) }
    if (inspector != null) shown = inspector
    val width by animateDpAsState(if (open) UnfoldedLayout.INSPECTOR else 0.dp, UnfoldedMotion.inspector(), label = "inspector")
    Row(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().unfoldedProbe("chat.column", probe)) {
            CompositionLocalProvider(LocalReadingGutter provides DuoLayout.readingGutter(maxWidth)) { chat() }
        }
        Box(Modifier.width(width).fillMaxHeight()) {
            androidx.compose.animation.AnimatedVisibility(open, enter = slideInHorizontally(UnfoldedMotion.inspector()) { it },
                exit = slideOutHorizontally(UnfoldedMotion.inspector()) { it }) {
                InspectorColumn(title) { shown?.invoke() }
            }
        }
    }
}

/**
 * The inspector: [UnfoldedLayout.INSPECTOR] wide, on the same pane tone as the chats list across the chat (the maintainer 2026-12-27: both panes
 * read apart from the chat in every theme; the sheet's own ground was the chat's in light), so every page in it, its header and its pushed
 * pages draw on that tone. The hairline on its leading edge only while the two are under a visible step apart, as the list's. Its content
 * is the page the phone sheet shows, with that page's own circled X as the close (no new copy).
 */
@Composable
internal fun InspectorColumn(title: String, content: @Composable () -> Unit) {
    val chat = TeemoonColors.palette
    val pane = chat.inspector()
    Box(Modifier.width(UnfoldedLayout.INSPECTOR).fillMaxHeight().unfoldedProbe("inspector", LocalUnfoldedProbe.current)
        .semantics { paneTitle = title }.testTag("unfolded.inspector")) {
        CompositionLocalProvider(LocalTeemoonPalette provides pane, LocalPanelHeader provides true) {
            Surface(Modifier.fillMaxSize(), color = TeemoonColors.groupedBackground) { content() }
        }
        if (PaneTone.hairline(chat.groupedBackground, pane.groupedBackground))
            Box(Modifier.align(Alignment.CenterStart).width(0.5.dp).fillMaxHeight().background(TeemoonColors.separator))
    }
}

/** True inside the inspector: every page's [NavBar] is the band's third part ([PanelHeader]). A sheet on a phone never sees it. */
internal val LocalPanelHeader = compositionLocalOf { false }

/**
 * A panel page's header, in one row with the list's and the chat's (the maintainer 2026-12-27: it sat 5 dp high, its title centred):
 * [DuoLayout.BAR] tall, everything on its centre line, the title beside its button in the list title's style and gap.
 */
@Composable
internal fun PanelHeader(title: String, subtitle: String?, subtitleColor: Color, spokenTitle: String?, leading: @Composable () -> Unit, trailing: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(DuoLayout.BAR).testTag("panel.header").padding(horizontal = PanelHeaderLayout.SIDE), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatFilterLayout.BUTTON_GAP)) {
        leading()
        Column(Modifier.weight(1f).padding(start = PanelHeaderLayout.TITLE_GAP)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = TeemoonColors.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("panel.title").then(if (spokenTitle != null) Modifier.semantics { contentDescription = spokenTitle } else Modifier))
            if (!subtitle.isNullOrEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

/** The band's measures the list's header and the panel's share. */
internal object PanelHeaderLayout {
    val SIDE: Dp = 8.dp
    /** From a button to the title, over the row's gap. */
    val TITLE_GAP: Dp = 4.dp
    /** What a pushed form's title has between its back button and "save" [save] wide. */
    fun titleRoom(save: Dp): Dp = UnfoldedLayout.INSPECTOR - SIDE * 2 - 44.dp - ChatFilterLayout.BUTTON_GAP * 2 - TITLE_GAP - save
}

/** True for the page the settings list opens directly: its "‹" is dropped (the list beside it is the way back). */
internal val LocalSettingsColumnRoot = compositionLocalOf { false }

/**
 * Settings taking the window as two columns: the category list (the settings root, its circled X back to the chat, the
 * open page's row highlighted) on its own pane tone, then the page. No scrim; the chat is covered, not dimmed.
 * #35 sidebar tone (2026-12-20): the list is the page's palette one tone step off ([pane]: darker in light, lighter in
 * dark), as Apple's Settings and Material's list-detail; the hairline between them only while the two are under a visible
 * step apart ([PaneTone.hairline]), which the rule never leaves them.
 */
@Composable
internal fun TwoColumnSettings(list: @Composable () -> Unit, page: @Composable () -> Unit) {
    val elevated = TeemoonColors.palette.elevated()
    val pane = elevated.pane()
    CompositionLocalProvider(LocalTeemoonPalette provides elevated) {
        Row(Modifier.fillMaxSize().semantics { paneTitle = "settings" }.testTag("unfolded.settings")) {
            Box(Modifier.width(UnfoldedLayout.SETTINGS_LIST).fillMaxHeight()) {
                CompositionLocalProvider(LocalTeemoonPalette provides pane) {
                    Surface(Modifier.fillMaxSize(), color = TeemoonColors.groupedBackground) { list() }
                }
                if (PaneTone.hairline(elevated.groupedBackground, pane.groupedBackground))
                    Box(Modifier.align(Alignment.CenterEnd).width(0.5.dp).fillMaxHeight().background(TeemoonColors.separator))
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Surface(Modifier.fillMaxSize(), color = TeemoonColors.groupedBackground) { page() }
            }
        }
    }
}

/** The composer's top and "+"'s left, in root pixels: the attach card hangs above them. Written by ChatScreen, read by the root. */
internal val LocalPlusAnchor = staticCompositionLocalOf<WhereChipAnchor?> { null }

/**
 * The attach card at expanded width, in place of the attach sheet: hung above "+" (its leading edge on the "+"'s, its foot
 * [UnfoldedLayout.ATTACH_GAP] above the composer bar), no scrim. A tap outside closes it and still lands where it fell
 * (as the where popover); a downward swipe on it closes it. Drawn in the root's own window, as every sheet here.
 */
@Composable
internal fun AttachCard(visible: Boolean, anchor: Rect?, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    if (!visible) return
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val latestDismiss = rememberUpdatedState(onDismiss)
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) {
        // observe, never consume: the tap that closes the card still reaches what it fell on
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press && e.changes.none { c -> bounds?.contains(c.position) == true }) latestDismiss.value()
            }
        }
    }) {
        val d = LocalDensity.current
        val margin = 8.dp
        val w = UnfoldedLayout.ATTACH_WIDTH.coerceAtMost(maxWidth - margin * 2)
        // the card's foot is the gap above the composer
        val plusLeft = with(d) { anchor?.left?.toDp() } ?: 16.dp
        val barTop = with(d) { anchor?.top?.toDp() } ?: (maxHeight - 104.dp)
        val x = plusLeft.coerceIn(margin, (maxWidth - w - margin).coerceAtLeast(margin))
        val foot = barTop - UnfoldedLayout.ATTACH_GAP
        var drag by remember { mutableFloatStateOf(0f) }
        val shape = RoundedCornerShape(22.dp)
        val elevated = TeemoonColors.palette.elevated()
        CompositionLocalProvider(LocalTeemoonPalette provides elevated) {
            Surface(Modifier.offset { IntOffset(x.roundToPx(), (foot.toPx() + drag).roundToInt()) }
                .layoutAboveFoot()
                .width(w).onGloballyPositioned { bounds = it.boundsInParent() }
                .pointerInput(Unit) {
                    val swipe = UnfoldedLayout.ATTACH_SWIPE.toPx()
                    detectVerticalDragGestures(onDragEnd = { if (drag > swipe) latestDismiss.value() else drag = 0f }, onDragCancel = { drag = 0f }) { c, dy ->
                        c.consume(); drag = (drag + dy).coerceAtLeast(0f)
                    }
                }
                .shadow(24.dp, shape).semantics { paneTitle = ai.teemoon.app.imaging.ImageCopy.ATTACH }.testTag("unfolded.attach"),
                shape = shape, color = TeemoonColors.groupedBackground) {
                Box(Modifier.padding(bottom = 16.dp)) { content() }
            }
        }
    }
}

/** Places the card with its FOOT at the offset's y (it is as tall as its content, which the root does not know). */
private fun Modifier.layoutAboveFoot(): Modifier = this.layout { measurable, constraints ->
    val p = measurable.measure(constraints.copy(minHeight = 0))
    layout(p.width, p.height) { p.place(0, -p.height) }
}
