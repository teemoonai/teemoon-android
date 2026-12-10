// design: Android leads (1.2.0 themes; ThemeEngine.kt). The block pieces the axes share, all theme data read from the
//         palette's [BlockInks] (ThemeColors.blocks) and the typography's block face ([ThemeType.heavy]): heavy lettering,
//         banners (the BANNER title's list sections, the HEADINGS reply treatment), the lead line (LEAD), the markers
//         (MARKERS) and the poster's composer block. Built from the coconut can's variants (pm's v2 / v3 mocks, the maintainer
//         2026-11-30; variants/120-coconut-v4), with every colour and face moved onto an axis: nothing here names a theme.
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The palette's block inks in force (this mode's; a palette without its own derives them, [BlockInks.derive]). */
@Composable
fun blockInks(): BlockInks = LocalTheme.current.colors(TeemoonColors.palette.dark).blockInks()

/**
 * The block face at [size]: the typography's [ThemeType.heavy] at its weight; else its display face (at the weight it
 * ships); else the system font, black. No font padding: a CJK face's metrics padded every heavy line by about a fifth.
 */
@Composable
internal fun heavyStyle(size: TextUnit, line: Float = 1.05f): TextStyle {
    val t = LocalThemeAxes.current.type
    val (family, weight) = when {
        t.heavy != null -> t.heavy to t.heavyWeight
        t.display != null -> t.display to FontWeight.Normal
        else -> null to FontWeight.Black
    }
    return TextStyle(fontFamily = family, fontWeight = weight,
        fontSize = size, lineHeight = size * line, letterSpacing = (-0.3).sp,
        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.None))
}

/**
 * Heavy text laid out at its line height, as the mock's CSS (line-height 1.05) lays it: Compose keeps a line at least as
 * tall as the font's own ascent and descent, and Noto Sans SC's (made for Han) made every banner about a quarter taller
 * than the mock's. The text is measured whole, reported as lines × line height, centred, and drawn unclipped.
 */
@Composable
fun HeavyText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, textAlign: TextAlign? = null) {
    var lines by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(1) }
    val linePx = with(LocalDensity.current) { style.lineHeight.toPx() }
    Text(text, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis, textAlign = textAlign, onTextLayout = { lines = it.lineCount },
        modifier = modifier.layout { m, c ->
            val p = m.measure(c.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
            val h = kotlin.math.min(p.height, kotlin.math.round(linePx * lines).toInt()).coerceAtLeast(c.minHeight)
            layout(p.width, h) { p.place(0, (h - p.height) / 2) }
        })
}

/** Heavy text with an [outlineColour] outline under the fill (the can's 鲜榨): [outline] is how far it shows outside each glyph. */
@Composable
fun OutlinedHeavy(text: String, size: TextUnit, fill: Color, outline: Dp, outlineColour: Color, modifier: Modifier = Modifier, maxLines: Int = 3, textAlign: TextAlign? = null, line: Float = 1.05f) {
    val w = with(LocalDensity.current) { outline.toPx() } * 2
    Box(modifier) {
        HeavyText(text, heavyStyle(size, line).copy(drawStyle = Stroke(width = w, join = StrokeJoin.Round)), outlineColour, maxLines = maxLines, textAlign = textAlign)
        HeavyText(text, heavyStyle(size, line), fill, maxLines = maxLines, textAlign = textAlign)
    }
}

/** A banner: heavy text on a solid block, square, framed where its ink says (the mock's .hd: 4 / 9 / 3 px). */
@Composable
fun BlockBanner(text: String, ink: BannerInk, size: TextUnit, modifier: Modifier = Modifier, maxLines: Int = 2, extra: Dp = 0.dp) {
    Box(modifier.fillMaxWidth().background(ink.fill).then(if (ink.frame != null) Modifier.border(PosterGeometry.FRAME, ink.frame) else Modifier)
        .padding(start = 12.dp, end = 12.dp, top = 5.5.dp + extra, bottom = 4.dp + extra)) {
        HeavyText(text, heavyStyle(size), ink.ink, maxLines = maxLines)
    }
}

/**
 * Where the trust caption goes on a BANNER title (pm 2026-11-30, option a): in the banner only while the state is ok or
 * still checking and no incident colours the lock; on ANY degraded state (advisory, failed, neutral, the incident's orange
 * lock) it leaves the banner and shows under it on the plain ground in its own trust colour, as on every other title.
 */
object BannerCaption {
    fun inBanner(tone: TrustTone?, incidentOrange: Boolean): Boolean =
        !incidentOrange && (tone == TrustTone.OK || tone == TrustTone.VERIFYING)
}

