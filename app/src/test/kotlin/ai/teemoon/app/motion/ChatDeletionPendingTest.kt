// protects: a chat deleted from the list stays deleted though the process dies before its store delete runs (1.2.2); a
// delete whose rows are gone but whose follow-up work (search index, file sweep) threw is a deleted chat — no alert, no
// row back, and the open chat is never told it is back (it would write to a thread the store no longer has).
package ai.teemoon.app.motion

import ai.teemoon.app.*
import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.providers.DiskLane
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ChatDeletionPendingTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var dir: File
    private lateinit var db: ChatDatabase
    private lateinit var repo: ChatRepository
    private val marker get() = File(dir, "pending-deletes")

    @Before fun open() = runBlocking {
        dir = File(context.cacheDir, "delete-pending").also { it.deleteRecursively(); it.mkdirs() }
        db = ChatDatabase.builder(context, File(dir, "chat.db").path).build()
        repo = ChatRepository(db.chatDao())
        for ((i, id) in listOf("doomed", "kept").withIndex())
            db.chatDao().insertChat(ThreadEntity(id = id, title = id, timestamp = i.toLong()), listOf(MessageEntity(id = "$id-m", threadId = id, role = "user", content = "hi", timestamp = i.toLong())), emptyList())
    }

    @After fun close() { db.close(); dir.deleteRecursively() }

    private val gone: suspend (String) -> Unit = { id -> repo.visibleThreads().first { l -> l.none { it.id == id } } }

    @Test fun aProcessKilledBetweenTheTapAndTheStoreDeleteStillLosesTheChat() = runBlocking {
        // the first process: the tap hides the row; the store delete never gets to run before the process dies
        val first = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val lane = DiskLane.ordered("test-pending")
        val dying = ChatDeletion(first, pending = PendingDeletes(marker, disk = lane))
        dying.delete("doomed", store = { awaitCancellation() }, gone = gone, after = {})
        assertEquals(setOf("doomed"), dying.hidden.value)
        lane.flush()
        first.cancel()
        assertNotNull("the store delete must not have run", db.chatDao().thread("doomed"))

        // the next launch, over the same files: the chat is deleted, off the main thread, and only that chat
        val second = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val launch = ChatDeletion(second, pending = PendingDeletes(marker, disk = DiskLane.ordered("test-pending-next")))
            var afterRan = false
            launch.resume(store = repo::delete, gone = gone, after = { afterRan = true }, stillStored = repo::hasThread)
            withTimeout(10_000) { while (db.chatDao().thread("doomed") != null || launch.hidden.value.isNotEmpty()) delay(10) }
            assertNull(db.chatDao().thread("doomed"))
            assertNotNull(db.chatDao().thread("kept"))
            assertTrue(afterRan)
            assertFalse(launch.failed.value)
            withTimeout(10_000) { while (PendingDeletes(marker).ids().isNotEmpty()) delay(10) }
        } finally { second.cancel() }
    }

    @Test fun aDeleteThatFailsAfterItsRowsAreGoneIsADeletedChat() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val lane = DiskLane.ordered("test-pending")
            val deletion = ChatDeletion(scope, pending = PendingDeletes(marker, disk = lane))
            var told = false; var afterRan = false
            // the rows go, then the search index throws
            deletion.delete("doomed", store = { id -> db.chatDao().deleteThread(id); throw android.database.sqlite.SQLiteDiskIOException("index") },
                gone = gone, after = { afterRan = true }, failed = { told = true }, stillStored = repo::hasThread)
            withTimeout(10_000) { while (deletion.hidden.value.isNotEmpty() || !afterRan) delay(10) }
            assertFalse("a chat whose rows are gone was reported as not deleted", deletion.failed.value)
            assertFalse("the open chat was told a deleted chat is back", told)
            assertNull(db.chatDao().thread("doomed"))
            // the record stays: the next launch finishes the rest of the store work
            lane.flush()
            assertEquals(setOf("doomed"), PendingDeletes(marker).ids())
        } finally { scope.cancel() }
    }

    @Test fun aDeleteThatFailsWithTheChatStillStoredComesBackAndDropsItsRecord() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val lane = DiskLane.ordered("test-pending")
            val deletion = ChatDeletion(scope, pending = PendingDeletes(marker, disk = lane))
            val told = kotlinx.coroutines.CompletableDeferred<Unit>()
            deletion.delete("doomed", store = { throw android.database.sqlite.SQLiteDiskIOException("disk") }, gone = gone, after = {},
                failed = { told.complete(Unit) }, stillStored = repo::hasThread)
            // the open chat is told on the deletion's own thread, a moment after the alert is raised: waited for, never read at once
            withTimeout(10_000) { deletion.failed.first { it }; told.await() }
            assertEquals(emptySet<String>(), deletion.hidden.value)
            lane.flush()
            assertEquals(emptySet<String>(), PendingDeletes(marker).ids())
        } finally { scope.cancel() }
    }

    /**
     * protects: "delete all" stays done though the process dies before the store is wiped: the next launch deletes the chats of the tap, before the list shows, and never one
     * started after it (2026-12-27). An activity restored after the process died finishes the deletes too, and one made again in the same process starts nothing twice.
     */
    @Test fun aDeleteAllSurvivesTheProcessAndTakesOnlyTheChatsOfTheTap() = runBlocking {
        val first = CoroutineScope(SupervisorJob() + Dispatchers.Default); val lane = DiskLane.ordered("test-pending"); val onDisk = kotlinx.coroutines.CompletableDeferred<Set<String>>()
        val work = ChatStoreWork(first, pending = PendingDeletes(marker, disk = lane))
        work.wipeAll(setOf("doomed", "kept"), store = { onDisk.complete(PendingDeletes(marker).ids()); awaitCancellation() }, remaining = { emptySet() }, gone = {}, after = {})
        assertEquals("written before the store is touched", setOf("doomed", "kept"), withTimeout(10_000) { onDisk.await() })
        first.cancel()
        db.chatDao().insertChat(ThreadEntity(id = "later", title = "later", timestamp = 9), emptyList(), emptyList())

        val second = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val launch = ChatDeletion(second, pending = PendingDeletes(marker, disk = DiskLane.ordered("test-pending-next")))
            launch.ready(); assertEquals("no list is drawn with them", listOf("later"), launch.shown(db.chatDao().observeThreads().first()).map { it.id })
            val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
            repeat(2) { launch.resume(store = { asked += it; repo.delete(it) }, gone = gone, after = {}, stillStored = repo::hasThread) }
            withTimeout(10_000) { while (launch.hidden.value.isNotEmpty() || PendingDeletes(marker).ids().isNotEmpty()) delay(10) }
            assertEquals(listOf("later"), db.chatDao().observeThreads().first().map { it.id }); assertEquals("each once", listOf("doomed", "kept"), asked.sorted())
        } finally { second.cancel() }
    }

    /** A wipe that failed gave back what is still stored: no later launch takes it. One that worked leaves no record. */
    @Test fun aDeleteAllThatEndedLeavesNoRecordOfWhatIsBack() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val lane = DiskLane.ordered("test-pending"); val work = ChatStoreWork(scope, pending = PendingDeletes(marker, disk = lane))
            work.wipeAll(setOf("doomed", "kept"), store = { repo.delete("doomed"); throw android.database.sqlite.SQLiteDiskIOException("disk") }, remaining = { setOf("kept") }, gone = {}, after = {}).join()
            lane.flush(); assertEquals("only the one that is gone", setOf("doomed"), PendingDeletes(marker).ids())
            work.wipeAll(setOf("doomed", "kept"), store = repo::deleteAll, remaining = { emptySet() }, gone = {}, after = {}).join()
            lane.flush(); assertEquals(emptySet<String>(), PendingDeletes(marker).ids())
        } finally { scope.cancel() }
    }
}
