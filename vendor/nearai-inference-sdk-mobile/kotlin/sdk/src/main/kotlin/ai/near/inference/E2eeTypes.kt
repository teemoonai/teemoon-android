// Ported from nearai/inference-sdk go/e2ee.go and go/types.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Ed25519
import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.Secp256k1

/** The end-to-end encryption wire protocol version. */
public enum class E2eeVersion(public val number: Int) {
    V3(3),
    V4(4),
}

/** Ephemeral mode asks the enclave for a key of its own for each attestation. */
public enum class E2eeKeyMode(public val wireName: String) {
    EPHEMERAL("ephemeral"),
}

/** A model public key to encrypt for. Take it from a verified attestation. */
public class E2eeModelKey private constructor(
    public val signingAlgorithm: SigningAlgorithm,
    public val publicKey: String,
    public val encryptionPublicKey: String?,
) {
    override fun toString(): String = "E2eeModelKey(${signingAlgorithm.wireName}, $publicKey)"

    internal companion object {
        @JvmSynthetic
        internal fun of(signingAlgorithm: SigningAlgorithm, publicKey: String, encryptionPublicKey: String? = null) =
            E2eeModelKey(signingAlgorithm, publicKey, encryptionPublicKey)
    }
}

internal fun failure(code: ErrorCode, cause: Throwable? = null) = NearAIException(code, cause = cause)

internal fun decryptionFailed(cause: Throwable? = null) = failure(ErrorCode.E2EE_DECRYPTION_FAILED, cause)

internal class E2eeKey(val algo: SigningAlgorithm, val public: String, val secret: ByteArray) {
    override fun toString() = "E2eeKey(${algo.wireName})"

    companion object {
        @JvmSynthetic
        fun generate(algo: SigningAlgorithm, entropy: Entropy): E2eeKey = when (algo) {
            SigningAlgorithm.ECDSA -> {
                val secret = Secp256k1.generateSecret(entropy)
                E2eeKey(algo, Hex.encode(Secp256k1.publicKey(secret).uncompressed().copyOfRange(1, 65)), secret)
            }
            SigningAlgorithm.ED25519 -> {
                val seed = entropy.bytes(32)
                E2eeKey(algo, Hex.encode(Ed25519.publicKey(seed)), Ed25519.x25519Secret(seed))
            }
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> throw failure(ErrorCode.API_INVALID_INPUT)
        }
    }
}
