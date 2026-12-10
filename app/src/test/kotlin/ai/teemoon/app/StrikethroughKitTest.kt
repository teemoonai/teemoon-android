// The strikethrough kit (conformance/vendor/strikethrough.json, iOS, kit 0.1.0; merged into release/1.1.2 as
// a121e848): only a `~~` pair strikes; a lone `~` (models write "~15%" for "about 15%"), a run of three or more, a code
// span and a fenced block are text. The maintainer's screenshot, 2026-11-30. Each case goes through the transcript's own parse
// (MarkdownParseCache.parse, TeemoonMarkdownFlavour) and the struck spans' source text, in order, must equal the kit's.
package ai.teemoon.app

import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class StrikethroughKitTest {
    private val bytes by lazy { StrikethroughKitTest::class.java.getResourceAsStream("/strikethrough.json")!!.readBytes() }
    private val kit by lazy { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }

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

    @Test fun theKitIsIOSsBytes() {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("strikethrough.json sha256 (iOS release/1.1.2 2a1f0196)", "fb3cb13c39419ebb55b8d1d9d6c9f68041704210b0ee2e87f80f20301d45bc7d", sha)
        assertEquals("strikethrough", kit.getValue("fixtureClass").jsonPrimitive.content)
        assertEquals("0.1.0", kit.getValue("kitVersion").jsonPrimitive.content)
    }

    @Test fun everyCaseStrikesExactlyTheKitsSpans() {
        val cases = kit.getValue("vectors").jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        assertTrue("the kit carries its cases (${cases.size})", cases.size >= 12)
        val failures = cases.mapNotNull { c ->
            val name = c.getValue("name").jsonPrimitive.content
            val want = c.getValue("struck").jsonArray.map { it.jsonPrimitive.content }
            val got = struck(c.getValue("markdown").jsonPrimitive.content)
            if (got == want) null else "$name: want $want, got $got"
        }
        assertTrue("cases off the kit:\n" + failures.joinToString("\n"), failures.isEmpty())
    }
}
