// Ported from nearai/inference-sdk go/ohttp.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Aead
import ai.near.inference.json.Utf8
import java.io.ByteArrayOutputStream

internal fun ohttpDecryptionFailed(cause: Throwable? = null) = NearAIException(ErrorCode.OHTTP_DECRYPTION_FAILED, cause = cause)

internal fun interface ChunkSource {
    suspend fun next(): ByteArray?
}

internal object BinaryHttp {
    const val CHUNK_SIZE = 16384
    const val MAX_MESSAGE_BYTES = 1L shl 30
    const val MAX_FIELD_SECTION_BYTES = 1 shl 20
    const val MAX_INFORMATIONAL_RESPONSES = 32

    fun varint(v: Long): ByteArray {
        require(v >= 0 && v < (1L shl 62)) { "varint range" }
        return when {
            v < (1L shl 6) -> byteArrayOf(v.toByte())
            v < (1L shl 14) -> byteArrayOf(((v shr 8) or 0x40).toByte(), v.toByte())
            v < (1L shl 30) -> byteArrayOf(((v shr 24) or 0x80).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
            else -> ByteArray(8) { i -> (if (i == 0) (v shr 56) or 0xc0 else v shr (8 * (7 - i))).toByte() }
        }
    }

    private fun ByteArrayOutputStream.vector(b: ByteArray) {
        write(varint(b.size.toLong()))
        write(b)
    }

    private val HOP_HEADERS = listOf("connection", "proxy-connection", "keep-alive", "transfer-encoding", "upgrade", "te", "trailer")

    private fun trimGoSpace(s: String): String = Utf8.trimGoSpace(s)

    fun hopHeaders(headers: HttpHeaders): Set<String> {
        val skip = HOP_HEADERS.toMutableSet()
        for ((name, value) in headers) {
            if (!name.equals("Connection", ignoreCase = true)) continue
            for (token in value.split(",")) skip += lower(trimGoSpace(token))
        }
        return skip
    }

    fun lower(s: String): String = buildString(s.length) { for (c in s) append(if (c in 'A'..'Z') c + 32 else c) }

    class RequestMessage(val head: ByteArray, val body: ByteArray, val tail: ByteArray) {
        val size: Int get() = head.size + body.size + tail.size

        fun copyInto(into: ByteArray, offset: Int, length: Int) {
            var written = 0
            var start = 0
            for (part in arrayOf(head, body, tail)) {
                val from = maxOf(offset + written, start)
                val to = minOf(offset + length, start + part.size)
                if (from < to) {
                    part.copyInto(into, written, from - start, to - start)
                    written += to - from
                }
                start += part.size
            }
            check(written == length) { "Binary HTTP message range" }
        }

        fun toByteArray(): ByteArray = ByteArray(size).also { copyInto(it, 0, size) }
    }

    fun encodeRequest(
        method: String, scheme: String, authority: String, requestUri: String, headers: HttpHeaders, body: ByteArray,
    ): RequestMessage {
        val skip = hopHeaders(headers)
        val fields = ByteArrayOutputStream()
        for ((name, value) in headers) {
            val n = lower(name)
            if (n == "host" || n in skip) continue
            fields.vector(n.toByteArray(Charsets.UTF_8))
            fields.vector(value.toByteArray(Charsets.UTF_8))
        }
        val head = ByteArrayOutputStream()
        head.write(0)
        for (v in listOf(method, scheme, authority, requestUri)) head.vector(v.toByteArray(Charsets.UTF_8))
        head.vector(fields.toByteArray())
        head.write(varint(body.size.toLong()))
        val unpadded = head.size().toLong() + body.size + 1
        val padding = ((CHUNK_SIZE - unpadded % CHUNK_SIZE) % CHUNK_SIZE).toInt()
        if (unpadded + padding > MAX_MESSAGE_BYTES) throw NearAIException(ErrorCode.OHTTP_ENCRYPTION_FAILED)
        return RequestMessage(head.toByteArray(), body, ByteArray(1 + padding))
    }

    private const val TOKEN_CHARS = "!#$%&'*+-.^_`|~0123456789abcdefghijklmnopqrstuvwxyz"

    fun validFieldName(name: ByteArray): Boolean = name.all { b ->
        val c = b.toInt()
        c in 0x21..0x7e && TOKEN_CHARS.indexOf(if (c in 'A'.code..'Z'.code) (c + 32).toChar() else c.toChar()) >= 0
    }

    fun validFieldValue(value: ByteArray): Boolean = value.none { it.toInt() == 0 || it.toInt() == '\r'.code || it.toInt() == '\n'.code }

    fun contentLength(headers: HttpHeaders, method: String, status: Int): Long {
        var length = -1L
        for (value in headers.values("Content-Length")) {
            for (part in value.split(",")) {
                val s = trimGoSpace(part)
                if (s.isEmpty() || s.any { it !in '0'..'9' }) throw ohttpDecryptionFailed()
                val n = s.toLongOrNull() ?: throw ohttpDecryptionFailed()
                if (length >= 0 && n != length) throw ohttpDecryptionFailed()
                length = n
            }
        }
        if ((length >= 0 && (status < 200 || status == 204)) || (status == 205 && length > 0)) throw ohttpDecryptionFailed()
        if (method == "HEAD" || status == 204 || status == 205 || status == 304) return 0
        return length
    }
}

internal class OuterReader(private val source: ChunkSource) {
    private var buffer = ByteArray(0)
    private var at = 0
    private var ended = false

