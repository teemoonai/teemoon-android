// protects: a question sent with photos is never stored without them (send-path hunt, 2026-12-22). Its row and its photos' rows
// were two writes; a process killed between them left the question alone, for good. Room's own transaction, so a real database.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import ai.teemoon.chat.AttachmentEntity
import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class QuestionStoredWholeTest {
    @Test fun aWriteCutOffAtThePhotosStoresNothingAndKeepsTheOldTurn() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ChatDatabase::class.java).build()
        val dao = db.chatDao()
        dao.insertChat(ThreadEntity("t", null, 1), listOf(MessageEntity("m-1", "t", "user", "look", 1)))
        val row = { id: String -> AttachmentEntity(id, "m-2", 0, "image/jpeg", 1, 1, "$id.jpg", ByteArray(1)) }
        // the second photo's row can't be written: the transaction ends there, as a kill would end it
        assertTrue(runCatching { dao.replaceQuestion(listOf("m-1"), MessageEntity("m-2", "t", "user", "look", 2), listOf(row("a"), row("a"))) }.isFailure)
        assertEquals("a question without its photos, or the old one gone", listOf("m-1"), dao.messages("t").map { it.id })
        dao.replaceQuestion(listOf("m-1"), MessageEntity("m-2", "t", "user", "look", 2), listOf(row("a"), row("b")))
        assertEquals(listOf("m-2") to 2, dao.messages("t").map { it.id } to dao.attachmentsFor(listOf("m-2")).size)
        db.close()
    }
}
