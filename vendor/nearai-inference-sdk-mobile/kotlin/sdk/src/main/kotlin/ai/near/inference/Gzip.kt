package ai.near.inference

import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Decodes every member and checks each CRC and length. */
internal object Gzip {
    class TooLarge : Exception("the decoded body is past its limit")

    class Invalid(message: String) : Exception(message)

    fun looksLikeGzip(body: ByteArray): Boolean = body.size >= 3 && body[0] == 0x1f.toByte() && body[1] == 0x8b.toByte() && body[2].toInt() == 8

    fun decode(body: ByteArray, limit: Int): ByteArray {
        var out = ByteArray(minOf(limit, maxOf(1024, body.size * 4)))
        var size = 0
        var at = 0
        do {
            if (body.size - at < 10 || body[at] != 0x1f.toByte() || body[at + 1] != 0x8b.toByte() || body[at + 2].toInt() != 8) throw Invalid("not a gzip header")
            val flags = body[at + 3].toInt() and 0xff
            if (flags and 0xe0 != 0) throw Invalid("reserved header flags")
            val headerStart = at
            at += 10
            if (flags and 4 != 0) {
                if (body.size - at < 2) throw Invalid("the header ends early")
                val length = (body[at].toInt() and 0xff) or ((body[at + 1].toInt() and 0xff) shl 8)
                at += 2
                if (body.size - at < length) throw Invalid("the header ends early")
                at += length
            }
            for (flag in intArrayOf(8, 16)) {
                if (flags and flag == 0) continue
                while (true) {
                    if (at >= body.size) throw Invalid("the header ends early")
                    if (body[at++].toInt() == 0) break
                }
            }
            if (flags and 2 != 0) {
                if (body.size - at < 2) throw Invalid("the header ends early")
                val crc = CRC32().apply { update(body, headerStart, at - headerStart) }.value.toInt() and 0xffff
                if (crc != ((body[at].toInt() and 0xff) or ((body[at + 1].toInt() and 0xff) shl 8))) throw Invalid("the header's checksum is wrong")
                at += 2
            }
            val inflater = Inflater(true)
            val crc = CRC32()
            var memberSize = 0L
            try {
                inflater.setInput(body, at, body.size - at)
                while (!inflater.finished()) {
                    if (size == out.size) {
                        if (size >= limit) {
                            val probe = ByteArray(1)
                            if (inflater.inflate(probe) > 0) throw TooLarge()
                            if (inflater.finished()) break
                            throw Invalid("the stream ends early")
                        }
                        out = out.copyOf(minOf(limit.toLong(), maxOf(out.size.toLong() * 2, 1024L)).toInt())
                    }
                    val n = inflater.inflate(out, size, out.size - size)
                    if (n == 0 && !inflater.finished()) {
                        if (inflater.needsInput() || inflater.needsDictionary()) throw Invalid("the stream ends early")
                    }
                    crc.update(out, size, n)
                    size += n
                    memberSize += n
                }
                at = body.size - inflater.remaining
            } catch (e: DataFormatException) {
                throw Invalid(e.message ?: "invalid deflate data")
            } finally {
                inflater.end()
            }
            if (body.size - at < 8) throw Invalid("the trailer ends early")
            fun le32(i: Int): Long = (0 until 4).fold(0L) { v, k -> v or ((body[i + k].toLong() and 0xff) shl (8 * k)) }
            if (le32(at) != crc.value) throw Invalid("the data's checksum is wrong")
            if (le32(at + 4) != (memberSize and 0xffff_ffffL)) throw Invalid("the data's length is wrong")
            at += 8
        } while (at < body.size)
        return out.copyOf(size)
    }
}
