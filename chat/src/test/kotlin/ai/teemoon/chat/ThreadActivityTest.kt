// protects: the chats list sorts by last activity (1.2.2, the maintainer's call 2026-12-17) — a chat you send in, or that a
// reply finishes in, moves to the top; opening, reading or renaming one doesn't; a store from before 1.2.2 is put in that
// order once, at the first launch after the update, and nothing but the threads' time changes.
package ai.teemoon.chat

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

class ThreadActivityTest {
    /** What the list shows first: ChatDao's ORDER BY timestamp DESC. */
    private fun ListChatDao.order() = threads.sortedByDescending { it.timestamp }.map { it.id }

    /** Two chats with history: "old" made long ago, "new" made later; nothing has happened in either since. */
    private fun store() = ListChatDao().apply {
        threads += ThreadEntity("old", "old chat", 1_000); messages += MessageEntity("o1", "old", "user", "hi", 1_000)
        threads += ThreadEntity("new", "new chat", 5_000); messages += MessageEntity("n1", "new", "user", "hey", 5_000)
    }

    // The iOS rule (the maintainer's call, 2026-12-17): a chat moves only when a reply completes or is cut off, never
    // when the question is sent. iOS port pending (1.2.2).
    @Test fun aSendDoesNotMoveAChatItsReplyEndingDoes() = runTest {
        val dao = store(); val repo = ChatRepository(dao)
        assertEquals(listOf("new", "old"), dao.order())
        repo.addMessage("o2", "old", "user", "one more thing", now = 9_000)
        assertEquals("the send", listOf("new", "old"), dao.order())
        assertEquals(1_000L, dao.thread("old")!!.timestamp)
        repo.addMessage("o3", "old", "assistant", "", now = 9_001, status = ReplyStatus.INTERRUPTED.rawValue)
        assertEquals("the reply starting", 1_000L, dao.thread("old")!!.timestamp)
        repo.addMessage("o3", "old", "assistant", "the answer", now = 9_500, status = ReplyStatus.COMPLETE.rawValue)
        assertEquals("the reply ending", listOf("old", "new"), dao.order())
        assertEquals(9_500L, dao.thread("old")!!.timestamp)
    }

    // iOS moves a chat ONLY when a reply ends complete or cutOff (the maintainer's decision, 2026-12-17): a reply the user stopped,
    // one that failed, one that could not be decrypted and one left interrupted are not activity. iOS port pending (1.2.2).
    @Test fun onlyAReplyThatEndsCompleteOrCutOffMovesItsChat() = runTest {
        val moves = setOf(ReplyStatus.COMPLETE, ReplyStatus.CUT_OFF)
        for (s in ReplyStatus.entries) {
            val d = store(); val r = ChatRepository(d)
            // a turn writes its reply row "interrupted" when it starts, then the same row with its end
            r.addMessage("o2", "old", "assistant", "", now = 7_000, status = ReplyStatus.INTERRUPTED.rawValue)
            r.addMessage("o2", "old", "assistant", "an answer", now = 8_000, status = s.rawValue)
            assertEquals(s.rawValue, s in moves, ThreadActivity.isActivity("assistant", s.rawValue))
            assertEquals(s.rawValue, if (s in moves) listOf("old", "new") else listOf("new", "old"), d.order())
            assertEquals(s.rawValue, if (s in moves) 8_000L else 1_000L, d.thread("old")!!.timestamp)
        }
        assertFalse(ThreadActivity.isActivity("assistant", null))
        assertFalse(ThreadActivity.isActivity("user", ReplyStatus.COMPLETE.rawValue))
    }

    @Test fun thinkHarderSReplyLandingIsActivity() = runTest {
        val dao = store(); val repo = ChatRepository(dao)
        dao.messages += MessageEntity("o2", "old", "assistant", "first try", 1_001, status = "complete")
        repo.supersede(listOf("o2"), dao.messages.first { it.id == "o1" }, askedAt = 8_000,
            reply = MessageEntity("o3", "old", "assistant", "a better answer", 8_500, status = "complete"))
        assertEquals(listOf("old", "new"), dao.order()); assertEquals(8_500L, dao.thread("old")!!.timestamp)
    }

