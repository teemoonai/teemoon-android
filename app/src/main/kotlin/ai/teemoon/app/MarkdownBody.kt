// The assistant body: settled markdown blocks plus the streaming tail stabilised per frame (MarkdownStreamSplitter),
// rendered by the markdown renderer (mikepenz multiplatform-markdown-renderer, Textual's role on iOS): headings, lists,
// code, quotes, tables, links. Images are NEVER fetched — an image shows its alt text (iOS: NoRemoteAttachmentLoader /
// withoutRemoteImages, an exfiltration guard: assistant markdown must not be able to trigger a request).
package ai.teemoon.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.unit.dp

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.mikepenz.markdown.compose.components.markdownComponents
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.text.TextStyle
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.listDepth
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.NoOpImageTransformerImpl
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration

@Composable
fun MarkdownBody(markdown: String, streaming: Boolean, fade: RevealFade? = null) {
    // The reply axis, LEAD: the reply's first sentence as the lead line (ReplyLead's rule), the rest as it was; at most 3
    // lines at this width and text size, measured with the real layout; else a clause, else no lead (pm 2026-11-30).
    // (pm 2026-11-30, the maintainer on the iPhone: the coconut reply streamed plain and took its look only on landing) the lead is
    // set mid-stream, as soon as the first sentence completes (ReplyLead.ready), by the same rule, and HELD: the split is
    // measured once per reply and the rest of the stream runs on after it, so landing changes nothing and no token re-measures.
    if (ReplyMark.LEAD in drawnReplies()) {
        androidx.compose.foundation.layout.BoxWithConstraints {
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            val style = leadStyle(MaterialTheme.typography.bodyLarge.fontSize)
            val width = constraints.maxWidth
            // the decision, once: null until the first sentence completes; then the lead (or none) and where the rest begins
            val held = remember(width, style) { arrayOfNulls<ReplyLead.Held>(1) }
            if (held[0]?.holds(markdown) == false) held[0] = null
            if (held[0] == null && ReplyLead.ready(markdown, streaming)) held[0] = ReplyLead.Held.of(markdown, leadFor(markdown, measurer, style, width))
            val decision = held[0]
            val lead = decision?.lead
            if (lead != null) Column {
                ReplyLeadLine(lead, MaterialTheme.typography.bodyLarge.fontSize)
                val rest = decision.restOf(markdown)
                if (rest.isNotBlank()) { androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp)); MarkdownBodyCore(rest, streaming, fade) }
            } else MarkdownBodyCore(markdown, streaming, fade)
        }
        return
    }
    MarkdownBodyCore(markdown, streaming, fade)
}

