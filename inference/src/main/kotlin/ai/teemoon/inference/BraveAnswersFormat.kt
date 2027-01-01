// ports: teemoon/Inference/BraveAnswersFormat.swift (iOS v1.3.2; split: the iPhone's of 2026-12-27; cleanSaved is Android's, whose app stored the blocks)
package ai.teemoon.inference

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

/**
 * Brave Answers (`POST /res/v1/chat/completions`) is OpenAI-compatible on the
 * envelope but NOT in the delta payload: it interleaves two XML-ish blocks into
 * the assistant's `content` stream, so a client that just renders `content`
 * shows raw JSON in the middle of the prose.
 *
 *     …most populous city of France.<citation>{"start_index": 58, "end_index": 58,
 *       "number": 1, "url": "https://…", "favicon": "https://imgs.search.brave.com/…",
 *       "snippet": "Paris is the capital…"}</citation><citation>{…}</citation>
 *     …renowned for the Eiffel Tower.<usage>{"X-Request-Tokens-In": 9970,
 *       "X-Request-Total-Cost": 0.0548…}</usage>
 *
 * Observed live 2026-07-25 (brave-pro): `<citation>` blocks appear when the
 * request sets `enable_citations` (teemoon's preset does — they ARE the
 * provider's value); the trailing `<usage>` cost block is emitted **always**,
 * citations on or off. A 16.8 KB answer to "capital of france" was mostly
 * citation JSON, base64 favicon URLs included.
 *
 * So teemoon splits the stream: prose to the message, citations to the same
 * [GroundingSource] rail the web-search tool feeds, usage discarded (it is
 * already reported per-request in the debug panel).
 *
 * Docs: https://api-dashboard.search.brave.com/app/documentation
 */
object BraveAnswersFormat {

    /** The text to display and the citations found so far. [held]: the tail kept back that is words if the reply ends here ("<cit", "<usage>"); empty when it is a block's. */
    data class Split(val visible: String, val sources: List<GroundingSource>, val held: String = "")

    /**
     * What Brave inlines into `content`: the tag, how its body starts, its closing tag. The start is part of the sign: the tag alone can be the
     * answer's own words or code (2026-12-27: everything up to the next closing tag was lost).
     */
    private enum class Block(val tag: String, val firstField: String, val closing: String) {
        CITATION("<citation>", "\"start_index\"", "</citation>"), USAGE("<usage>", "\"X-Request-", "</usage>");
        val opening = "$tag{$firstField"
    }

    /**
     * Splits a (possibly partial) answer into the text to display and the
     * citations found so far. A block is the tag, one JSON object on one line that opens with
     * Brave's own first field, and the closing tag straight after it; anything else is words.
     *
     * Safe to call on every streaming delta: a block that hasn't closed yet is
     * withheld rather than shown half-parsed, and so is a tail that could still
     * become one — otherwise the user watches `{"start_ind` type across the
     * screen before it disappears. With [ended] nothing more comes: a block cut
     * off there is dropped, and a tail that never reached its body is words.
     */
    fun split(text: String, ended: Boolean = false): Split {
        if (!text.contains('<')) return Split(text, emptyList())
        val visible = StringBuilder(); val citations = ArrayList<String>(); var at = 0
        while (true) {
            val open = text.indexOf('<', at).takeIf { it >= 0 } ?: break
            visible.append(text, at, open)
            val block = Block.entries.firstOrNull { text.startsWith(it.opening, open) }
            val body = open + (block?.tag?.length ?: 0); val end = if (block == null) BROKEN else objectEnd(text, body, oneLine = true)
            if (block != null && end >= 0 && text.startsWith(block.closing, end)) {
                if (block == Block.CITATION) citations.add(text.substring(body, end))
                at = end + block.closing.length; continue
            }
            val becoming = if (block == null) Block.entries.firstOrNull { endsInside(it.opening, text, open) } else block.takeIf { end == UNFINISHED || end >= 0 && endsInside(it.closing, text, end) }
            if (becoming != null) {
                val held = if (text.length - open > becoming.tag.length) "" else text.substring(open)
                return if (ended) Split(visible.append(held).toString(), parseCitations(citations)) else Split(visible.toString(), parseCitations(citations), held)
            }
            visible.append('<'); at = open + 1
        }
        return Split(visible.append(text, at, text.length).toString(), parseCitations(citations))
    }

    /**
     * A SAVED reply as it is shown and sent on: until 2026-12-27 the app never split these replies, and stored the blocks with the text. The row
     * stays as it is. Any model's reply, not only Brave's: the next one in such a chat copied the blocks, so they may be cut off, or lack the
     * closing tag, anywhere. Only what is Brave's own in shape goes: its tag, its JSON object (a citation with its address and its place in the
     * text) and its closing tag; the object alone when no closing tag follows; the rest of that line when it is cut off inside the object. Never
     * the text after it, and never inside code ([MarkdownCode]), where someone is being shown the format. No sources are read from it: a copied
     * block names made-up ones.
     */
    fun cleanSaved(text: String): String {
        if (Block.entries.none { text.contains(it.tag) }) return text
        val out = StringBuilder(); var at = 0
        while (true) {
            val open = text.indexOf('<', at).takeIf { it >= 0 } ?: break
            out.append(text, at, open)
            val gone = Block.entries.firstOrNull { text.startsWith(it.tag, open) }?.let { savedBlock(it, text, open + it.tag.length) }
            if (gone != null && !MarkdownCode.holds(out, text.substring(gone.codeFrom))) at = gone.end else { out.append('<'); at = open + 1 }
        }
        return out.append(text, at, text.length).toString()
    }

