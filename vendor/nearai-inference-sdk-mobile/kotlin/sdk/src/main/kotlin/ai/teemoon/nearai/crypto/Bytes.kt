package ai.teemoon.nearai.crypto

import java.security.MessageDigest
import java.security.SecureRandom

internal object Hex {
    private const val DIGITS = "0123456789abcdef"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            out.append(DIGITS[(b.toInt() shr 4) and 15]).append(DIGITS[b.toInt() and 15])
        }
        return out.toString()
    }

    fun decode(text: String): ByteArray? {
        val s = withoutPrefix(text)
        if (s.isEmpty() || s.length % 2 != 0) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = digit(s[2 * i])
            val lo = digit(s[2 * i + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun withoutPrefix(text: String): String = if (text.startsWith("0x") || text.startsWith("0X")) text.substring(2) else text

    fun decodePlain(text: String): ByteArray? {
        if (text.isEmpty()) return ByteArray(0)
        if (text.startsWith("0x") || text.startsWith("0X")) return null
        return decode(text)
    }

    fun foldAscii(name: String): String = buildString(name.length) { for (c in name) append(if (c in 'A'..'Z') c + 32 else c) }

    fun same(a: String, b: String): Boolean {
        val x = decode(a) ?: return false
        val y = decode(b) ?: return false
        return x.contentEquals(y)
    }

    private fun digit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

internal object Bytes {
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun isAllZero32(b: ByteArray): Boolean = b.size == 32 && MessageDigest.isEqual(b, ByteArray(32))

    fun sha256(vararg parts: ByteArray): ByteArray = digest("SHA-256", parts)
    fun sha384(vararg parts: ByteArray): ByteArray = digest("SHA-384", parts)
    fun sha512(vararg parts: ByteArray): ByteArray = digest("SHA-512", parts)

    private fun digest(name: String, parts: Array<out ByteArray>): ByteArray {
        val d = MessageDigest.getInstance(name)
        for (p in parts) d.update(p)
        return d.digest()
    }

    fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }
}

internal fun interface Entropy {
    fun bytes(count: Int): ByteArray

    companion object {
        private val random = SecureRandom()

        val system: Entropy = Entropy { count -> ByteArray(count).also(random::nextBytes) }
    }
}
