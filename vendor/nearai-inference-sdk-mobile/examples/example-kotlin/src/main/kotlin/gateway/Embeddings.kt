package ai.near.inference.examples.gateway

import ai.near.inference.JsonNode
import ai.near.inference.SigningAlgorithm
import ai.near.inference.android.InferenceClient
import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.apiKey
import ai.near.inference.examples.utils.baseUrl
import ai.near.inference.examples.utils.model
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

suspend fun Terminal.embeddings() = withTimeout(120.seconds) {
    InferenceClient(
        context,
        apiKey = apiKey(),
        e2ee = true,
        baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"),
        signingAlgorithm = SigningAlgorithm.ML_DSA_65,
    ).use { client ->
        val list = client.embeddings.create(
            model = model(default = "Qwen/Qwen3-Embedding-0.6B"),
            input = JsonNode.arr(JsonNode.of("hello"), JsonNode.of("world")),
            encodingFormat = "float",
        )
        if (list.id != null) {
            val receipt = client.verifyResponse(list)
            println("Verified ${receipt.signatureKind} response.")
        }
        for (item in list.embeddings) println("Embedding ${item.index ?: 0}: ${item.vector?.size ?: 0} dimensions")
    }
}
