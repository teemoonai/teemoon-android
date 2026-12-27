// protects: settings › chats' "delete all", "new chat" and opening a search hit never make the screen wait on the database
// (1.2.2, the maintainer's item "main-thread work that makes the screen wait", 2026-12-17: each ran under runBlocking on
// the main thread in MainActivity); delete all leaves nothing behind, and a failed one says how many chats are left; new
// chat writes one thread, and a double tap no second one.
//
// The store is the shipped one (ChatDatabase.builder: secure_delete, the migrations) over a Robolectric context, with
// image files on disk. Room's executors are the CALLER's thread here, so a store call does its disk I/O on the thread
// it was made from: called from the main thread (the test thread under Robolectric), MainThreadDiskGuard sees it and
// the test fails. The store work is held up by [STALL_MS] of blocking I/O (a phone's flash under a big store) and the
// screen-side call must still return in under [AT_ONCE_MS].
package ai.teemoon.app

import ai.teemoon.chat.AttachmentEntity
import ai.teemoon.chat.AttachmentFiles
import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.search.ChatSearchIndex
import ai.teemoon.chat.search.ChatSearchResult
import ai.teemoon.chat.search.TranscriptDeepLink
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ChatStoreWorkTest {
    @get:Rule val mainThreadDisk = robolectricMainThreadDisk()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var dir: File
    private lateinit var db: ChatDatabase
    private lateinit var files: AttachmentFiles
    private lateinit var repo: ChatRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val STALL_MS = 1_000L
    private val AT_ONCE_MS = 100.0

    @Before fun open() {
        dir = File(context.cacheDir, "store-work").also { it.deleteRecursively(); it.mkdirs() }
        db = ChatDatabase.builder(context, File(dir, "chat.db").path)
            .setQueryExecutor { it.run() }.setTransactionExecutor { it.run() }.allowMainThreadQueries().build()
        files = AttachmentFiles(File(dir, "attachments"))
        repo = ChatRepository(db.chatDao(), files = files)
    }

    @After fun close() { scope.cancel(); db.close(); dir.deleteRecursively() }

    /** Store reads and writes the test itself makes, off the main thread (the guard watches the main thread). */
    private fun <T> off(block: suspend () -> T): T = runBlocking { withContext(Dispatchers.IO) { block() } }

    private val words = "the quote names enclave model loaded collateral platform measurement binds code verifier field attestation hardware reply stream".split(" ")

    private suspend fun seed(id: String, messages: Int, imageEvery: Int, at: Long) {
        val r = Random(id.hashCode())
        val rows = (0 until messages).map { i ->
            MessageEntity(id = "$id-m$i", threadId = id, role = if (i % 2 == 0) "user" else "assistant",
                content = (1..90).joinToString(" ") { words[r.nextInt(words.size)] }, timestamp = at + i)
        }
        val images = rows.filterIndexed { i, _ -> i % imageEvery == 0 }.map { m ->
            val path = "img/${m.id}.jpg"
            File(files.dir, path).also { it.parentFile?.mkdirs() }.writeBytes(r.nextBytes(64 * 1024))
            AttachmentEntity(id = "${m.id}-a", messageId = m.id, idx = 0, mime = "image/jpeg", width = 1024, height = 768, path = path, thumbnail = r.nextBytes(8 * 1024))
        }
        db.chatDao().insertChat(ThreadEntity(id = id, title = id, timestamp = at), rows, images)
    }

    private val chats = (1..20).map { "chat-$it" }
    private fun seedStore() = off { chats.forEachIndexed { i, id -> seed(id, messages = 100, imageEvery = 10, at = 1_000_000L * i) } }

    /** The chats list as MainActivity draws it: the store's visible threads, less what a delete-all is removing. */
    private fun list(work: ChatStoreWork): StateFlow<List<ThreadEntity>?> =
        combine(repo.visibleThreads(), work.wiping) { t, _ -> work.shown(t) }.stateIn(scope, SharingStarted.Eagerly, null)

    private fun msSince(t0: Long) = (System.nanoTime() - t0) / 1e6

    private data class Counts(val threads: Int, val messages: Int, val attachments: Int, val files: Int)
    private fun counts(): Counts = off {
        val ids = db.chatDao().observeThreads().first().map { it.id }
        Counts(ids.size, ids.sumOf { db.chatDao().messages(it).size }, ids.sumOf { repo.attachments(it).first().size },
            files.dir.walkTopDown().count { it.isFile })
    }

    // ---- delete all ----

    @Test fun deleteAllMovesAtOnceAndLeavesNothing() = runBlocking {
        seedStore()
        assertEquals(Counts(20, 2_000, 200, 200), counts())
        val work = ChatStoreWork(scope)
        val list = list(work)
        withTimeout(10_000) { list.first { it?.size == 20 } }
        val survivorsSeen = CopyOnWriteArrayList<Set<String>>()

        // the tap, from the main thread: the call returns at once and the list as drawn is empty at once
        val t0 = System.nanoTime()
        val job = work.wipeAll(chats.toSet(), store = { Thread.sleep(STALL_MS); repo.deleteAll() },
            remaining = { repo.visibleThreads().first().mapTo(HashSet()) { it.id } },
            gone = { ids -> repo.threads().first { l -> l.none { it.id in ids } } }, after = { survivorsSeen += it })
        val returned = msSince(t0)
        withTimeout(10_000) { list.first { it != null && it.isEmpty() } }
        val emptied = msSince(t0)
        println("[store-work] delete all: call returned %.1f ms, list empty %.1f ms (store stalled %d ms)".format(returned, emptied, STALL_MS))
        assertTrue("delete all held the caller %.1f ms; it must return at once".format(returned), returned < AT_ONCE_MS)
        assertTrue("the list emptied %.1f ms after the tap; it must at once".format(emptied), emptied < AT_ONCE_MS)

        // the wipe finishes after: no thread, message, image row or image file is left, and nothing failed
        withTimeout(30_000) { job.join() }
        assertEquals(Counts(0, 0, 0, 0), counts())
        assertEquals(listOf(emptySet<String>()), survivorsSeen.toList())
        assertNull(work.wipeFailed.value)
        assertEquals(emptySet<String>(), work.wiping.value)
    }

    @Test fun aNewChatAfterDeleteAllIsWrittenAfterTheWipeAndSurvivesIt() = runBlocking {
        seedStore()
        val work = ChatStoreWork(scope)
        work.wipeAll(chats.toSet(), store = { Thread.sleep(STALL_MS); repo.deleteAll() }, remaining = { emptySet() }, gone = { }, after = { })
        // MainActivity: currentThreadId = null; newChat()
        val t0 = System.nanoTime()
        val id = work.newChat(null, isEmpty = { false }, now = 42L, newId = { "t-fresh" }, create = { tid, at -> repo.createThread(tid, at) })
        assertTrue("new chat waited %.1f ms on the wipe".format(msSince(t0)), msSince(t0) < AT_ONCE_MS)
        withTimeout(30_000) { work.ready(id) }
        assertEquals(listOf("t-fresh"), off { db.chatDao().observeThreads().first().map { it.id } })
        assertEquals(Counts(1, 0, 0, 0), counts())
    }

    @Test fun aFailedDeleteAllSaysWhatIsLeftAndBringsItBack() = runBlocking {
        seedStore()
        val work = ChatStoreWork(scope)
        val list = list(work)
        withTimeout(10_000) { list.first { it?.size == 20 } }
        val survivorsSeen = CopyOnWriteArrayList<Set<String>>()
        // the wipe gets 5 chats in and the disk fails
        work.wipeAll(chats.toSet(), store = { chats.take(5).forEach { repo.delete(it) }; throw android.database.sqlite.SQLiteDiskIOException("disk I/O error") },
            remaining = { repo.visibleThreads().first().mapTo(HashSet()) { it.id } }, gone = { }, after = { survivorsSeen += it }).join()

        assertEquals(ChatStoreWork.WipeFailure(remaining = 15), work.wipeFailed.value)
        assertEquals("15 chats are still on this device. try again to delete them.", ChatStoreWork.wipeFailedMessage(work.wipeFailed.value!!))
        assertEquals(listOf(chats.drop(5).toSet()), survivorsSeen.toList())
        // the list shows exactly what the store still holds
        withTimeout(10_000) { list.first { l -> l?.map { it.id }?.toSet() == chats.drop(5).toSet() } }
        assertEquals(Counts(15, 1_500, 150, 150), counts())
        work.dismissWipeFailure()
        assertNull(work.wipeFailed.value)
    }

    // ---- new chat ----

    @Test fun newChatReturnsAtOnceAndWritesOneThreadEvenOnADoubleTap() = runBlocking {
        val work = ChatStoreWork(scope)
        var minted = 0
        var current: String? = null
        val withMessages = off { repo.visibleThreads().first().mapTo(HashSet()) { it.id } }
        fun tap(): String {
            val id = work.newChat(current, isEmpty = { it !in withMessages }, now = 7L, newId = { "t-${++minted}" },
                create = { tid, at -> Thread.sleep(STALL_MS); repo.createThread(tid, at) })
            current = id; return id
        }
        val t0 = System.nanoTime()
        val first = tap()
        val second = tap()
        val ms = msSince(t0)
        println("[store-work] new chat x2: %.1f ms (store stalled %d ms)".format(ms, STALL_MS))
        assertTrue("new chat held the caller %.1f ms; it must return at once".format(ms), ms < AT_ONCE_MS)
        assertEquals("a second tap before the first's row is written reuses its id", first, second)

        // a question asked right away lands: the write waits on the row (ChatViewModel's threadReady)
        off { work.ready(first); repo.addMessage("q1", first, "user", "hello", now = 8L) }
        assertEquals(listOf(first), off { db.chatDao().observeThreads().first().map { it.id } })
        assertEquals(1, minted)

        // a chat with a message in it is left: the next new chat is a new thread
        val third = work.newChat(first, isEmpty = { false }, now = 9L, newId = { "t-${++minted}" }, create = { tid, at -> repo.createThread(tid, at) })
        assertNotEquals(first, third)
        off { work.ready(third) }
        assertEquals(setOf(first, third), off { db.chatDao().observeThreads().first().map { it.id }.toSet() })
    }

    // ---- a search hit ----

    @Test fun openingASearchHitReturnsAtOnceAndLandsOnTheMatch() = runBlocking {
        off { seed("big", messages = 2_000, imageEvery = 1_000, at = 1L) }
        val target = off { repo.messageContent("big-m1500") }!!
        val term = target.split(" ")[40]
        val snippet = "…" + target.substringAfter(" ").split(" ").take(39).joinToString(" ") + " " + ChatSearchIndex.HIGHLIGHT_OPEN + term + ChatSearchIndex.HIGHLIGHT_CLOSE + " …"
        val hit = ChatSearchResult("big-m1500", "big", "user", 1L, snippet)
        val work = ChatStoreWork(scope)
        val landed = CopyOnWriteArrayList<Double>()

        val t0 = System.nanoTime()
        val job = work.openHit(hit, content = { id -> Thread.sleep(STALL_MS); repo.messageContent(id) }) { landed += it }
        val ms = msSince(t0)
        println("[store-work] open hit: %.1f ms (read stalled %d ms)".format(ms, STALL_MS))
        assertTrue("opening a hit held the caller %.1f ms; it must return at once".format(ms), ms < AT_ONCE_MS)
        withTimeout(10_000) { job.join() }
        val expected = TranscriptDeepLink.matchFraction(snippet, target)
        assertTrue("the fixture must land mid-message, not at its start: $expected", expected > 0.2)
        assertEquals(listOf(expected), landed.toList())
    }
}
