// written beside iOS's teemoon/Confidential/ComposeTree.swift (1.2.2): Yams there, snakeyaml-engine here, the same refusals in the same words
package ai.teemoon.confidential

import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.events.CollectionEndEvent
import org.snakeyaml.engine.v2.events.DocumentEndEvent
import org.snakeyaml.engine.v2.events.DocumentStartEvent
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.events.MappingStartEvent
import org.snakeyaml.engine.v2.events.NodeEvent
import org.snakeyaml.engine.v2.events.ScalarEvent
import org.snakeyaml.engine.v2.events.SequenceStartEvent
import org.snakeyaml.engine.v2.events.StreamEndEvent
import org.snakeyaml.engine.v2.events.StreamStartEvent
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import java.text.Normalizer

/*
 * A Compose file as one tree. The rules both apps have, and how a change of one is judged: tools/compose-trial/RULES.md (teemoon-ios's).
 *
 * snakeyaml-engine reads it, behind the refusals the near.ai SDK's own reader has, in the same words (`ComposeYaml.kt` there; the
 * trial that found each rule is in its engineering notes). What two YAML libraries could read as two files is refused, in the text
 * before the library sees it and in what the library gives. Aliases are followed and merges are done here, so whoever asks the tree
 * never sees either.
 */

/** Why a file isn't read. */
internal class Unread(val why: String) : Exception(why) {
    override fun fillInStackTrace(): Throwable = this
}

/** One value of the file. */
internal sealed interface ComposeValue {
    /** [isString]: a string to YAML 1.1 and 1.2 alike; else a plain null, number, boolean or date. */
    class Scalar(val text: String, val isString: Boolean) : ComposeValue
    class Items(val list: List<ComposeValue>) : ComposeValue
    class Keys(val map: Map<String, ComposeValue>) : ComposeValue

    val isNull: Boolean get() = this is Scalar && !isString && ComposeTree.isNull(text)

    /** Every text under this value, keys included, in the order of the file. */
    val texts: List<String> get() = when (this) {
        is Scalar -> listOf(text)
        is Items -> list.flatMap { it.texts }
        is Keys -> map.flatMap { (name, value) -> listOf(name) + value.texts }
    }
}

/** The refusals in the text itself, before the library sees it. */
private object ComposeCheck {
    const val MAX_BYTES = 8 * 1024 * 1024

    /** The library takes time with the square of a line's length. */
    const val MAX_LINE_BYTES = 64 * 1024

    fun check(text: String) {
        checkCharacters(text)
        checkMarkers(text)
        checkKeys(text)
    }

    /**
     * The libraries end a line at different characters (U+0085, U+2028, U+2029, a lone carriage return), take a tab for white space in
     * different places, and refuse different control characters: a second service after a line separator inside a comment is a service
     * to one of them and part of the comment to another.
     */
    private fun checkCharacters(text: String) {
        var bytes = 0L
        var line = 0L
        for ((i, c) in text.withIndex()) {
            val size = bytes(c)
            bytes += size
            line = if (c == '\n') 0 else line + size
            if (line > MAX_LINE_BYTES) throw Unread("a line over the limit")
            when {
                c == '\t' -> throw Unread("a tab")
                c == '\r' -> if (text.getOrNull(i + 1) != '\n') throw Unread("a carriage return")
                c < ' ' && c != '\n' || c in '\u007f'..'\u009f' -> throw Unread("a control character")
                c == '\u2028' || c == '\u2029' -> throw Unread("a line or paragraph separator")
                c == '\uFEFF' -> throw Unread("a byte order mark inside the text")
                c >= '\uFFFE' -> throw Unread("a noncharacter")
                c.isHighSurrogate() -> if (text.getOrNull(i + 1)?.isLowSurrogate() != true) throw Unread("half a surrogate pair")
                c.isLowSurrogate() -> if (text.getOrNull(i - 1)?.isHighSurrogate() != true) throw Unread("half a surrogate pair")
            }
        }
        if (bytes > MAX_BYTES) throw Unread("a file over the limit")
    }

