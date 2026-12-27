package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.common.ScalarStyle
import org.snakeyaml.engine.v2.events.AliasEvent
import org.snakeyaml.engine.v2.events.CollectionEndEvent
import org.snakeyaml.engine.v2.events.CollectionStartEvent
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

/** Refuses what two YAML readers could read differently. */
internal object ComposeYaml {
    class Unsupported(message: String) : Exception(message) {
        override fun fillInStackTrace(): Throwable = this
    }

    class Invalid(val reason: String?) : Exception(reason ?: "invalid") {
        override fun fillInStackTrace(): Throwable = this
    }

    const val MAX_BYTES = 8 * 1024 * 1024

    const val MAX_LINE_BYTES = 64 * 1024
    const val MAX_DEPTH = 64

    const val MAX_NODES = 50_000

    sealed class ServiceImage {
        object None : ServiceImage()
        class Image(val reference: String) : ServiceImage()

        object Invalid : ServiceImage()

        // An alias stands where the image is read.
        class NotRead(val what: String) : ServiceImage()
    }

    fun services(content: String): Map<String, ServiceImage> {
        val text = content.removePrefix("\uFEFF")
        ComposeText.check(text)
        return try {
            ComposeEvents(text).services()
        } catch (e: YamlEngineException) {
            throw Unsupported(e.message ?: "not YAML")
        }
    }

    fun isNull(plain: String) = plain == "~" || plain == "null" || plain == "Null" || plain == "NULL" || plain.isEmpty()

    fun isString(plain: String): Boolean {
        if (isNull(plain) || plain in NOT_STRINGS) return false
        if (plain[0] !in "+-.0123456789") return true
        val unsigned = if (plain[0] == '+' || plain[0] == '-') plain.substring(1) else plain
        if (Hex.foldAscii(unsigned) in SPECIAL_FLOATS) return false
        return !plain.all { it in "0123456789+-._:xXoObBeEtTzZ abcdefABCDEF" }
    }

    private val NOT_STRINGS = setOf("true", "True", "TRUE", "false", "False", "FALSE")
    private val SPECIAL_FLOATS = setOf(".inf", ".nan")
}

private object ComposeText {
    fun check(text: String) {
        checkCharacters(text)
        checkMarkers(text)
        checkKeys(text)
    }

    private fun checkCharacters(text: String) {
        var bytes = 0L
        var line = 0L
        for ((i, c) in text.withIndex()) {
            val size = if (c < '\u0080') 1 else if (c < '\u0800' || c.isSurrogate()) 2 else 3
            bytes += size
            line = if (c == '\n') 0 else line + size
            if (line > ComposeYaml.MAX_LINE_BYTES) throw ComposeYaml.Unsupported("a line over the limit")
            when {
                c == '\t' -> throw ComposeYaml.Unsupported("a tab")
                c == '\r' -> if (i + 1 >= text.length || text[i + 1] != '\n') throw ComposeYaml.Unsupported("a carriage return")
                c < ' ' && c != '\n' || c in '\u007f'..'\u009f' -> throw ComposeYaml.Unsupported("a control character")
                c == '\u2028' || c == '\u2029' -> throw ComposeYaml.Unsupported("a line or paragraph separator")
                c == '\uFEFF' -> throw ComposeYaml.Unsupported("a byte order mark inside the text")
                c >= '\uFFFE' -> throw ComposeYaml.Unsupported("a noncharacter")
                c.isHighSurrogate() -> if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) throw ComposeYaml.Unsupported("half a surrogate pair")
                c.isLowSurrogate() -> if (i == 0 || !text[i - 1].isHighSurrogate()) throw ComposeYaml.Unsupported("half a surrogate pair")
            }
        }
        if (bytes > ComposeYaml.MAX_BYTES) throw ComposeYaml.Unsupported("a file over the limit")
    }

    private fun checkMarkers(text: String) {
        var start = 0
        var begun = false
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            if (text[start] == '%') throw ComposeYaml.Unsupported("a directive")
            if (text.startsWith("---", start) || text.startsWith("...", start)) {
                if (start + 3 == end || text[start + 3] in " \r") {
                    var after = start + 3
                    while (after < end && text[after] == ' ') after++
                    val bare = after == end || text[after] in "\r#"
                    if (begun || text[start] == '.' || !bare) throw ComposeYaml.Unsupported("a document marker")
                    begun = true
                }
            }
            var first = start
            while (first < end && text[first] == ' ') first++
            if (first < end && text[first] !in "#\r") begun = true
            start = end + 1
        }
    }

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
                    if (text[end - 1] == ':' || text.getOrNull(pastSpaces(text, end)) == ':') throw ComposeYaml.Unsupported("an alias as a key")
                    aliasOnLine = true
                    i = end
                    continue
                }
            }
            if (c == '?' && opens && (i + 1 == text.length || text[i + 1] in " \n\r")) throw ComposeYaml.Unsupported("a complex key")
            if (aliasOnLine && (c == ']' || c == '}') && text.getOrNull(pastSpaces(text, i + 1)) == ':') throw ComposeYaml.Unsupported("a collection as a key")
            i++
        }
    }

    private fun pastSpaces(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i] == ' ') i++
        return i
    }
}

