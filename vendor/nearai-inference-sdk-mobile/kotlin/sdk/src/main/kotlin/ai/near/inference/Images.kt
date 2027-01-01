// Ported from nearai/inference-sdk go/services.go and go/client.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import java.util.Collections

public class ImagesResponse private constructor(
    /** The whole reply, with members the typed ones leave out. */
    public val json: JsonNode,
    data: ByteArray,
    /** The ID the receipt is looked up under. A reply without one has no receipt. */
    public val id: String?,
) : ReceiptIdentifiable {
    public class Image internal constructor(public val json: JsonNode) {
        public val url: String? = json.string("url")
        public val base64: String? = json.string("b64_json")
        public val revisedPrompt: String? = json.string("revised_prompt")
    }

    private val bytes = data.copyOf()

    public val data: ByteArray get() = bytes.copyOf()

    public val created: Long? = json.long("created")
    public val images: List<Image> = Collections.unmodifiableList(json.list("data").map(::Image))

    override val receiptId: String? get() = id

    override fun toString(): String = "ImagesResponse(id=$id, ${images.size} images)"

    internal companion object {
        @JvmSynthetic
        internal fun of(json: JsonNode, data: ByteArray, id: String?) = ImagesResponse(json, data, id)
    }
}

public class Images private constructor(private val engine: InferenceEngine) {
    @JvmOverloads
    public suspend fun generate(
        model: String, prompt: String, n: Int? = null, size: String? = null, quality: String? = null, responseFormat: String? = null,
        extraBody: Map<String, JsonNode> = emptyMap(), extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): ImagesResponse {
        val body = RequestBody()
        body.set("model", model)
        body.set("prompt", prompt)
        body.set("n", n)
        body.set("size", size)
        body.set("quality", quality)
        body.set("response_format", responseFormat)
        return generate(body.bytes(extraBody), extraHeaders, maxRetries)
    }

    @JvmOverloads
    public suspend fun generate(json: ByteArray, extraHeaders: HttpHeaders = HttpHeaders(), maxRetries: Int? = null): ImagesResponse {
        val reply = engine.create(InferenceEndpoint.IMAGES, json, extraHeaders, maxRetries)
        return ImagesResponse.of(reply.json, reply.data, reply.id)
    }

    internal companion object {
        @JvmSynthetic
        internal fun of(engine: InferenceEngine) = Images(engine)
    }
}
