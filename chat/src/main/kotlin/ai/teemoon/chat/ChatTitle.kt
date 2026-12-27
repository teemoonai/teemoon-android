// ports: teemoon/Chat/ChatTitle.swift (iOS v1.3.0)
//
// Generated chat titles (docs/CHAT_TITLES.md): the request's prompt, the reply's sanitiser, when a request is sent and what a
// returned title may overwrite. Plain rules; the fixture is conformance/vendor/chattitles.json (kit chattitles 0.2.1,
// ChatTitleKitTest). Nothing here sends a request or touches the store: the trigger wiring and rename are later slices.
package ai.teemoon.chat

import ai.teemoon.inference.ThinkingContentParser
import java.text.BreakIterator
import java.util.Locale

/** Where a chat's stored title came from. A stored title with no source predates titles and was imported. */
enum class ChatTitleSource(val raw: String) {
    GENERATED("generated"), MANUAL("manual"), IMPORTED("imported");

    companion object { fun fromRaw(raw: String?): ChatTitleSource? = entries.firstOrNull { it.raw == raw } }
}

/**
 * Swift's `Character` is a grapheme cluster and every count and cut in the rules ("six words", "twenty characters",
 * `prefix(1500)`) is in Characters, so a decomposed "e" + accent is one. The JVM's `String.length` counts UTF-16 units,
 * so the rules split into clusters first ([BreakIterator]; ICU-backed on Android).
 */
private fun clusters(s: String): List<String> {
    val out = ArrayList<String>()
    val it = BreakIterator.getCharacterInstance(Locale.ROOT)
    it.setText(s)
    var start = it.first()
    var end = it.next()
    while (end != BreakIterator.DONE) { out += s.substring(start, end); start = end; end = it.next() }
    return out
}

/** The first [n] Characters (grapheme clusters) of [s], as Swift's `prefix(n)` cuts: never half an emoji or a surrogate pair. */
object Graphemes {
    fun prefix(s: String, n: Int): String = if (s.length <= n) s else clusters(s).take(n).joinToString("")
}

private fun first(c: String): Int = c.codePointAt(0)

/** Foundation's `.whitespacesAndNewlines`: Zs, tab, the line breaks. */
private fun isSpaceOrNewline(c: String): Boolean {
    val cp = first(c)
    return Character.getType(cp) == Character.SPACE_SEPARATOR.toInt() || cp == 9 || cp in 0xA..0xD || cp == 0x85 || cp == 0x2028 || cp == 0x2029
}

/** Swift `Character.isWhitespace`: the Unicode White_Space property of the first scalar. */
private fun isWhiteSpace(c: String): Boolean {
    val cp = first(c)
    return cp in 9..13 || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || cp in 0x2000..0x200A ||
        cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000
}

/** Swift `Character.isNewline`: LF, VT, FF, CR, CRLF, NEL, LS, PS. */
private fun isNewline(c: String): Boolean = c == "\r\n" || (c.codePointCount(0, c.length) == 1 && first(c).let { it in 0xA..0xD || it == 0x85 || it == 0x2028 || it == 0x2029 })

/** Swift `Character.isLetter || isNumber`, read off the first scalar's general category. */
private fun isLetterOrNumber(c: String): Boolean = when (Character.getType(first(c)).toByte()) {
    Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER, Character.OTHER_LETTER,
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
    else -> false
}

private fun prefixClusters(s: String, n: Int): String = clusters(s).take(n).joinToString("")

object ChatTitlePrompt {
    const val system = "Write a title for this chat in at most 6 words. Use the language the user wrote in. Lowercase. No quotes, no emoji, no ending punctuation. Reply with the title only."
    const val maxTokens = 1024  // room for a model that thinks first (docs/CHAT_TITLES.md)
    const val cut = 1500
    const val separator = "\n\n---\n\n"
    const val imageOnly = "[image]"

    /** The user message: the first user text (or "[image]"), the separator, the first reply's answer without reasoning. */
    fun user(firstUserText: String, firstReply: String): String {
        val u = firstUserText.dropWhile { isSpaceOrNewline(it.toString()) }.dropLastWhile { isSpaceOrNewline(it.toString()) }
        val answer = ThinkingContentParser.parse(firstReply).answer ?: ""
        return prefixClusters(u.ifEmpty { imageOnly }, cut) + separator + prefixClusters(answer, cut)
    }
}

