package ai.near.inference.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.XChaCha20Poly1305 as BcXChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal interface Aead {
    val nonceSize: Int

    fun seal(nonce: ByteArray, plaintext: ByteArray, aad: ByteArray?): ByteArray

    fun open(nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray?): ByteArray?

    companion object {
        const val TAG_SIZE = 16
    }
}

internal class AesGcm(key: ByteArray) : Aead {
    private val key = SecretKeySpec(key.also { require(it.size == 16 || it.size == 32) { "AES key size" } }, "AES")
    override val nonceSize: Int get() = 12

    private fun cipher(mode: Int, nonce: ByteArray, aad: ByteArray?): Cipher {
        require(nonce.size == nonceSize) { "AES-GCM nonce size" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, key, GCMParameterSpec(Aead.TAG_SIZE * 8, nonce))
        if (aad != null && aad.isNotEmpty()) c.updateAAD(aad)
        return c
    }

    override fun seal(nonce: ByteArray, plaintext: ByteArray, aad: ByteArray?): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, nonce, aad).doFinal(plaintext)

    override fun open(nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray?): ByteArray? {
        if (ciphertext.size < Aead.TAG_SIZE) return null
        return try {
            cipher(Cipher.DECRYPT_MODE, nonce, aad).doFinal(ciphertext)
        } catch (e: GeneralSecurityException) {
            null
        }
    }
}

internal class XChaCha20Poly1305(key: ByteArray) : Aead {
    private val key = key.copyOf().also { require(it.size == 32) { "XChaCha20 key size" } }
    override val nonceSize: Int get() = 24

    private fun run(encrypt: Boolean, nonce: ByteArray, input: ByteArray, aad: ByteArray?): ByteArray {
        require(nonce.size == nonceSize) { "XChaCha20 nonce size" }
        val cipher = BcXChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), Aead.TAG_SIZE * 8, nonce, aad ?: ByteArray(0)))
        val out = ByteArray(cipher.getOutputSize(input.size))
        var n = cipher.processBytes(input, 0, input.size, out, 0)
        n += cipher.doFinal(out, n)
        return if (n == out.size) out else out.copyOf(n)
    }

    override fun seal(nonce: ByteArray, plaintext: ByteArray, aad: ByteArray?): ByteArray = run(true, nonce, plaintext, aad)

    override fun open(nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray?): ByteArray? {
        if (ciphertext.size < Aead.TAG_SIZE) return null
        return try {
            run(false, nonce, ciphertext, aad)
        } catch (e: InvalidCipherTextException) {
            null
        }
    }
}
