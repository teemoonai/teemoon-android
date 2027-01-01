package ai.near.inference

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveChatTest {
    @TestFactory fun theReceiptOfAChatVerifies() = Live.each(LiveCases.chat.filter { !it.isPostQuantum }, { it.id }) { mode ->
        mode.models().forEachIndexed { index, model -> check(mode, model, isFirst = index == 0) }
    }
}

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LivePostQuantumTest {
    @TestFactory fun theReceiptOfAChatVerifies() = Live.each(LiveCases.chat.filter { it.isPostQuantum }, { it.id }) { mode ->
        mode.models().forEachIndexed { index, model -> check(mode, model, isFirst = index == 0) }
    }
}

@EnabledIfEnvironmentVariable(named = "NEARAI_LIVE", matches = ".+")
class LiveAmdChatTest {
    @TestFactory fun theReceiptOfAChatVerifies() = Live.each(LiveCases.chat.filter { it.amd }, { it.id }) { mode ->
        for (model in mode.models(amd = true)) check(mode, model, isFirst = false)
    }
}

private suspend fun check(mode: LiveCases.Case, model: LiveCases.Model, isFirst: Boolean) =
    Live.client(mode.algorithm, mode.e2ee, mode.version, mode.modelKeyMode, mode.ohttp, model.amd).use { client ->
        if (mode.verifyFirst) client.verify(model.id)
        for (streamed in listOf(false, true)) {
            if (streamed && model.provider == "chutes") continue
            val id = chat(client, model.id, streamed)
            val receipt = Live.receipt(client, id)
            assertEquals(id to mode.algorithm, receipt.id to receipt.signature.signer.signingAlgorithm)

            val verified = client.verify(model.id)
            assertTrue(!verified.gateway.spkiFingerprint.isNullOrEmpty())
            if (mode.isPostQuantum) {
                assertEquals(mode.algorithm, verified.gateway.signer.signingAlgorithm)
                assertNotNull(verified.gateway.signingPublicKey)
            }
            if (!mode.expectsModel(model)) {
                assertTrue(verified.models.isEmpty() && receipt.attestations.isEmpty())
                assertEquals(SignatureKind.GATEWAY to verified.gateway.signer, receipt.signatureKind to receipt.signature.signer)
                continue
            }
            assertTrue(verified.models.isNotEmpty() && (!mode.isPostQuantum || verified.models.size == 1))
            for (report in verified.models) {
                assertEquals(GpuEvidence.VERIFIED, report.gpuEvidence)
                if (model.amd) assertEquals(96, report.deployment.runtimeMeasurements.snpLaunchMeasurement?.length)
                if (mode.usesEphemeralKey) {
                    assertEquals("ephemeral" to model.id, report.report.keyMode to report.report.modelName)
                    assertTrue(!report.signingPublicKey.isNullOrEmpty() && report.signer.signingAlgorithm == mode.algorithm)
                }
                if (mode.isPostQuantum) assertTrue(report.report.encryptionPublicKey.isNotEmpty() && !report.modelKeyId.isNullOrEmpty())
            }
            // Encryption of v3 can be answered by a Gateway receipt, except in the plainest mode.
            val isPlainest = isFirst && mode.e2ee && mode.algorithm == SigningAlgorithm.ED25519 && !mode.ohttp
            if (mode.version != E2eeVersion.V3 || isPlainest) assertEquals(SignatureKind.PROVIDER_TEE, receipt.signatureKind)
            if (receipt.signatureKind == SignatureKind.PROVIDER_TEE) {
                val group = verified.models.filter { it.signer == receipt.signature.signer }
                assertTrue(group.isNotEmpty())
                assertEquals(group.map { it.instanceId }, receipt.attestations.map { it.instanceId })
            } else {
                assertTrue(receipt.attestations.isEmpty() && receipt.signature.signer == verified.gateway.signer)
            }
        }
    }

private suspend fun chat(client: InferenceClient, model: String, streamed: Boolean): String {
    val messages = listOf(ChatMessage.user("Reply with the single word OK."))
    if (!streamed) {
        val completion = client.chat.completions.create(model, messages, maxCompletionTokens = 1024)
        val choice = completion.choices.first()
        assertTrue(!choice.message.content.isNullOrBlank() && choice.finishReason == "stop")
        return completion.id
    }
    val stream = client.chat.completions.stream(model, messages, maxCompletionTokens = 1024)
    val text = StringBuilder()
    var finish: String? = null
    stream.collect { chunk ->
        text.append(chunk.text)
        finish = chunk.choices.firstOrNull()?.finishReason ?: finish
    }
    assertTrue(text.isNotBlank() && finish == "stop")
    return assertNotNull(stream.receiptId)
}
