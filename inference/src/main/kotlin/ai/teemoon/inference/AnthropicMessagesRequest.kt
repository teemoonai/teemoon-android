// ports: teemoon/Inference/AnthropicMessagesRequest.swift @ iOS port pending (1.2.2)
//        (spec: teemoon-ios docs/ANTHROPIC_MESSAGES.md §3, §8, §9; kit conformance/anthropicmessages.json 0.1.0)
//
// The Messages API request: the engine's OpenAI-shape history mapped to a body, and the allowlist that body must pass before it
// may go on the wire. One of the two pieces the second wire format adds beside OpenAI-compatible (the other is
// AnthropicStreamDecoder); the engine, the history, the tools and the SSE reader stay shared. Kit: conformance/anthropicmessages.json.
package ai.teemoon.inference

import ai.teemoon.providers.AnthropicAdapter
import ai.teemoon.providers.ModelCapabilities
import ai.teemoon.providers.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

object AnthropicMessagesRequest {

    /**
     * `2026-10-21`: the latest version Anthropic's versioning page lists, and the one its own examples send. It makes
     * `temperature`/`top_p`/`top_k` a 400 — none of them is on the allowlist anyway. One constant with the catalogue's list request.
     */
    const val VERSION = AnthropicAdapter.VERSION
    const val PATH = "messages"
    /** The response's own content blocks, put on an assistant message by [GenerationEngine] for the echo. */
    const val PRIVATE_BLOCKS_KEY = "teemoon.anthropicContent"
    val MEDIA_TYPES: Set<String> = setOf("image/gif", "image/jpeg", "image/png", "image/webp")
    /** §11 Q5 / iOS §13.4: 16000, or the title's own cap. The saved model's `max_tokens` is read into the catalogue, not yet sent. */
    const val DEFAULT_MAX_TOKENS = 16_000
    const val MAX_BREAKPOINTS = 4

    enum class Thinking { NONE, ADAPTIVE }

    enum class MappingError(val rawValue: String) {
        IMAGE_URL("imageURL"), IMAGE_MEDIA_TYPE("imageMediaType"), UNKNOWN_PART("unknownPart"), LATE_SYSTEM("lateSystem"),
        UNKNOWN_ROLE("unknownRole"), TURN_ORDER("turnOrder"),
    }

    /** The history cannot be said on this wire: thrown before any body exists, so nothing is sent. */
    class MappingException(val error: MappingError) : IllegalArgumentException(error.rawValue)

    data class Violation(val code: String, val path: String) {
        override fun toString(): String = "$code@$path"
    }

    /** The body broke the allowlist: thrown before the wire, never sent. */
    class Refused(val violations: List<Violation>) : IllegalArgumentException(violations.joinToString(", "))

    /** The headers every request carries. Never `Authorization`, never `anthropic-beta`. Sorted, as the kit lists them. */
    fun headers(apiKey: String, to: String? = null): Map<String, String> =
        sortedMapOf("anthropic-version" to VERSION, "content-type" to "application/json", "x-api-key" to ai.teemoon.providers.CredentialHeaders.checked(apiKey, to))

    /**
     * Adaptive thinking only where Anthropic's own /v1/models said the saved model supports it (its adapter is the one that sets
     * THINKING from `capabilities.thinking.types.adaptive`). Elsewhere the field is omitted, never `disabled` (a 400 on Opus 5.5 /
     * Sonnet 5.5) and never `enabled` + `budget_tokens` (removed on current models). near.ai's `reasoning` feature says nothing
     * about adaptive support, so its Messages route omits it (iOS §13.3).
     */
    fun thinking(provider: Provider): Thinking =
        if (Provider.isAnthropicHost(Provider.parsedHost(provider.openAIBaseUrl)) && provider.modelCapabilities?.contains(ModelCapabilities.THINKING) == true)
            Thinking.ADAPTIVE else Thinking.NONE

    // MARK: - Mapping

