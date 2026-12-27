package ai.teemoon.sigstore.shared

/** JSON as Go's `any` holds it, with numbers kept as text. */
internal sealed class JsonValue {
    object Null : JsonValue() {
        override fun toString() = "null"
    }

    data class Bool(val value: Boolean) : JsonValue()

    data class Number(val text: String) : JsonValue()

    data class Str(val value: String) : JsonValue()

    data class Arr(val items: MutableList<JsonValue>) : JsonValue()

    data class Obj(val fields: MutableMap<String, JsonValue>) : JsonValue() {
        operator fun get(name: String): JsonValue? = fields[name]
        operator fun set(name: String, value: JsonValue) {
            fields[name] = value
        }

        fun nonNull(name: String): JsonValue? = fields[name].takeUnless { it === Null }
    }

    val stringOrNull: String? get() = (this as? Str)?.value
    val objectOrNull: Obj? get() = this as? Obj
    val arrayOrNull: Arr? get() = this as? Arr
}

internal object Utf8 {
    fun sequenceLength(b: ByteArray, at: Int, end: Int = b.size): Int {
        val first = b[at].toInt() and 255
        if (first < 0x80) return 1
        val length: Int
        var low = 0x80
        var high = 0xbf
        when (first) {
            in 0xc2..0xdf -> length = 2
            0xe0 -> { length = 3; low = 0xa0 }
            in 0xe1..0xec, 0xee, 0xef -> length = 3
            0xed -> { length = 3; high = 0x9f }
            0xf0 -> { length = 4; low = 0x90 }
            in 0xf1..0xf3 -> length = 4
            0xf4 -> { length = 4; high = 0x8f }
            else -> return 0
        }
        if (at + length > end) return 0
        val second = b[at + 1].toInt() and 255
        if (second < low || second > high) return 0
        for (i in 2 until length) {
            val c = b[at + i].toInt() and 255
            if (c < 0x80 || c > 0xbf) return 0
        }
        return length
    }

    fun isValid(b: ByteArray): Boolean {
        var at = 0
        while (at < b.size) {
            val n = sequenceLength(b, at)
            if (n == 0) return false
            at += n
        }
        return true
    }

    fun codePoint(b: ByteArray, at: Int, length: Int): Int = when (length) {
        1 -> b[at].toInt()
        2 -> ((b[at].toInt() and 0x1f) shl 6) or (b[at + 1].toInt() and 0x3f)
        3 -> ((b[at].toInt() and 0x0f) shl 12) or ((b[at + 1].toInt() and 0x3f) shl 6) or (b[at + 2].toInt() and 0x3f)
        else -> ((b[at].toInt() and 0x07) shl 18) or ((b[at + 1].toInt() and 0x3f) shl 12) or
            ((b[at + 2].toInt() and 0x3f) shl 6) or (b[at + 3].toInt() and 0x3f)
    }

    private val REPLACEMENT = byteArrayOf(0xef.toByte(), 0xbf.toByte(), 0xbd.toByte())

    fun encode(s: String): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE).replaceWith(REPLACEMENT)
        val buffer = encoder.encode(java.nio.CharBuffer.wrap(s))
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    fun decode(b: ByteArray): String? = if (isValid(b)) String(b, Charsets.UTF_8) else null

    fun isGoSpace(codePoint: Int): Boolean = when (codePoint) {
        0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x20, 0x85, 0xa0, 0x1680, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000 -> true
        else -> codePoint in 0x2000..0x200a
    }

    fun isBlank(b: ByteArray): Boolean {
        var at = 0
        while (at < b.size) {
            val n = sequenceLength(b, at)
            if (n == 0 || !isGoSpace(codePoint(b, at, n))) return false
            at += n
        }
        return true
    }

    fun trimGoSpace(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && isGoSpace(s.codePointAt(start))) start += Character.charCount(s.codePointAt(start))
        while (end > start && isGoSpace(s.codePointBefore(end))) end -= Character.charCount(s.codePointBefore(end))
        return s.substring(start, end)
    }

    val byteOrder: Comparator<String> = Comparator { a, b ->
        var i = 0
        var j = 0
        var result = 0
        while (result == 0 && i < a.length && j < b.length) {
            val x = a.codePointAt(i)
            val y = b.codePointAt(j)
            result = x.compareTo(y)
            i += Character.charCount(x)
            j += Character.charCount(y)
        }
        if (result != 0) result else (a.length - i).compareTo(b.length - j)
    }
}

