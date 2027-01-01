package ai.near.inference.examples.gateway

import ai.near.inference.JsonNode
import ai.near.inference.android.InferenceClient
import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.apiKey
import ai.near.inference.examples.utils.baseUrl
import ai.near.inference.examples.utils.model
import ai.near.inference.examples.utils.ohttp
import ai.near.inference.examples.utils.signingAlgorithm
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

suspend fun Terminal.responses() = withTimeout(120.seconds) {
    val model = model(default = "z-ai/glm-5.3-flash")
    InferenceClient(
        context,
        apiKey = apiKey(),
        baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"),
        ohttp = ohttp(),
        signingAlgorithm = signingAlgorithm(),
    ).use { client ->
        val response = client.responses.create(
            model = model,
            input = JsonNode.of("Reply with the word ok."),
            maxOutputTokens = 1024,
            store = false,
        )
        val receipt = client.verifyResponse(response)
        println("Verified ${receipt.signatureKind} response.")
        println(response.outputText)

        val stream = client.responses.stream(
            model = model,
            input = JsonNode.of("Reply with the word ok."),
            maxOutputTokens = 1024,
            store = false,
        )
        // Stream text as it arrives; verify the receipt after full consumption.
        stream.collect { event ->
            if (event.type == "response.output_text.delta") print(event.delta.orEmpty())
        }
        println()
        val streamReceipt = client.verifyResponse(stream)
        println("Verified ${streamReceipt.signatureKind} streaming response.")
    }
}