    /**
     * [messages] is the engine's history ([GenerationEngine]'s maps, or parsed JSON); [tools] are wire-ready client tools
     * (`name`, `description`, `parameters`).
     *
     * [includeTools] false KEEPS `tools` and adds `tool_choice: {type: none}` (§5.2). Opus 5.5, Sonnet 5.5, Haiku 5.5, Fable 5.x and
     * Mythos 5.x sign every thinking block with a fingerprint of its prefix (`system`, `tools`, every earlier message); a request that
     * echoes a block after any of those changed fails the prefix check — always a 400 on Fable 5.2 / Mythos 5.x. Dropping `tools`
     * when the engine's rounds run out (as the OpenAI body does) would also leave tool_use blocks in history with no tools defined.
     * The check ignores `cache_control`, `tool_choice`, `max_tokens`, `thinking.display`, `model`, key order and formatting.
     *
     * Provider extra parameters and effort are never merged here: they would break the allowlist (kit vector `extra-param-leak`).
     */
    fun body(messages: List<Any?>, tools: List<Any?>, includeTools: Boolean, model: String, maxTokens: Int, thinking: Thinking): JsonObject {
        val history = messages.map { toJson(it) as? JsonObject ?: JsonObject(emptyMap()) }
        var systemText: String? = null
        var start = 0
        while (start < history.size && history[start].str("role") == "system") {
            val text = history[start].str("content") ?: ""
            systemText = systemText?.let { it + "\n\n" + text } ?: text
            start += 1
        }
        val turns = ArrayList<Pair<String, MutableList<JsonElement>>>()
        for (message in history.drop(start)) {
            var role = "user"
            val blocks: List<JsonElement> = when (message.str("role") ?: "") {
                "system" -> throw MappingException(MappingError.LATE_SYSTEM)
                "user" -> userBlocks(message["content"])
                "assistant" -> { role = "assistant"; assistantBlocks(message) }
                "tool" -> listOf(obj("type" to str("tool_result"), "tool_use_id" to str(message.str("tool_call_id") ?: ""),
                    "content" to str(message.str("content") ?: "")))
                else -> throw MappingException(MappingError.UNKNOWN_ROLE)
            }
            if (blocks.isEmpty()) continue
            // Consecutive same-role turns merge: parallel results and the engine's "searches are over" notice become one user turn,
            // tool_results first ("tool_result blocks must come FIRST … any text must come AFTER").
            if (turns.lastOrNull()?.first == role) turns.last().second += blocks else turns += role to blocks.toMutableList()
        }
        if (turns.firstOrNull()?.first != "user" || turns.lastOrNull()?.first != "user") throw MappingException(MappingError.TURN_ORDER)

        val body = LinkedHashMap<String, JsonElement>()
        body["model"] = str(model); body["max_tokens"] = JsonPrimitive(maxTokens); body["stream"] = JsonPrimitive(true)
        var system: MutableList<JsonObject>? = systemText?.takeIf { it.isNotEmpty() }?.let { mutableListOf(obj("type" to str("text"), "text" to str(it))) }
        var wireTools: MutableList<JsonObject>? = null
        val toolObjects = tools.map { toJson(it) as? JsonObject ?: JsonObject(emptyMap()) }
        if (toolObjects.isNotEmpty()) {
            wireTools = toolObjects.map { t ->
                // No `type`: each one is a client (custom) tool. teemoon's Brave tool keeps the name `web_search`.
                obj("name" to str(t.str("name") ?: ""), "description" to str(t.str("description") ?: ""),
                    "input_schema" to (t["parameters"] ?: obj("type" to str("object"))))
            }.toMutableList()
            if (!includeTools) body["tool_choice"] = obj("type" to str("none"))
        }
        if (thinking == Thinking.ADAPTIVE) body["thinking"] = obj("type" to str("adaptive"), "display" to str("summarized"))

        // Two breakpoints, never more (§9). 1: the end of the stable prefix (the system block, else the last tool). 2: the request's
        // last content block, always in a user turn. The markers move between sends, but the API ignores them for the cache key and
        // the prefix check, so send N+1's bytes extend send N's once they are removed (kit `cachePlacement`). Never on a thinking
        // block or an empty text block (both a 400), and teemoon places none on assistant blocks.
        val ephemeral = obj("type" to str("ephemeral"))
        if (system != null) system[system.lastIndex] = JsonObject(system.last() + ("cache_control" to ephemeral))
        else if (wireTools != null) wireTools[wireTools.lastIndex] = JsonObject(wireTools.last() + ("cache_control" to ephemeral))
        val last = turns.last().second
        last[last.lastIndex] = JsonObject((last.last() as JsonObject) + ("cache_control" to ephemeral))

        body["messages"] = JsonArray(turns.map { (role, blocks) -> obj("role" to str(role), "content" to JsonArray(blocks)) })
        system?.let { body["system"] = JsonArray(it) }
        wireTools?.let { body["tools"] = JsonArray(it) }
        return JsonObject(body)
    }