@Composable
private fun MarkdownBodyCore(markdown: String, streaming: Boolean, fade: RevealFade? = null) {
    val motion = Motion
    if (markdown.isEmpty()) { EllipsisText(if (streaming) "…" else "", style = MaterialTheme.typography.bodyLarge, color = LocalContentColor.current); return }
    val blocks = remember { MarkdownBlocks() }
    // A FINISHED MESSAGE PARSES ONCE PER PROCESS, not once per appearance ([MarkdownParseCache]). Streaming text is
    // never looked up or stored: it changes every partial, and the block reuse below is what keeps that cheap.
    val (text, parsed) = if (streaming) {
        val split = remember(markdown) { MarkdownStreamSplitter.split(markdown) }
        // The settled blocks are final; the tail is painted as the splitter says it should look this frame (a half-typed
        // link or an unclosed fence is held back), so the transcript never flickers between two parses.
        val text = MarkdownParseCache.painted(split.settled, MarkdownStreamSplitter.displayTail(split.tail))
        text to remember(text) { MarkdownParseCache.parse(text, blocks.handlerFor(text)) }
    } else remember(markdown) { MarkdownParseCache.settled(markdown, blocks::handlerFor).let { it.text to it.state } }
    val t = MaterialTheme.typography
    // TEXTUAL'S DEFAULT STYLE, the one iOS renders replies with (StructuredText, no custom style): headings at the body
    // size × [2.353, 1.882, 1.647, 1.412, 1.294, 1], semibold; code at 0.882×, monospaced; links in its own blue, not the
    // tint; a code block at a 4pt radius. (Its 1px grid stroke is not drawn: the renderer's fence carries an outer
    // margin, and a border around it stood clear of the block.) Measured against the iOS chat capture
    // (2026-10-05): this drew a 20sp h2 under iOS's 32pt and an orange link under a blue one.
    val body = t.bodyLarge
    fun heading(scale: Float) = body.copy(fontSize = body.fontSize * scale, lineHeight = body.fontSize * scale * 1.2f, fontWeight = FontWeight.SemiBold)
    val mono = body.copy(fontFamily = FontFamily.Monospace, fontSize = body.fontSize * 0.882f, lineHeight = body.fontSize * 0.882f * 1.39f)
    // links: the accent, underlined (TeemoonColors.link, pm 2026-11-29); iOS's Textual draws its own blue, light was #3366FF.
    // Read by the renderer's own text (MarkdownInk below), never here.
    // UIKIT_TRANSCRIPT constraint 10: nothing in the render path may resolve after the first measure. The renderer's
    // String entry parses in a coroutine and paints an EMPTY document first, so every streamed chunk measured the reply
    // at 0pt for a frame — the list re-anchored to the top, the anchor geometry re-sized its slack, and the follow
    // chased its own tail (traced 2026-09-07 on the AVD: `first` bouncing 0 ↔ 3 every chunk). Parse synchronously,
    // in composition, so the row's first measure is its real height.
    //
    // ONE PARSE, BUT NOT ONE REPAINT. Every partial re-parses the whole reply (cheap: ~0.3 ms for 6,000 characters on
    // the JVM), but the renderer's own body handed every top-level block a NEW node from that parse, and the state's new
    // reference-link handler re-provided a composition local every text block reads — so each partial recomposed every
    // heading, list, table and code block above the one being typed. Measured with StreamingReplyBenchmark on the AVD
    // (2026-10-19): main-thread recompose grew linearly with the reply, 1.3 ms a frame at its start to 2.7 ms at 6,000
    // characters. [MarkdownBlocks] hands a block whose text is unchanged its previous node, and one handler serves the
    // message, so only the block in the tail recomposes. Same AST, same layout: the body below is the renderer's own
    // (a top-aligned Column of MarkdownElement per top-level child).
    val components = remember {
        markdownComponents(
            // the reply axis, HEADINGS: # / ## headings as banners, in turn by their place among the reply's headings
            heading1 = { m -> if (ReplyMark.HEADINGS !in drawnReplies()) com.mikepenz.markdown.compose.elements.MarkdownHeader(m.content, m.node, m.typography.h1)
                else BannerHeading(m.content.substring(m.node.startOffset, m.node.endOffset).trimStart('#', ' ').trim(), Regex("(?m)^#{1,2} ").findAll(m.content.substring(0, m.node.startOffset)).count()) },
            heading2 = { m -> if (ReplyMark.HEADINGS !in drawnReplies()) com.mikepenz.markdown.compose.elements.MarkdownHeader(m.content, m.node, m.typography.h2)
                else BannerHeading(m.content.substring(m.node.startOffset, m.node.endOffset).trimStart('#', ' ').trim(), Regex("(?m)^#{1,2} ").findAll(m.content.substring(0, m.node.startOffset)).count()) },
            // CODE WRAPS (the maintainer 2026-10-25 via pm, the same on iOS): the renderer's default scrolled a long line sideways
            // inside the vertically scrolling transcript, with nothing to say it was cut — "counts=wordCounts("the cat and t".
            // A sideways scroller in a vertical one is fiddly on a phone; wrapping hides nothing, and copy keeps the lines.
            // Plain soft wrap, no hanging indent.
            codeFence = { MarkdownCodeFence(it.content, it.node, it.typography.code) { code, _, style -> WrappedCode(code, style) } },
            codeBlock = { MarkdownCodeBlock(it.content, it.node, it.typography.code) { code, _, style -> WrappedCode(code, style) } },
            // The bullet and the number sit on the item's first baseline, not its top: beside a CJK line (taller
            // ascent in the fallback font) a top-aligned "•" rode high (pm 2026-11-28, the reply-line-clip probe).
            // the reply axis, MARKERS: a solid square per bullet, a number on a block
            unorderedList = { if (ReplyMark.MARKERS in drawnReplies()) { val st = it.typography.bullet
                    com.mikepenz.markdown.compose.elements.MarkdownListItems(it.content, it.node, it.listDepth, markerModifier = { Modifier.alignBy(FirstBaseline) }, listModifier = { Modifier.alignBy(FirstBaseline) }) { _, _, _ -> MarkerBullet(st) } }
                else com.mikepenz.markdown.compose.elements.MarkdownBulletList(it.content, it.node, style = it.typography.bullet,
                depth = it.listDepth, markerModifier = { Modifier.alignBy(FirstBaseline) }, listModifier = { Modifier.alignBy(FirstBaseline) }) },
            orderedList = { if (ReplyMark.MARKERS in drawnReplies()) { val st = it.typography.ordered
                    com.mikepenz.markdown.compose.elements.MarkdownListItems(it.content, it.node, it.listDepth, markerModifier = { Modifier.alignBy(FirstBaseline) }, listModifier = { Modifier.alignBy(FirstBaseline) }) { index, listNumber, _ -> MarkerNumber(listNumber + index, st) } }
                else com.mikepenz.markdown.compose.elements.MarkdownOrderedList(it.content, it.node, style = it.typography.ordered,
                depth = it.listDepth, markerModifier = { Modifier.alignBy(FirstBaseline) }, listModifier = { Modifier.alignBy(FirstBaseline) }) },
            // MARKERS: a quote behind a thick block bar
            blockQuote = { if (ReplyMark.MARKERS in drawnReplies()) MarkerQuote(it.content.substring(it.node.startOffset, it.node.endOffset).lines().joinToString("\n") { l -> l.trimStart().removePrefix(">").trimStart() }, it.typography.quote)
                else com.mikepenz.markdown.compose.elements.MarkdownBlockQuote(it.content, it.node, it.typography.quote) },
            image = { model ->
                // Alt text only. The renderer would otherwise resolve the url; the guard above is why it never does.
                Text(MarkdownImageAlt.altText(model.content.substring(model.node.startOffset, model.node.endOffset)),
                    style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
            })
    }
    val imageTransformer = remember { NoOpImageTransformerImpl() }
    val replyMarks = drawnReplies()
    val markers = ReplyMark.MARKERS in replyMarks
    // The colours: read where the renderer draws its text (its paragraphs, headings, lists, code), not here. A plain reply
    // (no poster panel) takes them from the theme root's colour state (LocalThemeColors) through MarkdownInk: a re-theme
    // (the row's slide previews a theme's colours at each slot, iOS) re-runs only the renderer's text that reads
    // them, with the new link, ink and code colours, and never this body (ThemeRowFrameCostTest: it re-ran for every reply
    // at every slot change). A reply on a poster panel reads the panel's palette, as before.
    val colours = LocalThemeColors.current
    val onPanel = LocalPosterPanel.current != null || LocalSurfacePalette.current != null
    val inks = if (onPanel || markers || ReplyMark.NUMBERS in replyMarks) blockInks() else null
    // the poster layout: block gaps at the mock's margins (6 px under a heading, 6 + 8 px before the next)
    val gapScale = if (drawnLayout() == ThemeLayout.POSTER) PosterGeometry.BLOCK_GAP else 1f
    // the reply axis, NUMBERS: numbers jump in size (the can's "36年") in the number colour — the panel's on a poster panel,
    // else the palette's lead colour — as does bold
    val panel = LocalPosterPanel.current
    // code (inline and fenced) draws a fill of its own: on a panel it takes the screen's ink with the screen's fill (OnOwnSurface's rule)
    val codeInk = LocalSurfacePalette.current?.label
    val numberInk = panel?.number ?: inks?.lead ?: androidx.compose.ui.graphics.Color.Unspecified
    val numberStyle = if (ReplyMark.NUMBERS in replyMarks) SpanStyle(fontSize = body.fontSize * PosterGeometry.NUMBER_SCALE, fontWeight = FontWeight.Black, color = numberInk) else null
    val annotator = if (numberStyle != null) com.mikepenz.markdown.model.markdownAnnotator(annotate = { content, child ->
        // the numbers go INSIDE bold too (parity with iOS: bold was applied first and its numbers were missed);
        // never in code, links, tables or headings — those never reach these two branches (a code span or a link is its own
        // node, which the renderer draws; a heading is BannerHeading's plain text)
        fun numbers(t: String) { var at = 0
            if ('`' in t || '[' in t) { append(t); return }
            for (n in ReplyNumbers.RUN.findAll(t)) { append(t.substring(at, n.range.first)); withStyle(numberStyle) { append(n.value) }; at = n.range.last + 1 }
            append(t.substring(at)) }
        if (child.type == org.intellij.markdown.MarkdownElementTypes.STRONG) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = numberInk)) { numbers(content.substring(child.startOffset, child.endOffset).trim('*', '_')) }; true
        } else if (child.type == org.intellij.markdown.MarkdownTokenTypes.TEXT && !ReplyNumbers.excluded(child)) {
            val t = content.substring(child.startOffset, child.endOffset)
            // a currency sign ends the token before the digits ("costs $" then "12"): it goes with the run that follows it
            val sign = t.lastOrNull()?.takeIf { it in ReplyNumbers.CURRENCY && content.getOrNull(child.endOffset)?.isDigit() == true }
            if (sign != null) { numbers(t.dropLast(1)); withStyle(numberStyle) { append(sign) } } else numbers(t); true
        } else if (child.children.isEmpty() && child.endOffset - child.startOffset == 1 && content[child.startOffset] in ReplyNumbers.CURRENCY
            && content.getOrNull(child.endOffset)?.isDigit() == true && !ReplyNumbers.excluded(child)) {
            // the parser makes "$" a token of its own (not TEXT): it still goes with its digits
            withStyle(numberStyle) { append(content[child.startOffset]) }; true
        } else false }) else com.mikepenz.markdown.model.markdownAnnotator()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val itemGap = with(density) { (body.fontSize * MarkdownBlockSpacing.ITEM_EM).toDp() }
    Column {
        Markdown(
            state = parsed,
            // WRAP, not the renderer's default fill: its default filled the remaining height, harmless in the transcript's
            // lazy list (unbounded) but eating everything under the reply in any bounded column — the trailing chip and
            // the sources chip vanished in a snapshot that way (2026-09-23).
            modifier = Modifier.fillMaxWidth(),
            // MARKERS: inline code on the palette's code block
            colors = if (onPanel || inks != null) markdownColor(text = TeemoonColors.label, codeBackground = TeemoonColors.secondaryBackground, inlineCodeBackground = if (markers) inks!!.code.fill else TeemoonColors.secondaryBackground, dividerColor = TeemoonColors.separator)
                else remember(colours) { MarkdownInk.colors(colours) },
            typography = MarkdownInk.typography(colours, if (onPanel || inks != null) TeemoonColors.link else null, markdownTypography(
                h1 = heading(2.353f), h2 = heading(1.882f), h3 = heading(1.647f), h4 = heading(1.412f), h5 = heading(1.294f), h6 = heading(1f),
                text = body, paragraph = body, code = if (codeInk != null) mono.copy(color = codeInk) else mono, inlineCode = body.copy(fontFamily = FontFamily.Monospace).let { if (markers) it.copy(color = inks!!.code.ink) else if (codeInk != null) it.copy(color = codeInk) else it }, quote = body, bullet = body, list = body, textLink = TextLinkStyles(SpanStyle(textDecoration = LinkUnderline)),
            )),
            dimens = com.mikepenz.markdown.model.markdownDimens(codeBackgroundCornerSize = 4.dp),
            // The renderer's own 2 dp a side per block and 4 dp a side per list item are zeroed: the gaps are iOS's,
            // drawn between the top-level blocks below ([MarkdownBlockSpacing]); items keep Textual's 0.25 em apart.
            padding = com.mikepenz.markdown.model.markdownPadding(block = 0.dp, list = 0.dp, listItemTop = itemGap, listItemBottom = 0.dp,
                codeBlock = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp)),
            imageTransformer = imageTransformer,
            annotator = annotator,
            // NO SIZE ANIMATION ON THE TEXT. The renderer's default wraps every text block in animateContentSize, so
            // a streamed word grew its paragraph's width and height over ~300 ms — several lines "typing" left to right
            // at once, the whole block clipped to the animating bounds (the user saw it on 2026-09-09). iOS paints the
            // paced text plainly; the only motion in a streaming reply is the tail growing and the follow.
            animations = com.mikepenz.markdown.model.markdownAnimations(animateTextSize = { this }),
            components = components,
            success = { state, comps, modifier ->
                Column(modifier) {
                    // The paragraph StreamReveal showed whole fades in over 0.3 s (snaps under Reduce Motion: Compose's
                    // animations follow the system's duration scale). It is the last [RevealFade.suffix] characters of the text, trailing blank lines aside.
                    val alpha = remember(fade?.key) { Animatable(if (fade == null) 1f else 0f) }
                    LaunchedEffect(fade?.key) { if (fade != null) alpha.animateTo(1f, motion.paragraph()) }
                    val fadeAt = fade?.let { text.trimEnd().length - it.suffix }
                    var previous: org.intellij.markdown.IElementType? = null
                    for (block in blocks.resolve(state)) {
                        val type = block.node.type
                        if (type in MarkdownBlockSpacing.UNDRAWN) continue
                        previous?.let { prev ->
                            // a list's first item carries its own item gap on top; the block gap includes it
                            val em = MarkdownBlockSpacing.gapEm(prev, type) - (if (type in MarkdownBlockSpacing.LISTS) MarkdownBlockSpacing.ITEM_EM else 0f)
                            Spacer(Modifier.height(with(density) { (body.fontSize * em * gapScale).toDp() }))
                        }
                        previous = type
                        if (fadeAt != null && block.node.startOffset >= fadeAt) Box(Modifier.graphicsLayer { this.alpha = alpha.value }) { MarkdownBlock(block, comps) }
                        else MarkdownBlock(block, comps)
                    }
                }
            },
        )
    }
}

