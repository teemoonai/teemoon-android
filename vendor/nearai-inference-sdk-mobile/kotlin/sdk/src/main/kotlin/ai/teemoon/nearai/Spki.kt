package ai.teemoon.nearai

import java.security.MessageDigest

/** Extracts the SubjectPublicKeyInfo that fingerprints are taken over. */
public object Spki {
    @JvmStatic
    public fun sha256(certificateDer: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(subjectPublicKeyInfo(certificateDer))

    @JvmStatic
    public fun subjectPublicKeyInfo(certificateDer: ByteArray): ByteArray {
        val certificate = element(certificateDer, 0, certificateDer.size, SEQUENCE)
        require(certificate.end == certificateDer.size) { "trailing bytes after the certificate" }
        val tbs = element(certificateDer, certificate.contentStart, certificate.end, SEQUENCE)
        var at = tbs.contentStart
        val first = element(certificateDer, at, tbs.end, null)
        if (first.tag == VERSION) at = first.end
        for (tag in listOf(INTEGER, SEQUENCE, SEQUENCE, SEQUENCE, SEQUENCE)) {
            at = element(certificateDer, at, tbs.end, tag).end
        }
        val spki = element(certificateDer, at, tbs.end, SEQUENCE)
        return certificateDer.copyOfRange(spki.start, spki.end)
    }

    @JvmStatic
    public fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private const val SEQUENCE = 0x30
    private const val INTEGER = 0x02
    private const val VERSION = 0xa0

    private class Element(val tag: Int, val start: Int, val contentStart: Int, val end: Int)

    private fun element(der: ByteArray, start: Int, limit: Int, expected: Int?): Element {
        require(start + 2 <= limit) { "truncated DER" }
        val tag = der[start].toInt() and 0xff
        require(expected == null || tag == expected) { "unexpected DER tag 0x%02x".format(tag) }
        require(tag and 0x1f != 0x1f) { "high-tag-number form is not used in certificates" }
        var at = start + 1
        val first = der[at++].toInt() and 0xff
        val length: Int = when {
            first < 0x80 -> first
            first == 0x80 -> throw IllegalArgumentException("indefinite length is not DER")
            else -> {
                val count = first and 0x7f
                require(count <= 4 && at + count <= limit) { "unsupported DER length" }
                var value = 0L
                repeat(count) { value = (value shl 8) or (der[at++].toLong() and 0xff) }
                require(value >= 0x80 && value >= (1L shl (8 * (count - 1))) && value <= Int.MAX_VALUE) { "non-minimal DER length" }
                value.toInt()
            }
        }
        require(length <= limit - at) { "DER length past the end" }
        return Element(tag, start, at, at + length)
    }
}
