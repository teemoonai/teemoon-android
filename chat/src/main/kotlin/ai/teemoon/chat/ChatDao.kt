package ai.teemoon.chat

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {

    @Query("SELECT * FROM threads ORDER BY timestamp DESC")
    fun observeThreads(): Flow<List<ThreadEntity>>

    /**
     * ChatsListView never shows an empty thread: on iOS "new chat" clears the current thread and a Thread is
     * only created by the first send. Here a row exists from "new chat" on (the chat screen needs an id), so the
     * LIST reads only threads that have a message.
     */
    @Query("SELECT * FROM threads WHERE id IN (SELECT DISTINCT threadId FROM messages) ORDER BY timestamp DESC")
    fun observeThreadsWithMessages(): Flow<List<ThreadEntity>>

    @Query("SELECT * FROM messages WHERE threadId = :threadId ORDER BY timestamp ASC")
    fun observeMessages(threadId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE threadId = :threadId ORDER BY timestamp ASC")
    suspend fun messages(threadId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertThread(thread: ThreadEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: MessageEntity)

    @Query("UPDATE messages SET content = :content WHERE id = :id")
    suspend fun updateContent(id: String, content: String)

    @Query("UPDATE threads SET title = :title WHERE id = :id")
    suspend fun setTitle(id: String, title: String)

    /** A chat is named once, by its first question; a title already there (an imported chat's own) stays. */
    @Query("UPDATE threads SET title = :title WHERE id = :id AND (title IS NULL OR title = '')")
    suspend fun setTitleIfNone(id: String, title: String)

    @Query("SELECT * FROM threads WHERE id = :id")
    suspend fun thread(id: String): ThreadEntity?

    /** A reply that ended moves its chat up the list ([ThreadActivity.BUMP_SQL]). */
    @Query(ThreadActivity.BUMP_SQL)
    suspend fun bumpThreadActivity(id: String, at: Long)

    /** The one-time pass for stores written before 1.2.2 ([ThreadActivity.BACKFILL_SQL]); [ThreadActivity.backfillOnce] runs it. */
    @Query(ThreadActivity.BACKFILL_SQL)
    suspend fun backfillThreadActivity()

    /**
     * A generated title's write, compare-and-set (iOS ChatViewModel.storeTitle, ChatTitleWrite): it lands only if the row
     * still holds the [oldTitle] and [oldSource] the rule was applied to, so a rename or import between the read and the
     * write wins. `IS` compares null to null. Returns the rows changed (0 or 1).
     */
    @Query("UPDATE threads SET title = :title, titleSource = :source WHERE id = :id AND title IS :oldTitle AND titleSource IS :oldSource")
    suspend fun setTitleIf(id: String, title: String, source: String, oldTitle: String?, oldSource: String?): Int

    /** A person's rename: the title ([null] when the field was cleared) and the source `manual` (CHAT_TITLES.md "Storage"). */
    @Query("UPDATE threads SET title = :title, titleSource = 'manual' WHERE id = :id")
    suspend fun rename(id: String, title: String?): Int

    @Query("DELETE FROM threads WHERE id = :id")
    suspend fun deleteThread(id: String)

    /** ThreadDeletion.deleteAll: threads and messages both — messages cascade, the explicit sweep is belt and braces. */
    @Query("DELETE FROM threads")
    suspend fun deleteAllThreads()
    @Query("DELETE FROM messages")
    suspend fun deleteAllMessages()

    /** Rows by exact id: a retry's old turn, a removed question, replaced replies. Nothing deletes by time (#65 lows2). */
    @Query("DELETE FROM messages WHERE id IN (:ids)")
    suspend fun deleteMessages(ids: List<String>)

    /** SentBeforeConfirmed.settle: every row still marked [from] takes [to]. Returns how many changed. */
    @Query("UPDATE messages SET sentBeforeConfirmed = :to WHERE sentBeforeConfirmed = :from")
    suspend fun rewriteSentBeforeConfirmed(from: String, to: String?): Int

    @Query("UPDATE messages SET timestamp = :timestamp WHERE id = :id")
    suspend fun setTimestamp(id: String, timestamp: Long)

    /** The question's sealed flag, set when its turn ends from what was sent (an UPDATE: a REPLACE would cascade its images away). */
    @Query("UPDATE messages SET isE2EE = :sealed WHERE id = :id")
    suspend fun setSealed(id: String, sealed: Boolean)

    /** What a message says of how it was sent ([MessageEntity.sentBeforeConfirmed]): written as it leaves ([gateSave]), and put back when it didn't. */
    @Query("UPDATE messages SET sentBeforeConfirmed = :mark WHERE id = :id")
    suspend fun setSentMark(id: String, mark: String?)

    /** Think Harder's new reply lands (iOS ReplySupersession .replace): the old one goes, in the same save. */
    @Transaction
    suspend fun supersede(oldIds: List<String>, questionId: String, askedAt: Long, reply: MessageEntity) {
        deleteMessages(oldIds)
        setTimestamp(questionId, askedAt)
        upsertMessage(reply)
    }

    /**
     * The gate save (the sealed-mark rule, 2026-12-18): the question marked sealed — timed [at] when it was not sealed yet,
     * its time never moved when it was — and the send's own reply row, created and sealed, in one transaction. Both say how the message
     * was sent, the reply's own [MessageEntity.sentBeforeConfirmed] (reply-machine.json persistedFields; on the reply's end alone until 2026-12-25).
     */
    @Transaction
    suspend fun gateSave(questionId: String, at: Long?, reply: MessageEntity) {
        setSealed(questionId, true)
        setSentMark(questionId, reply.sentBeforeConfirmed)
        at?.let { setTimestamp(questionId, it) }
        upsertMessage(reply)
    }

    /**
     * A question's write: a retry's old turn goes (the rows [ids], by exact id; none for a new question) and the question is
     * saved with its photos' rows, in ONE transaction — an observer of the chat never sees it with the question gone
     * (send-path review of the not-sent round, item 3), and a kill never leaves it stored without its photos (1.2.2).
     */
    @Transaction
    suspend fun replaceQuestion(ids: List<String>, question: MessageEntity, photos: List<AttachmentEntity>) {
        if (ids.isNotEmpty()) deleteMessages(ids)
        upsertMessage(question)
        if (photos.isNotEmpty()) insertAttachments(photos)
    }

    // MARK: chat search (ChatSearchReconciler's two fetches — identity first, then content for the missing rows only)

    /** Each thread's latest assistant reply — the list row's preview line (iOS ChatRowView.preview). */
    @Query("SELECT threadId, content FROM messages WHERE role = 'assistant' AND id IN (SELECT id FROM messages WHERE role = 'assistant' GROUP BY threadId HAVING MAX(timestamp)) ")
    fun observePreviews(): Flow<List<ThreadPreview>>

    /**
     * ThreadListTitle's input, for every thread in one read: the earliest user message with text (trimmed of ASCII
     * whitespace in SQL; ThreadListTitle trims again), and whether any user message exists. Reads no reply.
     */
    @Query("SELECT t.id AS threadId, " +
        "(SELECT m.content FROM messages m WHERE m.threadId = t.id AND m.role = 'user' " +
        "AND TRIM(m.content, ' ' || char(9) || char(10) || char(11) || char(12) || char(13)) <> '' ORDER BY m.timestamp ASC LIMIT 1) AS content, " +
        "EXISTS(SELECT 1 FROM messages m WHERE m.threadId = t.id AND m.role = 'user') AS sawUser FROM threads t")
    fun observeFirstUserTexts(): Flow<List<ThreadFirstUser>>

    /** The no-index fallback: threads with a message containing the text (iOS ChatsListView.fallbackFilteredThreads). */
    /** The exposure filter's candidates (1.1.2): chats holding a sealed message inside one incident window, [fromMs] inclusive, [untilMs] exclusive. */
    @Query("SELECT DISTINCT threadId FROM messages WHERE isE2EE = 1 AND timestamp >= :fromMs AND timestamp < :untilMs")
    suspend fun threadIdsSealedBetween(fromMs: Long, untilMs: Long): List<String>

    @Query("SELECT DISTINCT threadId FROM messages WHERE content LIKE '%' || :needle || '%'")
    suspend fun threadIdsWithContent(needle: String): List<String>

    /** Ids of every message that still belongs to a thread. The join is the orphan filter, done by the store. */
    @Query("SELECT m.id FROM messages m JOIN threads t ON t.id = m.threadId")
    suspend fun indexableMessageIds(): List<String>

    @Query("SELECT * FROM messages WHERE id IN (:ids)")
    suspend fun messagesByIds(ids: List<String>): List<MessageEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM threads WHERE id = :id)")
    suspend fun threadExists(id: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMessages(messages: List<MessageEntity>)

    /**
     * An imported chat (chat.imports): the thread and every message, or none of them. ABORT, not REPLACE: the writer
     * checked the thread is not here, and a clash would be a bug to surface, never a row to overwrite.
     */
    @Transaction
    suspend fun insertChat(thread: ThreadEntity, messages: List<MessageEntity>) {
        insertThread(thread)
        insertMessages(messages)
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertThread(thread: ThreadEntity)

    // MARK: images (IMAGES.md §1). Rows go with their message by ON DELETE CASCADE; files go by the store's sweep.

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAttachments(attachments: List<AttachmentEntity>)

    @Query("SELECT * FROM attachments WHERE message_id IN (:messageIds) ORDER BY message_id, idx")
    suspend fun attachmentsFor(messageIds: List<String>): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE message_id IN (SELECT id FROM messages WHERE threadId = :threadId) ORDER BY message_id, idx")
    fun observeAttachments(threadId: String): Flow<List<AttachmentEntity>>

    /** Every file a row still names: what the sweep keeps. */
    @Query("SELECT path FROM attachments")
    suspend fun attachmentPaths(): List<String>

    /** An imported chat with its images: the thread, every message and every attachment row, or none of them. */
    @Transaction
    suspend fun insertChat(thread: ThreadEntity, messages: List<MessageEntity>, attachments: List<AttachmentEntity>) {
        insertThread(thread)
        insertMessages(messages)
        if (attachments.isNotEmpty()) insertAttachments(attachments)
    }

    @Transaction
    suspend fun startThread(thread: ThreadEntity, first: MessageEntity) {
        upsertThread(thread)
        upsertMessage(first)
    }
}
