// ports: teemoonTests/UnconfiguredSearchTests.swift (iOS v1.3.0; PendingSearchRetry: the offer card's re-ask, here from every route)
//        ANDROID LEADS (1.2.1): a Brave key Brave accepted in Settings › search re-asks the question the keyless
//        offer was raised for, once, as the offer card does. iOS has the same gap (pendingSearchRetry is set only by the card).
//        teemoon/Inference/SearchKeyRetry.swift (iOS v1.3.0; iOS fix/121-search-retry-place: the place rule and the
//        endpoint pin — theSamePlaceAtAnotherEndpointIsNeverDue, theSameEndpointRespelledIsStillDue; the pin is
//        ProviderStore.endpointKey, the whole address, so a path-only change refuses — 2026-12-16)
//        teemoon/Chat/ChatViewModel.swift, the Settings close path (no sha: iOS fix/121-search-off-stays-off has not
//        landed): SearchOffStaysOffFromSettingsTest — an unchanged stored key is never checked, switched on or re-asked for
package ai.teemoon.app

import ai.teemoon.inference.BraveWebSearchTool.KeyCheck
import ai.teemoon.inference.BraveWebSearchTool.KeyCheckResult
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderAccounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The pure rule: what is pending, when it is due, and that it is handed out once. */
class SearchKeyRetryRuleTest {
    private val asked = ChatGeneration.PendingSearchRetry("t1", "q1", "p1", "m1", SearchKeyRetry.endpointOf("https://a.example/v1"))