object ChatTitleSanitiser {
    const val maxWords = 6
    const val maxUnspacedCharacters = 20
    const val maxCharacters = 60
    val rejected = setOf("title", "untitled", "new chat", "chat", "image")

    private val labels = listOf("chat title:", "title:", "subject:")
    private val leaders = setOf("#", "-", "*", ">")
    private val wrappers = setOf("\"", "'", "\u201C", "\u201D", "\u2018", "\u2019", "\u300C", "\u300D", "\u00AB", "\u00BB", "`", "*", "_")
    private val enders = setOf(".", "!", "?", ":", ";", ",", "\u2026")

    /** The title in a model's reply, or null when the reply holds none (the chat keeps its rule). */
    fun title(reply: String): String? {
        // 1. Reasoning out; a reasoning-only reply is empty (reasoning never becomes the title).
        val answer = ThinkingContentParser.parse(reply).answer ?: return null
        // 2. The first non-empty line.
        var s = clusters(answer).fold(mutableListOf(StringBuilder())) { lines, c ->
            if (isNewline(c)) lines += StringBuilder() else lines.last().append(c); lines
        }.map { trimSpaces(it.toString()) }.firstOrNull { it.isNotEmpty() } ?: return null
        // 3. A label, then list and heading marks.
        val lower = s.lowercase()
        for (label in labels) if (lower.startsWith(label)) { s = clusters(s).drop(label.length).joinToString(""); break }
        s = clusters(s).dropWhile { it in leaders || it == " " }.joinToString("")
        // 4. Surrounding quotes and marks.
        s = trimmed(s)
        // 5. Emoji: pictographs above Latin-1, variation selectors, joiners, keycaps.
        s = removeEmoji(s)
        // 6. One space between words; no ending punctuation.
        s = clusters(s).fold(mutableListOf(StringBuilder())) { words, c ->
            if (isWhiteSpace(c)) words += StringBuilder() else words.last().append(c); words
        }.map { it.toString() }.filter { it.isNotEmpty() }.joinToString(" ")
        s = clusters(s).dropLastWhile { it in enders || it == " " }.joinToString("")
        s = trimmed(s)
        // 7. Lowercase.
        s = s.lowercase()
        // 9a. A long run with no space is a URL or a token dump, not a title.
        if (!s.contains(" ") && clusters(s).size > maxCharacters) return null
        // 8. Six words, or twenty characters of unspaced script; sixty characters at most, at a word boundary.
        if (s.contains(" ")) {
            s = s.split(" ").filter { it.isNotEmpty() }.take(maxWords).joinToString(" ")
        } else if (clusters(s).size > maxUnspacedCharacters) {
            s = prefixClusters(s, maxUnspacedCharacters)
        }
        if (clusters(s).size > maxCharacters) {
            val words = ArrayList<String>()
            for (w in s.split(" ").filter { it.isNotEmpty() }) {
                if (clusters((words + w).joinToString(" ")).size > maxCharacters) break
                words += w
            }
            s = words.joinToString(" ")
        }
        // 9b. Nothing a person would call a title.
        return s.takeIf { clusters(it).any(::isLetterOrNumber) && it !in rejected }
    }

    /** Foundation's `.whitespaces`: Zs and tab. */
    private fun trimSpaces(s: String): String =
        clusters(s).dropWhile { isSpaceNotNewline(it) }.dropLastWhile { isSpaceNotNewline(it) }.joinToString("")

    private fun isSpaceNotNewline(c: String) = Character.getType(first(c)) == Character.SPACE_SEPARATOR.toInt() || first(c) == 9

    private fun removeEmoji(s: String): String {
        val out = StringBuilder()
        s.codePoints().forEach { if (!isEmojiPart(it)) out.appendCodePoint(it) }
        return out.toString()
    }

    /**
     * Swift: `isEmoji && value > 0xFF`, `isEmojiModifier`, U+FE00-FE0F, U+200D, U+20E3. The Emoji property is a table
     * ([EmojiTable]): the JVM and Android have no `isEmoji` scalar property on every API level we run (java.lang.Character's is JDK 21+),
     * and the digits, `#`, `*`, (c) and (r) carry it too, which the "above U+00FF" clause keeps in the title.
     */
    internal fun isEmojiPart(cp: Int): Boolean {
        if (cp > 0xFF && EmojiTable.isEmoji(cp)) return true
        if (cp in 0x1F3FB..0x1F3FF) return true
        return cp in 0xFE00..0xFE0F || cp == 0x200D || cp == 0x20E3
    }

