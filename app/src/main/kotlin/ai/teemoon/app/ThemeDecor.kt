// design: Android leads (1.2.0 themes; ThemeEngine.kt). What a theme draws beyond its colours: the display title (plain or
//         sticker), the background (its pattern and its art layer) and the character's placement. Each draws nothing extra for the default theme, which is
//         how the default's goldens stay byte-identical, and nothing at all on a trust screen (themeDecorAllowed).
package ai.teemoon.app

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import kotlin.math.ceil
import kotlin.math.floor

// ── the title ───────────────────────────────────────────────────────────────────────────────────────────────────────


/**
 * The drawable a theme's art image draws (the character, the background art), on its node, so the theme sweep can see what
 * is drawn: never a placeholder or a stock fallback (pm 2026-11-30).
 */
val ThemeArtRes = androidx.compose.ui.semantics.SemanticsPropertyKey<Int>("ThemeArtRes")
var androidx.compose.ui.semantics.SemanticsPropertyReceiver.themeArtRes by ThemeArtRes

/**
 * A screen's title in the theme's display font and title colour; [TitleStyle.STICKER] draws it as outlined lettering —
 * a stroke under the fill ([StickerEdge]: white, [STICKER_STROKE] wide with a soft shadow in light; a thin unshadowed
 * line in the ground in dark) — and the box is padded by the stroke's outside half, so the edge is inside the title's bounds and never meets the
 * chevron beside it. A themed title that does not fit shrinks to [TITLE_SHRINK_FLOOR] of its size, then truncates. The
 * default theme draws exactly the Text the title bar always drew.
 */
@Composable
fun ThemeTitle(text: String, style: TextStyle, modifier: Modifier = Modifier, textAlign: TextAlign? = null,
    /** The chat's own title only (the maintainer, pm 2026-11-29: "Add word-art title"): settings, appearance and trust titles stay plain. */
    wordArt: Boolean = false,
    /** False in the chat's title pill (iOS): on its frost the sticker's edge reads as a halo, so the letters are drawn plain, in the same colour. */
    sticker: Boolean = true,
    /**
     * The system's title: the text colour in the body face, no sticker — where iOS draws a plain navigationTitle (the model
     * card, ModelDetailView (iOS v1.2.1); the maintainer 2026-12-09 in pm: "Yes match ios").
     */
    plain: Boolean = false) {
    val theme = LocalThemeAxes.current
    if (plain) {
        Text(text, style = style, color = TeemoonColors.label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = textAlign, modifier = modifier)
        return
    }
    val display = theme.type.display
    // a trust screen takes the theme's colours only: no display face, no sticker, no word-art (pm 2026-11-30, "every view
    // is themed except trust surfaces")
    if (LocalOnTrustSurface.current || (display == null && theme.title == TitleStyle.PLAIN)) {
        Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = textAlign, modifier = modifier)
        return
    }
    val themed = (if (display != null) style.copy(fontFamily = display, fontWeight = FontWeight.Normal) else style)
        .copy(color = TeemoonColors.palette.title, textAlign = textAlign ?: style.textAlign)
    // never on a trust screen, whatever asks for it (trust screens are decoration-free)
    val cycle = if (wordArt && !LocalOnTrustSurface.current) TeemoonColors.palette.titleCycle else emptyList()
    val shrink = titleShrink(themed)
    if (theme.title != TitleStyle.STICKER || !sticker) {
        if (cycle.isNotEmpty()) BasicText(wordArt(text, cycle), style = themed, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrink, modifier = modifier.testTag(TITLE_TEXT_TAG))
        else BasicText(text, style = themed, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrink, modifier = modifier.testTag(TITLE_TEXT_TAG))
        return
    }
    val edge = StickerEdge.of(TeemoonColors.palette.dark)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val stroke = with(density) { edge.stroke.toPx() }
    val drop = with(density) { 1.5.dp.toPx() }
    Box(modifier.padding(horizontal = edge.stroke / 2)) {
        // the stroke layer is the sticker's white edge (and, in light, its shadow); it is decoration, so only the fill is read out
        BasicText(text, style = themed.copy(color = if (edge.edge == StickerEdge.Edge.GROUND) TeemoonColors.palette.background else Color.White, drawStyle = Stroke(width = stroke, join = StrokeJoin.Round),
            shadow = if (edge.shadow) Shadow(Color.Black.copy(alpha = 0.22f), Offset(0f, drop), blurRadius = drop * 2) else null),
            maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrink, modifier = Modifier.clearAndSetSemantics {})
        BasicText(text, style = themed, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrink, modifier = Modifier.testTag(TITLE_TEXT_TAG))
    }
}

