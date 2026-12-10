// The theme layout sweep's engine (the maintainer via pm, 2026-11-30: "the scroll to last button interferes with cat. Can you just
// run through the themes programmatically to find these kinds of bugs and fix rather than me"). One case is one screen in
// one state, drawn in one theme, mode and font scale; what it collects comes from the semantics tree (bounds, text
// layouts, test tags) and from the rendered frame (the background's pattern in the window's insets). Robolectric with
// native graphics, in the motion package so it runs in testDebugMotionCheck's JVM, never beside Paparazzi: the jump button
// only shows after a real scroll of the real chat, which a one-frame Paparazzi snapshot cannot do.
package ai.teemoon.app.motion

import ai.teemoon.app.CharacterSeat
import ai.teemoon.app.JumpBeckon
import ai.teemoon.app.JumpCharacterGeometry
import ai.teemoon.app.JumpCharacterBeckon
import ai.teemoon.app.JumpCharacterBob
import ai.teemoon.app.JumpCharacterIdle
import ai.teemoon.app.JumpCharacterPose
import ai.teemoon.app.ThemeArtRes
import ai.teemoon.app.JumpPose
import ai.teemoon.app.JumpReactions
import ai.teemoon.app.MascotMotion
import ai.teemoon.app.PatternKind
import ai.teemoon.app.TITLE_TEXT_TAG
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.TitleStyle
import ai.teemoon.app.contrastRatio
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** What a finding is: (a) decoration over a keep-clear bound, (b) clipped text, (c) a small or off-screen target, and the title and background checks. */
enum class FindingKind { DECORATION, CLIPPED, TARGET, TITLE, BACKGROUND,
    /** Text contrast measured on the rendered pixels (RenderedContrast): the glyph against what is really behind it. */
    CONTRAST_RENDERED,
    /** A gap between turns off the default theme's spacing token by more than 4dp. */
    GAP,
    /** Recorded, never failing: a check waiting on another branch (the jump character, feat/120-jump-characters). */
    PENDING }

data class Finding(val kind: FindingKind, val case: String, val detail: String)

/** The fake window the sweep lays every case in: status and navigation bars of these heights, in dp. */
object SweepWindow {
    const val STATUS = 24f
    const val NAV = 24f
    const val IME = 300f
}

/**
 * The allow-list: what intersects, ellipsizes or measures small BY DESIGN, each with its reason. A real collision is never
 * added here; it is fixed in the engine or the layout.
 */
object SweepAllow {
    /** Decorations drawn BEHIND text whose contrast ThemeContrastTest already holds: they are not collected as decoration. */
    val behindText = mapOf(
        "theme.pattern" to "the dot and stripe patterns sit behind all text; ThemeContrastTest holds every text pair over them",
        "palm" to "the coconut can's palm is a background silhouette behind the transcript; ThemeContrastTest holds the text over it",
    )
    /** A hint, not content, with its own floor of 3:1 (the composer's placeholder; the maintainer 2026-11-30). */
    val hintFloor = mapOf("composer.placeholder" to "the composer's placeholder: ~3:1 by design (ThemeColors.placeholder), dimmer than ink2")

    /** Text not on screen to read at rest: a swipe row's action sits behind the row until it is swiped. */
    // a swipe row's action, read once swiped; and the appearance grid's miniatures (ThemeGridGeometry.MINI_TAG): a picture of a
    // chat, scaled to half size, cleared from TalkBack, whose own text each theme's chat case reads at full size (the miniature's
    // antialiased glyphs read 2.5:1 where the chat's own read 3.1)
    val notReadable = setOf("swipe.action", ai.teemoon.app.ThemeGridGeometry.MINI_TAG)

    /** Tags whose single-line text ellipsizes by design (titles and previews), with the tag of an ancestor or the node. */
    val ellipsizeTags = mapOf(
        "chat.titleBlock" to "the chat's title is one line and ellipsizes (after the themed title's shrink-to-fit)",
        "threads.list" to "a chat row's title and preview are one line each and ellipsize",
        TITLE_TEXT_TAG to "a themed title is one line and ellipsizes once it has shrunk to its floor",
        "chat.trustChip" to "the trust caption is one line under the title",
        "chat.whereChip" to "the where chip's model name gives way to the panel's width (COMPOSER_PANEL.md)",
        "sources.text" to "a source's path crumb is one line, its title and snippet two (GroundingSourcesView, iOS's two lines of snippet)",
        "row.subtitle" to "a list row's caption is at most two lines and ellipsizes (DesignKit's row: the where sheet's model captions at font 1.5 and 2.0)",
    )
}

data class Box(val tag: String, val r: Rect)

/** Which text a case's rendered-contrast check reads: none, the whole screen, a tag's subtree, or the dialogs over it. */
sealed interface ContrastScope {
    data object None : ContrastScope
    data object All : ContrastScope
    data object Dialogs : ContrastScope
    data class Tag(val tag: String) : ContrastScope
    /** Every subtree under each of [tags] (all their nodes, not the first), less any whose bounds meet the [over] node's (a card drawn over them). */
    data class Tags(val tags: List<String>, val over: String? = null) : ContrastScope
}

/** The jump character's tag on feat/120-jump-characters. */
const val CHARACTER_TAG = "chat.jumpCharacter"

class SweepCollector(private val rule: ComposeContentTestRule) {
    private val d get() = rule.density.density

    private fun all(): List<SemanticsNode> {
        val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        val out = ArrayList<SemanticsNode>()
        // a theme grid miniature (ThemeGrid.kt) is a picture of a chat: its nodes are not the page's (cleared for TalkBack,
        // but the unmerged tree still lists them), so the walk stops at it; the mini itself counts as the cell's
        fun walk(n: SemanticsNode) { out += n; if (n.config.getOrNull(SemanticsProperties.TestTag) != ai.teemoon.app.ThemeGridGeometry.MINI_TAG) n.children.forEach(::walk) }
        roots.forEach(::walk)
        return out
    }