    private fun bytes(c: Char) = if (c < '\u0080') 1 else if (c < '\u0800' || c.isSurrogate()) 2 else 3

    /** In UTF-8, as the iPhone counts: both apps refuse the same files. */
    fun bytes(text: String): Long = text.sumOf { bytes(it).toLong() }

    /**
     * One document, with at most a bare `---` before it: near.ai's library reads the first document of a file, Docker merges them all.
     * No directive: a version or a tag prefix is not the same to every library.
     */
    private fun checkMarkers(text: String) {
        var start = 0
        var begun = false
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            if (text[start] == '%') throw Unread("a directive")
            if ((text.startsWith("---", start) || text.startsWith("...", start)) && (start + 3 == end || text[start + 3] in " \r")) {
                val after = pastSpaces(text, start + 3)
                val bare = after >= end || text[after] in "\r#"
                if (begun || text[start] == '.' || !bare) throw Unread("a document marker")
                begun = true
            }
            val first = pastSpaces(text, start)
            if (first < end && text[first] !in "#\r") begun = true
            start = end + 1
        }
    }

    /**
     * No key written with `?`: the libraries do not find its end alike. And no key that is or holds an alias: the iPhone's library
     * writes such a key out in full while it parses, so it is refused there in the text, and here by the same rule, for the same answer.
     * A key without `?` ends on the line it begins on, so an alias in it stands on the line of its colon.
     */
    private fun checkKeys(text: String) {
        var i = 0
        var aliasOnLine = false
        while (i < text.length) {
            val c = text[i]
            val opens = i == 0 || text[i - 1] in " \n\r[{,-?:"
            if (c == '\n') aliasOnLine = false
            if (c == '*' && opens) {
                var end = i + 1
                while (end < text.length && text[end] !in " \n\r,]}") end++
                if (end > i + 1) {
                    if (text[end - 1] == ':' || text.getOrNull(pastSpaces(text, end)) == ':') throw Unread("an alias as a key")
                    aliasOnLine = true
                    i = end
                    continue
                }
            }
            if (c == '?' && opens && (i + 1 == text.length || text[i + 1] in " \n\r")) throw Unread("a complex key")
            if (aliasOnLine && (c == ']' || c == '}') && text.getOrNull(pastSpaces(text, i + 1)) == ':') throw Unread("a collection as a key")
            i++
        }
    }

    private fun pastSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] == ' ') i++
        return i
    }
}

/** The walk over the library's events, beside the text: an event does not tell how a node was written, and there the libraries differ. */
internal class ComposeTree private constructor(text: String) {
    /** [size]: how many nodes it is with its aliases written out; [bytes]: how much text. */
    private class Read(val value: ComposeValue, val size: Long, val bytes: Long)
    private enum class Place { FILE, SERVICES, OTHER }

    private val events: Iterator<Event> =
        // the text was measured already; the library counts code points, which are no more than its bytes
        Parse(LoadSettings.builder().setCodePointLimit(ComposeCheck.MAX_BYTES).build()).parseString(text).iterator()
    private val cursor = ComposeCursor(text)
    private val anchors = HashMap<String, Read>()
    private val anchorNames = HashSet<String>()

    /** The aliases in the order they stand in the text, each by its name. */
    private val named = ArrayList<String>()
    private var nodes = 0
    private var expanded = 0L
    private var copied = 0L