    @Test fun aKeyAcceptedInSettingsMakesTheOfferedQuestionDueOnReturn() {
        val r = SearchKeyRetry()
        r.offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); r.keyAccepted("good")
        assertEquals(asked, r.takeDue(currentKey = "good"))
    }

    @Test fun itIsHandedOutExactlyOnce() {
        val r = SearchKeyRetry()
        r.offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); r.keyAccepted("good"); r.keyAccepted("good")
        assertEquals(asked, r.takeDue("good"))
        assertNull("handed out twice", r.takeDue("good"))
        r.keyAccepted("good")
        assertNull("a later valid key re-armed a question already asked again", r.takeDue("good"))
    }

    @Test fun anInvalidKeyArmsNothing() {
        val r = SearchKeyRetry()
        r.offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1")
        // Settings stores a key Brave rejected all the same (an unreachable Brave is not a bad key) — and turns search on
        assertNull(r.takeDue(currentKey = "rejected"))
    }

    @Test fun aKeyRemovedOrReplacedBeforeReturnDoesNotRetry() {
        val removed = SearchKeyRetry().apply { offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); keyAccepted("good") }
        assertNull(removed.takeDue(currentKey = null))
        assertNull("consumed even when it could not run, as the card's", removed.takeDue("good"))
        val replaced = SearchKeyRetry().apply { offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); keyAccepted("good") }
        assertNull("a key Brave never accepted took the accepted one's place", replaced.takeDue(currentKey = "typo"))
    }

    @Test fun nothingIsDueWithoutAnOffer() {
        val r = SearchKeyRetry(); r.keyAccepted("good")
        assertNull(r.takeDue("good"))
    }

    @Test fun anOfferSettledInItsThreadIsNoLongerPending() {
        for (settle in listOf<(SearchKeyRetry) -> Unit>({ it.offerSettled("t1") }, { it.threadDeleted("t1") })) {
            val r = SearchKeyRetry(); r.offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); settle(r); r.keyAccepted("good")
            assertNull(r.takeDue("good"))
        }
        val other = SearchKeyRetry(); other.offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); other.offerSettled("t2"); other.keyAccepted("good")
        assertEquals("another thread's dismissal took this one's offer", asked, other.takeDue("good"))
    }

    @Test fun theNewestOfferIsThePendingOne() {
        val r = SearchKeyRetry(); r.offerRaised("t1", "q1", "p1", "m1", "https://a.example/v1"); r.offerRaised("t2", "q2", "p1", "m1", "https://a.example/v1"); r.keyAccepted("good")
        assertEquals(asked.copy(threadID = "t2", userMessageID = "q2"), r.takeDue("good"))
    }

    @Test fun stillAskableOnlyWhileItIsTheThreadsLatestQuestion() {
        fun askable(threadID: String = "t1", exists: Boolean = true, latest: String? = "q1") =
            SearchKeyRetry.stillAskable(asked, threadID = threadID, threadExists = exists, latestQuestionID = latest, currentPlaceID = "p1", currentModel = "m1", currentEndpoint = "https://a.example/v1")
        assertTrue(askable())
        assertTrue(!askable(latest = "q2"))
        assertTrue(!askable(exists = false))
        assertTrue(!askable(threadID = "t2"))
        assertTrue(!askable(latest = null))
    }

    /** 1.2.1 audit F1: only the place and the model the question was asked of; no place at all is a different place. */
    @Test fun stillAskableOnlyOfThePlaceAndModelItWasAskedOf() {
        fun askable(place: String?, model: String?) =
            SearchKeyRetry.stillAskable(asked, threadID = "t1", threadExists = true, latestQuestionID = "q1", currentPlaceID = place, currentModel = model, currentEndpoint = "https://a.example/v1")
        assertTrue(askable("p1", "m1"))
        assertTrue("another place", !askable("p2", "m1"))
        assertTrue("another model", !askable("p1", "m2"))
        assertTrue("no place", !askable(null, null))
        assertTrue(!askable("p1", null)); assertTrue(!askable(null, "m1"))
    }

    private fun askableAt(endpoint: String?) =
        SearchKeyRetry.stillAskable(asked, threadID = "t1", threadExists = true, latestQuestionID = "q1", currentPlaceID = "p1", currentModel = "m1", currentEndpoint = endpoint)

    /**
     * 2026-12-16: and only at the address it was asked at. The scheme, the host and the port, changed one at a time,
     * are each another endpoint — and so is anything that is not the address as saved: a lookalike host, a userinfo
     * prefix, a query, no scheme, nothing, the on-device place.
     */
    @Test fun theSamePlaceAtAnotherEndpointIsNeverDue() {
        assertTrue(askableAt("https://a.example/v1"))
        assertTrue("scheme", !askableAt("http://a.example/v1"))
        assertTrue("host", !askableAt("https://b.example/v1"))
        assertTrue("port", !askableAt("https://a.example:8443/v1"))
        for (other in listOf("https://a.example.evil.test/v1", "https://a.example:443@evil.test/v1", "https://evil.test/v1?h=a.example",
            "a.example/v1", "", "on-device"))
            assertTrue(other, !askableAt(other))
        assertTrue("no address", !askableAt(null))
    }

    /**
     * The path is part of the address (iOS ProviderStore.endpointKey, 2026-12-16): two servers can share a host and
     * differ only by path, so "/v2" on the same host is a server the question was never asked of. Refusing costs one
     * re-ask by hand; sending leaks the question.
     */
    @Test fun aPathOnlyChangeIsAnotherEndpoint() {
        for (other in listOf("https://a.example/v2", "https://a.example/v1/chat/completions", "https://a.example", "https://a.example/",
            "https://a.example/api/v1", "https://a.example/v1?x=1"))
            assertTrue(other, !askableAt(other))
        // the whole string, so the default port written out is another spelling of the address, and refuses too
        assertTrue(!askableAt("https://a.example:443/v1"))
    }

    /** The same address typed another way — case, trailing slashes, spaces around it — is the endpoint it was asked at. */
    @Test fun theSameEndpointRespelledIsStillDue() {
        for (same in listOf("https://a.example/v1", "HTTPS://A.Example/V1", "https://a.example/v1/", "https://a.example/v1//", "  https://a.example/v1/ "))
            assertTrue(same, askableAt(same))
    }

    /** An address is the provider store's key for it — the one spelling both platforms compare, never a second one here. */
    @Test fun anAddressIsTheProviderStoresEndpointKey() {
        assertEquals("https://openrouter.ai/api/v1", SearchKeyRetry.endpointOf("https://OpenRouter.ai/api/v1/"))
        assertEquals("http://192.168.1.10:11434/v1/chat/completions", SearchKeyRetry.endpointOf("http://192.168.1.10:11434/v1/chat/completions"))
        assertEquals("http://mac.local", SearchKeyRetry.endpointOf("http://mac.local"))
        for (e in listOf("https://OpenRouter.ai/api/v1/", " Mac.local:11434/v1/ ", "on-device", ""))
            assertEquals(e, ProviderAccounts.endpointKey(e), SearchKeyRetry.endpointOf(e))
    }

    /** Not a URL at all (the on-device place): it equals only itself. */
    @Test fun anEndpointThatIsNotAURLEqualsOnlyItself() {
        val onDevice = ChatGeneration.PendingSearchRetry("t1", "q1", "on-device-gemma", "gemma", SearchKeyRetry.endpointOf("on-device"))
        fun same(endpoint: String?) = SearchKeyRetry.samePlace(onDevice, "on-device-gemma", "gemma", endpoint)
        assertTrue(same("on-device")); assertTrue(same(" On-Device "))
        for (other in listOf("on-device-2", "http://on-device", "https://on-device/v1", "on-device/v1", ""))
            assertTrue(other, !same(other))
        assertTrue(!same(null))
    }

    /** The offer stores the address already read: a saved spelling is never what is compared. */
    @Test fun theOfferKeepsTheAddressItWasRaisedAt() {
        val r = SearchKeyRetry(); r.offerRaised("t1", "q1", "p1", "m1", "HTTP://192.168.1.10:11434/v1/"); r.keyAccepted("good")
        assertEquals(ChatGeneration.PendingSearchRetry("t1", "q1", "p1", "m1", "http://192.168.1.10:11434/v1"), r.takeDue("good"))
    }

    @Test fun theOfferKeepsThePlaceItWasRaisedAt() {
        val r = SearchKeyRetry(); r.offerRaised("t1", "q1", "on-device", "gemma", "on-device"); r.keyAccepted("good")
        assertEquals(ChatGeneration.PendingSearchRetry("t1", "q1", "on-device", "gemma", "on-device"), r.takeDue("good"))
    }
}