    @Test fun openingReadingOrRenamingAChatDoesNotMoveIt() = runTest {
        val dao = store(); val repo = ChatRepository(dao)
        repo.thread("old"); dao.messages("old"); repo.rename("old", "a new name"); repo.storeGeneratedTitle("old", "generated")
        assertEquals(listOf("new", "old"), dao.order())
        assertEquals(1_000L, dao.thread("old")!!.timestamp)
    }

    @Test fun aReplyNeverMovesAChatBackwards() = runTest {
        val dao = store(); val repo = ChatRepository(dao)
        // a clock that stepped back, or a reply stamped before the chat's newest activity
        repo.addMessage("n2", "new", "assistant", "late", now = 4_000, status = ReplyStatus.COMPLETE.rawValue)
        assertEquals(5_000L, dao.thread("new")!!.timestamp)
    }

    // MARK: the one-time pass

    private class MemFlag(var value: Boolean = false) : ThreadActivity.Flag { override fun isSet() = value; override fun set() { value = true } }

    @Test fun theOneTimePassRunsOnceAndIsFlagged() = runTest {
        val dao = store(); dao.messages += MessageEntity("o2", "old", "assistant", "late answer", 9_000, status = "complete")
        val flag = MemFlag()
        assertTrue(ThreadActivity.backfillOnce(dao, flag)); assertTrue(flag.value)
        assertEquals(listOf("old", "new"), dao.order())
        // flagged: a second launch does not run it again (a later send's time is never rewritten back)
        dao.threads.replaceAll { if (it.id == "new") it.copy(timestamp = 20_000) else it }
        assertFalse(ThreadActivity.backfillOnce(dao, flag))
        assertEquals(20_000L, dao.thread("new")!!.timestamp)
    }

    @Test fun aPassThatThrowsIsNotFlaggedAndRunsAgainNextLaunch() = runTest {
        val flag = MemFlag()
        val failing = object : ChatDao by store() { override suspend fun backfillThreadActivity() { throw IllegalStateException("disk I/O error") } }
        val thrown = runCatching { ThreadActivity.backfillOnce(failing, flag) }.exceptionOrNull()
        assertTrue("the failure reaches the caller", thrown is IllegalStateException)
        assertFalse(flag.value)
    }

    // MARK: the real SQL, on SQLite (the version-4 schema as Room exports it)