/**
 * The gap between a reply's top-level blocks, as iOS draws it. Textual (iOS's renderer) gives each block CSS-style
 * margins in em of the body font and collapses two neighbours' to the larger (BlockVStack); teemoon's
 * MarkdownStreamSplitter.spacingEm (iOS release/1.1.2) lists them: a heading 1.6 above and 0.8 below, a code block 0.88
 * above, a table or a thematic break 1.6 each side, anything else (a paragraph, a list, a quote) 0.8 above. List items
 * sit 0.25 em apart (ListEnvironment.listItemSpacing).
 */
object MarkdownBlockSpacing {
    const val ITEM_EM = 0.25f
    private val HEADINGS = setOf(org.intellij.markdown.MarkdownElementTypes.ATX_1, org.intellij.markdown.MarkdownElementTypes.ATX_2,
        org.intellij.markdown.MarkdownElementTypes.ATX_3, org.intellij.markdown.MarkdownElementTypes.ATX_4, org.intellij.markdown.MarkdownElementTypes.ATX_5,
        org.intellij.markdown.MarkdownElementTypes.ATX_6, org.intellij.markdown.MarkdownElementTypes.SETEXT_1, org.intellij.markdown.MarkdownElementTypes.SETEXT_2)
    private val CODE = setOf(org.intellij.markdown.MarkdownElementTypes.CODE_FENCE, org.intellij.markdown.MarkdownElementTypes.CODE_BLOCK)
    private val WIDE = setOf(org.intellij.markdown.flavours.gfm.GFMElementTypes.TABLE, org.intellij.markdown.MarkdownTokenTypes.HORIZONTAL_RULE)
    val LISTS = setOf(org.intellij.markdown.MarkdownElementTypes.UNORDERED_LIST, org.intellij.markdown.MarkdownElementTypes.ORDERED_LIST)
    /** Top-level children the renderer draws nothing for: the line breaks between blocks. */
    val UNDRAWN = setOf(org.intellij.markdown.MarkdownTokenTypes.EOL, org.intellij.markdown.MarkdownTokenTypes.WHITE_SPACE)