/** The themed title's readable layer, for the layout sweep (ThemeLayoutSweepTest). */
const val TITLE_TEXT_TAG = "theme.title"

/** A themed title that does not fit steps down to this share of its size before it truncates. */
const val TITLE_SHRINK_FLOOR = 0.75f

/** Both layers of a sticker take the same steps, so the stroke stays under its fill at every size. */
private fun titleShrink(style: TextStyle): androidx.compose.foundation.text.TextAutoSize? {
    val size = style.fontSize
    if (!size.isSp) return null
    return androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = (size.value * TITLE_SHRINK_FLOOR).sp, maxFontSize = size, stepSize = 0.5.sp)
}

/**
 * The sticker's edge per mode (kit 0.1.5 engine.sticker). Light: a white [STICKER_STROKE] centred on the outline with a soft
 * drop shadow (pm's cute themes). Dark: [STICKER_STROKE_DARK] in the theme's ground and no shadow — the 5dp white edge
 * and its blur round a pastel fill on a dark ground read as a glow that smeared the letters (the maintainer's iPhone, nap cat
 * dark, 2026-11-30); the fill then reads on the ground and the pattern (ThemeContrastTest, "title over the pattern").
 */
data class StickerEdge(val stroke: Dp, val shadow: Boolean, val edge: Edge) {
    /** The edge's colour, by the kit's name for it (engine.sticker.dark.edge). */
    enum class Edge(val kit: String) { WHITE("white"), GROUND("ground") }
    companion object {
        fun of(dark: Boolean) = if (dark) StickerEdge(STICKER_STROKE_DARK, shadow = false, edge = Edge.GROUND) else StickerEdge(STICKER_STROKE, shadow = true, edge = Edge.WHITE)
    }
}

/**
 * Word-art (the coconut can's title; the maintainer, pm 2026-11-29: "Add word-art title"): each character takes the next colour of
 * [cycle] — red, yellow, blue, white — and a space takes none, so the cycle runs on through the words.
 */
fun wordArt(text: String, cycle: List<Color>): androidx.compose.ui.text.AnnotatedString = androidx.compose.ui.text.buildAnnotatedString {
    var i = 0
    for (ch in text) {
        if (ch.isWhitespace()) { append(ch); continue }
        withStyle(androidx.compose.ui.text.SpanStyle(color = cycle[i % cycle.size])) { append(ch) }
        i++
    }
}

/** The sticker's white stroke in light: 5dp centred on the outline (pm's cute themes: "white stroke ~5px under the fill"). */
val STICKER_STROKE = 5.dp
/** The sticker's edge in dark (kit 0.1.5 engine.sticker.dark): 1.5dp in the theme's ground, crisp, no shadow. */
val STICKER_STROKE_DARK = 1.5.dp

// ── the shape ───────────────────────────────────────────────────────────────────────────────────────────────────────

/** The theme's outline round [shape] when [applies] (ThemeShape: an outlined bubble, the composer, a ringed send). Nothing at width 0. */
@Composable
fun Modifier.themeOutline(shape: androidx.compose.ui.graphics.Shape, applies: Boolean = true): Modifier {
    val w = LocalThemeAxes.current.shape.outlineWidth
    // a trust screen takes the theme's colours only, not its shapes' outline
    if (!applies || w == 0.dp || LocalOnTrustSurface.current) return this
    return this.border(w, TeemoonColors.palette.outline, shape)
}

/**
 * The theme's outline round one segment of a card drawn as separate rows (the chats list: each row is clipped to its share
 * of the card): the card's sides on every row, its top corners on the first, its bottom corners on the last, so the rows
 * read as one outlined card. Nothing at width 0 or on a trust screen.
 */