    private fun SemanticsNode.tag(): String? = config.getOrNull(SemanticsProperties.TestTag)
    private fun SemanticsNode.clipped(): Rect = boundsInWindow.let { Rect(it.left / d, it.top / d, it.right / d, it.bottom / d) }
    private fun SemanticsNode.unclipped(): Rect {
        val c = layoutInfo.coordinates
        val b = c.findRootCoordinates().localBoundingBoxOf(c, clipBounds = false)
        return Rect(b.left / d, b.top / d, b.right / d, b.bottom / d)
    }
    /** Compose's own touch bounds (a pointer target under 48dp is hit over 48dp); internal in compose-ui, so read by name. */
    private fun SemanticsNode.touch(): Rect {
        val m = SemanticsNode::class.java.methods.firstOrNull { it.name.startsWith("getTouchBoundsInRoot") && it.parameterCount == 0 }
        val r = (m?.invoke(this) as? Rect) ?: return unclipped()
        return Rect(r.left / d, r.top / d, r.right / d, r.bottom / d)
    }
    private fun SemanticsNode.ancestors(): Sequence<SemanticsNode> = generateSequence(parent) { it.parent }
    private fun SemanticsNode.inScroller(): Boolean = ancestors().any { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) || it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }
    private fun SemanticsNode.tags(): List<String> = (sequenceOf(this) + ancestors()).mapNotNull { it.tag() }.toList()

    fun firstTag(tag: String): Rect? = all().firstOrNull { it.tag() == tag }?.unclipped()

    /** Every check on the screen as laid out now. [theme] / [dark] for the title's contrast; [chat]: the chat screen's own checks. */
    fun check(case: String, theme: ThemeSpec, dark: Boolean, chat: Boolean, title: String?): Pair<List<Finding>, List<Box>> {
        val nodes = all()
        val out = ArrayList<Finding>()
        val boxes = ArrayList<Box>()
        val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped()
        val panel = nodes.firstOrNull { it.tag() == "chat.panel" }?.unclipped()
        val titleBar = nodes.firstOrNull { it.tag() == "chat.titleBar" }?.unclipped()
        // transcript rows are drawn only between the title block and the composer block: past either they are under a solid ground
        val mascotNode = nodes.firstOrNull { it.tag() == "theme.mascot" }
        val bandTop = titleBar?.bottom ?: root.top
        // the transcript runs on behind the character's strip down to the composer's edge fade (the maintainer 2026-12-01: the fade is
        // at the composer's top, as on iOS); the character is drawn in front of it
        val bandBottom = panel?.let { p -> p.top - 4f } ?: root.bottom
        fun visible(n: SemanticsNode, r: Rect): Rect? {
            if (r.width <= 0.5f || r.height <= 0.5f) return null
            if ("chat.transcript" !in n.tags()) return r
            val c = Rect(r.left, maxOf(r.top, bandTop), r.right, minOf(r.bottom, bandBottom))
            return if (c.height <= 0.5f) null else c
        }

        // ── decoration ──
        val decorations = ArrayList<Pair<String, Rect>>()
        mascotNode?.let { m ->
            // a stander is drawn whole, in front of the composer (the maintainer 2026-12-01): all of it counts; a peeker's part below
            // the composer's top edge is behind the opaque composer (the maintainer's pick 2026-12-01), so only the part above counts
            val surface = nodes.firstOrNull { it.tag() == "poster.composer" }?.clipped() ?: panel
            val r = m.unclipped().let { u -> if (surface != null) Rect(u.left, u.top, u.right, minOf(u.bottom, surface.top)) else u }
            if (r.height > 0f) decorations += "mascot" to r
        }
        nodes.firstOrNull { it.tag() == "chat.moon" }?.let { decorations += "moon" to it.unclipped() }
        // the hero art (pm, final 2026-12-01: never covered by the jump character): the figure as drawn (clipped to its ground)
        // and the plain layout's art. The banner's peek is PosterTrustTest's (its cell against the stamp and the date cell).
        nodes.firstOrNull { it.tag() == "poster.figure" }?.let { n -> val r = n.clipped(); if (r.height > 0.5f && r.width > 0.5f) decorations += "hero art" to r }
        nodes.firstOrNull { it.tag() == "chat.hero" }?.let { decorations += "hero art" to it.unclipped() }
        decorations.forEach { boxes += Box("decoration:${it.first}", it.second) }

        // ── keep-clear ──
        val keep = ArrayList<Triple<String, Rect, SemanticsNode>>()
        for (n in nodes) {
            val tag = n.tag()
            val clickable = n.config.contains(SemanticsActions.OnClick) && n.config.getOrNull(SemanticsProperties.Disabled) == null
            val trust = tag in setOf("title.lock", "title.lockOpen", "chat.trustChip") || tag?.startsWith("incident") == true
            val text = n.config.contains(SemanticsProperties.Text)
            if (!clickable && !trust && !text) continue
            val r = visible(n, n.clipped()) ?: continue
            val label = when { clickable -> "target"; trust -> "trust"; else -> "text" } + ":" + (tag ?: n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(24) ?: "?")
            keep += Triple(label, r, n)
            boxes += Box(label, r)
        }

        // (a) decoration over a keep-clear bound
        for ((dn, dr) in decorations) for ((kn, kr, kNode) in keep) {
            // a mascot character's drawing is its own jump target's (feat/120-jump-characters: the mascot IS the control), never over another
            if (dn == "mascot" && kn == "target:chat.jumpCharacter") continue
            // the character is drawn in front of the transcript scrolling behind it (iOS's way; 2026-12-01): the transcript's
            // own rows (text, a bubble's target) passing under it are not a collision; at rest the list keeps them above it
            if (dn == "mascot" && "chat.transcript" in kNode.tags()) continue
            val i = dr.intersect(kr)
            if (i.width > 0.5f && i.height > 0.5f) out += Finding(FindingKind.DECORATION, case, "$dn over $kn (${fmt(i.width)}×${fmt(i.height)} dp)")
        }

        // (b) clipped text
        for (n in nodes) {
            if (!n.config.contains(SemanticsProperties.Text)) continue
            visible(n, n.clipped()) ?: continue
            val r = layout(n) ?: continue
            val ellipsized = r.lineCount > 0 && r.isLineEllipsized(r.lineCount - 1)
            // overflow past the layout by more than a pixel (a glyph's sub-pixel ascent past a tight line box is not clipping)
            // (a centred or ellipsized paragraph is laid out at the full width and drawn into the node; a line's own width is what counts)
            val over = r.multiParagraph.height - r.size.height > 1f || (0 until r.lineCount).any { r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1f }
            if (!ellipsized && !over) continue
            val capped = r.layoutInput.maxLines <= 2 && r.layoutInput.overflow == TextOverflow.Ellipsis
            if (capped && n.tags().any { it in SweepAllow.ellipsizeTags }) continue
            val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(40)
            out += Finding(FindingKind.CLIPPED, case, "\"$text\" ${if (ellipsized) "ellipsized" else "overflows"} (maxLines ${r.layoutInput.maxLines}${n.tag()?.let { ", $it" } ?: ""})")
        }

        // (c) targets: at least 48dp each way (Compose's touch bounds), and on screen
        for ((kn, _, n) in keep) {
            if (!kn.startsWith("target:")) continue
            val t = n.touch()
            if (t.width < 47.5f || t.height < 47.5f) out += Finding(FindingKind.TARGET, case, "$kn is ${fmt(t.width)}×${fmt(t.height)} dp")
            if (!n.inScroller()) {
                val u = n.unclipped()
                if (u.left < root.left - 0.5f || u.right > root.right + 0.5f || u.top < root.top - 0.5f || u.bottom > root.bottom + 0.5f)
                    out += Finding(FindingKind.TARGET, case, "$kn is off screen (${fmt(u.left)},${fmt(u.top)}–${fmt(u.right)},${fmt(u.bottom)})")
            }
        }

        // ── the art: never a placeholder or a stock fallback; nothing at all for hero art none (pm 2026-11-30) ──
        for (n in nodes) {
            val res = n.config.getOrNull(ai.teemoon.app.ThemeArtRes) ?: continue
            val name = runCatching { androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().resources.getResourceEntryName(res) }.getOrDefault("?")
            if (Regex("placeholder|fallback|stock|default", RegexOption.IGNORE_CASE).containsMatchIn(name)) out += Finding(FindingKind.DECORATION, case, "placeholder art drawn: $name (${n.tag()})")
            if (theme.hero == null && n.tag() in setOf("chat.hero", "poster.figure", "banner.peek")) out += Finding(FindingKind.DECORATION, case, "hero art drawn with hero art none: $name (${n.tag()})")
        }

        // ── the chat's title ──
        if (chat && title != null) out += titleChecks(case, theme, dark, nodes, title)
        return out to boxes
    }

    private fun layout(n: SemanticsNode): TextLayoutResult? {
        val got = ArrayList<TextLayoutResult>()
        n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(got)
        return got.firstOrNull()
    }

    /** The title's fill against the ground, its end clear of the chevron, and (a sticker) its edge not merging letters. */
    private fun titleChecks(case: String, theme: ThemeSpec, dark: Boolean, nodes: List<SemanticsNode>, title: String): List<Finding> {
        val out = ArrayList<Finding>()
        val p = theme.palette(dark)
        val ratio = contrastRatio(p.title, p.background)
        if (ratio < 4.5) out += Finding(FindingKind.TITLE, case, "title fill ${hex(p.title)} on ${hex(p.background)} reads ${"%.2f".format(ratio)}:1")
        val block = nodes.firstOrNull { it.tag() == "chat.titleBlock" } ?: return out
        fun inBlock(n: SemanticsNode) = generateSequence(n) { it.parent }.any { it.id == block.id }
        val text = nodes.firstOrNull { inBlock(it) && it.config.getOrNull(SemanticsProperties.Text)?.joinToString() == title } ?: return out + Finding(FindingKind.TITLE, case, "the title's text node is not found")
        val chevron = nodes.firstOrNull { inBlock(it) && it.tag() == "title.chevron" }?.unclipped()
        val r = layout(text) ?: return out
        val box = text.unclipped()
        val sticker = theme.title == TitleStyle.STICKER
        val edge = if (sticker) ai.teemoon.app.StickerEdge.of(dark).stroke.value / 2f else 0f
        if (chevron != null) {
            // the drawn end: the last line's right (the ellipsis, when it truncates) plus the sticker's outside edge
            // a centred single line draws centred in the node (Compose lays it out at the full width, so getLineRight is not in
            // the node's frame): its drawn end is the node's centre plus half the line, the ellipsis included
            val line = minOf(r.getLineRight(0) - r.getLineLeft(0), r.size.width.toFloat()) / d
            val end = box.left + box.width / 2 + line / 2 + edge
            val gap = chevron.left - end
            if (gap < 2f) out += Finding(FindingKind.TITLE, case, "the title's end is ${fmt(gap)} dp from the chevron (needs 2)")
        }
        // the title's slot (the maintainer's iPhone, mochi dark, 2026-11-30: a long sticker title ran under the settings button and off
        // screen): the drawn title, and the whole title block, never meet either title-bar control's 48dp touch target, and
        // stay inside the window
        val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped()
        val bar = nodes.firstOrNull { it.tag() == "chat.titleBar" }
        val controls = nodes.filter { n -> bar != null && !inBlock(n) && n.config.contains(SemanticsActions.OnClick) &&
            generateSequence(n) { it.parent }.any { it.id == bar.id } }.map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() to it.touch() }
        val drawn = if (theme.title == TitleStyle.BANNER) run {
            // a BANNER title (ThemePoster.kt) is LEFT-aligned heavy lettering, laid out in a line box taller than its slot (the
            // block face's tall metrics): the centred estimate below does not describe it, so read the glyphs' own drawn bounds
            // from its layout (the visible text, the ellipsis included)
            val end = r.getLineEnd(r.lineCount - 1, visibleEnd = true)
            val g = r.getPathForRange(0, end).getBounds()
            Rect(box.left + g.left / d, box.top + g.top / d, box.left + g.right / d, box.top + g.bottom / d)
        } else run {
            val line = minOf(r.getLineRight(0) - r.getLineLeft(0), r.size.width.toFloat()) / d
            Rect(box.left + box.width / 2 - line / 2 - edge, box.top, box.left + box.width / 2 + line / 2 + edge, box.bottom)
        }
        for ((what, frame) in listOf("the title" to drawn, "the title block" to block.unclipped())) {
            if (frame.left < root.left - 0.5f || frame.right > root.right + 0.5f) out += Finding(FindingKind.TITLE, case, "$what runs off the window (${fmt(frame.left)}–${fmt(frame.right)} dp)")
            for ((name, t) in controls) {
                val i = frame.intersect(t)
                if (i.width > 0.5f && i.height > 0.5f) out += Finding(FindingKind.TITLE, case, "$what meets the ${name ?: "control"}'s touch target by ${fmt(i.width)} dp")
            }
        }
        // the merge check is for a white edge on a dark ground (the smear on the maintainer's iPhone); a ground-coloured edge cuts the
        // letters apart rather than joining them, and light's white edge running round the word is the picked sticker look
        if (sticker && dark && ai.teemoon.app.StickerEdge.of(dark).edge == ai.teemoon.app.StickerEdge.Edge.WHITE) {
            val px = with(r.layoutInput.density) { r.layoutInput.style.fontSize.toPx() }
            val gap = medianInkGap(title, px, ai.teemoon.app.R.font.mochiy_pop_one_regular)
            val strokePx = ai.teemoon.app.StickerEdge.of(dark).stroke.value * d
            // heuristic: the white edge of one letter must not reach its neighbour's ink (gap under half the stroke = it does)
            if (gap != null && gap < strokePx / 2f) out += Finding(FindingKind.TITLE, case, "the sticker edge (${fmt(strokePx / d)} dp) closes the letters' median gap (${fmt(gap / d)} dp) at ${fmt(px / d)} dp")
        }
        return out
    }

    /** The median gap between adjacent letters' ink (side bearings) of [text] at [px], measured with the font's real outlines. */
    private fun medianInkGap(text: String, px: Float, font: Int): Float? {
        val ctx: android.content.Context = org.robolectric.RuntimeEnvironment.getApplication()
        val tf = androidx.core.content.res.ResourcesCompat.getFont(ctx, font) ?: return null
        val paint = android.graphics.Paint().apply { typeface = tf; textSize = px }
        val b = android.graphics.Rect()
        val gaps = text.zipWithNext().filter { (a, c) -> !a.isWhitespace() && !c.isWhitespace() }.map { (a, c) ->
            paint.getTextBounds(a.toString(), 0, 1, b); val aRight = paint.measureText(a.toString()) - b.right
            paint.getTextBounds(c.toString(), 0, 1, b); val cLeft = b.left.toFloat()
            aRight + cLeft
        }.sorted()
        return gaps.getOrNull(gaps.size / 2)
    }

    /**
     * The background goes edge to edge: probe the theme's pattern where it must draw (the status bar, the title band between
     * its controls, under and below the composer, the navigation bar). DOTS are probed at their exact root
     * positions; the probe holds when the pixel has moved from the ground towards the pattern colour by at least 40% of the
     * expected step. A theme without a pattern (or the palm) is probed for its ground.
     */
    fun background(case: String, theme: ThemeSpec, dark: Boolean, frame: Bitmap, boxes: List<Box>, imeUp: Boolean): List<Finding> {
        val out = ArrayList<Finding>()
        val w = frame.width; val h = frame.height
        val scale = w / (rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped().width)
        val p = theme.palette(dark)
        val ground = p.background
        val titleBar = firstTag("chat.titleBar") ?: return out
        // the composer's outer edge: the panel, or the poster layout's composer block round it (its own fill, not the ground)
        // (the block's semantics bounds are its edge; its layout coordinates are its content, inside its padding)
        val panel = all().firstOrNull { it.tag() == "poster.composer" }?.clipped() ?: firstTag("chat.panel") ?: return out
        return bands(case, theme, dark, frame, boxes, imeUp, ground, scale, titleBar, panel, patterned = true)
    }

    /**
     * A sheet or page (the chats list, settings, appearance, where, rename): its grouped ground [ground] and the theme's tiled
     * pattern under the status and navigation bars (pm 2026-11-30: every view is themed); on a trust screen ([trust]) the
     * ground and NO pattern (trust surfaces take the theme's colours only).
     */
    fun pageBackground(case: String, theme: ThemeSpec, dark: Boolean, frame: Bitmap, boxes: List<Box>, ground: Color, trust: Boolean): List<Finding> {
        val scale = frame.width / (rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped().width)
        // a placed element (the palm) is the chat's alone; a page draws the tiled patterns
        val tiled = theme.background.pattern?.kind.let { it == PatternKind.DOTS }
        return bands(case, theme, dark, frame, boxes, false, ground, scale, null, null, patterned = tiled && !trust)
    }

    private fun bands(case: String, theme: ThemeSpec, dark: Boolean, frame: Bitmap, boxes: List<Box>, imeUp: Boolean, ground: Color, scale: Float,
        titleBar: Rect?, panel: Rect?, patterned: Boolean): List<Finding> {
        val out = ArrayList<Finding>()
        val w = frame.width; val h = frame.height
        if (titleBar != null && titleBar.top < SweepWindow.STATUS - 0.5f) return out + Finding(FindingKind.BACKGROUND, case, "the fake status bar inset did not apply (title at ${fmt(titleBar.top)} dp)")
        val rootH = h / scale
        val bottom = if (imeUp) rootH - SweepWindow.IME else rootH
        // light's floating panel throws a shadow (Lift's 10dp elevation): keep the probes off its core, and read the ground
        // under its faint tail with a wider tolerance (0.08) than dark's (0.03)
        val shadow = if (dark) 3f else 14f
        val avoid = boxes.map { it.r.inflate(3f) } + listOfNotNull(panel?.inflate(shadow))
        val bands = if (titleBar == null || panel == null) listOf("status bar" to (0f to SweepWindow.STATUS), "navigation bar" to ((rootH - SweepWindow.NAV) to rootH))
            else listOf("status bar" to (0f to SweepWindow.STATUS), "title band" to (SweepWindow.STATUS to titleBar.bottom),
            "under the composer" to (panel.bottom to bottom - (if (imeUp) 0f else SweepWindow.NAV)),
            (if (imeUp) "over the keyboard" else "navigation bar") to ((if (imeUp) bottom - 8f else rootH - SweepWindow.NAV) to bottom))
        val bg = theme.background.pattern
        val colour = bg?.colour(dark)
        val expect = colour?.let { c -> Color(lerp(ground.red, c.red, c.alpha), lerp(ground.green, c.green, c.alpha), lerp(ground.blue, c.blue, c.alpha)) }
        for ((name, span) in bands) {
            val (top, bot) = span
            if (bot - top < 1f) continue
            val probes = ArrayList<Pair<Float, Float>>()
            when (if (patterned) bg?.kind else null) {
                PatternKind.DOTS -> {
                    val sp = bg!!.spacing.value
                    var y = sp / 2; while (y < bot) { if (y >= top) { var x = sp / 2; while (x < w / scale) { probes += x to y; x += sp } }; y += sp }
                }
                else -> { var x = 8f; while (x < w / scale) { probes += x to (top + bot) / 2; x += 24f } }
            }
            val usable = probes.filter { (x, y) -> x in 2f..(w / scale - 2f) && avoid.none { it.contains(androidx.compose.ui.geometry.Offset(x, y)) } }
            if (usable.isEmpty()) continue
            val patterned = patterned && expect != null && bg.kind == PatternKind.DOTS
            val ok = usable.count { (x, y) ->
                // the best of the pixel and its neighbours (a 2dp dot's edge straddles two pixels)
                val px = (x * scale).roundToInt(); val py = (y * scale).roundToInt()
                (-1..1).flatMap { dx -> (-1..1).map { dy -> dx to dy } }.any { (dx, dy) ->
                    val c = pixel(frame, px + dx, py + dy) ?: return@any false
                    if (patterned) towards(c, ground, expect) >= 0.4f else near(c, ground, if (dark) 0.03f else 0.08f)
                }
            }
            if (ok < usable.size * 0.6f) out += Finding(FindingKind.BACKGROUND, case,
                "$name: ${if (patterned) "the pattern" else "the ground"} shows at $ok of ${usable.size} probes")
        }
        return out
    }

    /**
     * A floating search field must not sit over row text it leaves readable-through (pm 2026-11-30, the iOS chats list):
     * where the pill overlaps a list row's text, the pill's backing must be solid there — every probe in the overlap the
     * pill's own colour, read at its padding edge.
     */
    fun searchPill(case: String, frame: Bitmap): List<Finding> {
        val nodes = all()
        val pill = nodes.firstOrNull { it.tag() == "search.pill" }?.unclipped() ?: return emptyList()
        val scale = frame.width / (rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped().width)
        val out = ArrayList<Finding>()
        val backing = pixel(frame, ((pill.left + 6f) * scale).roundToInt(), ((pill.top + pill.height / 2) * scale).roundToInt()) ?: return out
        for (n in nodes) {
            if (!n.config.contains(SemanticsProperties.Text) || "threads.list" !in n.tags()) continue
            val i = n.clipped().intersect(pill)
            if (i.width <= 0.5f || i.height <= 0.5f) continue
            val probes = (1..3).flatMap { a -> (1..3).map { b -> (i.left + i.width * a / 4f) to (i.top + i.height * b / 4f) } }
            val through = probes.count { (x, y) -> pixel(frame, (x * scale).roundToInt().coerceAtMost(frame.width - 1), (y * scale).roundToInt().coerceAtMost(frame.height - 1))?.let { !near(it, backing, 0.03f) } == true }
            if (through > 0) out += Finding(FindingKind.DECORATION, case, "the search pill over row text \"${n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(24)}\" (${fmt(i.width)}×${fmt(i.height)} dp, $through of ${probes.size} probes show through)")
        }
        return out
    }

    /**
     * With the keyboard up the theme's character (the jump character on the composer's corner, `chat.jumpCharacter`, being
     * built on feat/120-jump-characters) is present, on screen and at least 48dp each way, in every theme. Until the
     * branches meet the tag is absent here: the check reads the mascot instead and records PENDING, which never fails.
     * And it never grows (the maintainer 2026-12-02: "Why is the character bigger when the keyboard is visible"): the drawing, and the
     * part of it above the edge, are at most the theme's own size ([ThemeSpec.character]'s, the size it rests at with the
     * room for it); only the target may be larger than the drawing.
     */
    fun character(case: String, theme: ThemeSpec? = null): List<Finding> {
        val nodes = all()
        val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped()
        val jc = nodes.firstOrNull { it.tag() == CHARACTER_TAG }
        val n = jc ?: nodes.firstOrNull { it.tag() == "theme.mascot" }
        val kind = if (jc != null) FindingKind.TARGET else FindingKind.PENDING
        val what = if (jc != null) CHARACTER_TAG else "theme.mascot (standing in for $CHARACTER_TAG)"
        if (n == null) return listOf(Finding(FindingKind.PENDING, case, "no $CHARACTER_TAG (and no mascot) with the keyboard up"))
        val r = n.clipped(); val t = if (jc != null) n.touch() else n.unclipped()
        val out = ArrayList<Finding>()
        if (r.width < 1f || r.height < 1f || r.bottom > root.bottom || r.top < root.top) out += Finding(kind, case, "$what is not visible with the keyboard up")
        if (t.width < 47.5f || t.height < 47.5f) out += Finding(kind, case, "$what is ${fmt(t.width)}×${fmt(t.height)} dp with the keyboard up")
        val jump = theme?.character
        val art = nodes.firstOrNull { it.tag() == "chat.jumpCharacter.art" || it.tag() == "theme.mascot" }
        val panel = nodes.firstOrNull { it.tag() == "poster.composer" } ?: nodes.firstOrNull { it.tag() == "chat.panel" }
        if (jump != null && art != null && panel != null) {
            val rest = jump.drawn.value; val restShown = JumpCharacterGeometry.visible(jump.drawn, jump.seat, jump.peek).value
            val a = art.unclipped(); val shown = panel.clipped().top - a.top
            if (a.height > rest + 0.5f || a.width > rest + 0.5f) out += Finding(FindingKind.DECORATION, case, "the character grows with the keyboard up: drawn ${fmt(a.width)}×${fmt(a.height)} dp, ${fmt(rest)} at rest")
            if (shown > restShown + 0.5f) out += Finding(FindingKind.DECORATION, case, "the character grows with the keyboard up: ${fmt(shown)} dp above the edge, ${fmt(restShown)} at rest")
        }
        return out
    }

    /**
     * Text contrast on the rendered pixels (pm 2026-11-30, the coconut dark sources sheet on the maintainer's iPhone): every visible
     * text node in [scope] — a tag's subtree, or every root but the first (a dialog: the send gate) — measured by
     * RenderedContrast on its own window's capture. Fails under 4.5:1, or 3:1 for WCAG's large text.
     */
    /**
     * Each text under every node tagged [tag] (in the window's root), measured on the pixels: its words and the ratio of its
     * glyphs to what is behind them. For a margin the floor does not hold (the capsule ink's 4.6, CapsuleInk.TARGET).
     */
    fun textRatios(tag: String, over: String? = null): List<Pair<String, Double>> {
        val root = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull() ?: return emptyList()
        val nodes = ArrayList<SemanticsNode>().also { acc -> fun walk(n: SemanticsNode) { acc += n; n.children.forEach(::walk) }; walk(root) }
        val cover = over?.let { o -> nodes.firstOrNull { it.tag() == o }?.boundsInRoot }
        val ids = HashSet<Int>().also { acc -> fun walk(n: SemanticsNode) { acc += n.id; n.children.forEach(::walk) }; nodes.filter { it.tag() == tag && (cover == null || !it.boundsInRoot.overlaps(cover)) }.forEach(::walk) }
        val bmp = rule.onAllNodes(isRoot(), useUnmergedTree = true)[0].captureToImage().asAndroidBitmap()
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        return nodes.filter { it.id in ids }.mapNotNull { n ->
            val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val b = n.boundsInRoot
            if (b.top < 0f || b.bottom > h || b.width < 2f || b.height < 2f) return@mapNotNull null
            val m = ai.teemoon.app.RenderedContrast.measure(px, w, h, b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()) ?: return@mapNotNull null
            text to m.ratio
        }
    }

    fun renderedContrast(case: String, scope: ContrastScope, ink2Argb: Int = 0): List<Finding> {
        if (scope == ContrastScope.None) return emptyList()
        val roots = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        val out = ArrayList<Finding>()
        for ((ri, root) in roots.withIndex()) {
            if (scope == ContrastScope.Dialogs && ri == 0) continue
            val nodes = ArrayList<SemanticsNode>().also { acc -> fun walk(n: SemanticsNode) { acc += n; n.children.forEach(::walk) }; walk(root) }
            val inScope = when (scope) {
                is ContrastScope.Tag -> { val top = nodes.firstOrNull { it.tag() == scope.tag } ?: continue; val ids = HashSet<Int>().also { acc -> fun walk(n: SemanticsNode) { acc += n.id; n.children.forEach(::walk) }; walk(top) }; nodes.filter { it.id in ids } }
                is ContrastScope.Tags -> {
                    val cover = scope.over?.let { o -> nodes.firstOrNull { it.tag() == o }?.boundsInRoot }
                    val tops = nodes.filter { it.tag() in scope.tags && (cover == null || it.tag() == scope.over || !it.boundsInRoot.overlaps(cover)) }
                    if (tops.isEmpty()) continue
                    val ids = HashSet<Int>().also { acc -> fun walk(n: SemanticsNode) { acc += n.id; n.children.forEach(::walk) }; tops.forEach(::walk) }
                    nodes.filter { it.id in ids }
                }
                else -> nodes
            }
            val texts = inScope.filter { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.isNotBlank() == true }
            if (texts.isEmpty()) continue
            val bmp = rule.onAllNodes(isRoot(), useUnmergedTree = true)[ri].captureToImage().asAndroidBitmap()
            val w = bmp.width; val h = bmp.height
            val px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
            for (n in texts) {
                // the node's frame in its own root, which is what that root's capture is (a dialog's root is its own window)
                val b = n.boundsInRoot
                if (b.width < 2f || b.height < 2f) continue
                // a text only partly on screen (clipped by a list's edge) is read when it is whole; a swipe row's action sits
                // behind the row until it is swiped, and is read then
                val whole = n.layoutInfo.coordinates.let { c -> c.findRootCoordinates().localBoundingBoxOf(c, clipBounds = false) }
                if (kotlin.math.abs(whole.height - b.height) > 1f || kotlin.math.abs(whole.width - b.width) > 1f) continue
                if (n.tags().any { it in SweepAllow.notReadable }) continue
                val r = layout(n)
                val sizeDp = r?.let { with(it.layoutInput.density) { it.layoutInput.style.fontSize.toPx() } / d } ?: 16f
                val weight = r?.layoutInput?.style?.fontWeight?.weight ?: 400
                val large = ai.teemoon.app.RenderedContrast.isLarge(sizeDp, weight)
                val m = ai.teemoon.app.RenderedContrast.measure(px, w, h, b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()) ?: continue
                // the composer's placeholder is a hint, not content: its floor is 3:1 (SweepAllow.hintFloor), and it must stay
                // dimmer than the theme's ink2 on the same pixels' ground
                val hint = n.tags().any { it in SweepAllow.hintFloor }
                val floor = if (hint) 3.0 else ai.teemoon.app.RenderedContrast.floor(large)
                if (hint) {
                    val ink2 = ai.teemoon.app.RenderedContrast.ratio(ai.teemoon.app.RenderedContrast.luminance(ink2Argb), ai.teemoon.app.RenderedContrast.luminance(m.ground))
                    if (m.ratio >= ink2) out += Finding(FindingKind.CONTRAST_RENDERED, case, "the placeholder reads ${"%.2f".format(m.ratio)}:1, not dimmer than ink2 (${"%.2f".format(ink2)}:1) on ${ai.teemoon.app.RenderedContrast.hex(m.ground)}")
                    // ~3.1 on the bare composer (pm 2026-11-30); 3.4 leaves room for the rendered glyph's antialiasing
                    if (m.ratio > 3.4) out += Finding(FindingKind.CONTRAST_RENDERED, case, "the placeholder reads ${"%.2f".format(m.ratio)}:1, over its ~3.1 hint on ${ai.teemoon.app.RenderedContrast.hex(m.ground)}")
                }
                if (m.ratio < floor) out += Finding(FindingKind.CONTRAST_RENDERED, case, "\"${n.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.take(32)}\" reads ${"%.2f".format(m.ratio)}:1 " +
                    "(${ai.teemoon.app.RenderedContrast.hex(m.glyph)} on ${ai.teemoon.app.RenderedContrast.hex(m.ground)}, needs ${floor}${if (large) ", large" else ""})")
            }
        }
        return out
    }

    /**
     * The gaps between turns (the maintainer's iPhone, mochi dark, 2026-11-30: huge gaps between the turns): user bubble → reply and
     * reply → the next bubble, each the default theme's token ±4dp — [userToReply] (the turn gap plus the bubble's 20dp
     * tail) and [replyToUser] (the turn gap). Only pairs wholly inside the transcript's band are measured.
     */
    fun turnGaps(case: String, userToReply: Float, replyToUser: Float): List<Finding> {
        val nodes = all()
        val bar = nodes.firstOrNull { it.tag() == "chat.titleBar" }?.unclipped() ?: return emptyList()
        val panel = nodes.firstOrNull { it.tag() == "chat.panel" }?.unclipped() ?: return emptyList()
        // every turn laid out, in order, so a pair is two neighbours; a pair is measured only when both are wholly in the band
        val turns = nodes.filter { it.tag() == "chat.turn.user" || it.tag() == "chat.turn.reply" }
            .map { (it.tag() ?: "") to it.unclipped() }.sortedBy { it.second.top }
        fun inBand(r: Rect) = r.top >= bar.bottom && r.bottom <= panel.top
        val out = ArrayList<Finding>()
        for ((a, b) in turns.zipWithNext()) {
            if (!inBand(a.second) || !inBand(b.second)) continue
            val expected = when {
                a.first == "chat.turn.user" && b.first == "chat.turn.reply" -> userToReply
                a.first == "chat.turn.reply" && b.first == "chat.turn.user" -> replyToUser
                else -> continue
            }
            val gap = b.second.top - a.second.bottom
            if (kotlin.math.abs(gap - expected) > 4f) out += Finding(FindingKind.GAP, case,
                "${a.first.removePrefix("chat.turn.")} → ${b.first.removePrefix("chat.turn.")}: ${fmt(gap)} dp (the token is ${fmt(expected)}) [${fmt(a.second.top)}–${fmt(a.second.bottom)} → ${fmt(b.second.top)}–${fmt(b.second.bottom)}]")
        }
        return out
    }

    /**
     * The jump character's idle and beckon (the maintainer 2026-12-02 via pm: "Original idle everywhere" + "Keep the original face",
     * superseding 2026-12-01's still bottom; no chevron by the character, 2026-12-01). In both places the first version's idle
     * runs (the idle flag, and the bob takes more than two values over ~1.2 s) and the drawable is the theme's own in every
     * frame. [scrolledUp]: the beckon is MOVING and adds motion only (every pose is rest moved up); else it is NONE and the
     * pose is rest. In both, no chevron: no badge key on the art, no node tagged chevron or badge, no plain jump button.
     * [frame] steps the clock one sample. A case with no character drawn (a trust surface) has nothing to check.
     */
    fun beckon(case: String, scrolledUp: Boolean, frame: () -> Unit): List<Finding> {
        fun art() = all().firstOrNull { it.tag() == "chat.jumpCharacter.art" || it.tag() == "theme.mascot" }
        val a = art() ?: return emptyList()
        val out = ArrayList<Finding>()
        val state = a.config.getOrNull(JumpCharacterBeckon)
        val where = if (scrolledUp) "scrolled up" else "at the bottom"
        val want = if (scrolledUp) JumpBeckon.MOVING else JumpBeckon.NONE
        if (state != want) out += Finding(FindingKind.DECORATION, case, "the character's beckon is $state $where (wants $want)")
        if (a.config.getOrNull(JumpCharacterIdle) != true) out += Finding(FindingKind.DECORATION, case, "the character's idle is off $where")
        val face = a.config.getOrNull(ThemeArtRes)
        val seen = HashSet<Float>(); val poses = ArrayList<JumpPose>(); val faces = HashSet<Int?>()
        repeat(13) { art()?.config?.let { c -> c.getOrNull(JumpCharacterBob)?.let { seen += it }; c.getOrNull(JumpCharacterPose)?.let { poses += it }; faces += c.getOrNull(ThemeArtRes) }; frame() }
        if (seen.size <= 2) out += Finding(FindingKind.DECORATION, case, "the idle does not run $where (bob $seen)")
        if (faces != setOf(face)) out += Finding(FindingKind.DECORATION, case, "the character's drawing changes $where ($faces)")
        val rest = poses.firstOrNull()?.let { p -> poses.minByOrNull { kotlin.math.abs(it.dy) }?.copy(dy = 0f) ?: p }
        if (rest != null) for (q in poses) {
            if (!scrolledUp && q.moves) { out += Finding(FindingKind.DECORATION, case, "the character leaves its rest pose at the bottom ($q)"); break }
            if (q.copy(dy = rest.dy) != rest || q.dy > 0f) { out += Finding(FindingKind.DECORATION, case, "the beckon is more than motion ($q)"); break }
        }
        val nodes = all()
        if (a.config.any { it.key.name == "JumpCharacterCue" }) out += Finding(FindingKind.DECORATION, case, "the character carries the badge cue")
        nodes.mapNotNull { it.tag() }.filter { it.contains("chevron", true) && it != "title.chevron" || it.contains("badge", true) && !it.startsWith("threads.") }
            .forEach { out += Finding(FindingKind.DECORATION, case, "a chevron by the character: $it") }
        if (nodes.any { it.tag() == "chat.jumpToLatest" }) out += Finding(FindingKind.DECORATION, case, "the plain jump button (its chevron) beside the character")
        return out
    }

    /**
     * The maintainer 2026-12-01 ("some of the character like the moon are covered by the composer"), then his pick ("animals PEEK,
     * objects stand WHOLE"), by the theme's seat (ThemeCharacter.seat). No ancestor clips the drawing. A stander is in front
     * of the composer (after it in the tree), its foot on the panel's top edge, and stays on or above the edge at every
     * frame. A peeker is beneath it (before it in the tree), MascotPlacement.PEEK of it above the edge: its visible part is
     * unclipped above the edge, and its hidden part only under the composer (inside the panel) at every frame. The target is
     * at least 44dp, covers the part above the edge and stops at the edge; neither it nor the visible drawing touches the
     * send button, stop, "+" or the chips. A case with no character (a trust surface) has nothing to check.
     */
    fun characterWhole(case: String, theme: ThemeSpec): List<Finding> {
        val nodes = all()
        val art = nodes.firstOrNull { it.tag() == "chat.jumpCharacter.art" || it.tag() == "theme.mascot" } ?: return emptyList()
        val target = nodes.firstOrNull { it.tag() == CHARACTER_TAG } ?: return listOf(Finding(FindingKind.TARGET, case, "a character drawn with no target"))
        val panel = nodes.firstOrNull { it.tag() == "poster.composer" } ?: nodes.firstOrNull { it.tag() == "chat.panel" } ?: return emptyList()
        val out = ArrayList<Finding>()
        // the panel by its semantics bounds: the poster block's tag sits inside its outer padding
        val whole = art.unclipped(); val shown = art.clipped(); val p = panel.clipped(); val t = target.unclipped()
        if (abs(whole.top - shown.top) > 0.5f || abs(whole.bottom - shown.bottom) > 0.5f || abs(whole.left - shown.left) > 0.5f || abs(whole.right - shown.right) > 0.5f)
            out += Finding(FindingKind.DECORATION, case, "the character is clipped: ${fmt(shown.width)}×${fmt(shown.height)} of ${fmt(whole.width)}×${fmt(whole.height)} dp shows")
        val peek = theme.character?.seat == CharacterSeat.PEEK
        val edge = whole.top + whole.height * (theme.character?.let { JumpCharacterGeometry.fraction(it) } ?: 1f)
        if (abs(edge - p.top) > 0.6f) out += Finding(FindingKind.DECORATION, case, "the character's strip ends ${fmt(edge - p.top)} dp off the panel's top edge")
        if (peek && p.top - whole.top < minOf(43.5f, whole.height * theme.character.peek - 0.5f)) out += Finding(FindingKind.DECORATION, case, "the peeker shows ${fmt(p.top - whole.top)} dp above the edge")
        fun path(n: SemanticsNode) = generateSequence(n) { it.parent }.toList().reversed()
        val pa = path(art); val pb = path(panel)
        var i = 0
        while (i < pa.size && i < pb.size && pa[i].id == pb[i].id) i++
        val kids = pa[i - 1].children.map { it.id }
        val before = i < pa.size && i < pb.size && kids.indexOf(pa[i].id) < kids.indexOf(pb[i].id)
        if (!peek && before) out += Finding(FindingKind.DECORATION, case, "the character is drawn before (behind) the composer")
        if (peek && !before) out += Finding(FindingKind.DECORATION, case, "the peeker is drawn after (in front of) the composer")
        if (t.width < 43.5f || t.height < 43.5f) out += Finding(FindingKind.TARGET, case, "the character's target is ${fmt(t.width)}×${fmt(t.height)} dp")
        val shownPart = Rect(whole.left, whole.top, whole.right, minOf(whole.bottom, p.top))
        if (t.left > shownPart.left + 0.6f || t.right < shownPart.right - 0.6f || t.top > shownPart.top + 0.6f || t.bottom < shownPart.bottom - 0.6f)
            out += Finding(FindingKind.TARGET, case, "the character's target does not cover all of it above the edge")
        if (abs(t.bottom - p.top) > 0.6f) out += Finding(FindingKind.TARGET, case, "the character's target ends ${fmt(t.bottom - p.top)} dp off the panel's top edge")
        // every frame (pm 2026-12-01, after the bunny's ears clipped on iOS): the box through the idle's top (the bob at
        // −2×BOB), every frame of the beckon's hops over that top, and every pose of the theme's reaction with and without the
        // bob, stays in the window, on or above the panel's top, clear of the controls
        val kind = theme.character?.reaction
        val top = -2f * MascotMotion.BOB.value
        val poses = if (kind == null) emptyList() else (0..100).flatMap { listOf(JumpReactions.pose(kind, it / 100f) to 0f, JumpReactions.pose(kind, it / 100f) to top, JumpReactions.beckon(kind, it / 100f) to top) } + (JumpReactions.rest(kind) to top)
        val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().unclipped()
        var worst: Rect? = null
        for ((q, bob) in poses) {
            val r = posed(whole, q, bob)
            if (r.top < root.top - 0.5f || r.left < root.left - 0.5f || r.right > root.right + 0.5f) { out += Finding(FindingKind.DECORATION, case, "the character leaves the window at a peak ($q)"); break }
            if (!peek && r.bottom > p.top + 0.6f) { out += Finding(FindingKind.DECORATION, case, "the character dips ${fmt(r.bottom - p.top)} dp below the panel's top at $q"); break }
            // a peeker's part below the edge is only ever under the composer: inside the panel
            if (peek) { val h = below(whole, q, bob, p.top); if (h != null && (h.bottom > p.bottom + 0.6f || h.left < p.left - 0.6f || h.right > p.right + 0.6f)) { out += Finding(FindingKind.DECORATION, case, "the peeker's hidden part leaves the composer at $q"); break } }
            val above = above(whole, q, bob, p.top) ?: continue
            worst = worst?.let { Rect(minOf(it.left, above.left), minOf(it.top, above.top), maxOf(it.right, above.right), maxOf(it.bottom, above.bottom)) } ?: above
        }
        for (n in nodes) {
            val tag = n.tag() ?: continue
            if (tag !in setOf("chat.send", "chat.stop", "chat.attach", "chat.whereChip", "chat.webChip")) continue
            val c = n.unclipped()
            if (c.overlaps(shownPart) || c.overlaps(t) || (worst != null && c.overlaps(worst))) out += Finding(FindingKind.DECORATION, case, "the character over $tag")
        }
        return out
    }

    /** The posed box's outline (dp) round its corners, in order. */
    private fun outline(box: Rect, q: JumpPose, bobDp: Float): List<Offset> {
        val m = android.graphics.Matrix().apply {
            val px = box.left + q.pivotX * box.width; val py = box.top + q.pivotY * box.height
            postScale(q.scaleX, q.scaleY, px, py); postRotate(q.rotation, px, py); postTranslate(q.dx * box.width, q.dy * box.height + bobDp)
        }
        val pts = floatArrayOf(box.left, box.top, box.right, box.top, box.right, box.bottom, box.left, box.bottom); m.mapPoints(pts)
        return (0 until 4).map { Offset(pts[2 * it], pts[2 * it + 1]) }
    }
    /** The bounds of the posed box's part on one side of the line y = [edge] (its corners there and where its sides cross it); null: none. */
    private fun side(box: Rect, q: JumpPose, bobDp: Float, edge: Float, upper: Boolean): Rect? {
        val ring = outline(box, q, bobDp); val pts = ArrayList<Offset>()
        fun on(o: Offset) = if (upper) o.y <= edge else o.y >= edge
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[(i + 1) % ring.size]
            if (on(a)) pts += a
            if ((a.y < edge) != (b.y < edge) && a.y != b.y) pts += Offset(a.x + (b.x - a.x) * (edge - a.y) / (b.y - a.y), edge)
        }
        if (pts.isEmpty()) return null
        return Rect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }
    private fun above(box: Rect, q: JumpPose, bobDp: Float, edge: Float) = side(box, q, bobDp, edge, upper = true)
    private fun below(box: Rect, q: JumpPose, bobDp: Float, edge: Float) = side(box, q, bobDp, edge, upper = false)

    /** [box] (dp) as the graphics layer draws it in [q] with the bob at [bobDp]: scale and turn about the pivot, then the offsets. */
    private fun posed(box: Rect, q: JumpPose, bobDp: Float): Rect {
        val m = android.graphics.Matrix().apply {
            val px = box.left + q.pivotX * box.width; val py = box.top + q.pivotY * box.height
            postScale(q.scaleX, q.scaleY, px, py); postRotate(q.rotation, px, py); postTranslate(q.dx * box.width, q.dy * box.height + bobDp)
        }
        val pts = floatArrayOf(box.left, box.top, box.right, box.top, box.left, box.bottom, box.right, box.bottom); m.mapPoints(pts)
        val xs = pts.filterIndexed { i, _ -> i % 2 == 0 }; val ys = pts.filterIndexed { i, _ -> i % 2 == 1 }
        return Rect(xs.min(), ys.min(), xs.max(), ys.max())
    }

    private fun pixel(b: Bitmap, x: Int, y: Int): Color? = if (x !in 0 until b.width || y !in 0 until b.height) null else Color(b.getPixel(x, y))
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun near(a: Color, b: Color, tol: Float) = abs(a.red - b.red) <= tol && abs(a.green - b.green) <= tol && abs(a.blue - b.blue) <= tol
    /** How far [c] has gone from [from] towards [to] (1 = there), on the channel with the largest step. */
    private fun towards(c: Color, from: Color, to: Color): Float {
        val steps = listOf(to.red - from.red to c.red - from.red, to.green - from.green to c.green - from.green, to.blue - from.blue to c.blue - from.blue)
        val (step, got) = steps.maxBy { abs(it.first) }
        return if (abs(step) < 1e-3f) 1f else got / step
    }

    fun capture(): Bitmap = rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()

    /** What a sheet's dismiss controls are called: a circle's glyph by its content description, a pill by its word. */
    private val circleWords = setOf("close", "back", ai.teemoon.app.A11yLabels.CLOSE_SETTINGS)
    private val pillWords = setOf("close", "back", "cancel")

    /**
     * A sheet's close and back controls on the rendered pixels (WCAG 1.4.11, non-text 3:1; iOS: pond dark at AX3 read 1.65:1
     * beside the close glyph, pm 2026-12-02). Every control in [frame] named as [circleWords] / [pillWords] says, three colours:
     * the glyph (RenderedContrast's ink pick inside the glyph's box), the disc (the commonest colour inside the control's
     * capsule, the glyph's box left out; the ground itself where a flat shape draws none) and the sheet's ground (the commonest
     * colour in a band 14-18dp out, clear of Lift's shadow), judged by SheetControlSurface.problem: the glyph 3:1 on its disc,
     * and a near-ground disc's glyph 3:1 on the ground, or a disc meant to be seen 3:1 on the ground itself. A sheet with no such control is a finding too.
     */
    fun sheetControls(case: String, frame: Bitmap): List<Finding> {
        val w = frame.width; val h = frame.height
        val px = IntArray(w * h).also { frame.getPixels(it, 0, w, 0, 0, w, h) }
        fun mode(include: (Int, Int) -> Boolean, l: Int, t: Int, r: Int, b: Int): Int? {
            val counts = HashMap<Int, Int>()
            for (y in maxOf(0, t) until minOf(h, b)) for (x in maxOf(0, l) until minOf(w, r)) if (include(x, y)) {
                val c = px[y * w + x] or (0xFF shl 24); counts[c] = (counts[c] ?: 0) + 1
            }
            return counts.maxByOrNull { it.value }?.key
        }
        val lum = ai.teemoon.app.RenderedContrast::luminance
        fun ratio(a: Int, b: Int) = ai.teemoon.app.RenderedContrast.ratio(lum(a), lum(b))
        val out = ArrayList<Finding>()
        var found = 0
        for (n in all()) {
            val desc = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            val word = n.config.getOrNull(SemanticsProperties.Text)?.joinToString()
            val pill = desc == null && word in pillWords
            if (desc !in circleWords && !pill) continue
            val ctl = (sequenceOf(n) + n.ancestors()).firstOrNull { it.config.contains(SemanticsActions.OnClick) } ?: continue
            val g = n.boundsInRoot; val box = ctl.boundsInRoot
            if (box.width < 20 * d || box.height < 20 * d || g.width < 2f) continue
            found++
            val name = desc ?: "\"$word\" pill"
            // the disc: inside the capsule (radius half the shorter side), 2px in from its edge, the glyph's box and 2px round it out
            val rad = minOf(box.width, box.height) / 2f - 2f
            fun inCapsule(x: Int, y: Int): Boolean {
                val fx = x + 0.5f; val fy = y + 0.5f
                val cx = fx.coerceIn(box.left + 2f + rad, box.right - 2f - rad); val cy = fy.coerceIn(box.top + 2f + rad, box.bottom - 2f - rad)
                val dx = fx - cx; val dy = fy - cy
                return dx * dx + dy * dy <= rad * rad && !(fx >= g.left - 2 && fx < g.right + 2 && fy >= g.top - 2 && fy < g.bottom + 2)
            }
            val disc = mode(::inCapsule, box.left.toInt(), box.top.toInt(), box.right.toInt() + 1, box.bottom.toInt() + 1) ?: continue
            val near = 14 * d; val far = 18 * d
            val ground = mode({ x, y -> val fx = x + 0.5f; val fy = y + 0.5f
                    !(fx >= box.left - near && fx < box.right + near && fy >= box.top - near && fy < box.bottom + near) },
                (box.left - far).toInt(), (box.top - far).toInt(), (box.right + far).toInt(), (box.bottom + far).toInt()) ?: continue
            val m = ai.teemoon.app.RenderedContrast.measure(px, w, h, g.left.toInt(), g.top.toInt(), g.right.toInt() + 1, g.bottom.toInt() + 1) ?: continue
            val gf = ratio(m.glyph, disc); val fg = ratio(disc, ground); val gg = ratio(m.glyph, ground)
            val hx = ai.teemoon.app.RenderedContrast::hex
            ai.teemoon.app.SheetControlSurface.problem(Color(m.glyph), disc.takeIf { it != ground }?.let { Color(it) }, Color(ground))?.let {
                out += Finding(FindingKind.CONTRAST_RENDERED, case, "the $name control: $it (glyph ${hx(m.glyph)}, disc ${hx(disc)}, ground ${hx(ground)}; glyph/disc %.2f, disc/ground %.2f, glyph/ground %.2f)".format(gf, fg, gg))
            }
            lastControls += ControlRead(case, name, m.glyph, disc, ground, gf, fg, gg)
        }
        if (found == 0) out += Finding(FindingKind.CONTRAST_RENDERED, case, "no close or back control found on the sheet")
        return out
    }

    /** Every control [sheetControls] read, for the sweep's record. */
    data class ControlRead(val case: String, val name: String, val glyph: Int, val disc: Int, val ground: Int, val gf: Double, val fg: Double, val gg: Double)
    val lastControls = ArrayList<ControlRead>()
}