    /** A block's (top, bottom) margins in em. */
    fun marginsEm(type: org.intellij.markdown.IElementType): Pair<Float, Float> = when (type) {
        in HEADINGS -> 1.6f to 0.8f
        in CODE -> 0.88f to 0f
        in WIDE -> 1.6f to 1.6f
        else -> 0.8f to 0f
    }

    /** The collapsed gap between two neighbours, in em: the larger margin, not the sum. */
    fun gapEm(previous: org.intellij.markdown.IElementType, next: org.intellij.markdown.IElementType): Float =
        maxOf(marginsEm(previous).second, marginsEm(next).first)
}

/**
 * The parse of a FINISHED message's markdown, kept for the process: a bounded LRU keyed by the exact markdown string.
 *
 * Why: the parse lived in composition (`remember`), so a reply that left the transcript's lazy list and came back —
 * every row a "jump to top/bottom" tap or a fling crosses — parsed again on the main thread. The Pixel measured 229–257
 * ms from the jump tap to the first movement (2026-11-29), most of it parsing the rows it composed on the way.
 *
 * Settled text only. A streaming reply changes every partial; it parses through [parse] in composition as before,
 * with [MarkdownBlocks] handing unchanged blocks their old node. The settle is the one parse that goes through
 * [settled], with the message's own handler, so the blocks above the tail still keep their nodes at the hand-off.
 *
 * A cached [com.mikepenz.markdown.model.State.Success] is immutable (node, content, the handler it was parsed with) and
 * a function of its text alone, so any row showing the same text may paint it. Bounded twice: [MAX_ENTRIES] messages
 * and [MAX_CHARS] characters held (the AST is a few objects per character run, so the second bound is the one that
 * holds memory down for long replies); a message longer than [MAX_CHARS] is never stored. Main-thread in practice;
 * synchronized so a test or a background composition cannot tear it.
 */
