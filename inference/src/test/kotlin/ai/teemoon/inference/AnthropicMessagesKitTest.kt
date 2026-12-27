// ports: teemoonTests/AnthropicMessagesKitTests.swift @ iOS port pending (1.2.2)
//
//  (1.2.2; the maintainer's call, 2026-12-16). Every vector of conformance/anthropicmessages.json (kit 0.1.0,
// teemoon-ios docs/ANTHROPIC_MESSAGES.md) against the production mapper, checker, decoder and SSE parser. The kit is
// Python-generated in teemoon-ios; this is the "Android JVM test that runs every vector" its status line names.
package ai.teemoon.inference

import ai.teemoon.providers.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The kit and the helpers both Anthropic suites read it through. */
internal object AnthropicKit {
    val kit: JsonObject by lazy {
        val text = AnthropicKit::class.java.getResourceAsStream("/anthropicmessages.json")!!.reader().readText()
        Json.parseToJsonElement(text).jsonObject
    }
    val vectors: JsonObject get() = kit["vectors"]!!.jsonObject

    fun resource(path: String): String = AnthropicKit::class.java.getResourceAsStream("/$path")!!.reader().readText()

    fun requestVector(name: String): JsonObject =
        vectors["requests"]!!.jsonArray.map { it.jsonObject }.first { it.str("name") == name }

    /** A conformance input → [AnthropicMessagesRequest.body]'s arguments. */
    fun body(input: JsonObject): JsonObject = AnthropicMessagesRequest.body(
        messages = input["messages"]?.jsonArray ?: JsonArray(emptyList()),
        tools = input["tools"]?.jsonArray ?: JsonArray(emptyList()),
        includeTools = input["includeTools"]?.jsonPrimitive?.booleanOrNull ?: true,
        model = input.str("model") ?: "",
        maxTokens = input["maxTokens"]?.jsonPrimitive?.intOrNull ?: 0,
        thinking = if (input.str("thinking") == "adaptive") AnthropicMessagesRequest.Thinking.ADAPTIVE else AnthropicMessagesRequest.Thinking.NONE,
    )

    /** Sorted keys at every depth, compact: the shape two bodies are compared in. */
    fun canonical(e: JsonElement): String = sorted(e).toString()
    private fun sorted(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.entries.sortedBy { it.key }.associate { (k, v) -> k to sorted(v) })
        is JsonArray -> JsonArray(e.map { sorted(it) })
        else -> e
    }

    fun withoutCacheControl(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.filterKeys { it != "cache_control" }.mapValues { (_, v) -> withoutCacheControl(v) })
        is JsonArray -> JsonArray(e.map { withoutCacheControl(it) })
        else -> e
    }

    fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

    /** Each `data:` line's object, in order, as the wire carries them. */
    fun events(raw: String): List<JsonObject> = raw.split("\n").mapNotNull { line ->
        val l = line.removeSuffix("\r")
        if (!l.startsWith("data:")) return@mapNotNull null
        runCatching { Json.parseToJsonElement(l.removePrefix("data:").trim()).jsonObject }.getOrNull()
    }

    /**
     * The reply machine's reading of how a turn ended (ChatViewModel.replyEnd, reply-machine.json G4), in the kit's words: the
     * stop reason's OpenAI name, else `none` once the terminator was seen, else `endedWithoutDone`.
     */
    fun finish(finishReason: String?, sawDone: Boolean): String = when (finishReason) {
        "stop" -> "stop"
        "length" -> "length"
        "content_filter" -> "contentFilter"
        else -> if (sawDone) "none" else "endedWithoutDone"
    }
}

class AnthropicMessagesKitTest {
    private val kit = AnthropicKit.kit

