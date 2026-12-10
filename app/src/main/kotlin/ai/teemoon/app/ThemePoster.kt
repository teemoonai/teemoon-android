// design: Android leads (1.2.0 themes; ThemeEngine.kt). The POSTER layout and the BANNER title: the coconut can's packed
//         poster (pm's mock v3/v4, the maintainer 2026-11-30 "otherwise good tho"; variants/120-coconut-v4) re-expressed as engine
//         code. Every colour is the palette's ([BlockInks], ThemeColors.blocks), every face the typography's (the block
//         face), every size here ([PosterGeometry]); the art is the hero art axis (the coconut can's hidden theme art). Nothing here
//         names a theme. Trust (the repo rule "Trust copy is data"): the "sealed" stamp shows only when the verdict says verified
//         ([SealStamp]) and the caption leaves a banner on any degraded state ([BannerCaption]); both read the trust snapshot.
package ai.teemoon.app

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ── the data ─────────────────────────────────────────────────────────────────────────────────────────────────────────

/** Text colour on a fill. */
data class Ink(val fill: Color, val ink: Color)

/** A banner's colours: its fill, its text, and its frame (null: none). */
data class BannerInk(val fill: Color, val ink: Color, val frame: Color? = null)

/** One reply panel in the cycle: its fill and inks, the lead line (and its outline), the enlarged numbers, the fine print. */
data class PanelStyle(val fill: Color, val ink: Color, val ink2: Color, val link: Color, val lead: Color, val leadOutline: Color?,
                      val number: Color, val finePrint: Ink)

/**
 * The palette's block inks (part of the palette axis, ThemeColors.blocks): the colours of everything drawn as a solid block —
 * the banner title and its cells, the poster's panels, stickers, columns and face, the composer block, the heading and
 * section banners, the markers, the lead line. A palette without its own derives them from its roles ([derive]); a palette
 * may carry its own (the coconut can's, Themes.kt).
 */
data class BlockInks(
    /** The frame round a banner title, the poster face and the composer block. */
    val frame: Color,
    /** The stroke under outlined heavy lettering (the hero, the first heading). */
    val outline: Color,
    val title: Ink, val providerCell: Ink, val captionCell: Ink, val dateCell: Ink,
    /** The "sealed" stamp. */
    val stamp: Ink,
    /** The reply panels, in turn. */
    val panels: List<PanelStyle>,
    /** The user's turn as a sticker, and its hard shadow. */
    val sticker: Ink, val stickerShadow: Color,
    val leftColumn: Ink, val rightColumn: Ink,
    /** The hero lettering's block (also the first heading's), and its hard shadow. */
    val hero: Ink, val heroShadow: Color,
    val faceProvider: Ink, val faceCaption: Ink, val faceGround: List<Color>,
    /** One per [PosterCopy.FACE_CLAIMS] line. */
    val faceClaims: List<Ink>,
    /** The composer block's fill, and the chips' fill on it. */
    val composer: Color, val chip: Color,
    /** The second and third heading banners. */
    val headings: List<BannerInk>,
    /** A list's section banners, in turn. */
    val sections: List<BannerInk>,
    /** Markers: the bullet, a number's block, a quote's bar, inline code's block. */
    val marker: Color, val markerNumber: Ink, val quoteBar: Color, val code: Ink,
    /** The lead line, enlarged numbers and bold off a panel. */
    val lead: Color,
) {
    companion object {
        /**
         * A palette's block inks from its roles alone: the accent's fill under its own ink for the loud blocks, the ink on
         * the ground for the quiet ones, its card and bubble for the panels. Every text pair is a pair the palette already
         * holds to its contrast floor (ThemeContrastTest): onAccent on accentFill, ink and ink2 on card and ground,
         * accentText on card, title on card, accentOnFill on bubble.
         */
        fun derive(c: ThemeColors): BlockInks {
            val loud = Ink(c.accentFill, c.onAccent); val inverse = Ink(c.ink, c.ground)
            return BlockInks(
                frame = c.outline, outline = c.ground,
                title = loud, providerCell = inverse, captionCell = Ink(c.card, c.accentText), dateCell = Ink(c.panel, c.ink),
                stamp = inverse,
                panels = listOf(
                    PanelStyle(fill = c.card, ink = c.ink, ink2 = c.ink2, link = c.link, lead = c.title, leadOutline = null, number = c.accentText, finePrint = loud),
                    PanelStyle(fill = c.bubble, ink = c.ink, ink2 = c.ink2, link = c.accentOnFill, lead = c.accentOnFill, leadOutline = null, number = c.accentOnFill, finePrint = inverse)),
                sticker = loud, stickerShadow = c.ink,
                leftColumn = inverse, rightColumn = loud,
                hero = Ink(c.card, c.title), heroShadow = c.accentFill,
                faceProvider = inverse, faceCaption = loud, faceGround = listOf(c.panel, c.card),
                faceClaims = listOf(Ink(c.card, c.ink), loud),
                composer = c.accentFill, chip = c.card,
                headings = listOf(BannerInk(c.accentFill, c.onAccent), BannerInk(c.card, c.accentText, c.accentText)),
                sections = listOf(BannerInk(c.accentFill, c.onAccent), BannerInk(c.card, c.accentText, c.accentText)),
                marker = c.accentText, markerNumber = loud, quoteBar = c.accentFill, code = loud,
                lead = c.accentText,
            )
        }
    }
}