object MarkdownParseCache {
    const val MAX_ENTRIES = 256
    const val MAX_CHARS = 1_000_000

    /** The text the renderer parses for a settled message, and its parse. */
    data class Settled(val text: String, val state: com.mikepenz.markdown.model.State)

    private val count = java.util.concurrent.atomic.AtomicInteger()
    /** Every parse MarkdownBody has run in this process (tests read it). */
    val parses: Int get() = count.get()

    /** The splitter's settled blocks and the tail, joined as the renderer parses them. */
    fun painted(settled: List<String>, tail: String): String = (settled + listOfNotNull(tail.takeIf { it.isNotEmpty() })).joinToString("\n\n")

    fun parse(text: String, handler: com.mikepenz.markdown.model.ReferenceLinkHandler): com.mikepenz.markdown.model.State {
        count.incrementAndGet()
        return com.mikepenz.markdown.model.parseMarkdown(content = text, flavour = TeemoonMarkdownFlavour, referenceLinkHandler = handler)
    }

    private val entries = LinkedHashMap<String, Settled>(16, 0.75f, /* accessOrder = */ true)
    private var chars = 0

    /**
     * [markdown] settled: the cached parse, or a parse with [handlerFor]'s handler, stored. [handlerFor] runs on a hit
     * too: it is what tells the caller's [MarkdownBlocks] whether the text defines a reference link (whether its blocks
     * may be kept), and a new row's MarkdownBlocks has not seen this text.
     */
    @Synchronized fun settled(markdown: String, handlerFor: (String) -> com.mikepenz.markdown.model.ReferenceLinkHandler): Settled {
        entries[markdown]?.let { handlerFor(it.text); return it }
        val split = MarkdownStreamSplitter.split(markdown)
        val text = painted(split.settled, split.tail)
        val settled = Settled(text, parse(text, handlerFor(text)))
        if (markdown.length <= MAX_CHARS) {
            entries[markdown] = settled; chars += markdown.length
            val oldest = entries.entries.iterator()
            while (entries.size > MAX_ENTRIES || chars > MAX_CHARS) { val e = oldest.next(); chars -= e.key.length; oldest.remove() }
        }
        return settled
    }