    private suspend fun fill(): Boolean {
        while (at >= buffer.size) {
            if (ended) return false
            val next = source.next()
            if (next == null) {
                ended = true
                return false
            }
            buffer = next
            at = 0
        }
        return true
    }

    suspend fun readByte(): Int = if (fill()) buffer[at++].toInt() and 255 else -1

    suspend fun readExact(count: Int): ByteArray {
        val out = ByteArray(count)
        var filled = 0
        while (filled < count) {
            if (!fill()) throw ohttpDecryptionFailed()
            val take = minOf(count - filled, buffer.size - at)
            buffer.copyInto(out, filled, at, at + take)
            at += take
            filled += take
        }
        return out
    }

    suspend fun readRest(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (fill()) {
            if (out.size() + (buffer.size - at) > limit) throw ohttpDecryptionFailed()
            out.write(buffer, at, buffer.size - at)
            at = buffer.size
        }
        return out.toByteArray()
    }
}

internal class OhttpChunkReader(private val outer: OuterReader, private val aead: Aead, private val nonce: ByteArray) {
    private var counter = 0L
    private var total = 0L
    private var final = false

    suspend fun next(): ByteArray? {
        if (final) return null
        val size = readVarint()
        if (counter >= (1L shl 32) || size > BinaryHttp.CHUNK_SIZE + Aead.TAG_SIZE) throw ohttpDecryptionFailed()
        final = size == 0L
        val encrypted = if (final) outer.readRest(BinaryHttp.CHUNK_SIZE + Aead.TAG_SIZE) else outer.readExact(size.toInt())
        if (encrypted.size < Aead.TAG_SIZE || (!final && encrypted.size == Aead.TAG_SIZE)) throw ohttpDecryptionFailed()
        val n = nonce.copyOf()
        for (i in 0 until 8) n[n.size - 1 - i] = (n[n.size - 1 - i].toInt() xor (counter ushr (8 * i)).toInt()).toByte()
        val plain = aead.open(n, encrypted, if (final) FINAL else null) ?: throw ohttpDecryptionFailed()
        counter++
        total += plain.size
        if (total > BinaryHttp.MAX_MESSAGE_BYTES) throw ohttpDecryptionFailed()
        return plain
    }

    private suspend fun readVarint(): Long {
        val first = outer.readByte()
        if (first < 0) throw ohttpDecryptionFailed()
        var v = (first and 63).toLong()
        repeat((1 shl (first shr 6)) - 1) {
            val b = outer.readByte()
            if (b < 0) throw ohttpDecryptionFailed()
            v = (v shl 8) or b.toLong()
        }
        return v
    }

    companion object {
        val FINAL = "final".toByteArray(Charsets.US_ASCII)
    }
}

internal class PlainReader(private val chunks: OhttpChunkReader) {
    private var buffer = ByteArray(0)
    private var at = 0

    private suspend fun fill(): Boolean {
        while (at >= buffer.size) {
            buffer = chunks.next() ?: return false
            at = 0
        }
        return true
    }

    suspend fun readByte(): Int = if (fill()) buffer[at++].toInt() and 255 else -1

    suspend fun readVarint(endIsZero: Boolean): Long {
        val first = readByte()
        if (first < 0) {
            if (endIsZero) return 0
            throw ohttpDecryptionFailed()
        }
        var v = (first and 63).toLong()
        repeat((1 shl (first shr 6)) - 1) {
            val b = readByte()
            if (b < 0) throw ohttpDecryptionFailed()
            v = (v shl 8) or b.toLong()
        }
        return v
    }

    suspend fun readExact(count: Long, limit: Int): ByteArray {
        if (count < 0 || count > limit) throw ohttpDecryptionFailed()
        val out = ByteArray(count.toInt())
        var filled = 0
        while (filled < out.size) {
            if (!fill()) throw ohttpDecryptionFailed()
            val take = minOf(out.size - filled, buffer.size - at)
            buffer.copyInto(out, filled, at, at + take)
            at += take
            filled += take
        }
        return out
    }

    suspend fun readSome(max: Long): ByteArray {
        if (!fill()) throw ohttpDecryptionFailed()
        val take = minOf(max, (buffer.size - at).toLong()).toInt()
        return buffer.copyOfRange(at, at + take).also { at += take }
    }
}

private class SectionReader(private val b: ByteArray) {
    var at = 0
    val exhausted get() = at >= b.size

