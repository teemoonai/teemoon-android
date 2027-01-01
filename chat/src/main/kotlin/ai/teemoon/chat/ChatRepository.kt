package ai.teemoon.chat

import ai.teemoon.chat.imports.ImportStore
import ai.teemoon.chat.imports.IngestedImage
import ai.teemoon.chat.search.ChatMessageRecord
import ai.teemoon.chat.search.ChatSearchService
import kotlinx.coroutines.flow.Flow

/**
 * Conversations, persisted. The only thing above this layer that knows Room exists.
 * [search] takes the incremental index hooks at the two sites that mutate chat
 * data here; the launch reconcile is what guarantees correctness, so a missed
 * hook is a stale index until next launch, never lost data.
 */
/** What the store does after a delete so the deleted text does not stay readable in its files (ChatDatabase.maintenance). */
fun interface StoreMaintenance { suspend fun afterDelete(all: Boolean) }

class ChatRepository(
    private val dao: ChatDao, private val search: ChatSearchService? = null, private val maintenance: StoreMaintenance? = null,
    /** Image files (IMAGES.md §1); null where nothing stores images (most tests). */
    private val files: AttachmentFiles? = null,
) : ImportStore {
    /** Where this store keeps image files, for the code that writes them (the import, the composer). */
    val attachmentFiles: AttachmentFiles? get() = files


    fun threads(): Flow<List<ThreadEntity>> = dao.observeThreads()

    /** The chats list: threads with at least one message (see [ChatDao.observeThreadsWithMessages]). */
    fun visibleThreads(): Flow<List<ThreadEntity>> = dao.observeThreadsWithMessages()

    /**
     * "new chat" while the current thread is still empty is a no-op on iOS (there is no thread to leave). Reuse the
     * empty one instead of minting another, so a launch or a tap never piles up invisible rows.
     */
    suspend fun newOrCurrentThread(currentId: String?, now: Long, newId: () -> String): String {
        if (currentId != null && dao.messages(currentId).isEmpty()) return currentId
        return createThread(newId(), now).id
    }
    fun messages(threadId: String): Flow<List<MessageEntity>> = dao.observeMessages(threadId)
    /** One message's text, by id (a search hit's landing point; android-only, 1.2.2): one row, never the whole chat. */
    suspend fun messageContent(id: String): String? = dao.messagesByIds(listOf(id)).firstOrNull()?.content
    suspend fun messageContents(threadId: String): List<Pair<String, String>> = dao.messages(threadId).map { it.id to it.content }
    fun previews(): Flow<List<ThreadPreview>> = dao.observePreviews()
    /** Each thread's first user text, for ThreadListTitle (the list row and the header). */
    fun firstUserTexts(): Flow<List<ThreadFirstUser>> = dao.observeFirstUserTexts()
    /** Only when the index cannot answer: a plain substring scan over message content. */
    suspend fun fallbackThreadsMatching(query: String): Set<String> = dao.threadIdsWithContent(query).toSet()

    /**
     * The exposure filter's input (1.1.2, [ExposureFilter]): each chat with a sealed message inside one of [windows], with all its
     * stored messages. Reads only those chats; the rule decides which of them are marked.
     */
    suspend fun exposureCandidates(windows: List<ai.teemoon.confidential.IncidentWindow.TimeWindow>): Map<String, List<MessageEntity>> {
        val ids = windows.flatMap { dao.threadIdsSealedBetween(it.fromMs, it.untilMs) }.toSortedSet()
        return ids.associateWith { dao.messages(it) }
    }

    /** Whether near.ai was used here, by what the store holds (a sealed message, an imported chat): the exposure filter's show rule ([NearAIHistory]). */
    suspend fun nearAIHistory(): NearAIHistory.History = NearAIHistory.read(dao)

    suspend fun createThread(id: String, now: Long): ThreadEntity =
        ThreadEntity(id = id, title = null, timestamp = now).also { dao.upsertThread(it) }

    suspend fun addMessage(
        id: String, threadId: String, role: String, content: String, now: Long,
        sourcesJson: String? = null, isE2EE: Boolean = false, generatingTimeMs: Long? = null,
        /** A reply's [MessageStatus], written by ReplyMachine's persistRow; null for a question. */
        status: String? = null, sentBeforeConfirmed: String? = null,
    ): MessageEntity = MessageEntity(
        id = id, threadId = threadId, role = role, content = content, timestamp = now,
        sourcesJson = sourcesJson, isE2EE = isE2EE, generatingTimeMs = generatingTimeMs, status = status, sentBeforeConfirmed = sentBeforeConfirmed,
    ).also {
        dao.upsertMessage(it)
        // A reply that ended moves its chat up the list (ThreadActivity); a question and the start placeholder don't.
        if (ThreadActivity.isActivity(role, status)) dao.bumpThreadActivity(threadId, now)
        search?.didWrite(ChatMessageRecord(it.id, it.threadId, it.role, it.timestamp, it.content))
    }

    suspend fun updateContent(id: String, content: String) = dao.updateContent(id, content)

    /** A question's sealed flag as its turn sent it (ChatViewModel's settle at the turn's end); no row, no write. */
    suspend fun setSealed(id: String, sealed: Boolean) = dao.setSealed(id, sealed)

    /** How a message says it was sent, put back when it never left; no row, no write. */
    suspend fun setSentMark(id: String, mark: String?) = dao.setSentMark(id, mark)

    /** A sealed send's gate save (ChatViewModel): the question marked (timed [at] if it was not sealed) and its reply row, one transaction. */
    suspend fun gateSave(questionId: String, at: Long?, reply: MessageEntity) = dao.gateSave(questionId, at, reply)

    /**
     * SEEDING ONLY (UiTestSeeding: a seeded chat stands for one written before 1.2.0). The send path no longer calls this:
     * iOS stores no title at send (it derives "first user text, else image" at display, ThreadListTitle, 1ba8d236), and a
     * stored first-words title with no source reads as IMPORTED to the generated-title rules (ChatTitleWrite.effectiveSource),
     * so a chat that carried one could never be titled. 1.2.0: new chats store nothing at send;
     * chats written before keep their stored title and source (no backfill, no migration).
     */
    suspend fun titleFromFirstMessage(threadId: String, text: String) {
        titleFrom(text)?.let { dao.setTitleIfNone(threadId, it) }
    }

    /** The row's title and source as stored NOW, for the generated-title trigger (a chat that is gone reads as null). */
    suspend fun thread(threadId: String): ThreadEntity? = dao.thread(threadId)

    /**
     * Writes a generated [title], checked against the row at WRITE time (iOS ChatViewModel.storeTitle): a rename or an
     * import that landed while the request ran wins ([ChatTitleWrite.apply]), and the write itself is a compare-and-set on
     * what the rule read, so a rename between the read and the write wins too. True when the title was stored.
     */
    suspend fun storeGeneratedTitle(threadId: String, title: String): Boolean {
        val row = dao.thread(threadId) ?: return false
        val write = ChatTitleWrite.apply(title, row.title, ChatTitleSource.fromRaw(row.titleSource)) ?: return false
        return dao.setTitleIf(threadId, write.title, write.source.raw, row.title, row.titleSource) == 1
    }

    /**
     * A person's rename (the rename sheet): the trimmed name, or no title when the field is blank; the source is `manual`
     * either way, so a cleared chat shows the first-words rule and is never auto-titled (CHAT_TITLES.md "Storage").
     */
    suspend fun rename(threadId: String, name: String?) { dao.rename(threadId, name?.trim()?.ifEmpty { null }) }

    /**
     * SentBeforeConfirmed.settle (iOS): when [recordKey]'s verdict settles, every row still open on it is
     * rewritten — pass clears the mark, a hard fail turns it into "failed|". Unsettled (or a soft outcome) changes nothing.
     */
    suspend fun settleSentBeforeConfirmed(recordKey: String, outcome: SentBeforeConfirmed.Outcome): Int {
        if (outcome == SentBeforeConfirmed.Outcome.UNSETTLED) return 0
        return SentBeforeConfirmed.open(recordKey).sumOf { dao.rewriteSentBeforeConfirmed(it, SentBeforeConfirmed.resolved(it, recordKey, outcome)) }
    }

    /** ReplyMachine's deleteRows: replies replaced or discarded, by id, with every delete's scrub. */
    suspend fun deleteReplies(ids: List<String>) {
        if (ids.isEmpty()) return
        dao.deleteMessages(ids)
        search?.didDelete(ids)
        afterDelete(all = false)
    }

    /** What [replaceQuestion] did: the ids it [dropped] (their phone-only marks may go now that the delete is durable), and the [photos]' rows. */
    class StoredQuestion(val dropped: List<String>, val photos: List<AttachmentEntity>)

    /**
     * A question's store write (ChatViewModel.send, hold): for a retry the old turn's rows [ids] deleted — by exact id, never by
     * time — and the question saved with its [images], in one transaction ([ChatDao.replaceQuestion]), with every delete's scrub
     * after it. The photos were a second write until 1.2.2: a kill between the two left a question asked with photos and
     * showing none, and its retry sent the text alone. A repository with no [files] keeps no image and returns no row.
     */
    suspend fun replaceQuestion(ids: List<String>, question: MessageEntity, images: List<NewAttachment> = emptyList()): StoredQuestion {
        val dropped = ids.filter { it != question.id }.distinct()
        val photos = storePhotos(question.id, images) { rows -> dao.replaceQuestion(ids, question, rows) }
        if (dropped.isNotEmpty()) search?.didDelete(dropped)
        search?.didWrite(ChatMessageRecord(question.id, question.threadId, question.role, question.timestamp, question.content))
        if (dropped.isNotEmpty()) afterDelete(all = false)
        return StoredQuestion(dropped, photos)
    }

    /** Every delete ends here: image files whose rows cascaded away go, then the store's own scrub. */
    private suspend fun afterDelete(all: Boolean) {
        files?.sweep { dao.attachmentPaths() }
        maintenance?.afterDelete(all)
    }

    /** A thread's images, by message (IMAGES.md §5). */
    fun attachments(threadId: String): Flow<List<AttachmentEntity>> = dao.observeAttachments(threadId)

    /** One image as the composer hands it over: pixels the isolated decoder re-encoded, and their thumbnail. */
    class NewAttachment(val mime: String, val width: Int, val height: Int, val bytes: ByteArray, val thumbnail: ByteArray)

    /**
     * A question's images (IMAGES.md §4): each file written to pending/ first, the rows written by [write] with the question's
     * own, then the files moved into place. Ids are random for a new send. Returns the rows as stored.
     *
     * ONE step, never cut off by the chat closing (review of 1.2.2): the file work could not be, but the insert between its
     * two halves could, and a question whose row was already stored (a held one, its chat left as it was held) kept its row
     * and lost its photos. And rows that could not be written (the chat deleted meanwhile, a store that refused) leave no
     * file: the pending ones counted as still being written, so no sweep of this process removed them. A pending file has its
     * row's name, so a kill between the rows and the move is finished by the launch sweep ([AttachmentFiles.sweep]).
     */
    private suspend fun storePhotos(messageId: String, images: List<NewAttachment>, write: suspend (List<AttachmentEntity>) -> Unit): List<AttachmentEntity> {
        val store = files
        if (store == null || images.isEmpty()) { write(emptyList()); return emptyList() }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            val rows = ArrayList<AttachmentEntity>(); val pending = ArrayList<Pair<java.io.File, String>>()
            try {
                store.work { images.forEachIndexed { i, img ->
                    val ext = if (img.mime == "image/png") "png" else "jpg"
                    val id = java.util.UUID.randomUUID().toString()
                    val path = id.replace("-", "") + "." + ext
                    // listed before it is written: a write that fails half-way is discarded with the rest
                    val file = store.newPending(ext, name = path); pending += file to path
                    file.writeBytes(img.bytes)
                    rows += AttachmentEntity(id, messageId, i, img.mime, img.width, img.height, path, img.thumbnail)
                } }
                write(rows)
            } catch (e: Throwable) {
                runCatching { store.work { for ((f, _) in pending) store.discard(f) } }
                throw e
            }
            store.work { for ((f, p) in pending) store.commit(f, p) }
            rows
        }
    }

    /** Images for a message already stored ([messageId]'s row must exist), as [storePhotos] stores a question's. Returns the rows as stored. */
    suspend fun addAttachments(messageId: String, images: List<NewAttachment>): List<AttachmentEntity> =
        if (images.isEmpty()) emptyList() else storePhotos(messageId, images) { rows -> if (rows.isNotEmpty()) dao.insertAttachments(rows) }

    /** A stored image's bytes, or null when its file is gone. */
    fun attachmentBytes(path: String): ByteArray? = files?.read(path)

    /** At launch: files no row names, and anything an interrupted import or send left pending. */
    suspend fun sweepAttachmentFiles(): Int = files?.sweep(includePending = true) { dao.attachmentPaths() } ?: 0

    /**
     * Think Harder's new reply in place of the old (iOS ChatViewModel, ReplySupersession .replace, 14b2974): the old
     * reply is deleted, the question restamped to when it was asked again, and the new reply saved, in one
     * transaction — a kill between them must leave the chat with an answer, the old one or the new.
     */
    suspend fun supersede(oldIds: List<String>, question: MessageEntity, askedAt: Long, reply: MessageEntity) {
        dao.supersede(oldIds, question.id, askedAt, reply)
        // Think Harder's reply landing is a reply that ended: its chat moves up when it ended complete or cut off (ThreadActivity).
        if (ThreadActivity.isActivity(reply.role, reply.status)) dao.bumpThreadActivity(reply.threadId, reply.timestamp)
        search?.didDelete(oldIds)
        search?.didWrite(ChatMessageRecord(question.id, question.threadId, question.role, askedAt, question.content))
        search?.didWrite(ChatMessageRecord(reply.id, reply.threadId, reply.role, reply.timestamp, reply.content))
        afterDelete(all = false)
    }

    /** "delete all chats": the store and the search index together (iOS ChatsSettingsView.deleteChats). */
    suspend fun deleteAll() {
        dao.deleteAllThreads(); dao.deleteAllMessages()
        search?.didDeleteAllChats()
        afterDelete(all = true)
    }

    override suspend fun hasThread(id: String): Boolean = dao.threadExists(id)

    /** An imported chat, whole, in one transaction; then the search index hears of each message, as [addMessage]'s do. */
    override suspend fun insertChat(thread: ThreadEntity, messages: List<MessageEntity>) {
        dao.insertChat(thread, messages)
        for (m in messages) search?.didWrite(ChatMessageRecord(m.id, m.threadId, m.role, m.timestamp, m.content))
    }

    /**
     * An imported chat with images (IMAGES.md §3): every row in one transaction, then each image's pending file moved to
     * the path its row names. A kill between the two leaves rows whose file is still pending — the launch sweep clears
     * pending files, and the image reads as missing; never a half-written chat.
     */
    override suspend fun insertChat(thread: ThreadEntity, messages: List<MessageEntity>, attachments: List<AttachmentEntity>, files: List<IngestedImage>) {
        val store = checkNotNull(this.files) { "a repository without attachment files cannot keep images" }
        dao.insertChat(thread, messages, attachments)
        for (f in files) store.commit(f.pending, f.relativePath)
        for (m in messages) search?.didWrite(ChatMessageRecord(m.id, m.threadId, m.role, m.timestamp, m.content))
    }

    suspend fun delete(threadId: String) {
        dao.deleteThread(threadId)
        search?.didDeleteThread(threadId)
        afterDelete(all = false)
    }

    companion object {
        /**
         * A chat's title from a message: its first line, trimmed, at most 60 Characters (grapheme clusters, as iOS's
         * `prefix(60)` cuts — iOS, 2026-11-30: a UTF-16 cut could split an emoji); null when that is empty.
         */
        fun titleFrom(text: String): String? = Graphemes.prefix(text.trim().lineSequence().firstOrNull().orEmpty(), 60).takeIf { it.isNotEmpty() }

        /**
         * A message of images alone, where a title or a preview needs words (IMAGES.md §5, approved): "image" / "N images".
         * The app's ImageCopy.preview says the same; it lives here so the import writer, which knows no app strings, can
         * name a chat that opens with a picture.
         */
        fun imagesTitle(n: Int): String = if (n == 1) "image" else "$n images"
    }
}
