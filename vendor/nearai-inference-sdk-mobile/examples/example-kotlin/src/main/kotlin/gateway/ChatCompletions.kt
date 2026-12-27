// Integrated Gateway JSON/SSE, E2EE, and receipt verification.
package ai.teemoon.nearai.examples.gateway

import ai.teemoon.nearai.ChatMessage
import ai.teemoon.nearai.android.InferenceClient
import ai.teemoon.nearai.examples.utils.Terminal
import ai.teemoon.nearai.examples.utils.apiKey
import ai.teemoon.nearai.examples.utils.baseUrl
import ai.teemoon.nearai.examples.utils.model
import ai.teemoon.nearai.examples.utils.ohttp
import ai.teemoon.nearai.examples.utils.signingAlgorithm

suspend fun Terminal.chatCompletions() {
    val model = model(default = "z-ai/glm-5.3-flash")

    // Enable E2EE explicitly. Gateway TLS verification is enabled by default.
    // Attestations are reused for 60 minutes. Response records have a separate
    // 60-minute TTL, starting when the response finishes.
    InferenceClient(
        context,
        apiKey = apiKey(),
        e2ee = true,
        baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"),
        ohttp = ohttp(),
        signingAlgorithm = signingAlgorithm(),
    ).use { client ->
        // Optional: verify ahead of the first message, for example on model selection.
        val attestations = client.verify(model)
        println("Gateway and model attestations verified at ${attestations.verifiedAt}")

        val completion = client.chat.completions.create(
            model = model,
            messages = listOf(ChatMessage.user("Reply with the word ok.")),
            maxCompletionTokens = 1024,
        )
        val receipt = client.verifyResponse(completion)
        println("Verified ${receipt.signatureKind} response.")
        println(completion.choices.firstOrNull()?.message?.content.orEmpty())

        val stream = client.chat.completions.stream(
            model = model,
            messages = listOf(ChatMessage.user("Reply with the word ok.")),
            maxCompletionTokens = 1024,
        )
        stream.collect { chunk -> print(chunk.text) }
        println()
        // Consume the full stream before verifying its exact bytes.
        val streamReceipt = client.verifyResponse(stream)
        println("Verified ${streamReceipt.signatureKind} streaming response.")
    }
}
