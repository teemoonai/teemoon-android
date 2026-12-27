// ports: teemoon/Inference/AnthropicStreamDecoder.swift @ iOS port pending (1.2.2)
//        (spec: teemoon-ios docs/ANTHROPIC_MESSAGES.md §4; kit conformance/anthropicmessages.json `streams`)
//
// Messages API SSE events → one turn. SseStreamParser hands it each `data:` object; it never reads the `event:` name (the JSON's
// `type` matches it, and OkHttp-style readers deliver the two apart — switch on the data).
package ai.teemoon.inference

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The order is: `message_start`; per block `content_block_start` → `content_block_delta`* → `content_block_stop`; then
 * `message_delta` (one or more); then `message_stop`. `ping` may arrive anywhere; an `error` event can arrive after a 200; new event
 * types can appear and are ignored, as the docs say to.
 */
class AnthropicStreamDecoder {

    /** What one event added that the reader shows or times: visible text and thinking text, in arrival order. */
    data class Step(val text: String = "", val reasoning: String = "")

    /** An `error` event: the turn has failed. [status] is the type's HTTP meaning, for the error copy (overloaded_error → 529). */
    data class StreamError(val type: String?, val message: String?, val status: Int?)

    companion object {
        val ERROR_STATUS: Map<String, Int> = mapOf(
            "invalid_request_error" to 400, "authentication_error" to 401, "billing_error" to 402, "permission_error" to 403,
            "not_found_error" to 404, "request_too_large" to 413, "rate_limit_error" to 429, "api_error" to 500,
            "timeout_error" to 504, "overloaded_error" to 529,
        )
    }

    var messageID: String? = null; private set
    var content: String = ""; private set
    var reasoning: String = ""; private set
    var stopReason: String? = null; private set
    /** `message_stop` arrived: this wire's counterpart of `[DONE]`. */
    var terminated: Boolean = false; private set
    var error: StreamError? = null; private set
    /** Cumulative: `message_start`'s, overwritten field by field by each `message_delta` (the docs: usage there is cumulative). */
    private val usage = LinkedHashMap<String, JsonElement>()
    private val calls = sortedMapOf<Int, ToolCallState>()
    /** Finished tool_use blocks, keyed by block index (sorted keys are call order, the existing contract). */
    val toolCalls: Map<Int, ToolCallState> get() = calls

    private val blocks = sortedMapOf<Int, MutableMap<String, JsonElement>>()
    private val toolJson = HashMap<Int, StringBuilder>()
    private val needsSeparator = HashSet<Int>()