    private fun trimmed(s: String): String =
        clusters(s).dropWhile { it in wrappers || isWhiteSpace(it) }.dropLastWhile { it in wrappers || isWhiteSpace(it) }.joinToString("")
}

/**
 * Unicode's Emoji property above U+00FF, as inclusive ranges (generated once from JDK 25's `Character.isEmoji`, Unicode 16;
 * `ChatTitleEmojiTest` holds this table to Unicode 16's published data, scalar by scalar, so a table that drifts fails there).
 */
internal object EmojiTable {
    private val ranges = intArrayOf(
        0x203C, 0x203C, 0x2049, 0x2049, 0x2122, 0x2122, 0x2139, 0x2139, 
        0x2194, 0x2199, 0x21A9, 0x21AA, 0x231A, 0x231B, 0x2328, 0x2328, 
        0x23CF, 0x23CF, 0x23E9, 0x23F3, 0x23F8, 0x23FA, 0x24C2, 0x24C2, 
        0x25AA, 0x25AB, 0x25B6, 0x25B6, 0x25C0, 0x25C0, 0x25FB, 0x25FE, 
        0x2600, 0x2604, 0x260E, 0x260E, 0x2611, 0x2611, 0x2614, 0x2615, 
        0x2618, 0x2618, 0x261D, 0x261D, 0x2620, 0x2620, 0x2622, 0x2623, 
        0x2626, 0x2626, 0x262A, 0x262A, 0x262E, 0x262F, 0x2638, 0x263A, 
        0x2640, 0x2640, 0x2642, 0x2642, 0x2648, 0x2653, 0x265F, 0x2660, 
        0x2663, 0x2663, 0x2665, 0x2666, 0x2668, 0x2668, 0x267B, 0x267B, 
        0x267E, 0x267F, 0x2692, 0x2697, 0x2699, 0x2699, 0x269B, 0x269C, 
        0x26A0, 0x26A1, 0x26A7, 0x26A7, 0x26AA, 0x26AB, 0x26B0, 0x26B1, 
        0x26BD, 0x26BE, 0x26C4, 0x26C5, 0x26C8, 0x26C8, 0x26CE, 0x26CF, 
        0x26D1, 0x26D1, 0x26D3, 0x26D4, 0x26E9, 0x26EA, 0x26F0, 0x26F5, 
        0x26F7, 0x26FA, 0x26FD, 0x26FD, 0x2702, 0x2702, 0x2705, 0x2705, 
        0x2708, 0x270D, 0x270F, 0x270F, 0x2712, 0x2712, 0x2714, 0x2714, 
        0x2716, 0x2716, 0x271D, 0x271D, 0x2721, 0x2721, 0x2728, 0x2728, 
        0x2733, 0x2734, 0x2744, 0x2744, 0x2747, 0x2747, 0x274C, 0x274C, 
        0x274E, 0x274E, 0x2753, 0x2755, 0x2757, 0x2757, 0x2763, 0x2764, 
        0x2795, 0x2797, 0x27A1, 0x27A1, 0x27B0, 0x27B0, 0x27BF, 0x27BF, 
        0x2934, 0x2935, 0x2B05, 0x2B07, 0x2B1B, 0x2B1C, 0x2B50, 0x2B50, 
        0x2B55, 0x2B55, 0x3030, 0x3030, 0x303D, 0x303D, 0x3297, 0x3297, 
        0x3299, 0x3299, 0x1F004, 0x1F004, 0x1F0CF, 0x1F0CF, 0x1F170, 0x1F171, 
        0x1F17E, 0x1F17F, 0x1F18E, 0x1F18E, 0x1F191, 0x1F19A, 0x1F1E6, 0x1F1FF, 
        0x1F201, 0x1F202, 0x1F21A, 0x1F21A, 0x1F22F, 0x1F22F, 0x1F232, 0x1F23A, 
        0x1F250, 0x1F251, 0x1F300, 0x1F321, 0x1F324, 0x1F393, 0x1F396, 0x1F397, 
        0x1F399, 0x1F39B, 0x1F39E, 0x1F3F0, 0x1F3F3, 0x1F3F5, 0x1F3F7, 0x1F4FD, 
        0x1F4FF, 0x1F53D, 0x1F549, 0x1F54E, 0x1F550, 0x1F567, 0x1F56F, 0x1F570, 
        0x1F573, 0x1F57A, 0x1F587, 0x1F587, 0x1F58A, 0x1F58D, 0x1F590, 0x1F590, 
        0x1F595, 0x1F596, 0x1F5A4, 0x1F5A5, 0x1F5A8, 0x1F5A8, 0x1F5B1, 0x1F5B2, 
        0x1F5BC, 0x1F5BC, 0x1F5C2, 0x1F5C4, 0x1F5D1, 0x1F5D3, 0x1F5DC, 0x1F5DE, 
        0x1F5E1, 0x1F5E1, 0x1F5E3, 0x1F5E3, 0x1F5E8, 0x1F5E8, 0x1F5EF, 0x1F5EF, 
        0x1F5F3, 0x1F5F3, 0x1F5FA, 0x1F64F, 0x1F680, 0x1F6C5, 0x1F6CB, 0x1F6D2, 
        0x1F6D5, 0x1F6D7, 0x1F6DC, 0x1F6E5, 0x1F6E9, 0x1F6E9, 0x1F6EB, 0x1F6EC, 
        0x1F6F0, 0x1F6F0, 0x1F6F3, 0x1F6FC, 0x1F7E0, 0x1F7EB, 0x1F7F0, 0x1F7F0, 
        0x1F90C, 0x1F93A, 0x1F93C, 0x1F945, 0x1F947, 0x1F9FF, 0x1FA70, 0x1FA7C, 
        0x1FA80, 0x1FA89, 0x1FA8F, 0x1FAC6, 0x1FACE, 0x1FADC, 0x1FADF, 0x1FAE9, 
        0x1FAF0, 0x1FAF8,
    )

