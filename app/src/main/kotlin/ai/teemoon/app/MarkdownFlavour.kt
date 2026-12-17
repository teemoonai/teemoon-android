// android-only: the GFM flavour every reply is parsed with, changed in two places: strikethrough needs `~~`, and no `$` math.
package ai.teemoon.app

import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.StrikeThroughDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.DelimiterParser
import org.intellij.markdown.parser.sequentialparsers.EmphasisLikeParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.TokensCache
import org.intellij.markdown.parser.sequentialparsers.impl.AutolinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.BacktickParser
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.impl.ImageParser
import org.intellij.markdown.parser.sequentialparsers.impl.InlineLinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.ReferenceLinkParser

/**
 * GFM as intellij-markdown 0.7.9 builds it (the same parser sequence, in the same order, as
 * `GFMFlavourDescriptor.sequentialParserManager`), except that strikethrough is a `~~` pair only and there is no
 * MathParser.
 *
 * Why no math: MathParser pairs ANY two `$` in a paragraph into INLINE_MATH, and the renderer draws that span as its raw
 * source. A 1.2.0 tax reply (2026-12-10), "**Refund: $3,282** (line 35a) — your total payments of $46,150 …", drew its
 * asterisks: "$3,282** … of $" became one math span holding the bold's closer. iOS (Textual without `.math`) has no
 * inline math, so a `$` is always text there too (MarkdownDollarTest).
 *
 * Why: models write "~15%" for "about 15%". The library's StrikeThroughDelimiterParser records every single tilde as a
 * delimiter, and with three or more in a paragraph its adjacent-marker check pairs two single ones: the maintainer's screenshot
 * (2026-11-30) of "(+~14%) … ~8,471 … driving ~15–17% EPS growth (~$430)" showed "15–17% EPS growth (" struck through
 * and both tildes gone. [DoubleTildeOnly] hands the library only runs of exactly two tildes, so a lone `~` is always text.
 */
object TeemoonMarkdownFlavour : GFMFlavourDescriptor() {
    override val sequentialParserManager: SequentialParserManager = object : SequentialParserManager() {
        override fun getParserSequence(): List<SequentialParser> = listOf(
            AutolinkParser(listOf(MarkdownTokenTypes.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK)),
            BacktickParser(),
            ImageParser(),
            InlineLinkParser(),
            ReferenceLinkParser(),
            EmphasisLikeParser(EmphStrongDelimiterParser(), DoubleTildeOnly()),
        )
    }

    /** The library's strikethrough parser, shown only `~~` runs: a run of one, three or more tildes stays text. */
    private class DoubleTildeOnly : DelimiterParser() {
        private val inner = StrikeThroughDelimiterParser()

        override fun scan(tokens: TokensCache, iterator: TokensCache.Iterator, delimiters: MutableList<Info>): Int {
            if (iterator.type != GFMTokenTypes.TILDE) return 0
            var run = 1
            while (iterator.rawLookup(run) == GFMTokenTypes.TILDE) run++
            return if (run == 2) inner.scan(tokens, iterator, delimiters) else run
        }

        override fun process(
            tokens: TokensCache,
            iterator: TokensCache.Iterator,
            delimiters: MutableList<Info>,
            result: SequentialParser.ParsingResultBuilder,
        ) = inner.process(tokens, iterator, delimiters, result)
    }
}
