// ports: teemoon/Chat/ThreadListTitle.swift (iOS v1.2.0)
//
// A chat's name, at display: rule and cases in conformance/rowtitle.json (the maintainer 2026-11-24); iOS runs the same file.
package ai.teemoon.chat

/**
 * The name of a chat in the list and in its header. The title is DERIVED here, never stored blank: an image-only send
 * has no words, and since 1.1.0 it left a blank row (iOS) or a stored "image" / "N images" that then beat the later
 * text (Android). Assistant and system messages never supply it.
 */
object ThreadListTitle {
    data class Turn(val role: String, val content: String)

    /** The owner's word for a chat whose user sent only images. */
    const val IMAGE_ONLY = "image"
    const val UNTITLED = "untitled"

    private val autoImageTitle = Regex("image|[0-9]+ images")

    /**
     * Android only: before this rule a send of images alone stored "image" / "N images" as the thread's title, first
     * write wins. A stored title that is exactly one of those is the app's placeholder, not a name — it counts as NO
     * title, so the first user text shows. No migration: the stored row is left as it is.
     */
    fun isAutoImageTitle(title: String): Boolean = autoImageTitle.matches(title)

    /** Never fall back on null alone: an image-only send used to store "" (the blank rows of 1.1.0). */
    fun text(title: String?, messages: Iterable<Turn>): String {
        if (title != null && title.trim().isNotEmpty() && !isAutoImageTitle(title)) return title
        return messageText(messages) ?: UNTITLED
    }

    /** The rule without a stored title: first user text, trimmed; else "image" if the user sent anything; else null. */
    fun messageText(messages: Iterable<Turn>): String? {
        var sawUser = false
        for (turn in messages) {
            if (turn.role != "user") continue
            sawUser = true
            val text = turn.content.trim()
            if (text.isNotEmpty()) return text
        }
        return if (sawUser) IMAGE_ONLY else null
    }

    /** The list row, from the one query's answer ([ThreadFirstUser]); no row at all is a chat with no user message. */
    fun text(title: String?, first: ThreadFirstUser?): String = text(title, first.turns())

    /** The header: the same rule, but "chat" where the list says "untitled" (iOS ChatView.chatTitle). */
    fun header(title: String?, first: ThreadFirstUser?): String {
        if (title != null && title.trim().isNotEmpty() && !isAutoImageTitle(title)) return title
        return messageText(first.turns()) ?: "chat"
    }

    private fun ThreadFirstUser?.turns(): List<Turn> = when {
        this == null || !sawUser -> emptyList()
        else -> listOf(Turn("user", content.orEmpty()))
    }
}