@Composable
fun Modifier.themeOutlineSegment(radius: Dp, first: Boolean, last: Boolean): Modifier {
    val w = LocalThemeAxes.current.shape.outlineWidth
    if (w == 0.dp || LocalOnTrustSurface.current) return this
    val colour = TeemoonColors.palette.outline
    return this.drawWithContent {
        drawContent()
        val sw = w.toPx(); val r = radius.toPx()
        // the whole card's outline, reaching past this row where the card goes on, clipped to the row; the rows' circular
        // corner (ThreadsScreen: Android's native round rect for scroll cost, the maintainer 2026-12-09)
        val top = if (first) sw / 2 else -r - sw; val bottom = if (last) size.height - sw / 2 else size.height + r + sw
        clipRect {
            drawRoundRect(colour, Offset(sw / 2, top), Size(size.width - sw, bottom - top), androidx.compose.ui.geometry.CornerRadius(r - sw / 2), style = Stroke(sw))
        }
    }
}

/** The theme's rim round an accent fill (the coconut can's red ring), 2dp; nothing for a theme without one or when [applies] is false. */
@Composable
fun Modifier.themeRim(shape: androidx.compose.ui.graphics.Shape, applies: Boolean = true): Modifier {
    val rim = TeemoonColors.palette.fillRim
    if (!applies || rim == null) return this
    return this.border(RIM_WIDTH, rim, shape)
}
val RIM_WIDTH = 2.dp

// ── the background ──────────────────────────────────────────────────────────────────────────────────────────────────

/** Where this layout sits in the root, so every patterned piece of the chat (ground, title band, bottom edge) lines up. */
private class PatternFrame { var origin by mutableStateOf(Offset.Zero); var root by mutableStateOf(Size.Zero); var above by mutableStateOf(0f) }

/**
 * A sheet's frame ([IosSheet] provides it): inside one, the pattern's grid is anchored to the SHEET's top-left, not the
 * root's, so the dots ride with the sheet as it is dragged. The maintainer via pm 2026-12-09: "In ios pulling sheet up keeps
 * background on sheet but in android the background is just seen through transparent sheet so the effect is different.
 * Ios actually looks like a sheet is pulled but android doesnt". Root-anchored, a sheet page's dots stood still and lined
 * up with the chat's behind it (same ground in light, same grid) while only the rows moved: it read as see-through glass.
 * iOS draws ThemePattern in its view's own coordinates (ThemeDecorViews.swift), and a sheet page's ground ignores the safe
 * area, so its grid starts at the sheet's top edge; [top] is the strip above the page that the pattern fills too.
 */
class SheetPatternFrame(val top: Dp) { var coords: androidx.compose.ui.layout.LayoutCoordinates? = null }
val LocalSheetPatternFrame = androidx.compose.runtime.compositionLocalOf<SheetPatternFrame?> { null }

/**
 * The theme's pattern over this layout's background (put it after the `.background`). Nothing for a theme without one,
 * on a trust screen, or while a trust screen is up over the chat. [fadeTop] > 0: the pattern goes OVER this layout's own
 * drawing (the chat's bottom edge, a Canvas that paints its ground), fading in over that share of the height from the
 * top as the edge's ground does.
 */
