@file:OptIn(ExperimentalFoundationApi::class)

// design: teemoon-ios docs/DESIGN.md (iOS, not in its public tree) — REBUILD in Compose. The pieces every screen is built from:
//         the nav bar with its circular icon buttons, inset-grouped lists, capsule chips, the segmented picker,
//         the search pill and the composer pill. Copy is lowercase; the grid is 8pt; tint is the user's.
// ports: teemoon/Settings/Lift.swift (iOS v1.3.0; NameThenPlaceLayout.widths only = ComposerPanel.fitNameAndPlace; ANDROID LEADS:
//        64042a0f, the place whole or dropped with its dot, iOS ported)
package ai.teemoon.app

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.relocation.bringIntoViewRequester
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.setValue
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.remember
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.foundation.Canvas
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Dialog
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.isTraversalGroup

// MARK: chrome

/**
 * Whether the screen sits on the grouped ground. Chrome that is raised over the system background (the chat's
 * circle buttons) uses the secondary background; over the grouped ground that colour IS the ground in the light,
 * so the same chrome uses the card colour there (white / #1C1C1E), as iOS does with its bar pills on a sheet.
 */
val LocalOnGroupedGround = compositionLocalOf { false }


/**
 * Chrome icons and chrome text: ink in light AND dark (design-system draft, pm 2026-11-29, pick 1: the tint is for actions;
 * chrome is ink). Dark drew the tint here through 1.1.2.
 */
@Composable
fun chromeTint(): Color = TeemoonColors.label

/**
 * A settings row's leading icon: plain ink in light AND dark, never the tint (the maintainer, 2026-11-29: "row icons are plain
 * ink, with no tint"; iOS's appearance page mixed orange and black row icons, and Android drew them orange in dark only).
 */
@Composable
fun rowIconTint(): Color = TeemoonColors.label

@Composable
fun chromeBackground(): Color = if (LocalOnGroupedGround.current) TeemoonColors.groupedCard else TeemoonColors.secondaryBackground

/**
 * A floating control or card. Dark: exactly the old `clip(shape).background(darkFill)`. Light (Lift): the [LightStyle]
 * surface with its shadow (ambient = spot, the cool #1B2433) and its 0.5dp hairline edge.
 */
@Composable
fun Modifier.floatingSurface(shape: androidx.compose.ui.graphics.Shape, darkFill: Color, card: Boolean = false): Modifier {
    val s = LocalLightStyle.current ?: return this.clip(shape).background(darkFill)
    val e = if (card) s.cardElevation else s.controlElevation
    val shadowed = if (e > 0.dp) this.shadow(e, shape, clip = false, ambientColor = s.shadowColor, spotColor = s.shadowColor) else this
    return shadowed.clip(shape).background(if (card) s.cardSurface else s.surface).border(s.hairlineWidth, s.hairline, shape)
}

/** Light's mono key (teemoon.ai's metadata label): 11sp / 14sp, 0.12em tracking, system monospace. Lowercase, as every string. */
@Composable
fun lightMonoLabel(): TextStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
    fontSize = 11.sp, letterSpacing = 0.12.em, fontWeight = FontWeight.Normal, lineHeight = 14.sp)

/** A chip or choice in light: transparent with a hairline; selected, a faint fill and the stronger hairline. Null in dark. */
@Composable
fun Modifier.lightChip(selected: Boolean): Modifier? {
    val s = LocalLightStyle.current ?: return null
    val shape = CircleShape
    return this.clip(shape).background(if (selected) s.chipSelectedFill else Color.Transparent).border(s.hairlineWidth, if (selected) s.hairlineStrong else s.hairline, shape)
}

/**
 * Light (Lift): one row of a floating card whose rows are separate list items (the chats list): the card's 3dp shadow
 * and 0.5dp hairline drawn on this row's OUTER edges only — its sides, and its top or bottom when it is the card's
 * first or last row — so the rows read as one card, as the settings groups do ([floatingSurface]). Goes before the
 * row's clip. Null style: nothing (dark draws the rows as before).
 */
fun Modifier.liftCardSegment(style: LightStyle?, first: Boolean, last: Boolean): Modifier = if (style == null) this else drawWithContent {
    val w = size.width; val h = size.height; val r = style.cardRadius.toPx(); val out = 12.dp.toPx()
    drawIntoCanvas { canvas ->
        val c = canvas.nativeCanvas
        c.save()
        // the shadow only beyond the card's outer edges: never across the seam between two rows
        c.clipRect(-out, if (first) -out else 0f, w + out, if (last) h + out else h)
        // the row's share of the card, a circular round rect as the row's clip: Android's native circular corner, not ContinuousCornerShape: HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; a continuous Path cost ~4-5 ms of COMMAND_ISSUE a frame in scrolling sheets and lists (the planning notes). The maintainer 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown" (docs/ANDROID_NATIVE.md)
        val radii = floatArrayOf(if (first) r else 0f, if (first) r else 0f, if (first) r else 0f, if (first) r else 0f,
            if (last) r else 0f, if (last) r else 0f, if (last) r else 0f, if (last) r else 0f)
        val shape = android.graphics.Path().apply { addRoundRect(0f, 0f, w, h, radii, android.graphics.Path.Direction.CW) }
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = style.cardSurface.toArgb()
            setShadowLayer(style.cardElevation.toPx(), 0f, style.cardElevation.toPx() / 3f, style.shadowColor.copy(alpha = 0.16f).toArgb())
        }
        c.drawPath(shape, paint)
        c.restore()
    }
    drawContent()
    val edge = Path().apply {
        moveTo(0f, if (first) r else 0f); lineTo(0f, if (last) h - r else h)
        if (last) { arcTo(Rect(0f, h - 2 * r, 2 * r, h), 180f, -90f, false); lineTo(w - r, h); arcTo(Rect(w - 2 * r, h - 2 * r, w, h), 90f, -90f, false) }
        else moveTo(w, h)
        lineTo(w, if (first) r else 0f)
        if (first) { arcTo(Rect(w - 2 * r, 0f, w, 2 * r), 0f, -90f, false); lineTo(r, 0f); arcTo(Rect(0f, 0f, 2 * r, 2 * r), 270f, -90f, false) }
    }
    drawPath(edge, style.hairline, style = Stroke(style.hairlineWidth.toPx()))
}

/**
 * What draws ON a tint fill — the send's arrow, the "choose where" chip's label and glyphs, a filled capsule's label, a
 * toggle's thumb on its tinted track. One place, so TintFillContrastTest reads what the fills draw.
 */
object TintFill {
    /** The ink on [fill]: the palette's on-tint when the fill is the tint, else white (a fixed fill such as developer mode's green). */
    fun ink(p: TeemoonPalette, fill: Color = p.tintFill): Color = if (fill == p.tintFill) p.onTint else Color.White
}

/**
 * What a sheet's close and back controls draw ([CircleButton] / [BackButton] / [PillButton] in a sheet's [NavBar]), as
 * colours, so the non-text check (WCAG 1.4.11, 3:1) reads what the controls paint (iOS found them unchecked: pond dark at
 * AX3, 1.65:1 beside the close glyph; pm 2026-12-02). The glyph is the ink ([chromeTint]); the ground is the sheet's (dark:
 * the elevated ladder's sheet ground; light: the ground). The disc is [chromeBackground] on a grouped page in dark (the sheet
 * card, one rung up), [LightStyle.surface] in light (Lift's white, with its hairline and shadow). Both discs are near-ground by design (UIKit's toolbar platter, Lift's floating white;
 * measured 2026-12-02, every theme: 1.06-1.29:1 on the sheet's ground): the circle is not what identifies the control, so
 * the glyph must read 3:1 on the disc AND on the ground. A disc that stands off the ground further ([NEAR_GROUND] or more)
 * is a circle meant to be seen, and then it must reach 3:1 on the ground itself. Sizes are dp (a 44dp control, a 22dp
 * glyph) at every font scale. ThemeContrastTest holds the tokens; the smoke tour (RenderedContrast) holds the rendered pixels.
 */
object SheetControlSurface {
    const val FLOOR = 3.0
    /** Under this on the ground a disc is a surface tone, not a shape to see (the ladder's step is at most 1.29 in every theme). */
    const val NEAR_GROUND = 1.5

    /** What fails for [glyph] on [disc] (null: none drawn) on [ground], or null when the control reads. */
    fun problem(glyph: Color, disc: Color?, ground: Color): String? {
        val gg = contrastRatio(glyph, ground)
        if (disc == null) return if (gg < FLOOR) "glyph on the ground %.2f".format(gg) else null
        val gd = contrastRatio(glyph, disc); val dg = contrastRatio(disc, ground)
        return when {
            gd < FLOOR -> "glyph on its disc %.2f".format(gd)
            dg < NEAR_GROUND -> if (gg < FLOOR) "near-ground disc (%.2f), glyph on the ground %.2f".format(dg, gg) else null
            dg < FLOOR -> "disc on the ground %.2f: a circle to see, under 3".format(dg)
            else -> null
        }
    }
    fun glyph(theme: ThemeSpec, dark: Boolean): Color = theme.colors(dark).ink
    fun ground(theme: ThemeSpec, dark: Boolean): Color = theme.colors(dark).let { if (dark) it.sheetGround else it.ground }
    /** The disc under the glyph (a circle's and a pill's alike). */
    fun fill(theme: ThemeSpec, dark: Boolean): Color = if (dark) theme.colors(true).sheetCard else theme.lightStyle.surface
}

/** The 44pt circular icon button of the chat toolbar (list.bullet / gear / plus / xmark) on the secondary background. */
@Composable
fun CircleButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = chromeTint()) {
    // a tinted chrome icon is ink in both appearances (chromeTint); the chrome's glyphs are Lift's 1.5dp hairline set in both
    // (pm 2026-11-29, q13: one glyph per action; dark drew Material's filled icons until then)
    val shown = if (tint == TeemoonColors.tint) chromeTint() else tint
    Box(modifier.size(44.dp).floatingSurface(CircleShape, chromeBackground()).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        val lg = lightGlyphFor(icon)
        if (lg != null) LightGlyph(lg, shown, 22.dp, Modifier.semantics { this.contentDescription = contentDescription }) else Icon(icon, contentDescription, tint = shown, modifier = Modifier.size(22.dp))
    }
}

/** A text pill of the same weight as [CircleButton] — "close", "done", "back". */
@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    // chrome text ("cancel", "save") is ink, as the chrome glyphs are (chromeTint; pm 2026-11-29, pick 1); iOS's toolbar took the accent
    tint: Color = chromeTint(), enabled: Boolean = true) {
    LocalRenderRecorder.current?.row(
        kind = "pillButton", text = text,
        color = if (tint == TeemoonColors.label) "label" else "custom")
    // disabled: the plate recedes (light a flat fill, dark most of it gone), and the label at the app's one dim (40%). Grey on the raised plate read as enabled in light.
    val plate = if (enabled) Modifier.floatingSurface(CircleShape, chromeBackground()) else Modifier.clip(CircleShape).background(if (LocalLightStyle.current != null) TeemoonColors.fill else chromeBackground().copy(alpha = 0.4f))
    Box(modifier.height(44.dp).then(plate).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = if (enabled) tint else TeemoonColors.label.copy(alpha = 0.4f))
    }
}

/**
 * A trust caption as drawn: TrustVerdict.drawn's U+2011 hyphens, so "end-to-end" never breaks across lines ("not end-to-" /
 * "end encrypted" at the largest text in the title pill; pm 2026-12-05, iOS: the pill caption and the can's caption). Its semantics are the plain caption:
 * TalkBack reads the verdict's own words (iOS's VoiceOver keeps the plain text) and every test and journey finds it by them;
 * the layout it reports is the drawn text's. The caption is the trust snapshot's string, never composed here.
 */
@Composable
internal fun DrawnTrustCaption(caption: String, modifier: Modifier = Modifier, text: @Composable (drawn: String, onTextLayout: (androidx.compose.ui.text.TextLayoutResult) -> Unit) -> Unit) {
    val layout = remember { arrayOfNulls<androidx.compose.ui.text.TextLayoutResult>(1) }
    Box(modifier.clearAndSetSemantics {
        this.text = androidx.compose.ui.text.AnnotatedString(caption)
        getTextLayoutResult { out -> layout[0]?.let { out.add(it); true } ?: false }
    }) { text(ai.teemoon.confidential.TrustVerdict.drawn(caption)) { layout[0] = it } }
}

/**
 * The bar's frame: in a sheet ([sheetCorner] set), its sides and top [SheetButtons.inset] from the sheet's edges, so the 44 dp
 * buttons at its ends are concentric with the sheet's top corners; the page under a sheet starts [SHEET_CONTENT_TOP] down,
 * so the bar moves by the difference, down or up. Read in layout, so a drag that changes the corner re-lays the bar only.
 * Outside a sheet: 8 dp sides, as always. The row is 44 tall at least either way.
 */
private fun Modifier.navBarInset(sheetCorner: (() -> Dp)?): Modifier =
    if (sheetCorner == null) heightIn(min = 44.dp).padding(horizontal = 8.dp)
    else layout { measurable, constraints ->
        val inset = SheetButtons.inset(sheetCorner())
        val side = inset.roundToPx()
        val top = (inset - SHEET_CONTENT_TOP).roundToPx()
        val p = measurable.measure(constraints.offset(horizontal = -2 * side))
        layout(constraints.constrainWidth(p.width + 2 * side), constraints.constrainHeight((p.height + top).coerceAtLeast(0))) { p.place(side, top) }
    }.heightIn(min = 44.dp)

/**
 * The title block: headline title, an optional footnote under it (the trust caption, tappable),
 * a leading and a trailing control. 56pt tall; the title yields to the controls.
 */
@Composable
internal fun NavBar(
    title: String, subtitle: String? = null, subtitleColor: Color = TeemoonColors.secondaryLabel,
    leading: @Composable () -> Unit = {}, trailing: @Composable () -> Unit = {}, modifier: Modifier = Modifier, titleGlyph: ImageVector? = null,
    /** A glyph drawn before the title (the chat's locality glyph) and a chevron after it — the affordance for [onTitle], the block's ONE action. */
    titleLeading: (@Composable () -> Unit)? = null, titleChevron: Boolean = false, onTitle: (() -> Unit)? = null,
    /** The chat's title bar: the theme's word-art title, where the theme has one (ThemeTitle). */
    wordArtTitle: Boolean = false,
    /** A long-press on the title block opens the chat's rename menu (1.2.0, the maintainer's pick 2026-11-30); its tap stays [onTitle], the trust ladder. */
    onTitleLong: (() -> Unit)? = null,
    /** The chat's title and caption in one pill ([TitlePill]; the maintainer 2026-12-05): the glass or the solid ground by the edge mode. Null: no container (every other bar). */
    titlePill: EdgeMode? = null,
    /** The title in the text colour and the body face, not the theme's title (ThemeTitle.plain): the model card, as iOS. */
    plainTitle: Boolean = false,
    /** What TalkBack reads for the title when the words alone say too little; null: the title. */
    spokenTitle: String? = null,
) {
    if (LocalPanelHeader.current) { PanelHeader(title, subtitle, subtitleColor, spokenTitle, leading, trailing, modifier); return }
    val motion = Motion
    // An EMPTY caption is no caption: AttestationState.NONE's is "" ("no indicator shown": Fireworks, Kimi K3), and ChatScreen hands
    // the chip's label over as is. Drawn as an empty Text it held a caption line under the title, so the pill kept the two-line
    // height with the title in its top half (backlog #61, the maintainer 2026-12-13 on the Pixel, a7b5f04c1; TitlePillFitsItsLinesTest).
    // One line: the one-line pill (the 44 dp minimum, the buttons'), the title centred in it. (The `return@let` on the caption below.)
    // No container behind a title, in either appearance (the maintainer's call, pm 2026-11-29, design-system pick 7: he dislikes a chip
    // behind the chat title). Light drew the block as one floating capsule (Lift, 1.1.2) until then; the block is still ONE
    // control at least 44 dp tall.
    // The title is centred on the screen, not between the controls; the controls size to their content (a text pill is wider than a circle).
    // 44pt, the UIKit navigation bar (measured on the tag: the title sits 9pt under a sheet's top edge, not 36)
    // The title's side inset is the WIDER control's width plus a gap (at most 80pt), the same on both sides so the title
    // stays centred — not a fixed 80pt, which cut "import from near.ai" to "import from near…" beside a lone back circle (pm
    // 2026-11-01) where UIKit's bar, which also lays the title out between the measured items, fits it.
    // In a sheet the bar's round buttons nest in the sheet's corner (SheetButtons, backlog #63): its sides and its top at the
    // corner less 22; outside a sheet (the chat's bar) the 8 dp sides as ever.
    Layout(modifier = modifier.fillMaxWidth().navBarInset(LocalSheetCorner.current), content = {
        Box { leading() }
        Box { trailing() }
        // E2EETitleBlock: the title line AND the caption are ONE control (44pt minimum, the whole rectangle) with one
        // action. Two stacked targets a few points apart let the finger pick which sheet opened (2026-09-09).
        val pillShape = ContinuousCornerShape(TitlePill.CORNER_RADIUS)
        // the pill: the shape clips the tap and the ripple too (iOS contentShape), the padding is inside it
        // no testTag of its own: a second tag on this node, outside "chat.titleBlock", wins and hides the title block from every test
        // that finds it (the smoke tour, TitlesJourneyTest, RenameLargestTextTest all timed out on d5462142); the block's bounds ARE the pill
        val pillFill = titlePill?.let { TitlePill.fill(it) }
        Column(Modifier.heightIn(min = if (titlePill != null) TitlePill.MIN_HEIGHT else 44.dp)
            .then(if (pillFill != null) {
                val edge = TitlePill.edge(LocalLightStyle.current)
                (if (edge != null) Modifier.shadow(edge.elevation, pillShape, clip = false, ambientColor = edge.shadow, spotColor = edge.shadow) else Modifier)
                    .clip(pillShape).background(pillFill).then(if (edge != null) Modifier.border(edge.hairlineWidth, edge.hairline, pillShape) else Modifier)
            } else Modifier)
            .then(if (onTitle != null && onTitleLong != null) Modifier.combinedClickable(onClick = onTitle, onLongClick = onTitleLong).testTag("chat.titleBlock")
                else if (onTitle != null) Modifier.clickable(onClick = onTitle).testTag("chat.titleBlock") else Modifier)
            // The pill fits its lines, and a caption that comes or goes (a provider or model switch in the chat: Fireworks ↔ near.ai)
            // resizes it with the theme's spatial motion, never a jump (backlog #61; TitlePillFitsItsLinesTest). Inside the shape, shadow,
            // fill, hairline, tap and tag, so all of them are the animated pill; the lines stay centred in it while it moves. Instant under
            // Reduce Motion (spatial is a snap there).
            .then(if (pillFill != null) Modifier.animateContentSize(motion.spatial(IntSize.VisibilityThreshold), alignment = Alignment.Center) else Modifier)
            .then(if (pillFill != null) Modifier.padding(horizontal = TitlePill.SIDE_PADDING, vertical = TitlePill.VERTICAL_PADDING) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                titleLeading?.invoke()
                titleGlyph?.let { Icon(it, null, tint = TeemoonColors.label, modifier = Modifier.size(16.dp)) }
                // the theme's display font, title colour and sticker (ThemeTitle); the default draws this Text as it always did
                // in the pill the sticker's edge only reads as a halo (iOS: Claude iOS's title has none), so the pill draws the plain letters
                ThemeTitle(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false).then(if (spokenTitle != null) Modifier.semantics { contentDescription = spokenTitle } else Modifier), wordArt = wordArtTitle, sticker = titlePill == null, plain = plainTitle)
                if (titleChevron) LightGlyph(lightGlyphFor(Icons.Filled.KeyboardArrowDown)!!, TeemoonColors.secondaryLabel, 18.dp, Modifier.testTag("title.chevron"))
            }
            // a caption that changes ("checking …" → "end-to-end encrypted") fades through, the old one out first, rather
            // than cut (motion-pass item 4)
            subtitle?.let { caption ->
                if (caption.isEmpty()) return@let   // no caption line for an empty caption (backlog #61, above)
                // the trust caption is a trust moment: teemoon's motion whatever the theme (TrustMotion)
                val trustMotion = TrustMotion
                androidx.compose.animation.AnimatedContent(caption, label = "caption", transitionSpec = {
                    androidx.compose.animation.fadeIn(trustMotion.axisFadeIn()) togetherWith androidx.compose.animation.fadeOut(trustMotion.axisFadeOut())
                }) { text ->
                    // in the pill the caption wraps, centred, and the pill grows: its 16 dp sides cut NVIDIA's outage caption to
                    // "encrypted · hardware not co…" at 320 dp (pm 2026-12-05; TitlePillCaptionWrapsTest). A trust caption is drawn
                    // whole: the verdict's string, every word of it. Other bars keep one line. The lines are centred only once it
                    // wraps: a line that fits is sized to itself but centred in its wider paragraph (616 in 624 px at 360 dp), so
                    // Center drew it off-centre and the clip took its last letter's edge; one line is centred by the column, as before.
                    // Measured here, in the same frame (an onTextLayout flip drew the first frame left-aligned).
                    // In the LAYOUT pass, never a composition inside it (fix/120-ime-dark; TitlePillMeasureTest): a BoxWithConstraints
                    // here composed in every measure of the bar, a composition takes a snapshot, and under the Compose test runtime the
                    // snapshotFlow collectors that snapshot wakes ran on the spot — the room-loss scroll's scrollBy re-entered the
                    // measure ("performMeasureAndLayout called during measure layout", FollowContractTest 11/11), the keyboard went
                    // away as it rose and the next activity drew nothing (the smoke tour, every theme, e9fb2c08 on the Pixel). So the
                    // caption is composed both ways, start-aligned and centred, and the layout pass picks: the start-aligned one is
                    // measured, and if its layout (onTextLayout runs inside that measure) took more than one line the centred one is
                    // measured and placed instead. Both draw exactly as the two Texts here did; the caption node (tag, text, layout)
                    // is the one placed.
                    if (titlePill != null) {
                        val style = MaterialTheme.typography.bodySmall
                        // drawn with "end-to-end"'s hyphens non-breaking (TrustVerdict.drawn, as DrawnTrustCaption): it never wraps after
                        // "end-to-"; the node's text stays the plain caption (TalkBack reads ASCII "end-to-end"; TitlePillTopBarFitTest)
                        val drawn = ai.teemoon.confidential.TrustVerdict.drawn(text)
                        val laid = remember { arrayOfNulls<androidx.compose.ui.text.TextLayoutResult>(2) }   // [start-aligned, centred]
                        val placed = remember { intArrayOf(0) }
                        Layout(content = {
                            Text(drawn, style = style, color = subtitleColor, textAlign = TextAlign.Start, onTextLayout = { laid[0] = it }, modifier = Modifier.clearAndSetSemantics {})
                            Text(drawn, style = style, color = subtitleColor, textAlign = TextAlign.Center, onTextLayout = { laid[1] = it }, modifier = Modifier.clearAndSetSemantics {})
                        }, modifier = Modifier.testTag("chat.trustChip").semantics {
                            this.text = androidx.compose.ui.text.AnnotatedString(text)
                            getTextLayoutResult { out -> laid[placed[0]]?.let { out.add(it); true } ?: false }
                        }) { ms, c ->
                            val start = ms[0].measure(c)
                            placed[0] = if ((laid[0]?.lineCount ?: 1) > 1) 1 else 0
                            val p = if (placed[0] == 1) ms[1].measure(c) else start
                            layout(p.width, p.height) { p.place(0, 0) }
                        }
                    }
                    else DrawnTrustCaption(text, Modifier.testTag("chat.trustChip")) { drawn, onLayout ->
                        Text(drawn, style = MaterialTheme.typography.bodySmall, color = subtitleColor, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = onLayout)
                    }
                }
            }
        }
    }) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lead = measurables[0].measure(loose)
        val trail = measurables[1].measure(loose)
        // never MORE than the old 80pt: a text pill ("cancel", "save") reaches under it, and the titles beside pills fit there.
        // Except at the accessibility sizes, where the pill outgrows it and the title ran into it: "cancelbrowse models"
        // at 200% (pm 2026-11-04). There the title takes the space BETWEEN the controls, as UIKit's bar lays it out, and
        // sits as near the centre as that allows.
        val gap = NAV_TITLE_GAP.roundToPx()
        // The chat's pill always does: folded, the wide layout's bar has two buttons in front of it, wider than the 80, and the pill lay over
        // the second one with the panel open (2026-12-27).
        val between = titlePill != null || fontScale >= 1.5f
        val side = minOf(maxOf(lead.width, trail.width) + gap, NAV_TITLE_INSET.roundToPx())
        val titleWidth = (if (between) constraints.maxWidth - lead.width - trail.width - 2 * gap else constraints.maxWidth - 2 * side).coerceAtLeast(0)
        val title = measurables[2].measure(loose.copy(maxWidth = titleWidth))
        val height = maxOf(lead.height, trail.height, title.height, constraints.minHeight)
        // rounded as Alignment.Center rounds, so a title that fitted before sits on the same pixel
        fun mid(space: Int, size: Int) = ((space - size) / 2f).roundToInt()
        layout(constraints.maxWidth, height) {
            lead.place(0, mid(height, lead.height))
            trail.place(constraints.maxWidth - trail.width, mid(height, trail.height))
            val centred = mid(constraints.maxWidth, title.width)
            val x = if (between) centred.coerceIn(lead.width + gap, maxOf(lead.width + gap, constraints.maxWidth - trail.width - gap - title.width)) else centred
            title.place(x, mid(height, title.height))
        }
    }
}

