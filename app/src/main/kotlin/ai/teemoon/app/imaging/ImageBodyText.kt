package ai.teemoon.app.imaging

import java.util.Base64

/**
 * IMAGES.md §4, the last-request view: each image reads `image · jpeg · 412 KB · 1536×2048` — never its base64, on screen or in the
 * copied text, whichever request shape held it (a data address, or a source block's bare data) and wherever an answer or an error
 * quotes it (2026-12-25): in the standard or the URL-safe alphabet, wrapped into lines, and escaped once or several times over. One
 * pass, whatever the text. Only the image's header is read, by hand; a size that isn't in it is left out.
 */
object ImageBodyText {
    private const val MARK = ";base64,"
    /** How far before [MARK] an address may begin. */
    private const val ADDRESS = 100
    /** Shorter than any photo: a bare run under this is left as it is. */
    private const val BARE_MIN = 60
    /** The shortest line a photo is wrapped at. */
    private const val WRAP_MIN = 40
    /** A photo's first bytes this far into a run of base64 still begin it: something was put right before them. */
    private const val INTO_RUN = 64
    /** As many backslashes in a row as an escaped escape can have. */
    private const val ESCAPES = 64
    /** Enough base64 to reach the size in a photo's header. */
    private const val HEAD = 88_000

    fun summarize(body: String): String {
        val out = StringBuilder(); var done = 0; var i = 0; var began = 0
        while (i < body.length) {
            val c = body[i]
            val from: Int; val type: String; val photo: Base64Run
            if (c == ';' && body.startsWith(MARK, i, ignoreCase = true)) {
                val address = address(body, i, done)
                if (address == null) { i += MARK.length; began = i; continue }
                from = address.first; type = address.second
                photo = Base64Run(body, i + MARK.length, isAddress = true)
                if (photo.count == 0L) { i += MARK.length; began = i; continue }
            } else {
                if (!isBase64(c)) { i++; began = i; continue }
                val named = if (i - began <= INTO_RUN) bare(body, i) else null
                if (named == null) { i++; continue }
                type = named
                photo = Base64Run(body, i, isAddress = false)
                if (photo.count < BARE_MIN) { i++; continue }
                var start = i; while (start > done && i - start < ESCAPES && body[start - 1] == '\\' && c == '/') start--
                from = start
            }
            val (w, h) = runCatching { Base64.getDecoder().decode(photo.head.substring(0, photo.head.length / 4 * 4)) }.getOrNull()?.let(::size) ?: (0 to 0)
            out.append(body, done, from).append(ImageCopy.requestLine(type, (photo.count * 3L / 4).toInt(), w, h))
            done = photo.end; i = done; began = done
        }
        return if (done == 0) body else out.append(body, done, body.length).toString()
    }

    /** Where the data address before the [MARK] at [at] begins, and its type; null when it isn't an image's. */
    private fun address(body: String, at: Int, done: Int): Pair<Int, String>? {
        val from = body.substring(maxOf(done, at - ADDRESS), at).lowercase()
        val data = from.lastIndexOf("data:image").takeIf { it >= 0 } ?: return null
        val type = from.substring(data + 10).trimStart('\\').takeIf { it.startsWith("/") }?.drop(1) ?: return null
        if (type.any { it <= ' ' || it > '~' || it == '"' || it == ',' }) return null
        return at - (from.length - data) to type.substringBefore(';')
    }

    /** The type of the photo whose first bytes stand at [i]. */
    private fun bare(body: String, i: Int): String? = when (body[i]) {
        '/', '_' -> if (body.startsWith("9j", i + 1)) pastEscapes(body, i + 3).let { if (it < body.length && (body[it] == '/' || body[it] == '_')) "jpeg" else null } else null
        'i' -> if (body.startsWith("iVBORw0KGgo", i)) "png" else null
        'U' -> if (body.startsWith("UklGR", i)) "webp" else null
        'R' -> if (body.startsWith("R0lGOD", i)) "gif" else null
        else -> null
    }

