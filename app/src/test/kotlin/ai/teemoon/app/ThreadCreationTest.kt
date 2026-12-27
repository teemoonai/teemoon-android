package ai.teemoon.app

// ports: teemoon/Views/Chat/ChatsListView.swift (iOS v1.3.0; an empty thread is never listed; "new chat" with nothing typed is a no-op)
import ai.teemoon.chat.ChatDao
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.ThreadPreview
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ThreadCreationTest {
    private class Dao : ChatDao {
        val threads = mutableListOf<ThreadEntity>(); val messages = mutableListOf<MessageEntity>()
        override fun observeThreads() = flowOf(threads.toList())
        override fun observeThreadsWithMessages() = flowOf(threads.filter { t -> messages.any { it.threadId == t.id } })
        override fun observeMessages(threadId: String) = flowOf(messages.filter { it.threadId == threadId })
        override suspend fun messages(threadId: String) = messages.filter { it.threadId == threadId }
        override suspend fun upsertThread(thread: ThreadEntity) { threads.removeAll { it.id == thread.id }; threads += thread }
        override suspend fun upsertMessage(message: MessageEntity) { messages += message }
        override suspend fun updateContent(id: String, content: String) {}
        override suspend fun setTitle(id: String, title: String) {}
        override suspend fun deleteThread(id: String) { threads.removeAll { it.id == id } }
        override suspend fun deleteAllThreads() { threads.clear() }
        override suspend fun deleteAllMessages() { messages.clear() }
        override suspend fun deleteMessages(ids: List<String>) { messages.removeAll { it.id in ids } }
        override suspend fun rewriteSentBeforeConfirmed(from: String, to: String?): Int { var n = 0; messages.replaceAll { if (it.sentBeforeConfirmed == from) { n++; it.copy(sentBeforeConfirmed = to) } else it }; return n }
        override suspend fun setTimestamp(id: String, timestamp: Long) { messages.replaceAll { if (it.id == id) it.copy(timestamp = timestamp) else it } }
        override suspend fun setSealed(id: String, sealed: Boolean) { messages.replaceAll { if (it.id == id) it.copy(isE2EE = sealed) else it } }
        override suspend fun setSentMark(id: String, mark: String?) { messages.replaceAll { if (it.id == id) it.copy(sentBeforeConfirmed = mark) else it } }
        override fun observePreviews() = flowOf(emptyList<ThreadPreview>())
        override fun observeFirstUserTexts() = flowOf(emptyList<ai.teemoon.chat.ThreadFirstUser>())
        override suspend fun threadIdsWithContent(needle: String) = emptyList<String>()
        override suspend fun threadIdsSealedBetween(fromMs: Long, untilMs: Long) = emptyList<String>()
        override suspend fun indexableMessageIds() = emptyList<String>()
        override suspend fun messagesByIds(ids: List<String>) = emptyList<MessageEntity>()
        override suspend fun startThread(thread: ThreadEntity, first: MessageEntity) {}
        override suspend fun setTitleIfNone(id: String, title: String) {}
        override suspend fun thread(id: String): ai.teemoon.chat.ThreadEntity? = null
        override suspend fun bumpThreadActivity(id: String, at: Long) { threads.replaceAll { if (it.id == id) it.copy(timestamp = maxOf(it.timestamp, at)) else it } }
        override suspend fun backfillThreadActivity() {}
        override suspend fun setTitleIf(id: String, title: String, source: String, oldTitle: String?, oldSource: String?): Int = 0
        override suspend fun rename(id: String, title: String?): Int = 0
        override suspend fun insertAttachments(attachments: List<ai.teemoon.chat.AttachmentEntity>) {}
        override suspend fun attachmentsFor(messageIds: List<String>) = emptyList<ai.teemoon.chat.AttachmentEntity>()
        override fun observeAttachments(threadId: String) = kotlinx.coroutines.flow.flowOf(emptyList<ai.teemoon.chat.AttachmentEntity>())
        override suspend fun attachmentPaths() = emptyList<String>()
        override suspend fun threadExists(id: String) = threads.any { it.id == id }
        override suspend fun insertThread(thread: ThreadEntity) { threads += thread }
        override suspend fun insertMessages(messages: List<MessageEntity>) { this.messages += messages }
    }

    @Test fun newChatReusesAnEmptyCurrentThreadAndMintsOneOtherwise() = runTest {
        val dao = Dao(); val repo = ChatRepository(dao); var n = 0
        val first = repo.newOrCurrentThread(null, 1L) { "t-${++n}" }
        assertEquals("t-1", first)
        // Nothing typed yet: "new chat" again is the same thread, not a second empty row.
        assertEquals("t-1", repo.newOrCurrentThread(first, 2L) { "t-${++n}" })
        assertEquals(1, dao.threads.size)
        dao.upsertMessage(MessageEntity(id = "m1", threadId = first, role = "user", content = "hi", timestamp = 3L))
        assertEquals("t-2", repo.newOrCurrentThread(first, 4L) { "t-${++n}" })
    }
}
