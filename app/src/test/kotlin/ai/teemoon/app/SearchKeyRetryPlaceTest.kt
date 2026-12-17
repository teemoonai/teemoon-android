// ports: teemoon/Inference/SearchKeyRetry.swift (iOS v1.2.1; iOS fix/121-search-retry-place: the same rule, the same cases,
//        the endpoint pin included — the whole address, ProviderStore.endpointKey, pm 2026-12-16)
//        1.2.1 audit F1: the pending retry recorded the thread and the question, never the place it was asked of, and the
//        re-ask went to whatever place was current. A question asked on the device, a cloud setup added and a Brave key
//        accepted in one settings visit: the question, its photos and the chat history went to the cloud setup, with no tap.
package ai.teemoon.app

import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A question is re-asked only of the place it was asked of. Offline: every place's transport is a fake that records
 * what it was sent, so a request to a place the question was never asked of is a failed assertion, not a network call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchKeyRetryPlaceTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    /** What one place was sent. Its first turn calls the keyless web_search (the offer's trigger), as on-device Gemma does. */
    private class Wire(private val offers: Boolean) : GenerationTransport {
        val requests = ArrayList<List<Map<String, Any>>>()
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            requests += messages
            if (offers && requests.size == 1) tools.first().execute("""{"query":"weather in lisbon today"}""")
            val answer = if (requests.size == 1) "from memory: mild." else "searched: 19° and sunny."
            onPartial(answer); return TurnResult(content = answer)
        }
    }

    private val gemma = Provider(id = "on-device-gemma", name = "Gemma", endpoint = "on-device", model = "gemma-3n-e4b", requiresAPIKey = false)
    private val cloud = Provider.openRouter
    /** A computer at home: the place whose address the edit form changes (same record, same id, same model). */
    private val home = Provider(id = "home-mac", name = "mac", endpoint = "http://192.168.1.10:11434/v1", model = "qwen3", requiresAPIKey = false)

    private inner class Harness {
        val retry = SearchKeyRetry()
        var key: String? = null
        /** The current place: what Settings › places changes (saving a new setup makes it current). */
        var place: Provider? = gemma
        /** One wire per place id, model and address, made when a turn is built for it. */
        val wires = LinkedHashMap<String, Wire>()
        fun sentTo(p: Provider): Int = wires["${p.id}|${p.model}|${p.endpoint}"]?.requests?.size ?: 0
        val sentAnywhere: Int get() = wires.values.sumOf { it.requests.size }
        val vm = ChatViewModel(threadId = "t1", provider = { place }, credential = { "sk-test" }, groundingKey = { key }, searchRetry = retry,
            makeTransport = { p, _, model, _, _, _, _ -> wires.getOrPut("${p.id}|$model|${p.endpoint}") { Wire(offers = wires.isEmpty()) } })
        /** Settings › search: the key is stored and, Brave having accepted it, the retry armed. */
        fun braveAccepts(k: String) { key = k; retry.keyAccepted(k) }
        /** Back on the chat (the settings sheet closed): AppState.returnedToChat with the open chats. */
        fun returnToChat() = retry.returnedToChat(currentKey = key) { p -> if (p.threadID == "t1") vm.retryPendingSearch(p) else false }
        suspend fun TestScope.askOnDevice() = ask(gemma)
        suspend fun TestScope.ask(of: Provider) { place = of; vm.send("what's the weather in lisbon?"); advanceUntilIdle()
            assertEquals("the keyless turn raised no offer", 1, vm.state.value.offers.size)
            assertEquals(1, sentTo(of)) }
    }

    /** The audit's scenario: on-device question, then one settings visit adds a cloud setup and a Brave key. */
    @Test fun aQuestionAskedOnDeviceIsNotSentToACloudSetupAddedInSettings() = runTest(dispatcher) {
        val h = Harness(); with(h) { askOnDevice() }
        h.place = cloud            // settings › places › add: saving makes it current
        h.braveAccepts("good")     // settings › search: Brave accepts the key
        val reAsked = h.returnToChat(); advanceUntilIdle()   // settings closes
        assertEquals("the question, asked on the device, went to the cloud setup", 0, h.sentTo(cloud))
        assertEquals("a refused retry was sent somewhere", 1, h.sentAnywhere)
        assertEquals(false, reAsked)
        assertEquals("the refusal changed the chat", listOf("user" to "what's the weather in lisbon?", "assistant" to "from memory: mild."),
            h.vm.state.value.messages.map { it.role to it.text })
    }

    @Test fun aChangedModelSendsNothing() = runTest(dispatcher) {
        val h = Harness(); with(h) { askOnDevice() }
        val otherModel = gemma.copy(model = "gemma-3n-e2b")
        h.place = otherModel       // the same place, another model picked
        h.braveAccepts("good")
        h.returnToChat(); advanceUntilIdle()
        assertEquals("the question went to a model it was not asked of", 0, h.sentTo(otherModel))
        assertEquals(1, h.sentAnywhere)
    }

    /** Refused is consumed: the place put back later (or the settings sheet opened and closed again) re-asks nothing. */
    @Test fun aRefusedRetryIsNeverSentLater() = runTest(dispatcher) {
        val h = Harness(); with(h) { askOnDevice() }
        h.place = cloud; h.braveAccepts("good")
        h.returnToChat(); advanceUntilIdle()
        h.place = gemma
        h.returnToChat(); advanceUntilIdle()
        h.braveAccepts("good"); h.returnToChat(); advanceUntilIdle()
        assertEquals(0, h.sentTo(cloud))
        assertEquals("a refused retry came back later", 1, h.sentAnywhere)
    }

    @Test fun noPlaceLeftSendsNothing() = runTest(dispatcher) {
        val h = Harness(); with(h) { askOnDevice() }
        h.place = null; h.braveAccepts("good")
        assertEquals(false, h.returnToChat()); advanceUntilIdle()
        assertEquals(1, h.sentAnywhere)
    }

    /**
     * pm 2026-12-16: the place's address is part of the place. settings › places › edit keeps the record's id and its
     * model, so an address changed in the same settings visit passed as "the same place" and the question, its photos
     * and the history went to a server it was never asked of. Refused, and consumed like any refusal.
     */
    @Test fun aPlaceEditedToAnotherEndpointSendsNothing() = runTest(dispatcher) {
        val h = Harness(); with(h) { ask(home) }
        val edited = home.copy(endpoint = "http://192.168.1.99:11434/v1")
        h.place = edited           // settings › places › edit: another address, saved
        h.braveAccepts("good")     // settings › search: Brave accepts the key
        val reAsked = h.returnToChat(); advanceUntilIdle()   // settings closes
        assertEquals("the question went to an address it was not asked of", 0, h.sentTo(edited))
        assertEquals("a refused retry was sent somewhere", 1, h.sentAnywhere)
        assertEquals(false, reAsked)
        // the offer is consumed: the address put back, the sheet closed again, the key accepted again — nothing
        h.place = home
        h.returnToChat(); advanceUntilIdle()
        h.braveAccepts("good"); h.returnToChat(); advanceUntilIdle()
        assertEquals("a refused retry came back later", 1, h.sentAnywhere)
    }

    /** The scheme, the host's port, or no port: any one of them changed is another address. */
    @Test fun anotherPortOrSchemeSendsNothing() {
        for (address in listOf("http://192.168.1.10:8080/v1", "https://192.168.1.10:11434/v1", "http://192.168.1.10/v1")) refusedAt(address)
    }

    /**
     * pm 2026-12-16, the iOS rule: the path is part of the address. Two servers can share a host and port and differ
     * only by path (a proxy's "/v1" and "/v2", "/team-a" and "/team-b"), so the question is not sent to the other one.
     */
    @Test fun aPathOnlyChangeSendsNothing() {
        for (address in listOf("http://192.168.1.10:11434/v2", "http://192.168.1.10:11434", "http://192.168.1.10:11434/v1/chat/completions")) refusedAt(address)
    }

    /** [home] edited to [address] in the settings visit the key was accepted in: nothing is sent, and the refusal is consumed. */
    private fun refusedAt(address: String) = runTest(dispatcher) {
        val h = Harness(); with(h) { ask(home) }
        val edited = home.copy(endpoint = address)
        h.place = edited; h.braveAccepts("good")
        assertEquals(address, false, h.returnToChat()); advanceUntilIdle()
        assertEquals(address, 0, h.sentTo(edited)); assertEquals(address, 1, h.sentAnywhere)
        h.place = home; h.braveAccepts("good"); h.returnToChat(); advanceUntilIdle()
        assertEquals("$address: a refused retry came back later", 1, h.sentAnywhere)
    }

    /** The same address spelled another way (case, a trailing slash) is the place the question was asked of. */
    @Test fun theSameEndpointSpelledAnotherWayIsAskedAgain() = runTest(dispatcher) {
        val h = Harness(); with(h) { ask(home) }
        val respelled = home.copy(endpoint = "HTTP://192.168.1.10:11434/v1/")
        h.place = respelled; h.braveAccepts("good")
        assertTrue(h.returnToChat()); advanceUntilIdle()
        assertEquals(1, h.sentTo(respelled)); assertEquals(2, h.sentAnywhere)
    }

    /** #67 still holds: the place the question was asked of, unchanged, is asked again once the key is accepted. */
    @Test fun theSamePlaceIsAskedAgain() = runTest(dispatcher) {
        val h = Harness(); with(h) { askOnDevice() }
        h.braveAccepts("good")
        assertTrue(h.returnToChat()); advanceUntilIdle()
        assertEquals("the question was not asked again", 2, h.sentTo(gemma))
        assertEquals(2, h.sentAnywhere)
        assertEquals("searched: 19° and sunny.", h.vm.state.value.messages.last().text)
    }

    /** Another place looked at and the first one put back before settings closes: it is the place the question was asked of. */
    @Test fun thePlacePutBackBeforeReturningIsAskedAgain() = runTest(dispatcher) {
        val h = Harness(); with(h) { askOnDevice() }
        h.place = cloud; h.braveAccepts("good"); h.place = gemma
        assertTrue(h.returnToChat()); advanceUntilIdle()
        assertEquals(2, h.sentTo(gemma)); assertEquals(0, h.sentTo(cloud))
    }
}