    private fun userBlocks(content: JsonElement?): List<JsonElement> {
        if (content is JsonPrimitive && content.isString) return if (content.content.isEmpty()) emptyList() else listOf(obj("type" to str("text"), "text" to content))
        val out = ArrayList<JsonElement>()
        for (part in (content as? JsonArray).orEmpty()) {
            val p = part as? JsonObject ?: throw MappingException(MappingError.UNKNOWN_PART)
            when (p.str("type") ?: "") {
                "text" -> p.str("text")?.takeIf { it.isNotEmpty() }?.let { out += obj("type" to str("text"), "text" to str(it)) }
                "image_url" -> out += imageBlock((p["image_url"] as? JsonObject)?.str("url") ?: "")
                else -> throw MappingException(MappingError.UNKNOWN_PART)
            }
        }
        return out
    }

    /** Inline base64 only. A remote URL would make the provider fetch it: refused before any body exists. */
    private fun imageBlock(url: String): JsonObject {
        if (!url.startsWith("data:")) throw MappingException(MappingError.IMAGE_URL)
        val comma = url.indexOf(',').let { if (it < 0) url.length else it }
        val head = url.substring(5, comma)
        val data = if (comma < url.length) url.substring(comma + 1) else ""
        val media = head.split(';').first()
        if (!head.endsWith(";base64") || media !in MEDIA_TYPES) throw MappingException(MappingError.IMAGE_MEDIA_TYPE)
        return obj("type" to str("image"), "source" to obj("type" to str("base64"), "media_type" to str(media), "data" to str(data)))
    }

    /**
     * The Messages transport's own blocks when it set them: thinking (with `signature`), redacted_thinking, text and tool_use, exactly
     * as the response streamed them. Within a tool-use turn they must go back complete, unmodified and in order, redacted and empty
     * ones included. Earlier user turns' thinking is never sent: the store keeps only text, so turn N+1 sends turn N's reply as text
     * (allowed, and no Room change; §3 "v1 rule").
     */
    private fun assistantBlocks(message: JsonObject): List<JsonElement> {
        (message[PRIVATE_BLOCKS_KEY] as? JsonArray)?.let { return it.toList() }
        val out = ArrayList<JsonElement>()
        message.str("content")?.takeIf { it.isNotEmpty() }?.let { out += obj("type" to str("text"), "text" to str(it)) }
        for (call in (message["tool_calls"] as? JsonArray).orEmpty()) {
            val c = call as? JsonObject ?: continue
            val fn = c["function"] as? JsonObject ?: JsonObject(emptyMap())
            val arguments = fn.str("arguments")?.takeIf { it.isNotEmpty() } ?: "{}"
            val input = runCatching { Json.parseToJsonElement(arguments) }.getOrNull() ?: JsonObject(emptyMap())
            out += obj("type" to str("tool_use"), "id" to str(c.str("id") ?: ""), "name" to str(fn.str("name") ?: ""), "input" to input)
        }
        return out
    }

    // MARK: - Bytes

    /**
     * The kit's `bodyBytes`: sorted keys at every depth, compact, UTF-8, `/` written as `\/` — exactly what iOS's
     * `JSONSerialization(.sortedKeys)` writes. kotlinx.serialization neither sorts nor escapes `/`, so this writer is ours. Byte
     * equality with iOS is the kit's stricter check; the prompt cache needs only stable bytes on this platform.
     */
    fun bytes(body: JsonElement): ByteArray = StringBuilder().also { write(body, it) }.toString().toByteArray(Charsets.UTF_8)

