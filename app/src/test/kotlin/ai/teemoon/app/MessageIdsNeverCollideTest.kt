// protects: two sends that start in the same millisecond write rows with different ids (1.2.2). A question's id was its
// send time alone ("m-<ms>"), so the newer question took the older one's id: the store kept one row for two messages and
// SearchKeyRetryFromSettingsTest.noRetryWhenANewerQuestionWasAsked saw the old question asked again (flaky, 2026-12-17).
package ai.teemoon.app

import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MessageIdsNeverCollideTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    private object Echo : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            onPartial("ok"); return TurnResult(content = "ok")
        }
    }

    @Test fun twoSendsInOneMillisecondGetTwoQuestionsAndTwoReplies() = runTest(dispatcher) {
        // a clock that never moves: every send starts in the same millisecond
        val vm = ChatViewModel(threadId = "t1", provider = { Provider.fireworks }, credential = { "sk-test" }, groundingKey = { null },
            makeTransport = { _, _, _, _, _, _, _ -> Echo }, now = { 1_766_000_000_000L })
        vm.send("one"); advanceUntilIdle()
        vm.send("two"); advanceUntilIdle()
        val messages = vm.state.value.messages
        assertEquals(listOf("user" to "one", "assistant" to "ok", "user" to "two", "assistant" to "ok"), messages.map { it.role to it.text })
        assertEquals("two messages share an id: ${messages.map { it.id }}", 4, messages.map { it.id }.toSet().size)
    }
}