    /** Reads one `data:` object. After `message_stop` or an `error`, nothing more is read. */
    fun consume(event: JsonObject): Step {
        if (terminated || error != null) return Step()
        var text = ""; var thought = ""
        when (event.str("type") ?: "") {
            "message_start" -> {
                val message = event["message"] as? JsonObject ?: JsonObject(emptyMap())
                messageID = message.str("id")
                (message["usage"] as? JsonObject)?.let { usage.putAll(it) }
            }
            "content_block_start" -> {
                val index = event.int("index") ?: return Step()
                val block = event["content_block"] as? JsonObject ?: return Step()
                if (block.str("type") == "tool_use") toolJson[index] = StringBuilder()
                // "\n\n" between two thinking blocks that both carry text: the second opens empty and its first non-empty delta adds it.
                if (block.str("type") == "thinking" && reasoning.isNotEmpty() && (block.str("thinking") ?: "").isEmpty()) needsSeparator += index
                blocks[index] = block.toMutableMap()
            }
            "content_block_delta" -> {
                val index = event.int("index") ?: return Step()
                val block = blocks[index] ?: return Step()
                val delta = event["delta"] as? JsonObject ?: JsonObject(emptyMap())
                val blockType = block.str("type")
                when (delta.str("type") ?: "") {
                    "text_delta" -> if (blockType == "text") {
                        val chunk = delta.str("text") ?: ""
                        block["text"] = JsonPrimitive((block.str("text") ?: "") + chunk)
                        content += chunk; text += chunk
                    }
                    // Under `display: omitted` the single delta is an empty string: the block is kept for the echo, nothing is shown.
                    "thinking_delta" -> if (blockType == "thinking") {
                        val chunk = delta.str("thinking") ?: ""
                        if (chunk.isNotEmpty()) {
                            if (needsSeparator.remove(index)) { reasoning += "\n\n"; thought += "\n\n" }
                            reasoning += chunk; thought += chunk
                        }
                        block["thinking"] = JsonPrimitive((block.str("thinking") ?: "") + chunk)
                    }
                    "signature_delta" -> if (blockType == "thinking")
                        block["signature"] = JsonPrimitive((block.str("signature") ?: "") + (delta.str("signature") ?: ""))
                    "input_json_delta" -> if (blockType == "tool_use") toolJson.getOrPut(index) { StringBuilder() }.append(delta.str("partial_json") ?: "")
                    else -> Unit   // a new delta type: ignored
                }
            }
            "content_block_stop" -> {
                val index = event.int("index") ?: return Step()
                val block = blocks[index] ?: return Step()
                needsSeparator.remove(index)
                if (block.str("type") == "tool_use") {
                    // near.ai sends ONE empty fragment for a tool with no input (recorded f5; OpenRouter sends "{}"), and a block may stop
                    // with no delta at all (§10.5): both are {}.
                    val fragments = toolJson.remove(index)?.toString().orEmpty()
                    val arguments = fragments.ifEmpty { "{}" }
                    block["input"] = runCatching { Json.parseToJsonElement(arguments) }.getOrNull() ?: JsonObject(emptyMap())
                    calls[index] = ToolCallState(id = block.str("id") ?: "", name = block.str("name") ?: "", arguments = arguments)
                }
            }
            "message_delta" -> {
                (event["delta"] as? JsonObject)?.let { d -> if ("stop_reason" in d) stopReason = d.str("stop_reason") }
                (event["usage"] as? JsonObject)?.let { usage.putAll(it) }
            }
            "message_stop" -> terminated = true
            "error" -> {
                val body = event["error"] as? JsonObject ?: JsonObject(emptyMap())
                val type = body.str("type")
                error = StreamError(type, body.str("message"), type?.let { ERROR_STATUS[it] })
            }
            else -> Unit   // ping, and event types added later
        }
        return Step(text, thought)
    }

    // MARK: - The turn

    private fun tokens(key: String): Int? = (usage[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.intOrNull

    /** input + cache writes + cache reads, so cached ⊂ prompt as on the OpenAI wire: the card's cache % reads the same number. */
    val promptTokens: Int?
        get() {
            val input = tokens("input_tokens") ?: return null
            return input + (tokens("cache_creation_input_tokens") ?: 0) + (tokens("cache_read_input_tokens") ?: 0)
        }
    val cachedTokens: Int? get() = tokens("cache_read_input_tokens")
    val cacheWriteTokens: Int? get() = tokens("cache_creation_input_tokens")
    val completionTokens: Int? get() = tokens("output_tokens")

    /**
     * The stop reason in the OpenAI reader's terms, which the reply machine reads (ChatViewModel.replyEnd): `end_turn` and
     * `stop_sequence` stop; `max_tokens` and `model_context_window_exceeded` length (so the reasoning-only fallback never shows a
     * cut scratchpad); `refusal` content_filter (partial text stays). null for a tool round, `pause_turn` (only server tools produce
     * it, and teemoon sends none) and anything unknown.
     */
    val finishReason: String?
        get() = when (stopReason ?: "") {
            "end_turn", "stop_sequence" -> "stop"
            "max_tokens", "model_context_window_exceeded" -> "length"
            "refusal" -> "content_filter"
            else -> null
        }

    /** The response's content in block order, as the next request of this turn echoes it unchanged. null after an error. */
    val assistantContent: JsonArray?
        get() = if (error != null) null else JsonArray(blocks.values.map { JsonObject(it) })

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun MutableMap<String, JsonElement>.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.intOrNull
}
