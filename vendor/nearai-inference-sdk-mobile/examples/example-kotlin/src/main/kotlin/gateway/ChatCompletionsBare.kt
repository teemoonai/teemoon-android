// Standalone Gateway E2EE: authenticate evidence, retain ciphertext, verify receipts.
package ai.near.inference.examples.gateway

import ai.near.inference.AttestationClient
import ai.near.inference.AttestationVerifier
import ai.near.inference.PinnedTransport
import ai.near.inference.PreparedE2eeChatRequest
import ai.near.inference.SdkEnvironment
import ai.near.inference.SignatureKind
import ai.near.inference.UrlConnectionTransport
import ai.near.inference.android.SdkEnvironment
import ai.near.inference.examples.utils.ChatOutput
import ai.near.inference.examples.utils.Terminal
import ai.near.inference.examples.utils.apiKey
import ai.near.inference.examples.utils.baseUrl
import ai.near.inference.examples.utils.chatRequest
import ai.near.inference.examples.utils.displayChatStream
import ai.near.inference.examples.utils.model
import ai.near.inference.examples.utils.signingAlgorithm
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import java.io.ByteArrayOutputStream

suspend fun Terminal.chatCompletionsBare() {
    val apiKey = apiKey()
    val baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/")
    val model = model(default = "deepseek-ai/DeepSeek-V4.1-Flash-1017")
    val signingAlgorithm = signingAlgorithm()
    val verifier = AttestationVerifier(SdkEnvironment(context))

    // Verify the Gateway and every returned model report before sending a prompt.
    // A failed check throws and stops this flow before either Chat request.
    val bootstrapClient = AttestationClient(apiKey, baseUrl)
    val fetchedGateway = bootstrapClient.fetchGatewayAttestation(signingAlgorithm)
    val gateway = verifier.verifyGatewayAttestation(fetchedGateway.attestation, fetchedGateway.clientBinding)
    println("Gateway attestation verified.")

    // From here on, every connection must present the TLS key the Gateway attested.
    val pin = checkNotNull(gateway.spkiFingerprint) { "Gateway did not supply attested TLS binding" }
    val http = PinnedTransport(UrlConnectionTransport(), pin)
    val client = AttestationClient(apiKey, baseUrl, environment = SdkEnvironment(transport = http))

    val fetchedModels = client.fetchModelAttestations(model, signingAlgorithm = signingAlgorithm)
    check(fetchedModels.attestations.isNotEmpty()) { "Gateway returned no model attestations" }
    val models = fetchedModels.attestations.map { verifier.verifyModelAttestation(it, fetchedModels.clientBinding) }
    println("Verified ${models.size} model attestations.")

    // The checks above prove genuine hardware and what it measured, not that NEAR AI published that
    // release: restrict what you accept with a deployment policy before choosing a key.

    // Choose an encryption recipient before Chat; there is no response signature to select by yet.
    val selectedModel = models.firstOrNull {
        it.signer.signingAlgorithm == signingAlgorithm && it.signingPublicKey != null
    } ?: error("No verified model public key is available for E2EE")

    for (stream in listOf(false, true)) {
        // Each preparation creates a fresh response key pair, held by `prepared`.
        val prepared = PreparedE2eeChatRequest.prepare(
            chatRequest(baseUrl, apiKey, model, stream),
            selectedModel.e2eeModelKey(),
        )
        // Capture ciphertext before decryption. Consume the actual network stream
        // through EOF; signatures cover these wire bytes, not the plaintext.
        val received = ByteArrayOutputStream()
        val output = http.stream(prepared.request).use { response ->
            check(response.status == 200) { "Chat request failed (${response.status})" }
            val encrypted = response.body.onEach { received.write(it) }
            if (stream) {
                displayChatStream(prepared.decryptSse(encrypted)) { print(it) }
            } else {
                encrypted.collect()
                ChatOutput.fromJson(prepared.decryptJson(received.toByteArray()))
            }
        }
        val requestBody = prepared.request.body!!
        val responseBody = received.toByteArray()

        // The ID is only used for lookup; verification binds the saved bytes to an attested signer.
        val signature = client.fetchCompletionSignature(output.id, signingAlgorithm)
        if (signature.kind == SignatureKind.PROVIDER_TEE) {
            // Match the signature to the model selected for encryption, not another report.
            selectedModel.verifyModelResponse(requestBody, responseBody, signature)
            val matching = signature.modelAttestations(models)
            println("Verified model response signature (${matching.size} matching reports).")
        } else {
            // A Gateway signature authenticates the final bytes returned by the Gateway.
            // It does not prove model execution, even though model attestation passed above.
            gateway.verifyGatewayResponse(requestBody, responseBody, signature)
            println("Verified Gateway response signature.")
        }
        output.text?.let { println(it) }
    }
}
