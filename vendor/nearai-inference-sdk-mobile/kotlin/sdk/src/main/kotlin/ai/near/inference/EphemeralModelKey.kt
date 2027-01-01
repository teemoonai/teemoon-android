// Ported from nearai/inference-sdk go/verification.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes

internal object EphemeralModelKey {
    fun binding(publicKey: ByteArray, model: String, algo: SigningAlgorithm): ByteArray {
        val domain = when (algo) {
            SigningAlgorithm.ECDSA -> "nearai-ephemeral-ecdsa-model-key-v1\u0000"
            SigningAlgorithm.ED25519 -> "nearai-ephemeral-ed25519-model-key-v1\u0000"
            // ML-DSA binds two keys, in PostQuantumBinding. Nothing matches an empty value.
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> return ByteArray(0)
        }.toByteArray(Charsets.US_ASCII)
        val name = model.toByteArray(Charsets.UTF_8)
        val length = ByteArray(4) { (name.size ushr (8 * (3 - it))).toByte() }
        return Bytes.sha256(domain, publicKey, length, name, byteArrayOf(0))
    }
}