    private fun write(e: JsonElement, out: StringBuilder) {
        when (e) {
            is JsonObject -> {
                out.append('{')
                e.entries.sortedBy { it.key }.forEachIndexed { i, (k, v) -> if (i > 0) out.append(','); quote(k, out); out.append(':'); write(v, out) }
                out.append('}')
            }
            is JsonArray -> { out.append('['); e.forEachIndexed { i, v -> if (i > 0) out.append(','); write(v, out) }; out.append(']') }
            is JsonNull -> out.append("null")
            is JsonPrimitive -> if (e.isString) quote(e.content, out) else out.append(e.content)
        }
    }

    private fun quote(s: String, out: StringBuilder) {
        out.append('"')
        for (ch in s) when (ch) {
            '"' -> out.append("\\\""); '\\' -> out.append("\\\\"); '/' -> out.append("\\/")
            '\n' -> out.append("\\n"); '\r' -> out.append("\\r"); '\t' -> out.append("\\t")
            '\b' -> out.append("\\b"); '\u000C' -> out.append("\\f")
            else -> if (ch < ' ') out.append("\\u%04x".format(ch.code)) else out.append(ch)
        }
        out.append('"')
    }

    // MARK: - Allowlist (§8; the kit's `allowlist` and `refusalCodes` are normative)

    val TOP_LEVEL: Set<String> = setOf("cache_control", "max_tokens", "messages", "model", "stream", "system", "thinking", "tool_choice", "tools")
    val ALLOWED_HEADERS: Set<String> = setOf("anthropic-version", "content-type", "x-api-key")
    private val USER_BLOCK_FIELDS: Map<String, Set<String>> = mapOf(
        "text" to setOf("type", "text", "cache_control"), "image" to setOf("type", "source", "cache_control"),
        "tool_result" to setOf("type", "tool_use_id", "content", "is_error", "cache_control"),
    )
    /**
     * `caller` on tool_use (iOS §13.1): both recorded wires (near.ai non-TEE, OpenRouter) put `caller: {type: direct}` on every
     * tool_use, and the echo is unchanged, so without it the checker would refuse every tool round's own follow-up. Kit 0.1.0 has no
     * vector with it; `AnthropicMessagesKitTest.anEchoedToolUseWithItsCallerPasses` and the recorded f5 replies pin it here.
     */
    private val ASSISTANT_BLOCK_FIELDS: Map<String, Set<String>> = mapOf(
        "text" to setOf("type", "text", "citations"), "thinking" to setOf("type", "thinking", "signature"),
        "redacted_thinking" to setOf("type", "data"), "tool_use" to setOf("type", "id", "name", "input", "caller"),
    )
    /** Server tools and Anthropic-defined client tools: the search would leave teemoon's Brave tool and its key, the rest run code. */
    private val SERVER_TOOL_PREFIXES: List<Pair<String, String>> = listOf(
        "web_search_" to "serverTool", "web_fetch_" to "serverTool", "code_execution_" to "serverTool", "computer_" to "serverTool",
        "bash_" to "serverTool", "text_editor_" to "serverTool", "memory_" to "serverTool", "tool_search_tool_" to "serverTool",
        "browser_" to "serverTool", "mcp_toolset" to "mcpServers",
    )

    /** The only `caller` an echoed tool_use may carry: both recorded wires send exactly this (1.2.2 security review: pinned, not any object). */
    private val DIRECT_CALLER = JsonObject(mapOf("type" to JsonPrimitive("direct")))

    /**
     * An echoed text block's `citations`: a list of flat citation objects, each with a string `type` (char_location,
     * web_search_result_location, …) and only scalar fields. Anything else is not a citation the API wrote for teemoon to echo.
     */
    private fun citationsShape(value: JsonElement?): Boolean = value is JsonNull || (value is JsonArray && value.all { c ->
        c is JsonObject && c.str("type") != null && c.values.all { it is JsonPrimitive }
    })

