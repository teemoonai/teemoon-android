// Ported from nearai/inference-sdk go/pq_e2ee_v4.go and go/pq_gateway.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference.crypto

import org.bouncycastle.crypto.hpke.HPKE
import org.bouncycastle.crypto.hpke.HPKEContext
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.signers.MLDSASigner

internal fun interface SecretExporter {
    fun export(context: ByteArray, count: Int): ByteArray
}

/** HPKE with X-Wing (X25519 and ML-KEM-768), HKDF-SHA256 and AES-256-GCM. */
internal object XWingHpke {
    const val PUBLIC_KEY_SIZE = 1216
    const val ENCAPSULATED_KEY_SIZE = 1120
    private const val ENCAPSULATION_SEED_SIZE = 64

    fun suite() = HPKE(HPKE.mode_base, HPKE.kem_X_WING, HPKE.kdf_HKDF_SHA256, HPKE.aead_AES_GCM256)

    fun exporter(context: HPKEContext) = SecretExporter { label, count -> context.export(label, count) }

    /** `bytes` is the encapsulated key followed by the ciphertext. */
    class Sealed(val bytes: ByteArray, val exporter: SecretExporter)

    @JvmSynthetic
    fun seal(plaintext: ByteArray, recipient: ByteArray, info: ByteArray, entropy: Entropy): Sealed? {
        if (recipient.size != PUBLIC_KEY_SIZE) return null
        val hpke = suite()
        val context = try {
            hpke.setupBaseS(hpke.deserializePublicKey(recipient), info, entropy.bytes(ENCAPSULATION_SEED_SIZE))
        } catch (e: IllegalArgumentException) {
            return null
        } catch (e: IllegalStateException) {
            return null
        }
        return Sealed(Bytes.concat(context.encapsulation, context.seal(info, plaintext)), exporter(context))
    }
}

internal enum class MlDsa(val publicKeySize: Int, val signatureSize: Int, private val parameters: () -> MLDSAParameters) {
    ML_DSA_65(1952, 3309, { MLDSAParameters.ml_dsa_65 }),
    ML_DSA_87(2592, 4627, { MLDSAParameters.ml_dsa_87 }),
    ;

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != publicKeySize || signature.size != signatureSize) return false
        val signer = MLDSASigner()
        signer.init(false, MLDSAPublicKeyParameters(parameters(), publicKey))
        signer.update(message, 0, message.size)
        return signer.verifySignature(signature)
    }
}
