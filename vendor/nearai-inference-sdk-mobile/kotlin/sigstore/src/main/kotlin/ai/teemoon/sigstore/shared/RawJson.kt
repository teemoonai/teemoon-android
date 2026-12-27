package ai.teemoon.sigstore.shared

/** A parsed value that keeps its exact bytes. */
internal class RawJson(private val tape: Tape, private val node: Int) {
    class Tape(val text: ByteArray) : GoJson.Output {
        private var numbers = IntArray(3 * 64)
        private var size = 0
        private val strings = ArrayList<String>()

        private val open = ArrayList<Int>()

        fun start(node: Int): Int = numbers[3 * node]
        fun end(node: Int): Int = numbers[3 * node + 1]
        private fun link(node: Int): Int = numbers[3 * node + 2]
        private fun isName(node: Int): Boolean = first(node) == '"' && link(node) < 0
        fun string(node: Int): String = strings[if (isName(node)) -1 - link(node) else link(node)]

        fun next(node: Int): Int = if (isContainer(node)) link(node) else node + 1

        fun first(node: Int): Char = text[start(node)].toInt().toChar()
        fun isContainer(node: Int): Boolean = first(node) == '{' || first(node) == '['

        private fun add(start: Int, end: Int, link: Int) {
            if (3 * size == numbers.size) numbers = numbers.copyOf(numbers.size * 2)
            numbers[3 * size] = start
            numbers[3 * size + 1] = end
            numbers[3 * size + 2] = link
            size++
        }

        override fun open(isObject: Boolean, start: Int) {
            open.add(size)
            add(start, 0, 0)
        }

        override fun close(end: Int) {
            val node = open.removeAt(open.size - 1)
            numbers[3 * node + 1] = end
            numbers[3 * node + 2] = size
        }

        override fun string(value: String, start: Int, end: Int) {
            add(start, end, strings.size)
            strings.add(value)
        }

        override fun name(name: String, start: Int, end: Int) {
            add(start, end, -1 - strings.size)
            strings.add(name)
        }

        override fun number(start: Int, end: Int) = add(start, end, 0)
        override fun literal(value: JsonValue, start: Int, end: Int) = add(start, end, 0)

        fun replay(node: Int, output: GoJson.Output) {
            val inside = ArrayList<Int>()
            val last = next(node)
            var at = node
            while (true) {
                while (inside.isNotEmpty() && next(inside[inside.size - 1]) == at) output.close(end(inside.removeAt(inside.size - 1)))
                if (at == last) return
                when (first(at)) {
                    '{', '[' -> {
                        output.open(first(at) == '{', start(at))
                        inside.add(at)
                    }
                    '"' -> if (isName(at)) output.name(string(at), start(at), end(at)) else output.string(string(at), start(at), end(at))
                    't' -> output.literal(JsonValue.Bool(true), start(at), end(at))
                    'f' -> output.literal(JsonValue.Bool(false), start(at), end(at))
                    'n' -> output.literal(JsonValue.Null, start(at), end(at))
                    else -> output.number(start(at), end(at))
                }
                at++
            }
        }
    }

    private val first: Char get() = tape.first(node)

    fun bytes(): ByteArray = tape.text.copyOfRange(tape.start(node), tape.end(node))

    fun value(): JsonValue {
        val tree = GoJson.TreeOutput(tape.text)
        tape.replay(node, tree)
        return checkNotNull(tree.result)
    }

    val isNull: Boolean get() = first == 'n'

    val string: String? get() = if (first == '"') tape.string(node) else null

    val bool: Boolean? get() = when (first) {
        't' -> true
        'f' -> false
        else -> null
    }

    val number: String?
        get() = if (first == '-' || first in '0'..'9') String(tape.text, tape.start(node), tape.end(node) - tape.start(node), Charsets.US_ASCII) else null

    val holdsNumberOutsideFloat64: Boolean
        get() {
            val pending = ArrayList<RawJson>()
            pending.add(this)
            while (pending.isNotEmpty()) {
                val value = pending.removeAt(pending.size - 1)
                val text = value.number
                if (text != null) {
                    val number = text.toDoubleOrNull()
                    if (number == null || number.isInfinite() || number.isNaN()) return true
                    continue
                }
                value.members()?.let { members -> members.mapTo(pending) { it.second } } ?: value.elements()?.let { pending.addAll(it) }
            }
            return false
        }

    fun members(): List<Pair<String, RawJson>>? {
        if (first != '{') return null
        val out = ArrayList<Pair<String, RawJson>>()
        val end = tape.next(node)
        var name = node + 1
        while (name < end) {
            out.add(tape.string(name) to RawJson(tape, name + 1))
            name = tape.next(name + 1)
        }
        return out
    }

    fun elements(): List<RawJson>? {
        if (first != '[') return null
        val out = ArrayList<RawJson>()
        val end = tape.next(node)
        var element = node + 1
        while (element < end) {
            out.add(RawJson(tape, element))
            element = tape.next(element)
        }
        return out
    }
}