/**
 * iOS's `dynamicTypeSize.isAccessibilitySize`: Android 14's nonlinear font sizes above the old 1.3 maximum (1.5, 1.8,
 * 2.0) are the counterpart of iOS's AX1–AX5, where a layout that holds at the standard sizes changes shape.
 */
@Composable
fun isAccessibilitySize(): Boolean = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f

/** The gap between a navigation bar's control and its title, and the most the title is inset from the bar's padding. */
private val NAV_TITLE_GAP = 8.dp
private val NAV_TITLE_INSET = 80.dp

// MARK: grouped lists

/** The top inset for a grouped page whose content begins with a SectionLabel (the label's own 20pt sits inside Form's inset). */
val LABEL_FIRST_INSET = 0.dp

/** A grouped screen: the grouped ground, safe areas, a scrolling column. */
@Composable
fun GroupedPage(modifier: Modifier = Modifier, scroll: Boolean = true, scrollState: ScrollState? = null,
    /** The navigation bar, PINNED above the scrolling content as a sheet's toolbar is on iOS — it never scrolls away. */
    header: (@Composable () -> Unit)? = null,
    /**
     * Form's top inset: measured on the tag, the first card sits ~68pt under the title when the section has no
     * header, ~72pt when it has one — UIKit's ~35pt list inset with the header living inside it. Pages whose content
     * starts with a SectionLabel (20pt of its own top padding) pass [LABEL_FIRST_INSET] instead.
     */
    topInset: Dp = 35.dp,
    /**
     * Pinned under the scrolling content, with a hairline above it, at every sheet height: the sheet's frame ends at the
     * visible edge, so this stays on screen at the half detent too (the where sheet's reasoning bar, the maintainer 2026-11-13).
     * Header pages only. It takes the sheet's bottom safe area, which the scrolling content then doesn't add.
     */
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit) {
    val focus = LocalFocusManager.current
    // the theme's tiled pattern, full bleed under the bars (pm 2026-11-30: every view is themed except trust surfaces); a
    // trust screen draws none (themePattern); a placed element (the palm) stays the chat's
    val base = modifier.fillMaxSize().background(TeemoonColors.groupedBackground).themePattern(art = false).statusBarsPadding().navigationBarsPadding().imePadding()
        .pointerInput(Unit) { detectTapGestures(onTap = { focus.clearFocus() }) }   // a tap outside a field dismisses the keyboard
    CompositionLocalProvider(LocalOnGroupedGround provides true) {
        if (header != null) Column(base) {
            val state = scrollState ?: rememberScrollState()
            // derived, so a scroll recomposes this only when it crosses the top, not on every frame
            val scrolled by remember(state, scroll) { derivedStateOf { scroll && state.value > 0 } }
            // light (Lift): in a sheet, the scrolling viewport itself ends above the gesture bar, so at rest no white card
            // sits under the bar's handle (design review of 1.1.2 light: the settings sheet's last row under it); the
            // sheet's safe area is then below the viewport, not added to its end. Dark keeps the viewport to the sheet's
            // edge and the safe area at the content's end, as through 1.1.1.
            val liftInset = if (LocalLightStyle.current != null && scroll && footer == null) LocalSheetBottomInset.current else 0.dp
            // the content scrolls UNDER the pinned header, which grows its band once something is under it (SheetHeaderBand)
            SheetHeaderScaffold(header, scrolled = { scrolled }, modifier = Modifier.weight(1f).fillMaxWidth()) { top ->
                Column((if (scroll) Modifier.fillMaxSize().padding(bottom = liftInset).testTag("page.scroll").verticalScroll(state) else Modifier.fillMaxSize()).padding(top = top + topInset, bottom = 24.dp)) { content(); if (scroll && footer == null && liftInset == 0.dp) SheetScrollEnd() }
            }
            if (footer != null) {
                val separator = TeemoonColors.separator
                // a band of the sheet's frame (TeemoonColors.sheetBand), 8 above and below its row, the sheet's safe area under it
                Box(Modifier.fillMaxWidth().background(TeemoonColors.sheetBand).drawWithContent { drawContent(); drawLine(separator, Offset(0f, 0f), Offset(size.width, 0f), 1f) }
                    .padding(top = 8.dp, bottom = 8.dp + LocalSheetBottomInset.current)) { footer() }
            }
        }
        else Column((if (scroll) base.verticalScroll(scrollState ?: rememberScrollState()) else base).padding(bottom = 24.dp)) { content(); if (scroll) SheetScrollEnd() }
    }
}

/**
 * iOS 26's sheet header band (the maintainer 2026-12-09, his chats sheet scrolled on both phones: on iOS the header sits in its
 * own band of the sheet's ground and the list passes under it, softened; on Android the list was cut at an invisible line just
 * under the buttons, the first card with no gap). The pinned header draws, once content is under it, the opaque sheet ground
 * from its top to [BELOW] under its row, then a [FADE] gradient to clear: iOS's soft scroll edge, without its blur. Rect and
 * gradient fills only, no RenderEffect and no clip (the sheet-scroll regression of 2026-12-09 was per-frame drawing).
 * At rest nothing is drawn: the header floats on the sheet's ground and pattern, as iOS's does.
 */
object SheetHeaderBand {
    /** The band's edge under the title row: ~9 pt under the close disc on the maintainer's iPhone (2026-12-09 still, 3x: disc 230-360 px, edge 388). */
    val BELOW = 9.dp
    /** The soft edge under the band. */
    val FADE = 16.dp
    /**
     * A sheet's FIRST section header: iOS puts the first group's card 42 pt under the close disc (settings and chats, iOS
     * 61746cb7 stills), closer than the 26-28 pt a later section header takes above it.
     */
    val FIRST_LABEL_TOP = 20.dp
}

/** The ground band behind a pinned header while [shown], [SheetHeaderBand.BELOW] past its bottom, then the fade. */
internal fun Modifier.sheetHeaderBand(ground: Color, shown: () -> Boolean): Modifier = drawBehind {
    if (!shown()) return@drawBehind
    val edge = size.height + SheetHeaderBand.BELOW.toPx()
    drawRect(ground, size = androidx.compose.ui.geometry.Size(size.width, edge))
    drawRect(Brush.verticalGradient(listOf(ground, ground.copy(alpha = 0f)), startY = edge, endY = edge + SheetHeaderBand.FADE.toPx()),
        topLeft = Offset(0f, edge), size = androidx.compose.ui.geometry.Size(size.width, SheetHeaderBand.FADE.toPx()))
}

/**
 * The same at a pinned FOOTER (the chats sheet's search pill): the ground behind it and a fade above it while [shown].
 * [solid]: a run of the opaque ground above the footer, under the fade (the sidebar's foot, #35: the fade's last 2 dp still
 * showed ~12 % of a line the list's edge cut; SidebarListFootTest). The sheet's band has none.
 */
internal fun Modifier.sheetFooterBand(ground: Color, solid: androidx.compose.ui.unit.Dp = 0.dp, shown: () -> Boolean): Modifier = drawBehind {
    if (!shown()) return@drawBehind
    val fade = SheetHeaderBand.FADE.toPx(); val run = solid.toPx()
    drawRect(ground, topLeft = Offset(0f, -run), size = androidx.compose.ui.geometry.Size(size.width, size.height + run))
    drawRect(Brush.verticalGradient(listOf(ground.copy(alpha = 0f), ground), startY = -run - fade, endY = -run),
        topLeft = Offset(0f, -run - fade), size = androidx.compose.ui.geometry.Size(size.width, fade))
}

/**
 * A sheet page whose [header] is pinned OVER its scrolling [body]: the body fills the page and gets the header's height to
 * start its content under (a scroll's top padding, a list's contentPadding), so what scrolls passes under the band.
 */
@Composable
internal fun SheetHeaderScaffold(header: @Composable () -> Unit, scrolled: () -> Boolean, modifier: Modifier = Modifier, body: @Composable (top: Dp) -> Unit) {
    val density = LocalDensity.current
    var top by remember { mutableStateOf(44.dp) }
    val ground = TeemoonColors.groupedBackground
    Box(modifier) {
        body(top)
        Box(Modifier.fillMaxWidth().testTag("sheet.headerBand").onSizeChanged { top = with(density) { it.height.toDp() } }.sheetHeaderBand(ground, scrolled)) { header() }
    }
}

/** The lowercase footnote above a group ("ready now", "get"); uppercase for the date buckets of the chats list. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, uppercase: Boolean = false,
    // iOS 26's grouped-list section header is 17pt semibold in the secondary colour (it was a 13pt footnote before 26);
    // the date buckets of the chats list keep the small uppercase label.
    style: TextStyle = if (uppercase) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleMedium,
    // iOS 26 also spaces its sections wider: ~42pt from a group's bottom to the next header's text, ~23pt from that text
    // to the group under it (parity capture, 2026-10-05). The 20/6 here were the iOS 18 footnote's.
    topPadding: Dp = if (uppercase) 20.dp else 26.dp,
    /** A sheet's first section, right under the header ([SheetHeaderBand.FIRST_LABEL_TOP]), in either appearance. */
    first: Boolean = false) {
    if (LocalLightStyle.current != null) {
        // Lift's mono key. Lowercase, as the string is: uppercase-by-style was rendered in round 2b and never approved.
        // A caller that asks for uppercase still gets it, as in dark.
        val shownLight = if (uppercase) text.uppercase() else text
        Text(shownLight, style = lightMonoLabel(), color = TeemoonColors.secondaryLabel, modifier = modifier.padding(start = 32.dp, end = 32.dp, top = if (first) SheetHeaderBand.FIRST_LABEL_TOP else if (uppercase) 20.dp else 28.dp, bottom = 10.dp))
        return
    }
    val shown = if (uppercase) text.uppercase() else text
    val bottom = if (uppercase) 6.dp else 10.dp
    @Suppress("NAME_SHADOWING") val topPadding = if (first) SheetHeaderBand.FIRST_LABEL_TOP else topPadding
    // RESOLVED, not declared: `style` arrives already merged, so the size and
    // weight recorded here are what this call site actually draws — including a
    // caller's override and the type ramp's font scale. That is the whole reason
    // the record exists; a source-reading tool sees the default and nothing else.
    LocalRenderRecorder.current?.row(
        kind = "sectionLabel", text = shown,
        fontSize = style.fontSize, fontWeight = style.fontWeight, color = "secondaryLabel",
        padding = RenderRecorder.Padding(top = topPadding, leading = 32.dp, bottom = bottom, trailing = 32.dp))
    Text(shown, style = style, color = TeemoonColors.secondaryLabel, modifier = modifier.padding(start = 32.dp, end = 32.dp, top = topPadding, bottom = bottom))
}

/** A footnote under a group. */
@Composable
fun GroupFooter(text: String, modifier: Modifier = Modifier, color: Color = TeemoonColors.secondaryLabel) {
    val style = MaterialTheme.typography.bodySmall
    LocalRenderRecorder.current?.row(
        kind = "groupFooter", text = text,
        fontSize = style.fontSize, fontWeight = style.fontWeight,
        color = if (color == TeemoonColors.secondaryLabel) "secondaryLabel" else "custom",
        padding = RenderRecorder.Padding(top = 6.dp, leading = 32.dp, bottom = 6.dp, trailing = 32.dp))
    EllipsisText(text, style = style, color = color, modifier = modifier.padding(horizontal = 32.dp, vertical = 6.dp))
}

/**
 * An inset-grouped card: raised over the grouped ground, iOS's 26pt radius in both modes ([CardRadii.INSET_GROUP]). The group draws the separators itself,
 * between consecutive children and never under the last, so rows need not know their neighbours.
 */
@Composable
fun InsetGroup(modifier: Modifier = Modifier, dividerInset: Dp = 16.dp, content: @Composable () -> Unit) {
    val separator = TeemoonColors.separator
    val density = LocalDensity.current
    val inset = with(density) { dividerInset.toPx() }
    val stroke = with(density) { 0.5.dp.toPx() }.coerceAtLeast(1f)
    var boundaries by remember { mutableStateOf<List<Float>>(emptyList()) }
    Layout(
        content = content,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).floatingSurface(themeCorners(CardRadii.insetGroup(LocalLightStyle.current)), TeemoonColors.groupedCard, card = true)
            .themeOutline(themeCorners(CardRadii.insetGroup(LocalLightStyle.current)))
            .drawWithContent { drawContent(); boundaries.forEach { y -> drawLine(separator, Offset(inset, y), Offset(size.width, y), stroke) } },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placeables.sumOf { it.height }
        val ys = ArrayList<Float>(placeables.size)
        var y = 0
        // a child with no height yet, or none left (one that is expanding or gone), is between no two rows
        val last = placeables.indexOfLast { it.height > 0 }
        placeables.forEachIndexed { i, p -> y += p.height; if (p.height > 0 && i < last) ys += y.toFloat() }
        if (ys != boundaries) boundaries = ys   // read in the draw phase only; a measure-time write is the supported way to feed it
        layout(constraints.maxWidth, height) { var top = 0; placeables.forEach { it.placeRelative(0, top); top += it.height } }
    }
}

/**
 * Grouped cards' corners as iOS draws them (pm 2026-12-09, match iOS; teemoon-ios 424e4640), the same in dark and light: Lift's
 * own card radius (14) no longer applies to either. RadiiIosTest holds them.
 */
object CardRadii {
    /** iOS's system `.insetGrouped` card (PlatformChrome.swift:358): 26 pt on iOS 26. Android drew 20 in dark and Lift's 14 in light. */
    val INSET_GROUP = 26.dp
    /** The trust ladder's and the expert view's cards: 12 (TrustLadderSupport.swift:70, EnclaveGroupView.swift:138, TrustUi112Views.swift:14); light drew 14. */
    val TRUST_CARD = 12.dp
    @Suppress("UNUSED_PARAMETER") fun insetGroup(light: LightStyle?): Dp = INSET_GROUP
    @Suppress("UNUSED_PARAMETER") fun trustCard(light: LightStyle?): Dp = TRUST_CARD
}

/** The glyph of a locality: phone / a computer / a cloud, drawn in the label color at 20pt. */
@Composable
fun LocalityGlyph(locality: WhereLocality, tint: Color = TeemoonColors.secondaryLabel, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
        when (locality) {
            WhereLocality.PHONE -> {
                drawRoundRect(tint, topLeft = Offset(w * 0.28f, h * 0.06f), size = Size(w * 0.44f, h * 0.88f), cornerRadius = CornerRadius(w * 0.1f), style = Stroke(s))
                drawLine(tint, Offset(w * 0.42f, h * 0.8f), Offset(w * 0.58f, h * 0.8f), s)
            }
            WhereLocality.HOME -> {
                // WhereLocality.home.systemImage is `desktopcomputer` — the Where rows, the chip and Places use the
                // monitor. The laptop-with-lock is the TITLE block's and the trust hero's glyph (LaptopLockGlyph).
                drawRoundRect(tint, topLeft = Offset(w * 0.06f, h * 0.14f), size = Size(w * 0.88f, h * 0.58f), cornerRadius = CornerRadius(w * 0.08f), style = Stroke(s))
                drawLine(tint, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.9f), s)
                drawLine(tint, Offset(w * 0.3f, h * 0.9f), Offset(w * 0.7f, h * 0.9f), s)
            }
            WhereLocality.CLOUD -> {
                val path = Path().apply {
                    moveTo(w * 0.28f, h * 0.78f)
                    cubicTo(w * 0.02f, h * 0.78f, w * 0.02f, h * 0.42f, w * 0.3f, h * 0.44f)
                    cubicTo(w * 0.36f, h * 0.14f, w * 0.78f, h * 0.14f, w * 0.78f, h * 0.42f)
                    cubicTo(w * 1.02f, h * 0.42f, w * 1.02f, h * 0.78f, w * 0.74f, h * 0.78f)
                    close()
                }
                drawPath(path, tint, style = Stroke(s))
            }
        }
    }
}

