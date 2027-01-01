// Ported from nearai/inference-sdk go/verification.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference.receipts

import ai.near.inference.CompletionSignature
import ai.near.inference.E2eeV4
import ai.near.inference.ErrorCode
import ai.near.inference.ModelResponseContext
import ai.near.inference.NearAIException
import ai.near.inference.PostQuantumBinding
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.VerifiedAttestation
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Ed25519
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.Keccak256
import ai.near.inference.crypto.Secp256k1
import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import ai.near.inference.isBlank
import ai.near.inference.json.Utf8
import ai.near.inference.mlDsa

internal object ResponseSignature {
    private fun hashText(b: ByteArray) = Hex.encode(Bytes.sha256(b))

    fun verifyModelResponse(
        request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation, context: ModelResponseContext? = null,
    ) {
        // A syntax error is invalid_json. Anything else without a model is missing_model.
        val body = GoJson.parse(request, coerceInvalidUtf8 = true)
            ?: throw payloadMismatch("invalid_json")
        val model = (body as? JsonValue.Obj)?.get("model")?.stringOrNull
        if (body !is JsonValue.Obj || model.isNullOrEmpty()) throw payloadMismatch("missing_model")
        if (attestation.signer.signingAlgorithm.isPostQuantum) {
            verifyPostQuantumModel(model, body, request, response, signature, attestation, context)
            return
        }
        verify(signature, "provider_tee", "$model:${hashText(request)}:${hashText(response)}", attestation.signer)
    }

    private fun verifyPostQuantumModel(
        model: String, envelope: JsonValue.Obj, request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation,
        context: ModelResponseContext?,
    ) {
        val requestId = context?.requestNonce
        if (context == null || requestId?.size != 16) throw NearAIException.detail(ErrorCode.INPUT_INVALID, "field", "requestNonce")
        if (context.endpointPath !in E2eeV4.SUPPORTED_ENDPOINTS) throw NearAIException.detail(ErrorCode.INPUT_INVALID, "field", "endpointPath")
        val pin = attestation.modelKeyId?.let(Hex::decode)
        val signing = attestation.signingPublicKey?.let(Hex::decode)
        if (model != attestation.modelName || pin?.size != PostQuantumBinding.PIN_SIZE || signing == null || envelope["encrypted_request"]?.stringOrNull.isNullOrEmpty()) {
            throw NearAIException(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH)
        }
        val stream = envelope["stream"]
        if (stream != null && stream !is JsonValue.Bool) throw NearAIException(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH)
        val text = PostQuantumBinding.modelReceiptText(
            attestation.signer.signingAlgorithm, signing, pin, requestId, context.endpointPath, model, stream == JsonValue.Bool(true), request,
            Bytes.sha512(response),
        )
        checkPostQuantum(signature, "provider_tee", attestation.signer, signing, text)
    }

    /** The signer is compared first here: the expected text holds its address. */
    private fun checkPostQuantum(sig: CompletionSignature, kind: String, signer: SigningIdentity, publicKey: ByteArray, text: String) {
        if (sig.kind.value != kind) throw NearAIException(ErrorCode.SIGNATURE_KIND_MISMATCH)
        if (sig.signer != signer || PostQuantumBinding.address(publicKey) != signer.signingAddress) throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
        if (sig.signedText != text) throw NearAIException(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH)
        val raw = Hex.decode(sig.signature)
        if (raw == null || signer.signingAlgorithm.mlDsa?.verify(publicKey, text.toByteArray(Charsets.UTF_8), raw) != true) {
            throw NearAIException(ErrorCode.SIGNATURE_INVALID)
        }
    }

    fun verifyGatewayResponse(
        request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation, responseId: String? = null,
    ) {
        val signer = attestation.signer
        if (signer.signingAlgorithm.isPostQuantum) {
            if (responseId == null || Utf8.isBlank(responseId)) throw NearAIException.detail(ErrorCode.INPUT_INVALID, "field", "responseId")
            val publicKey = attestation.signingPublicKey?.let(Hex::decode) ?: throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
            val text = PostQuantumBinding.gatewayReceiptText(signer.signingAlgorithm, signer.signingAddress, responseId, request, response)
            checkPostQuantum(signature, "gateway", signer, publicKey, text)
            return
        }
        verify(signature, "gateway", "${hashText(request)}:${hashText(response)}", attestation.signer)
    }