/** The poster's sizes (the mock's px × 1.37 on a 411 dp phone). */
object PosterGeometry {
    /** The mock's 2 px frames. */
    val FRAME = 2.75.dp
    const val TITLE_MAX_SP = 30f
    const val TITLE_MIN_SP = 20f
    /** Enlarged numbers and a panel's lead line, × the body. */
    const val NUMBER_SCALE = 1.45f
    const val LEAD_SCALE = 1.45f
    const val STICKER_TILT = -1.2f
    val STICKER_SHADOW = 4.dp
    val COLUMN = 20.dp
    const val STAMP_TILT = -12f
    /** The gap between a reply's blocks, × the plain layout's (the mock's 6 px under a heading, 6 + 8 before the next). */
    const val BLOCK_GAP = 0.65f
}

/**
 * The poster's app-wide product lines (the maintainer in pm 2026-11-30, AskUserQuestion: final wording). Each is true of EVERY chat,
 * and each names what establishes it; a line the app cannot establish is not here.
 */
object PosterCopy {
    // established by: the app talks to the providers directly — the repo rule "No new network destinations", the port spec §4's
    // complete host list, which has no teemoon host
    const val SIDE_LINE = "there is no teemoon server"
    val FACE_CLAIMS = listOf(
        // established by: the dependency policy's forbidden list (no analytics or crash-reporting SDK, the repo rule "Dependency
        // policy") and the absence of any sign-in anywhere in the app
        "no account · no analytics",
        // established by: chat history is the on-device Room store (ChatDatabase); nothing syncs it off the phone
        "chats are saved on this phone")
    /** The stamp's one word; shown only where [SealStamp] says (VERIFIED, no incident), never otherwise. */
    const val STAMP_WORD = "sealed"
    /** The poster face's hero lettering: the app's name, one word on one line (the maintainer, pm 2026-11-30: "teemoon should be one word"). */
    const val HERO = "teemoon"
}

/** The reply panel a markdown body sits on (its lead and number colours), or null off a panel. */
val LocalPosterPanel = staticCompositionLocalOf<PanelStyle?> { null }

/**
 * The drawable a theme's art image draws (the hero art, its peek, the poster's figure, the character), on its node, so the
 * theme sweep can see what is drawn: never a placeholder or a stock fallback (pm 2026-11-30), and nothing for hero art none.
 */
val ThemeArtRes = androidx.compose.ui.semantics.SemanticsPropertyKey<Int>("ThemeArtRes")
var androidx.compose.ui.semantics.SemanticsPropertyReceiver.themeArtRes by ThemeArtRes

/** Inside a poster panel: the screen's palette the panel's inks replaced (null off a panel). */
val LocalSurfacePalette = staticCompositionLocalOf<TeemoonPalette?> { null }

/**
 * Each surface takes the ink for THAT surface (pm 2026-11-30, after the coconut can's dark sources sheet on the maintainer's iPhone:
 * the panel's ink on the sheet's ground). A panel's inks are for the panel's own fill; anything inside a reply that draws a
 * fill of its own (a chip, a card, a menu, an alert) is its own surface and takes the screen's palette back. Off a panel
 * this changes nothing.
 */
