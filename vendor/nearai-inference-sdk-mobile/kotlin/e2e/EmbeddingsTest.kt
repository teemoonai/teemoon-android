package ai.near.inference

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveEmbeddingsTest {
    @TestFactory fun theReceiptOfABatchVerifies() = Live.each(LiveCases.embeddings, { it.id }) { mode ->
        for (model in LiveCases.selected("embeddings")) {
            Live.client(mode.algorithm, mode.e2ee, maxRetries = 0).use { client ->
                val list = client.embeddings.create(model.id, JsonNode.arr(JsonNode.of("hello"), JsonNode.of("world")))
                assertEquals(listOf(0, 1), list.embeddings.mapNotNull { it.index }.sorted())
                assertTrue(list.embeddings.all { !it.vector.isNullOrEmpty() })
                val id = assertNotNull(list.id)
                val receipt = Live.receipt(client, id)
                assertEquals(id to mode.signatureKind, receipt.id to receipt.signatureKind.value)
                assertEquals(mode.algorithm, receipt.signature.signer.signingAlgorithm)
            }
        }
    }
}