/** Settings › search's check: the key Brave accepted is the one handed on (it arms the retry with exactly that key). */
class SearchKeyCheckHandsOnTheKeyTest {
    @Test fun aValidHandsOnItsKeyAndARejectionNothing() = runTest {
        val accepted = mutableListOf<String>()
        SearchKeyCheck(verify = { KeyCheckResult(KeyCheck.VALID) }, onValid = { accepted += it }).commit("good")
        SearchKeyCheck(verify = { KeyCheckResult(KeyCheck.REJECTED, 401) }, onValid = { accepted += it }).commit("bad")
        assertEquals(listOf("good"), accepted)
    }
}

/**
 * end to end through the chat's view model, offline: the keyless tool raises the offer (it never touches
 * the network without a key), the Settings route accepts a key, the user comes back, and the question is asked again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchKeyRetryFromSettingsTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    /** The first turn calls the keyless web_search (the offer's trigger); every later turn answers without a tool. */
    private class FakeSearchTurns : GenerationTransport {
        var calls = 0
        val toolNames = mutableListOf<List<String>>()
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            calls++; toolNames += tools.map { it.name }
            if (calls == 1) tools.first().execute("""{"query":"weather in lisbon today"}""")
            val answer = if (calls == 1) "from memory: mild." else "searched: 19° and sunny."
            onPartial(answer); return TurnResult(content = answer)
        }
    }

    private inner class Harness {
        val retry = SearchKeyRetry()
        var key: String? = null
        val transport = FakeSearchTurns()
        /**
         * The view model's clock, one millisecond on per read. A question's id is its send time (MessageIds.question, "m-<ms>"):
         * on the wall clock two sends in one fast test land in the same millisecond, the newer question takes the old one's id,
         * and noRetryWhenANewerQuestionWasAsked saw the old question asked again (expected 2 calls, was 3; flaky, 2026-12-17).
         * A person can't ask twice in a millisecond; a test can, so the harness keeps its own time.
         */
        private var clockMs = 1_766_000_000_000L
        val vm = ChatViewModel(threadId = "t1", provider = { Provider.fireworks }, credential = { "sk-test" }, groundingKey = { key },
            searchRetry = retry, makeTransport = { _, _, _, _, _, _, _ -> transport }, now = { clockMs++ })
        /** Settings › search: the key is stored (grounding on) and, only when Brave accepted it, the retry armed. */
        fun settingsSaves(k: String, braveAccepted: Boolean) { key = k.ifBlank { null }; if (braveAccepted) retry.keyAccepted(k) }
        /** Back on the chat (the settings sheet closed): AppState.returnedToChat with the open chats. */
        fun returnToChat() = retry.returnedToChat(currentKey = key) { p -> if (p.threadID == "t1") vm.retryPendingSearch(p) else false }
        suspend fun TestScope.askKeyless() { vm.send("what's the weather in lisbon?"); advanceUntilIdle()
            assertEquals("the keyless turn raised no offer", 1, vm.state.value.offers.size) }
    }

    @Test fun aKeyAddedInSettingsRetriesThePendingQuestion() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.settingsSaves("good", braveAccepted = true)
        h.returnToChat(); advanceUntilIdle()
        assertEquals("the question was not asked again", 2, h.transport.calls)
        assertEquals(listOf("user" to "what's the weather in lisbon?", "assistant" to "searched: 19° and sunny."),
            h.vm.state.value.messages.map { it.role to it.text })
        assertTrue("the retry went out keyless", h.transport.toolNames.last().isNotEmpty())
    }

    @Test fun retriesExactlyOnce() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.settingsSaves("good", braveAccepted = true); h.returnToChat(); advanceUntilIdle()
        h.settingsSaves("good", braveAccepted = true); h.returnToChat(); advanceUntilIdle()
        h.returnToChat(); advanceUntilIdle()
        assertEquals(2, h.transport.calls)
    }

    @Test fun noRetryWhenANewerQuestionWasAsked() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.vm.send("never mind — a haiku?"); advanceUntilIdle()
        h.settingsSaves("good", braveAccepted = true); h.returnToChat(); advanceUntilIdle()
        assertEquals("the thread moved on and the old question was asked again", 2, h.transport.calls)
        assertEquals("never mind — a haiku?", h.vm.state.value.messages.last { it.role == "user" }.text)
    }

    @Test fun noRetryWhenTheThreadWasDeleted() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.settingsSaves("good", braveAccepted = true)
        h.vm.threadDeleted()   // the list deletes it; AppState also drops the offer, but the chat must refuse on its own
        h.returnToChat(); advanceUntilIdle()
        assertEquals(1, h.transport.calls)
    }

    @Test fun noRetryWhenTheChatIsNotOpenAnyMore() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.settingsSaves("good", braveAccepted = true)
        assertEquals(false, h.retry.returnedToChat(currentKey = h.key) { false })   // no open chat for t1
        h.returnToChat(); advanceUntilIdle()
        assertEquals("a dropped retry came back later", 1, h.transport.calls)
    }

    /** A turn that waits for a stopped one to end is under way: a key accepted in settings asks nothing over it, and says so. */
    @Test fun aKeyFromSettingsLeavesATurnThatWaitsAlone() = runTest(dispatcher) {
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>(); var calls = 0; val retry = SearchKeyRetry(); var key: String? = null; var clockMs = 1_766_000_000_000L
        val wire = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                calls++
                if (calls == 1) tools.first().execute("""{"query":"weather in lisbon today"}""")
                // a read that outlives the stop, as a blocked socket's does
                if (calls == 2) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { hold.await() }
                onPartial("answer $calls"); return TurnResult(content = "answer $calls")
            }
        }
        val vm = ChatViewModel(threadId = "t1", provider = { Provider.fireworks }, credential = { "sk-test" }, groundingKey = { key }, searchRetry = retry,
            makeTransport = { _, _, _, _, _, _, _ -> wire }, now = { clockMs++ })
        vm.send("what's the weather in lisbon?"); advanceUntilIdle()
        val reply = vm.state.value.messages.last().id
        vm.thinkHarder(reply); testScheduler.runCurrent(); vm.stop(); testScheduler.runCurrent()
        vm.thinkHarder(reply); testScheduler.runCurrent()          // the user's own Think Harder waits for the stopped turn
        val question = vm.state.value.messages.last { it.role == "user" }.id
        val asked = vm.retryPendingSearch(ChatGeneration.PendingSearchRetry("t1", question, Provider.fireworks.id, Provider.fireworks.model, SearchKeyRetry.endpointOf(Provider.fireworks.endpoint)))
        hold.complete(Unit); advanceUntilIdle()
        assertEquals("the user's Think Harder, and no other turn", 3, calls)
        assertTrue("it says it asked again, over a turn under way", !asked)
    }

    @Test fun anInvalidKeyDoesNotRetry() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.settingsSaves("rejected", braveAccepted = false); h.returnToChat(); advanceUntilIdle()
        assertEquals(1, h.transport.calls)
    }

    @Test fun aKeyRemovedBeforeReturnDoesNotRetry() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.settingsSaves("good", braveAccepted = true); h.settingsSaves("", braveAccepted = false)
        h.returnToChat(); advanceUntilIdle()
        assertEquals(1, h.transport.calls)
    }

    @Test fun theOfferCardsRetryIsNotRepeatedBySettings() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.key = "good"; h.vm.acceptSearchKey("good"); advanceUntilIdle()
        assertEquals("the card's own retry", 2, h.transport.calls)
        h.settingsSaves("good", braveAccepted = true); h.returnToChat(); advanceUntilIdle()
        assertEquals("asked a third time", 2, h.transport.calls)
    }

    @Test fun aDismissedOfferIsNotRetried() = runTest(dispatcher) {
        val h = Harness(); with(h) { askKeyless() }
        h.vm.dismissOffer()
        h.settingsSaves("good", braveAccepted = true); h.returnToChat(); advanceUntilIdle()
        assertEquals(1, h.transport.calls)
    }
}