/** SF `lock.laptopcomputer`: the lid with a small lock on it, the base line under it — E2EETitleBlock's self-hosted glyph and the trust hero's. */
@Composable
fun LaptopLockGlyph(tint: Color = TeemoonColors.label, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = maxOf(1.6.dp.toPx(), w * 0.05f)   // a semibold symbol's stroke grows with it
        drawRoundRect(tint, topLeft = Offset(w * 0.14f, h * 0.18f), size = Size(w * 0.72f, h * 0.5f), cornerRadius = CornerRadius(w * 0.08f), style = Stroke(s))
        drawLine(tint, Offset(w * 0.02f, h * 0.78f), Offset(w * 0.98f, h * 0.78f), s)
        drawRoundRect(color = tint, topLeft = Offset(w * 0.4f, h * 0.38f), size = Size(w * 0.2f, h * 0.16f), cornerRadius = CornerRadius(w * 0.03f))
        drawArc(color = tint, startAngle = 180f, sweepAngle = 180f, useCenter = false, topLeft = Offset(w * 0.43f, h * 0.26f), size = Size(w * 0.14f, h * 0.2f), style = Stroke(s * 0.8f))
    }
}

/** SF `key`: the bow, the shaft, two teeth. */
@Composable
fun KeyGlyph(tint: Color = rowIconTint(), sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
        drawCircle(tint, radius = w * 0.17f, center = Offset(w * 0.32f, h * 0.32f), style = Stroke(s))
        drawLine(tint, Offset(w * 0.44f, h * 0.44f), Offset(w * 0.86f, h * 0.86f), s, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.7f, h * 0.7f), Offset(w * 0.58f, h * 0.82f), s, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.82f, h * 0.82f), Offset(w * 0.7f, h * 0.94f), s, StrokeCap.Round)
    }
}

/** SF `paintpalette`: the disc with a thumb notch and three paint wells. */
@Composable
fun PaletteGlyph(tint: Color = rowIconTint(), sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
        drawArc(tint, startAngle = 20f, sweepAngle = 320f, useCenter = false, topLeft = Offset(w * 0.08f, h * 0.08f), size = Size(w * 0.84f, h * 0.84f), style = Stroke(s))
        drawCircle(tint, radius = w * 0.06f, center = Offset(w * 0.34f, h * 0.36f))
        drawCircle(tint, radius = w * 0.06f, center = Offset(w * 0.54f, h * 0.28f))
        drawCircle(tint, radius = w * 0.06f, center = Offset(w * 0.3f, h * 0.6f))
    }
}

/** SF `message`: the speech bubble with its tail at the lower left. */
@Composable
fun BubbleGlyph(tint: Color = rowIconTint(), sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
        val path = Path().apply {
            moveTo(w * 0.22f, h * 0.9f); lineTo(w * 0.26f, h * 0.72f)
            cubicTo(w * 0.1f, h * 0.64f, w * 0.06f, h * 0.44f, w * 0.14f, h * 0.3f)
            cubicTo(w * 0.3f, h * 0.06f, w * 0.7f, h * 0.06f, w * 0.86f, h * 0.3f)
            cubicTo(w * 0.98f, h * 0.5f, w * 0.86f, h * 0.74f, w * 0.6f, h * 0.78f)
            cubicTo(w * 0.5f, h * 0.8f, w * 0.4f, h * 0.78f, w * 0.36f, h * 0.76f); close()
        }
        drawPath(path, tint, style = Stroke(s))
    }
}

/** SF `circle.lefthalf.filled`: a ring with its left half filled — settings → appearance → mode. */
@Composable
fun HalfCircleGlyph(tint: Color = rowIconTint(), sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
        val tl = Offset(w * 0.1f, h * 0.1f); val sz = Size(w * 0.8f, h * 0.8f)
        drawArc(tint, startAngle = 90f, sweepAngle = 180f, useCenter = true, topLeft = tl, size = sz)
        drawArc(tint, startAngle = 0f, sweepAngle = 360f, useCenter = false, topLeft = tl, size = sz, style = Stroke(s))
    }
}

/** SF `paintbrush.pointed`: the handle from the lower left into the ferrule, a pointed tip at the upper right. */
@Composable
fun PaintbrushGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
        drawLine(tint, Offset(w * 0.12f, h * 0.88f), Offset(w * 0.5f, h * 0.5f), s * 1.6f, StrokeCap.Round)
        val tip = Path().apply { moveTo(w * 0.46f, h * 0.36f); lineTo(w * 0.9f, h * 0.1f); lineTo(w * 0.64f, h * 0.54f); close() }
        drawPath(tip, tint, style = Stroke(s))
        drawLine(tint, Offset(w * 0.4f, h * 0.6f), Offset(w * 0.56f, h * 0.44f), s)
    }
}

/** SF `arrow.left.and.line.vertical.and.arrow.right`: arrows out from a centre bar. */
@Composable
fun WidthGlyph(tint: Color = rowIconTint(), sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx(); val cap = StrokeCap.Round; val y = h * 0.5f
        drawLine(tint, Offset(w * 0.5f, h * 0.2f), Offset(w * 0.5f, h * 0.8f), s, cap)
        drawLine(tint, Offset(w * 0.06f, y), Offset(w * 0.38f, y), s, cap); drawLine(tint, Offset(w * 0.62f, y), Offset(w * 0.94f, y), s, cap)
        drawLine(tint, Offset(w * 0.06f, y), Offset(w * 0.2f, h * 0.36f), s, cap); drawLine(tint, Offset(w * 0.06f, y), Offset(w * 0.2f, h * 0.64f), s, cap)
        drawLine(tint, Offset(w * 0.94f, y), Offset(w * 0.8f, h * 0.36f), s, cap); drawLine(tint, Offset(w * 0.94f, y), Offset(w * 0.8f, h * 0.64f), s, cap)
    }
}

/** SF `arrow.up.left.and.arrow.down.right`: two arrows along the diagonal. */
@Composable
fun ResizeGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx(); val cap = StrokeCap.Round
        drawLine(tint, Offset(w * 0.12f, h * 0.12f), Offset(w * 0.42f, h * 0.42f), s, cap); drawLine(tint, Offset(w * 0.58f, h * 0.58f), Offset(w * 0.88f, h * 0.88f), s, cap)
        drawLine(tint, Offset(w * 0.12f, h * 0.12f), Offset(w * 0.36f, h * 0.12f), s, cap); drawLine(tint, Offset(w * 0.12f, h * 0.12f), Offset(w * 0.12f, h * 0.36f), s, cap)
        drawLine(tint, Offset(w * 0.88f, h * 0.88f), Offset(w * 0.64f, h * 0.88f), s, cap); drawLine(tint, Offset(w * 0.88f, h * 0.88f), Offset(w * 0.88f, h * 0.64f), s, cap)
    }
}

/** SF `square.on.square`: two overlapping squares — the copy affordance beside a key. */
@Composable
fun CopyGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 18.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx()
        drawRoundRect(tint, topLeft = Offset(w * 0.3f, h * 0.3f), size = Size(w * 0.62f, h * 0.62f), cornerRadius = CornerRadius(w * 0.1f), style = Stroke(s))
        val p = Path().apply { moveTo(w * 0.7f, h * 0.2f); lineTo(w * 0.2f, h * 0.2f); lineTo(w * 0.2f, h * 0.7f) }
        val q = Path().apply { moveTo(w * 0.22f, h * 0.08f); lineTo(w * 0.7f, h * 0.08f) }
        drawPath(p, tint, style = Stroke(s, cap = StrokeCap.Round))
    }
}

/** SF `square.and.arrow.up`: an open tray with an arrow out of it — share in an image's menu. */
@Composable
fun ShareGlyph(tint: Color = TeemoonColors.label, sizeDp: Dp = 18.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx(); val cap = StrokeCap.Round
        val tray = Path().apply { moveTo(w * 0.34f, h * 0.42f); lineTo(w * 0.16f, h * 0.42f); lineTo(w * 0.16f, h * 0.9f); lineTo(w * 0.84f, h * 0.9f); lineTo(w * 0.84f, h * 0.42f); lineTo(w * 0.66f, h * 0.42f) }
        drawPath(tray, tint, style = Stroke(s, cap = cap, join = StrokeJoin.Round))
        drawLine(tint, Offset(w * 0.5f, h * 0.06f), Offset(w * 0.5f, h * 0.62f), s, cap)
        drawLine(tint, Offset(w * 0.36f, h * 0.2f), Offset(w * 0.5f, h * 0.06f), s, cap); drawLine(tint, Offset(w * 0.64f, h * 0.2f), Offset(w * 0.5f, h * 0.06f), s, cap)
    }
}

/**
 * The composer's remove control on an attached image (iOS S42, the maintainer 2026-11-11: "clearly visible"): a 24dp
 * black circle at 85%, a 1.5dp white ring and a bold white x, its top-right corner 8dp past the thumbnail's; the
 * target is 48dp (Android's minimum; iOS 44pt) around it, reaching into the thumbnail.
 */
@Composable
fun ImageRemoveButton(onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.size(48.dp).clickable(onClick = onRemove).semantics { contentDescription = "remove image"; role = Role.Button }
        .testTag("chat.image.remove"), contentAlignment = Alignment.Center) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.85f)).border(1.5.dp, Color.White, CircleShape))
        Canvas(Modifier.size(9.dp)) {
            val s = 2.dp.toPx()
            drawLine(Color.White, Offset.Zero, Offset(size.width, size.height), s, StrokeCap.Round)
            drawLine(Color.White, Offset(size.width, 0f), Offset(0f, size.height), s, StrokeCap.Round)
        }
    }
}

/** SF `brain`: two lobes and the fissure between them — Think Harder in a reply's menu. */
@Composable
fun BrainGlyph(tint: Color = TeemoonColors.label, sizeDp: Dp = 18.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx()
        val outline = Path().apply {
            moveTo(w * 0.5f, h * 0.16f)
            cubicTo(w * 0.36f, h * 0.06f, w * 0.14f, h * 0.14f, w * 0.16f, h * 0.36f)
            cubicTo(w * 0.04f, h * 0.44f, w * 0.06f, h * 0.68f, w * 0.2f, h * 0.74f)
            cubicTo(w * 0.24f, h * 0.92f, w * 0.44f, h * 0.94f, w * 0.5f, h * 0.84f)
            cubicTo(w * 0.56f, h * 0.94f, w * 0.76f, h * 0.92f, w * 0.8f, h * 0.74f)
            cubicTo(w * 0.94f, h * 0.68f, w * 0.96f, h * 0.44f, w * 0.84f, h * 0.36f)
            cubicTo(w * 0.86f, h * 0.14f, w * 0.64f, h * 0.06f, w * 0.5f, h * 0.16f)
        }
        drawPath(outline, tint, style = Stroke(s, join = StrokeJoin.Round))
        drawLine(tint, Offset(w * 0.5f, h * 0.16f), Offset(w * 0.5f, h * 0.84f), s, StrokeCap.Round)
        val fold = Path().apply { moveTo(w * 0.26f, h * 0.46f); quadraticTo(w * 0.36f, h * 0.4f, w * 0.38f, h * 0.54f); moveTo(w * 0.74f, h * 0.46f); quadraticTo(w * 0.64f, h * 0.4f, w * 0.62f, h * 0.54f) }
        drawPath(fold, tint, style = Stroke(s, cap = StrokeCap.Round))
    }
}

/** SF `eye` / `eye.slash`: the outline with its pupil, struck through when the secret is shown. */
@Composable
fun EyeGlyph(open: Boolean = true, tint: Color = TeemoonColors.tint, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx()
        val lid = Path().apply { moveTo(w * 0.06f, h * 0.5f); quadraticTo(w * 0.5f, h * 0.06f, w * 0.94f, h * 0.5f); quadraticTo(w * 0.5f, h * 0.94f, w * 0.06f, h * 0.5f); close() }
        drawPath(lid, tint, style = Stroke(s))
        drawCircle(tint, radius = w * 0.13f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(s))
        if (!open) drawLine(tint, Offset(w * 0.15f, h * 0.85f), Offset(w * 0.85f, h * 0.15f), s, StrokeCap.Round)
    }
}

/** SF `arrow.up.right.square`: a square with the arrow leaving through its top-right corner. */
@Composable
fun OpenLinkGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx(); val cap = StrokeCap.Round
        drawRoundRect(tint, topLeft = Offset(w * 0.12f, h * 0.12f), size = Size(w * 0.76f, h * 0.76f), cornerRadius = CornerRadius(w * 0.12f), style = Stroke(s))
        drawLine(tint, Offset(w * 0.38f, h * 0.62f), Offset(w * 0.66f, h * 0.34f), s, cap)
        drawLine(tint, Offset(w * 0.46f, h * 0.34f), Offset(w * 0.66f, h * 0.34f), s, cap); drawLine(tint, Offset(w * 0.66f, h * 0.34f), Offset(w * 0.66f, h * 0.54f), s, cap)
    }
}

/** SF `arrow.up.right`, bare: the diagonal shaft with its head — the link row's trailing glyph. */
@Composable
fun ArrowUpRightGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 14.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 2.dp.toPx(); val cap = StrokeCap.Round
        drawLine(tint, Offset(w * 0.2f, h * 0.8f), Offset(w * 0.8f, h * 0.2f), s, cap)
        drawLine(tint, Offset(w * 0.34f, h * 0.2f), Offset(w * 0.8f, h * 0.2f), s, cap); drawLine(tint, Offset(w * 0.8f, h * 0.2f), Offset(w * 0.8f, h * 0.66f), s, cap)
    }
}

/** SF `arrow.triangle.2.circlepath`: two arcs chasing each other, an arrowhead on each. */
@Composable
fun RefreshGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx(); val cap = StrokeCap.Round
        val box = Size(w * 0.72f, h * 0.72f); val tl = Offset(w * 0.14f, h * 0.14f)
        drawArc(tint, startAngle = 200f, sweepAngle = 140f, useCenter = false, topLeft = tl, size = box, style = Stroke(s, cap = cap))
        drawArc(tint, startAngle = 20f, sweepAngle = 140f, useCenter = false, topLeft = tl, size = box, style = Stroke(s, cap = cap))
        drawLine(tint, Offset(w * 0.78f, h * 0.2f), Offset(w * 0.82f, h * 0.42f), s, cap); drawLine(tint, Offset(w * 0.82f, h * 0.42f), Offset(w * 0.6f, h * 0.4f), s, cap)
        drawLine(tint, Offset(w * 0.22f, h * 0.8f), Offset(w * 0.18f, h * 0.58f), s, cap); drawLine(tint, Offset(w * 0.18f, h * 0.58f), Offset(w * 0.4f, h * 0.6f), s, cap)
    }
}

/** SF `lock.fill` / `lock.open`: the body filled, the shackle closed over it or swung open to the right. */
@Composable
fun LockGlyph(open: Boolean, tint: Color = TeemoonColors.label, sizeDp: Dp = 14.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = w * 0.12f
        drawRoundRect(tint, topLeft = Offset(w * 0.16f, h * 0.46f), size = Size(w * 0.68f, h * 0.46f), cornerRadius = CornerRadius(w * 0.12f))
        if (open) {
            drawArc(tint, startAngle = 180f, sweepAngle = 180f, useCenter = false, topLeft = Offset(w * 0.46f, h * 0.06f), size = Size(w * 0.46f, h * 0.44f), style = Stroke(s, cap = StrokeCap.Round))
            drawLine(tint, Offset(w * 0.92f, h * 0.28f), Offset(w * 0.92f, h * 0.46f), s, StrokeCap.Round)
        } else {
            drawArc(tint, startAngle = 180f, sweepAngle = 180f, useCenter = false, topLeft = Offset(w * 0.27f, h * 0.08f), size = Size(w * 0.46f, h * 0.44f), style = Stroke(s, cap = StrokeCap.Round))
            drawLine(tint, Offset(w * 0.27f, h * 0.3f), Offset(w * 0.27f, h * 0.46f), s); drawLine(tint, Offset(w * 0.73f, h * 0.3f), Offset(w * 0.73f, h * 0.46f), s)
        }
    }
}

/** SF `chevron.up.chevron.down`: two small chevrons stacked, one glyph — not the two text characters "⌃⌄". */
@Composable
fun UpDownChevrons(tint: Color = TeemoonColors.secondaryLabel, sizeDp: Dp = 12.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.6.dp.toPx(); val cap = StrokeCap.Round
        drawLine(tint, Offset(w * 0.2f, h * 0.38f), Offset(w * 0.5f, h * 0.08f), s, cap); drawLine(tint, Offset(w * 0.5f, h * 0.08f), Offset(w * 0.8f, h * 0.38f), s, cap)
        drawLine(tint, Offset(w * 0.2f, h * 0.62f), Offset(w * 0.5f, h * 0.92f), s, cap); drawLine(tint, Offset(w * 0.5f, h * 0.92f), Offset(w * 0.8f, h * 0.62f), s, cap)
    }
}

/**
 * An alert as data: its title, message, actions in order (top first), the ones drawn red, and what an outside tap or back
 * does. Every alert in the app is one of these, drawn by [AlertFor] (the positional IosAlert it replaced is gone,
 * backlog #1 "Subtract", 2026-12-12).
 */
data class AlertSpec(
    val title: String, val message: String, val actions: List<Pair<String, () -> Unit>>, val onDismiss: () -> Unit,
    /** Labels drawn red: iOS's role .destructive, e.g. "send without encryption" (E2EESendChoice, iOS). */
    val destructive: Set<String> = emptySet(),
    /** The one label drawn as the filled action: the step the user needs, where the alert is about a missing one. */
    val prominent: String? = null,
)

/**
 * The app's alert (ProductAlert on iOS): a card on the elevated tertiary ground, a semibold title, a secondary
 * message, then every action as a full-width pill stacked in order — never Material's row of text buttons, which
 * wraps three actions onto two lines. A choice of three (the E2EE confirm, the mobile-data download) is the same card
 * with three pills. 1.0.6's look (the maintainer 2026-10-31, "Revert all to 1.0.6": the 10-25 Material dialog and bottom sheet
 * are gone, and with them the red "delete…" they brought); only an action the call site names keeps iOS's red.
 *
 * [spec] drawn (pm 2026-12-09, match iOS: the app's last Material AlertDialogs moved here; AlertSwapTest).
 */
@Composable
fun AlertFor(spec: AlertSpec) {
    // An alert is three kinds of copy and each is a separate row: a title that
    // matches while its body does not is exactly the ChatView finding the copy
    // audit turned up, and one merged row would have hidden it.
    LocalRenderRecorder.current?.let { rec ->
        rec.row(kind = "alertTitle", text = spec.title)
        rec.row(kind = "alertMessage", text = spec.message)
        for ((label, _) in spec.actions) rec.row(kind = "alertAction", text = label)
    }
    Dialog(onDismissRequest = spec.onDismiss) { IosAlertCard(spec.title, spec.message, spec.actions, spec.destructive, spec.prominent) }
}

/**
 * [IosAlertCard]'s frame (backlog #63, pm's decision 2026-12-14): the card's corner is concentric with its capsule buttons —
 * their radius plus the padding to them, 24 + 20 = 44 (it was 28, so a capsule's end and the card's corner had different
 * centres). A native round rect (themeCorners), as before.
 */
internal object AlertLayout {
    val PAD = 20.dp
    /** A button at least this tall, its ends round: a capsule of radius BUTTON_H / 2 on one line. */
    val BUTTON_H = 48.dp
    val CORNER = BUTTON_H / 2 + PAD
}

/**
 * [AlertFor]'s card, its own composable so the theme sweep can read it on the screen's pixels (a dialog is a window of its
 * own). Its corners and its buttons' are the theme's (themeCorners).
 */
@Composable
internal fun IosAlertCard(title: String, message: String, actions: List<Pair<String, () -> Unit>>, destructive: Set<String> = emptySet(), prominent: String? = null) {
    val c = AlertColors.of(TeemoonColors.palette, LocalLightStyle.current)
    val corner = themeCorners(AlertLayout.CORNER)
    Column(Modifier.fillMaxWidth().testTag("iosAlert").clip(corner).background(c.card).then(c.edge?.let { Modifier.border(0.5.dp, it, corner) } ?: Modifier).padding(AlertLayout.PAD), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // an empty title or message takes no line (the image-refusal note is a message alone)
        if (title.isNotEmpty()) Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = c.title)
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium, color = c.message, modifier = Modifier.padding(bottom = 6.dp))
        actions.forEach { (label, act) ->
            // at least 48dp, and taller when a label wraps (the export's delete names the file, v9) rather than clipped
            Box(Modifier.fillMaxWidth().heightIn(min = AlertLayout.BUTTON_H).clip(themeCorners(AlertLayout.BUTTON_H / 2)).background(if (label == prominent) TeemoonColors.tintFill else c.button).clickable(onClick = act)
                .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = if (label == prominent) TintFill.ink(TeemoonColors.palette) else if (label in destructive) c.destructive else alertLabelInk(prominent, accent = c.accent, ink = c.title))
            }
        }
    }
}