    fun varint(): Long {
        if (at >= b.size) throw ohttpDecryptionFailed()
        val first = b[at++].toInt() and 255
        var v = (first and 63).toLong()
        repeat((1 shl (first shr 6)) - 1) {
            if (at >= b.size) throw ohttpDecryptionFailed()
            v = (v shl 8) or (b[at++].toLong() and 255)
        }
        return v
    }

    fun exact(count: Long): ByteArray {
        if (count < 0 || count > b.size - at) throw ohttpDecryptionFailed()
        return b.copyOfRange(at, at + count.toInt()).also { at += count.toInt() }
    }
}

/** Reads a Binary HTTP response from the decrypted stream. */
internal class BhttpResponseReader(private val plain: PlainReader, private val method: String) {
    class Head(val status: Int, val headers: HttpHeaders, val contentLength: Long, val empty: Boolean)

    private var known = false
    private var remaining = 0L
    private var received = 0L
    private var expected = -1L
    private var done = false

    suspend fun readHead(): Head {
        val framing = plain.readVarint(endIsZero = false)
        if (framing != 1L && framing != 3L) throw ohttpDecryptionFailed()
        known = framing == 1L
        var informational = 0
        var status: Long
        var headers: HttpHeaders
        while (true) {
            status = plain.readVarint(endIsZero = false)
            if (status < 100 || status > 599) throw ohttpDecryptionFailed()
            if (status < 200 && ++informational > BinaryHttp.MAX_INFORMATIONAL_RESPONSES) throw ohttpDecryptionFailed()
            headers = readFields()
            expected = BinaryHttp.contentLength(headers, method, status.toInt())
            if (status >= 200) break
        }
        val size = plain.readVarint(endIsZero = true)
        if (size > BinaryHttp.MAX_MESSAGE_BYTES || (expected == 0L && size != 0L)) throw ohttpDecryptionFailed()
        remaining = size
        if (size == 0L) {
            // Callers need not read empty bodies, so authenticate the final frame now.
            finish()
            return Head(status.toInt(), headers, 0, empty = true)
        }
        return Head(status.toInt(), headers, expected, empty = false)
    }

    private suspend fun readFields(): HttpHeaders {
        val fields = ArrayList<Pair<String, String>>()
        var total = 0L
        fun add(name: ByteArray, value: ByteArray) {
            total += name.size + value.size
            if (total > BinaryHttp.MAX_FIELD_SECTION_BYTES) throw ohttpDecryptionFailed()
            if (!BinaryHttp.validFieldName(name) || !BinaryHttp.validFieldValue(value)) throw ohttpDecryptionFailed()
            fields += String(name, Charsets.US_ASCII) to (Utf8.decode(value) ?: String(value, Charsets.ISO_8859_1))
        }
        if (known) {
            val size = plain.readVarint(endIsZero = true)
            val section = SectionReader(plain.readExact(size, BinaryHttp.MAX_FIELD_SECTION_BYTES))
            while (!section.exhausted) {
                val nameSize = section.varint()
                if (nameSize == 0L) throw ohttpDecryptionFailed()
                val name = section.exact(nameSize)
                add(name, section.exact(section.varint()))
            }
        } else {
            while (true) {
                val nameSize = plain.readVarint(endIsZero = fields.isEmpty())
                if (nameSize == 0L) break
                val name = plain.readExact(nameSize, BinaryHttp.MAX_FIELD_SECTION_BYTES)
                add(name, plain.readExact(plain.readVarint(endIsZero = false), BinaryHttp.MAX_FIELD_SECTION_BYTES))
            }
        }
        return HttpHeaders(fields)
    }

    suspend fun nextBody(): ByteArray? {
        if (done) return null
        if (remaining == 0L) {
            if (known) {
                finish()
                return null
            }
            val size = plain.readVarint(endIsZero = false)
            if (size == 0L) {
                finish()
                return null
            }
            if (size > BinaryHttp.MAX_MESSAGE_BYTES) throw ohttpDecryptionFailed()
            remaining = size
        }
        val piece = plain.readSome(remaining)
        remaining -= piece.size
        received += piece.size
        if (expected >= 0 && received > expected) throw ohttpDecryptionFailed()
        if ((known && remaining == 0L) || (expected >= 0 && received == expected)) {
            if (!known) {
                if (remaining != 0L) throw ohttpDecryptionFailed()
                if (plain.readVarint(endIsZero = false) != 0L) throw ohttpDecryptionFailed()
            }
            // Do not report the final bytes before the end has authenticated.
            finish()
        }
        return piece
    }

    private suspend fun finish() {
        done = true
        if (expected >= 0 && received != expected) throw ohttpDecryptionFailed()
        readFields()
        while (true) {
            val b = plain.readByte()
            if (b < 0) return
            if (b != 0) throw ohttpDecryptionFailed()
        }
    }
}
