// android-only: MarkdownParseCache — the settled parse is kept, bounded by entries and by characters, least recently
// used out first; and what it serves is the parse a fresh one would give.
package ai.teemoon.app

import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.parseMarkdown
import org.intellij.markdown.ast.ASTNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MarkdownParseCacheTest {
    private val fresh = { _: String -> ReferenceLinkHandlerImpl() }

    @Before fun setUp() = MarkdownParseCache.clear()

    private fun shape(node: ASTNode, content: String): String =
        "${node.type}[${content.substring(node.startOffset, node.endOffset)}](" + node.children.joinToString(",") { shape(it, content) } + ")"

    @Test fun aSecondLookupIsTheSameParse() {
        val md = "# Title\n\nBody with `code`.\n\n- a\n- b"
        val first = MarkdownParseCache.settled(md, fresh)
        val parses = MarkdownParseCache.parses
        val second = MarkdownParseCache.settled(md, fresh)
        assertSame(first.state, second.state)
        assertEquals("a hit parses nothing", parses, MarkdownParseCache.parses)
        val want = parseMarkdown(content = first.text) as State.Success
        val got = second.state as State.Success
        assertEquals(shape(want.node, want.content), shape(got.node, got.content))
    }

    @Test fun entriesAreBoundedLeastRecentlyUsedFirst() {
        val keep = "message 0"
        MarkdownParseCache.settled(keep, fresh)
        for (i in 1..MarkdownParseCache.MAX_ENTRIES + 50) {
            MarkdownParseCache.settled("message $i", fresh)
            if (i % 10 == 0) MarkdownParseCache.settled(keep, fresh)   // read often: stays
        }
        assertEquals(MarkdownParseCache.MAX_ENTRIES, MarkdownParseCache.size)
        assertTrue(MarkdownParseCache.cached(keep))
        assertFalse("the oldest unread entry went first", MarkdownParseCache.cached("message 1"))
        assertTrue(MarkdownParseCache.cached("message ${MarkdownParseCache.MAX_ENTRIES + 50}"))
    }

    @Test fun charactersAreBounded() {
        val big = MarkdownParseCache.MAX_CHARS / 4
        for (i in 0 until 6) MarkdownParseCache.settled("$i" + "x".repeat(big - 1), fresh)
        assertTrue(MarkdownParseCache.size <= 4)
        assertTrue(MarkdownParseCache.heldChars <= MarkdownParseCache.MAX_CHARS)
        assertTrue("the newest stays", MarkdownParseCache.cached("5" + "x".repeat(big - 1)))
        // a message over the whole bound is parsed, not stored
        val huge = "y".repeat(MarkdownParseCache.MAX_CHARS + 1)
        MarkdownParseCache.settled(huge, fresh)
        assertFalse(MarkdownParseCache.cached(huge))
    }
}
