package ai.near.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveImagesTest {
    @Test fun theReceiptOfAnImageVerifies() = runBlocking {
        withTimeout(3.minutes) {
            for (model in LiveCases.selected("images")) {
                Live.client(SigningAlgorithm.ED25519, e2ee = true, maxRetries = 0).use { client ->
                    val list = client.images.generate(model.id, "A small sailboat on a calm lake")
                    assertEquals(1, list.images.size)
                    val id = assertNotNull(list.id)
                    val receipt = Live.receipt(client, id)
                    assertEquals(id to SignatureKind.PROVIDER_TEE, receipt.id to receipt.signatureKind)
                    assertEquals(SigningAlgorithm.ED25519, receipt.signature.signer.signingAlgorithm)
                }
            }
        }
    }
}