/** An alert's plain action: the accent, or ink where another action is already the filled one ([AlertSpec.prominent]). */
internal fun alertLabelInk(prominent: String?, accent: Color, ink: Color): Color = if (prominent == null) accent else ink

/**
 * [AlertFor]'s colours, one place, so PaletteContrastTest reads what the alert draws. Dark: the alert as it always was
 * (UIKit's dark alert, #2C2C2E card and #3A3A3C buttons). Light (Lift): the white card with the hairline, the buttons
 * on the palette's fill, the label ink, and the light accent and red — the dark card had stayed in light, its orange
 * and red buttons near 2.2:1 (design review of 1.1.2 light).
 */
data class AlertColors(val card: Color, val edge: Color?, val button: Color, val title: Color, val message: Color, val accent: Color, val destructive: Color) {
    companion object {
        fun of(p: TeemoonPalette, light: LightStyle?): AlertColors = if (light == null) AlertColors(
            // the dark sheet rungs (a theme's own; the default's #2C2C2E / #3A3A3C), the label (white) and the message ink
            // the buttons sit on the sheet's ground, a rung below the card, as light's sit on the ground: on the raised rung
            // (#3A3A3C) the accent read 4.35:1 and the red 3.3-3.8:1 in every theme (the sheet-contrast sweep, rendered
            // pixels, 2026-11-30); on the sheet ground both read as their tokens (ThemeContrastTest: accentText, danger)
            card = p.sheetCard, edge = null, button = p.sheetGround, title = p.label,
            message = p.alertMessage, accent = p.tint, destructive = p.red)
        // 1.2.0 (pm 2026-11-29): the buttons sit on the warm ground (#F5F4F2), not the fill (#EEECE8), where the accent read 4.39:1
        else AlertColors(card = light.cardSurface, edge = light.hairline, button = p.background, title = p.label,
            message = p.secondaryLabel, accent = p.tint, destructive = p.red)
    }
}

/** The divider between two rows of an [InsetGroup]. */
@Composable
fun InsetDivider(startInset: Dp = 16.dp, modifier: Modifier = Modifier) = HorizontalDivider(Modifier.padding(start = startInset).then(modifier), color = TeemoonColors.separator, thickness = 0.5.dp)

/**
 * One row: an optional leading glyph, a title, an optional subtitle, a trailing slot. Rows are at least 44pt;
 * the divider goes under every row but the last (the caller says which).
 */
@Composable
fun InsetRow(
    title: String, subtitle: String? = null, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    titleColor: Color = TeemoonColors.label, subtitleColor: Color = TeemoonColors.secondaryLabel, titleWeight: FontWeight = FontWeight.Normal,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null, chevron: Boolean = false, divider: Boolean = false, titleMaxLines: Int = 1,
    /** WhereRow.trailingGlyph is drawn in the accent; a settings row's chevron stays tertiary. */
    chevronTint: Color = TeemoonColors.tertiaryLabel,
    /** iOS row actions live in a context menu on a long press; the row itself stays clean. */
    onLongClick: (() -> Unit)? = null,
    /** Tags drawn after the title on its own line (the green e2ee tag). */
    titleTags: (@Composable RowScope.() -> Unit)? = null,
    /** A subtitle that must be read whole at the largest text passes more. */
    subtitleMaxLines: Int = 2,
) {
    Column(modifier.fillMaxWidth()) {
        Row((if (onClick != null || onLongClick != null) Modifier.combinedClickable(onClick = onClick ?: {}, onLongClick = onLongClick) else Modifier).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            leading?.let { Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { it() } }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = titleWeight), color = titleColor, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    titleTags?.invoke(this)
                }
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = subtitleColor, maxLines = subtitleMaxLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("row.subtitle"))
                }
            }
            trailing?.let { it() }
            if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = chevronTint, modifier = Modifier.size(20.dp))
        }
        if (divider) InsetDivider(if (leading != null) 52.dp else 16.dp)
    }
}

/**
 * `.swipeActions(edge: .trailing)` for one destructive action, as iOS draws it: a part swipe OPENS the row on a red
 * button that stays and acts on a tap; a full swipe acts at once where iOS allows it ([allowsFullSwipe], its default),
 * else it only opens. Either way the row closes again rather than dismissing — what happens next is the action's own
 * affair (an alert, or the row leaving the list because the store no longer has it). A tap on an open row only closes
 * it. No leading swipe. The content carries the card's ground so the red is REVEALED beside the row.
 *
 * It was a SwipeToDismissBox whose red label was only a background painted while the row moved (the maintainer's Pixel,
 * 2026-11-08: "sometimes it just shows unequip but doesnt select it"): a swipe short of the threshold showed the word,
 * sprang back and did nothing — there was no button — and its confirmValueChange fired the action on every frame past
 * the threshold (eleven times for one full swipe, TrailingSwipeTest). The chats list, places & keys, a setup's models
 * and the where sheet all go through here.
 */
@Composable
fun TrailingSwipe(label: String, onAction: () -> Unit, modifier: Modifier = Modifier, allowsFullSwipe: Boolean = true, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val act by rememberUpdatedState(onAction)
    val state = remember { AnchoredDraggableState(SwipeSlot.CLOSED) }
    var width by remember { mutableIntStateOf(0) }
    val buttonWidth = 96.dp
    LaunchedEffect(width, allowsFullSwipe) {
        if (width == 0) return@LaunchedEffect
        val open = with(density) { buttonWidth.toPx() }
        state.updateAnchors(DraggableAnchors {
            SwipeSlot.CLOSED at 0f
            SwipeSlot.OPEN at -open
            if (allowsFullSwipe) SwipeSlot.FULL at -width.toFloat()
        })
    }
    // a full swipe acts ONCE, when it settles there, then the row closes
    LaunchedEffect(state) {
        snapshotFlow { state.settledValue }.collect { if (it == SwipeSlot.FULL) { act(); state.animateTo(SwipeSlot.CLOSED) } }
    }
    // Where the row lands is decided by how far it was pulled, never how fast (iOS): the default fling carried a moderate
    // part swipe on past the button to the full anchor, and the action ran on a swipe meant to open.
    val settleSpec = Motion.settle<Float>()
    val fling = remember(state, settleSpec) { NearestAnchorFling(state, settleSpec) }
    val open = state.currentValue != SwipeSlot.CLOSED || (state.offset.takeIf { !it.isNaN() } ?: 0f) < 0f
    Box(modifier.onSizeChanged { width = it.width }.clipToBounds()) {
        // the revealed button: under the row, reachable only once the row has moved off it. Light (Lift) lays it only while
        // the row is moved: at rest the red under a rounded card's corner bled through its antialiased edge (design review)
        if (LocalLightStyle.current == null || open) Box(Modifier.matchParentSize().background(TeemoonColors.red).testTag("swipe.action"), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.fillMaxHeight().widthIn(min = buttonWidth)
                .clickable(enabled = open) { act(); scope.launch { state.animateTo(SwipeSlot.CLOSED) } }
                .padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.bodyLarge, color = Color.White, maxLines = 1)
            }
        }
        Box(Modifier.offset { IntOffset((state.offset.takeIf { !it.isNaN() } ?: 0f).roundToInt(), 0) }
            .anchoredDraggable(state, Orientation.Horizontal, flingBehavior = fling)
            .background(TeemoonColors.groupedCard)
            // iOS exposes swipe actions to VoiceOver as actions; TalkBack gets the same one
            .semantics { customActions = listOf(CustomAccessibilityAction(label) { act(); true }) }) {
            content()
            // an open row's tap only closes it (iOS), never reaches the row's own action
            if (open) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { scope.launch { state.animateTo(SwipeSlot.CLOSED) } } })
        }
    }
}

private enum class SwipeSlot { CLOSED, OPEN, FULL }

/** Settles a released row on the anchor nearest its offset, whatever the release velocity. */
private class NearestAnchorFling(private val state: AnchoredDraggableState<SwipeSlot>, private val settle: androidx.compose.animation.core.FiniteAnimationSpec<Float>) : TargetedFlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float, onRemainingDistanceUpdated: (Float) -> Unit): Float {
        val from = state.offset.takeIf { !it.isNaN() } ?: return initialVelocity
        val target = state.anchors.closestAnchor(from) ?: return initialVelocity
        val to = state.anchors.positionOf(target)
        var last = from
        animate(from, to, animationSpec = settle) { value, _ -> scrollBy(value - last); last = value }
        return 0f
    }
}

/** A row whose trailing control is a switch. */
@Composable
fun ToggleInsetRow(title: String, on: Boolean, onSet: (Boolean) -> Unit, subtitle: String? = null, enabled: Boolean = true, divider: Boolean = false, leading: (@Composable () -> Unit)? = null,
    /** The on-track: the accent (ContentView's `.tint`), or a row's own (developer mode's green). */
    checkedTrack: Color = TeemoonColors.tintFill) {
    LocalRenderRecorder.current?.let { rec ->
        rec.row(kind = "toggleRowTitle", text = title)
        subtitle?.let { rec.row(kind = "toggleRowSubtitle", text = it) }
    }
    // The whole row is the toggle: its touch target is the full-width row, at least 48dp tall. The switch is drawn inside
    // the title's line (it overflows into the row's padding), so a toggle row is as tall as its sibling rows, as iOS's
    // (the maintainer's Pixel, 2026-11-07: settings › chats' haptics row stood taller — the switch's own 48dp touch box
    // plus the row's padding made it 72dp).
    InsetRow(title, subtitle, divider = divider, leading = leading,
        modifier = Modifier.toggleable(value = on, enabled = enabled, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onSet),
        trailing = {
            Box(Modifier.height(24.dp).wrapContentHeight(unbounded = true), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    // ContentView / SettingsView apply `.tint(appTintColor)`: every toggle's on-track is the accent, not UIKit's green
                    Switch(checked = on, onCheckedChange = null, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = checkedTrack, checkedThumbColor = TintFill.ink(TeemoonColors.palette, checkedTrack), uncheckedTrackColor = TeemoonColors.fill, uncheckedBorderColor = Color.Transparent, uncheckedThumbColor = Color.White))
                }
            }
        })
}

/**
 * The row of a field in use stays above the keyboard, whole (#211, the 1.2.2 emulator run). A focused text field brings only its
 * own text into view, so on a small phone a field's row (its padding, its "paste") was cut by the keys. When anything in this row
 * has focus, the row is brought into view once the keyboard has stopped moving.
 */
@Composable
fun Modifier.keepsRowAboveKeyboard(): Modifier {
    val requester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    var inUse by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(inUse) {
        if (!inUse) return@LaunchedEffect
        snapshotFlow { ime.getBottom(density) }.collectLatest { kotlinx.coroutines.delay(80); requester.bringIntoView() }
    }
    return this.bringIntoViewRequester(requester).onFocusChanged { inUse = it.hasFocus }
}

/** A text field that lives inside an [InsetGroup]: no outline, no floating label — the placeholder is the label. */
@Composable
fun InsetField(
    value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, secret: Boolean = false, singleLine: Boolean = true,
    minLines: Int = 1, leading: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null, divider: Boolean = false, monospace: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    /** SwiftUI's `onSubmit` / focus loss: the field commits when the user leaves it (the Brave key saves this way). */
    onFocusLost: (() -> Unit)? = null,
    /** The keyboard's action key (`.submitLabel(.go)` + `onSubmit`). */
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    enabled: Boolean = true,
    /**
     * The field holds a credential, SHOWN OR NOT. Masking ([secret]) is only what the screen draws; this is what the
     * KEYBOARD is told. Without it an API key typed here reached Gboard as ordinary text — eligible for its learned
     * words and suggestion strip — while iOS's SecureField tells the keyboard to keep nothing. Independent of
     * [secret] because the eye toggle un-masks the key, and revealing it must not make the keyboard start learning.
     */
    sensitive: Boolean = false,
    /** The prompt's colour: red for a field a save was refused on (ProviderConnectionSection's keyFieldError). */
    placeholderColor: Color = TeemoonColors.secondaryLabel,
    focusRequester: FocusRequester? = null,
) {
    var hadFocus by remember { mutableStateOf(false) }
    val options = if (sensitive) keyboardOptions.copy(keyboardType = KeyboardType.Password, autoCorrectEnabled = false) else keyboardOptions
    val style = (if (monospace) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge).copy(color = TeemoonColors.label)
    Column(modifier.fillMaxWidth().keepsRowAboveKeyboard()) {
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            leading?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label) }
            BasicTextField(value, onValueChange, modifier = Modifier.weight(1f).let { m -> focusRequester?.let { m.focusRequester(it) } ?: m }.onFocusChanged { st -> if (st.isFocused) hadFocus = true else if (hadFocus) { hadFocus = false; onFocusLost?.invoke() } }, textStyle = style, singleLine = singleLine, minLines = minLines,
                cursorBrush = SolidColor(TeemoonColors.tint), keyboardOptions = options, keyboardActions = keyboardActions, enabled = enabled,
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                decorationBox = { inner -> Box { if (value.isEmpty()) Text(placeholder, style = style, color = placeholderColor); inner() } })
            trailing?.let { it() }
        }
        if (divider) InsetDivider()
    }
}

/**
 * [InsetField] over a [TextFieldValue], for a field that opens with a selection (the rename sheet opens on the chat's
 * name, all selected). The same row, style, cursor and placeholder as the String field.
 */
@Composable
fun InsetField(
    value: androidx.compose.ui.text.input.TextFieldValue, onValueChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
    placeholder: String, modifier: Modifier = Modifier, keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default, focusRequester: FocusRequester? = null,
) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = TeemoonColors.label)
    Column(modifier.fillMaxWidth().keepsRowAboveKeyboard()) {
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(value, onValueChange, modifier = Modifier.weight(1f).let { m -> focusRequester?.let { m.focusRequester(it) } ?: m },
                textStyle = style, singleLine = true, cursorBrush = SolidColor(TeemoonColors.tint), keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                decorationBox = { inner -> Box { if (value.text.isEmpty()) Text(placeholder, style = style, color = TeemoonColors.secondaryLabel); inner() } })
        }
    }
}

// MARK: chips and controls

/**
 * A capsule chip. Filled chips carry the tint (the "on" state); resting chips sit on the secondary background;
 * the raised state is the tertiary background (Appearance.swift's fill-ladder note). Only [enabled]=false dims.
 */
/**
 * The chips that live IN the transcript — GenerationActivityChipView and SourceStackChipView: caption text at medium
 * weight, a caption2-sized glyph, 10 by 5 padding, a capsule fill — about 24pt tall. Not `Capsule`, which is the
 * composer's 32dp control (WebSearchChip's 14pt semibold) and read as "taller than iOS" under a reply (2026-09-17).
 */
@Composable
fun TranscriptChip(text: String, foreground: Color, background: Color, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, glyph: @Composable () -> Unit) {
    // THE component this whole layer exists for: it drew a 32dp composer Capsule
    // against iOS's 24pt chip, and the 32 was a Compose default nobody typed, so
    // no source-reading tool could see it. Here the resolved padding and type go
    // into the record whether or not anyone wrote them down.
    val chipStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
    LocalRenderRecorder.current?.row(
    kind = "transcriptChip", text = text,
    fontSize = chipStyle.fontSize, fontWeight = chipStyle.fontWeight,
    padding = RenderRecorder.Padding(top = 5.dp, leading = 10.dp, bottom = 5.dp, trailing = 10.dp))
    // GROWS TO FIT (1.2.2 chip fit): a label wider than the row wraps and the chip grows down with it. On one line the
    // chip is the capsule it always was; past one line its corners keep the one-line capsule's radius. A CircleShape on a
    // wrapped chip took half its HEIGHT as the radius, and the round ends cut the words at the corners ("preparing the
    // model for images… this happens once" at font scale 2.0 on a 320 dp screen; motion/ActivityChipFitTest).
    val oneLinePx = rememberTextMeasurer().measure("x", chipStyle).size.height + with(LocalDensity.current) { 10.dp.toPx() }
    val shape = remember(oneLinePx) { TranscriptChipShape(oneLinePx / 2f) }
    var m = modifier.clip(shape).background(background)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Row(m.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    glyph()
    // the label's "…" on the baseline, like a period (EllipsisText): iOS's chip (`.font(.caption)`, the system face)
    EllipsisText(text, style = chipStyle, color = foreground)
    }
}

/** [TranscriptChip]'s outline: a capsule up to [maxRadiusPx] (the one-line chip's half-height), a rounded rect beyond. */
internal class TranscriptChipShape(private val maxRadiusPx: Float) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        androidx.compose.ui.graphics.Outline.Rounded(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height,
            androidx.compose.ui.geometry.CornerRadius(minOf(size.height / 2f, maxRadiusPx))))
}

/**
 * A Text whose "…" sits on the baseline like a period in every face (ThemeFonts.drawnEllipsis): the themed body faces
 * centre their ellipsis the Japanese way (the maintainer 2026-12-09, "not at period height"). In those faces "…" is drawn as
 * three of the face's own periods; the semantics keep the words ("thinking…") and report the drawn text's layout.
 * Elsewhere it is a plain Text.
 */
@Composable
fun EllipsisText(text: String, style: androidx.compose.ui.text.TextStyle, color: Color, modifier: Modifier = Modifier) {
    val drawn = ThemeFonts.drawnEllipsis(text, style.fontFamily)
    if (drawn == text) { Text(text, style = style, color = color, modifier = modifier); return }
    val layout = remember { arrayOfNulls<androidx.compose.ui.text.TextLayoutResult>(1) }
    Text(drawn, style = style, color = color, onTextLayout = { layout[0] = it }, modifier = modifier.clearAndSetSemantics {
        this.text = androidx.compose.ui.text.AnnotatedString(text)
        getTextLayoutResult { out -> layout[0]?.let { out.add(it); true } ?: false }
    })
}

/** SF `globe` at caption2: a circle, its equator, and one meridian. An emoji globe was unreadable on the blue fill. */
@Composable
fun GlobeGlyph(color: Color, size: Dp = 12.dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height; val st = 1.2.dp.toPx(); val stroke = Stroke(st)
    val r = w / 2 - st / 2
    drawCircle(color, r, Offset(w / 2, h / 2), style = stroke)
    drawLine(color, Offset(w / 2 - r, h / 2), Offset(w / 2 + r, h / 2), st)
    drawOval(color, Offset(w / 2 - r * 0.45f, h / 2 - r), Size(r * 0.9f, r * 2), style = stroke)
}

/** SF `hourglass` at caption2: a cap and a base, and two bulbs meeting at the waist. */
@Composable
fun HourglassGlyph(color: Color, size: Dp = 12.dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height; val st = 1.2.dp.toPx()
    val l = w * 0.24f; val r = w * 0.76f; val top = h * 0.1f; val bot = h * 0.9f
    drawLine(color, Offset(w * 0.16f, top), Offset(w * 0.84f, top), st, cap = StrokeCap.Round)
    drawLine(color, Offset(w * 0.16f, bot), Offset(w * 0.84f, bot), st, cap = StrokeCap.Round)
    val p = Path()
    p.moveTo(l, top); p.lineTo(r, top); p.quadraticTo(r, h * 0.38f, w / 2, h / 2); p.quadraticTo(l, h * 0.38f, l, top)
    p.moveTo(l, bot); p.lineTo(r, bot); p.quadraticTo(r, h * 0.62f, w / 2, h / 2); p.quadraticTo(l, h * 0.62f, l, bot)
    drawPath(p, color, style = Stroke(st, join = StrokeJoin.Round))
}

/** SF `sparkles` at caption2: one four-point star, a smaller one at its shoulder. */
@Composable
fun SparklesGlyph(color: Color, size: Dp = 12.dp) = Canvas(Modifier.size(size)) {
    fun star(cx: Float, cy: Float, r: Float) {
        val p = Path()
        p.moveTo(cx, cy - r); p.quadraticTo(cx, cy, cx + r, cy); p.quadraticTo(cx, cy, cx, cy + r); p.quadraticTo(cx, cy, cx - r, cy); p.quadraticTo(cx, cy, cx, cy - r); p.close()
        drawPath(p, color)
    }
    val w = this.size.width; val h = this.size.height
    star(w * 0.42f, h * 0.58f, w * 0.42f); star(w * 0.78f, h * 0.24f, w * 0.2f)
}