    val size: Int @Synchronized get() = entries.size
    /** The characters of markdown the entries hold, against [MAX_CHARS]. */
    val heldChars: Int @Synchronized get() = chars
    /** Whether [markdown] is held; a test hook, it does not touch the recency order. */
    @Synchronized fun cached(markdown: String): Boolean = entries.keys.contains(markdown)
    @Synchronized fun clear() { entries.clear(); chars = 0 }
}

/** The paragraph a reveal showed whole: its length at the end of the shown text, and when its fade began. */
data class RevealFade(val suffix: Int, val key: Long)

/** A code block's body: the renderer's background, corner and padding, its text soft-wrapped instead of scrolled sideways. */
@Composable
private fun WrappedCode(code: String, style: TextStyle) {
    Text(code, style = style, softWrap = true, modifier = Modifier.fillMaxWidth().testTag("reply.code")
        .background(TeemoonColors.secondaryBackground, ContinuousCornerShape(4.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
}

/** One top-level block: skipped while [block] is the same instance — its text unchanged since the last partial. */
@Composable
private fun MarkdownBlock(block: MarkdownBlocks.Block, components: com.mikepenz.markdown.compose.components.MarkdownComponents) =
    com.mikepenz.markdown.compose.MarkdownElement(block.node, components, block.content)

/**
 * The top-level blocks of a streamed reply's successive parses, with a block's PREVIOUS node kept while its text is
 * unchanged. A top-level block's subtree is a function of its own text, so a block at the same index, of the same
 * type, over the same characters is the same block. Except for reference links: `[x]` resolves against a definition
 * anywhere in the reply, through the handler — so a reply that defines one gets a fresh handler and fresh blocks on
 * every parse, exactly as before.
 */
class MarkdownBlocks {
    /** Identity equality on purpose: the same instance is what lets [MarkdownBlock] skip. */
    @androidx.compose.runtime.Stable
    class Block(val node: org.intellij.markdown.ast.ASTNode, val content: String)

    private var previous: List<Block> = emptyList()
    private var reuse = true
    private val handler = com.mikepenz.markdown.model.ReferenceLinkHandlerImpl()

    /** The handler for parsing [text]: one per message, unless [text] defines a reference link. */
    fun handlerFor(text: String): com.mikepenz.markdown.model.ReferenceLinkHandler {
        reuse = !LINK_DEFINITION.containsMatchIn(text)
        return if (reuse) handler else com.mikepenz.markdown.model.ReferenceLinkHandlerImpl()
    }

    fun resolve(state: com.mikepenz.markdown.model.State.Success): List<Block> {
        val content = state.content
        val next = state.node.children.mapIndexed { i, node ->
            val old = previous.getOrNull(i)
            val length = node.endOffset - node.startOffset
            if (reuse && old != null && old.node.type == node.type && old.node.endOffset - old.node.startOffset == length &&
                content.regionMatches(node.startOffset, old.content, old.node.startOffset, length)) old else Block(node, content)
        }
        previous = next
        return next
    }

    companion object {
        /** A link reference definition line (`[label]: destination`), up to three spaces in. */
        val LINK_DEFINITION = Regex("""(?m)^ {0,3}\[[^\]]+\]:""")
    }
}

/**
 * What an image node in assistant markdown renders as: its alt text, never its url.
 *
 * The exfiltration guard's visible half (iOS: NoRemoteAttachmentLoader, and `CachedMarkdownParser.withoutRemoteImages`
 * before it). A hostile or prompt-injected model can emit an image node whose target it controls and whose query
 * string carries whatever it wants out. That must not make the client fetch the url, and must not make the url
 * appear on screen either — a rendered url is a link the user can be talked into tapping, which is the same leak
 * with one more step. So the target is dropped here rather than shown.
 *
 * (No example url in this comment: the ledger's networkDestinations rule reads string literals AND comments, and a
 * fake host in an explanation trips it. It was right to — a host is a host.)
 *
 * `[image]` when there is no alt text, because a row that renders as nothing reads as a rendering bug.
 */
object MarkdownImageAlt {
    private val PATTERN = Regex("""!\[(.*?)\]""", RegexOption.DOT_MATCHES_ALL)
    fun altText(rawImageNode: String): String =
        PATTERN.find(rawImageNode)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() } ?: "[image]"
}

/** Inline markdown → AnnotatedString for the places that render a single line themselves (chips, previews). Pure; unit-tested. */
object MarkdownInline {
    fun annotate(text: String): AnnotatedString = buildAnnotatedString {
        var i = 0; val n = text.length
        fun until(close: String, from: Int): Int = text.indexOf(close, from).takeIf { it >= 0 } ?: -1
        while (i < n) {
            val c = text[i]
            when {
                c == '`' -> { val end = until("`", i + 1); if (end < 0) { append(text.substring(i)); i = n } else { withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(text.substring(i + 1, end)) }; i = end + 1 } }
                text.startsWith("**", i) -> { val end = until("**", i + 2); if (end < 0) { append(text.substring(i)); i = n } else { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.substring(i + 2, end)) }; i = end + 2 } }
                c == '*' && i + 1 < n && text[i + 1] != ' ' -> { val end = until("*", i + 1); if (end < 0) { append(text.substring(i)); i = n } else { withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(text.substring(i + 1, end)) }; i = end + 1 } }
                c == '!' && text.startsWith("![", i) -> { val alt = until("]", i + 2); val paren = if (alt >= 0 && text.getOrNull(alt + 1) == '(') until(")", alt + 2) else -1; if (paren < 0) { append(text.substring(i)); i = n } else { append(text.substring(i + 2, alt)); i = paren + 1 } }
                c == '[' -> { val label = until("]", i + 1); val paren = if (label >= 0 && text.getOrNull(label + 1) == '(') until(")", label + 2) else -1; if (paren < 0) { append(c); i++ } else { withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(text.substring(i + 1, label)) }; i = paren + 1 } }
                else -> { append(c); i++ }
            }
        }
    }
}

