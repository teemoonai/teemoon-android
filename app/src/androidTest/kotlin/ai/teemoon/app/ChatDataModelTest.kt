package ai.teemoon.app

// ports: teemoonTests/DataModelTests.swift (iOS v1.2.0) — the persistence half, over a real Room database on the device
// (Room needs Android; Robolectric is not on the dependency list). The grounding-sources cases are :inference's
// GroundingSourceTest.
//
// ONE DELIBERATE DIFFERENCE, pinned rather than papered over. SwiftData's thread→messages relation has no delete rule,
// so a bare `delete(thread)` ORPHANS its messages (threadDelete_leavesMessagesBehindAsOrphans) and iOS cascades in app
// code (ThreadDeletion). Here the cascade is the SCHEMA's: MessageEntity's foreign key is ON DELETE CASCADE, and Room's
// generated ChatDatabase_Impl runs `PRAGMA foreign_keys = ON` at open. So the iOS rule "delete means delete — no
// orphans" holds at the lowest layer, and the cases below are what would catch that pragma, or that foreign key,
// going missing — the day a delete would start leaving the user's words behind, unsearchable and undeletable.

import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadFirstUser
import ai.teemoon.chat.ThreadListTitle
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatDataModelTest {
    private lateinit var db: ChatDatabase
    private lateinit var repo: ChatRepository

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, ChatDatabase::class.java).build()
        repo = ChatRepository(db.chatDao())
    }
    @After fun close() = db.close()

    /**
     * Every row in `messages`, read straight from SQLite. NOT the DAO's indexableMessageIds: that joins `threads`,
     * which is exactly what would hide an orphan from the case looking for one.
     */
    private data class Row(val content: String)
    private fun allMessages(): List<Row> = db.openHelper.readableDatabase.query("SELECT content FROM messages ORDER BY timestamp").use { c ->
        buildList { while (c.moveToNext()) add(Row(c.getString(0))) }
    }

    @Test fun aMessageStartsWithTheDefaults() = runBlocking {
        repo.createThread("t", 1)
        val m = repo.addMessage("m", "t", "user", "Hello", 1)
        assertEquals("user", m.role); assertEquals("Hello", m.content)
        assertNull(m.generatingTimeMs); assertNull(m.sourcesJson); assertFalse(m.isE2EE)
    }

    /** message_persistenceRoundtrip: the e2ee flag and the thread link survive the store. */
    @Test fun aMessageRoundTripsWithItsE2eeFlagAndThread() = runBlocking {
        repo.createThread("t", 1)
        repo.addMessage("m", "t", "user", "Persist me", 1, isE2EE = true)
        val back = repo.messages("t").first().single()
        assertEquals("Persist me", back.content); assertTrue(back.isE2EE); assertEquals("t", back.threadId)
    }

    /** thread_sortedMessages_ordersByTimestamp: 100, 200, 150 reads back 100, 150, 200 — insertion order is not the order. */
    @Test fun aThreadsMessagesReadInTimestampOrder() = runBlocking {
        repo.createThread("t", 1)
        repo.addMessage("a", "t", "user", "First", 100)
        repo.addMessage("b", "t", "assistant", "Second", 200)
        repo.addMessage("c", "t", "user", "Third", 150)
        assertEquals(listOf("First", "Third", "Second"), repo.messages("t").first().map { it.content })
    }

    /** thread_initGeneratesUniqueID, in the form this app mints ids: two new threads never share one. */
    @Test fun twoNewThreadsNeverShareAnId() = runBlocking {
        var n = 0
        val a = repo.newOrCurrentThread(null, 1) { "t-${n++}" }
        val b = repo.newOrCurrentThread(null, 2) { "t-${n++}" }
        assertNotEquals(a, b)
    }

    /** threadDeletion_deletesItsMessages: delete means delete — no orphans — and the other thread is untouched. */
    @Test fun deletingAThreadDeletesItsMessagesAndNothingElse() = runBlocking {
        repo.createThread("doomed", 1); repo.createThread("kept", 2)
        repo.addMessage("1", "doomed", "user", "going", 1)
        repo.addMessage("2", "doomed", "assistant", "also going", 2)
        repo.addMessage("3", "kept", "user", "staying", 3)
        repo.delete("doomed")
        assertEquals(listOf("staying"), allMessages().map { it.content })
    }

    /**
     * The SCHEMA cascades, not only the repository: a raw thread delete — the path iOS pins as orphaning — leaves no
     * message behind here. This is the case that fails if the foreign key or `PRAGMA foreign_keys` ever goes.
     */
    @Test fun aBareThreadDeleteCascadesAtTheSchema() = runBlocking {
        repo.createThread("t", 1)
        repo.addMessage("1", "t", "user", "first", 1); repo.addMessage("2", "t", "user", "second", 2)
        db.chatDao().deleteThread("t")
        assertTrue("messages outlived their thread", allMessages().isEmpty())
    }

    /**
     * The CONTROL for the case above: with `PRAGMA foreign_keys` off, the same delete leaves every message behind. It is
     * what makes the cascade case evidence rather than coincidence — if this ever passes WITHOUT orphans, SQLite is not
     * the thing enforcing the cascade and the case above proves nothing.
     */
    @Test fun withoutThePragmaTheSameDeleteOrphans() = runBlocking {
        repo.createThread("t", 1); repo.addMessage("1", "t", "user", "left behind", 1)
        db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys = OFF")
        db.chatDao().deleteThread("t")
        assertEquals(listOf("left behind"), allMessages().map { it.content })
    }

    /** threadDeletion_deleteAllSweepsThreadsAndMessages. */
    @Test fun deleteAllSweepsThreadsAndMessages() = runBlocking {
        repo.createThread("t", 1); repo.addMessage("1", "t", "user", "gone", 1)
        repo.deleteAll()
        assertTrue(repo.threads().first().isEmpty()); assertTrue(allMessages().isEmpty())
    }

    /**
     * ChatDao.observeFirstUserTexts — the SQL under the row title (iOS, kit rowtitle): one read for every thread,
     * and ThreadListTitle over it must give the kit's titles. Each chat below is one of the kit's cases.
     */
    @Test fun theFirstUserTextQueryFeedsTheKitsTitles() = runBlocking {
        suspend fun chat(id: String, vararg turns: Pair<String, String>) {
            repo.createThread(id, 1)
            turns.forEachIndexed { i, (role, text) -> repo.addMessage("$id-$i", id, role, text, 10L + i) }
        }
        chat("image-first", "user" to "", "assistant" to "A red bicycle.", "user" to "what colour is the bell?", "assistant" to "Silver.")
        chat("image-only", "user" to "", "assistant" to "A red bicycle.", "user" to "", "assistant" to "Another bicycle.")
        chat("whitespace-first", "user" to " \n\t ", "assistant" to "?", "user" to "how far is the moon?")
        chat("assistant-first", "system" to "You are helpful.", "assistant" to "Hi! How can I help?", "user" to "plan a picnic")
        chat("padded", "user" to "\n  first line\nsecond line  \n")
        chat("assistant-only", "assistant" to "Hello.")
        repo.createThread("empty", 1)
        val rows = db.chatDao().observeFirstUserTexts().first().associateBy { it.threadId }
        assertEquals(7, rows.size)   // every thread, in one read
        assertEquals(ThreadFirstUser("image-first", "what colour is the bell?", true), rows["image-first"])
        assertEquals(ThreadFirstUser("image-only", null, true), rows["image-only"])
        assertEquals(ThreadFirstUser("whitespace-first", "how far is the moon?", true), rows["whitespace-first"])
        assertEquals(ThreadFirstUser("assistant-first", "plan a picnic", true), rows["assistant-first"])
        assertEquals(ThreadFirstUser("assistant-only", null, false), rows["assistant-only"])
        assertEquals(ThreadFirstUser("empty", null, false), rows["empty"])
        val title = { id: String, stored: String? -> ThreadListTitle.text(stored, rows[id]) }
        assertEquals("what colour is the bell?", title("image-first", null))
        assertEquals("image", title("image-only", null))
        assertEquals("how far is the moon?", title("whitespace-first", null))
        assertEquals("plan a picnic", title("assistant-first", null))
        assertEquals("first line\nsecond line", title("padded", null))
        assertEquals("untitled", title("assistant-only", null))
        assertEquals("untitled", title("empty", null))
        // Android only: the placeholder a send of images alone stored before this fix gives way to the text
        assertEquals("what colour is the bell?", title("image-first", "3 images"))
        assertEquals("image", title("image-only", "image"))
        assertEquals("Two days in Lisbon", title("image-first", "Two days in Lisbon"))
    }
}
