// Android-only so far: BraveAnswersFormat.cleanSaved's question, for the iPhone to take with conformance/vendor/bravesplit.json.
package ai.teemoon.inference

/** Whether a place in a Markdown text is inside code: a ``` or ~~~ fence, an indented block, or an inline span. */
internal object MarkdownCode {

    /** [before]: the text up to the place; [after]: what follows it, where an inline span would have to close. */
    fun holds(before: CharSequence, after: String): Boolean {
        val lines = before.split('\n')
        val fence = openFence(lines)
        return fence || indented(lines) || inSpan(lines, after)
    }

    private fun mark(line: String): Pair<Char, Int>? {
        val c = line.firstOrNull()?.takeIf { it == '`' || it == '~' } ?: return null
        return line.takeWhile { it == c }.length.takeIf { it >= 3 }?.let { c to it }
    }
    /** The line without what a quote or a list puts before a fence. */
    private fun content(line: String): String {
        val s = line.trimStart(' ', '\t', '>')
        return listOffset(s)?.let { s.drop(it).trimStart(' ', '\t', '>') } ?: s
    }
    private fun openFence(lines: List<String>): Boolean {
        var open: Pair<Char, Int>? = null
        for (line in lines.dropLast(1)) {
            val was = open
            if (was == null) { val s = content(line); open = mark(s)?.takeIf { it.first == '~' || '`' !in s.drop(it.second) } }
            else { val s = line.trimStart(' ', '\t', '>'); val m = mark(s); if (m != null && m.first == was.first && m.second >= was.second && s.drop(m.second).isBlank()) open = null }
        }
        return open != null
    }

    private fun indent(line: String): Int { var n = 0; for (c in line) when (c) { ' ' -> n++; '\t' -> n += 4 - n % 4; else -> return n }; return n }
    /** How far in a list item's text starts ("- " 2, "12. " 4); null when the line is none. */
    private fun listOffset(line: String): Int? {
        val at = indent(line); val s = line.trimStart(' ', '\t'); val digits = s.takeWhile { it in '0'..'9' }.length
        val mark = if (digits in 1..9 && s.getOrNull(digits).let { it == '.' || it == ')' }) digits + 1 else if (s.firstOrNull().let { it == '-' || it == '*' || it == '+' }) 1 else return null
        return if (s.getOrNull(mark) == ' ' || s.getOrNull(mark) == '\t') at + mark + 1 else null
    }
    /** Four in from the text around it, behind a blank line: four in under a list item is that item's own text. */
    private fun indented(lines: List<String>): Boolean {
        val at = indent(lines.last()); if (at < 4) return false
        var base = 0
        for (line in lines.dropLast(1).asReversed()) {
            if (line.isBlank()) continue
            val item = listOffset(line)
            if (item != null && item <= at) { base = item; break }
            if (indent(line) == 0) break
        }
        if (at - base < 4) return false
        val above = lines.dropLast(1).asReversed().dropWhile { it.isNotBlank() && indent(it) >= base + 4 }
        return above.isEmpty() || above.first().isBlank()
    }

    /** A run of backticks opens a span only when a run of the same length closes it in the same paragraph. */
    private fun inSpan(lines: List<String>, after: String): Boolean {
        val head = lines.takeLastWhile { it.isNotBlank() }.joinToString("\n").let { if (lines.last().isBlank()) lines.last() else it }
        val rest = after.split('\n').let { l -> l.take(1) + l.drop(1).takeWhile { it.isNotBlank() } }.joinToString("\n")
        var i = 0
        while (i < head.length) {
            if (head[i] == '\\') { i += 2; continue }
            if (head[i] != '`') { i++; continue }
            val run = run(head, i); val close = closing(head, i + run, run)
            if (close != null) { i = close + run; continue }
            if (closing(rest, 0, run) != null) return true
            i += run
        }
        return false
    }
    private fun run(s: String, from: Int): Int { var n = from; while (n < s.length && s[n] == '`') n++; return n - from }
    private fun closing(s: String, from: Int, length: Int): Int? {
        var i = from
        while (i < s.length) { if (s[i] != '`') { i++; continue }; val n = run(s, i); if (n == length) return i; i += n }
        return null
    }
}