/** Reply heading [index] as a banner ([ReplyMark.HEADINGS]): the outlined hero, then the palette's two heading banners, in turn. */
@Composable
fun BannerHeading(text: String, index: Int) {
    val t = text.lowercase()
    val b = blockInks()
    val m = Modifier.padding(top = if (index == 0) 0.dp else 4.dp, bottom = 3.dp)
    when (index % 3) {
        // the mock's 30 px with a 4 px stroke (2 px showing outside) → 41 sp, 2.75 dp
        0 -> Box(m.fillMaxWidth().background(b.hero.fill).border(PosterGeometry.FRAME, b.frame).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.5.dp)) {
            OutlinedHeavy(t, 41.sp, b.hero.ink, outline = 2.75.dp, outlineColour = b.outline) }
        1 -> BlockBanner(t, b.headings[0], 26.sp, m)                                          // 19 px
        else -> BlockBanner(t, b.headings[1], 22.sp, m.padding(vertical = 0.dp), extra = 2.dp)   // 16 px
    }
}

/** A list's section label as a banner (the BANNER title), alternating the palette's two section banners. */
@Composable
fun BannerSection(text: String, index: Int) {
    val b = blockInks().sections
    BlockBanner(text.lowercase(), b[index % b.size], 22.sp, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp), maxLines = 1)
}

/** Inside the poster's composer block: the palette's light set (a light field on the block, ComposerSurface), no shadow anywhere. */
@Composable
fun PosterComposerTheme(content: @Composable () -> Unit) = TeemoonTheme(theme = LocalTheme.current, dark = ComposerSurface.dark(LocalTheme.current, TeemoonColors.palette.dark)) {
    val ls = LocalLightStyle.current
    androidx.compose.runtime.CompositionLocalProvider(LocalLightStyle provides ls?.copy(controlElevation = 0.dp, cardElevation = 0.dp)) { content() }
}

/**
 * The lead line ([ReplyMark.LEAD]). The rule, plainly:
 * - a reply whose first line opens a list ("- ", "* ", "+ ", "1. "), a heading ("#"), a quote (">"), code ("```") or a
 *   table ("|") has no lead line: it renders as it is;
 * - otherwise the lead is the first paragraph's first sentence — up to and including the first . ! or ? that is followed
 *   by a space or ends the paragraph — or the paragraph's first line, whichever is shorter;
 * - the lead's words are exactly the reply's: inline markup (**, __, `, *x*, _x_, [text](url) → text) is dropped, not
 *   rewritten; the rest of the reply follows as it was.
 * A full stop inside a number ("4.5") does not end a sentence; one after an abbreviation ("e.g. ") does.
 */
object ReplyLead {
    data class Split(val lead: String, val rest: String)
    const val MAX_LINES = 3

    private val opensBlock = Regex("""^(\s{0,3}([-*+]\s|\d+[.)]\s|#|>|```|~~~|\|))""")

    /** The lead with no width limit (every candidate fits). */
    fun split(markdown: String): Split? = split(markdown) { true }

    /**
     * v4c (pm 2026-11-30): the lead is set big, so at most 3 lines ([fits] measures that with the real text layout). The
     * first sentence when it fits; else the sentence up to its first clause break (",", "—", "–", " - "), punctuation kept,
     * when THAT fits; else no lead. The words never change: only which part is big.
     */
    fun split(markdown: String, fits: (String) -> Boolean): Split? {
        val text = markdown.trimStart()
        if (text.isEmpty() || opensBlock.containsMatchIn(text.lineSequence().first())) return null
        val paragraphEnd = text.indexOf("\n\n").let { if (it < 0) text.length else it }
        val paragraph = text.substring(0, paragraphEnd)
        val lineEnd = paragraph.indexOf('\n').let { if (it < 0) paragraph.length else it }
        var sentenceEnd = -1
        for (i in paragraph.indices) if (paragraph[i] in ".!?" && (i + 1 == paragraph.length || paragraph[i + 1].isWhitespace())) { sentenceEnd = i + 1; break }
        val end = if (sentenceEnd in 1..lineEnd) sentenceEnd else lineEnd
        val whole = strip(text.substring(0, end).trim())
        if (fits(whole)) return Split(whole, text.substring(end).trimStart())
        // too long: up to the first clause break inside it (",", "—", "–", " - "), the punctuation kept with the lead
        val brk = Regex(""",|—|–| - """).find(text.substring(0, end)) ?: return null
        val cut = if (brk.value == " - ") brk.range.first + 2 else brk.range.last + 1
        val clause = strip(text.substring(0, cut).trim())
        return if (clause.isNotEmpty() && fits(clause)) Split(clause, text.substring(cut).trimStart()) else null
    }