    fun verifyModelResponseDigests(model: String, requestSha256: ByteArray, responseSha256: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) {
        requireClassical(attestation.signer)
        requireDigests(requestSha256, responseSha256)
        if (model.isEmpty()) throw payloadMismatch("missing_model")
        verify(signature, "provider_tee", "$model:${Hex.encode(requestSha256)}:${Hex.encode(responseSha256)}", attestation.signer)
    }

    fun verifyGatewayResponseDigests(requestSha256: ByteArray, responseSha256: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) {
        requireClassical(attestation.signer)
        requireDigests(requestSha256, responseSha256)
        verify(signature, "gateway", "${Hex.encode(requestSha256)}:${Hex.encode(responseSha256)}", attestation.signer)
    }

    private fun requireClassical(signer: SigningIdentity) {
        if (signer.signingAlgorithm.isPostQuantum) throw NearAIException.detail(ErrorCode.INPUT_INVALID, "field", "signingAlgorithm")
    }

    private fun requireDigests(request: ByteArray, response: ByteArray) {
        for ((field, digest) in listOf("requestSha256" to request, "responseSha256" to response)) {
            if (digest.size != SHA256_BYTES) {
                throw NearAIException(ErrorCode.INPUT_INVALID, mapOf("field" to field, "reason" to "wrong_length", "expectedBytes" to SHA256_BYTES, "actualBytes" to digest.size))
            }
        }
    }

    private const val SHA256_BYTES = 32

    private fun payloadMismatch(reason: String) =
        NearAIException(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH, mapOf("source" to "request_model", "reason" to reason))

    private fun receiptHex(value: String, field: String, size: Int): ByteArray {
        val raw = Hex.decode(value)
            ?: throw NearAIException(ErrorCode.SIGNATURE_FORMAT_INVALID, mapOf("field" to field, "reason" to "invalid_hex"))
        if (raw.size != size) {
            throw NearAIException(
                ErrorCode.SIGNATURE_FORMAT_INVALID,
                mapOf("field" to field, "reason" to "wrong_length", "expectedBytes" to size, "actualBytes" to raw.size),
            )
        }
        return raw
    }

    /** Later checks never hide an earlier failure: the signer is compared last. */
    private fun verify(sig: CompletionSignature, kind: String, text: String, signer: SigningIdentity) {
        if (sig.kind.value != kind) throw NearAIException(ErrorCode.SIGNATURE_KIND_MISMATCH)
        if (sig.signedText != text) throw NearAIException(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH)
        val (keySize, signatureSize) = when (sig.signer.signingAlgorithm) {
            SigningAlgorithm.ED25519 -> Ed25519.PUBLIC_KEY_SIZE to Ed25519.SIGNATURE_SIZE
            SigningAlgorithm.ECDSA -> 20 to 65
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
        }
        val key = receiptHex(sig.signer.signingAddress, "signer.signingAddress", keySize)
        val raw = receiptHex(sig.signature, "signature", signatureSize)
        val message = text.toByteArray(Charsets.UTF_8)
        val valid = when (sig.signer.signingAlgorithm) {
            SigningAlgorithm.ED25519 -> Ed25519.verify(key, message, raw)
            SigningAlgorithm.ECDSA -> ecdsaSignerIs(key, message, raw)
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> false
        }
        if (!valid) throw NearAIException(ErrorCode.SIGNATURE_INVALID)
        if (sig.signer.signingAlgorithm != signer.signingAlgorithm || !Hex.same(sig.signer.signingAddress, signer.signingAddress)) {
            throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
        }
    }

    private fun ecdsaSignerIs(address: ByteArray, message: ByteArray, raw: ByteArray): Boolean {
        val v = raw[64].toInt() and 255
        val oddY = when {
            v <= 1 -> v == 1
            v == 27 || v == 28 -> v == 28
            v >= 35 -> (v - 35) % 2 == 1
            else -> return false
        }
        val prefix = "\u0019Ethereum Signed Message:\n${message.size}".toByteArray(Charsets.US_ASCII)
        val digest = Keccak256.hash(prefix + message)
        val public = Secp256k1.recover(raw.copyOfRange(0, 32), raw.copyOfRange(32, 64), oddY, digest) ?: return false
        return ethereumAddress(public).contentEquals(address)
    }

    fun ethereumAddress(public: Secp256k1.PublicKey): ByteArray =
        Keccak256.hash(public.uncompressed().copyOfRange(1, 65)).copyOfRange(12, 32)
}
