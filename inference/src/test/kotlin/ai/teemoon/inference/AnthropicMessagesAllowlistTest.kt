// android-side red tests for the 1.2.2 security review of the Messages wire (iOS port pending (1.2.2)): the allowlist checker's gaps.
// An echoed tool_use's `caller` is only `{"type":"direct"}`; an echoed text block's `citations` are a list of flat citation
// objects; a `messages` / `system` / `content` of the wrong shape is a violation, never skipped; and cache breakpoints are counted
// where the API reads them (block, tool, system and top level), never inside a tool's schema or a tool_use's input.
package ai.teemoon.inference

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicMessagesAllowlistTest {
    private val headers = AnthropicMessagesRequest.headers("k")
    private fun body(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private fun codes(json: String) = AnthropicMessagesRequest.violations(headers, body(json)).map { it.code }

    private fun withAssistant(block: String) = """{"model":"m","max_tokens":8,"stream":true,"messages":[
        {"role":"user","content":[{"type":"text","text":"q"}]},
        {"role":"assistant","content":[$block]},
        {"role":"user","content":[{"type":"tool_result","tool_use_id":"t","content":"r"}]}]}"""

    @Test fun anEchoedCallerIsOnlyDirect() {
        assertEquals(emptyList<String>(), codes(withAssistant("""{"type":"tool_use","id":"t","name":"web_search","input":{},"caller":{"type":"direct"}}""")))
        for (caller in listOf("""{"type":"code_execution_20250825","tool_id":"x"}""", """{"type":"direct","extra":1}""", "\"direct\"", "null", "{}"))
            assertEquals(caller, listOf("unknownField"), codes(withAssistant("""{"type":"tool_use","id":"t","name":"web_search","input":{},"caller":$caller}""")))
    }

    @Test fun echoedCitationsAreShapeChecked() {
        assertEquals(emptyList<String>(), codes(withAssistant(
            """{"type":"text","text":"a","citations":[{"type":"web_search_result_location","url":"https://x.example","title":"x","cited_text":"c","encrypted_index":"e"}]}""")))
        for (citations in listOf("\"x\"", "{}", "[1]", """[{"url":"https://x.example"}]""", """[{"type":"char_location","source":{"type":"url","url":"https://x.example"}}]"""))
            assertEquals(citations, listOf("unknownField"), codes(withAssistant("""{"type":"text","text":"a","citations":$citations}""")))
    }

    @Test fun malformedShapesAreViolations() {
        val head = """"model":"m","max_tokens":8,"stream":true"""
        for (bad in listOf(
            """{$head,"messages":"hi"}""",
            """{$head}""",
            """{$head,"messages":["hi"]}""",
            """{$head,"messages":[{"role":"user","content":7}]}""",
            """{$head,"messages":[{"role":"user"}]}""",
            """{$head,"messages":[{"role":"user","content":["hi"]}]}""",
            """{$head,"messages":[{"content":"hi"}]}""",
            """{$head,"messages":[{"role":"user","content":"hi","name":"x"}]}""",
            """{$head,"system":7,"messages":[{"role":"user","content":"hi"}]}""",
            """{$head,"system":{"type":"text","text":"s"},"messages":[{"role":"user","content":"hi"}]}""",
            """{$head,"system":["s"],"messages":[{"role":"user","content":"hi"}]}""",
            """{$head,"tools":{"name":"x"},"messages":[{"role":"user","content":"hi"}]}""",
            """{$head,"messages":[{"role":"user","content":[{"type":"tool_result","tool_use_id":"t","content":7}]}]}""",
        )) assertTrue(bad, AnthropicMessagesRequest.violations(headers, body(bad)).isNotEmpty())
        assertEquals("control: a string system and string content are the API's own shapes", emptyList<String>(),
            codes("""{$head,"system":"s","messages":[{"role":"user","content":"hi"}]}"""))
    }

    /** A tool whose schema names a property `cache_control`, five times over, is one breakpoint, not six. */
    @Test fun breakpointsAreCountedStructurally() {
        val props = (1..5).joinToString(",") { """"p$it":{"type":"object","properties":{"cache_control":{"type":"string"}}}""" }
        val schemaOnly = """{"model":"m","max_tokens":8,"stream":true,
            "tools":[{"name":"t","description":"d","input_schema":{"type":"object","properties":{$props}},"cache_control":{"type":"ephemeral"}}],
            "messages":[{"role":"user","content":[{"type":"text","text":"q","cache_control":{"type":"ephemeral"}}]}]}"""
        assertEquals(2, AnthropicMessagesRequest.breakpoints(body(schemaOnly)))
        assertEquals(emptyList<String>(), codes(schemaOnly))
        val input = withAssistant("""{"type":"tool_use","id":"t","name":"web_search","input":{"a":{"cache_control":1},"b":{"cache_control":2},"c":{"cache_control":3},"d":{"cache_control":4},"e":{"cache_control":5}}}""")
        assertEquals(0, AnthropicMessagesRequest.breakpoints(body(input)))
        val five = """{"model":"m","max_tokens":8,"stream":true,"cache_control":{"type":"ephemeral"},
            "system":[{"type":"text","text":"s","cache_control":{"type":"ephemeral"}}],
            "tools":[{"name":"t","description":"d","input_schema":{"type":"object"},"cache_control":{"type":"ephemeral"}}],
            "messages":[{"role":"user","content":[{"type":"text","text":"a","cache_control":{"type":"ephemeral"}},
              {"type":"tool_result","tool_use_id":"t","content":[{"type":"text","text":"r","cache_control":{"type":"ephemeral"}}]}]}]}"""
        assertEquals(5, AnthropicMessagesRequest.breakpoints(body(five)))
        assertTrue(codes(five).contains("tooManyBreakpoints"))
    }
}