@Composable
fun Capsule(
    text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, tint: Color = TeemoonColors.label, filled: Boolean = false, raised: Boolean = false,
    enabled: Boolean = true, glyph: ImageVector? = null, glyphText: String? = null, background: Color? = null, outlined: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    /** false: the glyph alone (the composer's chips at accessibility sizes); the label is still the content description. */
    labelShown: Boolean = true,
    /** The composer's row takes 34 tall and 14 at the sides (COMPOSER_PANEL.md (iOS v1.3.0)); elsewhere 32 and 12. */
    height: androidx.compose.ui.unit.Dp = 32.dp,
    sidePadding: androidx.compose.ui.unit.Dp = 12.dp,
    /**
     * A chip in the composer's panel that is on ([raised]) or off, iOS WebSearchChip's plates. Dark: off is the panel's own rung, on the lifted
     * one, a hairline round both; light: the hairline pill, on with its faint fill. It was one plate for both in the dark (2026-12-27).
     */
    panelToggle: Boolean = false,
) {
    // Raised: the tertiary background in the dark (the lightest rung of that ladder); in the light that rung is white,
    // the same as the chat's ground, so the system fill stands in.
    val bg = background ?: when { filled -> tint; raised -> if (TeemoonColors.palette.dark) TeemoonColors.tertiaryBackground else TeemoonColors.fill; else -> TeemoonColors.secondaryBackground }
    // light (Lift): a composer chip (raised, or a panel toggle) is a transparent hairline pill; raised = selected
    val lightChipped = LocalLightStyle.current != null && !filled && (raised || panelToggle || background == TeemoonColors.panelChip)
    // Disabled: the label and glyph in the secondary ink (1.2.0, pm 2026-11-29: text is never the tertiary tier), then the
    // whole chip at 40% (WebSearchChip's `.disabled`). Material's 38% content alpha alone read four times brighter than iOS.
    val fg = if (filled) TintFill.ink(TeemoonColors.palette, tint) else if (enabled) tint else TeemoonColors.secondaryLabel
    val alpha = if (enabled) 1f else 0.4f
    // the glyph alone is a circle the row's height, as "+" (COMPOSER_PANEL.md (iOS v1.3.0): "web goes icon-only (34)")
    val circle = !labelShown && leading == null && glyphText == null
    val sized = if (circle) modifier.size(height) else modifier.height(height)
    var m = if (lightChipped) sized.lightChip(raised)!!.alpha(alpha) else sized.clip(CircleShape).background(bg.copy(alpha = bg.alpha * alpha))
    if (outlined) m = m.border(1.dp, TeemoonColors.separator, CircleShape)
    // iOS strokes 0.5 pt of the separator at 65% in every state: with no state filled, an edge on one alone reads as a fault
    if (panelToggle && !lightChipped) m = m.border(0.5.dp, TeemoonColors.separator.copy(alpha = 0.65f * alpha), CircleShape)
    if (onClick != null && enabled) m = m.clickable(onClick = onClick)
    if (!labelShown) m = m.semantics { contentDescription = text }
    Row(if (circle) m else m.padding(horizontal = sidePadding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (circle) Arrangement.Center else Arrangement.spacedBy(6.dp)) {
        leading?.invoke()
        glyph?.let { g -> val lg = lightGlyphFor(g)
            if (lg != null) LightGlyph(lg, fg.copy(alpha = alpha), 15.dp) else Icon(g, null, tint = fg.copy(alpha = alpha), modifier = Modifier.size(15.dp)) }
        glyphText?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = fg.copy(alpha = alpha)) }
        if (labelShown) Text(text, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = fg.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The full-width filled action ("download · 2.4 gb", "add", "send anyway"). */
@Composable
fun PrimaryPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = TeemoonColors.tintFill, glyph: (@Composable () -> Unit)? = null,
    /** Null: the ink on the fill ([TintFill.ink]: black on accent.fill where white is under 4.5:1). Set for a FIXED fill. */
    labelColor: Color? = null, height: Dp = 48.dp,
    /** Draws [text] itself (a count that rolls); the pill still reads as [text]. */
    label: (@Composable (style: TextStyle, color: Color) -> Unit)? = null) {
    val pillStyle = MaterialTheme.typography.titleMedium
    LocalRenderRecorder.current?.row(
        kind = "primaryPill", text = text,
        fontSize = pillStyle.fontSize, fontWeight = pillStyle.fontWeight,
        color = if (tint == TeemoonColors.tintFill) "tint" else "custom")
    Box(modifier.fillMaxWidth().heightIn(min = height).clip(CircleShape).background(tint.copy(alpha = if (enabled) 1f else 0.4f)).themeRim(CircleShape, enabled && tint == TeemoonColors.tintFill).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            glyph?.invoke()
            // the label is the ink on the fill (1.2.0): it was the page ground, which is #F5F4F2 on light's #FF7A1A at 2.5:1
            val ink = labelColor ?: TintFill.ink(TeemoonColors.palette, tint)
            if (label != null) label(pillStyle, ink) else Text(text, style = pillStyle, color = ink, textAlign = if (LocalDensity.current.fontScale >= ComposerPanel.ACCESSIBILITY_SCALE) TextAlign.Center else null)
        }
    }
}

/** SF `arrow.down.circle` / `checkmark.circle` at label size: a stroked ring around the mark. */
@Composable
fun CircledMark(mark: String, color: Color, sizeDp: Dp = 20.dp) {
    Box(Modifier.size(sizeDp).border(1.5.dp, color, CircleShape), contentAlignment = Alignment.Center) {
        Text(mark, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = color)
    }
}

/** The all / phone / home / cloud picker. */
@Composable
fun SegmentedPicker(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val ls = LocalLightStyle.current
    // 36dp, growing with its labels: a fixed 36 clipped M PLUS Rounded's taller line at font 2.0 (the theme sweep, 2026-11-30)
    Row(modifier.fillMaxWidth().heightIn(min = 36.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min).let { it.lightChip(false) ?: it.clip(CircleShape).background(TeemoonColors.fill) }.padding(2.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            // the selected segment is UISegmentedControl's raised platter — #69696F over the #313136 track in dark, measured on
            // the tag's trust capture; the grouped card colour vanished against the elevated sheet's track
            val platter = if (TeemoonColors.palette.dark) TeemoonColors.palette.platter else Color.White
            Box(Modifier.weight(1f).fillMaxHeight().let { if (ls != null) (if (on) it.lightChip(true)!! else it) else it.clip(CircleShape).background(if (on) platter else Color.Transparent) }.clickable { onSelect(i) }, contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = TeemoonColors.label)
            }
        }
    }
}

/** The search pill at the foot of the chats list. */
@Composable
fun SearchPill(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "search",
    /**
     * Drawn between the glyph and the text: the chats list's active filter token (ChatFilterToken). With a token the placeholder is
     * not drawn (the token is the field's content, as iOS's search tokens are), and the pill grows past 48 when the token wraps at
     * the largest text; without one it is the 48 dp pill as before.
     */
    token: (@Composable RowScope.() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).floatingSurface(CircleShape, TeemoonColors.groupedCard).testTag("search.pill").padding(horizontal = 16.dp)
        .let { if (token != null) it.padding(vertical = 6.dp) else it }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Search, null, tint = TeemoonColors.secondaryLabel, modifier = Modifier.size(20.dp))
        token?.invoke(this)
        val style = MaterialTheme.typography.bodyLarge.copy(color = TeemoonColors.label)
        BasicTextField(value, onValueChange, modifier = Modifier.weight(1f).testTag("chats.search"), textStyle = style, singleLine = true, cursorBrush = SolidColor(TeemoonColors.tint),
            decorationBox = { inner -> Box { if (value.isEmpty() && token == null) Text(placeholder, style = style, color = TeemoonColors.secondaryLabel); inner() } })
    }
}

/**
 * The composer: a 24pt-radius pill on the secondary background, at least 48pt tall, the field growing to a few lines,
 * and the filled arrow.up.circle send button — a stop square while a reply streams. Send is dim until there is text.
 */
// approved: the maintainer 2026-11-30, in pm (an AskUserQuestion pick, "ask anything"; the planning notes ~174, pm aafa1a0)
/** The composer's placeholder: a hint, drawn in the theme's placeholder role (ThemeColors.placeholder). It was "message". */
const val COMPOSER_PLACEHOLDER = "ask anything"

/** The composer for a draft held as a plain String (the snapshots, the device tests): the same panel, the value read as given. */
@Composable
fun Composer(
    value: String, onValueChange: (String) -> Unit, streaming: Boolean, onSend: () -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier,
    placeholder: String = COMPOSER_PLACEHOLDER, canSend: Boolean = value.isNotBlank(),
    /** ContentView: the prompt takes focus when the current thread is empty (the keyboard rises with a new chat). */
    focusRequester: FocusRequester? = null,
    /**
     * IMAGES.md §4d: the "+" (null: none) — the attach sheet on a model that reads images, the filtered where sheet on
     * one that can't, tint on every model (IMAGES.md §4d) — and the picked images, each removable.
     */
    onAttach: (() -> Unit)? = null,
    images: List<androidx.compose.ui.graphics.ImageBitmap> = emptyList(),
    onRemoveImage: (Int) -> Unit = {},
    /** Photos on their way into the strip (ChatViewModel.draftPending): a placeholder tile each, with a small spinner. */
    pendingImages: Int = 0,
    /**
     * A paste that attaches images (ComposerPaste.images): the clip's type list, its items in order, and the data: URL its
     * text-only items make, which attaches after them (ComposerPaste.dataUrlBeside).
     */
    onPasteImages: ((mimeTypes: List<String>, items: List<ai.teemoon.app.imaging.ComposerPaste.Item>, dataUrl: String?) -> Unit)? = null,
    /** A paste whose text is one `data:` URL (IMAGES.md §4c): it is an image, never text. */
    onPasteDataUrl: ((String) -> Unit)? = null,
    /** The image / over-limit note: a caption inside the panel, under the strip, above the text (COMPOSER_PANEL.md). */
    note: String? = null,
    /** The bottom row's where chip and web chip, drawn icon-only at accessibility sizes (null: not shown). */
    whereChip: (@Composable (iconOnly: Boolean) -> Unit)? = null,
    webChip: (@Composable (iconOnly: Boolean) -> Unit)? = null,
    /** The where chip carries a status (downloading, waiting, not downloaded): the web chip goes icon-only to give it room. */
    whereStatus: Boolean = false,
    /** The narrowest screen (dp) where the where chip's words fit beside the web chip, while they must be whole ([ComposerPanel.whereNeeds]). */
    whereNeedsDp: Int = 0,
    /** The text's scroll (the 17s scroll with it); a snapshot sets a resting offset to show the top edge. */
    textScroll: androidx.compose.foundation.ScrollState = androidx.compose.foundation.rememberScrollState(),
) = Composer(draft = { value }, onValueChange = onValueChange, streaming = streaming, onSend = onSend, onStop = onStop, canSend = canSend, modifier = modifier,
    placeholder = placeholder, focusRequester = focusRequester, onAttach = onAttach, images = images, onRemoveImage = onRemoveImage, pendingImages = pendingImages,
    onPasteImages = onPasteImages, onPasteDataUrl = onPasteDataUrl, note = note, whereChip = whereChip, webChip = webChip, whereStatus = whereStatus, whereNeedsDp = whereNeedsDp, textScroll = textScroll)