@Composable
fun OnOwnSurface(content: @Composable () -> Unit) {
    val surface = LocalSurfacePalette.current ?: return content()
    CompositionLocalProvider(LocalTeemoonPalette provides surface, androidx.compose.material3.LocalContentColor provides surface.label,
        LocalPosterPanel provides null, LocalSurfacePalette provides null, content = content)
}

// ── the trust rules ──────────────────────────────────────────────────────────────────────────────────────────────────

/**
 * The "sealed" stamp: ONLY when the verdict's chip mode is VERIFIED and no incident colours the lock. The UI never decides
 * this; it reads [TrustChipMode] from the TrustSnapshot. Checking, soft or hard degrade, mismatch, on-device, self-hosted,
 * none, or an incident: no stamp.
 */
object SealStamp {
    fun shows(mode: ai.teemoon.confidential.TrustChipMode?, incidentOrange: Boolean): Boolean =
        mode == ai.teemoon.confidential.TrustChipMode.VERIFIED && !incidentOrange
}

/** The empty chat's verdict line: the chip's own caption, only where the stamp would show (VERIFIED, no incident). */
object PosterFaceCaption {
    fun of(mode: ai.teemoon.confidential.TrustChipMode?, incidentOrange: Boolean, label: String?): String? = label?.takeIf { SealStamp.shows(mode, incidentOrange) }
}

// ── pieces ──────────────────────────────────────────────────────────────────────────────────────────────────────────

/** Text set vertically, reading top to bottom (the can's side): measured with the height as its width, turned 90°. */
fun Modifier.verticalText(): Modifier = this.layout { m, c ->
    val p = m.measure(Constraints(maxWidth = if (c.hasBoundedHeight) c.maxHeight else Constraints.Infinity))
    layout(p.height, p.width) { p.placeWithLayer(-(p.width - p.height) / 2, (p.width - p.height) / 2) { rotationZ = 90f } }
}

/** A column down a screen edge: vertical text of real chat facts on a solid fill. */
@Composable
fun PosterColumn(text: String, ink: Ink, modifier: Modifier = Modifier) {
    Box(modifier.width(PosterGeometry.COLUMN).fillMaxHeight().background(ink.fill), contentAlignment = Alignment.TopCenter) {
        Text(text, style = heavyStyle(11.sp).copy(letterSpacing = 1.5.sp), color = ink.ink, maxLines = 1, softWrap = false,
            modifier = Modifier.padding(top = 6.dp).verticalText())
    }
}

/** The starburst (the mock's polygon), [lines] of text on it. */
@Composable
fun Starburst(lines: List<String>, ink: Ink, baseSize: Dp, tiltDeg: Float, textSp: Float, modifier: Modifier = Modifier) {
    // the badge grows with the text size, so its word never wraps inside it
    val size = baseSize * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val pts = floatArrayOf(50f,0f, 61f,13f, 77f,6f, 80f,22f, 96f,25f, 89f,40f, 100f,52f, 88f,63f, 94f,79f, 77f,81f, 72f,97f, 58f,89f,
        45f,100f, 36f,86f, 19f,93f, 17f,76f, 2f,70f, 11f,56f, 0f,43f, 13f,34f, 8f,18f, 25f,17f, 30f,2f, 44f,11f)
    Box(modifier.size(size).rotate(tiltDeg).drawBehind {
        val p = Path(); for (i in pts.indices step 2) { val x = pts[i] / 100f * this.size.width; val y = pts[i + 1] / 100f * this.size.height; if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
        p.close(); drawPath(p, ink.fill)
    }, contentAlignment = Alignment.Center) {
        Text(lines.joinToString("\n"), style = heavyStyle(textSp.sp, 1.0f), color = ink.ink, textAlign = TextAlign.Center, softWrap = false, maxLines = lines.size)
    }
}

/** A sticker: tilted, with a hard offset shadow (a solid copy behind it). */
@Composable
fun Sticker(ink: Ink, shadow: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val s = with(LocalDensity.current) { PosterGeometry.STICKER_SHADOW.toPx() }
    Box(modifier.rotate(PosterGeometry.STICKER_TILT).drawBehind { drawRect(shadow, topLeft = Offset(s, s), size = size) }.background(ink.fill)) { content() }
}

/**
 * The banner title, shrunk to fit one line from [PosterGeometry.TITLE_MAX_SP] down to [PosterGeometry.TITLE_MIN_SP]; past
 * that, at most two lines, then "…" ([TITLE_MAX_LINES]; pm 2026-11-30: it wrapped without a limit and pushed the block down).
 */
const val TITLE_MAX_LINES = 2

@Composable
fun FitBannerTitle(text: String, ink: Ink, endRoom: Dp, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val room = constraints.maxWidth - with(LocalDensity.current) { endRoom.roundToPx() }
        var size = PosterGeometry.TITLE_MAX_SP
        while (size > PosterGeometry.TITLE_MIN_SP && measurer.measure(text, heavyStyle(size.sp), maxLines = 1, softWrap = false).size.width > room) size -= 1f
        val fits = measurer.measure(text, heavyStyle(size.sp), maxLines = 1, softWrap = false).size.width <= room
        // past the smallest size it wraps, to at most two lines, the second ending in "…"
        HeavyText(text, heavyStyle(size.sp, 1.05f), ink.ink, maxLines = if (fits) 1 else TITLE_MAX_LINES,
            modifier = Modifier.padding(end = endRoom).testTag("banner.title"))
    }
}

