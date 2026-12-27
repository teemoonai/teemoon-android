// protects: 2026-12-27: a reply that ran into the time limit stayed on the screen and was saved as failed with no text: gone at the next start.
package ai.teemoon.app

import ai.teemoon.confidential.E2EEError
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.Tool
import ai.teemoon.inference.ToolCallState
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShownTextIsSavedTest {
    private val dispatcher = StandardTestDispatcher()
    private val vms = ArrayList<ChatViewModel>()
    @Before fun up() = Dispatchers.setMain(dispatcher)
    @After fun down() { vms.forEach { it.viewModelScope.cancel() }; dispatcher.scheduler.advanceUntilIdle(); Dispatchers.resetMain() }

    private val dao = FakeChatDao().also { it.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = "t", timestamp = 0) }
    private fun chat(run: suspend (request: Int, onPartial: (String) -> Unit) -> TurnResult): ChatViewModel { var request = 0
        return ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { Provider.fireworks }, credential = { "sk-test" }, makeTransport = { _, _, _, _, _, _, _ -> object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit) = run(++request, onPartial)
        } }).also { vms += it } }

    /** The chat as the next start shows it. */
    private suspend fun kotlinx.coroutines.test.TestScope.afterARestart(): Pair<String, String?> {
        val vm = chat { _, _ -> error("asks nothing") }
        vm.restore(dao.messages("t")); advanceUntilIdle()
        return vm.state.value.messages.last { it.role == "assistant" }.let { it.text to it.status }
    }
    private val http = LlmError(LlmError.Source.Provider("p"), "the server had a problem.", httpStatus = 500)

    @Test fun whatWasShownIsThereAfterARestart() = runTest(dispatcher) {
        for (failure in listOf(java.net.SocketTimeoutException("timeout"), java.io.IOException("reset"), http, IllegalStateException("a bug"))) {
            dao.messages.clear()
            val vm = chat { _, onPartial -> onPartial("The Louvre, then"); throw failure }
            vm.send("paris?"); advanceUntilIdle()
            assertNotNull("$failure: the card says why", vm.state.value.lastError)
            assertEquals("$failure: on the screen", "The Louvre, then" to "cutOff", vm.state.value.messages.last().let { it.text to it.status })
            assertEquals("$failure: after a restart", "The Louvre, then" to "cutOff", afterARestart())
        }
    }

    /** conformance/vendor/turnends.json `failureAfterText`, through the chat, its reply machine and its store, read back as the next start reads them. */
    @Test fun aFailedTurnKeepsWhatTheKitSays() = runTest(dispatcher) {
        val cases = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResourceAsStream("/turnends.json")!!.reader().readText()).jsonObject["failureAfterText"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(6, cases.size)
        for (case in cases) {
            fun s(k: String) = case[k]!!.jsonPrimitive.content
            dao.messages.clear()
            val name = s("name"); val text = s("text") == "true"; val harder = s("thinkHarder") == "true"; val search = "after a search" in name
            val failure = when (s("error")) { "http" -> http; "streamError" -> LlmError(LlmError.Source.Provider("p"), "overloaded", httpStatus = 529); "other" -> IllegalStateException("a bug")
                "undecryptable" -> LlmError(LlmError.Source.Provider("p"), "x", underlyingError = E2EEError.DecryptionFailed); else -> error("$case") }
            var asked = 0
            val vm = chat { _, onPartial -> asked++
                if (harder && asked == 1) { onPartial("The old reply."); return@chat TurnResult(content = "The old reply.", finishReason = "stop") }
                if (search && asked == 2) throw failure
                if (text) onPartial("The Louvre")
                if (search) return@chat TurnResult(content = "The Louvre", toolCalls = mapOf(0 to ToolCallState("c", "no_such_tool", "{}")), finishReason = "tool_calls")
                throw failure
            }
            vm.send("paris?"); advanceUntilIdle()
            if (harder) { vm.thinkHarder(vm.state.value.messages.last().id); advanceUntilIdle() }
            assertEquals("$name: precondition: every request went out", if (search || harder) 2 else 1, asked)
            assertEquals("$name: the card", s("card") == "true", vm.state.value.lastError != null)
            val want = if (s("saved") == "oldReply") "The old reply." to "complete" else (if (s("shown") == "true") "The Louvre" else "") to s("saved")
            assertEquals("$name: on the screen", want.first, vm.state.value.messages.lastOrNull { it.role == "assistant" }?.text.orEmpty())
            assertEquals("$name: after a restart", want, afterARestart())
            assertEquals("$name: one reply", 1, dao.messages.count { it.role == "assistant" })
        }
    }

    /** A failure before any word is one, and a reply that did not open keeps nothing. */
    @Test fun nothingShownOrNothingOpenedKeepsNothing() = runTest(dispatcher) {
        chat { _, _ -> throw http }.send("paris?"); advanceUntilIdle()
        assertEquals("" to "failed", afterARestart())
        dao.messages.clear()
        chat { _, onPartial -> onPartial("The"); throw LlmError(LlmError.Source.Provider("p"), "x", underlyingError = E2EEError.DecryptionFailed) }.send("paris?"); advanceUntilIdle()
        assertEquals("" to "decryptFailed", afterARestart())
    }
}