private class ComposeEvents(private val text: String) {
    private val events: Iterator<Event> =
        Parse(LoadSettings.builder().setCodePointLimit(ComposeYaml.MAX_BYTES).build()).parseString(text).iterator()
    private val cursor = Cursor(text)
    private val anchors = HashMap<String, Value>()
    private val anchorNames = HashSet<String>()

    private val named = ArrayList<String>()
    private var nodes = 0
    private var expanded = 0L

    private class Value(val size: Long, val mapping: Boolean = false, val image: ComposeYaml.ServiceImage? = null, val mappings: List<Value>? = null)

    fun services(): Map<String, ComposeYaml.ServiceImage> {
        if (events.next() !is StreamStartEvent) throw ComposeYaml.Unsupported("no stream")
        if (events.next() !is DocumentStartEvent) throw ComposeYaml.Invalid(null)
        val out = LinkedHashMap<String, ComposeYaml.ServiceImage>()
        var services: Event? = null
        val top = events.next()
        if (top is MappingStartEvent) {
            mapping(top, 0, inFlow = false, refuseMerge = true) { name, value, flow ->
                if (name != "services") return@mapping null
                services = value
                if (value !is MappingStartEvent) null else mapping(value, 1, flow, refuseMerge = true) { service, event, inner ->
                    value(event, 2, inner).also { out[service] = serviceImage(event, it) }
                }
            }
        } else {
            value(top, 0, inFlow = false)
        }
        if (events.next() !is DocumentEndEvent || events.next() !is StreamEndEvent) throw ComposeYaml.Unsupported("a second document")
        if (top is ScalarEvent && !(top.scalarStyle == ScalarStyle.PLAIN && ComposeYaml.isNull(top.value))) throw ComposeYaml.Unsupported("not a mapping")
        if (services is AliasEvent) throw ComposeYaml.Unsupported("services is an alias")
        if (services !is MappingStartEvent) throw ComposeYaml.Invalid(null)
        return out
    }

    private fun serviceImage(event: Event, service: Value): ComposeYaml.ServiceImage = when {
        event is AliasEvent -> ComposeYaml.ServiceImage.NotRead("a service is an alias")
        !service.mapping -> ComposeYaml.ServiceImage.Invalid
        else -> service.image ?: ComposeYaml.ServiceImage.None
    }

    private fun image(event: Event): ComposeYaml.ServiceImage = when {
        event is AliasEvent -> ComposeYaml.ServiceImage.NotRead("an image is an alias")
        event !is ScalarEvent -> ComposeYaml.ServiceImage.Invalid
        (event.scalarStyle == ScalarStyle.LITERAL || event.scalarStyle == ScalarStyle.FOLDED) && !text.endsWith("\n") ->
            ComposeYaml.ServiceImage.NotRead("a block scalar in a file whose last line does not end")
        event.scalarStyle != ScalarStyle.PLAIN -> ComposeYaml.ServiceImage.Image(event.value)
        ComposeYaml.isNull(event.value) -> ComposeYaml.ServiceImage.None
        ComposeYaml.isString(event.value) -> ComposeYaml.ServiceImage.Image(event.value)
        else -> ComposeYaml.ServiceImage.Invalid
    }