/**
 * A reply's colours for the markdown renderer, read where the renderer reads them (its text's composition), from the theme
 * root's colour state: [colors] and the link in [typography] are getters over [ThemeColorsState], so a re-theme re-runs
 * the renderer's text that reads them (a paragraph, a heading) with the new colours, and not MarkdownBodyCore. The values
 * are TeemoonColors' (label, secondary background, separator, link): the same pixels.
 */
internal object MarkdownInk {
    fun colors(c: ThemeColorsState): com.mikepenz.markdown.model.MarkdownColors {
        val base = com.mikepenz.markdown.model.DefaultMarkdownColors(
            text = androidx.compose.ui.graphics.Color.Unspecified, codeBackground = androidx.compose.ui.graphics.Color.Unspecified,
            inlineCodeBackground = androidx.compose.ui.graphics.Color.Unspecified, dividerColor = androidx.compose.ui.graphics.Color.Unspecified,
            tableBackground = androidx.compose.ui.graphics.Color.Unspecified)
        return object : com.mikepenz.markdown.model.MarkdownColors by base {
            override val text: androidx.compose.ui.graphics.Color get() = c.palette.label
            override val codeBackground: androidx.compose.ui.graphics.Color get() = c.palette.secondaryBackground
            override val inlineCodeBackground: androidx.compose.ui.graphics.Color get() = c.palette.secondaryBackground
            override val dividerColor: androidx.compose.ui.graphics.Color get() = c.palette.separator
        }
    }

    /**
     * [base] with its link underlined in the state's link colour, or in [fixedLink] (a poster panel's reply, or a theme
     * with markers or numbers: those read their colours in composition, as before).
     */
    fun typography(c: ThemeColorsState, fixedLink: androidx.compose.ui.graphics.Color?, base: com.mikepenz.markdown.model.MarkdownTypography): com.mikepenz.markdown.model.MarkdownTypography =
        object : com.mikepenz.markdown.model.MarkdownTypography by base {
            override val textLink: TextLinkStyles get() = TextLinkStyles(SpanStyle(color = fixedLink ?: c.palette.link, textDecoration = LinkUnderline))
        }
}
