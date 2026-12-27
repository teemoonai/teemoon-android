package ai.teemoon.nearai.crypto

import java.math.BigInteger
import org.bouncycastle.math.ec.rfc7748.X25519 as BcX25519
import org.bouncycastle.math.ec.rfc8032.Ed25519 as BcEd25519

internal object X25519 {
    const val SIZE = 32

    fun publicKey(secret: ByteArray): ByteArray {
        require(secret.size == SIZE) { "X25519 secret size" }
        val out = ByteArray(SIZE)
        BcX25519.generatePublicKey(secret, 0, out, 0)
        return out
    }

    fun agree(secret: ByteArray, peerPublic: ByteArray): ByteArray? {
        require(secret.size == SIZE) { "X25519 secret size" }
        if (peerPublic.size != SIZE) return null
        val out = ByteArray(SIZE)
        val contributory = BcX25519.calculateAgreement(secret, 0, peerPublic, 0, out, 0)
        return if (contributory && !Bytes.isAllZero32(out)) out else null
    }
}

internal object Ed25519 {
    const val PUBLIC_KEY_SIZE = 32
    const val SIGNATURE_SIZE = 64

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)

    private val D: BigInteger =
        (P - BigInteger.valueOf(121665)) * BigInteger.valueOf(121666).modInverse(P) % P

    fun publicKey(seed: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed size" }
        val out = ByteArray(PUBLIC_KEY_SIZE)
        BcEd25519.generatePublicKey(seed, 0, out, 0)
        return out
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_SIZE || signature.size != SIGNATURE_SIZE) return false
        return BcEd25519.verify(signature, 0, publicKey, 0, message, 0, message.size)
    }

    fun x25519Secret(seed: ByteArray): ByteArray {
        val secret = Bytes.sha512(seed).copyOf(32)
        secret[0] = (secret[0].toInt() and 248).toByte()
        secret[31] = ((secret[31].toInt() and 127) or 64).toByte()
        return secret
    }

    fun toMontgomery(publicKey: ByteArray): ByteArray? {
        if (publicKey.size != PUBLIC_KEY_SIZE) return null
        val le = publicKey.copyOf()
        le[31] = (le[31].toInt() and 127).toByte()
        val y = BigInteger(1, le.reversedArray()).mod(P)
        val yy = y * y % P
        val u = (yy - BigInteger.ONE).mod(P)
        val v = (D * yy + BigInteger.ONE).mod(P)
        if (v.signum() == 0) return null
        val xx = u * v.modInverse(P) % P
        val isSquare = xx.signum() == 0 || xx.modPow((P - BigInteger.ONE) shr 1, P) == BigInteger.ONE
        if (!isSquare) return null
        val denominator = (BigInteger.ONE - y).mod(P)
        val montgomery =
            if (denominator.signum() == 0) BigInteger.ZERO else (BigInteger.ONE + y) * denominator.modInverse(P) % P
        val be = montgomery.toByteArray()
        val out = ByteArray(32)
        for (i in be.indices) {
            val at = be.size - 1 - i
            if (i < 32) out[i] = be[at]
        }
        return out
    }
}