    /**
     * Whether the lead can be decided now: a finished reply always; mid-stream once its first line is whole (a newline) or
     * its first sentence has ended — a . ! or ? followed by a space (one at the very end may still be "4.5").
     */
    fun ready(markdown: String, streaming: Boolean): Boolean {
        if (!streaming) return true
        val t = markdown.trimStart()
        if ('\n' in t) return true
        for (i in 0 until t.length - 1) if (t[i] in ".!?" && t[i + 1].isWhitespace()) return true
        return false
    }

    /** A decided lead, held for the rest of the stream: the lead (null: none) and how far into the trimmed reply the rest starts. */
    class Held private constructor(val lead: String?, private val cut: Int, private val prefix: String) {
        /** Whether [markdown] is still the reply this was decided on (a Think Harder answer in the same place is not). */
        fun holds(markdown: String): Boolean = markdown.trimStart().startsWith(prefix)
        /** The rest of [markdown] after the lead, as the stream goes on (the reply only grows at its end). */
        fun restOf(markdown: String): String = markdown.trimStart().let { if (cut <= it.length) it.substring(cut).trimStart() else "" }
        companion object {
            fun of(markdown: String, split: Split?): Held {
                val t = markdown.trimStart()
                return if (split == null) Held(null, 0, t.take(1)) else (t.length - split.rest.length).let { Held(split.lead, it, t.substring(0, it)) }
            }
        }
    }

    /** The words without their inline markup. */
    fun strip(s: String): String = s
        .replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1")
        .replace("**", "").replace("__", "").replace("`", "")
        .replace(Regex("""(?<![\w*])\*(?!\s)([^*]+?)\*(?![\w*])"""), "$1")
        .replace(Regex("""(?<![\w_])_(?!\s)([^_]+?)_(?![\w_])"""), "$1")
}

/**
 * The lead line ([ReplyMark.LEAD]): the reply's first sentence in the block face. On a poster panel, the panel's lead colour
 * at [PosterGeometry.LEAD_SCALE], outlined where the panel says; elsewhere 1.3× the body in the palette's lead colour.
 */
@Composable
fun ReplyLeadLine(text: String, bodySize: TextUnit) {
    // the face's own line height (not HeavyText's tight one): a lead runs to several lines, and at the largest text Noto's
    // tall glyphs drew into the paragraph under it when the lines were squeezed to 1.2
    val panel = LocalPosterPanel.current
    if (panel != null) {
        Box(Modifier.testTag("reply.lead")) {
            // never cut: the lead is the reply's own words, so it takes every line it needs
            if (panel.leadOutline != null) OutlinedHeavy(text, bodySize * PosterGeometry.LEAD_SCALE, panel.lead, outline = 1.5.dp, outlineColour = panel.leadOutline, maxLines = Int.MAX_VALUE, line = 1.15f)
            else Text(text, style = heavyStyle(bodySize * PosterGeometry.LEAD_SCALE, 1.15f).copy(platformStyle = null, lineHeightStyle = null), color = panel.lead)
        }
        return
    }
    Text(text, style = heavyStyle(bodySize * 1.3f, 1.25f).copy(platformStyle = null, lineHeightStyle = null), color = blockInks().lead, modifier = Modifier.testTag("reply.lead"))
}

/** A marker bullet ([ReplyMark.MARKERS]): a small solid square in the palette's marker colour. */
@Composable
fun MarkerBullet(style: TextStyle) =
    Text("■", style = style.copy(fontSize = style.fontSize * 0.7f), color = blockInks().marker, modifier = Modifier.padding(end = 8.dp))

/** A marker number: its digits on a block. */
@Composable
fun MarkerNumber(n: Int, style: TextStyle) {
    val ink = blockInks().markerNumber
    Box(Modifier.padding(end = 8.dp).background(ink.fill).padding(horizontal = 5.dp)) {
        Text("$n", style = style.copy(fontWeight = FontWeight.Black, fontSize = style.fontSize * 0.85f), color = ink.ink)
    }
}

/** A marker quote: a thick block bar down the left, the text beside it. */
@Composable
fun MarkerQuote(text: String, style: TextStyle) {
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
        Box(Modifier.width(6.dp).fillMaxHeight().background(blockInks().quoteBar))
        Text(text, style = style, color = TeemoonColors.label, modifier = Modifier.padding(start = 12.dp))
    }
}