    companion object {
        private const val MAX_DEPTH = 64

        /** Nodes and aliases together. */
        private const val MAX_NODES = 50_000

        /** Text that aliases write out again. The largest recorded file has 120 KB; every question asked of a service goes through its text. */
        private const val MAX_COPIED_BYTES = 2_000_000L

        fun read(content: String): Map<String, ComposeValue> {
            val text = content.removePrefix("\uFEFF")
            ComposeCheck.check(text)
            return try {
                ComposeTree(text).file()
            } catch (_: YamlEngineException) {
                throw Unread("a file the library doesn't read")
            }
        }

        /** [top] as a file this reads the same way: every text quoted, every merge and alias written out. (`*` and `?` as escapes: [ComposeCheck] looks for them in the text.) */
        fun write(top: Map<String, ComposeValue>): String = written(ComposeValue.Keys(top), "").removePrefix("\n") + "\n"

        private fun written(value: ComposeValue, indent: String): String = when (value) {
            is ComposeValue.Scalar -> if (value.isString) quoted(value.text) else value.text
            is ComposeValue.Items -> if (value.list.isEmpty()) "[]" else value.list.joinToString("") { "\n$indent- ${written(it, "$indent  ")}" }
            is ComposeValue.Keys -> if (value.map.isEmpty()) "{}" else value.map.entries.joinToString("") { (name, one) -> "\n$indent${quoted(name)}: ${written(one, "$indent  ")}" }
        }

        private fun quoted(text: String) = buildString {
            append('"')
            for (c in text) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' || c in '\u007f'..'\u009f' || c in "*?" || c == '\u2028' || c == '\u2029' || c == '\uFEFF' || c >= '\uFFFE' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
            append('"')
        }

        fun isNull(plain: String) = plain.isEmpty() || plain in setOf("~", "null", "Null", "NULL")

        /**
         * Whether every YAML library reads the plain scalar [plain] as a string. Not when it is null, a boolean or a special float, nor,
         * conservatively, when it may be a number, a date or a time: it begins with a sign, a dot or a digit, has a digit, and is spelled
         * with nothing but digits, `+-._: ` and the letters of one of them (`0x…`, `0o…`, `0b…`; one `e`; the `T` and `Z` of a time).
         * So `-c`, `--decode`, `0.0.0.0` and a commit's hash are strings.
         */
        fun isString(plain: String): Boolean {
            if (isNull(plain) || plain in setOf("true", "True", "TRUE", "false", "False", "FALSE")) return false
            if (plain[0] !in "+-.0123456789") return true
            val unsigned = (if (plain[0] in "+-") plain.substring(1) else plain).lowercase()
            if (unsigned == ".inf" || unsigned == ".nan") return false
            if (plain.startsWith("--") && plain.any { it != '-' } || unsigned.none { it in '0'..'9' }) return true
            val others = unsigned.filter { it !in "0123456789+-._: " }
            if (others.isEmpty()) return unsigned.count { it == '.' } > 1 && unsigned.all { it in "0123456789." }
            val isBased = unsigned[0] == '0' && unsigned.length > 1 && unsigned[1] in "xob"
            return !(isBased || others == "e" || others.all { it in "tz" })
        }
    }

    private fun file(): Map<String, ComposeValue> {
        if (events.next() !is StreamStartEvent || events.next() !is DocumentStartEvent) throw Unread("not a mapping")
        val top = events.next()
        val read = if (top is MappingStartEvent) mapping(top, 0, false, Place.FILE) else visit(top, 0, isKey = false, inFlow = false)
        if (events.next() !is DocumentEndEvent || events.next() !is StreamEndEvent) throw Unread("a document marker")
        return (read.value as? ComposeValue.Keys)?.map ?: throw Unread("not a mapping")
    }

    private fun visit(event: Event, depth: Int, isKey: Boolean, inFlow: Boolean, place: Place = Place.OTHER): Read = when (event) {
        is AliasEvent -> {
            // an alias of what holds it is one that isn't known yet
            val read = anchors[event.alias.value] ?: throw Unread("an alias that names nothing")
            named.add(event.alias.value)
            expanded += read.size
            copied += read.bytes
            limit()
            read
        }
        is ScalarEvent -> {
            val anchor = begin(event, event.tag.isPresent, depth)
            end(anchor, Read(scalar(event, isKey, inFlow), 1, ComposeCheck.bytes(event.value)))
        }
        is SequenceStartEvent -> {
            val anchor = begin(event, event.tag.isPresent, depth)
            if (event.isFlow && !inFlow) cursor.checkFlow()
            val list = ArrayList<ComposeValue>()
            var size = 1L
            var bytes = 0L
            while (true) {
                val item = events.next()
                if (item is CollectionEndEvent) break
                val read = visit(item, depth + 1, isKey = false, inFlow = inFlow || event.isFlow)
                list.add(read.value)
                size += read.size
                bytes += read.bytes
            }
            end(anchor, Read(ComposeValue.Items(list), size, bytes))
        }
        is MappingStartEvent -> mapping(event, depth, inFlow, place)
        else -> throw Unread("a file the library doesn't read")
    }

