// A reply's "$" amounts are money, not inline math. 1.2.0 reply (2026-12-10): "**Refund: $3,282** (line 35a) — your
// total payments of $46,150 …" drew its asterisks, because the library's MathParser paired the two dollar signs into
// one INLINE_MATH span that swallowed the closing `**` (the renderer draws a math span as its raw source). Each case
// goes through the transcript's own parse (MarkdownParseCache.parse, TeemoonMarkdownFlavour).
package ai.teemoon.app

import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownDollarTest {
    private fun spans(md: String, type: IElementType): List<String> {
        val state = MarkdownParseCache.parse(md, ReferenceLinkHandlerImpl()) as State.Success
        val out = mutableListOf<String>()
        fun walk(n: ASTNode) {
            if (n.type == type) out += md.substring(n.startOffset, n.endOffset)
            n.children.forEach(::walk)
        }
        walk(state.node)
        return out
    }

    @Test fun boldMoneyBeforeMoreMoneyIsBold() {
        val md = "**Refund: \$3,282** (line 35a) — your total payments of \$46,150 exceeded your total tax of \$42,868."
        assertEquals(listOf("**Refund: \$3,282**"), spans(md, MarkdownElementTypes.STRONG))
        assertEquals(emptyList<String>(), spans(md, GFMElementTypes.INLINE_MATH))
    }

    @Test fun boldBeforeMoneyStaysBold() {
        val md = "**Effective federal tax rate: ~17.4%** — total tax of \$42,868 divided by AGI of \$246,840."
        assertEquals(listOf("**Effective federal tax rate: ~17.4%**"), spans(md, MarkdownElementTypes.STRONG))
        assertEquals(emptyList<String>(), spans(md, GFMElementTypes.INLINE_MATH))
    }

    @Test fun twoAmountsAreNeverMath() {
        assertEquals(emptyList<String>(), spans("between \$5 and \$10 a month", GFMElementTypes.INLINE_MATH))
        assertEquals(emptyList<String>(), spans("costs \$ 5 or \$ 6", GFMElementTypes.INLINE_MATH))
        assertEquals(emptyList<String>(), spans("from \$5 to \$10", GFMElementTypes.INLINE_MATH))
    }

    // iOS (Textual, no `.math` syntax extension) has no inline math, and the renderer here drew a math span as its raw
    // source anyway: a "$" pair is never math, and markdown between two dollar signs still parses.
    @Test fun aDollarPairIsNeverMath() {
        assertEquals(emptyList<String>(), spans("so \$x^2\$ grows", GFMElementTypes.INLINE_MATH))
        assertEquals(listOf("**\$5**"), spans("\$1 or **\$5** a \$", MarkdownElementTypes.STRONG))
    }
}
