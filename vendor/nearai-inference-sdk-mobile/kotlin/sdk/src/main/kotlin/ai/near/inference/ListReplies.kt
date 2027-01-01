// Ported from nearai/inference-sdk go/client.go, responseReceiptID and its checks (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.json.JsonValue
import ai.near.inference.json.Utf8

internal fun Utf8.isBlank(text: String): Boolean = text.codePoints().allMatch(::isGoSpace)

/** The endpoints whose reply is a list: never streamed, sealed by E2EE v4 only, and allowed to come without an ID. */
internal object ListReply {
    fun invalid(endpoint: InferenceEndpoint): NearAIException = NearAIException(
        ErrorCode.API_INVALID_RESPONSE,
        mapOf(
            "path" to endpoint.path,
            "expected" to if (endpoint == InferenceEndpoint.IMAGES) {
                "a non-empty image list with a URL or b64_json in every item and an optional non-empty ID"
            } else {
                "a non-empty list of numeric vectors or encoded embeddings and an optional non-empty ID"
            },
            "actual" to "missing or invalid",
        ),
    )

    private fun isText(value: JsonValue?): Boolean = value?.stringOrNull?.let { !Utf8.isBlank(it) } == true

    private fun isItem(value: JsonValue, endpoint: InferenceEndpoint): Boolean {
        val item = value.objectOrNull ?: return false
        if (endpoint == InferenceEndpoint.IMAGES) return isText(item["url"]) || isText(item["b64_json"])
        val vector = item["embedding"]?.arrayOrNull ?: return isText(item["embedding"])
        return vector.items.isNotEmpty() && vector.items.all { it is JsonValue.Number }
    }

    fun check(reply: JsonValue.Obj, endpoint: InferenceEndpoint): String? {
        val items = reply["data"]?.arrayOrNull?.items
        if (items.isNullOrEmpty() || !items.all { isItem(it, endpoint) }) throw invalid(endpoint)
        val id = reply["id"] ?: return null
        if (!isText(id)) throw invalid(endpoint)
        return id.stringOrNull
    }
}
