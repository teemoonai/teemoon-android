package ai.near.inference

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveSystemOneTest {
    @TestFactory fun theGatewayReceiptOfADecisionVerifies() = Live.each(LiveCases.systemOne, { it.wireName }) { algorithm ->
        for (model in LiveCases.selected("systemone")) {
            Live.client(algorithm).use { client ->
                val decision = client.systemOne(
                    model.id, JsonNode.obj("message" to JsonNode.of("I was charged twice for my subscription. Please help.")),
                    mapOf(
                        "billing" to SystemOneDecisionQuestion.Noul(JsonNode.of("Is this about billing?")),
                        "team" to SystemOneDecisionQuestion.Choice(
                            JsonNode.of("Which team should handle this?"),
                            mapOf("billing" to JsonNode.of("Payments and subscriptions"), "support" to JsonNode.of("Technical issues")),
                        ),
                        "urgency" to SystemOneDecisionQuestion.Score(
                            JsonNode.of("How urgent is this request?"),
                            listOf("Routine", "Needs prompt attention", "Critical").map { JsonNode.of(it) },
                        ),
                    ),
                )
                val receipt = Live.receipt(client, decision.decisionId)
                assertEquals(decision.decisionId to SignatureKind.GATEWAY, receipt.id to receipt.signatureKind)
                assertTrue(receipt.signature.signer.signingAlgorithm == algorithm && !receipt.attestation.spkiFingerprint.isNullOrEmpty())
                val team = assertIs<SystemOneDecisionAnswer.Choice>(decision.answers["team"])
                assertTrue(decision.model.isNotEmpty() && team.choice in listOf("billing", "support"))
                assertEquals("noul" to "score", decision.answers["billing"]?.type to decision.answers["urgency"]?.type)
            }
        }
    }
}
