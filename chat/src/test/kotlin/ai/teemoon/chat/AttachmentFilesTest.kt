// IMAGES.md §1 (iOS) and §6's residue case, the half the JVM can hold: rows cascade with their message, and
// every delete path sweeps the files no row names. ChatMigrationTest (device) holds the real SQLite cascade.
package ai.teemoon.chat

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AttachmentFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun attachment(message: String, idx: Int, path: String) =
        AttachmentEntity(id = "$message#$idx", messageId = message, idx = idx, mime = "image/jpeg", width = 2, height = 1, path = path, thumbnail = byteArrayOf(1))

    private suspend fun stored(dao: ListChatDao, files: AttachmentFiles, message: String, threadId: String, idx: Int = 0): String {
        val path = "$message-$idx.jpg"
        val pending = files.newPending("jpg").apply { writeBytes(byteArrayOf(9, 9)) }
        dao.insertAttachments(listOf(attachment(message, idx, path)))
        assertTrue(files.commit(pending, path))
        return path
    }

    @Test fun aPathCannotLeaveTheDirectory() {
        val files = AttachmentFiles(tmp.newFolder("attachments"))
        assertNull(files.resolve("../outside.jpg"))
        // java.io.File(dir, "/etc/passwd") is a CHILD of dir, so an absolute-looking path stays inside.
        assertTrue(files.resolve("/etc/passwd")!!.path.startsWith(files.dir.canonicalPath))
        assertTrue(files.resolve("a.jpg") != null)
    }

    private fun photo() = ChatRepository.NewAttachment("image/jpeg", 2, 1, byteArrayOf(9, 9), byteArrayOf(1))
    private fun filesIn(files: AttachmentFiles) = files.dir.walkTopDown().filter { it.isFile }.map { it.name }.toList()

    /**
     * The chat closes while a question's photos are being written (a held question's, as its row is: the user holds it and
     * leaves). The file work was never cut off, but the rows' insert between its two halves was: the question kept its row
     * and lost its photos, and it was asked without them when it was released.
     */
    @Test fun aQuestionsPhotosLandThoughItsChatClosedWhileTheyWereWritten() = kotlinx.coroutines.runBlocking {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"), io = kotlinx.coroutines.Dispatchers.IO)
        // as Room's: the insert suspends, and a caller cancelled meanwhile is not answered
        val store = object : ChatDao by dao {
            override suspend fun insertAttachments(attachments: List<AttachmentEntity>) { kotlinx.coroutines.yield(); dao.insertAttachments(attachments) }
        }
        val repo = ChatRepository(store, files = files)
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("m", "t", "user", "look", 1)))
        val send = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.addAttachments("m", listOf(photo(), photo())) }
        send.cancel(); send.join()
        assertEquals("the question's photos", 2, dao.attachments.size)
        assertEquals(listOf(listOf<Byte>(9, 9), listOf<Byte>(9, 9)), dao.attachments.map { repo.attachmentBytes(it.path)?.toList() })
        assertEquals("nothing left pending", dao.attachments.map { it.path }.sorted(), filesIn(files).sorted())
    }

    /**
     * The chat is deleted while a question's photos are being written: the rows have no message to belong to, and the insert
     * throws. The files stayed under pending/, counted as still being written, where no sweep of this process removes them:
     * a deleted chat's photos on the disk until the app was next started.
     */
    @Test fun photosWhoseRowsCouldNotBeWrittenLeaveNoFile() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"))
        val repo = ChatRepository(dao, files = files)
        assertTrue("the insert's own failure reaches the caller", runCatching { repo.addAttachments("gone", listOf(photo(), photo())) }.isFailure)
        assertEquals(emptyList<String>(), filesIn(files))
        assertTrue(dao.attachments.isEmpty())
    }

    /**
     * protects: a question stored with photos never comes back without them (send-path hunt, 2026-12-22). Killed after the rows are
     * written and before the file is moved into place, the photo was still under pending/, and the launch sweep removed it.
     */
    @Test fun aKillBeforeAQuestionsPhotoIsMovedIsFinishedAtLaunch() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"))
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("q", "t", "user", "look", 1)), listOf(AttachmentEntity("a", "q", 0, "image/jpeg", 1, 1, "abc.jpg", ByteArray(1))))
        // what the killed process left: written straight to the folder, so nothing here is "still being written" by this one
        File(files.dir, "pending").mkdirs(); File(files.dir, "pending/abc.jpg").writeText("the photo"); File(files.dir, "pending/other.jpg").writeText("no row names it")
        ChatRepository(dao, files = files).sweepAttachmentFiles()
        assertEquals("the photo", files.read("abc.jpg")?.decodeToString())
        assertEquals(listOf("abc.jpg"), filesIn(files))
    }

    @Test fun deletingAChatTakesItsImageFilesWithIt() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments")); var scrubs = 0
        val repo = ChatRepository(dao, maintenance = { scrubs++ }, files = files)
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("m", "t", "user", "look", 1)))
        dao.insertChat(ThreadEntity("u", null, 1), listOf(MessageEntity("n", "u", "user", "keep", 1)))
        val gone = stored(dao, files, "m", "t"); val kept = stored(dao, files, "n", "u")
        repo.delete("t")
        assertFalse(files.resolve(gone)!!.exists())
        assertTrue(files.resolve(kept)!!.exists())
        assertEquals(1, scrubs)
    }

    /**
     * A retry's delete takes text and images like any delete — and, until 1.1.0, skipped the store's scrub. It deletes exact
     * ids (replaceQuestion: the old reply by id, the question saved again), never a time range (lows2).
     */
    @Test fun aRetrysDeleteSweepsAndScrubsLikeEveryOtherDelete() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments")); var scrubs = 0
        val repo = ChatRepository(dao, maintenance = { scrubs++ }, files = files)
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("q", "t", "user", "first", 1), MessageEntity("r", "t", "assistant", "reply", 5)))
        val path = stored(dao, files, "r", "t")
        assertEquals(listOf("r"), repo.replaceQuestion(listOf("r"), MessageEntity("q", "t", "user", "first", 1)).dropped)
        assertFalse(files.resolve(path)!!.exists())
        assertEquals("the scrub runs after a retry's delete too", 1, scrubs)
    }

    @Test fun deletingAllChatsLeavesNoImageFile() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments")); var scrubs = 0
        val repo = ChatRepository(dao, maintenance = { scrubs++ }, files = files)
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("m", "t", "user", "look", 1)))
        dao.insertChat(ThreadEntity("u", null, 1), listOf(MessageEntity("n", "u", "user", "also", 1)))
        stored(dao, files, "m", "t"); stored(dao, files, "m", "t", idx = 1); stored(dao, files, "n", "u")
        repo.deleteAll()
        assertEquals(emptyList<File>(), files.dir.walkTopDown().filter { it.isFile }.toList())
        assertEquals(1, scrubs)
    }

    /** Think Harder replaces a reply: the old reply's images go, the question's — restamped, not deleted — stay. */
    @Test fun aSupersededReplysImagesGoAndTheQuestionsStay() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"))
        val repo = ChatRepository(dao, files = files)
        val question = MessageEntity("q", "t", "user", "what is this", 1)
        dao.insertChat(ThreadEntity("t", null, 1), listOf(question, MessageEntity("r", "t", "assistant", "a cat", 5)))
        val asked = stored(dao, files, "q", "t"); val old = stored(dao, files, "r", "t")
        repo.supersede(listOf("r"), question, askedAt = 7, reply = MessageEntity("r2", "t", "assistant", "a lynx", 8))
        assertFalse(files.resolve(old)!!.exists())
        assertTrue(files.resolve(asked)!!.exists())
    }

    /**
     * A kill between a delete's rows and its sweep (the rows are gone, the files are not): the next launch's sweep
     * finishes it, and keeps every file a row still names.
     */
    @Test fun theLaunchSweepFinishesAnInterruptedDelete() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"))
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("m", "t", "user", "look", 1)))
        dao.insertChat(ThreadEntity("u", null, 1), listOf(MessageEntity("n", "u", "user", "keep", 1)))
        val gone = stored(dao, files, "m", "t"); val kept = stored(dao, files, "n", "u")
        dao.deleteThread("t")   // the rows only: the process died before ChatRepository.delete reached its sweep
        assertTrue(files.resolve(gone)!!.exists())
        val relaunched = ChatRepository(dao, files = AttachmentFiles(files.dir))
        assertEquals(1, relaunched.sweepAttachmentFiles())
        assertFalse(files.resolve(gone)!!.exists())
        assertTrue("a live row's file is never swept", files.resolve(kept)!!.exists())
    }

    /**
     * An import commits on the application's scope while a chat is deleted: its rows land after the sweep has read the
     * rows, its file before the sweep walks the directory. That file is live and must stay.
     */
    @Test fun aSweepNeverTakesAFileCommittedWhileItReadTheRows() = runTest {
        val list = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"))
        list.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("m", "t", "user", "look", 1)))
        list.insertChat(ThreadEntity("i", null, 1), listOf(MessageEntity("near:i:1", "i", "user", "imported", 1)))
        stored(list, files, "m", "t")
        var imported: String? = null
        val dao = object : ChatDao by list {
            override suspend fun attachmentPaths(): List<String> = list.attachmentPaths().also {
                if (imported == null) imported = stored(list, files, "near:i:1", "i")
            }
        }
        ChatRepository(dao, files = files).delete("t")
        assertTrue("the import's committed image survives the delete's sweep", files.resolve(imported!!)!!.exists())
    }

    /**
     * The import runs on the application's scope, so it outlives the activity; a new activity's launch sweep (the app
     * left with back and opened again, the process alive) must not take the pending files it is still writing.
     */
    @Test fun aRelaunchedActivityLeavesARunningImportsPendingFiles() = runTest {
        val dao = ListChatDao(); val dir = tmp.newFolder("attachments")
        val importing = AttachmentFiles(dir)
        dao.insertChat(ThreadEntity("i", null, 1), listOf(MessageEntity("near:i:1", "i", "user", "imported", 1)))
        val pending = importing.newPending("jpg").apply { writeBytes(byteArrayOf(9)) }
        assertEquals(0, ChatRepository(dao, files = AttachmentFiles(dir)).sweepAttachmentFiles())
        assertTrue(pending.exists())
        dao.insertAttachments(listOf(attachment("near:i:1", 0, "near-i-1.jpg")))
        assertTrue("the import still commits its image", importing.commit(pending, "near-i-1.jpg"))
    }

    /** While something the sweep cannot see is putting files here (a dev build's restore), the sweep removes nothing. */
    @Test fun aHeldSweepRemovesNothing() = runTest {
        var held = true
        val files = AttachmentFiles(tmp.newFolder("attachments"), held = { held })
        val stray = files.resolve("t/restored.jpg")!!.apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        val orphan = File(files.dir, "pending/left.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        assertEquals(0, files.sweep(includePending = true) { emptyList() })
        assertTrue(stray.exists() && orphan.exists())
        held = false
        assertEquals(2, files.sweep(includePending = true) { emptyList() })
        assertFalse(stray.exists() || orphan.exists())
    }

    @Test fun launchClearsWhatAnInterruptedImportLeftPending() = runTest {
        val dao = ListChatDao(); val files = AttachmentFiles(tmp.newFolder("attachments"))
        val repo = ChatRepository(dao, files = files)
        // left by a process that died mid-import: under pending/, but no writer in this process made it
        val orphan = File(files.dir, "pending/left.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        val stray = files.resolve("nobody.jpg")!!.apply { writeBytes(byteArrayOf(1)) }
        files.sweep { emptyList() }
        assertTrue("an ordinary sweep leaves pending files: an import may be writing them", orphan.exists())
        assertFalse(stray.exists())
        assertEquals(1, repo.sweepAttachmentFiles())
        assertFalse(orphan.exists())
    }
}
