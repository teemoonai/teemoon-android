// Android-only (the counterpart of iOS's v5-UUID check, audit 2026-11-25 on port/112-exposure): IncidentExposure.wasImported reads an id's
// SHAPE, so it is only right while no row teemoon writes holds a colon and every import row's id does. This test takes the ids from the
// writers' own code, not hand-typed strings: a future id format with a colon fails here instead of silently reordering chats.
package ai.teemoon.app

import ai.teemoon.chat.AttachmentEntity
import ai.teemoon.chat.IncidentExposure
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.MessageIds
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.imports.ChatImport
import ai.teemoon.chat.imports.ChatImportWriter
import ai.teemoon.chat.imports.ImportStore
import ai.teemoon.chat.imports.IngestedImage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class MessageIdsAreNotImportKeysTest {

    @Test fun theIdsASendWritesAreNotImported() {
        for (startMs in listOf(0L, 1L, 1_793_923_200_000L, Long.MAX_VALUE)) {
            assertFalse(MessageIds.question(startMs), IncidentExposure.wasImported(MessageIds.question(startMs)))
            assertFalse(MessageIds.reply(startMs), IncidentExposure.wasImported(MessageIds.reply(startMs)))
            // a Think Harder reply names its question (lows4) — an import key's colon included — and holds no colon itself
            for (q in listOf(MessageIds.question(startMs), "near:chat-1:msg-9", "uitest-fixture-3-4")) {
                val id = MessageIds.reaskReply(startMs, q)
                assertFalse(id, IncidentExposure.wasImported(id))
                assertEquals(q, MessageIds.questionOfReply(id))
                assertEquals(startMs, MessageIds.stampOfReply(id))
            }
        }
    }

    /** ChatViewModel takes both ids from MessageIds (a source check, so the test can't pass over ids the app no longer builds that way). */
    @Test fun chatViewModelBuildsItsIdsThroughMessageIds() {
        val source = java.io.File("src/main/kotlin/ai/teemoon/app/ChatViewModel.kt").readText()
        assertTrue(source.contains("MessageIds.stamp(startMs)"))
        assertTrue(source.contains("MessageIds.question(idStamp)"))
        assertTrue(source.contains("MessageIds.reply(idStamp)"))
        assertTrue(source.contains("MessageIds.reaskReply(idStamp, it.id)"))
        assertFalse("an inline id again", Regex("""\"[ma]-\$""").containsMatchIn(source))
    }

    @Test fun theUiSeedIdsAreNotImported() {
        val ids = listOf(seedMessageId("scratch", 0), seedMessageId("scratch", 1), seedMessageId("long", 12), seedMessageId("fixture", 3, 4),
            seedMessageId("many", 7, 0), seedMessageId("many", 7, 1))
        assertEquals("uitest-fixture-3-4", seedMessageId("fixture", 3, 4))
        for (id in ids) assertFalse(id, IncidentExposure.wasImported(id))
    }

    @Test fun everyIdChatImportWriterWritesIsImported() = runTest {
        val written = ArrayList<MessageEntity>()
        val store = object : ImportStore {
            override suspend fun hasThread(id: String) = false
            override suspend fun insertChat(thread: ThreadEntity, messages: List<MessageEntity>) { written += messages }
            override suspend fun insertChat(thread: ThreadEntity, messages: List<MessageEntity>, attachments: List<AttachmentEntity>, files: List<IngestedImage>) { written += messages }
        }
        val export = javaClass.getResourceAsStream("/import/near/near-chat-export-v1.json")!!.readBytes()
        ChatImport.run(ByteArrayInputStream(export), ChatImportWriter(store, { null }))
        assertTrue("the sample writes rows", written.size >= 2)
        for (m in written) assertTrue(m.id, IncidentExposure.wasImported(m.id))
    }
}
