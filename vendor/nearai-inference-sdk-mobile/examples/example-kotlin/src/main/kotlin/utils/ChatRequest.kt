package ai.teemoon.nearai.examples.utils

import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.JsonNode
import ai.teemoon.nearai.PreparedE2eeChatRequest
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.TransportRequest
import kotlin.time.Duration.Companion.seconds

/** The Chat request the bare examples send with their own transport. */
fun chatRequest(baseUrl: String, apiKey: String, model: String, stream: Boolean): TransportRequest {
    val message = JsonNode.obj("role" to JsonNode.of("user"), "content" to JsonNode.of("Reply with the word ok."))
    val body = JsonNode.obj(
        "model" to JsonNode.of(model),
        "messages" to JsonNode.arr(message),
        "max_completion_tokens" to JsonNode.of(1024),
        "stream" to JsonNode.of(stream),
    )
    return TransportRequest(
        method = "POST",
        url = "${baseUrl.trimEnd('/')}/chat/completions",
        headers = HttpHeaders.of(
            "Authorization" to "Bearer $apiKey",
            "Content-Type" to "application/json",
            "Accept-Encoding" to "identity",
            PreparedE2eeChatRequest.NO_ALIASING_HEADER to "true",
        ),
        body = body.toBytes(),
        timeout = 120.seconds,
        purpose = RequestPurpose.INFERENCE,
    )
}
