// Ported from nearai/inference-sdk go/stream.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.json.Utf8
import java.io.ByteArrayOutputStream

/** Preserves exact record separators, including lone CR and split CRLF. */
internal object Sse {
    class Fields(val data: String, val event: String, val hasEvent: Boolean)

    private inline fun forEachLine(record: String, line: (start: Int, end: Int, endingEnd: Int) -> Unit) {
        var at = 0
        while (true) {
            var end = at
            while (end < record.length && record[end] != '\r' && record[end] != '\n') end++
            var endingEnd = end
            if (end < record.length) {
                endingEnd = end + 1
                if (record[end] == '\r' && endingEnd < record.length && record[endingEnd] == '\n') endingEnd++
            }
            line(at, end, endingEnd)
            if (end == record.length) return
            at = endingEnd
        }
    }

    private fun isField(record: String, start: Int, end: Int, name: String): Boolean =
        end - start == name.length && record.startsWith(name, start)

    private fun hasPrefix(record: String, start: Int, end: Int, prefix: String): Boolean =
        end - start >= prefix.length && record.startsWith(prefix, start)

    private fun isDataLine(record: String, start: Int, end: Int) =
        isField(record, start, end, "data") || hasPrefix(record, start, end, "data:")

    private fun value(record: String, start: Int, end: Int, prefixLength: Int): String {
        var from = start + prefixLength
        if (from < end && record[from] == ' ') from++
        return record.substring(from, end)
    }

    fun fields(record: String): Fields {
        val data = StringBuilder()
        var hasData = false
        var event = ""
        var hasEvent = false
        forEachLine(record) { start, end, _ ->
            when {
                isDataLine(record, start, end) -> {
                    if (hasData) data.append('\n')
                    hasData = true
                    if (end - start > 4) {
                        var from = start + 5
                        if (from < end && record[from] == ' ') from++
                        data.append(record, from, end)
                    }
                }
                isField(record, start, end, "event") -> {
                    event = ""
                    hasEvent = true
                }
                hasPrefix(record, start, end, "event:") -> {
                    event = value(record, start, end, 6)
                    hasEvent = true
                }
            }
        }
        return Fields(data.toString(), event, hasEvent)
    }

    fun hasDataLine(record: String): Boolean {
        forEachLine(record) { start, end, _ -> if (isDataLine(record, start, end)) return true }
        return false
    }

    /** Keeps controls and line endings, and puts the new JSON in the final data line. */
    fun replaceData(record: String, encoded: String): String {
        var last = -1
        forEachLine(record) { start, end, _ -> if (isDataLine(record, start, end)) last = start }
        val out = StringBuilder(record.length + encoded.length + 6)
        forEachLine(record) { start, end, endingEnd ->
            if (isDataLine(record, start, end)) {
                if (start == last) out.append("data: ").append(encoded).append(record, end, endingEnd)
            } else {
                out.append(record, start, endingEnd)
            }
        }
        return out.toString()
    }
}

