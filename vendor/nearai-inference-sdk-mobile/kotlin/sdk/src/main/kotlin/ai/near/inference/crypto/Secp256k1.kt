package ai.near.inference.crypto

import org.bouncycastle.crypto.digests.KeccakDigest
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.math.ec.ECAlgorithms
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger

internal object Secp256k1 {
    private val params = CustomNamedCurves.getByName("secp256k1")
    private val n: BigInteger = params.n

    class PublicKey internal constructor(internal val point: ECPoint) {
        fun uncompressed(): ByteArray = point.getEncoded(false)
    }

    fun parsePublicKey(bytes: ByteArray): PublicKey? {
        if (bytes.size != 65 || bytes[0].toInt() !in intArrayOf(4, 6, 7)) return null
        return try {
            val point = params.curve.decodePoint(bytes)
            if (point.isInfinity || !point.isValid) null else PublicKey(point.normalize())
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    @JvmSynthetic
    fun generateSecret(entropy: Entropy): ByteArray {
        while (true) {
            val candidate = entropy.bytes(32)
            val d = BigInteger(1, candidate)
            if (d.signum() != 0 && d < n) return candidate
        }
    }

    private fun scalar(secret: ByteArray): BigInteger {
        require(secret.size == 32) { "secp256k1 secret size" }
        return BigInteger(1, secret).mod(n)
    }

    fun publicKey(secret: ByteArray): PublicKey {
        val d = scalar(secret)
        require(d.signum() != 0) { "secp256k1 secret is zero" }
        return PublicKey(ECAlgorithms.multiplySecret(params.g, d, n).normalize())
    }

    fun sharedSecret(secret: ByteArray, peer: PublicKey): ByteArray {
        val d = scalar(secret)
        require(d.signum() != 0) { "secp256k1 secret is zero" }
        val shared = ECAlgorithms.multiplySecret(peer.point, d, n).normalize()
        check(!shared.isInfinity) { "secp256k1 shared point at infinity" }
        return to32(shared.affineXCoord.toBigInteger())
    }

    fun recover(r: ByteArray, s: ByteArray, oddY: Boolean, hash: ByteArray): PublicKey? {
        require(r.size == 32 && s.size == 32 && hash.size == 32) { "secp256k1 recovery sizes" }
        val rr = BigInteger(1, r)
        val ss = BigInteger(1, s)
        if (rr.signum() == 0 || rr >= n || ss.signum() == 0 || ss >= n) return null
        val compressed = ByteArray(33)
        compressed[0] = if (oddY) 3 else 2
        r.copyInto(compressed, 1)
        val bigR = try {
            params.curve.decodePoint(compressed)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val e = BigInteger(1, hash).mod(n)
        val w = rr.modInverse(n)
        val u1 = (n - e * w % n).mod(n)
        val u2 = ss * w % n
        val q = ECAlgorithms.sumOfTwoMultiplies(params.g, u1, bigR, u2).normalize()
        if (q.isInfinity || !q.isValid) return null
        return PublicKey(q)
    }

    private fun to32(value: BigInteger): ByteArray {
        val be = value.toByteArray()
        val out = ByteArray(32)
        val take = minOf(32, be.size)
        be.copyInto(out, 32 - take, be.size - take, be.size)
        return out
    }
}

/** The original padding, not SHA3-256. */
internal object Keccak256 {
    fun hash(input: ByteArray): ByteArray {
        val digest = KeccakDigest(256)
        digest.update(input, 0, input.size)
        val out = ByteArray(32)
        digest.doFinal(out, 0)
        return out
    }
}
