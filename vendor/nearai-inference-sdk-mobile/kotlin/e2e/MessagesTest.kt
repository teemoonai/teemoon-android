package ai.near.inference

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveMessagesTest {
    @TestFactory fun theGatewayReceiptOfAnExternalModelsMessageVerifies() = Live.each(LiveCases.receipts, { it.id }) { mode ->
        for (model in LiveCases.selected("messages").filter { !it.isNear }) check(mode, model)
    }

    @TestFactory fun theGatewayReceiptOfANearModelsMessageVerifies() = Live.each(LiveCases.pqMessages, { it.id }) { mode ->
        for (model in LiveCases.selected("messages").filter { it.isNear }) check(mode, model)
    }

    private suspend fun check(mode: LiveCases.Case, model: LiveCases.Model) = Live.client(mode.algorithm, ohttp = mode.ohttp).use { client ->
        val prompt = listOf(MessageParam.user("Reply with the word OK."))
        for (streamed in listOf(false, true)) {
            var id: String? = null
            val text = StringBuilder()
            if (streamed) {
                var stopReason: String? = null
                var stopped = false
                client.messages.stream(model.id, maxTokens = 256, messages = prompt).collect { event ->
                    when (event.type) {
                        "message_start" -> id = event.message?.id
                        "message_delta" -> stopReason = event.delta?.get("stop_reason")?.stringValue
                        "message_stop" -> stopped = true
                    }
                    text.append(event.text)
                }
                assertTrue(stopped && stopReason == "end_turn")
            } else {
                val message = client.messages.create(model.id, maxTokens = 256, messages = prompt)
                assertEquals("message" to "end_turn", message.type to message.stopReason)
                id = message.id
                text.append(message.text)
            }
            assertTrue(text.isNotBlank())
            val sent = assertNotNull(id)
            val receipt = Live.receipt(client, sent)
            assertEquals(sent to SignatureKind.GATEWAY, receipt.id to receipt.signatureKind)
            assertEquals(mode.algorithm, receipt.signature.signer.signingAlgorithm)
        }
    }
}
