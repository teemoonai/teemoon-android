// android-only: strikethrough is `~~text~~` and nothing else. A lone `~` is the text "~", because models write "~15%"
// for "about 15%". The maintainer's screenshot, 2026-11-30: "(+~14%) … consensus of ~8,471 … driving ~15–17% EPS growth (~$430)"
// rendered "15–17% EPS growth (" struck through, on iOS and (this test, red) on Android.
package ai.teemoon.app

import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownStrikethroughTest {
    private fun struck(md: String): List<String> {
        val state = MarkdownParseCache.parse(md, ReferenceLinkHandlerImpl()) as State.Success
        val out = mutableListOf<String>()
        fun walk(n: ASTNode) {
            if (n.type == GFMElementTypes.STRIKETHROUGH) out += md.substring(n.startOffset, n.endOffset)
            n.children.forEach(::walk)
        }
        walk(state.node)
        return out
    }

    @Test fun theScreenshotParagraphStrikesNothing() {
        val md = "- **S&P 500 — 8,200 (+~14%)**: Confirmed. Strategists set the target, below Wall Street consensus of " +
            "~8,471 and Goldman/Morgan Stanley's 8,700 calls. The thesis is the \"AI supercycle\" driving ~15–17% EPS " +
            "growth (~\$430), with the Fed's hawkish stance the biggest risk."
        assertEquals(emptyList<String>(), struck(md))
    }

    @Test fun loneTildesNeverStrike() {
        for (md in listOf(
            "consensus of ~8,471 and (~\$4,600) and ~9",
            "about ~5 and ~6 and ~7 apples (~8)",
            "x ~a~ y",
            "x (~a~) y ~b~",
            "~~~ three ~~~",
        )) assertEquals(md, emptyList<String>(), struck(md))
    }

    @Test fun doubleTildesStillStrike() {
        assertEquals(listOf("~~old~~"), struck("the ~~old~~ new price"))
        assertEquals(listOf("~~gone~~"), struck("about ~5, the ~~gone~~ one, (~\$6)"))
        assertEquals(listOf("~~a~~", "~~b~~"), struck("~~a~~ and ~~b~~ with ~3 left"))
    }

    @Test fun aTildeInCodeStaysCode() {
        assertEquals(emptyList<String>(), struck("run `ls ~/x` and ~5 (~6)"))
    }
}