    private fun mapping(
        start: MappingStartEvent, depth: Int, inFlow: Boolean, refuseMerge: Boolean = false, child: (String, Event, Boolean) -> Value? = { _, _, _ -> null },
    ): Value {
        val anchor = begin(start, start.tag.isPresent, depth)
        val flow = inFlow || start.isFlow
        if (flow && !inFlow) cursor.checkFlow(start)
        var size = 1L
        val names = HashSet<String>()
        var image: ComposeYaml.ServiceImage? = null
        var merged: Value? = null
        var mergedAliases: Set<String> = emptySet()
        val first = named.size
        while (true) {
            val key = events.next()
            if (key is CollectionEndEvent) break
            if (key !is ScalarEvent) throw ComposeYaml.Unsupported("a complex key, or an alias as a key")
            val name = key.value
            if (!names.add(Normalizer.normalize(name, Normalizer.Form.NFC))) throw ComposeYaml.Unsupported("a key twice")
            size += value(key, depth + 1, flow, isKey = true).size
            val event = events.next()
            val before = named.size
            val value = child(name, event, flow) ?: value(event, depth + 1, flow)
            size += value.size
            val plain = key.scalarStyle == ScalarStyle.PLAIN
            if (name == "<<") {
                if (refuseMerge) throw ComposeYaml.Unsupported("a merge key")
                if (!plain) throw ComposeYaml.Unsupported("a quoted merge key")
                if (!value.mapping && (event is AliasEvent || value.mappings == null)) throw ComposeYaml.Unsupported("a merge of something else")
                merged = value
                mergedAliases = HashSet(named.subList(before, named.size))
            } else if (plain && !ComposeYaml.isString(name)) {
                throw ComposeYaml.Unsupported("a key that is not a string")
            }
            if (name == "image") image = image(event)
        }
        if (merged != null) {
            if (named.subList(first, named.size).count { it in mergedAliases } != mergedAliases.size) throw ComposeYaml.Unsupported("an alias merged and used again beside it")
            if (image == null) image = if (merged.mapping) merged.image else merged.mappings!!.firstNotNullOfOrNull { it.image }
            else if (image is ComposeYaml.ServiceImage.None) image = ComposeYaml.ServiceImage.NotRead("a merge key beside a null image")
        }
        return end(anchor, Value(size, mapping = true, image = image))
    }

    private fun value(event: Event, depth: Int, inFlow: Boolean, isKey: Boolean = false): Value = when (event) {
        is AliasEvent -> {
            val value = anchors[event.alias.value] ?: throw ComposeYaml.Unsupported("an alias that names nothing")
            named.add(event.alias.value)
            expanded += value.size
            limit()
            value
        }
        is ScalarEvent -> {
            val anchor = begin(event, event.tag.isPresent, depth)
            cursor.checkScalar(event)
            if (event.scalarStyle == ScalarStyle.PLAIN && (!isKey || inFlow)) checkPlain(event.value, inFlow)
            end(anchor, Value(1))
        }
        is SequenceStartEvent -> {
            val anchor = begin(event, event.tag.isPresent, depth)
            val flow = inFlow || event.isFlow
            if (flow && !inFlow) cursor.checkFlow(event)
            var size = 1L
            var mappings: ArrayList<Value>? = ArrayList()
            while (true) {
                val item = events.next()
                if (item is CollectionEndEvent) break
                val value = value(item, depth + 1, flow)
                size += value.size
                if (value.mapping) mappings?.add(value) else mappings = null
            }
            end(anchor, Value(size, mappings = mappings))
        }
        is MappingStartEvent -> mapping(event, depth, inFlow)
        else -> throw ComposeYaml.Unsupported("an event of another kind")
    }

    private fun begin(event: NodeEvent, tagged: Boolean, depth: Int): String? {
        if (depth > ComposeYaml.MAX_DEPTH) throw ComposeYaml.Unsupported("nesting")
        if (tagged) throw ComposeYaml.Unsupported("a tag")
        nodes++
        limit()
        val anchor = event.anchor.map { it.value }.orElse(null) ?: return null
        // Refuse a repeated anchor: YAML readers bind it differently.
        if (!anchor.all { Cursor.isName(it) } || !anchorNames.add(anchor)) throw ComposeYaml.Unsupported("an anchor's name, or one given twice")
        return anchor
    }

    private fun end(anchor: String?, value: Value): Value {
        if (anchor != null) anchors[anchor] = value
        return value
    }

    private fun limit() {
        if (nodes + named.size > ComposeYaml.MAX_NODES) throw ComposeYaml.Unsupported("a file of too many parts")
        if (expanded > 1000 && expanded > 20L * nodes) throw ComposeYaml.Unsupported("aliases that grow")
    }

