package ai.near.inference.examples.gateway

import ai.near.inference.android.InferenceClient
import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.apiKey
import ai.near.inference.examples.utils.baseUrl
import ai.near.inference.examples.utils.model
import ai.near.inference.examples.utils.ohttp
import ai.near.inference.examples.utils.signingAlgorithm
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

suspend fun Terminal.imageGeneration() = withTimeout(120.seconds) {
    InferenceClient(
        context,
        apiKey = apiKey(),
        e2ee = true,
        baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"),
        ohttp = ohttp(),
        signingAlgorithm = signingAlgorithm(),
    ).use { client ->
        val list = client.images.generate(
            model = model(default = "black-forest-labs/FLUX.2-klein-4B"),
            prompt = "A small sailboat on a calm lake",
        )
        if (list.id != null) {
            val receipt = client.verifyResponse(list)
            println("Verified ${receipt.signatureKind} response.")
        }
        println("Generated images: ${list.images.size}")
    }
}
