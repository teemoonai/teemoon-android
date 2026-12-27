package ai.teemoon.nearai.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

internal object Hkdf {
    private const val HASH_LENGTH = 32

    fun extract(salt: ByteArray?, ikm: ByteArray): ByteArray = HKDFBytesGenerator(SHA256Digest()).extractPRK(salt, ikm)

    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..255 * HASH_LENGTH) { "HKDF output too long" }
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters.skipExtractParameters(prk, info))
        val out = ByteArray(length)
        generator.generateBytes(out, 0, length)
        return out
    }

    fun derive(ikm: ByteArray, salt: ByteArray?, info: ByteArray, length: Int = 32): ByteArray =
        expand(extract(salt, ikm), info, length)
}
