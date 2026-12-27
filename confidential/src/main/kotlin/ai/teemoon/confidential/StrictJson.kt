// Both apps open a dstack manifest by one rule (2026-12-24): what isn't plain JSON is "couldn't check".
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * JSON as kotlinx.serialization reads it, and what it lets pass refused, for one answer on both apps (the iPhone's StrictJSON.swift does the same over Foundation's decoder):
 * - A name twice in one object. dstack's setup refuses that for the names it knows, and `pre_launch_script` is none of them; its start script then runs what jq reads,
 *   the last. A reader that keeps the first would say there is no start script.
 * - A word without quotes that is no JSON value (`NaN`, `01`, `True`), and a number no double holds, too big or too small.
 * - A raw control character in a text, half a surrogate pair, more than 64 levels.
 */
internal object StrictJson {
    /** [text] as one JSON value; null when it is anything else. */
    fun parse(text: String): JsonElement? = runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { membersWritten(text) == members(it, 0) }

    private const val MAX_DEPTH = 64
    private val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?(?:[eE][+-]?[0-9]+)?")

    /** How many members [text], which kotlinx has read, writes: the colons outside its strings. Null for a raw control character inside one. */
    private fun membersWritten(text: String): Int? {
        var count = 0
        var inString = false
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c == '"') inString = !inString
            else if (!inString) { if (c == ':') count++ }
            else if (c < ' ') return null
            else if (c == '\\') i++
        }
        return count
    }

    /** How many members [value] and all in it have, [depth] levels down; null for one that is refused. */
    private fun members(value: JsonElement, depth: Int): Int? {
        if (depth > MAX_DEPTH) return null
        return when (value) {
            is JsonObject -> value.entries.fold(value.size as Int?) { sum, (name, one) -> if (sum == null || !isWhole(name)) null else members(one, depth + 1)?.plus(sum) }
            is JsonArray -> value.fold(0 as Int?) { sum, one -> if (sum == null) null else members(one, depth + 1)?.plus(sum) }
            JsonNull -> 0
            is JsonPrimitive -> if (if (value.isString) isWhole(value.content) else value.content == "true" || value.content == "false" || isNumber(value.content)) 0 else null
        }
    }

    private fun isNumber(text: String): Boolean {
        if (!NUMBER.matches(text)) return false
        val held = text.toDouble()
        return held.isFinite() && (held != 0.0 || text.takeWhile { it != 'e' && it != 'E' }.none { it in '1'..'9' })
    }

    /** No half of a surrogate pair without its other. */
    private fun isWhole(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c.isLowSurrogate() || c.isHighSurrogate() && (i == text.length || !text[i++].isLowSurrogate())) return false
        }
        return true
    }
}