@Composable
fun Modifier.themePattern(fadeTop: Float = 0f,
    /** False: the tiled pattern only, never the big art layer (the coconut can's palm is the chat's; a list or a form draws none). */
    art: Boolean = true): Modifier {
    val bg = LocalTheme.current.background
    val pattern = bg.pattern
    val artLayer = bg.art?.takeIf { art }
    if (pattern == null && artLayer == null) return this
    if (!themeDecorAllowed()) return this
    val dark = TeemoonColors.palette.dark
    val frame = remember { PatternFrame() }
    val painter = artLayer?.let { painterResource(it.drawable) }
    val sheet = LocalSheetPatternFrame.current
    val sheetTopPx = with(androidx.compose.ui.platform.LocalDensity.current) { (sheet?.top ?: 0.dp).toPx() }
    val placed = this.onGloballyPositioned {
        // in a sheet: the sheet's coordinates (constant while it is dragged, so the dots move with it, frame for frame)
        val anchor = sheet?.coords?.takeIf { a -> a.isAttached }
        if (anchor != null) {
            frame.origin = anchor.localPositionOf(it, Offset.Zero); frame.root = anchor.size.toSize()
            // a page that starts just under the sheet's top (the sheet's 16dp title inset) fills that strip too, as iOS's
            // ignoresSafeArea ground does: the dots reach the sheet's edge, not a plain band above the page
            frame.above = frame.origin.y.takeIf { y -> y > 0f && y <= sheetTopPx + 1f } ?: 0f
        } else { frame.origin = it.positionInRoot(); frame.root = it.findRootCoordinates().size.toSize(); frame.above = 0f }
    }.testTag("theme.pattern")
    fun DrawScope.layers() {
        pattern?.let { drawPattern(it, it.colour(dark), frame.origin, frame.root, frame.above) }
        if (artLayer != null && painter != null) drawArt(artLayer, artLayer.colour(dark), frame.origin, frame.root, painter)
    }
    if (fadeTop <= 0f) return placed.drawBehind { clipRect(top = -frame.above) { layers() } }
    return placed.drawWithContent {
        drawContent()
        // the pattern in its own layer, masked by the edge's fade, so the edge's ground is not faded twice
        drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(Offset.Zero, size), androidx.compose.ui.graphics.Paint())
        clipRect { layers() }
        drawRect(Brush.verticalGradient(0f to Color.Transparent, fadeTop to Color.Black, 1f to Color.Black), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
        drawContext.canvas.restore()
    }
}

/**
 * A mark (the empty chat's moon) lifted clear of the background's placed art (the coconut can's palm): its bottom at least
 * its own height above the element's top ([ArtPlace.lift]). Nothing for a theme without one. The position is read outside
 * the offset, so the lift does not feed back into the measure.
 */
@Composable
fun Modifier.clearOfThemeArt(): Modifier {
    val art = LocalTheme.current.background.art
    val place = art?.place
    if (place == null || !themeDecorAllowed()) return this
    val aspect = painterResource(art.drawable).intrinsicSize.let { it.height / it.width }
    var lift by remember { mutableStateOf(0f) }
    return this.onGloballyPositioned {
        val h = it.size.height.toFloat()
        lift = place.lift(it.findRootCoordinates().size.toSize(), aspect, it.positionInRoot().y, h, gap = h)
    }.graphicsLayer { translationY = -lift }
}

/**
 * One tiled pattern, in root coordinates ([origin] is this layout's top-left in the root, [root] the root's size) — or a
 * sheet's ([LocalSheetPatternFrame]). [above]: px above this layout's top that are covered too (a sheet's top strip).
 */
fun DrawScope.drawPattern(bg: ThemePattern, colour: Color, origin: Offset, root: Size, above: Float = 0f) {
    val sp = bg.spacing.toPx().coerceAtLeast(1f); val sz = bg.size.toPx()
    // the root-grid cells this layout covers
    fun span(from: Float, len: Float) = floor(from / sp).toInt()..ceil((from + len) / sp).toInt()
    val cols = span(origin.x, size.width); val rows = span(origin.y - above, size.height + above)
    when (bg.kind) {
        PatternKind.DOTS -> for (i in cols) for (j in rows) drawCircle(colour, sz, Offset(i * sp + sp / 2 - origin.x, j * sp + sp / 2 - origin.y))
        PatternKind.TILES -> for (i in cols) for (j in rows) if ((i + j) % 2 == 0) drawRect(colour, Offset(i * sp - origin.x, j * sp - origin.y), Size(sp, sp))
        PatternKind.SCANLINES -> for (j in rows) drawRect(colour, Offset(0f, j * sp - origin.y), Size(size.width, sz))
        PatternKind.STRIPES -> {
            // 45° bands: x + y = k·sp in root coordinates
            val lo = floor((origin.x + origin.y - above) / sp).toInt() - 1; val hi = ceil((origin.x + origin.y + size.width + size.height) / sp).toInt() + 1
            for (k in lo..hi) { val c = k * sp - origin.x - origin.y; drawLine(colour, Offset(c + above, -above), Offset(c - size.height, size.height), sz) }
        }
        PatternKind.GLOW -> drawRect(Brush.radialGradient(listOf(colour, Color.Transparent), center = Offset(root.width / 2 - origin.x, root.height - origin.y), radius = (root.height * 0.7f).coerceAtLeast(1f)), topLeft = Offset(0f, -above), size = Size(size.width, size.height + above))
    }
}