    private fun checkPlain(text: String, inFlow: Boolean) {
        if (text == "<<" || text.startsWith("?") || inFlow && text.any { it in "?\"'" }) {
            throw ComposeYaml.Unsupported("a plain scalar the libraries do not read alike")
        }
    }

    private class Cursor(private val text: String) {
        private var at = 0
        private var point = 0

        private fun start(event: NodeEvent): Int {
            val mark = event.startMark.orElseThrow { misplaced() }.index
            if (mark < point) throw misplaced()
            at = text.offsetByCodePoints(at, mark - point)
            point = mark
            var i = at
            if (!event.anchor.isPresent) return i
            if (text.getOrNull(i) != '&') throw misplaced()
            i++
            while (i < text.length && isName(text[i])) i++
            if (i < text.length && text[i] !in " \r\n,]}") throw ComposeYaml.Unsupported("an anchor's name")
            while (i < text.length) {
                if (text[i] == '#') while (i < text.length && text[i] != '\n') i++
                else if (text[i] in " \r\n") i++
                else break
            }
            return i
        }

        fun checkScalar(event: ScalarEvent) {
            if (event.scalarStyle == ScalarStyle.PLAIN && !event.anchor.isPresent) return
            val start = start(event)
            if (event.scalarStyle == ScalarStyle.PLAIN) return
            var i = start + 1
            when (event.scalarStyle) {
                ScalarStyle.DOUBLE_QUOTED -> {
                    if (text.getOrNull(start) != '"') throw misplaced()
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\') {
                            i++
                            if (i < text.length && text[i] in "/LP") throw ComposeYaml.Unsupported("an escape the libraries do not read alike")
                            if (SURROGATE.matchesAt(text, i)) throw ComposeYaml.Unsupported("an escaped surrogate")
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
                else -> {
                    if (text.getOrNull(start) != '|' && text.getOrNull(start) != '>') throw misplaced()
                    while (i < text.length && text[i] in "+-0123456789") i++
                    checkBlock(i)
                }
            }
            if (text.getOrNull(i) == '#') throw comment()
            if (event.scalarStyle != ScalarStyle.DOUBLE_QUOTED && event.scalarStyle != ScalarStyle.SINGLE_QUOTED) return
            while (i < text.length && text[i] == ' ') i++
            if (i < text.length && text[i] !in "\r\n#,]}:") throw ComposeYaml.Unsupported("text after a closing quote")
        }

        private fun checkBlock(header: Int) {
            var i = header
            var deepest = 0
            while (i < text.length && text[i] != '\n') i++
            while (i < text.length) {
                i++
                var indent = 0
                while (i < text.length && text[i] == ' ') { indent++; i++ }
                if (i < text.length && text[i] !in "\r\n") {
                    if (indent < deepest) throw ComposeYaml.Unsupported("blank lines indented further than their block")
                    return
                }
                deepest = maxOf(deepest, indent)
                while (i < text.length && text[i] != '\n') i++
            }
        }

        private fun checkIndent(line: Int, indent: Int) {
            var i = line
            while (i < text.length && text[i] == ' ') i++
            if (i - line > indent) return
            while (i < text.length && text[i] in "]}, ") i++
            if (i < text.length && text[i] !in "\r\n#") throw ComposeYaml.Unsupported("a flow collection that goes on at the indentation it began at")
        }

        fun checkFlow(event: CollectionStartEvent) {
            var i = start(event)
            if (text.getOrNull(i) != '[' && text.getOrNull(i) != '{') throw misplaced()
            var depth = 0
            val lineStart = text.lastIndexOf('\n', i) + 1
            val indent = (lineStart until i).firstOrNull { text[it] != ' ' }?.minus(lineStart) ?: (i - lineStart)
            while (i < text.length) {
                val c = text[i]
                if (c == '\n') checkIndent(i + 1, indent)
                val previous = if (i == 0) ' ' else text[i - 1]
                when (c) {
                    '"', '\'' -> if (previous in " \n[{,:") {
                        i++
                        while (i < text.length && text[i] != c) {
                            if (text[i] == '\n') throw ComposeYaml.Unsupported("a quoted scalar of a flow collection over several lines")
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
                    ':' -> if (previous !in "\"'" && i + 1 < text.length && text[i + 1] in "[]{},\"'") throw ComposeYaml.Unsupported("a key without a space after its colon")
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
            private fun misplaced() = ComposeYaml.Unsupported("a node that is not where the library says")
            private fun comment() = ComposeYaml.Unsupported("a comment without a space before it")
        }
    }
}
