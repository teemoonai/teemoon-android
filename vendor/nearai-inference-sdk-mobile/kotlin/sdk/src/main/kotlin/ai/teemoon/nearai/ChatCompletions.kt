package ai.teemoon.nearai

import java.util.Collections

public class Chat private constructor(private val engine: InferenceEngine) {
    public val completions: ChatCompletions = ChatCompletions.of(engine)

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = Chat(engine)
    }
}

/** One message of a Chat Completions request. */
public class ChatMessage @JvmOverloads constructor(
    @get:JvmName("getRole") public val role: Role,
    /** Text, or content parts as the API defines them. */
    public val content: JsonNode?,
    /** The call a `tool` message answers. */
    public val toolCallId: String? = null,
    toolCalls: List<JsonNode>? = null,
    extra: Map<String, JsonNode> = emptyMap(),
) {
    @JvmInline
    public value class Role(public val value: String) {
        override fun toString(): String = value

        public companion object {
            public val SYSTEM: Role = Role("system")
            public val DEVELOPER: Role = Role("developer")
            public val USER: Role = Role("user")
            public val ASSISTANT: Role = Role("assistant")
            public val TOOL: Role = Role("tool")
        }
    }

    public val toolCalls: List<JsonNode>? = toolCalls?.let { Collections.unmodifiableList(ArrayList(it)) }

    /** Any other member of the message object. */
    public val extra: Map<String, JsonNode> = Collections.unmodifiableMap(LinkedHashMap(extra))

    @JvmSynthetic
    internal fun json(): JsonNode {
        val members = LinkedHashMap(extra)
        members["role"] = JsonNode.of(role.value)
        content?.let { members["content"] = it }
        toolCallId?.let { members["tool_call_id"] = JsonNode.of(it) }
        toolCalls?.let { members["tool_calls"] = JsonNode.arr(it) }
        return JsonNode.obj(members)
    }

    override fun equals(other: Any?): Boolean =
        other is ChatMessage && role == other.role && content == other.content && toolCallId == other.toolCallId && toolCalls == other.toolCalls &&
            extra == other.extra
    override fun hashCode(): Int = json().hashCode()
    override fun toString(): String = "ChatMessage(${role.value})"

    public companion object {
        @JvmStatic public fun system(text: String): ChatMessage = ChatMessage(Role.SYSTEM, JsonNode.of(text))
        @JvmStatic public fun user(text: String): ChatMessage = ChatMessage(Role.USER, JsonNode.of(text))
        @JvmStatic public fun assistant(text: String): ChatMessage = ChatMessage(Role.ASSISTANT, JsonNode.of(text))
        @JvmStatic public fun tool(text: String, toolCallId: String): ChatMessage = ChatMessage(Role.TOOL, JsonNode.of(text), toolCallId)

        @JvmStatic public fun of(role: String, content: JsonNode?): ChatMessage = ChatMessage(Role(role), content)
    }
}

public class ChatCompletion private constructor(
    /** The whole reply, with members the typed ones leave out. */
    public val json: JsonNode,
    data: ByteArray,
) : ReceiptIdentifiable {
    public class Message internal constructor(public val json: JsonNode) {
        public val role: String? = json.string("role")
        public val content: String? = json.string("content")

        public val reasoningContent: String? = json.string("reasoning_content")
        public val refusal: String? = json.string("refusal")
        public val toolCalls: List<ToolCall> = Collections.unmodifiableList(json.list("tool_calls").map(::ToolCall))
    }

    public class ToolCall internal constructor(public val json: JsonNode) {
        public val id: String? = json.string("id")
        public val type: String? = json.string("type")
        public val name: String? = json["function"]?.string("name")

        public val arguments: String? = json["function"]?.string("arguments")
    }

    public class Choice internal constructor(public val json: JsonNode) {
        public val index: Int? = json.int("index")
        public val message: Message = Message(json["message"] ?: JsonNode.Null)
        public val finishReason: String? = json.string("finish_reason")
    }

    public class Usage internal constructor(public val json: JsonNode) {
        public val promptTokens: Long? = json.long("prompt_tokens")
        public val completionTokens: Long? = json.long("completion_tokens")
        public val totalTokens: Long? = json.long("total_tokens")
    }

    private val bytes = data.copyOf()

    public val data: ByteArray get() = bytes.copyOf()

    public val id: String = json.string("id") ?: ""
    public val `object`: String? = json.string("object")
    public val created: Long? = json.long("created")
    public val model: String? = json.string("model")
    public val choices: List<Choice> = Collections.unmodifiableList(json.list("choices").map(::Choice))
    public val usage: Usage? = json.objectMember("usage")?.let(::Usage)

    override val receiptId: String? get() = id

    override fun toString(): String = "ChatCompletion(id=$id)"

    internal companion object {
        @JvmSynthetic
        internal fun of(json: JsonNode, data: ByteArray) = ChatCompletion(json, data)
    }
}