/**
 * The BANNER title block: the controls; ONE frame round the title banner and the cells strip (lock · provider, the trust
 * caption, the chat's date); the "sealed" stamp and the hero art's peek over its right end. The model is not here (its
 * button carries it). A degraded state drops the caption cell and draws the caption under the frame, in its trust colour.
 */
@Composable
fun BannerTitleBar(title: String, subtitle: String?, captionColor: Color, captionInBanner: Boolean, stamp: Boolean,
                   captionLeading: (@Composable () -> Unit)?, leading: @Composable () -> Unit, trailing: @Composable () -> Unit,
                   onTitle: (() -> Unit)?, place: String?, date: String?, modifier: Modifier = Modifier, onTitleLong: (() -> Unit)? = null) {
    val b = blockInks()
    // the hero art's peek: decoration, so never where decoration is not allowed
    val hero = LocalThemeAxes.current.hero?.takeIf { themeDecorAllowed() }
    Column(modifier.fillMaxWidth().testTag("banner.titleBlock")) {
        // the controls' row is as tall as their 48 dp touch targets (the 44 dp buttons grow to 48 for touch): a target never
        // reaches into the banner under it, so the banner's top edge is the title's, not a control's (the theme sweep's title slot)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { leading(); Spacer(Modifier.weight(1f)); trailing() }
        // the title block's actions, as the plain NavBar's: the tap is the trust ladder, a long-press renames (1.2.0, the maintainer's pick
        // 2026-11-30) — the gesture and TalkBack's long-press action, with the plain bar's (default) label
        val tap = if (onTitle != null && onTitleLong != null) Modifier.combinedClickable(onClick = onTitle, onLongClick = onTitleLong)
            else if (onTitle != null) Modifier.clickable(onClick = onTitle) else Modifier
        Box(Modifier.padding(horizontal = 6.dp).fillMaxWidth()) {
            // the plain bar's tag on the same control (the title, its tap and its long-press): it is contract for the device
            // journeys and the smoke tour, which found no title here (install e3019c72, 2026-11-30)
            // ONE control: the framed banner and, on a degraded state, the caption under it (a second clickable with the same
            // action had its touch target over the banner's foot: the theme sweep's title slot)
            Column(Modifier.fillMaxWidth().then(tap).then(if (onTitle != null) Modifier.testTag("chat.titleBlock") else Modifier)) {
            Column(Modifier.fillMaxWidth().border(PosterGeometry.FRAME, b.frame)) {
                Box(Modifier.fillMaxWidth().background(b.title.fill)) {
                    // the right end. The stamp is a trust mark and wins the space: its own square (STAMP × the font scale), its
                    // right edge clear of the trailing control's 44 dp column, its foot on the banner's foot (never over the cells
                    // strip), rising above the banner where it must. The peek yields: narrower beside a stamp, never under it.
                    val fs = LocalDensity.current.fontScale.coerceAtLeast(1f)
                    val stampW = STAMP * fs
                    val peekW = if (hero == null) 0.dp else if (stamp) PEEK_BESIDE_STAMP else PEEK_MAX * PEEK_ASPECT
                    Box(Modifier.padding(start = 11.dp, top = 5.dp, bottom = 4.dp)) {
                        FitBannerTitle(title.lowercase(), b.title, endRoom = if (stamp) CONTROL_COLUMN + stampW else peekW + 4.dp) }
                    if (hero != null) Row(Modifier.matchParentSize().padding(end = 2.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        Image(painterResource(hero.peek), null, contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier.testTag("banner.peek").semantics { themeArtRes = hero.peek }.heightIn(max = PEEK_MAX).fillMaxHeight().width(peekW))
                    }
                    if (stamp) BoxWithConstraints(Modifier.matchParentSize().padding(end = CONTROL_COLUMN)) {
                        // it grows with the text only up to the height it has: the banner and the controls row above it
                        // (never above the title block, so never under the status bar), and never below 56 dp; its word scales with it
                        // (the frame's border is drawn over the banner's edge and adds no height of its own)
                        val side = maxOf(STAMP_MIN, minOf(stampW, maxHeight + CONTROLS_ROW))
                        val wordDp = STAMP_TEXT_SP * fs * (side / stampW)
                        Starburst(listOf(PosterCopy.STAMP_WORD), b.stamp, side / fs, PosterGeometry.STAMP_TILT, wordDp / fs,
                            Modifier.align(Alignment.BottomEnd).wrapContentSize(Alignment.BottomEnd, unbounded = true).testTag("banner.stamp"))
                    }
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    place?.let { p -> Row(Modifier.fillMaxHeight().background(b.providerCell.fill).padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) { LockGlyph(open = !captionInBanner, tint = b.providerCell.ink, sizeDp = 11.dp); HeavyText(p.lowercase(), heavyStyle(13.sp), b.providerCell.ink, maxLines = 1) } }
                    Box(Modifier.weight(1f).fillMaxHeight().background(b.captionCell.fill).padding(horizontal = 8.dp, vertical = 3.dp), contentAlignment = Alignment.CenterStart) {
                        if (captionInBanner && subtitle != null) DrawnTrustCaption(subtitle) { drawn, _ -> HeavyText(drawn, heavyStyle(CAPTION_SP.sp), b.captionCell.ink, maxLines = 2) }
                    }
                    date?.let { d -> Box(Modifier.testTag("banner.date").fillMaxHeight().background(b.dateCell.fill).padding(horizontal = 8.dp, vertical = 3.dp), contentAlignment = Alignment.Center) { HeavyText(d, heavyStyle(13.sp), b.dateCell.ink, maxLines = 1) } }
                }
            }
            // a degraded state: the caption under the frame, in its trust colour (12 dp in from the bar's edge, as before)
            if (!captionInBanner && subtitle != null) Row(Modifier.padding(start = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                captionLeading?.invoke()
                DrawnTrustCaption(subtitle) { drawn, onLayout -> Text(drawn, style = MaterialTheme.typography.bodySmall, color = captionColor, maxLines = 2, onTextLayout = onLayout) }
            }
            }
        }
    }
}

/**
 * The enlarged numbers ([ReplyMark.NUMBERS]; parity with iOS): a digit run with its units — a currency sign before, a
 * decimal or thousands part, a range ("2–3", "3-4"), a percent after.
 */
object ReplyNumbers {
    const val CURRENCY = "$€£¥"
    val RUN = Regex("""[$€£¥]?\d+(?:[.,]\d+)*(?:\s?[–-]\s?\d+(?:[.,]\d+)*)?%?""")
    /** The markdown nodes whose text never enlarges: code (inline or fenced), links, tables and headings. */
    private val EXCLUDED = setOf("CODE_SPAN", "CODE_FENCE", "CODE_BLOCK", "INLINE_LINK", "LINK_TEXT", "FULL_REFERENCE_LINK", "SHORT_REFERENCE_LINK",
        "AUTOLINK", "TABLE", "HEADER", "ROW", "CELL", "ATX_1", "ATX_2", "ATX_3", "ATX_4", "ATX_5", "ATX_6", "SETEXT_1", "SETEXT_2")
    /** Whether [node] sits inside one of [EXCLUDED] (itself included). */
    fun excluded(node: org.intellij.markdown.ast.ASTNode): Boolean {
        var n: org.intellij.markdown.ast.ASTNode? = node
        while (n != null) { if (n.type.name in EXCLUDED) return true; n = n.parent }
        return false
    }
}

/** A reply on its panel ([index] picks the panel in the palette's cycle), the reply's own palette inside, and its fine print under it. */
@Composable
fun PosterPanel(index: Int, finePrint: String?, content: @Composable () -> Unit) {
    val panels = blockInks().panels
    val panel = panels[index % panels.size]
    val p = TeemoonColors.palette
    Column(Modifier.fillMaxWidth().testTag("poster.panel")) {
        Box(Modifier.fillMaxWidth().background(panel.fill).padding(horizontal = 10.dp, vertical = 8.dp)) {
            CompositionLocalProvider(LocalTeemoonPalette provides p.copy(label = panel.ink, secondaryLabel = panel.ink2, link = panel.link), LocalPosterPanel provides panel,
                LocalSurfacePalette provides p,
                androidx.compose.material3.LocalContentColor provides panel.ink) { content() }
        }
        finePrint?.let { Text(it, style = heavyStyle(11.sp, 1.3f), color = panel.finePrint.ink, maxLines = 1, softWrap = false,
            modifier = Modifier.fillMaxWidth().background(panel.finePrint.fill).padding(horizontal = 10.dp, vertical = 2.dp)) }
    }
}

/** A reply's real stats, or null when none is known: its generation time, its sources, the time it arrived. */
object FinePrint {
    fun of(generatingTimeMs: Long?, sources: Int, createdAtMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
        val parts = listOfNotNull(
            generatingTimeMs?.takeIf { it > 0 }?.let { String.format(java.util.Locale.ROOT, "%.1f s", it / 1000.0) },
            sources.takeIf { it > 0 }?.let { if (it == 1) "1 source" else "$it sources" },
            createdAtMs.takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalTime().let { t -> "%02d:%02d".format(t.hour, t.minute) } })
        return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
    }
}

/**
 * The empty chat as a poster face: the hero lettering, then a banner line for each thing TRUE of this chat — where it goes
 * (the provider), and the verdict's own caption only when verified — the app-wide claims, and a striped ground with the hero
 * art when the theme has one. Nothing is shown that the chat cannot establish.
 *
 * What fits is decided from the face's own size (pm 2026-11-30, from variants/120-coconut-v4 7e2367a4): the hero is
 * "teemoon" on ONE line (the maintainer: "teemoon should be one word"), sized to fill the panel's width. When the keyboard compresses
 * the face the hero ART gives way first (it shrinks inside its ground, then goes), then the hero lettering (it shrinks, one
 * line still, to its floor, then goes). Decoration never covers the hero (the 9232dca6 smoke sheets: the figure sat over it).
 */
@Composable
fun PosterFace(place: String?, verifiedCaption: String?, modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxSize()) {
    val b = blockInks()
    val hero = LocalThemeAxes.current.hero?.takeIf { themeDecorAllowed() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widthPx = constraints.maxWidth; val heightPx = constraints.maxHeight
    // the face's styles (the block face is the theme's), sized inside the plan by copy
    val heroBase = heavyStyle(10.sp, 0.92f); val provider = heavyStyle(26.sp); val caption = heavyStyle(20.sp); val claim = heavyStyle(17.sp)
    fun heroStyle(sp: Float) = heroBase.copy(fontSize = sp.sp, lineHeight = (sp * 0.92f).sp)
    val plan = remember(widthPx, heightPx, density.fontScale, density.density, place, verifiedCaption, heroBase, hero) {
        with(density) {
            val textRoom = widthPx - (PosterGeometry.FRAME * 2 + HERO_SIDE * 2 + 5.dp + 6.dp).roundToPx()
            fun heroW(sp: Float) = measurer.measure(PosterCopy.HERO, heroStyle(sp), maxLines = 1, softWrap = false).size.width
            fun heroH(sp: Float) = measurer.measure(PosterCopy.HERO, heroStyle(sp), maxLines = 1, softWrap = false).size.height + (18.dp + 5.dp).roundToPx()
            var fill = HERO_MAX_SP
            while (fill > HERO_FLOOR_SP && heroW(fill) > textRoom) fill -= 1f
            fun line(t: String, style: androidx.compose.ui.text.TextStyle, lines: Int) = measurer.measure(t, style, maxLines = lines, constraints = Constraints(maxWidth = (widthPx - (16.dp).roundToPx()).coerceAtLeast(1))).size.height + 6.dp.roundToPx()
            val banners = (place?.let { line(it.lowercase(), provider, 1) } ?: 0) + (verifiedCaption?.let { line(it, caption, 1) } ?: 0) +
                PosterCopy.FACE_CLAIMS.sumOf { line(it, claim, 2) }
            val room = heightPx - banners - (PosterGeometry.FRAME * 2).roundToPx()
            when {
                room - heroH(fill) >= ART_MIN.roundToPx() -> FacePlan(fill, art = hero != null)
                else -> {
                    var sp = fill
                    while (sp > HERO_FLOOR_SP && heroH(sp) > room) sp -= 1f
                    FacePlan(sp.takeIf { heroH(it) <= room }, art = false)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().border(PosterGeometry.FRAME, b.frame).testTag("poster.face")) {
        plan.heroSp?.let { sp ->
            Box(Modifier.fillMaxWidth().background(b.hero.fill).padding(top = 8.dp, bottom = 10.dp, start = HERO_SIDE, end = HERO_SIDE), contentAlignment = Alignment.Center) {
                Box(Modifier.testTag("poster.hero")) { // the hard shadow, then the outlined lettering
                    OutlinedHeavy(PosterCopy.HERO, sp.sp, b.heroShadow, outline = 0.dp, outlineColour = b.outline, textAlign = TextAlign.Center, line = 0.92f, maxLines = 1, modifier = Modifier.offset(5.dp, 5.dp))
                    OutlinedHeavy(PosterCopy.HERO, sp.sp, b.hero.ink, outline = 3.dp, outlineColour = b.outline, textAlign = TextAlign.Center, line = 0.92f, maxLines = 1)
                }
            }
        }
        place?.let { HeavyText(it.lowercase(), provider, b.faceProvider.ink, maxLines = 1, modifier = Modifier.fillMaxWidth().background(b.faceProvider.fill).padding(horizontal = 8.dp, vertical = 3.dp)) }
        verifiedCaption?.let { HeavyText(it, caption, b.faceCaption.ink, maxLines = 1, modifier = Modifier.testTag("poster.faceCaption").fillMaxWidth().background(b.faceCaption.fill).padding(horizontal = 8.dp, vertical = 3.dp)) }
        for ((i, line) in PosterCopy.FACE_CLAIMS.withIndex()) { val ink = b.faceClaims[i % b.faceClaims.size]
            HeavyText(line, claim, ink.ink, maxLines = 2, modifier = Modifier.fillMaxWidth().background(ink.fill).padding(horizontal = 8.dp, vertical = 3.dp)) }
        Box(Modifier.weight(1f).fillMaxWidth().background(b.faceGround[0]).drawBehind {
            // the can's diagonal stripes: the second ground colour, 19 dp bands at 45°
            val w = 19.dp.toPx(); var x = -size.height
            while (x < size.width) { val p = Path(); p.moveTo(x, size.height); p.lineTo(x + size.height, 0f); p.lineTo(x + size.height + w, 0f); p.lineTo(x + w, size.height); p.close()
                drawPath(p, b.faceGround[1]); x += 2 * w }
        }) {
            // the mock's figure: 380 px of a 320 px phone (×1.28 = 488 dp), its middle at 58% across, its foot 150 px (193 dp) past
            // the panel's (cut at the ground's edge). It never rises above its own ground: where the ground is shorter than
            // the figure's visible part it scales down to fit, and it is not drawn at all when the plan gave its room away.
            // The figure is the Layout's child, so its node's bounds are where it is drawn (a test can see what it covers). Its
            // foot is cut at the ground's edge: below the face the composer block does not reach the window's foot, and the
            // Hidden theme art's shoes showed under it, over the navigation bar (1.2.0 hidden theme art renders, 2026-12-01).
            if (plan.art && hero != null) androidx.compose.ui.layout.Layout(content = { Image(painterResource(hero.full), null, modifier = Modifier.testTag("poster.figure").semantics { themeArtRes = hero.full }) },
                modifier = Modifier.matchParentSize().clipToBounds()) { ms, c ->
                val full = FIGURE.roundToPx(); val drop = FIGURE_DROP.roundToPx()
                // it keeps FIGURE_TOP_GAP below the lines above it, so its tilt never reaches up to them (the sweep at 2.0×)
                val k = ((c.maxHeight - FIGURE_TOP_GAP.roundToPx()).toFloat() / (full - drop)).coerceIn(0f, 1f)
                val h = (full * k).toInt().coerceAtLeast(1)
                val p = ms[0].measure(Constraints(minHeight = h, maxHeight = h))
                layout(c.maxWidth, c.maxHeight) {
                    p.placeWithLayer((c.maxWidth - p.width) / 2 + (c.maxWidth * 0.08f).toInt(), c.maxHeight - h + (drop * k).toInt()) { rotationZ = -3f }
                } }
        }
    }
}

/** What the poster face shows at its size: the hero's size (null: no hero) and whether the hero art has room. */
private data class FacePlan(val heroSp: Float?, val art: Boolean)
/** The hero fills the width from at most [HERO_MAX_SP], never under [HERO_FLOOR_SP]; [HERO_SIDE] each side; the art needs [ART_MIN] of ground. */
const val HERO_MAX_SP = 96f
const val HERO_FLOOR_SP = 28f
val HERO_SIDE = 12.dp
val ART_MIN = 120.dp

/** The title peek's height cap and the peek art's aspect (389 × 499, the mock's slot); the stamp's size at 1.0× text; the figure's size and drop. */
val PEEK_MAX = 64.dp
const val PEEK_ASPECT = 389f / 499f
val STAMP = 58.dp
/** The starburst's word: never below the cells strip's caption size ([CAPTION_SP]). */
const val STAMP_TEXT_SP = 14f
const val CAPTION_SP = 13f
/** The trailing control's column at the title bar's right end (its 44 dp target and the row's padding): nothing sits under it. */
val CONTROL_COLUMN = 48.dp
/** The controls row's height (the 44 dp controls) and the starburst's smallest size. */
val CONTROLS_ROW = 44.dp
val STAMP_MIN = 56.dp
/** The peek's width beside a starburst: it fits inside [CONTROL_COLUMN], so the two never meet. */
val PEEK_BESIDE_STAMP = 44.dp
val FIGURE = 488.dp
/** The room the figure leaves between its top and the face's last line above its ground. */
val FIGURE_TOP_GAP = 12.dp
/** The plain layout's empty chat: the hero art's height cap, above the moon. */
val HERO_MAX = 220.dp
val FIGURE_DROP = 193.dp

/** The lead line's text style (on a poster panel: [PosterGeometry.LEAD_SCALE]; else 1.3×), for drawing it and for measuring it. */
@Composable
fun leadStyle(bodySize: androidx.compose.ui.unit.TextUnit): androidx.compose.ui.text.TextStyle =
    if (LocalPosterPanel.current != null) heavyStyle(bodySize * PosterGeometry.LEAD_SCALE, 1.15f).copy(platformStyle = null, lineHeightStyle = null)
    else heavyStyle(bodySize * 1.3f, 1.25f).copy(platformStyle = null, lineHeightStyle = null)

/** The lead for [markdown] at [widthPx]: measured with [measurer] at [style], at most [ReplyLead.MAX_LINES] lines. */
fun leadFor(markdown: String, measurer: androidx.compose.ui.text.TextMeasurer, style: androidx.compose.ui.text.TextStyle, widthPx: Int): ReplyLead.Split? {
    LeadMeasures.count++
    return ReplyLead.split(markdown) { t -> measurer.measure(t, style, constraints = Constraints(maxWidth = widthPx)).lineCount <= ReplyLead.MAX_LINES }
}

/** How many lead splits were measured (a test's count: the split runs once per reply, not per token). */
object LeadMeasures { @Volatile var count = 0 }
