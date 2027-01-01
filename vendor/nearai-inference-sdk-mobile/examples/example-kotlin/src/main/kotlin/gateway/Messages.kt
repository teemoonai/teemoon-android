package ai.near.inference.examples.gateway

import ai.near.inference.MessageParam
import ai.near.inference.android.InferenceClient
import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.apiKey
import ai.near.inference.examples.utils.baseUrl
import ai.near.inference.examples.utils.model
import ai.near.inference.examples.utils.ohttp
import ai.near.inference.examples.utils.signingAlgorithm
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

suspend fun Terminal.messages() = withTimeout(120.seconds) {
    val model = model(default = "anthropic/claude-haiku-4-5")
    InferenceClient(
        context,
        apiKey = apiKey(),
        baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"),
        ohttp = ohttp(),
        signingAlgorithm = signingAlgorithm(),
    ).use { client ->
        val message = client.messages.create(
            model = model,
            maxTokens = 128,
            messages = listOf(MessageParam.user("Reply with the word ok.")),
        )
        val receipt = client.verifyResponse(message)
        println("Verified ${receipt.signatureKind} response.")
        println(message.text)

        val stream = client.messages.stream(
            model = model,
            maxTokens = 128,
            messages = listOf(MessageParam.user("Reply with the word ok.")),
        )
        // Stream text as it arrives; verify the receipt after full consumption.
        stream.collect { event -> print(event.text) }
        println()
        val streamReceipt = client.verifyResponse(stream)
        println("Verified ${streamReceipt.signatureKind} streaming response.")
    }
}
