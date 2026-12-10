// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.2.0; titlesTried, completedReplies, titleTurnEnd, requestTitleIfDue's inputs)
//
// The pieces of the generated-title wiring that are plain state, so they are tested without a chat (ChatTitleWiringTest);
// ChatViewModel.requestTitleIfDue is the one place that reads them.
package ai.teemoon.app

import ai.teemoon.chat.ChatTitleTrigger
import ai.teemoon.chat.ReplyState
import ai.teemoon.chat.ReplyStatus
import java.util.concurrent.ConcurrentHashMap

/** Chats a title was asked for since launch: one request each (docs/CHAT_TITLES.md); one lost on the way gets one retry (ChatViewModel.retryDroppedTitle, iOS). iOS: a static Set. */
object ChatTitlesThisLaunch {
    private val tried = ConcurrentHashMap.newKeySet<String>()
    fun contains(threadId: String) = threadId in tried
    fun add(threadId: String) { tried += threadId }
    /** A title lost on the way is asked once more (iOS: titlesTried.remove before the retry). */
    fun remove(threadId: String) { tried -= threadId }
    /** Tests only. */
    fun reset() = tried.clear()
}

/** iOS `ChatViewModel.titleTurnEnd`: complete is complete; a stop or an interrupt is cancelled; anything else failed. */
internal fun titleTurnEnd(ended: ReplyState): ChatTitleTrigger.TurnEnd = when (ended) {
    ReplyState.COMPLETE -> ChatTitleTrigger.TurnEnd.COMPLETE
    ReplyState.STOPPED, ReplyState.INTERRUPTED -> ChatTitleTrigger.TurnEnd.CANCELLED
    else -> ChatTitleTrigger.TurnEnd.FAILED
}

/** Completed assistant replies with text; a row from before the status column (null) is complete (iOS `completedReplies`). */
internal fun completedReplies(messages: List<ChatMessage>): Int = messages.count {
    it.role == "assistant" && it.toolCall == null && (it.status == null || it.status == ReplyStatus.COMPLETE.rawValue) && it.text.isNotBlank()
}
