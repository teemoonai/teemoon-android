// Ported from nearai/inference-sdk go/services.go and go/client.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import java.util.Collections

public class CreateEmbeddingResponse private constructor(
    /** The whole reply, with members the typed ones leave out. */
    public val json: JsonNode,
    data: ByteArray,
    /** The ID the receipt is looked up under. A reply without one has no receipt. */
    public val id: String?,
) : ReceiptIdentifiable {
    public class Embedding internal constructor(public val json: JsonNode) {
        public val index: Int? = json.int("index")

        /** The numbers, when the reply carries them as numbers. */
        public val vector: List<Double>? = json["embedding"]?.arrayValue?.let { list -> Collections.unmodifiableList(list.mapNotNull { it.doubleValue }) }

        /** The encoded form, when `encodingFormat` asked for one such as base64. */
        public val encoded: String? = json.string("embedding")
    }

    private val bytes = data.copyOf()

    public val data: ByteArray get() = bytes.copyOf()

    public val model: String? = json.string("model")
    public val embeddings: List<Embedding> = Collections.unmodifiableList(json.list("data").map(::Embedding))
    public val usage: ChatCompletion.Usage? = json.objectMember("usage")?.let { ChatCompletion.Usage(it) }

    override val receiptId: String? get() = id

    override fun toString(): String = "CreateEmbeddingResponse(id=$id, ${embeddings.size} embeddings)"

    internal companion object {
        @JvmSynthetic
        internal fun of(json: JsonNode, data: ByteArray, id: String?) = CreateEmbeddingResponse(json, data, id)
    }
}

public class Embeddings private constructor(private val engine: InferenceEngine) {
    @JvmOverloads
    public suspend fun create(
        model: String, input: JsonNode, dimensions: Int? = null, encodingFormat: String? = null, extraBody: Map<String, JsonNode> = emptyMap(),
        extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): CreateEmbeddingResponse {
        val body = RequestBody()
        body.set("model", model)
        body.set("input", input)
        body.set("dimensions", dimensions)
        body.set("encoding_format", encodingFormat)
        return create(body.bytes(extraBody), extraHeaders, maxRetries)
    }

    @JvmOverloads
    public suspend fun create(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): CreateEmbeddingResponse {
        val reply = engine.create(InferenceEndpoint.EMBEDDINGS, json, extraHeaders, maxRetries)
        return CreateEmbeddingResponse.of(reply.json, reply.data, reply.id)
    }

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = Embeddings(engine)
    }
}