    @Test fun theKitIsTheVersionThisCodeImplements() {
        assertEquals("0.1.0", kit["kitVersion"]!!.jsonPrimitive.content)
        val wire = kit["wire"]!!.jsonObject
        assertEquals(false, wire["encrypted"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(false, wire["attested"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(AnthropicMessagesRequest.VERSION, wire["headers"]!!.jsonObject["anthropic-version"]!!.jsonPrimitive.content)
        assertEquals("/v1/" + AnthropicMessagesRequest.PATH, wire["path"]!!.jsonPrimitive.content)
        assertEquals(AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY, kit["mapping"]!!.jsonObject["privateKey"]!!.jsonPrimitive.content)
        val allow = kit["allowlist"]!!.jsonObject
        assertEquals(AnthropicMessagesRequest.TOP_LEVEL, allow["topLevel"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(AnthropicMessagesRequest.ALLOWED_HEADERS, allow["headers"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(AnthropicMessagesRequest.MAX_BREAKPOINTS, allow["maxBreakpoints"]!!.jsonPrimitive.intOrNull)
        assertEquals(AnthropicMessagesRequest.MEDIA_TYPES,
            allow["imageSource"]!!.jsonObject["media_type"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
    }

    // MARK: requests

    @Test fun everyRequestVectorMapsToItsBytes() {
        val cases = AnthropicKit.vectors["requests"]!!.jsonArray.map { it.jsonObject }
        assertEquals(7, cases.size)
        for (c in cases) {
            val name = c["name"]!!.jsonPrimitive.content
            val input = c["input"]!!.jsonObject
            val expect = c["expect"]!!.jsonObject
            val body = AnthropicKit.body(input)
            assertEquals("$name: body bytes", expect["bodyBytes"]!!.jsonPrimitive.content, String(AnthropicMessagesRequest.bytes(body), Charsets.UTF_8))
            val headers = AnthropicMessagesRequest.headers(input["apiKey"]!!.jsonPrimitive.content)
            assertEquals("$name: headers", expect["headers"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }, headers)
            assertEquals("$name: passes the checker", emptyList<AnthropicMessagesRequest.Violation>(), AnthropicMessagesRequest.violations(headers, body))
            assertTrue("$name: teemoon places at most two breakpoints", AnthropicMessagesRequest.breakpoints(body) <= 2)
        }
    }

    @Test fun cacheMarkersMoveButThePrefixHolds() {
        val pair = AnthropicKit.vectors["cachePlacement"]!!.jsonObject
        val send1 = pair["send1"]!!.jsonObject; val send2 = pair["send2"]!!.jsonObject
        val b1 = AnthropicKit.body(send1["input"]!!.jsonObject); val b2 = AnthropicKit.body(send2["input"]!!.jsonObject)
        assertEquals(send1["bodyBytes"]!!.jsonPrimitive.content, String(AnthropicMessagesRequest.bytes(b1), Charsets.UTF_8))
        assertEquals(send2["bodyBytes"]!!.jsonPrimitive.content, String(AnthropicMessagesRequest.bytes(b2), Charsets.UTF_8))
        assertEquals(2, AnthropicMessagesRequest.breakpoints(b1)); assertEquals(2, AnthropicMessagesRequest.breakpoints(b2))
        // The prefix is measured in the kit's own bytes (Foundation's: `/` as `\/`), through the last message both sends carry.
        val s1 = String(AnthropicMessagesRequest.bytes(AnthropicKit.withoutCacheControl(b1)), Charsets.UTF_8)
        val s2 = String(AnthropicMessagesRequest.bytes(AnthropicKit.withoutCacheControl(b2)), Charsets.UTF_8)
        val shared = String(AnthropicMessagesRequest.bytes(AnthropicKit.withoutCacheControl(b1["messages"]!!)), Charsets.UTF_8).dropLast(1)
        val end = s1.indexOf(shared) + shared.length
        assertTrue("send 1 carries its own messages", s1.indexOf(shared) >= 0)
        val prefix = s1.substring(0, end)
        assertTrue("send 2 extends send 1 with the markers removed", s2.startsWith(prefix))
        assertEquals(pair["sharedPrefixBytesWithoutMarkers"]!!.jsonPrimitive.intOrNull, prefix.toByteArray(Charsets.UTF_8).size)
    }

    // MARK: refusals

    @Test fun everyRefusalVectorIsRefusedForItsReason() {
        val cases = AnthropicKit.vectors["refusals"]!!.jsonArray.map { it.jsonObject }
        assertEquals(21, cases.size)
        for (c in cases) {
            val name = c["name"]!!.jsonPrimitive.content
            val expect = c["expect"]!!.jsonObject
            val mapperInput = c["mapperInput"] as? JsonObject
            if (mapperInput != null) {
                val want = expect["mappingError"]!!.jsonPrimitive.content
                try { AnthropicKit.body(mapperInput); fail("$name: the mapper must throw $want") }
                catch (e: AnthropicMessagesRequest.MappingException) { assertEquals(name, want, e.error.rawValue) }
                continue
            }
            val headers = (c["headers"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
            val got = AnthropicMessagesRequest.violations(headers, c["body"]!!.jsonObject)
            val want = expect["violations"]!!.jsonArray.map { v -> v.jsonObject.let { AnthropicMessagesRequest.Violation(it["code"]!!.jsonPrimitive.content, it["path"]!!.jsonPrimitive.content) } }
            assertEquals(name, want, got)
        }
    }

    /**
     * Both recorded wires (near.ai non-TEE, OpenRouter) put `caller: {type: direct}` on every tool_use, and the echo is unchanged:
     * the checker must let that block back out, or every tool round would refuse its own follow-up (iOS §13.1; kit 0.1.0 has no
     * vector with it).
     */
    @Test fun anEchoedToolUseWithItsCallerPasses() {
        val echoed = JsonArray(listOf(JsonObject(mapOf("type" to JsonPrimitive("tool_use"), "id" to JsonPrimitive("toolu_1"),
            "name" to JsonPrimitive("web_search"), "input" to JsonObject(emptyMap()), "caller" to JsonObject(mapOf("type" to JsonPrimitive("direct")))))))
        val history = listOf<Map<String, Any>>(
            mapOf("role" to "user", "content" to "hi"),
            mapOf("role" to "assistant", "content" to "", AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY to echoed),
            mapOf("role" to "tool", "tool_call_id" to "toolu_1", "content" to "r"),
        )
        val body = AnthropicMessagesRequest.body(history, emptyList(), true, "claude-opus-5-5", 16_000, AnthropicMessagesRequest.Thinking.NONE)
        assertEquals(emptyList<AnthropicMessagesRequest.Violation>(), AnthropicMessagesRequest.violations(AnthropicMessagesRequest.headers("k"), body))
        val messages = body["messages"]!!.jsonArray.toMutableList()
        val marked = JsonArray(listOf(JsonObject(mapOf("type" to JsonPrimitive("tool_use"), "id" to JsonPrimitive("toolu_1"),
            "name" to JsonPrimitive("web_search"), "input" to JsonObject(emptyMap()), "cache_control" to JsonObject(mapOf("type" to JsonPrimitive("ephemeral")))))))
        messages[1] = JsonObject(messages[1].jsonObject + ("content" to marked))
        val changed = JsonObject(body + ("messages" to JsonArray(messages)))
        assertEquals("any other added field still refuses", listOf(AnthropicMessagesRequest.Violation("unknownField", "messages.1.content.0")),
            AnthropicMessagesRequest.violations(emptyMap(), changed))
    }

    @Test fun aLateSystemMessageAndAnAssistantLastThrow() {
        fun mapped(messages: List<Map<String, Any>>): AnthropicMessagesRequest.MappingError? = try {
            AnthropicMessagesRequest.body(messages, emptyList(), true, "m", 1, AnthropicMessagesRequest.Thinking.NONE); null
        } catch (e: AnthropicMessagesRequest.MappingException) { e.error }
        assertEquals(AnthropicMessagesRequest.MappingError.LATE_SYSTEM, mapped(listOf(mapOf("role" to "user", "content" to "a"), mapOf("role" to "system", "content" to "b"))))
        assertEquals(AnthropicMessagesRequest.MappingError.TURN_ORDER, mapped(listOf(mapOf("role" to "user", "content" to "a"), mapOf("role" to "assistant", "content" to "b"))))
    }

    // MARK: streams

    @Test fun everyStreamVectorDecodesToItsTurn() {
        val cases = AnthropicKit.vectors["streams"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(9, cases.size)
        with(AnthropicKit) {
            for (c in cases) {
                val name = c["name"]!!.jsonPrimitive.content
                val expect = c["expect"]!!.jsonObject
                val turn = expect["turn"]!!.jsonObject
                val decoder = AnthropicStreamDecoder()
                val texts = ArrayList<String>(); val reasoning = StringBuilder()
                for (event in events(c["raw"]!!.jsonPrimitive.content)) {
                    val step = decoder.consume(event)
                    if (step.text.isNotEmpty()) texts += step.text
                    reasoning.append(step.reasoning)
                }
                assertEquals("$name: text deltas", expect["textDeltas"]!!.jsonArray.map { it.jsonPrimitive.content }.filter { it.isNotEmpty() }, texts)
                assertEquals("$name: reasoning deltas", expect["reasoningDeltas"]!!.jsonArray.joinToString("") { it.jsonPrimitive.content }, reasoning.toString())
                assertEquals("$name: content", turn.str("content"), decoder.content)
                assertEquals("$name: reasoning", turn.str("reasoning"), decoder.reasoning)
                val calls = JsonArray(decoder.toolCalls.keys.sorted().map { i -> decoder.toolCalls.getValue(i).let { call ->
                    JsonObject(mapOf("index" to JsonPrimitive(i), "id" to JsonPrimitive(call.id), "name" to JsonPrimitive(call.name), "arguments" to JsonPrimitive(call.arguments))) } })
                assertEquals("$name: tool calls", canonical(turn["toolCalls"]!!), canonical(calls))
                assertEquals("$name: stop reason", turn.str("stopReason"), decoder.stopReason)
                assertEquals("$name: message id", turn.str("messageID"), decoder.messageID)
                assertEquals("$name: prompt tokens", turn.int("promptTokens"), decoder.promptTokens)
                assertEquals("$name: cached tokens", turn.int("cachedTokens"), decoder.cachedTokens)
                assertEquals("$name: cache writes", turn.int("cacheWriteTokens"), decoder.cacheWriteTokens)
                assertEquals("$name: completion tokens", turn.int("completionTokens"), decoder.completionTokens)
                val error = expect["error"] as? JsonObject
                if (error != null) {
                    assertEquals("$name: error", AnthropicStreamDecoder.StreamError(error.str("type"), error.str("message"), error.int("status")), decoder.error)
                    assertNull("$name: a failed turn echoes nothing", decoder.assistantContent)
                } else {
                    assertNull(name, decoder.error)
                    val finish = finish(decoder.finishReason, decoder.terminated)
                    assertEquals("$name: finish", turn.str("finish"), finish)
                    assertEquals("$name: truncated", turn["wasTruncated"]!!.jsonPrimitive.booleanOrNull, finish == "length")
                    assertEquals("$name: the echo", canonical(turn["assistantContent"] ?: JsonArray(emptyList())), canonical(decoder.assistantContent ?: JsonArray(emptyList())))
                }
            }
        }
    }

    /** The same raw streams through [SseStreamParser], fed line by line as [OpenAiTransport] feeds it. */
    @Test fun everyStreamVectorReadsThroughTheParser() {
        val cases = AnthropicKit.vectors["streams"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        with(AnthropicKit) {
            for (c in cases) {
                val name = c["name"]!!.jsonPrimitive.content
                val expect = c["expect"]!!.jsonObject
                val turn = expect["turn"]!!.jsonObject
                val parser = SseStreamParser(wire = Provider.WireFormat.ANTHROPIC_MESSAGES)
                val content = StringBuilder(); val reasoning = StringBuilder(); var finishReason: String? = null
                fun handle(events: List<SseEvent>) = events.forEach { e ->
                    when (e) {
                        is SseEvent.Content -> content.append(e.text)
                        is SseEvent.Reasoning -> reasoning.append(e.text)
                        is SseEvent.Finish -> finishReason = e.reason
                        else -> Unit
                    }
                }
                for (line in c["raw"]!!.jsonPrimitive.content.split("\n")) {
                    handle(parser.consume(line + "\n"))
                    if (parser.sawDone || parser.streamFailed) break
                }
                val sawDone = parser.sawDone
                if (expect["error"] is JsonObject) {
                    assertTrue("$name: the turn fails", parser.streamFailed)
                    assertEquals("$name: what streamed before it", turn.str("content"), content.toString())
                    continue
                }
                if (!sawDone) handle(parser.consume("\n\n"))
                assertEquals("$name: content", turn.str("content"), content.toString())
                assertEquals("$name: reasoning", turn.str("reasoning"), reasoning.toString())
                assertEquals("$name: arguments", turn["toolCalls"]!!.jsonArray.map { it.jsonObject.str("arguments") },
                    parser.toolCalls.keys.sorted().map { parser.toolCalls.getValue(it).arguments })
                assertEquals(name, turn.str("messageID"), parser.chatCompletionId)
                assertEquals("$name: card prompt", turn.int("promptTokens"), parser.promptTokens)
                assertEquals("$name: card cache", turn.int("cachedTokens"), parser.cachedPromptTokens)
                assertEquals("$name: card completion", turn.int("completionTokens"), parser.completionTokens)
                assertEquals("$name: finish", turn.str("finish"), finish(finishReason, sawDone))
                assertFalse("$name: no decrypt on this wire", parser.decryptFailed)
            }
        }
    }

    // MARK: HTTP errors

    /**
     * The kit's error bodies through the production error line (the same [LlmError.apiErrorMessage] every provider uses).
     * teemoon does not retry (§11 Q9), so `retry-after` and `request-id` are read by nothing yet.
     */
    @Test fun everyHTTPErrorVectorReadsAsItsMessage() {
        val cases = AnthropicKit.vectors["httpErrors"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            val expect = c["expect"]!!.jsonObject
            val status = c["status"]!!.jsonPrimitive.intOrNull!!
            val line = LlmError.apiErrorMessage(c["body"]!!.jsonPrimitive.content, status, "anthropic")
            assertEquals("anthropic (http $status): ${expect["message"]!!.jsonPrimitive.content}", line)
            val type = expect["type"]!!.jsonPrimitive.content
            assertEquals("$type means $status in the stream too", status, AnthropicStreamDecoder.ERROR_STATUS[type])
        }
    }
}