    fun isEmoji(cp: Int): Boolean {
        var lo = 0; var hi = ranges.size / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                cp < ranges[2 * mid] -> hi = mid - 1
                cp > ranges[2 * mid + 1] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }
}

/** When a title request is sent, checked as a turn ends. */
object ChatTitleTrigger {
    enum class TurnEnd { COMPLETE, FAILED, CANCELLED }

    data class State(
        val turnEnd: TurnEnd,
        /** Completed assistant replies in the thread, counting the one that just ended. */
        val completedReplies: Int,
        val storedTitle: String?,
        val source: ChatTitleSource?,
        val settingOn: Boolean,
        /** The send policy would send without asking or blocking. */
        val sendClear: Boolean,
        val triedThisLaunch: Boolean,
        /**
         * An earlier completed reply was due but its send was not clear (backlog #46): the first clear completed reply takes its
         * place. Without it a first reply sent on "send anyway" while a check ran passed the count with no title, and every later
         * reply counts 2 — the chat never got one. In the kit since chattitles 0.2.0.
         */
        val owed: Boolean = false,
    )

    fun shouldRequest(s: State): Boolean =
        s.turnEnd == TurnEnd.COMPLETE && (s.completedReplies == 1 || s.owed) && ChatTitleWrite.effectiveSource(s.storedTitle, s.source) == null &&
            !hasText(s.storedTitle) && s.settingOn && s.sendClear && !s.triedThisLaunch

    /** Due in every way but the send: the title is owed to the next completed reply whose send is clear (#46). */
    fun owesTitle(s: State): Boolean = !s.sendClear && shouldRequest(s.copy(sendClear = true))

    fun hasText(t: String?): Boolean = (t ?: "").any { !isSpaceOrNewline(it.toString()) }
}

/** What a returned title may overwrite: nothing a person or the importer wrote, and nothing already titled. */
object ChatTitleWrite {
    data class Applied(val title: String, val source: ChatTitleSource)

    /** A stored title with no source predates titles and came from the importer. */
    fun effectiveSource(title: String?, source: ChatTitleSource?): ChatTitleSource? =
        source ?: if (ChatTitleTrigger.hasText(title)) ChatTitleSource.IMPORTED else null

    /** The stored title and source after a generated title arrives; null when nothing changes. */
    fun apply(generated: String, storedTitle: String?, source: ChatTitleSource?): Applied? {
        if (effectiveSource(storedTitle, source) != null || ChatTitleTrigger.hasText(storedTitle)) return null
        return Applied(generated, ChatTitleSource.GENERATED)
    }
}