/**
 * 1.2.1 audit of record, the privacy bug (review decision 2026-12-16, both platforms): coming back from Settings may
 * check the key with Brave, turn search on and re-ask ONLY when the Brave key was added or changed during that visit.
 * A stored key the user switched off stays off: no Brave request, no re-ask, and the offer stays pending.
 *
 * End to end and offline: the chat's view model on a fake wire, the real Settings › search visit (SearchKeyVisit +
 * SearchKeyCheck) on a counting stand-in for Brave's key check, and AppState's two writes (setBraveKey turns search on
 * with a stored key; groundingKey is the toggle AND a key) spelled out in the harness.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchOffStaysOffFromSettingsTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    /** The first turn calls web_search with no usable key (the offer's trigger); every later turn answers without a tool. */
    private class FakeSearchTurns : GenerationTransport {
        var calls = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            calls++
            if (calls == 1) tools.first().execute("""{"query":"weather in lisbon today"}""")
            val answer = if (calls == 1) "from memory: mild." else "searched: 19° and sunny."
            onPartial(answer); return TurnResult(content = answer)
        }
    }

    private inner class Harness(var storedKey: String?, var searchOn: Boolean, val scope: TestScope) {
        val retry = SearchKeyRetry()
        val transport = FakeSearchTurns()
        /** Every key sent to Brave to be checked: the fake transport Settings › search talks to. Brave accepts them all. */
        val braveRequests = mutableListOf<String>()
        val vm = ChatViewModel(threadId = "t1", provider = { Provider.fireworks }, credential = { "sk-test" },
            groundingKey = { storedKey.takeIf { searchOn } },   // AppState.groundingKey: the toggle AND a key
            searchRetry = retry, makeTransport = { _, _, _, _, _, _, _ -> transport })

        /** AppState.setBraveKey: stores (or clears) the key and turns search on with it. */
        private fun setBraveKey(k: String): String? { storedKey = k.trim().ifEmpty { null }; searchOn = storedKey != null; return null }

        /** Settings › search opened, as MainActivity wires it: the visit starts from the stored key. */
        fun openSearchSettings() = SearchKeyVisit(storedKey, save = ::setBraveKey,
            check = SearchKeyCheck(verify = { braveRequests += it; KeyCheckResult(KeyCheck.VALID) }, onValid = { searchOn = true; retry.keyAccepted(it) }),
            launch = { block -> scope.launch { block() } })

        /** Back on the chat (the settings sheet closed): AppState.returnedToChat with the open chats. */
        fun returnToChat() { if (retry.armed) retry.returnedToChat(currentKey = storedKey.takeIf { searchOn }) { p -> if (p.threadID == "t1") vm.retryPendingSearch(p) else false } }

        suspend fun askWithSearchUnavailable() { vm.send("what's the weather in lisbon?"); scope.advanceUntilIdle()
            assertEquals("the turn raised no offer", 1, vm.state.value.offers.size); assertEquals(1, transport.calls) }
    }

    /**
     * The bug: a key is stored, search is switched off, a cloud model asks for search (the offer), and the user visits
     * Settings without touching the key — the field is entered and left, which commits what it holds. Nothing may happen.
     */
    @Test fun anUnchangedStoredKeyLeavesSearchOffAndAsksNothing() = runTest(dispatcher) {
        val h = Harness(storedKey = "stored", searchOn = false, scope = this); h.askWithSearchUnavailable()
        val visit = h.openSearchSettings()
        visit.commit("stored"); advanceUntilIdle()      // the key field left as it was found
        h.returnToChat(); advanceUntilIdle()
        assertEquals("the stored key went to Brave though the user never changed it", emptyList<String>(), h.braveRequests)
        assertEquals("the user's off switch was undone without a tap", false, h.searchOn)
        assertEquals("the question was asked again", 1, h.transport.calls)
        assertEquals("the offer is no longer pending", 1, h.vm.state.value.offers.size)
        assertEquals("the stored key was rewritten", "stored", h.storedKey)
        // still pending for the route that is allowed to answer it: a key CHANGED on a later visit re-asks
        h.openSearchSettings().commit("new"); advanceUntilIdle()
        h.returnToChat(); advanceUntilIdle()
        assertEquals("the pending question was lost by the visit that changed nothing", 2, h.transport.calls)
    }

    /** The same key respelled with spaces around it is the same key (setBraveKey trims): still nothing. */
    @Test fun anUnchangedKeyWithSpacesAroundItIsUnchanged() = runTest(dispatcher) {
        val h = Harness(storedKey = "stored", searchOn = false, scope = this); h.askWithSearchUnavailable()
        h.openSearchSettings().commit("  stored "); advanceUntilIdle()
        h.returnToChat(); advanceUntilIdle()
        assertEquals(emptyList<String>(), h.braveRequests); assertEquals(false, h.searchOn); assertEquals(1, h.transport.calls)
    }

    /** still holds: the key CHANGED during the visit, with search off — checked once, search on, re-asked once, then never. */
    @Test fun aKeyChangedDuringTheVisitReAsksOnce() = runTest(dispatcher) {
        val h = Harness(storedKey = "stored", searchOn = false, scope = this); h.askWithSearchUnavailable()
        val visit = h.openSearchSettings()
        visit.commit("new"); advanceUntilIdle()
        assertEquals(listOf("new"), h.braveRequests)
        h.returnToChat(); advanceUntilIdle()
        assertEquals(true, h.searchOn); assertEquals("new", h.storedKey)
        assertEquals("the question was not asked again", 2, h.transport.calls)
        assertEquals(listOf("user" to "what's the weather in lisbon?", "assistant" to "searched: 19° and sunny."),
            h.vm.state.value.messages.map { it.role to it.text })
        // then never: leaving the field again (now unchanged), another visit, another return
        visit.commit("new"); advanceUntilIdle(); h.returnToChat(); advanceUntilIdle()
        h.openSearchSettings().commit("new"); advanceUntilIdle(); h.returnToChat(); advanceUntilIdle()
        assertEquals("asked a third time", 2, h.transport.calls)
        assertEquals("an unchanged key was checked again", listOf("new"), h.braveRequests)
    }

    /** as filed: no key at all, one added in Settings — re-asked once, then never. */
    @Test fun aKeyNewlyAddedInSettingsReAsksOnce() = runTest(dispatcher) {
        val h = Harness(storedKey = null, searchOn = false, scope = this); h.askWithSearchUnavailable()
        h.openSearchSettings().commit("good"); advanceUntilIdle()
        h.returnToChat(); advanceUntilIdle(); h.returnToChat(); advanceUntilIdle()
        assertEquals(listOf("good"), h.braveRequests); assertEquals(true, h.searchOn); assertEquals(2, h.transport.calls)
    }

    /** Removing the key is a change too: it is cleared (search off with it), nothing is checked and nothing re-asked. */
    @Test fun aKeyRemovedDuringTheVisitIsClearedAndAsksNothing() = runTest(dispatcher) {
        val h = Harness(storedKey = "stored", searchOn = false, scope = this); h.askWithSearchUnavailable()
        h.openSearchSettings().commit(""); advanceUntilIdle()
        h.returnToChat(); advanceUntilIdle()
        assertNull(h.storedKey); assertEquals(emptyList<String>(), h.braveRequests); assertEquals(false, h.searchOn); assertEquals(1, h.transport.calls)
    }
}

