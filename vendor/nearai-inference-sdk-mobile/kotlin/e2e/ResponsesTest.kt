package ai.near.inference

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveResponsesTest {
    @TestFactory fun theGatewayReceiptOfAResponseVerifies() = Live.each(LiveCases.receipts, { it.id }) { mode ->
        for (model in LiveCases.selected("responses").filter { !it.amd }) check(mode, model)
    }
}

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveAmdResponsesTest {
    @TestFactory fun theGatewayReceiptOfAResponseVerifies() = Live.each(LiveCases.receipts.filter { it.amd }, { it.id }) { mode ->
        for (model in LiveCases.selected("responses").filter { it.amd }) check(mode, model)
    }
}

private suspend fun check(mode: LiveCases.Case, model: LiveCases.Model) = Live.client(mode.algorithm, ohttp = mode.ohttp, amd = model.amd).use { client ->
    val input = JsonNode.of("Reply with the word OK.")
    for (streamed in listOf(false, true)) {
        val response = if (streamed) {
            var created: String? = null
            var completed: ModelResponse? = null
            client.responses.stream(model.id, input, maxOutputTokens = 1024, store = false).collect { event ->
                if (event.type == "response.created") created = event.response?.id
                if (event.type == "response.completed") completed = event.response
            }
            assertNotNull(completed, "SSE must reach response.completed").also { assertEquals(it.id, created) }
        } else {
            client.responses.create(model.id, input, maxOutputTokens = 1024, store = false)
        }
        assertTrue(response.status == "completed" && response.output.isNotEmpty())
        val receipt = Live.receipt(client, response.id)
        assertEquals(response.id to SignatureKind.GATEWAY, receipt.id to receipt.signatureKind)
        assertEquals(mode.algorithm, receipt.signature.signer.signingAlgorithm)
    }
}
