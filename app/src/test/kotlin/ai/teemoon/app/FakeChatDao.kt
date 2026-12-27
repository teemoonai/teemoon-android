// An in-memory ChatDao that keeps Room's foreign key: a message for a thread that isn't there throws, and deleting a
// thread deletes its messages (CASCADE). Shared by the store-facing view-model tests.
package ai.teemoon.app

import ai.teemoon.chat.ChatDao
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.ThreadFirstUser
import ai.teemoon.chat.ThreadPreview
import kotlinx.coroutines.flow.flowOf

/** Room's FOREIGN KEY, kept: see the file comment. */
internal class FakeChatDao : ChatDao {
    val threads = mutableListOf<ThreadEntity>(); val messages = mutableListOf<MessageEntity>()
    /** The attachments table: its message_id is a FOREIGN KEY with CASCADE, so every message delete takes its rows. */
    val attachments = mutableListOf<ai.teemoon.chat.AttachmentEntity>()
    private fun cascade() { attachments.removeAll { a -> messages.none { it.id == a.messageId } } }
    override fun observeThreads() = flowOf(threads.toList())
    override fun observeThreadsWithMessages() = flowOf(threads.filter { t -> messages.any { it.threadId == t.id } })
    override fun observeMessages(threadId: String) = flowOf(messages.filter { it.threadId == threadId })
    override suspend fun messages(threadId: String) = messages.filter { it.threadId == threadId }.sortedBy { it.timestamp }
    override suspend fun upsertThread(thread: ThreadEntity) { threads.removeAll { it.id == thread.id }; threads += thread }
    override suspend fun upsertMessage(message: MessageEntity) {
        // Room: the message's thread is a FOREIGN KEY (CASCADE on delete); a write to a deleted thread throws
        check(threads.any { it.id == message.threadId }) { "FOREIGN KEY constraint failed" }
        messages.removeAll { it.id == message.id }; messages += message }
    override suspend fun updateContent(id: String, content: String) {}
    override suspend fun setTitle(id: String, title: String) {}
    override suspend fun deleteThread(id: String) { threads.removeAll { it.id == id }; messages.removeAll { it.threadId == id }; cascade() }
    override suspend fun deleteAllThreads() { threads.clear() }
    override suspend fun deleteAllMessages() { messages.clear(); cascade() }
    /** The next message deletes throw (a store that can't take a row out). */
    var failDeletes = false
    /** Deletes wait on this, and a test never completes it: the process is killed before they land. */
    var deletesNeverLand: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    override suspend fun deleteMessages(ids: List<String>) { deletesNeverLand?.await(); if (failDeletes) throw IllegalStateException("the store refused the delete"); messages.removeAll { it.id in ids }; cascade() }
    override suspend fun rewriteSentBeforeConfirmed(from: String, to: String?): Int { var n = 0; messages.replaceAll { if (it.sentBeforeConfirmed == from) { n++; it.copy(sentBeforeConfirmed = to) } else it }; return n }
    override suspend fun setTimestamp(id: String, timestamp: Long) { messages.replaceAll { if (it.id == id) it.copy(timestamp = timestamp) else it } }
    override suspend fun setSealed(id: String, sealed: Boolean) { messages.replaceAll { if (it.id == id) it.copy(isE2EE = sealed) else it } }
    override suspend fun setSentMark(id: String, mark: String?) { messages.replaceAll { if (it.id == id) it.copy(sentBeforeConfirmed = mark) else it } }
    override fun observePreviews() = flowOf(emptyList<ThreadPreview>())
    override fun observeFirstUserTexts() = flowOf(emptyList<ThreadFirstUser>())
    override suspend fun threadIdsWithContent(needle: String) = emptyList<String>()
    override suspend fun threadIdsSealedBetween(fromMs: Long, untilMs: Long) = emptyList<String>()
    override suspend fun indexableMessageIds() = emptyList<String>()
    override suspend fun messagesByIds(ids: List<String>) = messages.filter { it.id in ids }
    override suspend fun startThread(thread: ThreadEntity, first: MessageEntity) {}
    override suspend fun setTitleIfNone(id: String, title: String) {}
    override suspend fun thread(id: String) = threads.firstOrNull { it.id == id }
    override suspend fun bumpThreadActivity(id: String, at: Long) { threads.replaceAll { if (it.id == id) it.copy(timestamp = maxOf(it.timestamp, at)) else it } }
    override suspend fun backfillThreadActivity() { threads.replaceAll { t -> messages.filter { it.threadId == t.id }.maxOfOrNull { it.timestamp }?.let { t.copy(timestamp = it) } ?: t } }
    override suspend fun setTitleIf(id: String, title: String, source: String, oldTitle: String?, oldSource: String?): Int {
        var n = 0; threads.replaceAll { if (it.id == id && it.title == oldTitle && it.titleSource == oldSource) { n++; it.copy(title = title, titleSource = source) } else it }; return n }
    override suspend fun rename(id: String, title: String?): Int { var n = 0; threads.replaceAll { if (it.id == id) { n++; it.copy(title = title, titleSource = "manual") } else it }; return n }
    override suspend fun insertAttachments(attachments: List<ai.teemoon.chat.AttachmentEntity>) {
        attachments.forEach { a -> check(messages.any { it.id == a.messageId }) { "FOREIGN KEY constraint failed" } }
        this.attachments += attachments }
    override suspend fun attachmentsFor(messageIds: List<String>) = attachments.filter { it.messageId in messageIds }.sortedWith(compareBy({ it.messageId }, { it.idx }))
    override fun observeAttachments(threadId: String) = flowOf(attachments.filter { a -> messages.any { it.id == a.messageId && it.threadId == threadId } })
    override suspend fun attachmentPaths() = attachments.map { it.path }
    /** The store does not answer whether a chat is there: the lookup throws. */
    var failThreadLookups = false
    override suspend fun threadExists(id: String): Boolean { if (failThreadLookups) throw IllegalStateException("the store did not answer"); return threads.any { it.id == id } }
    override suspend fun insertThread(thread: ThreadEntity) { threads += thread }
    override suspend fun insertMessages(messages: List<MessageEntity>) { this.messages += messages }
}