    /** A block goes up to [end]; an inline code span around it would close from [codeFrom] on. */
    private class Gone(val end: Int, val codeFrom: Int)

    private fun savedBlock(block: Block, text: String, body: Int): Gone? {
        // a reply that ends inside the first field's name is one cut off, once the object has begun a field
        val field = startsWithField(text, body, block.firstField) ?: (text.indexOf('"', body) >= 0)
        if (!field) return null
        val json = objectEnd(text, body)
        if (json < 0) {
            val line = text.indexOf('\n', text.indexOf('"', body)).let { if (it < 0) text.length else it }
            val close = text.indexOf(block.closing, body)
            return Gone(if (close in body until line) close + block.closing.length else line, body)
        }
        if (block == Block.CITATION && !isCitation(text.substring(body, json))) return null
        var closes = json; while (closes < text.length && text[closes] in BLANK) closes++
        val end = if (text.startsWith(block.closing, closes)) closes + block.closing.length else if (closes < text.length && endsInside(block.closing, text, closes)) text.length else json
        return Gone(end, end)
    }

    private fun isCitation(json: String): Boolean = runCatching { citationJson.decodeFromString(Citation.serializer(), json) }.getOrNull()?.let { !it.url.isNullOrEmpty() && it.start_index != null } == true

    /** The text ends before [tag], begun at [from], is whole. */
    private fun endsInside(tag: String, text: String, from: Int): Boolean = text.length - from < tag.length && tag.startsWith(text.substring(from))

    /** Whether the object at [from] starts with [field]; null while the text ends before that is known. */
    private fun startsWithField(text: String, from: Int, field: String): Boolean? {
        var i = from
        for (want in listOf("{", field)) {
            while (i < text.length && text[i] in BLANK) i++
            val has = text.substring(i, minOf(text.length, i + want.length))
            if (has != want) return if (i + has.length == text.length && want.startsWith(has)) null else false
            i += want.length
        }
        return true
    }

    /** Where the JSON object at [from] ends; [UNFINISHED] when the text ends first, [BROKEN] when what follows can't be its JSON (it was cut off, and other text goes on). [oneLine]: nor a line's end. */
    private fun objectEnd(text: String, from: Int, oneLine: Boolean = false): Int {
        var depth = 0; var inString = false; var i = from
        while (i < text.length) {
            val c = text[i]
            if (oneLine && (c == '\n' || c == '\r')) return BROKEN
            if (inString) { if (c == '\\') i++ else if (c == '"') inString = false else if (c == '\n') return BROKEN }
            else when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> if (--depth == 0) return i + 1
                else -> if (c !in BLANK && c !in OUTSIDE_STRINGS) return BROKEN
            }
            i++
        }
        return UNFINISHED
    }
    private const val UNFINISHED = -1
    private const val BROKEN = -2
    private const val BLANK = " \t\r\n"
    /** Punctuation, numbers, and the letters of true, false and null. */
    private const val OUTSIDE_STRINGS = ",:+-.0123456789eEtrufalsn"

    /**
     * Sources for the rail, in first-cited order and deduplicated by URL.
     * Brave's citation JSON carries no title, so the title is left empty — the
     * row falls back to the domain rather than inventing one.
     */
    fun parseCitations(payloads: List<String>): List<GroundingSource> {
        val seen = HashSet<String>()
        return payloads.mapNotNull { json ->
            val c = runCatching { citationJson.decodeFromString(Citation.serializer(), json) }
                .getOrNull() ?: return@mapNotNull null
            val url = c.url?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (!seen.add(url)) return@mapNotNull null
            GroundingSource(
                url = url,
                domain = hostOf(url)?.replace("www.", "") ?: url,
                title = "",
                snippet = c.snippet ?: "",
            )
        }
    }

    /**
     * One `<citation>` payload. `favicon` is a Brave image-proxy URL and
     * `start_index`/`end_index` are offsets into the answer text — teemoon
     * renders a source list, not inline superscripts, so neither is used yet.
     */
    @Serializable
    data class Citation(
        val url: String? = null,
        val snippet: String? = null,
        val number: Int? = null,
        val favicon: String? = null,
        val start_index: Int? = null,
        val end_index: Int? = null,
    )

    private val citationJson = Json { ignoreUnknownKeys = true }

    /** A result URL's host, or null when it does not parse; BraveWebSearchTool's sources use it too. */
    internal fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()
}
