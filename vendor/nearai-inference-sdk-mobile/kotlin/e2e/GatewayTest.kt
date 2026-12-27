package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.verifier.TestEngines
import ai.teemoon.nearai.verifier.VerifierLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue

// Runs with NEARAI_LIVE and NEARAI_API_KEY set, and spends that key's quota.
class LiveEphemeralKeyTest {
    private fun variable(name: String): String? = System.getenv(name)?.ifEmpty { null }
    @Test fun ed25519() = anEphemeralKeyAnswersForACompleteAndAStreamedChat(SigningAlgorithm.ED25519, overOhttp = false, verifyFirst = true)
    @Test fun ecdsa() = anEphemeralKeyAnswersForACompleteAndAStreamedChat(SigningAlgorithm.ECDSA, overOhttp = false, verifyFirst = false)
    @Test fun ed25519OverOhttp() = anEphemeralKeyAnswersForACompleteAndAStreamedChat(SigningAlgorithm.ED25519, overOhttp = true, verifyFirst = true)

    private fun anEphemeralKeyAnswersForACompleteAndAStreamedChat(algorithm: SigningAlgorithm, overOhttp: Boolean, verifyFirst: Boolean) = runBlocking<Unit> {
        val key = variable("NEARAI_API_KEY")
        assumeTrue(variable("NEARAI_LIVE") != null && key != null, "NEARAI_LIVE and NEARAI_API_KEY are not set")
        val model = variable("NEARAI_EPHEMERAL_MODEL") ?: "Qwen/Qwen3.8-27B"
        val client = InferenceClient(
            apiKey = key, e2ee = true, baseUrl = variable("NEARAI_BASE_URL") ?: "https://cloud-api.near.ai/v1", maxRetries = 2, e2eeVersion = E2eeVersion.V4,
            modelKeyMode = E2eeKeyMode.EPHEMERAL, ohttp = overOhttp, signingAlgorithm = algorithm,
            environment = SdkEnvironment(verifierLimits = VerifierLimits(deadline = 120.seconds), verifierEngine = TestEngines.node()),
        )
        if (verifyFirst) client.verify(model)
        val prompt = listOf(ChatMessage.user("Reply with the word ok."))
        for (streamed in listOf(false, true)) {
            val receipt = if (streamed) {
                val stream = client.chat.completions.stream(model, prompt, maxCompletionTokens = 1024)
                stream.collect { }
                retried { client.verifyResponse(stream) }
            } else {
                val completion = client.chat.completions.create(model, prompt, maxCompletionTokens = 1024)
                retried { client.verifyResponse(completion) }
            }
            val verified = client.verify(model)
            assertTrue(!verified.gateway.spkiFingerprint.isNullOrEmpty())
            assertTrue(verified.models.isNotEmpty())
            for (report in verified.models) {
                assertTrue(report.gpuEvidence == GpuEvidence.VERIFIED && report.report.keyMode == "ephemeral" && report.report.modelName == model)
                assertTrue(!report.signingPublicKey.isNullOrEmpty() && report.signer.signingAlgorithm == algorithm)
            }
            assertEquals(verified.verifiedAt, client.verify(model).verifiedAt)
            assertTrue(receipt.signatureKind == SignatureKind.PROVIDER_TEE && receipt.signature.signer.signingAlgorithm == algorithm)
            val group = verified.models.filter { Hex.same(it.signer.signingAddress, receipt.signature.signer.signingAddress) }
            assertTrue(group.isNotEmpty())
            assertEquals(group.map { it.signer.signingAddress }, receipt.attestations.map { it.signer.signingAddress })
        }
        client.closeAndJoin()
    }

    private suspend fun <T> retried(body: suspend () -> T): T {
        repeat(4) {
            try {
                return body()
            } catch (e: NearAIException) {
                if (!e.isRetryable) throw e
                delay(2.seconds)
            }
        }
        return body()
    }
}
