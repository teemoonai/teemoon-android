package ai.teemoon.app

import ai.teemoon.chat.ThreadEntity
import ai.teemoon.providers.DiskLane
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The chat list's single delete (swipe or row menu, then "delete"): the row leaves on the tap, the store work follows.
 *
 * THE ROW GOES THE MOMENT YOU TAP (the maintainer, 2026-12-17, 1.2.2, seen on the iPhone: "the row stays on screen about
 * 1 s before it goes").
 * The delete ran `runBlocking { repo.delete(id) }` on the main thread: the cascade of every message and image row with
 * secure_delete zeroing each freed page, then the attachment sweep over the whole image directory, and only then did
 * Room's list query re-run and drop the row. Its cost grows with the chat and the phone's flash, and all of it held
 * the frame. Now the id is [hidden] at once and the list draws [shown]; the store delete runs on [io].
 *
 * Fail loud: a delete that throws stops hiding the row (the list then shows whatever the store still holds) and raises [failed], which the
 * list shows as an alert; it never passes silently and never crashes the app (the blocking delete threw on the main
 * thread). An id stays hidden until the store's own list has dropped it ([gone]), so the row cannot flash back in
 * between, and a chat imported again later under the same id shows.
 *
 * A DELETE SURVIVES THE PROCESS (1.2.2): the row leaves on the tap, but the store work runs after it, and a process killed
 * in between brought the chat back at the next launch, though the user saw it go. [pending] records the id before any
 * store work starts (the work waits for the record to be on disk), and the launch finishes what it holds ([resume]), off
 * the main thread, before a list is drawn ([ready]). "delete all" writes the chats it takes into the same record ([ChatStoreWork.wipeAll], 2026-12-27:
 * killed in the middle, all of them came back). The record is dropped once the store delete has finished, or once it has failed with the chat still stored.
 *
 * A delete that fails AFTER the chat's rows are gone ([stillStored] says no: the search index or the file sweep threw) is
 * a deleted chat: no alert, no row back, and the open chat is not told it is back ([failed] is not called), so nothing
 * writes to a thread the store no longer has. The record stays, and the next launch finishes the rest.
 */
class ChatDeletion(private val scope: CoroutineScope, private val io: CoroutineDispatcher = Dispatchers.IO, private val pending: PendingDeletes? = null) {
    private val _hidden = MutableStateFlow<Set<String>>(emptySet())
    /** Chats deleted from the list whose store delete has not yet shown up in the store's list. */
    val hidden: StateFlow<Set<String>> = _hidden
    private val _failed = MutableStateFlow(false)
    /** A delete failed and its row is back: the list says so until [dismissFailure]. */
    val failed: StateFlow<Boolean> = _failed

    // What the last process left unfinished: read once, off the main thread, and hidden from then on
    private val left = pending?.let { p -> scope.async(start = CoroutineStart.LAZY) { withContext(io) { runCatching { p.ids() }.getOrDefault(emptySet()) }.also { ids -> _hidden.update { it + ids } } } }
    /** Returns once [hidden] holds every chat an earlier process was asked to delete: no list is drawn before it. */
    suspend fun ready() { left?.await() }
    private var resumed = false

    fun shown(threads: List<ThreadEntity>): List<ThreadEntity> {
        val hide = _hidden.value
        return if (hide.isEmpty()) threads else threads.filterNot { it.id in hide }
    }

    /**
     * [store] deletes the chat (on [io]); [after] runs once it has (on the scope's thread: forget kept conversations);
     * [gone] returns once the store's list no longer holds it; [failed] runs when the store delete threw with the chat still
     * stored ([stillStored], on [io]), after the row is back.
     */
    fun delete(id: String, store: suspend (String) -> Unit, gone: suspend (String) -> Unit, after: () -> Unit, failed: () -> Unit = {},
               stillStored: suspend (String) -> Boolean = { true }) {
        _hidden.update { it + id }
        pending?.add(id)
        scope.launch {
            try {
                withContext(io) { pending?.persisted(); store(id) }
                pending?.remove(id)
            } catch (e: CancellationException) {
                _hidden.update { it - id }; throw e
            } catch (e: Exception) {
                val stored = runCatching { withContext(io) { stillStored(id) } }.getOrDefault(true)
                if (stored) { pending?.remove(id); _hidden.update { it - id }; _failed.value = true; failed(); return@launch }
                // the rows are gone: the chat is deleted; the record stays for the launch to finish the rest
            }
            after()
            try { withContext(io) { gone(id) } } finally { _hidden.update { it - id } }
        }
    }

    /**
     * The launch: every delete [pending] still records is finished, off the main thread, its row hidden meanwhile. A
     * chat whose delete fails again while it is still stored comes back with the alert, as a live failure does, and
     * its record is dropped; one whose rows are gone keeps its record for the next launch. Once per process: an activity
     * made again finds its deletes still running, and one restored after the process died is a launch like any other (2026-12-27).
     */
    fun resume(store: suspend (String) -> Unit, gone: suspend (String) -> Unit, after: () -> Unit, stillStored: suspend (String) -> Boolean) {
        val pending = pending ?: return; val left = left ?: return
        if (resumed) return
        resumed = true
        scope.launch {
            val ids = left.await()
            if (ids.isEmpty()) return@launch
            var anyDeleted = false
            for (id in ids) {
                try {
                    withContext(io) { store(id) }
                    pending.remove(id); anyDeleted = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (runCatching { withContext(io) { stillStored(id) } }.getOrDefault(true)) {
                        pending.remove(id); _hidden.update { it - id }; _failed.value = true
                    } else anyDeleted = true
                }
            }
            if (anyDeleted) after()
            try { for (id in ids) withContext(io) { gone(id) } } finally { _hidden.update { it - ids } }
        }
    }

    fun dismissFailure() { _failed.value = false }

    companion object {
        const val FAILED_TITLE = "couldn't delete this chat"
        const val FAILED_MESSAGE = "the chat is back in your list. nothing was removed."
    }
}

/**
 * The chats a delete has been asked for and not yet finished in the store ([ChatDeletion]): one id a line, in a file
 * written atomically on [disk]. Read once, on the lane, from construction; [add] and [remove] change memory at once and
 * queue the write in order; [persisted] returns once every write queued before it is on disk. Android-only (1.2.2): the
 * iOS list's delete is SwiftData's, in one save.
 */
class PendingDeletes(private val file: File, private val disk: DiskLane = DiskLane.Inline) {
    private class Held(val ids: Set<String>) : DiskLane.Loaded<Set<String>> { override fun get() = ids }
    @Volatile private var held: DiskLane.Loaded<Set<String>> = disk.start(::read)
    private fun read(): Set<String> = if (file.isFile) file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet()

    fun ids(): Set<String> = held.get()
    fun add(id: String) = change { it + id }
    fun add(ids: Set<String>) = change { it + ids }
    fun remove(id: String) = change { it - id }
    fun remove(ids: Set<String>) = change { it - ids }
    fun persisted() = disk.flush()

    @Synchronized private fun change(next: (Set<String>) -> Set<String>) {
        val ids = next(held.get())
        held = Held(ids)
        disk.run { write(ids) }
    }

    private fun write(ids: Set<String>) {
        if (ids.isEmpty()) { file.delete(); return }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(ids.joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

/**
 * What the chats list draws: the store's chats less the ones a delete-all is removing ([ChatStoreWork.wiping]) and the
 * ones a single delete is removing ([ChatDeletion.hidden]). The two are separate sets on purpose: a delete-all that
 * fails brings back what the store still holds, but not a chat whose own delete is still running, and a single delete
 * that fails brings back its row only if no delete-all is taking it.
 */
internal fun listedChats(stored: List<ThreadEntity>, wiping: ChatStoreWork, deleting: ChatDeletion): List<ThreadEntity> =
    deleting.shown(wiping.shown(stored))
