// Ported from nearai/inference-sdk go/verification.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai.receipts

import ai.teemoon.nearai.CompletionSignature
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.SigningIdentity
import ai.teemoon.nearai.VerifiedAttestation
import ai.teemoon.nearai.crypto.Bytes
import ai.teemoon.nearai.crypto.Ed25519
import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.crypto.Keccak256
import ai.teemoon.nearai.crypto.Secp256k1
import ai.teemoon.nearai.json.GoJson
import ai.teemoon.nearai.json.JsonValue

internal object ResponseSignature {
    private fun hashText(b: ByteArray) = Hex.encode(Bytes.sha256(b))

    fun verifyModelResponse(request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) {
        // A syntax error is invalid_json. Anything else without a model is missing_model.
        val body = GoJson.parse(request, coerceInvalidUtf8 = true)
            ?: throw payloadMismatch("invalid_json")
        val model = (body as? JsonValue.Obj)?.get("model")?.stringOrNull
        if (model.isNullOrEmpty()) throw payloadMismatch("missing_model")
        verify(signature, "provider_tee", "$model:${hashText(request)}:${hashText(response)}", attestation.signer)
    }

    fun verifyGatewayResponse(request: ByteArray, response: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) {
        verify(signature, "gateway", "${hashText(request)}:${hashText(response)}", attestation.signer)
    }

    fun verifyModelResponseDigests(model: String, requestSha256: ByteArray, responseSha256: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) {
        requireDigests(requestSha256, responseSha256)
        if (model.isEmpty()) throw payloadMismatch("missing_model")
        verify(signature, "provider_tee", "$model:${Hex.encode(requestSha256)}:${Hex.encode(responseSha256)}", attestation.signer)
    }

    fun verifyGatewayResponseDigests(requestSha256: ByteArray, responseSha256: ByteArray, signature: CompletionSignature, attestation: VerifiedAttestation) {
        requireDigests(requestSha256, responseSha256)
        verify(signature, "gateway", "${Hex.encode(requestSha256)}:${Hex.encode(responseSha256)}", attestation.signer)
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
        }
        val key = receiptHex(sig.signer.signingAddress, "signer.signingAddress", keySize)
        val raw = receiptHex(sig.signature, "signature", signatureSize)
        val message = text.toByteArray(Charsets.UTF_8)
        val valid = when (sig.signer.signingAlgorithm) {
            SigningAlgorithm.ED25519 -> Ed25519.verify(key, message, raw)
            SigningAlgorithm.ECDSA -> ecdsaSignerIs(key, message, raw)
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