/** One event of a streamed Chat Completions reply. */
public class ChatCompletionChunk(public val json: JsonNode) {
    public class Delta internal constructor(public val json: JsonNode) {
        public val role: String? = json.string("role")
        public val content: String? = json.string("content")
        public val reasoningContent: String? = json.string("reasoning_content")

        public val toolCalls: List<JsonNode> = json.list("tool_calls")
    }

    public class Choice internal constructor(public val json: JsonNode) {
        public val index: Int? = json.int("index")
        public val delta: Delta = Delta(json["delta"] ?: JsonNode.Null)
        public val finishReason: String? = json.string("finish_reason")
    }

    public val id: String? = json.string("id")
    public val model: String? = json.string("model")
    public val created: Long? = json.long("created")
    public val choices: List<Choice> = Collections.unmodifiableList(json.list("choices").map(::Choice))

    /** Present on the last chunk when the request asked for usage. */
    public val usage: ChatCompletion.Usage? = json.objectMember("usage")?.let { ChatCompletion.Usage(it) }

    public val text: String get() = choices.firstOrNull()?.delta?.content ?: ""

    override fun toString(): String = "ChatCompletionChunk(id=$id)"
}

public class ChatCompletions private constructor(private val engine: InferenceEngine) {
    private fun body(
        model: String, messages: List<ChatMessage>, temperature: Double?, topP: Double?, maxTokens: Int?, maxCompletionTokens: Int?,
        stop: List<String>?, seed: Long?, tools: List<JsonNode>?, toolChoice: JsonNode?, responseFormat: JsonNode?, stream: Boolean,
    ): RequestBody {
        val body = RequestBody()
        body.set("model", model)
        body.setList("messages", messages.map { it.json() })
        body.set("temperature", temperature)
        body.set("top_p", topP)
        body.set("max_tokens", maxTokens)
        body.set("max_completion_tokens", maxCompletionTokens)
        body.setStrings("stop", stop)
        body.set("seed", seed)
        body.setList("tools", tools)
        body.set("tool_choice", toolChoice)
        body.set("response_format", responseFormat)
        if (stream) body.set("stream", true)
        return body
    }

    @JvmOverloads
    public suspend fun create(
        model: String, messages: List<ChatMessage>, temperature: Double? = null, topP: Double? = null, maxTokens: Int? = null,
        maxCompletionTokens: Int? = null, stop: List<String>? = null, seed: Long? = null, tools: List<JsonNode>? = null,
        toolChoice: JsonNode? = null, responseFormat: JsonNode? = null, extraBody: Map<String, JsonNode> = emptyMap(),
        extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): ChatCompletion = create(
        body(model, messages, temperature, topP, maxTokens, maxCompletionTokens, stop, seed, tools, toolChoice, responseFormat, false).bytes(extraBody),
        extraHeaders, maxRetries,
    )

    @JvmOverloads
    public suspend fun create(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): ChatCompletion {
        val (node, data) = engine.create(InferenceEndpoint.CHAT_COMPLETIONS, json, extraHeaders, maxRetries)
        return ChatCompletion.of(node, data)
    }

    @JvmOverloads
    public fun stream(
        model: String, messages: List<ChatMessage>, temperature: Double? = null, topP: Double? = null, maxTokens: Int? = null,
        maxCompletionTokens: Int? = null, stop: List<String>? = null, seed: Long? = null, tools: List<JsonNode>? = null,
        toolChoice: JsonNode? = null, responseFormat: JsonNode? = null, extraBody: Map<String, JsonNode> = emptyMap(),
        extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): InferenceStream<ChatCompletionChunk> = stream(
        body(model, messages, temperature, topP, maxTokens, maxCompletionTokens, stop, seed, tools, toolChoice, responseFormat, true).bytes(extraBody),
        extraHeaders, maxRetries,
    )

    @JvmOverloads
    public fun stream(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): InferenceStream<ChatCompletionChunk> =
        engine.events(InferenceEndpoint.CHAT_COMPLETIONS, json, extraHeaders, maxRetries, ::ChatCompletionChunk)

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = ChatCompletions(engine)
    }
}