    private val dir = File("schemas/ai.teemoon.chat.ChatDatabase")
    private fun openV4(): Connection {
        val schema = Json.parseToJsonElement(File(dir, "4.json").readText()).jsonObject["database"]!!.jsonObject
        val c = DriverManager.getConnection("jdbc:sqlite::memory:")
        c.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys = ON")
            for (e in schema["entities"]!!.jsonArray.map { it.jsonObject }) {
                val table = e["tableName"]!!.jsonPrimitive.content
                st.execute(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                for (i in e["indices"]?.jsonArray.orEmpty()) st.execute(i.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            // "buried": made first, replied in last. "recent": made later, nothing since. "empty": a chat with no message.
            // "imported": the near.ai import already stamped it with its last message's time.
            st.execute("INSERT INTO threads VALUES ('buried', 'an old chat', 1000, NULL), ('recent', NULL, 5000, 'generated'), ('empty', NULL, 7000, NULL), ('near:conv_x', 'Lisbon', 3000, 'imported')")
            st.execute("INSERT INTO messages VALUES ('b1', 'buried', 'user', 'first', 1000, 1, NULL, NULL, NULL, NULL), " +
                "('b2', 'buried', 'assistant', 'answer', 1200, 1, '[{\"url\":\"https://x\"}]', 4200, 'complete', NULL), " +
                "('b3', 'buried', 'user', 'back weeks later', 9000, 0, NULL, NULL, NULL, 'pending|k'), " +
                "('b4', 'buried', 'assistant', '', 9001, 0, NULL, NULL, 'interrupted', NULL), " +
                "('r1', 'recent', 'user', 'hello', 5000, 0, NULL, NULL, NULL, NULL), ('r2', 'recent', 'assistant', 'hi', 6000, 0, NULL, 900, 'complete', NULL), " +
                "('x1', 'near:conv_x', 'user', 'lisbon?', 2000, 0, NULL, NULL, NULL, NULL), ('x2', 'near:conv_x', 'assistant', 'yes', 3000, 0, NULL, NULL, NULL, NULL)")
            st.execute("INSERT INTO attachments VALUES ('a1', 'b1', 0, 'image/jpeg', 640, 480, 'abc.jpg', x'0102')")
        }
        return c
    }

    private fun Connection.rows(sql: String): List<List<Any?>> = createStatement().use { st -> st.executeQuery(sql).use { r ->
        val n = r.metaData.columnCount
        generateSequence { if (r.next()) (1..n).map { i -> r.getObject(i).let { if (it is ByteArray) it.toList() else it } } else null }.toList() } }
    private fun Connection.order() = rows("SELECT id FROM threads ORDER BY timestamp DESC").map { it[0] }

    @Test fun theOneTimePassOrdersAnExistingStoreByLastMessageAndChangesNothingElse() {
        openV4().use { c ->
            val messages = c.rows("SELECT * FROM messages ORDER BY id"); val attachments = c.rows("SELECT * FROM attachments ORDER BY id")
            val threadsBut = { c.rows("SELECT id, title, titleSource FROM threads ORDER BY id") }
            val before = threadsBut()
            assertEquals(listOf("empty", "recent", "near:conv_x", "buried"), c.order())

            c.createStatement().use { it.execute(ThreadActivity.BACKFILL_SQL) }
            // buried's newest message is the interrupted placeholder at 9001; the empty chat keeps its own time
            assertEquals(listOf("buried", "empty", "recent", "near:conv_x"), c.order())
            assertEquals(listOf(listOf("buried", 9001), listOf("empty", 7000), listOf("near:conv_x", 3000), listOf("recent", 6000)),
                c.rows("SELECT id, timestamp FROM threads ORDER BY id"))
            assertEquals("no message changes", messages, c.rows("SELECT * FROM messages ORDER BY id"))
            assertEquals("no attachment changes", attachments, c.rows("SELECT * FROM attachments ORDER BY id"))
            assertEquals("only the time of a thread changes", before, threadsBut())

            // idempotent: a second run gives the same store
            val once = c.rows("SELECT * FROM threads ORDER BY id")
            c.createStatement().use { it.execute(ThreadActivity.BACKFILL_SQL) }
            assertEquals(once, c.rows("SELECT * FROM threads ORDER BY id"))
        }
    }

    @Test fun theBumpMovesOneChatForwardOnlyAndTouchesNothingElse() {
        openV4().use { c ->
            val others = c.rows("SELECT * FROM threads WHERE id <> 'buried' ORDER BY id"); val messages = c.rows("SELECT * FROM messages ORDER BY id")
            fun bump(id: String, at: Long) = c.prepareStatement(ThreadActivity.BUMP_SQL.replace(":at", "?").replace(":id", "?")).use { it.setLong(1, at); it.setString(2, id); it.executeUpdate() }
            bump("buried", 10_000)
            assertEquals("buried", c.order().first())
            bump("buried", 2_000)
            assertEquals(listOf(listOf(10_000)), c.rows("SELECT timestamp FROM threads WHERE id = 'buried'"))
            assertEquals(others, c.rows("SELECT * FROM threads WHERE id <> 'buried' ORDER BY id"))
            assertEquals(messages, c.rows("SELECT * FROM messages ORDER BY id"))
        }
    }
}
