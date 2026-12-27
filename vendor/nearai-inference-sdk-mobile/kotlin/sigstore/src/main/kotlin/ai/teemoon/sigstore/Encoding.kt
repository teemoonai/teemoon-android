package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.GoJson
import ai.teemoon.sigstore.shared.JsonValue
import ai.teemoon.sigstore.shared.RawJson
import ai.teemoon.sigstore.shared.Utf8

internal object Base64Std {
    fun decode(text: String): ByteArray? {
        if (text.length % 4 != 0) return null
        var padding = 0
        if (text.endsWith("==")) padding = 2 else if (text.endsWith("=")) padding = 1
        val out = ByteArray(text.length / 4 * 3 - padding)
        var at = 0
        var buffer = 0
        var bits = 0
        for (i in 0 until text.length - padding) {
            val c = text[i]
            val value = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> return null
            }
            buffer = ((buffer shl 6) or value) and 0xffff
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[at++] = (buffer shr bits).toByte()
            }
        }
        if (buffer and ((1 shl bits) - 1) != 0) return null
        return out
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 255
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 255 else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 255 else 0
            out.append(ALPHABET[b0 shr 2]).append(ALPHABET[((b0 and 3) shl 4) or (b1 shr 4)])
            out.append(if (i + 1 < bytes.size) ALPHABET[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
            out.append(if (i + 2 < bytes.size) ALPHABET[b2 and 63] else '=')
            i += 3
        }
        return out.toString()
    }
}

internal object StrictJson {
    const val MAX_DEPTH = 64

    fun parse(bytes: ByteArray): JsonValue? {
        if (!Utf8.isValid(bytes)) return null
        val read = GoJson.read(bytes) ?: return null
        return if (isUnique(read, 0)) read.value() else null
    }

    private fun isUnique(value: RawJson, depth: Int): Boolean {
        val members = value.members()
        if (members != null) {
            val names = HashSet<String>()
            return depth < MAX_DEPTH && members.all { (name, inside) -> names.add(name) && isUnique(inside, depth + 1) }
        }
        val elements = value.elements() ?: return true
        return depth < MAX_DEPTH && elements.all { isUnique(it, depth + 1) }
    }

    fun members(value: JsonValue?, vararg allowed: String): Map<String, JsonValue>? {
        val fields = (value as? JsonValue.Obj)?.fields ?: return null
        return if (fields.keys.all { it in allowed }) fields else null
    }

    fun string(value: JsonValue?): String? = (value as? JsonValue.Str)?.value

    fun int64(value: JsonValue?): Long? {
        val text = when (value) {
            is JsonValue.Str -> value.value
            is JsonValue.Number -> value.text
            else -> return null
        }
        if (text.isEmpty() || text.length > 18 || !text.all { it in '0'..'9' } || (text.length > 1 && text[0] == '0')) return null
        return text.toLong()
    }

    fun bytes(value: JsonValue?): ByteArray? = string(value)?.let(Base64Std::decode)
}

internal object Rfc3339 {
    fun nanoseconds(text: String): Long? {
        if (text.length < 20 || text[4] != '-' || text[7] != '-' || text[10] != 'T' || text[13] != ':' || text[16] != ':' || !text.endsWith("Z")) return null
        fun number(from: Int, to: Int): Int? {
            var n = 0
            for (i in from until to) {
                val c = text[i]
                if (c !in '0'..'9') return null
                n = n * 10 + (c - '0')
            }
            return n
        }
        val year = number(0, 4) ?: return null
        val month = number(5, 7) ?: return null
        val day = number(8, 10) ?: return null
        val hour = number(11, 13) ?: return null
        val minute = number(14, 16) ?: return null
        val second = number(17, 19) ?: return null
        var nanos = 0L
        if (text.length > 20) {
            if (text[19] != '.' || text.length > 30 || text.length == 21) return null
            val digits = text.length - 21
            val fraction = number(20, text.length - 1) ?: return null
            nanos = fraction.toLong()
            repeat(9 - digits) { nanos *= 10 }
        }
        val seconds = CivilTime.seconds(year, month, day, hour, minute, second) ?: return null
        if (year < 1970 || year > 2200) return null
        return seconds * 1_000_000_000L + nanos
    }
}

internal object CivilTime {
    fun seconds(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long? {
        if (month !in 1..12 || day < 1 || hour > 23 || minute > 59 || second > 59) return null
        val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
        val length = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[month - 1]
        if (day > length) return null
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era * 146097 + doe - 719468
        return days * 86400 + hour * 3600L + minute * 60L + second
    }
}

internal object Pem {
    fun certificate(pem: ByteArray): ByteArray? = block(pem, "CERTIFICATE")

    fun publicKey(pem: ByteArray): ByteArray? = block(pem, "PUBLIC KEY")

    private fun block(pem: ByteArray, label: String): ByteArray? {
        val begin = "-----BEGIN $label-----\n"
        val end = "\n-----END $label-----"
        val text = Utf8.decode(pem)?.removeSuffix("\n") ?: return null
        if (text.length <= begin.length + end.length || !text.startsWith(begin) || !text.endsWith(end)) return null
        return Base64Std.decode(text.substring(begin.length, text.length - end.length).filter { it != '\n' })
    }
}
