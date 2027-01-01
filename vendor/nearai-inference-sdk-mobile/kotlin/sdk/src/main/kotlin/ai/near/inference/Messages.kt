package ai.near.inference

import java.util.Collections

/** One message of a Messages request. */
public class MessageParam(
    public val role: String,
    public val content: JsonNode,
) {
    @JvmSynthetic
    internal fun json(): JsonNode = JsonNode.obj("role" to JsonNode.of(role), "content" to content)

    override fun equals(other: Any?): Boolean = other is MessageParam && role == other.role && content == other.content
    override fun hashCode(): Int = 31 * role.hashCode() + content.hashCode()
    override fun toString(): String = "MessageParam($role)"

    public companion object {
        @JvmStatic public fun user(text: String): MessageParam = MessageParam("user", JsonNode.of(text))
        @JvmStatic public fun assistant(text: String): MessageParam = MessageParam("assistant", JsonNode.of(text))
    }
}

/** A complete Messages reply. */
public class AssistantMessage private constructor(
    public val json: JsonNode,
    data: ByteArray,
) : ReceiptIdentifiable {
    public class ContentBlock internal constructor(public val json: JsonNode) {
        public val type: String = json.string("type") ?: ""

        public val text: String? = json.string("text")

        public val id: String? = json.string("id")
        public val name: String? = json.string("name")
        public val input: JsonNode? = json["input"]
    }

    public class Usage internal constructor(public val json: JsonNode) {
        public val inputTokens: Long? = json.long("input_tokens")
        public val outputTokens: Long? = json.long("output_tokens")
    }

    private val bytes = data.copyOf()

    public val data: ByteArray get() = bytes.copyOf()

    public val id: String = json.string("id") ?: ""
    public val type: String? = json.string("type")
    public val role: String? = json.string("role")
    public val model: String? = json.string("model")
    public val content: List<ContentBlock> = Collections.unmodifiableList(json.list("content").map(::ContentBlock))

    public val stopReason: String? = json.string("stop_reason")
    public val stopSequence: String? = json.string("stop_sequence")
    public val usage: Usage? = json.objectMember("usage")?.let(::Usage)

    override val receiptId: String? get() = id

    public val text: String get() = content.mapNotNull { if (it.type == "text") it.text else null }.joinToString("")

    override fun toString(): String = "AssistantMessage(id=$id)"

    internal companion object {
        @JvmSynthetic
        internal fun of(json: JsonNode, data: ByteArray) = AssistantMessage(json, data)

        @JvmSynthetic
        internal fun block(json: JsonNode) = ContentBlock(json)
    }
}

/** One event of a streamed Messages reply. */
public class MessageStreamEvent(public val json: JsonNode) {
    public val type: String = json.string("type") ?: ""

    public val index: Int? = json.int("index")

    public val message: AssistantMessage? = json.objectMember("message")?.let { AssistantMessage.of(it, ByteArray(0)) }

    public val contentBlock: AssistantMessage.ContentBlock? = json.objectMember("content_block")?.let { AssistantMessage.block(it) }

    public val delta: JsonNode? = json["delta"]

    public val text: String get() = if (delta?.string("type") == "text_delta") delta.string("text") ?: "" else ""

    override fun toString(): String = "MessageStreamEvent($type)"
}

public class Messages private constructor(private val engine: InferenceEngine) {
    private fun body(
        model: String, maxTokens: Int, messages: List<MessageParam>, system: String?, temperature: Double?, topP: Double?, topK: Int?,
        stopSequences: List<String>?, tools: List<JsonNode>?, toolChoice: JsonNode?, stream: Boolean,
    ): RequestBody {
        val body = RequestBody()
        body.set("model", model)
        body.set("max_tokens", maxTokens)
        body.setList("messages", messages.map { it.json() })
        body.set("system", system)
        body.set("temperature", temperature)
        body.set("top_p", topP)
        body.set("top_k", topK)
        body.setStrings("stop_sequences", stopSequences)
        body.setList("tools", tools)
        body.set("tool_choice", toolChoice)
        if (stream) body.set("stream", true)
        return body
    }

    @JvmOverloads
    public suspend fun create(
        model: String, maxTokens: Int, messages: List<MessageParam>, system: String? = null, temperature: Double? = null, topP: Double? = null,
        topK: Int? = null, stopSequences: List<String>? = null, tools: List<JsonNode>? = null, toolChoice: JsonNode? = null,
        extraBody: Map<String, JsonNode> = emptyMap(), extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): AssistantMessage = create(
        body(model, maxTokens, messages, system, temperature, topP, topK, stopSequences, tools, toolChoice, false).bytes(extraBody), extraHeaders, maxRetries,
    )

    @JvmOverloads
    public suspend fun create(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): AssistantMessage {
        val (node, data) = engine.create(InferenceEndpoint.MESSAGES, json, extraHeaders, maxRetries)
        return AssistantMessage.of(node, data)
    }

    @JvmOverloads
    public fun stream(
        model: String, maxTokens: Int, messages: List<MessageParam>, system: String? = null, temperature: Double? = null, topP: Double? = null,
        topK: Int? = null, stopSequences: List<String>? = null, tools: List<JsonNode>? = null, toolChoice: JsonNode? = null,
        extraBody: Map<String, JsonNode> = emptyMap(), extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): InferenceStream<MessageStreamEvent> = stream(
        body(model, maxTokens, messages, system, temperature, topP, topK, stopSequences, tools, toolChoice, true).bytes(extraBody), extraHeaders, maxRetries,
    )

    @JvmOverloads
    public fun stream(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): InferenceStream<MessageStreamEvent> =
        engine.events(InferenceEndpoint.MESSAGES, json, extraHeaders, maxRetries, ::MessageStreamEvent)

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = Messages(engine)
    }
}