    private fun scalar(event: ScalarEvent, isKey: Boolean, inFlow: Boolean): ComposeValue {
        val plain = event.scalarStyle == ScalarStyle.PLAIN
        val text = event.value
        val isUnfinished = cursor.checkScalar(event.scalarStyle)
        // A lone `<<` is the text to one library and nothing to another; Go's libraries end a plain scalar of a flow collection at a
        // `?` and refuse a lone `-`; and a quote in one could not be told from a quoted scalar's (`ComposeCursor.checkFlow`).
        if (plain && (!isKey || inFlow) && (text == "<<" && !isKey || text.startsWith("?") || inFlow && (text == "-" || text.any { it in "?\"'" }))) {
            throw Unread("a plain scalar the libraries do not read alike")
        }
        return ComposeValue.Scalar(if (isUnfinished) text.removeSuffix("\n") else text, !plain || isString(text))
    }

    /** The file and its services take no merge, and neither `services` nor a service is an alias. */
    private fun mapping(start: MappingStartEvent, depth: Int, inFlow: Boolean, place: Place): Read {
        val anchor = begin(start, start.tag.isPresent, depth)
        val flow = inFlow || start.isFlow
        if (flow && !inFlow) cursor.checkFlow()
        val out = LinkedHashMap<String, ComposeValue>()
        val names = HashSet<String>()
        var size = 1L
        var bytes = 0L
        var merged: List<Map<String, ComposeValue>>? = null
        var mergedAliases: Set<String> = emptySet()
        val first = named.size
        while (true) {
            val key = events.next()
            if (key is CollectionEndEvent) break
            if (key is AliasEvent) throw Unread("an alias as a key")
            if (key !is ScalarEvent) throw Unread("a complex key")
            val name = key.value
            // Swift's strings are equal when they are the same characters however composed; such a pair is refused on both platforms.
            if (!names.add(Normalizer.normalize(name, Normalizer.Form.NFC))) throw Unread("a key twice")
            visit(key, depth + 1, isKey = true, inFlow = flow).let { size += it.size; bytes += it.bytes }
            val event = events.next()
            val before = named.size
            val isServices = place == Place.FILE && name == "services"
            if ((place == Place.SERVICES || isServices) && event is AliasEvent) throw Unread(if (isServices) "services is an alias" else "a service is an alias")
            val read = visit(event, depth + 1, isKey = false, inFlow = flow, if (isServices) Place.SERVICES else Place.OTHER)
            size += read.size
            bytes += read.bytes
            val isPlain = key.scalarStyle == ScalarStyle.PLAIN
            if (name == "<<") {
                if (place != Place.OTHER) throw Unread("a merge key")
                if (!isPlain) throw Unread("a quoted merge key")
                merged = sources(read.value, event is AliasEvent)
                mergedAliases = HashSet(named.subList(before, named.size))
            } else {
                // Docker's loader refuses it, near.ai's library leaves a null one out
                if (isPlain && !isString(name)) throw Unread("a key that is not a string")
                out[name] = read.value
            }
        }
        // Docker's loader takes an alias that a mapping merges and holds a second time for a cycle.
        if (named.subList(first, named.size).count { it in mergedAliases } != mergedAliases.size) throw Unread("an alias merged and used again beside it")
        for (source in merged.orEmpty()) for ((name, value) in source) {
            // Docker's loader lets a merged value stand where the mapping's own is null, near.ai's library does not.
            if (out[name]?.isNull == true) throw Unread("a merge key beside a null value")
            if (name !in out) out[name] = value
        }
        return end(anchor, Read(ComposeValue.Keys(out), size, bytes))
    }