@Composable
fun Composer(
    /**
     * The draft, as a READ (ChatScreen's `{ prompt }`), never a value: a String parameter changed on every key and re-ran
     * this whole panel — the strip's bookkeeping, the cap's measure, the bottom row, the text field from its top, four
     * effects — a frame after the field had drawn the key (Pixel 10 Pro 2026-11-29; ChatTypingRecomposeTest). Read only
     * inside the effects below, the field's own TextFieldState carries the keys and the panel composes nothing for them.
     */
    draft: () -> String, onValueChange: (String) -> Unit, streaming: Boolean, onSend: () -> Unit, onStop: () -> Unit, canSend: Boolean, modifier: Modifier = Modifier,
    placeholder: String = COMPOSER_PLACEHOLDER,
    /** ContentView: the prompt takes focus when the current thread is empty (the keyboard rises with a new chat). */
    focusRequester: FocusRequester? = null,
    /**
     * IMAGES.md §4d: the "+" (null: none) — the attach sheet on a model that reads images, the filtered where sheet on
     * one that can't, tint on every model (IMAGES.md §4d) — and the picked images, each removable.
     */
    onAttach: (() -> Unit)? = null,
    images: List<androidx.compose.ui.graphics.ImageBitmap> = emptyList(),
    onRemoveImage: (Int) -> Unit = {},
    /** Photos on their way into the strip (ChatViewModel.draftPending): a placeholder tile each, with a small spinner. */
    pendingImages: Int = 0,
    /**
     * A paste that attaches images (ComposerPaste.images): the clip's type list, its items in order, and the data: URL its
     * text-only items make, which attaches after them (ComposerPaste.dataUrlBeside).
     */
    onPasteImages: ((mimeTypes: List<String>, items: List<ai.teemoon.app.imaging.ComposerPaste.Item>, dataUrl: String?) -> Unit)? = null,
    /** A paste whose text is one `data:` URL (IMAGES.md §4c): it is an image, never text. */
    onPasteDataUrl: ((String) -> Unit)? = null,
    /** The image / over-limit note: a caption inside the panel, under the strip, above the text (COMPOSER_PANEL.md). */
    note: String? = null,
    /** The bottom row's where chip and web chip, drawn icon-only at accessibility sizes (null: not shown). */
    whereChip: (@Composable (iconOnly: Boolean) -> Unit)? = null,
    webChip: (@Composable (iconOnly: Boolean) -> Unit)? = null,
    /** The where chip carries a status (downloading, waiting, not downloaded): the web chip goes icon-only to give it room. */
    whereStatus: Boolean = false,
    /** The narrowest screen (dp) where the where chip's words fit beside the web chip, while they must be whole ([ComposerPanel.whereNeeds]). */
    whereNeedsDp: Int = 0,
    /** The text's scroll (the 17s scroll with it); a snapshot sets a resting offset to show the top edge. */
    textScroll: androidx.compose.foundation.ScrollState = androidx.compose.foundation.rememberScrollState(),
    /**
     * The wide layout only (0 on a phone): the room kept over the composer for the bar and the chat. A message grows to its lines' cap or to this
     * ([ComposerPanel.linesThatFit]), then scrolls inside with the cursor's line in view.
     */
    keptAbove: Dp = 0.dp,
) {
    // One panel (teemoon-ios docs/COMPOSER_PANEL.md (iOS, not in its public tree); the maintainer 2026-11-12, "One panel, in 1.1.0"): the
    // photos strip, the note, the text, then one bottom row — "+" · where chip · web chip … send/stop. Nothing floats
    // beside or above it (it replaces dbf25b36's "+" outside and the chip row above).
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val iconOnly = ComposerPanel.iconOnlyChips(fontScale)
    // light (Lift): the panel floats, white with the 10dp shadow and the hairline; dark draws as it always has
    // the theme's corner (ThemeShape.panelRadius, the default's PANEL_RADIUS) and its outline where it has one
    val panelShape = ContinuousCornerShape(drawnShape().panelRadius)
    Column((if (LocalLightStyle.current != null) modifier.fillMaxWidth().floatingSurface(panelShape, Color.Transparent)
        else modifier.fillMaxWidth().clip(panelShape).background(when {   // glass over the ground (ComposerGlass: iOS's dark glass as an iPhone draws it); opaque in the fade
            LocalEdgeMode.current != EdgeMode.BLUR -> TeemoonColors.secondaryBackground
            LocalPanelGlass.current -> ComposerGlass.fill(TeemoonColors.palette.background).copy(alpha = ChatGlassFade.PANEL_FILL.toFloat())
            else -> TeemoonColors.secondaryBackground.copy(alpha = ChatGlassFade.PANEL_FILL.toFloat())
        })
        .border(ComposerSpacing.PANEL_EDGE, TeemoonColors.separator, panelShape)).themeOutline(panelShape)
        .semantics { isTraversalGroup = true }.testTag("chat.composerPanel")) {
    // IMAGES.md §4d: 64dp thumbnails with 14dp corners. A new one scales from 0.6 to 1 while it fades in; the x takes one
    // away by the reverse (to 0.6, fading) while the ones after it slide over — the width shrinking with it — all on one
    // spring (teemoon-ios d14c703a: duration 0.35 s, bounce 0.3 → damping 0.7, stiffness (2π/0.35)²). The last one leaving
    // folds the strip in the same motion, the composer's height with it. A send takes the photos on its frame and only the height closes, with the keyboard. Thumbnails here
    // when the composer first draws (a restored draft, a snapshot) don't grow. Each is known by its bitmap, never its
    // position (ComposerThumbs): an x mid-animation acts on its own image at once. Remove animations: all instant.
    // ComposerSpacing's air above and 24dp after, so the remove circle riding past a corner isn't clipped.
    val keys = images.map(System::identityHashCode)
    val firstThumbs = remember { keys.toSet() }
    // the bitmaps by key, kept while one is leaving: it has gone from [images] by then
    val bitmaps = remember { HashMap<Int, androidx.compose.ui.graphics.ImageBitmap>() }
    images.forEach { bitmaps[System.identityHashCode(it)] = it }
    var xed by remember { mutableStateOf(emptySet<Int>()) }
    val shownBefore = remember { arrayOf(emptyList<ai.teemoon.app.imaging.ComposerThumbs.Shown>()) }
    val shown = ai.teemoon.app.imaging.ComposerThumbs.next(shownBefore[0], keys, xed).also { shownBefore[0] = it }
    // A photo that lands where its placeholder tile was takes the tile's place by fading in over it (the maintainer 2026-11-14,
    // "so fade"): no grow, no scale from 0.6 — the tile already held the space. Counted as the tiles that went in the
    // same composition the new keys came.
    val tileTrack = remember { arrayOf(keys.toSet(), pendingImages) }
    val fromTile = remember { mutableSetOf<Int>() }
    var replacedNow = 0
    // the placeholder tiles, each [id, leaving]: plain state read once per composition; a tile's fade-out ending bumps tileTick
    val tiles = remember { mutableListOf<IntArray>() }
    val tileSeq = remember { intArrayOf(0) }
    // tiles there when the composer first draws (a share's chat opening with its photos still being read) are simply
    // there, as first thumbnails don't grow; only later ones fade in
    val firstTiles = remember { pendingImages }
    var tileTick by remember { mutableStateOf(0) }
    run {
        val replaced = ((tileTrack[1] as Int) - pendingImages).coerceAtLeast(0)
        @Suppress("UNCHECKED_CAST") val before = tileTrack[0] as Set<Int>
        val landed = keys.filter { it !in before }.take(replaced)
        fromTile += landed; replacedNow = landed.size
        fromTile.retainAll(keys.toSet())
        tileTrack[0] = keys.toSet(); tileTrack[1] = pendingImages
    }
    // a send takes every image at once (the maintainer 2026-11-13, "Ios way"): from that frame the strip draws nothing, as the text
    // goes; the row it had keeps its place so the panel's height closes on the keyboard's frames
    val lastRow = remember { arrayOf(emptyList<ai.teemoon.app.imaging.ComposerThumbs.Shown>()) }
    val sent = ai.teemoon.app.imaging.ComposerThumbs.sent(shown, lastRow[0])
    val drawn = ai.teemoon.app.imaging.ComposerThumbs.drawn(shown, lastRow[0]).also { if (shown.isNotEmpty()) lastRow[0] = shown }
    bitmaps.keys.retainAll(drawn.map { it.key }.toSet())
    val latestKeys by androidx.compose.runtime.rememberUpdatedState(keys)
    val motion = Motion.playful<Float>()
    // sizes never bounce (motion-pass item 3: the panel overshot its rest by 3.7 dp and crept back); only a
    // thumbnail's scale keeps the playful spring
    val sizeMotion = Motion.spatial<androidx.compose.ui.unit.IntSize>()
    // the space closes on the thumbnails' spring, which ends with the keyboard (SendMotionTest: both settle ~345 ms after
    // the tap); the last x-ed one also fades as it folds, a send's photos are gone already
    androidx.compose.animation.AnimatedVisibility(visible = keys.isNotEmpty() || pendingImages > 0,
        enter = androidx.compose.animation.expandVertically(sizeMotion) + androidx.compose.animation.fadeIn(Motion.fadeIn()),
        exit = androidx.compose.animation.shrinkVertically(sizeMotion) + (if (sent) androidx.compose.animation.ExitTransition.None else androidx.compose.animation.fadeOut(Motion.fadeOut()))) {
        androidx.compose.runtime.SideEffect { ComposerTrace.stripDrawn = if (sent) 0 else drawn.size }
        androidx.compose.runtime.DisposableEffect(Unit) { onDispose { ComposerTrace.stripDrawn = 0 } }
        Row(Modifier.graphicsLayer { alpha = if (sent) 0f else 1f }.testTag("chat.strip").semantics { traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.STRIP); motionAlpha = if (sent) 0f else 1f }.horizontalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(start = ComposerSpacing.THUMBS_START, end = 24.dp - ComposerSpacing.THUMB_GAP, top = ComposerSpacing.THUMBS_TOP)) {
            for (s in drawn) androidx.compose.runtime.key(s.key) {
                val img = bitmaps[s.key]
                val state = remember { androidx.compose.animation.core.MutableTransitionState(s.key in firstThumbs) }
                state.targetState = !s.leaving
                if (s.leaving && state.isIdle && !state.currentState) androidx.compose.runtime.LaunchedEffect(s.key) { xed = xed - s.key }
                val tile = s.key in fromTile
                if (img != null) androidx.compose.animation.AnimatedVisibility(state,
                    enter = if (tile) androidx.compose.animation.EnterTransition.None else androidx.compose.animation.scaleIn(motion, initialScale = 0.6f) + androidx.compose.animation.fadeIn(Motion.fadeIn()) +
                        androidx.compose.animation.expandHorizontally(sizeMotion, clip = false),
                    exit = androidx.compose.animation.scaleOut(motion, targetScale = 0.6f) + androidx.compose.animation.fadeOut(Motion.fadeOut()) +
                        androidx.compose.animation.shrinkHorizontally(sizeMotion, clip = false)) {
                    // the gap after each thumbnail travels with it, so it closes with the slide, not after
                    // from a tile: the photo fades in over the tile's fill, Motion's short fade; otherwise the scale-in above
                    val fade by transition.animateFloat({ Motion.fadeIn() }, label = "tile-fade") { if (!tile || it == androidx.compose.animation.EnterExitState.Visible) 1f else 0f }
                    Box(Modifier.padding(end = ComposerSpacing.THUMB_GAP)) {
                        // the whole cell fades, its x with it (iOS fades the cell; the design review of d64e430f found the x
                        // drawn at full strength over a bare tile); the tile's fill shows under it while it does
                        Box(Modifier.size(64.dp).then(if (tile && fade < 1f) Modifier.clip(ContinuousCornerShape(14.dp)).background(TeemoonColors.fill) else Modifier)) {
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade }.testTag("chat.image").semantics { motionAlpha = fade }) {
                            androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(ContinuousCornerShape(14.dp)))
                            // the 48dp target's centre sits on the circle's: 20dp right of and 20dp above the TopEnd-aligned box's
                            ImageRemoveButton({ ai.teemoon.app.imaging.ComposerThumbs.indexOf(latestKeys, s.key)?.let { i -> xed = xed + s.key; onRemoveImage(i) } },
                                Modifier.align(Alignment.TopEnd).offset(x = 20.dp, y = (-20).dp).semantics { motionAlpha = fade })
                        }
                        }
                    }
                }
            }
            // a photo on its way: its placeholder, where the photo will land (the maintainer 2026-11-14, the approved prototype: 64 dp,
            // the thumbnail's 14 dp corners, a small grey spinner). It fades in, and a failed read fades it out (iOS; the
            // design review of d64e430f); one its photo lands on goes at once, the photo fading in over its fill.
            run {
                val live = tiles.filter { it[1] == 0 }
                if (pendingImages > live.size) repeat(pendingImages - live.size) { tiles += intArrayOf(tileSeq[0]++, 0) }
                else if (pendingImages < live.size) {
                    val gone = live.size - pendingImages
                    val swapped = minOf(replacedNow, gone)
                    live.take(swapped).forEach { tiles.remove(it) }
                    live.drop(swapped).take(gone - swapped).forEach { it[1] = 1 }
                }
            }
            @Suppress("UNUSED_EXPRESSION") tileTick
            for (t in tiles.toList()) androidx.compose.runtime.key("tile" + t[0]) {
                val st = remember { androidx.compose.animation.core.MutableTransitionState(t[0] < firstTiles) }
                st.targetState = t[1] == 0
                if (t[1] == 1 && st.isIdle && !st.currentState) androidx.compose.runtime.LaunchedEffect(Unit) { tiles.remove(t); tileTick++ }
                androidx.compose.animation.AnimatedVisibility(st, enter = androidx.compose.animation.fadeIn(Motion.fadeIn()), exit = androidx.compose.animation.fadeOut(Motion.fadeOut())) {
                    // what the fade draws, for the motion check: the same transition and specs as the fade above
                    val a by transition.animateFloat({ if (targetState == androidx.compose.animation.EnterExitState.Visible) Motion.fadeIn() else Motion.fadeOut() }, label = "tile") {
                        if (it == androidx.compose.animation.EnterExitState.Visible) 1f else 0f
                    }
                    Box(Modifier.padding(end = ComposerSpacing.THUMB_GAP)) {
                        Box(Modifier.size(64.dp).clip(ContinuousCornerShape(14.dp)).background(TeemoonColors.fill).testTag("chat.image.pending")
                            .semantics { contentDescription = "loading image"; motionAlpha = a }, contentAlignment = Alignment.Center) {
                            androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(20.dp), color = TeemoonColors.secondaryLabel, strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
    // the image / over-limit note: under the strip, above the text, never truncated
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel,
        modifier = Modifier.fillMaxWidth().padding(start = ComposerSpacing.FIELD_START, end = ComposerSpacing.FIELD_START, top = if (images.isEmpty() && pendingImages == 0) ComposerSpacing.THUMBS_TOP else ComposerSpacing.NOTE_UNDER_STRIP).testTag("chat.imageNote")) }
    val style = MaterialTheme.typography.bodyLarge.copy(color = TeemoonColors.label)
    // The top 17 scrolls WITH the text (UITextView's textContainerInset): a field that scrolled within its own bounds
    // stopped its text at a hard line 17 inside the panel and cut a glyph through there (pm, iOS's check-7 notes; iOS
    // had the same bug). Scrolled, the text now runs on under the panel's edge. The 17 to the row stays outside the
    // scroll, so the last line never sits on the chips, and the cap (the lines plus the top 17) shows whole lines.
    val capLines = ComposerPanel.maxLines(fontScale)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val capHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
        remember(style, capLines, fontScale) { measurer.measure("\n".repeat(capLines - 1), style).size.height }.toDp()
    } + ComposerSpacing.TEXT_TOP
    // send / stop, as a size: the card's 34
    val sendButton: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size ->
    val ls = LocalLightStyle.current
    // the send's ring (ThemeShape.send RINGED, the cute themes): the outline round the disc
    val ringed = LocalThemeAxes.current.shape.send == SendShape.RINGED
    // light (Lift): the send's looks — idle a quiet disc (the ink at 8%) with a grey arrow (no peach), ready the accent
    // fill under its ink (accent.fill: light orange is #FF7A1A under black, the maintainer's "C", pm 2026-11-29), stop an ink disc with a light square. The app goes from send straight to stop:
    // there is no "sending" look because there is no such state.
    if (ls != null && streaming) {
        Box(Modifier.size(size).clip(CircleShape).background(ls.stopFill).themeOutline(CircleShape, ringed).clickable(onClick = onStop).semantics { contentDescription = "stop"; traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.SEND) }.testTag("chat.stop"), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp).clip(ContinuousCornerShape(2.dp)).background(ls.stopGlyph))
        }
    } else if (ls != null) {
        Box(Modifier.size(size).clip(CircleShape).background(if (canSend) TeemoonColors.tintFill else ls.sendIdle).themeOutline(CircleShape, ringed).themeRim(CircleShape, canSend).clickable(enabled = canSend, onClick = onSend).semantics { traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.SEND) }.testTag("chat.send"), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, "send", tint = if (canSend) TintFill.ink(TeemoonColors.palette) else ls.sendIdleGlyph, modifier = Modifier.size(18.dp).rotate(-90f))
        }
    } else if (streaming) {
        // stop: a 34 circle filled secondary, the square in the label colour
        Box(Modifier.size(size).clip(CircleShape).background(TeemoonColors.fill).themeOutline(CircleShape, ringed).clickable(onClick = onStop).semantics { contentDescription = "stop"; traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.SEND) }.testTag("chat.stop"), contentAlignment = Alignment.Center) {
            Box(Modifier.size(11.dp).clip(ContinuousCornerShape(2.dp)).background(TeemoonColors.label))
        }
    } else {
        // send: a 34 circle filled with the accent, a white arrow; disabled, the accent fill at 30%
        val fill = if (canSend) TeemoonColors.tintFill else TeemoonColors.tintFill.copy(alpha = 0.3f)
        Box(Modifier.size(size).clip(CircleShape).background(fill).themeOutline(CircleShape, ringed).themeRim(CircleShape, canSend).clickable(enabled = canSend, onClick = onSend).semantics { traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.SEND) }.testTag("chat.send"), contentAlignment = Alignment.Center) {
            // arrow.up, not a chevron: ArrowForward turned a quarter turn (the core icon set has no ArrowUpward).
            Icon(Icons.AutoMirrored.Filled.ArrowForward, "send", tint = TintFill.ink(TeemoonColors.palette), modifier = Modifier.size(18.dp).rotate(-90f))
        }
    }
    }
    // The field holds a TextFieldState so a paste can bring images (contentReceiver works only there); the prompt
    // stays the caller's String. An outside change (a returned question, a send clearing it) keeps the caret where it
    // was, held inside the new text — what the String field did (ComposerPinTest), not a whole-text replace's end.
    // the first value read without observing it: a read here would make this body the draft's reader again
    val field = androidx.compose.runtime.saveable.rememberSaveable(saver = androidx.compose.foundation.text.input.TextFieldState.Saver) {
        androidx.compose.foundation.text.input.TextFieldState(androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation(draft))
    }
    val latestDraft by androidx.compose.runtime.rememberUpdatedState(draft)
    val latestChange by androidx.compose.runtime.rememberUpdatedState(onValueChange)
    // the text this field last handed out: the draft coming back as that is its own key's echo, never an outside
    // change — and never rewinds the field over a key typed since
    val handedOut = remember { arrayOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(field) {
        androidx.compose.runtime.snapshotFlow { latestDraft() }.collect { value ->
            if (value == handedOut[0]) return@collect
            if (field.text.toString() != value) field.edit {
                val was = selection
                replace(0, length, value)
                selection = androidx.compose.ui.text.TextRange(was.start.coerceAtMost(value.length), was.end.coerceAtMost(value.length))
            }
            handedOut[0] = value   // the field and the draft agree on it now
        }
    }
    androidx.compose.runtime.LaunchedEffect(field) {
        androidx.compose.runtime.snapshotFlow { field.text.toString() }.collect {
            val outside = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation(latestDraft)
            if (it != outside) { handedOut[0] = it; latestChange(it) }
        }
    }
    // the placeholder's one question of the text, asked as a derived state: its decorator re-runs when the field
    // empties or fills, not on every key
    val fieldEmpty by remember(field) { derivedStateOf { field.text.isEmpty() } }
    val fieldFocus = focusRequester ?: remember { androidx.compose.ui.focus.FocusRequester() }
    // the wide layout: a new height or width (the list sliding, a line more or less room) leaves the cursor's line in view, whole
    val laid = remember { arrayOfNulls<() -> androidx.compose.ui.text.TextLayoutResult?>(1) }
    val lineHeight = with(androidx.compose.ui.platform.LocalDensity.current) { remember(style, fontScale) { measurer.measure("x", style).size.height } }
    if (keptAbove > 0.dp) {
        val topPx = with(androidx.compose.ui.platform.LocalDensity.current) { ComposerSpacing.TEXT_TOP.roundToPx() }
        androidx.compose.runtime.LaunchedEffect(textScroll, topPx) {
            androidx.compose.runtime.snapshotFlow { textScroll.viewportSize to textScroll.maxValue }.collect { (seen, _) ->
                val text = laid[0]?.invoke() ?: return@collect
                val at = text.getCursorRect(field.selection.end.coerceIn(0, text.layoutInput.text.length))
                val foot = kotlin.math.ceil(at.bottom).toInt() + topPx; val head = if (at.top <= 0f) 0 else at.top.toInt() + topPx
                if (seen > 0 && foot > textScroll.value + seen) textScroll.scrollTo(foot - seen) else if (head < textScroll.value) textScroll.scrollTo(head)
            }
        }
    }
    // the text field: the card's column (its 17s, scrolling with the text)
    val textField: @Composable (Modifier, androidx.compose.ui.unit.Dp) -> Unit = { outer, top -> Column(outer.keepsAbove(keptAbove, lineHeight).heightIn(max = capHeight - ComposerSpacing.TEXT_TOP + top).verticalScroll(textScroll).padding(top = top)) {
        val paste = if (onPasteImages == null) Modifier else Modifier.contentReceiver { content ->
            val clip = content.clipEntry.clipData
            val items = (0 until clip.itemCount).map { clip.getItemAt(it) }
            val pasteItems = items.map { ai.teemoon.app.imaging.ComposerPaste.Item(it.uri?.toString(), it.text?.toString()) }
            val mimeTypes = clip.description.let { d -> (0 until d.mimeTypeCount).map { d.getMimeType(it) } }
            fun isImage(item: android.content.ClipData.Item) = ai.teemoon.app.imaging.ComposerPaste.Item(item.uri?.toString(), null).isImage
            // an image item's URL is not text (IMAGES.md §4c, Messages-like): the image items go to the composer and the
            // paste puts in no text — a URL item beside them neither (the maintainer 2026-11-09)
            if (ai.teemoon.app.imaging.ComposerPaste.images(mimeTypes, pasteItems).isNotEmpty()) {
                val dataUrl = ai.teemoon.app.imaging.ComposerPaste.dataUrlBeside(pasteItems)
                onPasteImages(mimeTypes, pasteItems, dataUrl)
                return@contentReceiver null
            }
            // a clip whose text is one data: URL never reaches the field (IMAGES.md §4c): the text, caret and selection
            // stay as they were, and the URL goes to the image intake
            if (onPasteDataUrl != null) ai.teemoon.app.imaging.ComposerPaste.dataUrl(items.map { it.text?.toString() }, items.map { it.uri?.toString() })
                ?.let { url -> onPasteDataUrl(url); return@contentReceiver null }
            if (!content.hasMediaType(androidx.compose.foundation.content.MediaType.Image)) return@contentReceiver content
            // text beside an image is text: an image item with no text never reaches the field as a URI, and nothing attaches
            content.consume { isImage(it) && it.text == null }
        }
        // The keyboard's action key is "send" (Android chat convention); a hardware return still breaks the line.
        BasicTextField(field, modifier = Modifier.fillMaxWidth().semantics { traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.TEXT) }.focusRequester(fieldFocus)
                .then(paste).testTag("chat.composer"), onTextLayout = { laid[0] = it },
            textStyle = style, lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(), cursorBrush = SolidColor(TeemoonColors.tint),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, capitalization = KeyboardCapitalization.Sentences),
            onKeyboardAction = { if (canSend && !streaming) onSend() },
            // the hint, not content: the theme's placeholder role in both modes (~3:1, dimmer than ink2; ThemeColors.placeholder)
            decorator = { inner -> Box { if (fieldEmpty) Text(placeholder, style = style, color = TeemoonColors.palette.placeholder, modifier = Modifier.testTag("composer.placeholder")); inner() } })
    }
    }
    textField(Modifier.fillMaxWidth().padding(start = ComposerSpacing.FIELD_START, end = ComposerSpacing.FIELD_START, bottom = ComposerSpacing.TEXT_TO_ROW), ComposerSpacing.TEXT_TOP)
    // the bottom row, pinned as the text grows: "+" · where chip · web chip … send / stop
    Row(Modifier.fillMaxWidth().padding(start = ComposerSpacing.ROW_EDGE, end = ComposerSpacing.ROW_EDGE, bottom = ComposerSpacing.ROW_EDGE),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ComposerSpacing.ROW_GAP)) {
        // "+" · where · web on the left, as wide as they need; only the where chip gives way (a spacer weighted beside it
        // took half the row and squeezed the model's name to "…")
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ComposerSpacing.ROW_GAP)) {
        // a 32dp glyph in a 48dp target (iOS 32 pt in 44 pt; Android's minimum target is 48dp), tint on every model (IMAGES.md §4d)
        // every row item 34 tall (COMPOSER_PANEL.md (iOS v1.3.0)); Compose widens a clickable under 48dp to the minimum touch
        // target on its own, so the hit area stays 48dp without spreading the row
        if (onAttach != null) Box(Modifier.size(ComposerSpacing.ROW_ITEM).let { it.lightChip(false) ?: it.clip(CircleShape).background(TeemoonColors.fill) }.clickable(onClick = onAttach)
            .semantics { contentDescription = ai.teemoon.app.imaging.ImageCopy.ATTACH; role = androidx.compose.ui.semantics.Role.Button; traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.ATTACH) }
            .testTag("chat.attach"), contentAlignment = Alignment.Center) {
            LightGlyph(lightGlyphFor(androidx.compose.material.icons.Icons.Filled.Add)!!, chromeTint(), 18.dp)
        }
        // the where chip takes what is left after the others, which never shrink (the spec's row budget)
        whereChip?.let { chip -> Box(Modifier.weight(1f, fill = false).semantics { traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.WHERE) }) { chip(iconOnly) } }
        webChip?.takeUnless { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < whereNeedsDp }?.let { chip -> Box(Modifier.semantics { traversalIndex = ComposerPanel.traversal(ComposerPanel.Item.WEB) }) { chip(ComposerPanel.webIconOnly(fontScale, whereStatus)) } }
        }
        sendButton(ComposerSpacing.ROW_ITEM)
    }
    }
}

/**
 * The text's height held so that [above] stays free over the composer, in whole lines ([ComposerPanel.linesThatFit]): the card's row is under it.
 * 0: a phone, whose message grows by its lines alone.
 */
private fun Modifier.keepsAbove(above: Dp, line: Int): Modifier = if (above <= 0.dp) this else layout { m, c ->
    val top = ComposerSpacing.TEXT_TOP.roundToPx()
    val room = c.maxHeight - (above + ComposerSpacing.ROW_ITEM + ComposerSpacing.ROW_EDGE).roundToPx() - top
    val max = if (!c.hasBoundedHeight) c.maxHeight else (top + ComposerPanel.linesThatFit(room, line) * line).coerceAtMost(c.maxHeight)
    val p = m.measure(c.copy(minHeight = minOf(c.minHeight, max), maxHeight = max))
    layout(p.width, p.height) { p.place(0, 0) }
}

/**
 * The composer's spacing around the attached images and the "+" (the mock's V18 stripStyle; the maintainer 2026-11-12,
 * "uneven" on the S44 builds, then "outside"): 16 from the card's top edge to the thumbnails', 8 from their bottom edge
 * to the field row; the "+" a circle beside the card (IMAGES.md §4d (iOS v1.3.0)). The Pixel measured 18, 8 and 9.5 before (ComposerSpacingTest).
 */
object ComposerSpacing {
    /** The panel: radius 30 and a 1dp hairline edge (COMPOSER_PANEL.md (iOS v1.3.0)). */
    val PANEL_RADIUS = 30.dp
    /** A hairline is one device pixel, as iOS's; 1dp would draw three on the Pixel. */
    val PANEL_EDGE = Dp.Hairline
    /** The panel's top edge to the thumbnails', 17 as to the text. The remove circle rides 8dp above a thumbnail's corner, inside it. */
    val THUMBS_TOP = 17.dp
    /** The image note under the strip (iOS: 6 pt); alone, it sits where the strip would, [THUMBS_TOP] from the panel's top. */
    val NOTE_UNDER_STRIP = 6.dp
    /** The text: 17 from the top (or the strip / note above it) and 17 down to the row. */
    val TEXT_TOP = 17.dp
    val TEXT_TO_ROW = 17.dp
    /** Every row item ("+", the chips, send, stop) is 34 tall; the chips have 14 at their sides. */
    val ROW_ITEM = 34.dp
    val CHIP_SIDE = 14.dp
    /** 8 between the row's items, and 8 from it to the panel's left, right and bottom edges. */
    val ROW_GAP = 8.dp
    val ROW_EDGE = 8.dp
    /** The panel's leading edge to the text and the note, and to the first thumbnail (IMAGES.md §4d (iOS v1.3.0)). */
    val FIELD_START = 16.dp
    val THUMBS_START = FIELD_START
    /** Between thumbnails, iOS's 8. */
    val THUMB_GAP = 8.dp
}
/**
 * The one-panel composer's rules (teemoon-ios docs/COMPOSER_PANEL.md (iOS, not in its public tree); the maintainer 2026-11-12): what the
 * bottom row carries, how tall the text grows, when the chips go icon-only, and the order TalkBack reads it in.
 */