/** The big art layer, tinted [colour], in root coordinates: placed by [BackgroundArt.place], else [BackgroundArt.size] wide in the corner. */
fun DrawScope.drawArt(bg: BackgroundArt, colour: Color, origin: Offset, root: Size, art: androidx.compose.ui.graphics.painter.Painter) {
    val aspect = art.intrinsicSize.height / art.intrinsicSize.width
    val at = bg.place?.rect(root, aspect) ?: run {
        val w = bg.size.toPx(); val h = w * aspect; val inset = bg.spacing.toPx()
        androidx.compose.ui.geometry.Rect(root.width - inset - w, root.height - inset - h, root.width - inset, root.height - inset)
    }
    translate(at.left - origin.x, at.top - origin.y) {
        with(art) { draw(at.size, colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(colour)) }
    }
}

// ── the mascot ──────────────────────────────────────────────────────────────────────────────────────────────────────

/**
 * Where the mascot goes (themes-1.1.md, slot "composer peek" and "empty chat"): it peeks over the composer at the right
 * — [PEEK] of it above the panel's top edge, the rest behind the panel — and is larger on the empty chat. The composer
 * block grows by [reserve] above the panel so that strip is the chat's solid bottom edge: no transcript text is ever
 * under the mascot, and the jump button rides above it. It never sits over the keyboard: it is anchored to the
 * composer, which the keyboard pushes up. It hides when what is left of the transcript band would be under [MIN_BAND].
 *
 * The jump character takes [PEEK] by its seat (the maintainer's pick 2026-12-01: "animals PEEK, objects stand WHOLE"): a creature
 * (CharacterSeat.PEEK) shows [PEEK] of it above the edge, as here; an object (CharacterSeat.STAND) stands whole on it
 * (JumpCharacterGeometry.visible). PEEK is the kit's mascot.peekFraction (DesignTokensKitTest).
 */
object MascotPlacement {
    // 0.78: the face shows (pm's bunny has its eyes at 64 of 100); 0.6 left only the ears and the crown above the panel (tour, 2026-11-29)
    const val PEEK = 0.78f
    /** The transcript band that must stay after the mascot's strip (a short window with the keyboard up has less). */
    val MIN_BAND = 200.dp
    /** From the panel's right edge to the mascot's. */
    val END = 12.dp

    fun reserve(size: Dp): Dp = size * PEEK
    /** [bandDp]: the window's height less the bars, the keyboard, the title block and the composer (without the strip). */
    fun shows(bandDp: Float, size: Dp): Boolean = bandDp - reserve(size).value >= MIN_BAND.value
}

/**
 * The bob, the characters' idle since the first version (1a060ad6: ±[BOB] over [PERIOD_MS]); it now travels 0..−2×[BOB] so the
 * foot never goes below the edge. At all times, at the bottom too (the maintainer 2026-12-02 via pm, "Original idle everywhere"); none
 * when the system's animator scale is 0 (Android's remove-animations switch, Reduce Motion).
 */
object MascotMotion {
    val BOB = 3.dp
    const val PERIOD_MS = 2400
    fun bobs(animatorScale: Float): Boolean = animatorScale > 0f
}

@Composable
private fun animatorScale(): Float {
    val context = LocalContext.current
    return remember(context) {
        runCatching { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
    }
}

/** The bob's offset, read by the motion check (MascotTest). */
val MascotBob = SemanticsPropertyKey<Float>("MascotBob")
var SemanticsPropertyReceiver.mascotBob by MascotBob
