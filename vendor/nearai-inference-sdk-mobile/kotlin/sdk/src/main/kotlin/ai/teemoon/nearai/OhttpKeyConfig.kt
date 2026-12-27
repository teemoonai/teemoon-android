// Ported from nearai/inference-sdk go/verification.go and go/ohttp.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Ed25519
import ai.teemoon.nearai.crypto.Hex

internal object OhttpKeyConfig {
    @JvmSynthetic
    fun verify(attestation: OhttpAttestation, signer: SigningIdentity): ByteArray {
        if (attestation.signingAlgorithm != SigningAlgorithm.ED25519 || signer.signingAlgorithm != SigningAlgorithm.ED25519 ||
            !Hex.same(attestation.signingKey, signer.signingAddress)
        ) {
            throw NearAIException(ErrorCode.OHTTP_SIGNER_MISMATCH)
        }
        val key = Hex.decode(attestation.signingKey)?.takeIf { it.size == 32 } ?: throw NearAIException(ErrorCode.INPUT_INVALID)
        val config = Hex.decode(attestation.keyConfig) ?: throw NearAIException(ErrorCode.OHTTP_SIGNATURE_INVALID)
        val signature = Hex.decode(attestation.signature)?.takeIf { it.size == 64 }
        if (signature == null || !Ed25519.verify(key, config, signature)) throw NearAIException(ErrorCode.OHTTP_SIGNATURE_INVALID)
        return config
    }

    class Parsed(val keyId: Byte, val publicKey: ByteArray)

    fun parse(config: ByteArray): Parsed {
        fun invalid(): Nothing = throw NearAIException(ErrorCode.OHTTP_KEY_CONFIG_INVALID)
        if (config.size < 41 || config[1].toInt() != 0 || config[2].toInt() != 32) invalid()
        val size = ((config[35].toInt() and 255) shl 8) or (config[36].toInt() and 255)
        if (size == 0 || size % 4 != 0 || config.size != 37 + size) invalid()
        var supported = false
        for (i in 37 until config.size step 4) {
            if (config[i].toInt() == 0 && config[i + 1].toInt() == 1 && config[i + 2].toInt() == 0 && config[i + 3].toInt() == 1) supported = true
        }
        if (!supported) invalid()
        return Parsed(config[0], config.copyOfRange(3, 35))
    }
}
