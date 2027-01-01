// ports: teemoonTests/HeldSendTests.swift @ iOS port pending (1.2.2) (the view-model half)
//
// The held send on the send path: a held question is an ordinary saved user message with NO reply row and nothing on the wire;
// when its file lands the release asks it through the ordinary retry and it is answered; a fresh send in the chat ends
// the hold; a new process (a relaunch) releases it only if its file landed — a relaunch mid-download ends it, as the
// download is not restarted. The machine's own transitions are chat HeldSendTest.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HeldSendChatTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain() }

    private val gemma = ai.teemoon.providers.LocalModelCatalog.all[0].id
    private val phone = Provider.local(ai.teemoon.providers.LocalModelCatalog.all[0])

    class Storage : HeldSendMachine.Storage { var v: String? = null; override fun read() = v; override fun write(json: String?): Boolean { v = json; return true } }

    private class Answering : GenerationTransport {
        var calls = 0; var lastUser: String? = null
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            calls += 1; lastUser = messages.lastOrNull { it["role"] == "user" }?.get("content") as? String
            onPartial("an answer"); return TurnResult(content = "an answer")
        }
    }

    private fun vm(dao: FakeChatDao, machine: HeldSendMachine, transport: Answering) =
        // the held phone model is the active place: a release goes nowhere else (HeldSendRulesTest rule 1)
        ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { phone }, makeTransport = { _, _, _, _ -> transport }, heldSends = machine)

    private fun dao() = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }

    @Test fun holdingSavesTheQuestionWithNoReplyAndSendsNothing() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Answering()
        val vm = vm(dao, machine, wire)
        assertTrue(vm.hold("what's the tallest tree?", gemma)); advanceUntilIdle()
        assertEquals("the question sits in the chat; no reply row until it sends", listOf("user"), dao.messages.filter { it.threadId == "t" }.map { it.role })
        assertEquals(listOf("user"), vm.state.value.messages.map { it.role })
        assertEquals(0, wire.calls)
        assertEquals("sends when gemma is ready · 37%", vm.heldLine(0.37))
        assertFalse("a blank prompt holds nothing", vm.hold("  ", gemma))
    }

    @Test fun theReleasedQuestionIsAskedThroughRetryAndAnswered() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Answering()
        val vm = vm(dao, machine, wire)
        vm.hold("first", gemma); vm.hold("second", gemma); advanceUntilIdle()
        assertNull("nothing until the file lands", vm.takeHeldRelease(gemma) { false })
        val release = vm.takeHeldRelease(gemma) { true }
        assertNotNull(release)
        assertEquals("gemma is ready — sending", vm.heldLine(null))
        vm.retryHeld(release!!.messageID); advanceUntilIdle()
        assertEquals(1, wire.calls)
        assertEquals("one turn answers both; the newest is asked", "second", wire.lastUser)
        assertEquals(listOf("user", "user", "assistant"), dao.messages.filter { it.threadId == "t" }.map { it.role })
        assertNull("the released turn ended: the line goes with it", vm.heldLine(null))
        assertNull("once", vm.takeHeldRelease(gemma) { true })
    }

    @Test fun aFreshSendInTheChatEndsItsHold() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Answering()
        val vm = vm(dao, machine, wire)
        vm.hold("held", gemma); advanceUntilIdle()
        vm.send("asked now"); advanceUntilIdle()
        assertNull(machine.held("t"))
        assertNull("it must not go out again when the file lands", vm.takeHeldRelease(gemma) { true })
        assertEquals(1, wire.calls)
    }

    /** The file landed, the chat not shown, then the process went: the new process finds the file and releases the hold. */
    @Test fun aHoldWhoseFileLandedSurvivesARelaunch() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Answering()
        vm(dao, HeldSendMachine(storage), wire).hold("asked before the relaunch", gemma); advanceUntilIdle()
        // a new process: a new machine on the same settings key, a new view model reading the stored chat
        val machine = HeldSendMachine(storage)
        machine.downloadsChanged(running = emptySet()) { it == gemma }   // AppState's first look: no job, the file landed
        val after = vm(dao, machine, wire)
        after.restore(dao.messages.filter { it.threadId == "t" }); advanceUntilIdle()   // the root replays the stored thread (MainActivity)
        assertEquals("sends when gemma is ready · 50%", after.heldLine(0.5))
        val release = after.takeHeldRelease(gemma) { true }
        assertNotNull("the question is read back from the store", release)
        after.retryHeld(release!!.messageID); advanceUntilIdle()
        assertEquals("asked before the relaunch", wire.lastUser)
    }

    /** A relaunch mid-download: nothing restarts the download, so no job and no file — the hold ENDS, shown as not sent. */
    @Test fun aRelaunchWithNoJobAndNoFileEndsTheHold() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Answering()
        vm(dao, HeldSendMachine(storage), wire).hold("asked before the relaunch", gemma); advanceUntilIdle()
        val machine = HeldSendMachine(storage)
        machine.downloadsChanged(running = emptySet()) { false }   // AppState's first look at the downloads in the new process
        val after = vm(dao, machine, wire)
        after.restore(dao.messages.filter { it.threadId == "t" }); advanceUntilIdle()
        assertNotNull("ENDED", machine.ended("t"))
        assertNull("no waiting line", after.heldLine(0.5))
        after.showEndedHold()
        assertEquals(FirstRunCopy.STOPPED, after.state.value.error)
        assertNull("never released, even once a later download lands", after.takeHeldRelease(gemma) { true })
        advanceUntilIdle()
        assertEquals(0, wire.calls)
    }
}
