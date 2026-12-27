// protects: deleting a chat from the chat list takes the row off at once (the maintainer, 2026-12-17, 1.2.2, seen on the
// iPhone: "the row stays on screen about 1 s before it goes. It should go the moment you tap"); the deleted chat's messages, images and files are
// all gone after, and no other chat is touched; a delete that fails puts the row back and says so.
//
// The store is the shipped one: ChatDatabase.builder (secure_delete on, so a delete zeroes every page it frees), a
// repository with attachment files on disk, over a Robolectric context. The list is what MainActivity draws:
// ChatDeletion.shown over repo.visibleThreads(). On this host's disk the whole store delete of the big chat below takes
// ~45 ms; a phone's flash is many times slower, so the store here is held up by [PHONE_STALL_MS] of blocking I/O (the
// ~1 s the maintainer saw on the iPhone) and the row must still leave in under 100 ms: how long the store takes must not decide it.
package ai.teemoon.app

import ai.teemoon.chat.AttachmentEntity
import ai.teemoon.chat.AttachmentFiles
import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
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
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ChatDeleteLatencyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var dir: File
    private lateinit var db: ChatDatabase
    private lateinit var files: AttachmentFiles
    private lateinit var repo: ChatRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun open() {
        dir = File(context.cacheDir, "delete-latency").also { it.deleteRecursively(); it.mkdirs() }
        db = ChatDatabase.builder(context, File(dir, "chat.db").path).build()
        files = AttachmentFiles(File(dir, "attachments"))
        repo = ChatRepository(db.chatDao(), files = files)
    }

    @After fun close() { scope.cancel(); db.close(); dir.deleteRecursively() }

    private val words = "the quote names enclave model loaded collateral platform measurement binds code verifier field attestation hardware reply stream".split(" ")

    /** One chat: [messages] messages of ~600 characters, an image (a 24 KB thumbnail row and a 256 KB file) on every [imageEvery]th. */
    private suspend fun seed(id: String, messages: Int, imageEvery: Int, at: Long) {
        val r = Random(id.hashCode())
        val rows = (0 until messages).map { i ->
            MessageEntity(id = "$id-m$i", threadId = id, role = if (i % 2 == 0) "user" else "assistant",
                content = (1..90).joinToString(" ") { words[r.nextInt(words.size)] }, timestamp = at + i)
        }
        val images = rows.filterIndexed { i, _ -> i % imageEvery == 0 }.map { m ->
            val path = "img/${m.id}.jpg"
            File(files.dir, path).also { it.parentFile?.mkdirs() }.writeBytes(r.nextBytes(256 * 1024))
            AttachmentEntity(id = "${m.id}-a", messageId = m.id, idx = 0, mime = "image/jpeg", width = 1024, height = 768, path = path, thumbnail = r.nextBytes(24 * 1024))
        }
        db.chatDao().insertChat(ThreadEntity(id = id, title = id, timestamp = at), rows, images)
    }

    /** Blocking time added to the store's delete: the ~1 s the maintainer saw on the iPhone (2026-12-17). */
    private val PHONE_STALL_MS = 1_000L

    private val others = (1..40).map { "other-$it" }

    /** The big chat to delete (2,000 messages, 200 images) among 40 others of 100 messages and 5 images each. */
    private suspend fun seedStore() {
        others.forEachIndexed { i, id -> seed(id, messages = 100, imageEvery = 20, at = 1_000_000L * i) }
        seed("big", messages = 2_000, imageEvery = 10, at = 900_000_000L)
    }

    /** The list as MainActivity draws it. */
    private fun list(deletion: ChatDeletion): StateFlow<List<ThreadEntity>?> =
        combine(repo.visibleThreads(), deletion.hidden) { t, _ -> deletion.shown(t) }.stateIn(scope, SharingStarted.Eagerly, null)

    private data class Snapshot(val messages: Int, val attachments: Int, val files: Set<String>)
    private suspend fun snapshot(id: String) = Snapshot(db.chatDao().messages(id).size, repo.attachments(id).first().size,
        File(files.dir, "img").listFiles().orEmpty().map { it.name }.filter { it.startsWith("$id-") }.toSet())

    @Test fun theRowLeavesAtOnceAndTheChatIsGoneAfter() = runBlocking {
        seedStore()
        val before = others.associateWith { snapshot(it) }
        assertEquals(Snapshot(2_000, 200, (0 until 2_000 step 10).map { "big-m$it.jpg" }.toSet()), snapshot("big"))
        val deletion = ChatDeletion(scope)
        val list = list(deletion)
        withTimeout(10_000) { list.first { l -> l?.any { it.id == "big" } == true } }
        var afterRan = false

        // the tap: delete, then the list as drawn no longer holds the chat
        val t0 = System.nanoTime()
        deletion.delete("big", store = { id -> Thread.sleep(PHONE_STALL_MS); repo.delete(id) }, gone = { id -> repo.visibleThreads().first { l -> l.none { it.id == id } } }, after = { afterRan = true })
        withTimeout(10_000) { list.first { l -> l != null && l.none { it.id == "big" } } }
        val ms = (System.nanoTime() - t0) / 1e6
        println("[delete-latency] tap -> row gone: %.1f ms".format(ms))
        assertTrue("the row left %.1f ms after the tap; it must go at once (< 100 ms)".format(ms), ms < 100)

        // the cleanup finishes after: every message, image row and file of the chat is gone, nothing else changed
        withTimeout(30_000) { while (deletion.hidden.value.isNotEmpty() || !afterRan) kotlinx.coroutines.delay(10) }
        assertEquals(Snapshot(0, 0, emptySet()), snapshot("big"))
        assertEquals(null, db.chatDao().thread("big"))
        assertEquals(before, others.associateWith { snapshot(it) })
        assertEquals(others.toSet(), list.value!!.map { it.id }.toSet())
        assertEquals(false, deletion.failed.value)
    }

    @Test fun aDeleteThatFailsPutsTheRowBackAndSaysSo() = runBlocking {
        seed("kept", messages = 20, imageEvery = 5, at = 1L)
        seed("other", messages = 20, imageEvery = 5, at = 2L)
        val deletion = ChatDeletion(scope)
        val list = list(deletion)
        withTimeout(10_000) { list.first { l -> l?.size == 2 } }
        var afterRan = false
        deletion.delete("kept", store = { throw android.database.sqlite.SQLiteDiskIOException("disk I/O error") },
            gone = { }, after = { afterRan = true })
        withTimeout(10_000) { deletion.failed.first { it } }
        withTimeout(10_000) { list.first { l -> l?.map { it.id }?.toSet() == setOf("kept", "other") } }
        assertEquals(emptySet<String>(), deletion.hidden.value)
        assertEquals(false, afterRan)
        assertEquals(Snapshot(20, 4, (0 until 20 step 5).map { "kept-m$it.jpg" }.toSet()), snapshot("kept"))
        deletion.dismissFailure()
        assertEquals(false, deletion.failed.value)
    }
}
