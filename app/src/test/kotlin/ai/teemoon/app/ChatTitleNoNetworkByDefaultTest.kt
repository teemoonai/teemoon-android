// Android-only (1.2.2, 's Android half): a ChatViewModel built without a title transport sends no title request.
//
// The view model defaulted to the place's real HTTP path for titles (ChatTitleRequest.liveTransport), so every unit test
// built on a repo with an untitled thread row and no makeTitleTransport sent its first reply to the place's real endpoint
// (api.fireworks.ai, cloud-api.near.ai) as a title request, from a background coroutine nobody awaited. The app's one
// host passes its own (MainActivity: makeTitleTransport = app::titleTransportFor), so the default is the test default:
// none. Written red first.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatTitleNoNetworkByDefaultTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { kotlinx.coroutines.Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset() }
    @After fun down() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class Turn : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            onPartial("The Louvre, then the Seine."); return TurnResult(content = "The Louvre, then the Seine.", finishReason = "stop")
        }
    }

    @Test fun anUntitledThreadWithNoTitleTransportStartsNoTitleRequest() = runTest(dispatcher) {
        // plain TLS places: an attested one (near.ai) gates the turn itself before any title
        for (place in listOf(Provider.fireworks, Provider.grok)) {
            ChatTitlesThisLaunch.reset()
            val dao = FakeChatDao(); dao.threads += ThreadEntity(id = "t", title = null, timestamp = 0)
            val clock = java.util.concurrent.atomic.AtomicLong(1_756_900_000_000L)
            // everything a title needs (a repo, an untitled row, titles on, a cloud place) but a title transport
            val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" },
                now = { clock.addAndGet(1_000) }, makeTransport = { _, _, _, _, _, _, _ -> Turn() }, generatedTitlesEnabled = { true })
            val held = mutableListOf<Boolean>()
            vm.onTitleWork = { held += it }
            vm.send("what should i see in paris?"); advanceUntilIdle()
            assertEquals("${place.name}: the reply was not stored", "The Louvre, then the Seine.", dao.messages.last().content)
            assertEquals("${place.name}: a title request started with no title transport (the real network)", emptyList<Boolean>(), held)
            assertNull(vm.state.value.titleRequestDebugInfo)
            assertNull(dao.threads.single().title)
        }
    }
}