    private fun isBase64(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '=' || c == '-' || c == '_'

    private fun pastEscapes(body: String, from: Int): Int { var i = from; while (i < body.length && i - from < ESCAPES && body[i] == '\\') i++; return i }

    /** The base64 from [from] on, over its escapes and its line ends. [count]: its letters without the padding; [head]: the first of them, in the standard alphabet. */
    private class Base64Run(private val body: String, from: Int, isAddress: Boolean) {
        var count = 0L; private set
        var end = from; private set
        val head = StringBuilder()

        init {
            var line = lineFrom(if (isAddress) pastLineEnds(from) else from, Int.MAX_VALUE)
            take(line)
            var width = 0
            while (line.letters >= WRAP_MIN) {
                val next = pastLineEnds(line.end); if (next == line.end) break
                // the first line can be the shorter one, for what stood before it
                val more = lineFrom(next, if (width > 0) width else line.letters + ADDRESS)
                if (more.letters == 0 || more.isLonger) break
                val isWhole = if (width > 0) more.letters == width else more.letters >= line.letters
                if (!isWhole && !(more.closes && !more.isWord)) break
                take(more)
                if (!isWhole) break
                width = more.letters; line = more
            }
        }

        private inner class Line(val from: Int, val end: Int, val letters: Int, val isLonger: Boolean, val isWord: Boolean) {
            /** What ends a last, shorter line: not the next word of a sentence. */
            val closes: Boolean get() = end == body.length || body[end] in "\n\r\"'\\<)}],`…"
        }

        private fun take(line: Line) {
            var i = line.from
            while (i < line.end) {
                val (c, next) = letter(i); i = next
                if (c == '=') continue
                count++; if (head.length < HEAD) head.append(when (c) { '-' -> '+'; '_' -> '/'; else -> c })
            }
            end = line.end
        }

        private fun lineFrom(from: Int, most: Int): Line {
            var i = from; var letters = 0; var isWord = true
            while (i < body.length) {
                val (c, next) = letter(i); if (next == i) break
                if (letters == most) return Line(from, i, letters, true, isWord)
                if (c !in 'a'..'z') isWord = false
                letters++; i = next
            }
            return Line(from, i, letters, false, isWord)
        }

        /** The base64 letter at [i], escaped or not, and where the next one begins; [i] itself when there is none. */
        private fun letter(i: Int): Pair<Char, Int> {
            if (isBase64(body[i])) return body[i] to i + 1
            if (body[i] != '\\') return ' ' to i
            val j = pastEscapes(body, i)
            if (body.startsWith("/", j)) return '/' to j + 1
            if (body.startsWith("u00", j) && j + 5 <= body.length) when (body.substring(j + 3, j + 5).lowercase()) { "2b" -> return '+' to j + 5; "2f" -> return '/' to j + 5; "3d" -> return '=' to j + 5 }
            return ' ' to i
        }

        /** Past the line ends at [from], real or written out as `\n`, and the indent of the next line. */
        private fun pastLineEnds(from: Int): Int {
            var i = from; var ended = false
            while (i < body.length && i - from < ADDRESS) {
                val c = body[i]
                if (c == '\n' || c == '\r') { ended = true; i++; continue }
                if (ended && (c == ' ' || c == '\t')) { i++; continue }
                val j = pastEscapes(body, i)
                if (j == i || j >= body.length || (body[j] != 'n' && body[j] != 'r')) break
                ended = true; i = j + 1
            }
            return if (ended) i else from
        }
    }

    /** Width and height from a PNG's IHDR or a JPEG's SOF marker; null when neither is found. */
    internal fun size(b: ByteArray): Pair<Int, Int>? {
        fun u16(i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)
        if (b.size >= 24 && ImageFormat.sniff(b) == ImageFormat.PNG) return u32(16) to u32(20)
        if (ImageFormat.sniff(b) != ImageFormat.JPEG) return null
        var i = 2
        while (i + 9 < b.size) {
            if (b[i] != 0xFF.toByte()) return null
            val marker = b[i + 1].toInt() and 0xFF
            if (marker in 0xC0..0xC3) return u16(i + 7) to u16(i + 5)
            if (marker == 0xD9 || marker == 0xDA) return null
            i += 2 + u16(i + 2)
        }
        return null
    }
}
