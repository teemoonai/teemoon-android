package ai.teemoon.nearai.crypto

import org.bouncycastle.crypto.hpke.HPKE
import org.bouncycastle.crypto.hpke.HPKEContextWithEncapsulation

/** HPKE (RFC 9180) base mode with X25519, HKDF-SHA256 and AES-128-GCM. */
internal object Hpke {
    const val KEM_ID = 0x0020
    const val KDF_ID = 0x0001
    const val AEAD_ID = 0x0001

    private fun suite() = HPKE(HPKE.mode_base, HPKE.kem_X25519_SHA256, HPKE.kdf_HKDF_SHA256, HPKE.aead_AES_GCM128)

    class Sender internal constructor(private val context: HPKEContextWithEncapsulation) {
        val enc: ByteArray = context.encapsulation

        fun seal(plaintext: ByteArray, aad: ByteArray?): ByteArray = context.seal(aad ?: ByteArray(0), plaintext)

        fun export(context: ByteArray, length: Int): ByteArray = this.context.export(context, length)
    }

    @JvmSynthetic
    fun setupBaseSender(recipientPublicKey: ByteArray, info: ByteArray, entropy: Entropy): Sender? {
        if (recipientPublicKey.size != X25519.SIZE) return null
        val hpke = suite()
        val ephemeral = hpke.deriveKeyPair(entropy.bytes(32))
        return try {
            Sender(hpke.setupBaseS(hpke.deserializePublicKey(recipientPublicKey), info, ephemeral))
        } catch (e: IllegalStateException) {
            null
        }
    }
}
