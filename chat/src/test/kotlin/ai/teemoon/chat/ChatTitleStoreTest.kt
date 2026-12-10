// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.2.0; storeTitle: "checked against the row as it is NOW: a rename or import that landed
//        while the request ran wins") — ChatRepository.storeGeneratedTitle / rename over the store
package ai.teemoon.chat

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTitleStoreTest {
    private fun fresh(title: String? = null, source: String? = null): Pair<ListChatDao, ChatRepository> {
        val dao = ListChatDao(); dao.threads += ThreadEntity("t", title, 1L, source); return dao to ChatRepository(dao)
    }
    private fun ListChatDao.row() = threads.single()

    @Test fun aGeneratedTitleLandsOnAChatWithNoTitleAndNoSource() = runTest {
        val (dao, repo) = fresh()
        assertTrue(repo.storeGeneratedTitle("t", "things to see in paris"))
        assertEquals("things to see in paris", dao.row().title); assertEquals("generated", dao.row().titleSource)
    }

    @Test fun aManualImportedOrOlderTitleIsNeverOverwritten() = runTest {
        for ((title, source) in listOf("mine" to "manual", "theirs" to "imported", "first words" to null, "gen" to "generated")) {
            val (dao, repo) = fresh(title, source)
            assertFalse("$source", repo.storeGeneratedTitle("t", "new"))
            assertEquals(title, dao.row().title); assertEquals(source, dao.row().titleSource)
        }
    }

    /** A rename that clears the field leaves manual with no title: the chat is never auto-titled either (CHAT_TITLES.md "Storage"). */
    @Test fun aClearedRenameKeepsManualSoTheChatIsNeverTitled() = runTest {
        val (dao, repo) = fresh()
        repo.rename("t", "   ")
        assertNull(dao.row().title); assertEquals("manual", dao.row().titleSource)
        assertFalse(repo.storeGeneratedTitle("t", "late title"))
        assertNull(dao.row().title)
        assertFalse(ChatTitleTrigger.shouldRequest(ChatTitleTrigger.State(ChatTitleTrigger.TurnEnd.COMPLETE, 1, dao.row().title, ChatTitleSource.fromRaw(dao.row().titleSource), true, true, false)))
    }

    @Test fun renameSavesTheTrimmedNameWithSourceManual() = runTest {
        val (dao, repo) = fresh("old words", "generated")
        repo.rename("t", "  lisbon weekend  ")
        assertEquals("lisbon weekend", dao.row().title); assertEquals("manual", dao.row().titleSource)
    }

    @Test fun aChatThatIsGoneStoresNothing() = runTest {
        val dao = ListChatDao(); val repo = ChatRepository(dao)
        assertFalse(repo.storeGeneratedTitle("gone", "x"))
    }

    /** The rename lands BETWEEN the read and the write: the compare-and-set sees the row changed and the generated title loses. */
    @Test fun aRenameBetweenTheReadAndTheWriteWins() = runTest {
        val inner = ListChatDao(); inner.threads += ThreadEntity("t", null, 1L)
        val racing = object : ChatDao by inner {
            override suspend fun thread(id: String): ThreadEntity? = inner.thread(id).also { inner.rename(id, "my paris notes") }
        }
        assertFalse(ChatRepository(racing).storeGeneratedTitle("t", "trip to paris"))
        assertEquals("my paris notes", inner.threads.single().title); assertEquals("manual", inner.threads.single().titleSource)
    }
}