    /** A mapping, an alias of one, or a list of them written in place; near.ai's library refuses a list behind an alias. */
    private fun sources(value: ComposeValue, isAlias: Boolean): List<Map<String, ComposeValue>> = when {
        value is ComposeValue.Keys -> listOf(value.map)
        value is ComposeValue.Items && !isAlias -> value.list.map { (it as? ComposeValue.Keys)?.map ?: throw Unread("a merge of something else") }
        else -> throw Unread("a merge of something else")
    }

    /** What holds for every node; gives its anchor. */
    private fun begin(event: NodeEvent, isTagged: Boolean, depth: Int): String? {
        if (depth > MAX_DEPTH) throw Unread("nesting")
        if (isTagged) throw Unread("a tag")
        nodes++
        limit()
        cursor.move(event)
        val anchor = event.anchor.map { it.value }.orElse(null) ?: return null
        // Go's library knows an anchor from where its value begins, others from where it ends: a name given twice can be two things.
        if (!anchor.all(ComposeCursor::isName) || !anchorNames.add(anchor)) throw Unread("an anchor's name, or one given twice")
        return anchor
    }

    private fun end(anchor: String?, read: Read): Read {
        if (anchor != null) anchors[anchor] = read
        return read
    }

    private fun limit() {
        if (nodes + named.size > MAX_NODES) throw Unread("a file of too many parts")
        if (expanded > 1000 && expanded > 20L * nodes || copied > MAX_COPIED_BYTES) throw Unread("aliases that grow")
    }
}

/** Reads along in the text. */
private class ComposeCursor(private val text: String) {
    private var at = 0
    private var point = 0

    /** Where the node's own text begins, past its anchor. */
    private var start = 0

    /** To where a node begins. Events come in the order of the text; a mark counts code points. */
    fun move(event: NodeEvent) {
        val mark = event.startMark.orElseThrow { misplaced() }.index
        if (mark < point) throw misplaced()
        at = text.offsetByCodePoints(at, mark - point)
        point = mark
        start = at
        if (!event.anchor.isPresent) return
        if (text.getOrNull(start) != '&') throw misplaced()
        start++
        while (start < text.length && isName(text[start])) start++
        // the libraries end a name at different characters
        if (start < text.length && text[start] !in " \r\n,]}") throw Unread("an anchor's name")
        while (start < text.length) { // to the value, over white space and comments
            if (text[start] == '#') while (start < text.length && text[start] != '\n') start++
            else if (text[start] in " \r\n") start++
            else break
        }
    }

    /**
     * What the libraries do not agree on in a quoted or a block scalar: `\/`, which near.ai's refuses; `\L` and `\P`, which this one
     * refuses; half a surrogate pair, which this one reads; a comment that follows without a space; and blank lines before a block's
     * text that are indented further than it, an error in YAML 1.2.
     *
     * True for a block whose last line ends with the file and not with a line's end: this library adds one, Go's don't.
     */
    fun checkScalar(style: ScalarStyle): Boolean {
        var i = start + 1
        var isUnfinished = false
        when (style) {
            ScalarStyle.DOUBLE_QUOTED -> {
                if (text.getOrNull(start) != '"') throw misplaced()
                while (i < text.length && text[i] != '"') {
                    if (text[i] == '\\') {
                        i++
                        if (i < text.length && text[i] in "/LP") throw Unread("an escape the libraries do not read alike")
                        if (SURROGATE.matchesAt(text, i)) throw Unread("an escaped surrogate")
                    }
                    i++
                }
                i++
            }
            ScalarStyle.SINGLE_QUOTED -> {
                if (text.getOrNull(start) != '\'') throw misplaced()
                while (i < text.length) {
                    if (text[i] == '\'') { if (text.getOrNull(i + 1) == '\'') i++ else break }
                    i++
                }
                i++
            }
            ScalarStyle.LITERAL, ScalarStyle.FOLDED -> {
                if (text.getOrNull(start) != '|' && text.getOrNull(start) != '>') throw misplaced()
                while (i < text.length && text[i] in "+-0123456789") i++
                isUnfinished = checkBlock(i, text.substring(start + 1, i))
            }
            else -> return false
        }
        if (text.getOrNull(i) == '#') throw comment()
        // nothing on the line after a closing quote but what may stand there: this library reads on over more
        if (style != ScalarStyle.DOUBLE_QUOTED && style != ScalarStyle.SINGLE_QUOTED) return isUnfinished
        while (i < text.length && text[i] == ' ') i++
        if (i < text.length && text[i] !in "\r\n#,]}:") throw Unread("text after a closing quote")
        return false
    }