object ComposerPanel {
    enum class Item { STRIP, TEXT, ATTACH, WHERE, WEB, SEND }

    /** Android's accessibility sizes start here (its 1.5× font step; iOS's AX sizes): chips go icon-only, the text 4 lines. */
    const val ACCESSIBILITY_SCALE = 1.5f

    /** "+" · where · web … send; the web chip hides when the selected model can't take tools (new on both apps). */
    fun bottomRow(modelTakesTools: Boolean): List<Item> = listOfNotNull(Item.ATTACH, Item.WHERE, Item.WEB.takeIf { modelTakesTools }, Item.SEND)

    /** The text grows to this many lines, then scrolls inside with the caret kept visible. */
    fun maxLines(fontScale: Float): Int = if (fontScale >= ACCESSIBILITY_SCALE) 4 else 6

    /** The wide layout: the chat kept in view over a message that grows, the keyboard up too; and the lines the message keeps whatever is left. */
    val CHAT_KEPT: Dp = 120.dp
    const val LINES_MIN = 3
    /** Whole lines in [room] pixels, never under [LINES_MIN]; the cap ([maxLines]) is the caller's. */
    fun linesThatFit(room: Int, line: Int): Int = if (line <= 0) LINES_MIN else maxOf(LINES_MIN, room / line)

    /** At accessibility sizes the bottom row stays one row: the chips keep their glyphs and drop their words. */
    fun iconOnlyChips(fontScale: Float): Boolean = fontScale >= ACCESSIBILITY_SCALE

    /**
     * The web chip drops its word only at accessibility sizes and beside a where-chip status (download) — in light as in
     * dark. Light keeps iOS's web button, the magnifier and "web" (the maintainer 2026-11-25, after round 2b rendered a globe
     * alone): the where chip's `model · place` gives way instead ([fitNameAndPlace]).
     */
    fun webIconOnly(fontScale: Float, whereStatus: Boolean): Boolean = iconOnlyChips(fontScale) || whereStatus

    /**
     * The screen width under which the web chip steps aside, because the where chip has something that must be read whole (1.2.2;
     * "gemma…" was cut beside it on a 320 dp phone, the narrowest supported): "choose where" with nothing set up, a download's name
     * and percent, the check it ends in, and — longer — why a parked one waits. Nothing can be sent in any of them but the check's
     * moment. 0: the web chip stays, and a name gives way as ever.
     */
    fun whereNeeds(nothingSetUp: Boolean, downloading: Boolean, parked: Boolean, landed: Boolean): Int =
        if (parked) 400 else if (nothingSetUp || downloading || landed) 360 else 0

    /**
     * Light's chip name, cut tight (design review of 1.1.2 light: "gemma …" left a monospace space before the ellipsis):
     * [text] whole when it [fits]; otherwise the longest prefix of at least [floor] characters, its trailing spaces
     * dropped, with the ellipsis right after it. Under the floor it is the floor's prefix all the same (the chip's width
     * rule never draws it narrower).
     */
    fun tightCut(text: String, floor: Int = 4, fits: (String) -> Boolean): String {
        if (fits(text)) return text
        var n = text.length - 1
        while (n > floor && !fits(text.take(n).trimEnd() + "…")) n--
        return text.take(maxOf(n, minOf(floor, text.length))).trimEnd() + "…"
    }

    /**
     * The wide layout's chip name, cut in the middle (the 1.2.2 visual QA sweep, the maintainer's call 2026-12-19): [text]
     * whole when it [fits]; otherwise the most characters that fit as a head, "…" and a tail, the tail given the odd one
     * because the suffix is what tells models apart ("GLM-5.1-FP8" and "GLM-5.1-FP4"; "…-flash" and "…-pro"). An end cut
     * there read "GLM-5.…": the version's own "." hung before the ellipsis like a stray. Never under [floor] characters
     * kept (two each side), as [tightCut]'s floor; the chip's width rule never draws it narrower.
     */
    fun middleCut(text: String, floor: Int = 4, fits: (String) -> Boolean): String {
        if (fits(text)) return text
        // the joints drop a space or a separator, so no "." or "-" hangs beside the ellipsis
        val joint = charArrayOf(' ', '.', '-', '_', ':', '/')
        fun cut(n: Int): String { val tail = (n + 1) / 2; return text.take(n - tail).trimEnd(*joint) + "…" + text.takeLast(tail).trimStart(*joint) }
        var n = text.length - 1
        while (n > floor && !fits(cut(n))) n--
        return cut(maxOf(n, minOf(floor, text.length)))
    }

    /**
     * Light's where chip reads `model · place` (Lift, round 2b NOTES.md "Production work"). The place is drawn WHOLE or
     * not at all, its " · " with it: never cut (pm 2026-12-01: "gemma 4 e2b · on thi…" must never appear — a place cut
     * mid-word reads as broken, and the locality glyph already says where; the design review of 1.1.2 light said the same
     * of "on…"). With the place gone, the model shortens to its floor (4 characters and an ellipsis). At accessibility
     * sizes the chip is the glyph alone ([iconOnlyChips]) and none of this applies; a status (download, "not
     * downloaded") replaces the place.
     *
     * All widths are pixels: [available] is what the row leaves the name and place, [model] / [place] their whole widths,
     * [modelFloor] the model's floor. Returns the widths to draw them at; a place of 0 is not drawn.
     */
    data class NameFit(val model: Int, val place: Int)
    fun fitNameAndPlace(available: Int, model: Int, modelFloor: Int, place: Int): NameFit {
        val room = available.coerceAtLeast(0)
        if (place > 0 && model + place <= room) return NameFit(model, place)
        // no place, or no room for the whole place: the model alone, shortening to its floor and never below it
        return NameFit(model.coerceAtMost(room).coerceAtLeast(minOf(model, modelFloor)), 0)
    }

    /**
     * A download's progress cut to give the name its room: whole when it [fits]; else [middleCut] with the tail holding the
     * whole last word, the number ("dow…37%"); at its narrowest "…" and that word alone ("…37%"), the number being what
     * says whether to wait.
     */
    fun statusCut(text: String, fits: (String) -> Boolean): String {
        if (fits(text)) return text
        val last = text.takeLastWhile { !it.isWhitespace() }
        val joint = charArrayOf(' ', '.', '-', '_', ':', '/')
        // the most characters that fit, split as the middle cut splits them, the tail never shorter than the number
        for (n in text.length - 1 downTo last.length) {
            val tail = maxOf((n + 1) / 2, last.length)
            val cut = text.take(n - tail).trimEnd(*joint) + "…" + text.takeLast(tail).trimStart(*joint)
            if (fits(cut)) return cut
        }
        return "…$last"
    }

    /**
     * A download's name and progress in the where chip (1.2.2 visual QA, the maintainer's call 2026-12-19): the name keeps
     * priority. [available] is what the row leaves the two (the " · " and its gaps already taken off), [model] / [status]
     * their whole widths, [modelFloor] / [statusFloor] their floors. The name is whole while the progress keeps its floor,
     * and the progress takes what is left (cut in the middle, its number kept); short of that, the progress keeps its
     * floor and the name gives way, never under its own. Returns the widths ([NameFit.place] is the progress's).
     */
    fun fitNameAndStatus(available: Int, model: Int, modelFloor: Int, status: Int, statusFloor: Int): NameFit {
        val room = available.coerceAtLeast(0)
        if (model + status <= room) return NameFit(model, status)
        if (model + statusFloor <= room) return NameFit(model, room - model)
        return NameFit((room - statusFloor).coerceAtMost(model).coerceAtLeast(minOf(model, modelFloor)), statusFloor)
    }

    /** TalkBack: the strip's thumbnails (each with its x), then the text, "+", where, web, send (or stop). */
    val readingOrder = listOf(Item.STRIP, Item.TEXT, Item.ATTACH, Item.WHERE, Item.WEB, Item.SEND)
    fun traversal(item: Item): Float = readingOrder.indexOf(item).toFloat()
}


/** The check that marks the equipped row. */
@Composable
fun SelectedCheck() = Icon(Icons.Filled.Check, "selected", tint = TeemoonColors.label, modifier = Modifier.size(18.dp))

/** A 12pt panel: debug cards, tool output, errors. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(ContinuousCornerShape(12.dp)).background(TeemoonColors.secondaryBackground), content = content)
}

/** WhereRow's e2ee tag: a small green capsule with a shield. Semantic green — the same one the trust chip uses. */
@Composable
fun E2EETag() {
    Row(Modifier.clip(CircleShape).background(TeemoonColors.verified.copy(alpha = 0.18f)).padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(Icons.Filled.Lock, null, tint = TeemoonColors.verified, modifier = Modifier.size(10.dp))
        // the word in the ink, the lock in the green: green text on its own 18% tint read 3.4-4.4:1 on the rendered pixels
        // (the sheet-contrast sweep, 2026-11-30, every theme); the ink reads on the tint in every theme and mode
        Text("e2ee", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.label)
    }
}

/**
 * The empty transcript's moon (ConversationView / MoonPhase): today's phase, drawn in the tertiary label
 * colour at 56pt — a quiet mark, not an illustration. Phase 0 is new, 4 is full; the lit limb is a half disc
 * plus an ellipse whose width follows the phase.
 */
/**
 * The day the empty transcript's moon is drawn for: null is today. A screenshot test pins it, because the phase
 * follows the real calendar and a golden recorded on one day stopped matching a few days later (ShareInSnapshotTest,
 * recorded 2026-11-14, every one red on near-import on 2026-11-19 once the phase reached waxing gibbous).
 */
val LocalMoonDate = androidx.compose.runtime.staticCompositionLocalOf<java.time.LocalDate?> { null }

@Composable
fun MoonGlyph(phase: Int = MoonPhase.index(screenshotSeam(LocalMoonDate.current) ?: java.time.LocalDate.now()), modifier: Modifier = Modifier) {
    // ChatView: `moonphase.*` at 32×32 in `.quaternary` (quaternaryLabel ≈ 18% of the label colour) — a mark, not a
    // picture. It was 56dp in tertiaryLabel here, three times the ink of the iOS one, until the captures were measured.
    // light (Lift): the lit side is the light one — white, the unlit a faint ink, the disc ringed by the hairline; the
    // dark recipe drawn on a light ground read inverted and heavy (design review of 1.1.2 light)
    val ls = LocalLightStyle.current
    val lit = if (ls != null) Color.White else TeemoonColors.label.copy(alpha = 0.18f)
    val dim = if (ls != null) TeemoonColors.label.copy(alpha = 0.08f).compositeOver(TeemoonColors.background) else TeemoonColors.label.copy(alpha = 0.06f)
    Canvas(modifier.size(32.dp)) {
        val r = size.minDimension / 2; val c = Offset(size.width / 2, size.height / 2)
        drawCircle(dim, r, c)
        if (phase != 0) {
            val waxing = phase in 1..4
            val f = cos(Math.PI * phase / 4.0).toFloat()   // +1 new … -1 full, the terminator's ellipse half-width as a fraction of r
            val litRect = Rect(c.x - r, c.y - r, c.x + r, c.y + r)
            // the outer half on the lit side
            drawArc(lit, if (waxing) -90f else 90f, 180f, true, topLeft = litRect.topLeft, size = litRect.size)
            // the terminator: an ellipse of half-width |f|·r, lit when the phase is past the quarter, dark before it
            val w = abs(f) * r
            val ell = Rect(c.x - w, c.y - r, c.x + w, c.y + r)
            drawOval(if (f < 0) lit else dim, topLeft = ell.topLeft, size = ell.size)
        }
        if (ls != null) drawCircle(ls.hairlineStrong, r - ls.hairlineWidth.toPx() / 2, c, style = Stroke(ls.hairlineWidth.toPx()))
    }
}

/** What the composer asks the root to present as the attach sheet (IMAGES.md §4d). */
data class AttachSheetRequest(
    /** Left to right (ImageCopy.attachSheet). */
    val buttons: List<String>,
    /** "up to {n} images per message" when the composer is full: shown here, and the buttons don't act. */
    val fullNote: String?,
    /** A button's action, run once the sheet is dismissed — never a presentation over the sheet. */
    val act: (String) -> Unit,
    /** On a model that can't see images: "<model> can't see images." at the top (IMAGES.md §4d, 5722f76d). */
    val cantSee: String? = null,
    /** "choose an image-capable model", run once the sheet is dismissed: the where sheet, filtered. */
    val chooseModel: () -> Unit = {},
)

/** The root's presenter for the attach sheet, as for the sources sheet; null in a preview or a test with no root. */
val LocalAttachPresenter = androidx.compose.runtime.staticCompositionLocalOf<((AttachSheetRequest) -> Unit)?> { null }

/** The attach sheet's resting top: its content's natural height, about half a phone screen. */
fun attachSheetTops(screenHeightDp: Float): List<Float> = listOf((1f - 300f / screenHeightDp).coerceIn(SheetDetents.MEDIUM, 0.8f))

/**
 * The attach sheet (IMAGES.md §4d, the image-flow mock Version 18): two big buttons side by side, 112dp tall (taller
 * when the largest text wraps a label, never cut) with 22dp corners, the glyph top-left and the semibold label bottom-left — take photo, choose photos — and the footnote under
 * them. [onDismiss] closes the sheet before the button's action runs, so cancel in the camera or picker returns to the
 * composer, not to the sheet.
 */
@Composable
fun AttachSheet(request: AttachSheetRequest, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // a model that can't see images: say so, and offer one that can — take photo and choose photos still attach
        request.cantSee?.let { line ->
            Text(line, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, modifier = Modifier.testTag("chat.attachSheet.cantSee"))
            Text(ai.teemoon.app.imaging.CantSeeRoute.CHOOSE, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.tint,
                modifier = Modifier.fillMaxWidth().clip(ContinuousCornerShape(12.dp)).clickable { onDismiss(); request.chooseModel() }
                    .heightIn(min = 44.dp).wrapContentHeight(Alignment.CenterVertically).semantics { role = androidx.compose.ui.semantics.Role.Button }
                    .testTag("chat.attachSheet.chooseModel"))
        }
        request.fullNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, modifier = Modifier.testTag("chat.attachSheet.note")) }
        // both buttons as tall as the taller one when a label wraps
        Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            request.buttons.forEach { label ->
                Column(Modifier.weight(1f).heightIn(min = 112.dp).fillMaxHeight().clip(ContinuousCornerShape(22.dp)).background(TeemoonColors.groupedCard)
                    .clickable(enabled = request.fullNote == null) { onDismiss(); request.act(label) }
                    .semantics(mergeDescendants = true) { role = androidx.compose.ui.semantics.Role.Button }
                    .padding(16.dp).testTag("chat.attachSheet.$label"), verticalArrangement = Arrangement.SpaceBetween) {
                    if (label == ai.teemoon.app.imaging.ImageCopy.TAKE_PHOTO) CameraGlyph(TeemoonColors.tint, 28.dp) else PhotoStackGlyph(TeemoonColors.tint, 28.dp)
                    Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label)
                }
            }
        }
        Text(ai.teemoon.app.imaging.ImageCopy.ATTACH_FOOTNOTE, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
        SheetScrollEnd(16.dp)
    }
}

