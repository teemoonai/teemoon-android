// Android-only (no Swift source): store work the root screen used to run on the main thread. iOS port pending (1.2.2).
package ai.teemoon.app

import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.search.ChatSearchResult
import ai.teemoon.chat.search.TranscriptDeepLink
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The root screen's store work, off the main thread: settings › chats' "delete all", "new chat", and opening a search hit.
 *
 * NOTHING HERE MAKES THE SCREEN WAIT ON THE DATABASE (1.2.2: main-thread work made the screen
 * wait). Each of these ran under `runBlocking` in MainActivity, so the frame was held for the whole store
 * call: "delete all" for the wipe of every message and image row (secure_delete zeroing each freed page) and the sweep of
 * the image directory; "new chat" for a read of the current chat's messages and a thread insert; a search hit for a read
 * of EVERY message in the chat, to find one. Now the screen-side call returns at once and the store work runs on [io].
 *
 * One queue, in order: a delete-all and the new chat that follows it run one after the other, so the new chat's row can
 * never be swept by the wipe it follows ([enqueue] starts undispatched, so the lock is asked for in call order, and
 * [Mutex] is FIFO).
 *
 * Fail loud ([ChatDeletion]'s rule on the parallel 1.2.2 branch): a wipe that throws brings back whatever the store still
 * holds and says how many chats are left ([wipeFailed]); it never passes silently and never crashes the app. A new chat
 * whose row could not be written fails its first write ([ready] throws), as any failed write does.
 */
class ChatStoreWork(private val scope: CoroutineScope, private val io: CoroutineDispatcher = Dispatchers.IO, private val pending: PendingDeletes? = null) {
    private val lock = Mutex()

    private fun enqueue(block: suspend () -> Unit): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) { lock.withLock { block() } }

    // ---- delete all ----

    private val _wiping = MutableStateFlow<Set<String>>(emptySet())
    /** Chats a delete-all is removing: the list leaves them out from the tap until the store's own list has dropped them. */
    val wiping: StateFlow<Set<String>> = _wiping

    /** What a failed delete-all left behind; null when nothing failed. */
    data class WipeFailure(val remaining: Int?)
    private val _wipeFailed = MutableStateFlow<WipeFailure?>(null)
    val wipeFailed: StateFlow<WipeFailure?> = _wipeFailed

    fun shown(threads: List<ThreadEntity>): List<ThreadEntity> {
        val hide = _wiping.value
        return if (hide.isEmpty()) threads else threads.filterNot { it.id in hide }
    }

    /**
     * Delete every chat. [listed] is what the list showed at the tap (hidden at once); [store] wipes (on [io]);
     * [remaining] reads the chats still stored (on [io]) after a failure, and after success waits for the store's list to
     * be empty of [listed]; [after] runs on the scope's thread once the wipe has ended, with the ids that survived
     * (empty on success): kept on-device conversations go either way, and a surviving chat's open screen writes again.
     *
     * A wipe survives the process as a single delete does: [pending] holds the chats of the tap before the list empties, the store work waits until that is
     * on disk, and the next launch finishes them ([ChatDeletion.resume]). By id, so a chat started after the tap is never among them (2026-12-27).
     */
    fun wipeAll(
        listed: Set<String>, store: suspend () -> Unit, remaining: suspend () -> Set<String>,
        gone: suspend (Set<String>) -> Unit, after: (survivors: Set<String>) -> Unit,
    ): Job {
        pending?.add(listed)
        _wiping.value = _wiping.value + listed
        _wipeFailed.value = null
        return enqueue {
            val failed = try { withContext(io) { pending?.persisted(); store() }; false } catch (e: CancellationException) {
                _wiping.value = _wiping.value - listed; throw e
            } catch (e: Exception) { true }
            if (failed) {
                // say what is left: the count comes from the store itself, never from what the list last drew
                val left = try { withContext(io) { remaining() } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                // what is still there is back in the list, so no launch takes it; what is gone keeps its record, for the rest of its work
                pending?.remove(left ?: listed)
                _wiping.value = _wiping.value - listed
                _wipeFailed.value = WipeFailure(left?.size)
                after(left ?: listed)
                return@enqueue
            }
            pending?.remove(listed)
            after(emptySet())
            try { withContext(io) { gone(listed) } } finally { _wiping.value = _wiping.value - listed }
        }
    }

    fun dismissWipeFailure() { _wipeFailed.value = null }

    // ---- new chat ----

    private val opening = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /**
     * The chat "new chat" opens, decided without the database (repo.newOrCurrentThread read the current chat's messages
     * under runBlocking): the current chat when [isEmpty] says it has nothing in it — a tap never piles up empty rows, and a
     * second tap before the first's row is written reuses the first's id — else a fresh id from [newId], returned at once,
     * whose row [create] writes on [io], in queue order. Writes to it wait on [ready].
     */
    fun newChat(current: String?, isEmpty: (String) -> Boolean, now: Long, newId: () -> String, create: suspend (String, Long) -> Unit): String {
        if (current != null && isEmpty(current)) return current
        val id = newId()
        val done = CompletableDeferred<Unit>()
        opening[id] = done
        enqueue {
            try { withContext(io) { create(id, now) }; done.complete(Unit); opening.remove(id, done) }
            catch (e: CancellationException) { done.cancel(e); throw e }
            catch (e: Exception) { done.completeExceptionally(e) }
        }
        return id
    }

    /** Returns once the chat [id]'s row is written (at once for a chat not opened here); throws if that write failed. */
    suspend fun ready(id: String) { opening[id]?.await() }

    // ---- a search hit ----

    private var hitJob: Job? = null

    /**
     * The transcript lands where the match is ([TranscriptDeepLink.matchFraction] against the message's content). The one
     * message is read by id on [io] ([content]), then [open] runs on the scope's thread with the fraction. A later tap
     * replaces an earlier one still reading.
     */
    fun openHit(hit: ChatSearchResult, content: suspend (String) -> String?, open: (fraction: Double) -> Unit): Job {
        hitJob?.cancel()
        return scope.launch {
            val text = try { withContext(io) { content(hit.messageID) } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            open(TranscriptDeepLink.matchFraction(hit.snippet, text ?: ""))
        }.also { hitJob = it }
    }

    fun openFirstMatch(query: String, messages: suspend () -> List<Pair<String, String>>, open: (TranscriptDeepLink.Match?) -> Unit): Job {
        hitJob?.cancel()
        return scope.launch {
            open(try { withContext(io) { TranscriptDeepLink.firstMatch(query, messages()) } } catch (e: CancellationException) { throw e } catch (e: Exception) { null })
        }.also { hitJob = it }
    }

    companion object {
        const val WIPE_FAILED_TITLE = "couldn't delete all chats"
        fun wipeFailedMessage(f: WipeFailure): String = when (val n = f.remaining) {
            null -> "something went wrong while deleting. open the chat list to see what is still on this device, and try again."
            0 -> "no chats are left, but something went wrong at the end. try again to finish."
            1 -> "1 chat is still on this device. try again to delete it."
            else -> "$n chats are still on this device. try again to delete them."
        }
    }
}