    private fun checkBlock(header: Int, signs: String): Boolean {
        var i = header
        var deepest = 0
        var own = -1   // the indentation of the block's first line with a text
        while (i < text.length && text[i] != '\n') i++
        while (i < text.length) {
            i++
            var indent = 0
            while (i < text.length && text[i] == ' ') { indent++; i++ }
            val isBlank = i == text.length || text[i] in "\r\n"
            if (!isBlank && own < 0) {
                if (indent < deepest) throw Unread("blank lines indented further than their block")
                if (text.endsWith("\n") || '-' in signs) return false
                if (signs.any { it in '0'..'9' }) throw Unread("a text of a given indentation that ends with the file")
                own = indent
            }
            if (!isBlank && indent < own) return false
            if (own < 0) deepest = maxOf(deepest, indent)
            while (i < text.length && text[i] != '\n') i++
            if (i < text.length) continue
            // a last line of spaces is one more line to Go's where every one is kept
            if (isBlank && '+' in signs) throw Unread("a text that keeps its blank lines and ends with the file")
            return !isBlank
        }
        return false
    }

    /**
     * A line a flow collection goes on over is indented further than the one it began on, or holds only what closes it. (Docker's
     * loader does not take a key on another.)
     */
    private fun checkIndent(line: Int, indent: Int) {
        var i = line
        while (i < text.length && text[i] == ' ') i++
        if (i - line > indent) return
        while (i < text.length && text[i] in "]}, ") i++
        if (i < text.length && text[i] !in "\r\n#") throw Unread("a flow collection that goes on at the indentation it began at")
    }

    /** The same in the outermost flow collection, to its end; a quoted scalar over several lines; and a plain key with nothing between its colon and the value. */
    fun checkFlow() {
        var i = start
        if (text.getOrNull(i) != '[' && text.getOrNull(i) != '{') throw misplaced()
        var depth = 0
        val lineStart = text.lastIndexOf('\n', i) + 1
        val indent = (lineStart..i).first { text[it] != ' ' } - lineStart
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') checkIndent(i + 1, indent)
            val previous = if (i == 0) ' ' else text[i - 1]
            when (c) {
                '"', '\'' -> if (previous in " \n[{,:") {
                    i++
                    while (i < text.length && text[i] != c) {
                        // Docker's loader does not take a key after one that goes on over lines
                        if (text[i] == '\n') throw Unread("a quoted scalar of a flow collection over several lines")
                        i += if (c == '"' && text[i] == '\\') 2 else 1
                    }
                }
                '#' -> {
                    if (previous == ' ' || previous == '\n') {
                        while (i < text.length && text[i] != '\n') i++
                        continue
                    }
                    if (previous in "[]{},\"'") throw comment()
                }
                ':' -> if (previous !in "\"'" && i + 1 < text.length && text[i + 1] in "[]{},\"'") throw Unread("a key without a space after its colon")
                '[', '{' -> depth++
                ']', '}' -> if (--depth == 0) {
                    if (text.getOrNull(i + 1) == '#') throw comment()
                    return
                }
            }
            i++
        }
    }

    companion object {
        private val SURROGATE = Regex("u[dD][89a-fA-F]")
        fun isName(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-'
        private fun misplaced() = Unread("a node that is not where the library says")
        private fun comment() = Unread("a comment without a space before it")
    }
}
