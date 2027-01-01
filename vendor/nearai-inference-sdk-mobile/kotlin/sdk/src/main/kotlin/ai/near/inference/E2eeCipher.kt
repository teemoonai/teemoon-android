// Ported from nearai/inference-sdk go/e2ee.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Aead
import ai.near.inference.crypto.AesGcm
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Ed25519
import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.Hkdf
import ai.near.inference.crypto.Secp256k1
import ai.near.inference.crypto.X25519
import ai.near.inference.crypto.XChaCha20Poly1305
import ai.near.inference.json.Utf8

internal object E2eeCipher {
    private fun invalidModelKey(cause: Throwable? = null) = failure(ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID, cause)

    fun deriveKey(shared: ByteArray, algo: SigningAlgorithm): ByteArray =
        Hkdf.derive(shared, null, (algo.wireName + "_encryption").toByteArray(Charsets.US_ASCII))

    fun symmetricAead(algo: SigningAlgorithm, key: ByteArray): Aead {
        if (key.size != 32) throw decryptionFailed()
        return when (algo) {
            SigningAlgorithm.ED25519 -> XChaCha20Poly1305(key)
            SigningAlgorithm.ECDSA -> AesGcm(key)
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> throw decryptionFailed()
        }
    }

    fun canonicalReplyKey(algo: SigningAlgorithm, replyPublic: String): Pair<Byte, ByteArray> {
        var public = Hex.decode(replyPublic) ?: throw invalidModelKey()
        return when (algo) {
            SigningAlgorithm.ECDSA -> {
                if (public.size == 64) public = byteArrayOf(4) + public
                if (public.size != 65 || public[0].toInt() != 4) throw invalidModelKey()
                Secp256k1.parsePublicKey(public) ?: throw invalidModelKey()
                1.toByte() to public
            }
            SigningAlgorithm.ED25519 -> {
                Ed25519.toMontgomery(public) ?: throw invalidModelKey()
                2.toByte() to public
            }
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> throw invalidModelKey()
        }
    }

    class Sealed(val hex: String, val sharedSecret: ByteArray)

    @JvmSynthetic
    fun encrypt(plaintext: ByteArray, key: E2eeModelKey, aad: ByteArray?, entropy: Entropy): Sealed {
        var pub = Hex.decode(key.publicKey) ?: throw invalidModelKey()
        val prefix: ByteArray
        val shared: ByteArray
        when (key.signingAlgorithm) {
            SigningAlgorithm.ED25519 -> {
                val target = Ed25519.toMontgomery(pub) ?: throw invalidModelKey()
                val ephemeral = entropy.bytes(32)
                shared = X25519.agree(ephemeral, target) ?: throw invalidModelKey()
                prefix = X25519.publicKey(ephemeral)
            }
            SigningAlgorithm.ECDSA -> {
                if (pub.size == 64) pub = byteArrayOf(4) + pub
                val target = Secp256k1.parsePublicKey(pub) ?: throw invalidModelKey()
                val ephemeral = Secp256k1.generateSecret(entropy)
                shared = Secp256k1.sharedSecret(ephemeral, target)
                prefix = Secp256k1.publicKey(ephemeral).uncompressed()
            }
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> throw invalidModelKey()
        }
        val aead = symmetricAead(key.signingAlgorithm, deriveKey(shared, key.signingAlgorithm))
        val nonce = entropy.bytes(aead.nonceSize)
        return Sealed(Hex.encode(Bytes.concat(prefix, nonce, aead.seal(nonce, plaintext, aad))), shared)
    }

    class Opened(val plaintext: ByteArray, val sharedSecret: ByteArray)

    fun decrypt(text: String, key: E2eeKey, aad: ByteArray?): Opened {
        if (text.isEmpty()) throw decryptionFailed()
        val raw = Hex.decode(text) ?: throw decryptionFailed()
        val prefix = if (key.algo == SigningAlgorithm.ECDSA) 65 else 32
        val nonceSize = if (key.algo == SigningAlgorithm.ECDSA) 12 else 24
        if (raw.size < prefix + nonceSize + Aead.TAG_SIZE) throw decryptionFailed()
        val shared = when (key.algo) {
            SigningAlgorithm.ED25519 -> X25519.agree(key.secret, raw.copyOfRange(0, prefix)) ?: throw decryptionFailed()
            SigningAlgorithm.ECDSA -> {
                if (raw[0].toInt() != 4) throw decryptionFailed()
                val pub = Secp256k1.parsePublicKey(raw.copyOfRange(0, prefix)) ?: throw decryptionFailed()
                Secp256k1.sharedSecret(key.secret, pub)
            }
            SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> throw decryptionFailed()
        }
        val aead = symmetricAead(key.algo, deriveKey(shared, key.algo))
        val plaintext = aead.open(raw.copyOfRange(prefix, prefix + nonceSize), raw.copyOfRange(prefix + nonceSize, raw.size), aad)
            ?: throw decryptionFailed()
        return Opened(plaintext, shared)
    }

    fun decryptText(text: String, key: E2eeKey, aad: ByteArray? = null): String {
        if (text.isEmpty()) return ""
        return Utf8.decode(decrypt(text, key, aad).plaintext) ?: throw decryptionFailed()
    }

    @JvmSynthetic
    fun encryptText(text: String, key: E2eeModelKey, aad: ByteArray?, entropy: Entropy): String =
        encrypt(text.toByteArray(Charsets.UTF_8), key, aad, entropy).hex
}
