// reply-markers (the maintainer approved on the review page, 2026-11-06, exactly as written): the words for
// conformance/reply-machine.json's marker ids. The ids are the kit's; the words live here and nowhere else.
package ai.teemoon.app

import ai.teemoon.chat.ReplyMarker
import ai.teemoon.inference.ThinkingContentParser

object ReplyMarkerCopy {
    const val DIDNT_FINISH = "this reply didn't finish."
    const val STOPPED = "you stopped this reply."
    const val CUT_SHORT = "this reply was cut short."
    const val DECRYPT_FAILED = "this reply couldn't be decrypted, so it isn't shown."

    // sent-before-confirmed-mark (the maintainer approved on the review page, 2026-11-06, exact): a reply sent sealed while
    // near.ai's hardware was still being checked; a pass removes the mark.
    const val SENT_WHILE_CHECKING = "sent while near.ai's hardware was still being checked"
    const val CHECK_FAILED_AFTER_SEND = "near.ai's hardware failed its check after this was sent. treat this reply as not private."
    /** Approved 2026-12-26, the iPhone's words: sent with "send anyway" over a check that ended without an answer. */
    const val SENT_UNCONFIRMED = "sent without a finished hardware check. nothing failed."

    fun text(id: String): String? = when (id) {
        ai.teemoon.chat.SentBeforeConfirmed.Mark.SENT_WHILE_CHECKING.rawValue -> SENT_WHILE_CHECKING
        ai.teemoon.chat.SentBeforeConfirmed.Mark.CHECK_FAILED_AFTER_SEND.rawValue -> CHECK_FAILED_AFTER_SEND
        ai.teemoon.chat.SentBeforeConfirmed.Mark.SENT_UNCONFIRMED.rawValue -> SENT_UNCONFIRMED
        ReplyMarker.DIDNT_FINISH.rawValue -> DIDNT_FINISH
        ReplyMarker.STOPPED.rawValue -> STOPPED
        ReplyMarker.CUT_SHORT.rawValue -> CUT_SHORT
        ReplyMarker.DECRYPT_FAILED.rawValue -> DECRYPT_FAILED
        else -> null
    }

    /**
     * Retry is offered where the turn left no answer: "didn't finish" (reply-markers), a reply that couldn't be decrypted (2026-12-25), and a reply stopped before a word of its answer [text] showed
     * (2026-12-24: that chat had a question, no answer and no way to ask it again but typing it). iOS port pending (1.2.2) for the second.
     */
    fun offersRetry(id: String?, text: String): Boolean = id == ReplyMarker.DIDNT_FINISH.rawValue || id == ReplyMarker.DECRYPT_FAILED.rawValue || (id == ReplyMarker.STOPPED.rawValue && !answers(text))

    private fun answers(text: String): Boolean = ThinkingContentParser.parse(text).let { it.answer ?: if (it.thinking == null) text else null }?.isNotBlank() == true
}

/** The mark under a reply by its stored value (reply-machine.json `lines`): its id, and whether it is drawn red, which only a failure is. */
internal fun sentMarkOf(stored: String?): Pair<String, Boolean>? =
    ai.teemoon.chat.SentBeforeConfirmed.mark(stored)?.let { it.rawValue to (it == ai.teemoon.chat.SentBeforeConfirmed.Mark.CHECK_FAILED_AFTER_SEND) }
