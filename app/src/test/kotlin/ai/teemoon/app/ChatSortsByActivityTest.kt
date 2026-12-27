// protects: the chats list sorts by last activity (1.2.2, the maintainer's call 2026-12-17), through the chat screen's own
// send and reply paths: a reply finishing in an old chat moves it to the top; the send itself doesn't (the iOS rule: a
// chat moves only when a reply completes or is cut off), and opening it doesn't.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatSortsByActivityTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain() }

    /** "old": made at 1 000 and answered then; "new": made at 5 000. The list (ORDER BY timestamp DESC) shows new first. */
    private fun store() = FakeChatDao().apply {
        threads += ThreadEntity("old", null, 1_000); messages += MessageEntity("o1", "old", "user", "hi", 1_000)
        messages += MessageEntity("o2", "old", "assistant", "hello", 1_100, status = "complete")
        threads += ThreadEntity("new", null, 5_000); messages += MessageEntity("n1", "new", "user", "hey", 5_000)
    }
    private fun FakeChatDao.order() = threads.sortedByDescending { it.timestamp }.map { it.id }

    /** A transport that answers when [answer] completes, so the test can look between the send and the reply. */
    private fun transport(answer: CompletableDeferred<String>) = object : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit) =
            TurnResult(content = answer.await())
    }

    @Test fun theReplyFinishingMovesTheChatUpTheSendDoesNot() = runTest(dispatcher) {
        val dao = store(); var clock = 10_000L
        val answer = CompletableDeferred<String>()
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "old", provider = { Provider.fireworks },
            makeTransport = { _, _, _, _, _, _, _ -> transport(answer) }, now = { clock })
        advanceUntilIdle()
        assertEquals("opening a chat does not move it", listOf("new", "old"), dao.order())
        assertEquals(1_000L, dao.thread("old")!!.timestamp)

        vm.send("one more question"); advanceUntilIdle()
        assertEquals("the send, its reply still to come", listOf("new", "old"), dao.order())
        assertEquals(1_000L, dao.thread("old")!!.timestamp)

        clock = 12_000L
        answer.complete("the answer"); advanceUntilIdle()
        val reply = dao.messages.last { it.threadId == "old" && it.role == "assistant" }
        assertEquals("complete", reply.status)
        assertEquals("the reply finishing", reply.timestamp, dao.thread("old")!!.timestamp)
        assertEquals(12_000L, dao.thread("old")!!.timestamp)
        assertEquals(listOf("old", "new"), dao.order())
    }
}