/**
 * 1.2.1 audit L2 (privacy): the offer CARD's key re-asked the latest question at whatever place was current when the key
 * was typed. Ask on the device, switch to a cloud setup, then paste the key into the old card: the question, its photos
 * and the chat history went to the cloud. The card's retry is pinned to the place, model and address the offer was raised
 * for, as the Settings route's is (audit F1); a different place now is not re-asked, and the question stays, "not sent".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfferCardRetryPlaceTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    private class FakeSearchTurns : GenerationTransport {
        val sentTo = mutableListOf<String>()
        /** How many turns search first, keyless. */
        var searches = 1
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            if (sentTo.size <= searches) tools.first().execute("""{"query":"weather in lisbon today"}""")
            val answer = if (sentTo.size == 1) "from memory: mild." else "searched: 19° and sunny."
            onPartial(answer); return TurnResult(content = answer)
        }
    }

    private val onDevice = Provider.local(ai.teemoon.providers.LocalModelCatalog.all.first())

    private fun TestScope.askOnDevice(current: () -> Provider, key: () -> String?): Pair<ChatViewModel, FakeSearchTurns> {
        val transport = FakeSearchTurns()
        var clockMs = 1_766_000_000_000L
        val vm = ChatViewModel(threadId = "t1", provider = current, credential = { "sk-test" }, groundingKey = key,
            searchRetry = SearchKeyRetry(), makeTransport = { p, _, _, _, _, _, _ -> transport.sentTo += p.id; transport }, now = { clockMs++ })
        vm.send("what's the weather in lisbon?"); advanceUntilIdle()
        assertEquals("the keyless on-device turn raised no offer", 1, vm.state.value.offers.size)
        return vm to transport
    }

    @Test fun aKeyOnTheOldCardAfterSwitchingToACloudPlaceSendsNothing() = runTest(dispatcher) {
        var current: Provider = onDevice; var key: String? = null
        val (vm, transport) = askOnDevice({ current }, { key })
        val before = vm.state.value.messages.map { it.role to it.text }
        current = Provider.fireworks                     // the user switches to a cloud place
        key = "good"; vm.acceptSearchKey("good"); advanceUntilIdle()   // ...then pastes the key into the old card
        assertEquals("the on-device question went to the cloud place: ${transport.sentTo}", listOf(onDevice.id), transport.sentTo)
        assertEquals("the question or its reply went missing", before, vm.state.value.messages.map { it.role to it.text })
        assertEquals("the question is not shown as not sent", ChatViewModel.SEARCH_RETRY_NOT_SENT, vm.state.value.error)
    }

    /** What happens between the paste and Brave's answer decides whether the question goes again; the key is saved either way. */
    @Test fun aPasteThatNoLongerStandsSavesTheKeyAndSendsNothing() = runTest(dispatcher) {
        val meanwhile = linkedMapOf<String, suspend TestScope.(ChatViewModel, FakeSearchTurns) -> Unit>(
            "nothing" to { _, _ -> },
            "another chat opened" to { vm, _ -> vm.chatClosed() },
            "another chat opened, and back" to { vm, _ -> vm.chatClosed(); vm.chatOpened() },
            "a newer question, with an offer of its own" to { vm, wire -> wire.searches = 2; vm.send("and in porto?"); testScheduler.runCurrent(); assertEquals(2, vm.state.value.offers.size) },
            "the same question again" to { vm, _ -> vm.retryLastTurn(); testScheduler.runCurrent() },
        )
        val ended = meanwhile.mapValues { (_, happens) ->
            var key: String? = null; val saved = ArrayList<String>(); val brave = kotlinx.coroutines.CompletableDeferred<KeyCheckResult>(); val transport = FakeSearchTurns(); var clockMs = 1_766_000_000_000L
            val vm = ChatViewModel(threadId = "t1", provider = { onDevice }, credential = { "sk-test" }, groundingKey = { key }, onBraveKey = { key = it; saved += it }, checkSearchKey = { brave.await() },
                searchRetry = SearchKeyRetry(), makeTransport = { p, _, _, _, _, _, _ -> transport.sentTo += p.id; transport }, now = { clockMs++ })
            vm.send("what's the weather in lisbon?"); advanceUntilIdle()
            vm.pasteSearchKey(vm.state.value.offers.keys.single(), "good"); testScheduler.runCurrent()
            happens(vm, transport); val before = transport.sentTo.size
            brave.complete(KeyCheckResult(KeyCheck.VALID)); advanceUntilIdle()
            Triple(saved.toList(), transport.sentTo.size - before, vm.state.value.error)
        }
        assertEquals(meanwhile.keys.associateWith { Triple(listOf("good"), if (it == "nothing") 1 else 0, null) }, ended)
    }

    @Test fun aKeyOnTheCardAtThePlaceItWasRaisedForReAsksThere() = runTest(dispatcher) {
        var key: String? = null
        val (vm, transport) = askOnDevice({ onDevice }, { key })
        key = "good"; vm.acceptSearchKey("good"); advanceUntilIdle()
        assertEquals(listOf(onDevice.id, onDevice.id), transport.sentTo)
        assertNull(vm.state.value.error)
    }
}