/** Reads and writes JSON as Go's encoding/json does, so re-encoded bytes match those that were signed. */
internal object GoJson {
    const val MAX_DEPTH = 512

    val onRead = ThreadLocal<((bytes: Int) -> Unit)?>()

    fun parse(bytes: ByteArray, coerceInvalidUtf8: Boolean = false): JsonValue? {
        val tree = TreeOutput(bytes)
        return if (readInto(tree, bytes, coerceInvalidUtf8)) tree.result else null
    }

    fun read(bytes: ByteArray): RawJson? {
        val tape = RawJson.Tape(bytes)
        return if (readInto(tape, bytes, coerceInvalidUtf8 = true)) RawJson(tape, 0) else null
    }

    private fun readInto(output: Output, bytes: ByteArray, coerceInvalidUtf8: Boolean): Boolean {
        val parser = Parser(bytes, coerceInvalidUtf8, output)
        return try {
            parser.skipSpace()
            parser.value()
            parser.skipSpace()
            parser.at == bytes.size
        } catch (e: Invalid) {
            false
        }
    }

    fun parseObject(bytes: ByteArray): JsonValue.Obj? = parse(bytes) as? JsonValue.Obj

    fun rawMembers(bytes: ByteArray): List<Pair<String, ByteArray>>? = read(bytes)?.members()?.map { (name, value) -> name to value.bytes() }

    fun rawElements(bytes: ByteArray): List<ByteArray>? = read(bytes)?.elements()?.map { it.bytes() }

