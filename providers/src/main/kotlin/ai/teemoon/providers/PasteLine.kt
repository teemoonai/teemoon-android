// ports: teemoon/Providers/PasteLine.swift @ iOS port pending (1.2.2)
package ai.teemoon.providers

/**
 * One pasted line made ready to read: an Asian keyboard's punctuation as ASCII, and what has no width taken out.
 * Never close a gap inside a key: a hidden character with a key's characters on both sides stays, and so does a look-alike letter,
 * and [isBroken] says that this is no key. Offsets are UTF-16 units.
 */
class PasteLine(line: String) {
    /** The line without its hidden characters, except [HIDDEN_INSIDE]. */
    val plain: String
    /** [plain] with its punctuation and spaces as ASCII, unit for unit: a range in one is that range in the other. */
    val folded: String

    init {
        if (line.all { it.code < 0x80 }) { plain = line; folded = line }   // nearly every line of a dump
        else {
            val kept = StringBuilder(line.length)
            var i = 0
            while (i < line.length) {
                if (!isHidden(line[i])) { kept.append(line[i]); i += 1; continue }
                while (i < line.length && isHidden(line[i])) i += 1
                if (kept.isNotEmpty() && i < line.length && joins(kept.last()) && joins(line[i])) kept.append(HIDDEN_INSIDE)
            }
            plain = kept.toString()
            folded = String(CharArray(plain.length) { ascii[plain[it]] ?: plain[it] })
        }
    }

    /**
     * Whether the word at [range] is only part of what was one key: a hidden character, a look-alike letter or a non-breaking
     * space is in it. Never use such a word, and never join its parts.
     */
    fun isBroken(range: IntRange): Boolean {
        val end = range.last + 1
        return touches(range.first - 1, -1) || touches(end, 1) || goesOnAfterSpace(end)
    }

    /**
     * A hidden character; one look-alike letter; or several with key characters behind them. A whole word of that script
     * (ключsk-…) is only a neighbour.
     */
    private fun touches(start: Int, step: Int): Boolean {
        val first = plain.getOrNull(start) ?: return false
        if (first == HIDDEN_INSIDE) return true
        var i = start
        while (plain.getOrNull(i)?.let(::isLookAlike) == true) i += step
        val letters = kotlin.math.abs(i - start)
        return letters == 1 || (letters > 1 && plain.getOrNull(i)?.let(::isKeyUnit) == true)
    }

    /** A non-breaking space, then more key: a word with a digit or a capital after a small letter, that starts no key and names no value. */
    private fun goesOnAfterSpace(end: Int): Boolean {
        val space = plain.getOrNull(end)
        if (space != '\u00A0' && space != '\u202F' && space != '\u2007') return false
        var i = end + 1
        while (plain.getOrNull(i)?.let(::isKeyUnit) == true) i += 1
        val next = plain.substring(end + 1, i)
        val hasInnerCapital = next.zipWithNext().any { (a, b) -> a in 'a'..'z' && b in 'A'..'Z' }
        if (!(next.any { it in '0'..'9' } || hasInnerCapital) || KeyPrefix.guess(next) != null) return false
        while (folded.getOrNull(i) == ' ') i += 1
        val after = folded.getOrNull(i)
        return after != ':' && after != '='
    }

    companion object {
        /** Stands for hidden characters inside a word. Never U+200B: iOS's CharacterSet calls that whitespace, and a word would end there. */
        const val HIDDEN_INSIDE = '\u2060'

        /** No width: joiners, direction marks, soft hyphen, byte order mark, variation selectors. */
        private fun isHidden(c: Char): Boolean = when (c.code) {
            0x00AD, 0x034F, 0x061C, 0x180E, in 0x200B..0x200F, in 0x202A..0x202E, in 0x2060..0x206F, in 0xFE00..0xFE0F, 0xFEFF -> true
            else -> false
        }

        /** Part of a key or of an address. */
        private fun joins(c: Char): Boolean = isKeyUnit(c) || c == '.' || c == '/' || c == '@' || c == '%'

        fun isKeyUnit(c: Char): Boolean = c.isKeyAlnum() || c == '-' || c == '_'

        private val ascii: Map<Char, Char> = buildMap {
            fun to(target: Char, vararg from: Int) = from.forEach { put(it.toChar(), target) }
            to('"', 0x201C, 0x201D, 0x201E, 0x300C, 0x300D, 0x300E, 0x300F, 0xFF02, 0xFF62, 0xFF63)
            to('\'', 0x2018, 0x2019, 0x201A, 0xFF07)
            to(':', 0xFF1A); to('=', 0xFF1D); to(';', 0xFF1B); to('}', 0xFF5D)
            to(',', 0xFF0C, 0x3001, 0xFF64)
            to(' ', 0x00A0, 0x1680, 0x202F, 0x205F, 0x3000)
            for (space in 0x2000..0x200A) to(' ', space)
        }

        /**
         * A letter of a script that shares its shapes with ASCII: Latin, Greek, Cyrillic, Armenian, full-width, an accent.
         * Any other script's letter ends a word.
         */
        fun isLookAlike(c: Char): Boolean = when (c.code) {
            in 0x00C0..0x00D6, in 0x00D8..0x00F6, in 0x00F8..0x02AF, in 0x0300..0x036F, in 0x0370..0x058F, in 0x1E00..0x1FFF,
            0x212A, 0x212B, 0xFF0D, in 0xFF10..0xFF19, in 0xFF21..0xFF3A, 0xFF3F, in 0xFF41..0xFF5A -> true
            else -> false
        }
    }
}
