package ai.teemoon.nearai

/** A complete Responses reply. */
public class ModelResponse private constructor(
    public val json: JsonNode,
    data: ByteArray,
) : ReceiptIdentifiable {
    public class Usage internal constructor(public val json: JsonNode) {
        public val inputTokens: Long? = json.long("input_tokens")
        public val outputTokens: Long? = json.long("output_tokens")
        public val totalTokens: Long? = json.long("total_tokens")
    }

    private val bytes = data.copyOf()

    public val data: ByteArray get() = bytes.copyOf()

    public val id: String = json.string("id") ?: ""
    public val `object`: String? = json.string("object")
    public val createdAt: Long? = json.long("created_at")

    public val status: String? = json.string("status")
    public val model: String? = json.string("model")

    public val output: List<JsonNode> = json.list("output")
    public val usage: Usage? = json.objectMember("usage")?.let(::Usage)

    override val receiptId: String? get() = id

    /** The joined text of every `output_text` part. */
    public val outputText: String
        get() = output.filter { it.string("type") == "message" }.flatMap { it.list("content") }.filter { it.string("type") == "output_text" }
            .mapNotNull { it.string("text") }.joinToString("")

    override fun toString(): String = "ModelResponse(id=$id, status=$status)"

    internal companion object {
        @JvmSynthetic
        internal fun of(json: JsonNode, data: ByteArray) = ModelResponse(json, data)
    }
}

/** One event of a streamed Responses reply. */
public class ResponseStreamEvent(public val json: JsonNode) {
    public val type: String = json.string("type") ?: ""
    public val sequenceNumber: Int? = json.int("sequence_number")

    public val delta: String? = json.string("delta")

    public val response: ModelResponse? = json.objectMember("response")?.let { ModelResponse.of(it, ByteArray(0)) }

    override fun toString(): String = "ResponseStreamEvent($type)"
}

public class Responses private constructor(private val engine: InferenceEngine) {
    private fun body(
        model: String, input: JsonNode, instructions: String?, maxOutputTokens: Int?, temperature: Double?, topP: Double?, tools: List<JsonNode>?,
        toolChoice: JsonNode?, store: Boolean?, previousResponseId: String?, stream: Boolean,
    ): RequestBody {
        val body = RequestBody()
        body.set("model", model)
        body.set("input", input)
        body.set("instructions", instructions)
        body.set("max_output_tokens", maxOutputTokens)
        body.set("temperature", temperature)
        body.set("top_p", topP)
        body.setList("tools", tools)
        body.set("tool_choice", toolChoice)
        body.set("store", store)
        body.set("previous_response_id", previousResponseId)
        if (stream) body.set("stream", true)
        return body
    }

    @JvmOverloads
    public suspend fun create(
        model: String, input: JsonNode, instructions: String? = null, maxOutputTokens: Int? = null, temperature: Double? = null,
        topP: Double? = null, tools: List<JsonNode>? = null, toolChoice: JsonNode? = null, store: Boolean? = null,
        previousResponseId: String? = null, extraBody: Map<String, JsonNode> = emptyMap(), extraHeaders: HttpHeaders = HttpHeaders(),
        maxRetries: Int? = null,
    ): ModelResponse = create(
        body(model, input, instructions, maxOutputTokens, temperature, topP, tools, toolChoice, store, previousResponseId, false).bytes(extraBody),
        extraHeaders, maxRetries,
    )

    @JvmOverloads
    public suspend fun create(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): ModelResponse {
        val (node, data) = engine.create(InferenceEndpoint.RESPONSES, json, extraHeaders, maxRetries)
        return ModelResponse.of(node, data)
    }

    @JvmOverloads
    public fun stream(
        model: String, input: JsonNode, instructions: String? = null, maxOutputTokens: Int? = null, temperature: Double? = null,
        topP: Double? = null, tools: List<JsonNode>? = null, toolChoice: JsonNode? = null, store: Boolean? = null,
        previousResponseId: String? = null, extraBody: Map<String, JsonNode> = emptyMap(), extraHeaders: HttpHeaders = HttpHeaders(),
        maxRetries: Int? = null,
    ): InferenceStream<ResponseStreamEvent> = stream(
        body(model, input, instructions, maxOutputTokens, temperature, topP, tools, toolChoice, store, previousResponseId, true).bytes(extraBody),
        extraHeaders, maxRetries,
    )

    @JvmOverloads
    public fun stream(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): InferenceStream<ResponseStreamEvent> =
        engine.events(InferenceEndpoint.RESPONSES, json, extraHeaders, maxRetries, ::ResponseStreamEvent)

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = Responses(engine)
    }
}
