// ports: teemoon/Chat/Search/ChatListSession.swift (iOS v1.3.2)
package ai.teemoon.chat.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The chat-list search box survives leaving the list; the app owns one instance (iOS: a shared singleton). */
class ChatListSearchMemory {
    var query: String = ""
    /**
     * android-only: opens of the list that start clean — the import's "show chats", whose new chats an old search
     * could hide (the emulator import run, 2026-11-06). The list re-keys its search box and scroll on this count.
     */
    var freshOpens: Int = 0
        private set
    fun openFresh() { query = ""; freshOpens++ }
}

class TranscriptDeepLink {
    data class Target(val threadID: String, val messageID: String, val fraction: Double, val word: String, val stamp: Int)
    data class Match(val messageID: String, val fraction: Double)

    var stamp: Int = 0
        private set
    private val waiting = MutableStateFlow<Target?>(null)
    val pending: StateFlow<Target?> = waiting.asStateFlow()

    fun deposit(threadID: String, messageID: String, fraction: Double = 0.0, word: String = "") {
        stamp += 1
        waiting.value = Target(threadID, messageID, if (fraction.isFinite()) fraction.coerceIn(0.0, 1.0) else 0.0, word, stamp)
    }

    fun consume(threadID: String): Target? {
        val target = waiting.value?.takeIf { it.threadID == threadID } ?: return null
        waiting.value = null
        return target
    }

    companion object {
        private const val JUNK = "…"
        private fun isJunk(c: Char) = c.isWhitespace() || JUNK.indexOf(c) >= 0

        fun matchedWord(snippet: String): String =
            snippet.substringAfter(ChatSearchIndex.HIGHLIGHT_OPEN, "").substringBefore(ChatSearchIndex.HIGHLIGHT_CLOSE)

        fun firstMatch(query: String, messages: List<Pair<String, String>>): Match? {
            if (query.isEmpty()) return null
            return messages.firstNotNullOfOrNull { (id, content) ->
                content.indexOf(query, ignoreCase = true).takeIf { it >= 0 }?.let { Match(id, it.toDouble() / content.length) }
            }
        }

        /** Where the highlighted term sits in the message, 0…1 — by locating the snippet's core text, then offsetting to the first highlight. */
        fun matchFraction(snippet: String, content: String): Double {
            if (content.isEmpty()) return 0.0
            val deClosed = snippet.replace(ChatSearchIndex.HIGHLIGHT_CLOSE, "")
            val open = deClosed.indexOf(ChatSearchIndex.HIGHLIGHT_OPEN)
            val prefixLength = if (open >= 0) open else 0
            val core = deClosed.replace(ChatSearchIndex.HIGHLIGHT_OPEN, "")
            val trimmedCore = core.trim(::isJunk)
            if (trimmedCore.isEmpty()) return 0.0
            val coreStart = content.indexOf(trimmedCore)
            if (coreStart < 0) return 0.0
            val headJunk = core.takeWhile(::isJunk).length
            val offsetInCore = maxOf(0, prefixLength - headJunk)
            return ((coreStart + offsetInCore).toDouble() / content.length).coerceIn(0.0, 1.0)
        }
    }
}
