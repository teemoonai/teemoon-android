// android-first: iOS port pending (1.2.2)
//
// The chat with the first-run redesign off (FirstRunRedesign; the maintainer's call, 2026-12-22): sending while the model
// downloads refuses, the draft stays; a question an earlier beta held shows as not sent, with its retry and remove.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.SendPrep
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HeldSendOffChatTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain() }

    private val gemma = LocalModelCatalog.all[0].id
    private val phone = Provider.local(LocalModelCatalog.all[0])
    private val asked = ArrayList<String?>()
    private val transport = object : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            asked += messages.lastOrNull { it["role"] == "user" }?.get("content") as? String
            onPartial("an answer"); return TurnResult(content = "an answer")
        }
    }
    private var onPhone = true
    private fun vm(dao: FakeChatDao, storage: HeldSendChatTest.Storage, mayHold: Boolean = FirstRunRedesign.ON) =
        ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { phone }, makeTransport = { _, _, _, _, _, _, _ -> transport },
            heldSends = HeldSendMachine(storage, mayHold), phonePlace = { if (onPhone) phone else null }, phoneCanRun = { true })
    private fun dao() = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }

    /** The store and the settings key as a beta that held a message left them. */
    private suspend fun kotlinx.coroutines.test.TestScope.beta(dao: FakeChatDao, storage: HeldSendChatTest.Storage) {
        assertTrue(vm(dao, storage, mayHold = true).hold("what's the tallest tree?", gemma)); advanceUntilIdle()
    }

    @Test fun sendingWhileItDownloadsHoldsNothing() = runTest(dispatcher) {
        val dao = dao(); val storage = HeldSendChatTest.Storage(); val vm = vm(dao, storage)
        assertFalse(vm.mayHold)
        assertEquals("the still-downloading alert", SendPrep.BLOCKED_DOWNLOADING,
            SendPrep.prepare("hi", hasProvider = true, isDownloading = true, trust = TrustSendPolicy.ALLOW, canHold = vm.mayHold))
        assertFalse(vm.hold("hi", gemma)); advanceUntilIdle()
        assertTrue(vm.state.value.messages.isEmpty()); assertTrue(dao.messages.isEmpty()); assertNull(storage.v)
    }

    @Test fun aBetasHeldQuestionIsShownNotSentAndNeverGoesByItself() = runTest(dispatcher) {
        val dao = dao(); val storage = HeldSendChatTest.Storage(); beta(dao, storage)
        val vm = vm(dao, storage); vm.restore(dao.messages.filter { it.threadId == "t" }); advanceUntilIdle()
        assertNull("its file is here: nothing goes", vm.takeHeldRelease(gemma) { true })
        vm.showEndedHold()
        val id = vm.state.value.messages.single().id
        assertEquals("the question is still in the chat", "what's the tallest tree?", vm.state.value.messages.single().text)
        assertEquals(setOf(id), vm.notSent())
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.notSentLine(id)); assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        assertTrue(vm.canRetryOnPhone(id)); assertTrue(vm.canRemove())
        assertNull(vm.heldLine(0.4)); assertTrue(asked.isEmpty())
        vm.retryQuestion(id); advanceUntilIdle()
        assertEquals(listOf<String?>("what's the tallest tree?"), asked)
        assertTrue("answered: nothing is left not sent", vm.notSent().isEmpty())
    }

    @Test fun itsRetryWithTheModelMissingHoldsNothingAndSaysWhy() = runTest(dispatcher) {
        val dao = dao(); val storage = HeldSendChatTest.Storage(); beta(dao, storage)
        onPhone = false
        val vm = vm(dao, storage); vm.restore(dao.messages.filter { it.threadId == "t" }); advanceUntilIdle()
        val id = vm.state.value.messages.single().id
        vm.retryQuestion(id); advanceUntilIdle()
        assertEquals("gemma isn't ready on this phone", vm.state.value.notice)
        assertEquals("still there, still not sent", setOf(id), vm.notSent())
        assertTrue(asked.isEmpty())
        onPhone = true
        assertNull("and it did not become held", vm.takeHeldRelease(gemma) { true })
    }

    @Test fun itCanBeRemoved() = runTest(dispatcher) {
        val dao = dao(); val storage = HeldSendChatTest.Storage(); beta(dao, storage)
        val vm = vm(dao, storage); vm.restore(dao.messages.filter { it.threadId == "t" }); advanceUntilIdle()
        vm.removeQuestion(vm.state.value.messages.single().id); advanceUntilIdle()
        assertTrue(vm.state.value.messages.isEmpty()); assertTrue(dao.messages.isEmpty()); assertTrue(vm.notSent().isEmpty()); assertTrue(asked.isEmpty())
    }
}