    fun encode(value: JsonValue): ByteArray {
        val out = StringBuilder()
        write(value, out)
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    private class Writing(val items: List<JsonValue>?, val keys: List<String>?, val fields: Map<String, JsonValue>?) {
        var written = 0
    }

    // Loop instead of recursing: deep nesting must be writable on a small stack.
    private fun write(value: JsonValue, out: StringBuilder) {
        val writing = ArrayList<Writing>()
        var next: JsonValue? = value
        while (true) {
            val current = next
            next = null
            when (current) {
                null -> {}
                JsonValue.Null -> out.append("null")
                is JsonValue.Bool -> out.append(if (current.value) "true" else "false")
                is JsonValue.Number -> out.append(current.text)
                is JsonValue.Str -> writeString(current.value, out)
                is JsonValue.Arr -> {
                    out.append('[')
                    writing.add(Writing(current.items, null, null))
                }
                is JsonValue.Obj -> {
                    out.append('{')
                    writing.add(Writing(null, current.fields.keys.sortedWith(Utf8.byteOrder), current.fields))
                }
            }
            val top = writing.lastOrNull() ?: return
            val index = top.written
            val keys = top.keys
            if (keys != null) {
                if (index < keys.size) {
                    if (index > 0) out.append(',')
                    writeString(keys[index], out)
                    out.append(':')
                    next = top.fields!!.getValue(keys[index])
                    top.written++
                } else {
                    out.append('}')
                    writing.removeAt(writing.size - 1)
                }
            } else if (index < top.items!!.size) {
                if (index > 0) out.append(',')
                next = top.items[index]
                top.written++
            } else {
                out.append(']')
                writing.removeAt(writing.size - 1)
            }
        }
    }

    private const val HEX = "0123456789abcdef"

    private fun writeString(s: String, out: StringBuilder) {
        out.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\b' -> out.append("\\b")
                c == '\u000c' -> out.append("\\f")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' || c == '<' || c == '>' || c == '&' ->
                    out.append("\\u00").append(HEX[c.code shr 4]).append(HEX[c.code and 15])
                c == '\u2028' -> out.append("\\u2028")
                c == '\u2029' -> out.append("\\u2029")
                c.isSurrogate() -> {
                    if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                        out.append(c).append(s[i + 1])
                        i++
                    } else {
                        out.append("\\ufffd")
                    }
                }
                else -> out.append(c)
            }
            i++
        }
        out.append('"')
    }

    private class Invalid : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    interface Output {
        fun open(isObject: Boolean, start: Int)
        fun close(end: Int)

        fun name(name: String, start: Int, end: Int)
        fun string(value: String, start: Int, end: Int)
        fun number(start: Int, end: Int)

        fun literal(value: JsonValue, start: Int, end: Int)
    }

    class TreeOutput(private val b: ByteArray) : Output {
        private class Open(val value: JsonValue) {
            var key = ""
        }

        private val open = ArrayList<Open>()

        var result: JsonValue? = null
            private set

        private fun put(value: JsonValue) {
            val top = open.lastOrNull()
            when (val container = top?.value) {
                null -> result = value
                is JsonValue.Obj -> container.fields[top.key] = value
                is JsonValue.Arr -> container.items.add(value)
                else -> error("not a container")
            }
        }

        override fun open(isObject: Boolean, start: Int) {
            open.add(Open(if (isObject) JsonValue.Obj(LinkedHashMap()) else JsonValue.Arr(ArrayList())))
        }

        override fun close(end: Int) = put(open.removeAt(open.size - 1).value)

        override fun name(name: String, start: Int, end: Int) {
            open[open.size - 1].key = name
        }

        override fun string(value: String, start: Int, end: Int) = put(JsonValue.Str(value))
        override fun number(start: Int, end: Int) = put(JsonValue.Number(String(b, start, end - start, Charsets.US_ASCII)))
        override fun literal(value: JsonValue, start: Int, end: Int) = put(value)
    }

    private class Parser(private val b: ByteArray, private val coerce: Boolean, private val out: Output) {
        var at = 0

        init {
            onRead.get()?.invoke(b.size)
        }

        private fun fail(): Nothing = throw Invalid()

        fun skipSpace() {
            while (at < b.size) {
                when (b[at].toInt()) {
                    0x20, 0x09, 0x0a, 0x0d -> at++
                    else -> return
                }
            }
        }

        fun value() {
            val open = ArrayList<Boolean>()
            while (true) {
                if (at >= b.size) fail()
                val start = at
                when (b[at].toInt().toChar()) {
                    '{' -> {
                        if (open.size + 1 > MAX_DEPTH) fail()
                        out.open(isObject = true, start)
                        at++
                        skipSpace()
                        if (at < b.size && b[at].toInt() == '}'.code) {
                            at++
                            out.close(at)
                        } else {
                            open.add(true)
                            key()
                            continue
                        }
                    }
                    '[' -> {
                        if (open.size + 1 > MAX_DEPTH) fail()
                        out.open(isObject = false, start)
                        at++
                        skipSpace()
                        if (at < b.size && b[at].toInt() == ']'.code) {
                            at++
                            out.close(at)
                        } else {
                            open.add(false)
                            continue
                        }
                    }
                    '"' -> {
                        val text = string()
                        out.string(text, start, at)
                    }
                    't' -> literal("true", JsonValue.Bool(true))
                    'f' -> literal("false", JsonValue.Bool(false))
                    'n' -> literal("null", JsonValue.Null)
                    else -> {
                        number()
                        out.number(start, at)
                    }
                }
                while (true) {
                    if (open.isEmpty()) return
                    val isObject = open[open.size - 1]
                    skipSpace()
                    if (at >= b.size) fail()
                    val c = b[at].toInt().toChar()
                    if (c == ',') {
                        at++
                        if (isObject) key() else skipSpace()
                        break
                    } else if (c == (if (isObject) '}' else ']')) {
                        at++
                        open.removeAt(open.size - 1)
                        out.close(at)
                    } else {
                        fail()
                    }
                }
            }
        }

        private fun key() {
            skipSpace()
            if (at >= b.size || b[at].toInt() != '"'.code) fail()
            val start = at
            val key = string()
            out.name(key, start, at)
            skipSpace()
            if (at >= b.size || b[at].toInt() != ':'.code) fail()
            at++
            skipSpace()
        }

        private fun literal(text: String, value: JsonValue) {
            if (at + text.length > b.size) fail()
            for (i in text.indices) if (b[at + i].toInt() != text[i].code) fail()
            at += text.length
            out.literal(value, at - text.length, at)
        }

        private fun digits(): Int {
            val start = at
            while (at < b.size && b[at].toInt() in 0x30..0x39) at++
            return at - start
        }

        private fun number() {
            if (at < b.size && b[at].toInt() == '-'.code) at++
            if (at >= b.size) fail()
            if (b[at].toInt() == '0'.code) {
                at++
            } else if (digits() == 0) {
                fail()
            }
            if (at < b.size && b[at].toInt() == '.'.code) {
                at++
                if (digits() == 0) fail()
            }
            if (at < b.size && (b[at].toInt() == 'e'.code || b[at].toInt() == 'E'.code)) {
                at++
                if (at < b.size && (b[at].toInt() == '+'.code || b[at].toInt() == '-'.code)) at++
                if (digits() == 0) fail()
            }
        }

        private fun hex4(): Int {
            if (at + 4 > b.size) fail()
            var v = 0
            for (i in 0 until 4) {
                val c = b[at + i].toInt()
                val d = when (c) {
                    in 0x30..0x39 -> c - 0x30
                    in 0x61..0x66 -> c - 0x61 + 10
                    in 0x41..0x46 -> c - 0x41 + 10
                    else -> fail()
                }
                v = (v shl 4) or d
            }
            at += 4
            return v
        }

        private fun string(): String {
            at++
            val out = StringBuilder()
            while (true) {
                if (at >= b.size) fail()
                val c = b[at].toInt() and 255
                when {
                    c == '"'.code -> {
                        at++
                        return out.toString()
                    }
                    c < 0x20 -> fail()
                    c == '\\'.code -> {
                        at++
                        if (at >= b.size) fail()
                        val e = b[at].toInt().toChar()
                        at++
                        when (e) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                val unit = hex4()
                                if (unit in 0xd800..0xdfff) {
                                    // An unpaired surrogate becomes U+FFFD, as in Go.
                                    var paired = false
                                    if (unit < 0xdc00 && at + 6 <= b.size && b[at].toInt() == '\\'.code && b[at + 1].toInt() == 'u'.code) {
                                        val saved = at
                                        at += 2
                                        val low = try { hex4() } catch (e: Invalid) { -1 }
                                        if (low in 0xdc00..0xdfff) {
                                            out.append(unit.toChar()).append(low.toChar())
                                            paired = true
                                        } else {
                                            at = saved
                                        }
                                    }
                                    if (!paired) out.append('\ufffd')
                                } else {
                                    out.append(unit.toChar())
                                }
                            }
                            else -> fail()
                        }
                    }
                    c < 0x80 -> {
                        val start = at
                        do at++ while (at < b.size && b[at] >= 0x20 && b[at].toInt() != '"'.code && b[at].toInt() != '\\'.code)
                        out.append(String(b, start, at - start, Charsets.US_ASCII))
                    }
                    else -> {
                        val n = Utf8.sequenceLength(b, at)
                        if (n == 0) {
                            if (!coerce) fail()
                            out.append('\ufffd')
                            at++
                        } else {
                            out.appendCodePoint(Utf8.codePoint(b, at, n))
                            at += n
                        }
                    }
                }
            }
        }
    }
}