internal class SseDecryptCore(
    private val decrypt: (ByteArray) -> ByteArray?,
    private val finish: (() -> Unit)?,
    private val strictTail: Boolean,
    private val maxRecordBytes: Int = DEFAULT_MAX_RECORD_BYTES,
    private val terminal: (() -> Boolean)? = null,
) {
    private enum class Mode { RECORDS, STRICT_TAIL, DISCARD_TAIL, PASS_TAIL, ENDED }

    private var mode = Mode.RECORDS
    private val raw = ByteArrayOutputStream()
    private var lineBytes = 0
    private var pendingCr = false
    private var started = false
    private var held: ByteArray? = null
    private var tailCarry = ByteArray(0)
    private var failure: Exception? = null

    fun throwIfFailed() {
        failure?.let { throw it }
    }

    private fun failed(e: Exception, out: List<ByteArray>) {
        mode = Mode.ENDED
        failure = e
        if (out.isEmpty()) throw e
    }

    fun feed(chunk: ByteArray): List<ByteArray> {
        throwIfFailed()
        val out = ArrayList<ByteArray>()
        try {
            var at = 0
            while (at < chunk.size) {
                when (mode) {
                    Mode.ENDED -> throw IllegalStateException("the stream has ended")
                    Mode.PASS_TAIL -> {
                        out.add(chunk.copyOfRange(at, chunk.size))
                        at = chunk.size
                    }
                    Mode.STRICT_TAIL -> {
                        strictTail(chunk.copyOfRange(at, chunk.size))
                        at = chunk.size
                    }
                    Mode.DISCARD_TAIL -> at = chunk.size
                    Mode.RECORDS -> {
                        val b = chunk[at]
                        if (pendingCr) {
                            pendingCr = false
                            if (b == LF) {
                                raw.write(b.toInt())
                                at++
                                lineEnd(out)
                                continue
                            }
                            lineEnd(out)
                            if (mode != Mode.RECORDS) continue
                        }
                        at++
                        if (raw.size() >= maxRecordBytes) throw failure(ErrorCode.API_BODY_TOO_LARGE)
                        raw.write(b.toInt())
                        when (b) {
                            CR -> pendingCr = true
                            LF -> lineEnd(out)
                            else -> lineBytes++
                        }
                    }
                }
            }
        } catch (e: Exception) {
            failed(e, out)
        } catch (e: Error) {
            mode = Mode.ENDED
            throw e
        }
        return out
    }

    fun end(): List<ByteArray> {
        throwIfFailed()
        val out = ArrayList<ByteArray>()
        try {
            if (mode == Mode.RECORDS) {
                if (pendingCr) {
                    pendingCr = false
                    lineEnd(out)
                }
                if (mode == Mode.RECORDS && raw.size() > 0) record(out)
            }
            when (mode) {
                Mode.RECORDS -> finish?.invoke()
                Mode.STRICT_TAIL -> {
                    if (tailCarry.isNotEmpty()) throw decryptionFailed()
                    finish?.invoke()
                    held?.let(out::add)
                    held = null
                }
                Mode.DISCARD_TAIL -> {
                    // Capture the entire body before returning the last event.
                    finish?.invoke()
                    held?.let { if (it.isNotEmpty()) out.add(it) }
                    held = null
                }
                Mode.PASS_TAIL -> {}
                Mode.ENDED -> throw IllegalStateException("the stream has ended")
            }
            mode = Mode.ENDED
        } catch (e: Exception) {
            failed(e, out)
        } catch (e: Error) {
            mode = Mode.ENDED
            throw e
        }
        return out
    }

    private fun lineEnd(out: MutableList<ByteArray>) {
        if (lineBytes == 0) record(out) else lineBytes = 0
    }

    private fun record(out: MutableList<ByteArray>) {
        var record = raw.toByteArray()
        raw.reset()
        lineBytes = 0
        if (!Utf8.isValid(record)) throw failure(ErrorCode.API_INVALID_RESPONSE)
        if (!started) {
            started = true
            if (record.size >= 3 && record[0] == 0xef.toByte() && record[1] == 0xbb.toByte() && record[2] == 0xbf.toByte()) {
                record = record.copyOfRange(3, record.size)
            }
        }
        val done = Sse.fields(String(record, Charsets.UTF_8)).data == "[DONE]"
        val result = decrypt(record)
        if (done || terminal?.invoke() == true) {
            if (strictTail) {
                held = result
                mode = Mode.STRICT_TAIL
            } else if (finish != null) {
                held = result
                mode = Mode.DISCARD_TAIL
            } else {
                if (result != null && result.isNotEmpty()) out.add(result)
                mode = Mode.PASS_TAIL
            }
        } else if (result != null && result.isNotEmpty()) {
            out.add(result)
        }
    }

    private fun strictTail(chunk: ByteArray) {
        val bytes = if (tailCarry.isEmpty()) chunk else tailCarry + chunk
        var at = 0
        while (at < bytes.size) {
            val n = Utf8.sequenceLength(bytes, at)
            if (n == 0) {
                // The next chunk may complete this character.
                if (bytes.size - at < 4 && couldContinue(bytes, at)) break
                throw decryptionFailed()
            }
            if (!Utf8.isGoSpace(Utf8.codePoint(bytes, at, n))) throw decryptionFailed()
            at += n
        }
        tailCarry = bytes.copyOfRange(at, bytes.size)
    }

    private fun couldContinue(b: ByteArray, at: Int): Boolean {
        val lead = b[at].toInt() and 255
        val length = when (lead) {
            0xc2 -> 2
            0xe1, 0xe2, 0xe3 -> 3
            else -> return false
        }
        if (b.size - at >= length) return false
        for (i in at + 1 until b.size) {
            val c = b[i].toInt() and 255
            if (c < 0x80 || c > 0xbf) return false
        }
        return true
    }

    companion object {
        const val DEFAULT_MAX_RECORD_BYTES = 16 shl 20
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()
    }
}