/** SF `photo.on.rectangle`: a frame behind a photo (its frame, sun and hill). */
@Composable
private fun PhotoStackGlyph(tint: Color, sizeDp: Dp = 20.dp) = Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
    drawPath(Path().apply { moveTo(w * 0.28f, h * 0.22f); lineTo(w * 0.28f, h * 0.14f); lineTo(w * 0.94f, h * 0.14f); lineTo(w * 0.94f, h * 0.66f); lineTo(w * 0.86f, h * 0.66f) },
        tint, style = Stroke(s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawRoundRect(tint, Offset(w * 0.06f, h * 0.3f), Size(w * 0.72f, h * 0.56f), CornerRadius(w * 0.06f), style = Stroke(s))
    drawCircle(tint, w * 0.06f, Offset(w * 0.28f, h * 0.48f), style = Stroke(s))
    drawPath(Path().apply { moveTo(w * 0.78f, h * 0.76f); lineTo(w * 0.58f, h * 0.58f); lineTo(w * 0.26f, h * 0.86f) }, tint, style = Stroke(s, cap = StrokeCap.Round))
}

/** SF `camera`: the body with its viewfinder hump, and the lens. */
@Composable
private fun CameraGlyph(tint: Color, sizeDp: Dp = 20.dp) = Canvas(Modifier.size(sizeDp)) {
    val w = size.width; val h = size.height; val s = 1.6.dp.toPx()
    drawPath(Path().apply {
        moveTo(w * 0.1f, h * 0.32f); lineTo(w * 0.32f, h * 0.32f); lineTo(w * 0.4f, h * 0.2f); lineTo(w * 0.6f, h * 0.2f); lineTo(w * 0.68f, h * 0.32f)
        lineTo(w * 0.9f, h * 0.32f); lineTo(w * 0.9f, h * 0.82f); lineTo(w * 0.1f, h * 0.82f); close()
    }, tint, style = Stroke(s, join = StrokeJoin.Round))
    drawCircle(tint, w * 0.15f, Offset(w * 0.5f, h * 0.56f), style = Stroke(s))
}

/** ChatComposer's where chip: the locality glyph, the model in the label weight, the place in secondary, the up/down chevrons. */
@Composable
fun WhereChip(model: String?, place: String?, locality: WhereLocality?, onClick: (() -> Unit)?, modifier: Modifier = Modifier,
    /**
     * WhereChip.swift `progress`: the equipped model's download, drawn as a ring, the model's name and "61%" (1.2.2, the maintainer's
     * call, 2026-12-22; it was "downloading 61%", and the name was cut to make room). Finished, the ring is a green check for a
     * moment, then the chip is itself again.
     */
    progress: Double? = null,
    /** WhereChip.swift `progressLabel`: what to say instead of the percentage — "waiting for wi-fi" for a parked job (iOS). */
    progressLabel: String? = null,
    /** ChatView's chip Menu: a long press offers "model info" and "copy model id" (iOS). */
    onLongClick: (() -> Unit)? = null,
    /** WhereChip.swift `needsDownload`: equipped, named, and unable to answer — "not downloaded", in red, because this state BLOCKS. */
    needsDownload: Boolean = false,
    /** At accessibility sizes (COMPOSER_PANEL.md): the glyph and chevrons alone; the full label is the content description. */
    iconOnly: Boolean = false,
    /**
     * Developer mode's reasoning level, after the name in secondary text ("glm-5p3 low"; the maintainer 2026-11-13, ReasoningUi). Never
     * cut: the name gives way first, but in the wide row the level goes before the name does. A status (download) replaces it, and at accessibility sizes it is spoken, not drawn.
     */
    level: String? = null,
    /**
     * #35 V2 (G1): at regular width the chip draws the model's name only, so the field keeps the row; the place stays in the
     * content description, the where popover and the "who can read this?" inspector.
     */
    drawsPlace: Boolean = true,
    /**
     * The wide layout (1.2.2 visual QA, the maintainer's call 2026-12-19): a name that can't fit is cut in the middle
     * ([ComposerPanel.middleCut]), keeping the suffix that tells models apart, in every theme; the phone's card keeps its end cut.
     */
    cutsMiddle: Boolean = false,
    /** Told while the check of a finished download is up, so the row can make room for it. */
    onLanded: (Boolean) -> Unit = {},
) {
    // a setup with no model is named by its provider, which is the place too: said once
    @Suppress("NAME_SHADOWING") val place = place?.takeIf { !it.equals(model, ignoreCase = true) }
    val motion = Motion
    // WhereChip.swift: with nothing equipped the chip fills with `ML.accent` (the fixed orange, so the label is white
    // on it) under `arrow.triangle.branch` — the one moment the chip leaves the chrome and BECOMES the accent, because
    // it is the only thing on the screen that can move the user forward. Equipped, it sits on the resting plate.
    val unconfigured = model == null
    val arriving = remember { arrayOfNulls<String>(1) }
    val downloading = progress != null
    var landed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(model, downloading, needsDownload) {
        val was = arriving[0]
        arriving[0] = FirstRunMotion.chipArriving(was, model, downloading, needsDownload)
        if (FirstRunMotion.chipLanded(was, model, downloading, needsDownload)) { landed = was; onLanded(true); kotlinx.coroutines.delay(OnboardingMotion.LANDED_CHECK_MS) }
        landed = null; onLanded(false)
    }
    Announcer(landed?.let(FirstRunMotion::announceLanded))
    // equipped: a plain capsule on the tertiary fill, so it reads inside the composer's panel (COMPOSER_PANEL.md)
    var m = modifier.height(ComposerSpacing.ROW_ITEM).let { base -> (if (unconfigured) null else base.lightChip(false)) ?: base.clip(CircleShape).background(if (unconfigured) TeemoonColors.tintFill else TeemoonColors.panelChip) }
    // Tap still opens Where — switching models is what the chip is for and stays one tap; a long press gets the menu.
    if (onClick != null) m = if (onLongClick != null) m.combinedClickable(onClick = onClick, onLongClick = onLongClick) else m.clickable(onClick = onClick)
    m = m.semantics { contentDescription = listOfNotNull(model ?: "choose where", place?.lowercase(), level?.let { "${ai.teemoon.inference.ReasoningLevel.TITLE} $it" },
        progress?.let { progressLabel ?: "downloading ${(it * 100).toInt()}%" } ?: "not downloaded".takeIf { needsDownload }).joinToString(" · ") }
    // 14dp sides (COMPOSER_PANEL.md (iOS v1.3.0)'s table), 4dp between glyph, words and chevrons
    Row(m.padding(horizontal = ComposerSpacing.CHIP_SIDE), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // a status (downloading, waiting, not downloaded) drops the glyph at every width: only phone models download, so the
        // phone glyph says nothing the status doesn't, and the name needs the room (the maintainer, 2026-11-12, option a); the
        // content description keeps the place
        val status = !unconfigured && (progress != null || needsDownload)
        // a level drops it too (developer mode, the maintainer 2026-11-13): at 360dp the name lost 22dp to it and cut to "glm-5.3-…";
        // the place is in the content description and the where sheet
        if (unconfigured) BranchGlyph(TintFill.ink(TeemoonColors.palette))
        else if (progress != null) DownloadRing(progress)
        else if (landed != null || landedPreview()) GreenCheck(null, 14.dp, Modifier.testTag("chip.landed"))
        else if (!status && (level == null || iconOnly)) locality?.let { LocalityGlyph(it, tint = TeemoonColors.secondaryLabel) }

        // accessibility sizes: the glyph alone, or with a status the status alone — no name (COMPOSER_PANEL.md (iOS v1.3.0))
        if (iconOnly && status) {
            if (progress != null) { if (progressLabel == null) RollingText(percent(progress), MaterialTheme.typography.labelMedium, TeemoonColors.secondaryLabel) else Text(progressLabel, style = MaterialTheme.typography.labelMedium, color = TeemoonColors.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
            else Text("not downloaded", style = MaterialTheme.typography.labelMedium, color = TeemoonColors.red, maxLines = 1, softWrap = false)
        }
        if (!iconOnly) { if (model == null) Text("choose where", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = TintFill.ink(TeemoonColors.palette), maxLines = 1, softWrap = false)
        else {
            // while a download reports, the name keeps its width and the progress gives way (the design review of 7e43b5b0:
            // "gemma 4 e4b" truncated to "gemm…" at 360dp); otherwise the name is what gives way, as before
            // the name gives way before any status, down to a floor of 4 characters (pm, COMPOSER_PANEL.md's "glyph plus 4")
            val light = LocalLightStyle.current != null
            // the composer's face in every theme and mode: the theme's body face at the "web" chip's weight and size (light,
            // `model · place`, the place in secondary). Light drew it in monospace, the one mono line in the composer;
            // The maintainer 2026-12-01: "is the model text on the composer a different font than the rest of the composer? i
            // thought it used to be the same". Monospace stays on developer readouts only (ModelChipFontTest).
            val nameStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            val floor = with(androidx.compose.ui.platform.LocalDensity.current) { measurer.measure(if (cutsMiddle) ComposerPanel.middleCut(model) { false } else model.take(4) + "…", nameStyle).size.width.toDp() }
            // a switch fades the name through, the old one out first, inside the same width rule (motion-pass item 8)
            val name: @Composable (Modifier) -> Unit = { mod -> androidx.compose.animation.AnimatedContent(if (downloading || landed != null || LocalChipLanded.current) FirstRunMotion.chipName(model) else model, modifier = mod, label = "chip-model",
                transitionSpec = { (androidx.compose.animation.fadeIn(motion.axisFadeIn()) togetherWith androidx.compose.animation.fadeOut(motion.axisFadeOut()))
                    .using(androidx.compose.animation.SizeTransform(clip = false)) }) { name ->
                if (cutsMiddle) TightEllipsisText(name, nameStyle, TeemoonColors.label, Modifier.testTag("chip.model"), cut = { t, fits -> ComposerPanel.middleCut(t, fits = fits) })
                else if (light) TightEllipsisText(name, nameStyle, TeemoonColors.label, Modifier.testTag("chip.model"))
                else Text(name, style = nameStyle, color = TeemoonColors.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("chip.model"))
            } }
            val shownPlace = place?.takeIf { drawsPlace && light && progress == null && !needsDownload }?.lowercase()
            // light: one face in the chip — a level or a status is in the name's face too (design review of 1.1.2 light)
            val statusStyle = if (light) nameStyle.copy(fontWeight = FontWeight.Normal) else MaterialTheme.typography.labelMedium
            // A download: the name whole, then the number, which is never cut and rolls as it moves. Parked, the words that say
            // why it isn't moving take the number's place, and give way to the name (NameAndStatus: their last word stays).
            if (progress != null && progressLabel == null) {
                name(Modifier.weight(1f, fill = false).widthIn(min = floor))
                RollingText(percent(progress), statusStyle, TeemoonColors.secondaryLabel, Modifier.testTag("chip.percent"))
            }
            else if (progress != null) NameAndStatus(name, progressLabel.orEmpty(), statusStyle, floor, Modifier.weight(1f, fill = false).widthIn(min = floor))
            // the wide row: the level whole beside a whole name, or not drawn (it is still spoken)
            else if (cutsMiddle && level != null && !needsDownload) NameAndPlace(name, level, statusStyle, floor, Modifier.weight(1f, fill = false).widthIn(min = floor), tag = "chip.level", nameTakesAll = true)
            else if (shownPlace == null) name(Modifier.weight(1f, fill = false).widthIn(min = floor))
            else NameAndPlace(name, "· $shownPlace", nameStyle.copy(fontWeight = FontWeight.Normal), floor, Modifier.weight(1f, fill = false).widthIn(min = floor))
            if (level != null && !cutsMiddle && progress == null && !needsDownload) Text(level, style = statusStyle, color = TeemoonColors.secondaryLabel, maxLines = 1, softWrap = false)
            // "not downloaded" is never cut: it is what blocks the send (iOS WhereChip, red); the name gives way before it
            // (pm on the card: "not d…" was cut mid-word at 360dp)
            if (progress == null && needsDownload) Text("· not downloaded", style = statusStyle, color = TeemoonColors.red, maxLines = 1, softWrap = false)
            // No place text in the composer's bottom row (COMPOSER_PANEL.md (iOS v1.3.0): "[▣ gemma 4 e2b ⌃]"; its row budget
            // keeps the model's name whole at 360dp): the locality glyph says where, and the full label is the content
            // description. With the place beside it the name truncated to "gemma …" at 412dp.
        }
        }
        UpDownChevrons(if (unconfigured) TintFill.ink(TeemoonColors.palette).copy(alpha = 0.75f) else TeemoonColors.secondaryLabel)
    }
}

private fun percent(progress: Double) = "${(progress * 100).toInt()}%"

/** Snapshots: the chip in the moment after a download finished (its effect never runs in one drawn frame). */
val LocalChipLanded = androidx.compose.runtime.staticCompositionLocalOf { false }
@Composable private fun landedPreview() = LocalChipLanded.current

/** The where chip's download: a ring that fills from the top on a smooth spring (Reduce Motion: it jumps to the number). */
@Composable
private fun DownloadRing(progress: Double, sizeDp: Dp = 14.dp) {
    val reduce = LocalReduceMotion.current
    val filled by androidx.compose.animation.core.animateFloatAsState(progress.toFloat().coerceIn(0f, 1f), if (reduce) androidx.compose.animation.core.snap() else OnboardingMotion.smooth(), label = "ring")
    val track = TeemoonColors.separator; val fill = TeemoonColors.tintFill
    Canvas(Modifier.size(sizeDp).testTag("chip.ring")) {
        val s = 2.dp.toPx(); val inset = s / 2
        val box = Size(size.width - s, size.height - s)
        drawArc(track, 0f, 360f, false, topLeft = Offset(inset, inset), size = box, style = Stroke(s))
        drawArc(fill, -90f, 360f * filled, false, topLeft = Offset(inset, inset), size = box, style = Stroke(s, cap = StrokeCap.Round))
    }
}

/**
 * Light's `model · place` pair inside the where chip, laid out by [ComposerPanel.fitNameAndPlace]: the place whole or
 * gone, never cut; the model keeps its floor.
 */
@Composable
private fun NameAndPlace(name: @Composable (Modifier) -> Unit, placeText: String, placeStyle: TextStyle, floor: Dp, modifier: Modifier, tag: String = "chip.place",
    /** Alone, the name takes the gap's room too. */
    nameTakesAll: Boolean = false) {
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 4.dp.roundToPx() }
    Layout(modifier = modifier, content = {
        name(Modifier.testTag("chip.name"))
        Text(placeText, style = placeStyle, color = TeemoonColors.secondaryLabel, maxLines = 1, overflow = TextOverflow.Clip, softWrap = false, modifier = Modifier.testTag(tag))
    }) { measurables, constraints ->
        val h = constraints.maxHeight.takeIf { it != androidx.compose.ui.unit.Constraints.Infinity } ?: 0
        val modelW = measurables[0].maxIntrinsicWidth(h); val placeW = measurables[1].maxIntrinsicWidth(h)
        val fit = ComposerPanel.fitNameAndPlace(constraints.maxWidth - gap, modelW, floor.roundToPx(), placeW)
        val m = measurables[0].measure(androidx.compose.ui.unit.Constraints(maxWidth = if (nameTakesAll && fit.place == 0) constraints.maxWidth else fit.model.coerceAtLeast(0)))
        val p = if (fit.place > 0) measurables[1].measure(androidx.compose.ui.unit.Constraints(maxWidth = fit.place)) else null
        val w = (m.width + (p?.let { gap + it.width } ?: 0)).coerceIn(constraints.minWidth, constraints.maxWidth)
        val ht = maxOf(m.height, p?.height ?: 0)
        layout(w, ht) {
            m.place(0, (ht - m.height) / 2)
            p?.place(m.width + gap, (ht - p.height) / 2)
        }
    }
}

/**
 * The where chip's name beside a download's progress, laid out by [ComposerPanel.fitNameAndStatus]: the name whole while
 * the progress can keep its floor, the progress cut in the middle into what is left, the " · " between them whole and
 * clear of both. Only short of the progress's floor does the name give way, down to its own.
 */
@Composable
private fun NameAndStatus(name: @Composable (Modifier) -> Unit, status: String, statusStyle: TextStyle, floor: Dp, modifier: Modifier) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val gap = with(density) { 4.dp.roundToPx() }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    // the progress's floor: "…" and its last word, the number ("…37%"), as [ComposerPanel.statusCut] leaves it at its narrowest
    val statusFloor = remember(status, statusStyle, density) { measurer.measure(ComposerPanel.statusCut(status) { false }, statusStyle, maxLines = 1, softWrap = false).size.width }
    Layout(modifier = modifier, content = {
        name(Modifier.testTag("chip.name"))
        Text("·", style = statusStyle, color = TeemoonColors.secondaryLabel, maxLines = 1, softWrap = false, modifier = Modifier.testTag("chip.separator"))
        TightEllipsisText(status, statusStyle, TeemoonColors.secondaryLabel, Modifier.testTag("chip.status"), cut = { t, fits -> ComposerPanel.statusCut(t, fits) })
    }) { measurables, constraints ->
        val h = constraints.maxHeight.takeIf { it != androidx.compose.ui.unit.Constraints.Infinity } ?: 0
        val nameW = measurables[0].maxIntrinsicWidth(h); val sepW = measurables[1].maxIntrinsicWidth(h); val statusW = measurables[2].maxIntrinsicWidth(h)
        val fit = ComposerPanel.fitNameAndStatus(constraints.maxWidth - 2 * gap - sepW, nameW, floor.roundToPx(), statusW, minOf(statusFloor, statusW))
        val n = measurables[0].measure(androidx.compose.ui.unit.Constraints(maxWidth = fit.model.coerceAtLeast(0)))
        val sep = measurables[1].measure(androidx.compose.ui.unit.Constraints())
        val st = measurables[2].measure(androidx.compose.ui.unit.Constraints(maxWidth = fit.place.coerceAtLeast(0)))
        val w = (n.width + gap + sep.width + gap + st.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val ht = maxOf(n.height, sep.height, st.height)
        layout(w, ht) {
            n.place(0, (ht - n.height) / 2)
            sep.place(n.width + gap, (ht - sep.height) / 2)
            st.place(n.width + gap + sep.width + gap, (ht - st.height) / 2)
        }
    }
}

/**
 * One line of text cut by [ComposerPanel.tightCut] — the ellipsis straight after the last character kept — where
 * Compose's own ellipsis left the space before it. Its intrinsic width is the whole text's, so the chip's width rules
 * (NameAndPlace) measure it as they measure a Text; its semantics carry the whole text.
 */
@Composable
private fun TightEllipsisText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier,
    /** How the text is cut when it doesn't fit: [ComposerPanel.tightCut] (an end cut), or [ComposerPanel.middleCut] (the wide layout). */
    cut: (String, (String) -> Boolean) -> String = { t, fits -> ComposerPanel.tightCut(t, fits = fits) }) {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val shown = remember { arrayOfNulls<androidx.compose.ui.text.TextLayoutResult>(1) }
    val st = style.copy(color = color)
    fun measure(t: String) = measurer.measure(t, st, maxLines = 1, softWrap = false)
    // the layout it drew is readable like a Text's (ModelChipFontTest reads the chip's face from it)
    Layout(content = {}, modifier = modifier.semantics { this.text = androidx.compose.ui.text.AnnotatedString(text)
            getTextLayoutResult { out -> shown[0]?.let { out.add(it); true } ?: false } }
        // the colour is the draw's own, so a new one draws again: a switch of theme or mode re-measures to the same size, which
        // alone redraws nothing, and the words kept the old colour (ModelChipThemeSwitchTest)
        .drawBehind { shown[0]?.let { drawText(it, color = color) } },
        measurePolicy = object : androidx.compose.ui.layout.MeasurePolicy {
            override fun androidx.compose.ui.layout.MeasureScope.measure(measurables: List<androidx.compose.ui.layout.Measurable>, constraints: androidx.compose.ui.unit.Constraints): androidx.compose.ui.layout.MeasureResult {
                val max = constraints.maxWidth
                val r = measure(cut(text) { measure(it).size.width <= max }); shown[0] = r
                return layout(r.size.width.coerceIn(constraints.minWidth, max), r.size.height.coerceIn(constraints.minHeight, constraints.maxHeight)) {}
            }
            override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, height: Int) = measure(text).size.width
            override fun androidx.compose.ui.layout.IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, height: Int) = measure(text).size.width
            override fun androidx.compose.ui.layout.IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, width: Int) = measure(text).size.height
            override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, width: Int) = measure(text).size.height
        })
}

/** SF `arrow.triangle.branch` at chip size: a trunk that forks into two arrowed branches. */
@Composable
private fun BranchGlyph(color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width; val h = size.height; val sw = w * 0.13f
        val cap = StrokeCap.Round
        drawLine(color, Offset(w * 0.5f, h * 0.95f), Offset(w * 0.5f, h * 0.5f), sw, cap)
        drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.18f, h * 0.15f), sw, cap)
        drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.82f, h * 0.15f), sw, cap)
        drawLine(color, Offset(w * 0.18f, h * 0.15f), Offset(w * 0.18f, h * 0.4f), sw, cap)
        drawLine(color, Offset(w * 0.18f, h * 0.15f), Offset(w * 0.4f, h * 0.15f), sw, cap)
        drawLine(color, Offset(w * 0.82f, h * 0.15f), Offset(w * 0.82f, h * 0.4f), sw, cap)
        drawLine(color, Offset(w * 0.82f, h * 0.15f), Offset(w * 0.6f, h * 0.15f), sw, cap)
    }
}

/** The back control of a pushed page inside a sheet: chevron.left in the 44pt circle (iOS), not a text pill. */
@Composable
fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) = CircleButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "back", onClick, modifier, tint = TeemoonColors.label)

/** ChatsListView's empty state: the bubble glyph and "no chats yet", centred. */
@Composable
fun EmptyChatsState(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Canvas(Modifier.size(56.dp)) {
            val w = size.width; val h = size.height; val s = 2.2.dp.toPx()
            val p = Path().apply {
                addRoundRect(RoundRect(w * 0.06f, h * 0.1f, w * 0.94f, h * 0.74f, CornerRadius(w * 0.3f)))
            }
            drawPath(p, Color.Gray, style = Stroke(s))
            drawLine(Color.Gray, Offset(w * 0.22f, h * 0.7f), Offset(w * 0.14f, h * 0.94f), s)
            drawLine(Color.Gray, Offset(w * 0.14f, h * 0.94f), Offset(w * 0.4f, h * 0.74f), s)
        }
        Text("no chats yet", style = MaterialTheme.typography.titleLarge)
    }
}

/** SF `chevron.left.forwardslash.chevron.right`: `</>`. */
@Composable
fun CodeGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 18.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx(); val cap = StrokeCap.Round
        drawPath(Path().apply { moveTo(w * 0.30f, h * 0.25f); lineTo(w * 0.06f, h * 0.5f); lineTo(w * 0.30f, h * 0.75f) }, tint, style = Stroke(s, cap = cap))
        drawPath(Path().apply { moveTo(w * 0.70f, h * 0.25f); lineTo(w * 0.94f, h * 0.5f); lineTo(w * 0.70f, h * 0.75f) }, tint, style = Stroke(s, cap = cap))
        drawLine(tint, Offset(w * 0.58f, h * 0.16f), Offset(w * 0.42f, h * 0.84f), s, cap)
    }
}

/** SF `cpu`: a square die with pins on every side. */
@Composable
fun CpuGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 18.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.4.dp.toPx(); val cap = StrokeCap.Round
        drawRoundRect(tint, topLeft = Offset(w * 0.22f, h * 0.22f), size = Size(w * 0.56f, h * 0.56f), cornerRadius = CornerRadius(w * 0.08f), style = Stroke(s))
        drawRect(tint, topLeft = Offset(w * 0.38f, h * 0.38f), size = Size(w * 0.24f, h * 0.24f), style = Stroke(s))
        for (f in listOf(0.36f, 0.5f, 0.64f)) {
            drawLine(tint, Offset(w * f, h * 0.06f), Offset(w * f, h * 0.22f), s, cap); drawLine(tint, Offset(w * f, h * 0.78f), Offset(w * f, h * 0.94f), s, cap)
            drawLine(tint, Offset(w * 0.06f, h * f), Offset(w * 0.22f, h * f), s, cap); drawLine(tint, Offset(w * 0.78f, h * f), Offset(w * 0.94f, h * f), s, cap)
        }
    }
}

/** SF `shield.lefthalf.filled`: a shield outline with its left half filled. */
@Composable
fun HalfShieldGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 18.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.4.dp.toPx()
        val shield = Path().apply {
            moveTo(w * 0.5f, h * 0.06f); lineTo(w * 0.90f, h * 0.22f); lineTo(w * 0.90f, h * 0.52f)
            cubicTo(w * 0.90f, h * 0.78f, w * 0.72f, h * 0.90f, w * 0.5f, h * 0.96f)
            cubicTo(w * 0.28f, h * 0.90f, w * 0.10f, h * 0.78f, w * 0.10f, h * 0.52f); lineTo(w * 0.10f, h * 0.22f); close()
        }
        val left = Path().apply {
            moveTo(w * 0.5f, h * 0.06f); lineTo(w * 0.5f, h * 0.96f)
            cubicTo(w * 0.28f, h * 0.90f, w * 0.10f, h * 0.78f, w * 0.10f, h * 0.52f); lineTo(w * 0.10f, h * 0.22f); close()
        }
        drawPath(left, tint); drawPath(shield, tint, style = Stroke(s))
    }
}

/** SF `apple.terminal`: a window with a prompt chevron and a cursor line. */
@Composable
fun TerminalGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 14.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.3.dp.toPx(); val cap = StrokeCap.Round
        drawRoundRect(tint, topLeft = Offset(w * 0.06f, h * 0.16f), size = Size(w * 0.88f, h * 0.68f), cornerRadius = CornerRadius(w * 0.12f), style = Stroke(s))
        drawPath(Path().apply { moveTo(w * 0.24f, h * 0.38f); lineTo(w * 0.38f, h * 0.5f); lineTo(w * 0.24f, h * 0.62f) }, tint, style = Stroke(s, cap = cap))
        drawLine(tint, Offset(w * 0.46f, h * 0.64f), Offset(w * 0.66f, h * 0.64f), s, cap)
    }
}