private fun Rect.inflate(by: Float) = Rect(left - by, top - by, right + by, bottom + by)
fun fmt(v: Float) = if (abs(v - v.roundToInt()) < 0.05f) v.roundToInt().toString() else "%.1f".format(v)
private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

/**
 * The sweep's output: one contact sheet per theme (a grid of the cases, the failing ones outlined in red) and summary.md.
 * TEEMOON_SWEEP_DIR names the folder (an evidence run points it at its evidence folder); unset, it is app/build/theme-sweep
 * (the test JVM runs in the module's directory), so the default names no one's machine.
 */
object SweepSheets {
    val dir: File = File(System.getenv("TEEMOON_SWEEP_DIR") ?: "build/theme-sweep")

    data class Cell(val label: String, val image: java.awt.image.BufferedImage, val failed: Boolean)

    fun thumb(b: Bitmap, width: Int, boxes: List<Box> = emptyList(), outline: Boolean = false): java.awt.image.BufferedImage {
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val src = java.awt.image.BufferedImage(b.width, b.height, java.awt.image.BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, b.width, b.height, px, 0, b.width) }
        val h = b.height * width / b.width
        val out = java.awt.image.BufferedImage(width, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, width, h, null)
        if (outline) {
            g.color = java.awt.Color.RED; g.stroke = java.awt.BasicStroke(4f); g.drawRect(2, 2, width - 4, h - 4)
        }
        val s = width.toFloat() / b.width
        g.stroke = java.awt.BasicStroke(1.5f)
        for (bx in boxes) {
            g.color = java.awt.Color.RED
            g.drawRect((bx.r.left * s * (b.width / 411f)).toInt(), (bx.r.top * s * (b.width / 411f)).toInt(), (bx.r.width * s * (b.width / 411f)).toInt(), (bx.r.height * s * (b.width / 411f)).toInt())
        }
        g.dispose()
        return out
    }

    fun write(name: String, cells: List<Cell>, cols: Int = 15) {
        if (cells.isEmpty()) return
        dir.mkdirs()
        val cw = cells.maxOf { it.image.width }; val ch = cells.maxOf { it.image.height }
        val rows = (cells.size + cols - 1) / cols
        val label = 30
        val out = java.awt.image.BufferedImage(cols * (cw + 6) + 6, rows * (ch + label + 6) + 6, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = java.awt.Color(0x55, 0x55, 0x55); g.fillRect(0, 0, out.width, out.height)
        g.font = java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, 11)
        cells.forEachIndexed { i, c ->
            val x = 6 + (i % cols) * (cw + 6); val y = 6 + (i / cols) * (ch + label + 6)
            g.color = if (c.failed) java.awt.Color(0xFF, 0x60, 0x60) else java.awt.Color.WHITE
            c.label.chunked(cw / 6).take(2).forEachIndexed { li, line -> g.drawString(line, x, y + 12 + li * 13) }
            g.drawImage(c.image, x, y + label, null)
            if (c.failed) { g.color = java.awt.Color.RED; g.stroke = java.awt.BasicStroke(3f); g.drawRect(x - 2, y + label - 2, c.image.width + 3, c.image.height + 3) }
        }
        g.dispose()
        javax.imageio.ImageIO.write(out, "png", File(dir, "$name.png"))
    }

    /** Every sheet control the sweep read in one theme (ThemeSweep.sheetControls), with its three ratios: <theme>.controls.txt. */
    fun controls(theme: String, reads: List<SweepCollector.ControlRead>) {
        dir.mkdirs()
        File(dir, "$theme.controls.txt").writeText("case\tcontrol\tglyph\tdisc\tground\tglyph/disc\tdisc/ground\tglyph/ground\n" + reads.joinToString("") {
            "${it.case}\t${it.name}\t${ai.teemoon.app.RenderedContrast.hex(it.glyph)}\t${ai.teemoon.app.RenderedContrast.hex(it.disc)}\t${ai.teemoon.app.RenderedContrast.hex(it.ground)}\t%.2f\t%.2f\t%.2f\n".format(it.gf, it.fg, it.gg) })
    }

    /** One theme's findings as a TSV beside its sheet; summary.md is rebuilt from every TSV there. */
    fun record(theme: String, cases: Int, findings: List<Finding>) {
        dir.mkdirs()
        File(dir, "$theme.tsv").writeText("#cases\t$cases\n" + findings.joinToString("") { "${it.kind}\t${it.case}\t${it.detail.replace('\t', ' ')}\n" })
        summarize()
    }

    private fun summarize() {
        val files = dir.listFiles { f -> f.name.endsWith(".tsv") }.orEmpty().sortedBy { it.name }
        val kinds = FindingKind.entries
        val sb = StringBuilder("# Theme layout sweep\n\n")
        sb.append("ThemeLayoutSweepTest (app/src/test/kotlin/ai/teemoon/app/motion), ${System.getenv("TEEMOON_SWEEP_LABEL") ?: "run"} at ${java.time.Instant.now()}. ")
        sb.append("Each theme's contact sheet is <theme>.png: every case, the failing ones outlined in red.\n\n")
        sb.append("Allow-listed by design:\n\n")
        SweepAllow.behindText.forEach { (k, v) -> sb.append("- decoration `$k`: $v\n") }
        SweepAllow.ellipsizeTags.forEach { (k, v) -> sb.append("- ellipsis under `$k`: $v\n") }
        sb.append("- the sticker letter-merge check runs on a white edge in dark only: light's white edge running round the word is the picked sticker look, and since kit 0.1.5 dark's edge is a 1.5dp line in the ground, which parts letters rather than joining them\n")
        sb.append("- `pending` never fails: the jump character (`$CHARACTER_TAG`, feat/120-jump-characters) is checked with the keyboard up once the branches meet; until then the mascot stands in, and a theme without one records pending\n")
        sb.append("\n| theme | cases | ").append(kinds.joinToString(" | ") { it.name.lowercase() }).append(" | total |\n")
        sb.append("|---|---|").append(kinds.joinToString("") { "---|" }).append("---|\n")
        val all = ArrayList<Pair<String, Finding>>()
        for (f in files) {
            val lines = f.readLines()
            val cases = lines.firstOrNull()?.substringAfter('\t') ?: "?"
            val fs = lines.drop(1).filter { it.isNotBlank() }.map { val (k, c, d) = it.split('\t', limit = 3); Finding(FindingKind.valueOf(k), c, d) }
            val theme = f.nameWithoutExtension
            all += fs.map { theme to it }
            sb.append("| $theme | $cases | ").append(kinds.joinToString(" | ") { k -> fs.count { it.kind == k }.toString() }).append(" | ${fs.size} |\n")
        }
        sb.append("\n## Findings\n\n")
        if (all.isEmpty()) sb.append("None.\n")
        for ((theme, f) in all) sb.append("- $theme · ${f.kind.name.lowercase()} · `${f.case}`: ${f.detail}\n")
        File(dir, "summary.md").writeText(sb.toString())
    }
}
