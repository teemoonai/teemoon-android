package ai.near.inference.examples.gateway

import ai.near.inference.JsonNode
import ai.near.inference.SystemOneDecisionQuestion
import ai.near.inference.SystemOneImageAsset
import ai.near.inference.android.InferenceClient
import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.apiKey
import ai.near.inference.examples.utils.baseUrl
import ai.near.inference.examples.utils.signingAlgorithm
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.time.Duration.Companion.seconds

suspend fun Terminal.systemOne() = withTimeout(120.seconds) {
    val model = variable("NEARAI_MODEL") ?: error("Set NEARAI_MODEL to your System One model ID")

    // The client verifies Gateway attestation and pins subsequent HTTPS requests to its
    // attested TLS key. System One does not support E2EE or OHTTP. Both default to false.
    InferenceClient(
        context,
        apiKey = apiKey(),
        baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"),
        signingAlgorithm = signingAlgorithm(),
    ).use { client ->
        val imagePath = variable("NEARAI_IMAGE_PATH")
        val decision = if (imagePath == null) {
            client.systemOne(
                model = model,
                state = JsonNode.obj("message" to JsonNode.of("I was charged twice for my subscription. Please help.")),
                questions = mapOf(
                    "billing" to SystemOneDecisionQuestion.Noul(JsonNode.of("Is this about billing?")),
                    "team" to SystemOneDecisionQuestion.Choice(
                        instructions = JsonNode.of("Which team should handle this?"),
                        criteria = mapOf(
                            "billing" to JsonNode.of("Payments and subscriptions"),
                            "support" to JsonNode.of("Technical issues"),
                        ),
                    ),
                    "urgency" to SystemOneDecisionQuestion.Score(
                        instructions = JsonNode.of("How urgent is this request?"),
                        criteria = listOf("Routine", "Needs prompt attention", "Critical").map { JsonNode.of(it) },
                    ),
                ),
            )
        } else {
            client.systemOne(
                model = model,
                state = JsonNode.obj("photo" to JsonNode.of("<photo>")),
                assets = mapOf("<photo>" to SystemOneImageAsset(SystemOneImageAsset.Format.PNG, File(imagePath).readBytes())),
                questions = mapOf("region" to SystemOneDecisionQuestion.Box(JsonNode.of("the main object in `photo`"))),
            )
        }

        // The decision ID comes from X-Generation-Id. Verification hashes the exact bytes
        // sent and received. Wait before acting on answers.
        val receipt = client.verifyResponse(decision)
        println("Verified ${receipt.signatureKind} receipt ${decision.decisionId}.")
        for ((name, answer) in decision.json["answers"]?.objectValue.orEmpty().toSortedMap()) println("$name: $answer")
        println("usage: ${decision.inputTokens} input tokens, ${decision.outputTokens} output tokens")
    }
}