    /**
     * Every rule the request breaks. Empty means it may go on the wire; production throws [Refused] on any. A field of the wrong SHAPE is
     * a violation, never skipped (1.2.2 security review): `messages` not a list of {role, content}, `content` neither text nor a list of
     * blocks, `system` neither text nor a list of text blocks, `tools` not a list of objects.
     */
    fun violations(headers: Map<String, String>, body: JsonObject): List<Violation> {
        val out = ArrayList<Violation>()
        for (name in headers.keys.sorted()) {
            val lower = name.lowercase()
            if (lower == "anthropic-beta") out += Violation("betaHeader", "headers.$name")
            else if (lower !in ALLOWED_HEADERS) out += Violation("unknownHeader", "headers.$name")
        }
        for (key in body.keys.sorted()) {
            when {
                key == "mcp_servers" -> out += Violation("mcpServers", key)
                key == "container" -> out += Violation("container", key)
                key !in TOP_LEVEL -> out += Violation("unknownTopLevel", key)
            }
        }
        if (!isTrue(body["stream"])) out += Violation("notStreaming", "stream")
        body["thinking"]?.let { thinking ->
            val t = thinking as? JsonObject ?: JsonObject(emptyMap())
            val displayField = t["display"]
            val display = (displayField as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "summarized"
            val ok = t.str("type") == "adaptive" && t.keys.all { it in setOf("type", "display") } &&
                (displayField == null || (displayField is JsonPrimitive && displayField.isString)) && display in setOf("summarized", "omitted")
            if (!ok) out += Violation("thinkingShape", "thinking")
        }
        body["tool_choice"]?.let { choice ->
            val c = choice as? JsonObject ?: JsonObject(emptyMap())
            if (!(c.size == 1 && c.str("type") == "none")) out += Violation("toolChoice", "tool_choice")
        }
        body["tools"]?.let { if (it !is JsonArray) out += Violation("blockType", "tools") }
        (body["tools"] as? JsonArray).orEmpty().forEachIndexed { k, el ->
            val tool = el as? JsonObject ?: run { out += Violation("unknownField", "tools.$k"); return@forEachIndexed }
            val type = tool.str("type")
            if (tool["type"] != null && type != "custom") {
                val code = SERVER_TOOL_PREFIXES.firstOrNull { type?.startsWith(it.first) == true }?.second ?: "serverTool"
                out += Violation(code, "tools.$k")
            } else if (!tool.keys.all { it in setOf("name", "description", "input_schema", "cache_control", "type") }) {
                out += Violation("unknownField", "tools.$k")
            }
        }
        when (val system = body["system"]) {
            null -> {}
            is JsonArray -> system.forEachIndexed { k, el ->
                val block = el as? JsonObject
                if (block?.str("type") != "text" || !block.keys.all { it in setOf("type", "text", "cache_control") }) out += Violation("blockType", "system.$k")
            }
            else -> if (!(system is JsonPrimitive && system.isString)) out += Violation("blockType", "system")
        }
        if (breakpoints(body) > MAX_BREAKPOINTS) out += Violation("tooManyBreakpoints", "cache_control")
        if (body["messages"] !is JsonArray) out += Violation("blockType", "messages")
        (body["messages"] as? JsonArray).orEmpty().forEachIndexed { m, el ->
            val message = el as? JsonObject ?: run { out += Violation("role", "messages.$m"); return@forEachIndexed }
            if (!message.keys.all { it == "role" || it == "content" }) out += Violation("unknownField", "messages.$m")
            val role = message.str("role")
            if (role != "user" && role != "assistant") { out += Violation("role", "messages.$m"); return@forEachIndexed }
            val content = message["content"]
            val blocks: List<JsonObject> = when {
                content is JsonPrimitive && content.isString -> listOf(obj("type" to str("text"), "text" to content))
                content is JsonArray -> content.mapIndexedNotNull { k, b -> (b as? JsonObject) ?: run { out += Violation("blockType", "messages.$m.content.$k"); null } }
                else -> { out += Violation("blockType", "messages.$m.content"); emptyList() }
            }
            blocks.forEachIndexed { k, block ->
                val at = "messages.$m.content.$k"
                if (role == "user") checkUserBlock(block, at, nested = false, out) else checkAssistantBlock(block, at, out)
            }
        }
        return out
    }

    /**
     * `cache_control` markers where the API reads them: the top level, each system block, each tool, each message content block and each
     * block inside a tool_result. Counted on the structure, never in the bytes (1.2.2 security review): a tool whose schema names a
     * property `cache_control`, or a tool_use input with that key, is not a breakpoint.
     */
    fun breakpoints(body: JsonObject): Int {
        fun marked(e: JsonElement?) = if ((e as? JsonObject)?.containsKey("cache_control") == true) 1 else 0
        var n = marked(body)
        (body["system"] as? JsonArray)?.forEach { n += marked(it) }
        (body["tools"] as? JsonArray)?.forEach { n += marked(it) }
        (body["messages"] as? JsonArray)?.forEach { m ->
            ((m as? JsonObject)?.get("content") as? JsonArray)?.forEach { b ->
                n += marked(b)
                if ((b as? JsonObject)?.str("type") == "tool_result") (b["content"] as? JsonArray)?.forEach { n += marked(it) }
            }
        }
        return n
    }

    private fun isTrue(value: JsonElement?): Boolean = value is JsonPrimitive && value !is JsonNull && !value.isString && value.content == "true"

    private fun checkSource(source: JsonObject, at: String, out: MutableList<Violation>) {
        when (source.str("type") ?: "") {
            "base64" -> {
                if ((source.str("media_type") ?: "") !in MEDIA_TYPES) out += Violation("imageMediaType", at)
                if (!source.keys.all { it in setOf("type", "media_type", "data") }) out += Violation("unknownField", at)
            }
            "url" -> out += Violation("imageURL", at)
            "file" -> out += Violation("filesAPI", at)
            else -> out += Violation("unknownSource", at)
        }
    }

    private fun checkUserBlock(block: JsonObject, at: String, nested: Boolean, out: MutableList<Violation>) {
        val type = block.str("type") ?: ""
        if (type == "document") {
            val source = (block["source"] as? JsonObject)?.str("type")
            out += Violation(when (source) { "file" -> "filesAPI"; "url" -> "documentURL"; else -> "blockType" }, at)
            return
        }
        val allowed = USER_BLOCK_FIELDS[type]
        if (allowed == null || (nested && type == "tool_result")) { out += Violation("blockType", at); return }
        if (!block.keys.all { it in allowed }) out += Violation("unknownField", at)
        if (type == "image") checkSource(block["source"] as? JsonObject ?: JsonObject(emptyMap()), "$at.source", out)
        if (type == "tool_result") block["content"]?.let { c ->
            if (!(c is JsonArray || (c is JsonPrimitive && c.isString))) out += Violation("blockType", "$at.content")
        }
        if (type == "tool_result") (block["content"] as? JsonArray)?.forEachIndexed { j, el ->
            val b = el as? JsonObject ?: JsonObject(emptyMap())
            val innerAt = "$at.content.$j"
            if ((b.str("type") ?: "") in setOf("text", "image")) checkUserBlock(b, innerAt, nested = true, out) else out += Violation("blockType", innerAt)
        }
    }

    private fun checkAssistantBlock(block: JsonObject, at: String, out: MutableList<Violation>) {
        val type = block.str("type") ?: ""
        val allowed = ASSISTANT_BLOCK_FIELDS[type]
        when {
            type == "server_tool_use" || type.endsWith("_tool_result") -> out += Violation("serverTool", at)
            // cache_control on a thinking block is a 400; teemoon places none on assistant blocks.
            allowed != null -> {
                if (!block.keys.all { it in allowed }) out += Violation("unknownField", at)
                else if (type == "tool_use" && "caller" in block && block["caller"] != DIRECT_CALLER) out += Violation("unknownField", "$at.caller")
                else if (type == "text" && "citations" in block && !citationsShape(block["citations"])) out += Violation("unknownField", "$at.citations")
            }
            else -> out += Violation("blockType", at)
        }
    }

    // MARK: - JSON

    /** The engine's `Map<String, Any>` history as JSON; a [JsonElement] (the echoed blocks) passes through unchanged. */
    fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJson(v) })
        is List<*> -> JsonArray(value.map { toJson(it) })
        else -> JsonPrimitive(value.toString())
    }

    private fun str(s: String) = JsonPrimitive(s)
    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(linkedMapOf(*pairs))
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