/** 1.2.1 delta audit: what Settings › search sends Brave, and a check the page's departure cancelled. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchKeyCheckHygieneTest {
    @Test fun braveIsSentTheTrimmedKeyAndNothingForABlankField() = runTest {
        val sent = mutableListOf<String>()
        val check = SearchKeyCheck(verify = { sent += it; KeyCheckResult(KeyCheck.VALID) }, onValid = {})
        val visit = SearchKeyVisit("old", save = { null }, check = check, launch = { block -> launch { block() } })
        visit.commit("  good  "); advanceUntilIdle()
        assertEquals("the untrimmed text went to Brave", listOf("good"), sent)
        visit.commit("   "); advanceUntilIdle()
        assertEquals("a blank field was sent to Brave", listOf("good"), sent)
    }

    @Test fun aCancelledCheckNeverCountsAsAPass() = runTest {
        val accepted = mutableListOf<String>()
        lateinit var job: kotlinx.coroutines.Job
        // leaving the page cancels the check while Brave's 200 is already on its way back (a fetch that does not stop)
        val check = SearchKeyCheck(verify = { job.cancel(); KeyCheckResult(KeyCheck.VALID) }, onValid = { accepted += it })
        job = launch { check.commit("good") }
        advanceUntilIdle()
        assertTrue("a cancelled check armed the re-ask", accepted.isEmpty())
        assertNull("a cancelled check shows a result", check.result)
        assertTrue("a cancelled check is still checking", !check.checking)
    }

    @Test fun aCancelledFetchIsNoAnswerAtAll() = runTest {
        val job = launch {
            ai.teemoon.inference.BraveWebSearchTool.checkKey("good", fetch = { _, _, _ -> kotlinx.coroutines.awaitCancellation() })
            error("a cancelled check answered")
        }
        testScheduler.runCurrent(); job.cancel(); advanceUntilIdle()
        assertTrue(job.isCancelled)
    }
}
