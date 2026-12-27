// protects: "one failure block, never two" (the maintainer's call, 2026-12-23; docs/SDK_ADOPTION.md, section 14; iOS port pending (1.2.2)): a busy
// near.ai was said twice, by a "didn't finish. retry" line and by a card. One card, one retry, the technical part folded; and that retry sends.
//
// Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.app.answering
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.MessageStatus
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.RetryAfter
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class OneFailureBlockTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun idle() { repeat(3) { shadowOf(android.os.Looper.getMainLooper()).idle(); rule.waitForIdle() } }

    @Test fun aFailedTurnHasOneCardWithOneRetryAndItsDetailsFolded() {
        val said = "Overloaded, use exponential backoff."
        NearAIModelCatalog.recordTiers(mapOf(near.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        // a question that got no answer; then near.ai's "think harder" on an answer, which leaves a row that says "didn't finish" by itself
        for (harder in listOf(false, true)) {
            val place = if (harder) near else Provider.fireworks
            var requests = 0; val fails = if (harder) 2 else 1; var sealing: TeeContext? = null
            val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
            val wire = object : GenerationTransport {
                override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                    sealing?.noteRequestLeaves(); sealing?.noteSealedRequest()
                    if (++requests == fails) throw LlmError(LlmError.Source.Provider(place.name), LlmError.apiErrorMessage("""{"error":{"message":"$said"}}""", 503, place.name),
                        httpStatus = 503, responseBody = said, retryAfter = RetryAfter.TooLong)
                    onPartial("an answer"); return TurnResult(content = "an answer", report = ai.teemoon.inference.TurnReport(isE2eeActive = sealing != null))
                }
            }
            lateinit var vm: ChatViewModel
            rule.runOnUiThread {
                vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, session = if (harder) verified() else null, credential = { "k" }, generatedTitlesEnabled = { false },
                    makeTransport = { _, _, _, tee, _, _, _ -> sealing = tee; wire }).apply { restore(emptyList()) }
                shown.value = vm
            }
            if (!harder) rule.setContent { TeemoonTheme { shown.value?.let { chat -> androidx.compose.runtime.key(chat) {
                ChatScreen(focusOnEmpty = false, vm = chat, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = "a model", wherePlace = "a place", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            } } } }
            /** The turn's rows are written on another thread. */
            fun ended() { for (i in 0 until 400) { idle(); if (!vm.state.value.isStreaming) break; Thread.sleep(5) }; idle(); assertEquals(false, vm.state.value.isStreaming) }
            idle(); rule.runOnUiThread { vm.send("hello") }; ended()
            if (harder) { assertEquals("an answer", vm.state.value.messages.last().text); rule.runOnUiThread { vm.thinkHarder(vm.state.value.messages.last().id) }; ended() }
            assertEquals("precondition: the reply's row has a line of its own", harder, vm.state.value.messages.last().marker != null)
            fun tagged(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true)
            tagged("chat.error").assertCountEquals(1)
            tagged("chat.retry").assertCountEquals(1)
            rule.onAllNodesWithText("${place.name} is busy right now. try again in a few minutes.", useUnmergedTree = true).assertCountEquals(1)
            rule.onAllNodesWithText("didn't finish", substring = true, useUnmergedTree = true).assertCountEquals(0)
            rule.onAllNodesWithText("http 503", substring = true, useUnmergedTree = true).assertCountEquals(0)
            rule.onNodeWithTag("chat.error.details", useUnmergedTree = true).performClick(); idle()
            rule.onAllNodesWithText("http 503", substring = true, useUnmergedTree = true).assertCountEquals(1)
            rule.onNodeWithTag("chat.retry", useUnmergedTree = true).performClick(); ended()
            assertEquals("the card's retry sends", fails + 1, requests)
            assertEquals("an answer", vm.state.value.messages.last().text); tagged("chat.error").assertCountEquals(0)
        }
    }

    /** protects: a reply stopped before its first word can be asked for again with one tap; one stopped after some of it can't be lost to that. */
    @Test fun aReplyStoppedBeforeItsFirstWordOffersOneRetryThatSends() {
        for (partial in listOf("", "<think>hm", "half an")) {
            var requests = 0; val place = Provider.fireworks
            val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
            val wire = object : GenerationTransport {
                override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                    if (++requests == 1) { if (partial.isNotEmpty()) onPartial(partial); kotlinx.coroutines.awaitCancellation() }
                    onPartial("an answer"); return TurnResult(content = "an answer")
                }
            }
            lateinit var vm: ChatViewModel
            rule.runOnUiThread {
                vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, session = null, credential = { "k" }, generatedTitlesEnabled = { false },
                    makeTransport = { _, _, _, _, _, _, _ -> wire }).apply { restore(emptyList()) }
                shown.value = vm
            }
            if (partial.isEmpty()) rule.setContent { TeemoonTheme { shown.value?.let { chat -> androidx.compose.runtime.key(chat) {
                ChatScreen(focusOnEmpty = false, vm = chat, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = "a model", wherePlace = "a place", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            } } } }
            fun until(done: () -> Boolean) { for (i in 0 until 400) { idle(); if (done()) break; Thread.sleep(5) }; idle(); assertEquals(partial, true, done()) }
            idle(); rule.runOnUiThread { vm.send("hello") }; until { requests == 1 && vm.state.value.messages.last().text == partial }
            rule.runOnUiThread { vm.stop() }; until { !vm.state.value.isStreaming }
            rule.onAllNodesWithText("you stopped this reply.", useUnmergedTree = true).assertCountEquals(1)
            val retry = rule.onAllNodesWithTag("chat.markerRetry", useUnmergedTree = true)
            retry.assertCountEquals(if (partial == "half an") 0 else 1)
            rule.onAllNodesWithTag("chat.retry", useUnmergedTree = true).assertCountEquals(0)
            if (partial == "half an") continue
            retry[0].performClick(); until { !vm.state.value.isStreaming && requests == 2 }
            assertEquals(listOf("hello", "an answer"), vm.state.value.messages.map { it.text })
        }
    }

    /** protects: a chat opened again on a reply that couldn't be decrypted can ask its question again, from the line that says so. */
    @Test fun aReopenedChatWhoseLastReplyCouldntBeDecryptedOffersOneRetryThatSends() {
        var requests = 0; val place = Provider.fireworks
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val rows = listOf(MessageEntity("q", "t", "user", "hello", 1), MessageEntity("a", "t", "assistant", "", 2, status = MessageStatus.DECRYPT_FAILED)).onEach { dao.messages += it }
        val wire = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult { requests++; onPartial("an answer"); return TurnResult(content = "an answer") }
        }
        lateinit var vm: ChatViewModel
        rule.runOnUiThread { vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, session = null, credential = { "k" }, generatedTitlesEnabled = { false },
            makeTransport = { _, _, _, _, _, _, _ -> wire }).apply { restore(rows) } }
        rule.setContent { TeemoonTheme { ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
            whereModel = "a model", wherePlace = "a place", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() }) } }
        idle()
        rule.onAllNodesWithText("this reply couldn't be decrypted, so it isn't shown.", useUnmergedTree = true).assertCountEquals(1)
        rule.onAllNodesWithTag("chat.markerRetry", useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithTag("chat.markerRetry", useUnmergedTree = true).performClick()
        for (i in 0 until 400) { idle(); if (!vm.state.value.isStreaming && requests == 1) break; Thread.sleep(5) }
        assertEquals(listOf("hello", "an answer"), vm.state.value.messages.map { it.text }); assertEquals(1, requests)
    }

    /**
     * protects: the retry a refused turn keeps (2026-12-25). A 400 with web search on: the plain one, and "turn off & retry" only while the place that
     * answered it is still the chosen one. A 403: the plain one beside the key card. A 401: the key card alone, until it is closed; and no card
     * with another server chosen by the time it is said, whose key nobody rejected (2026-12-27). Another of its models is the same key.
     */
    @Test fun whatARefusedTurnOffersToAskAgain() {
        val there = Provider.fireworks; val elsewhere = Provider.fireworks.copy(id = "elsewhere", name = "elsewhere", endpoint = "https://api.example.com/v1")
        val chosen = mutableStateOf(there); val status = intArrayOf(0); val since = mutableStateOf<Provider?>(null)
        val wire = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult =
                throw LlmError(LlmError.Source.Provider(there.name), "refused", httpStatus = status[0], responseBody = "no")
        }
        val vms = mutableStateOf<ChatViewModel?>(null)
        rule.setContent { TeemoonTheme { vms.value?.let { chat -> androidx.compose.runtime.key(chat) {
            ChatScreen(focusOnEmpty = false, vm = chat, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.ON, groundingAttached = true, chosenPlace = (since.value ?: chosen.value).answering,
                onDisableWebSearchAndRetry = {}, keyFixFor = { kind -> ai.teemoon.providers.KeyFixModel(kind, there) }, keyFixStore = keys,
                whereModel = "a model", wherePlace = "a place", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } } } }
        fun offered(): List<String> { idle(); return listOf("chat.retry", "chat.disableSearch", "chat.keyFix").filter { rule.onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
        fun refusedWith(code: Int): List<String> {
            status[0] = code; lateinit var vm: ChatViewModel
            rule.runOnUiThread { chosen.value = there
                vm = ChatViewModel(repo = ChatRepository(FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }), threadId = "t", provider = { chosen.value }, session = null,
                    credential = { "k" }, generatedTitlesEnabled = { false }, makeTransport = { _, _, _, _, _, _, _ -> wire }).apply { restore(emptyList()) }
                vms.value = vm }
            idle(); rule.runOnUiThread { vm.send("hello") }
            for (i in 0 until 400) { idle(); if (vm.state.value.lastError != null && !vm.state.value.isStreaming) break; Thread.sleep(5) }
            return offered()
        }
        val said = ArrayList<String>()
        said += "400: ${refusedWith(400)}"
        rule.runOnUiThread { chosen.value = elsewhere }; said += "400, another place chosen: ${offered()}"
        rule.runOnUiThread { chosen.value = there }; said += "400, back: ${offered()}"
        said += "403: ${refusedWith(403)}"
        said += "401: ${refusedWith(401)}"
        rule.runOnUiThread { since.value = elsewhere }; said += "401, another place chosen by then: ${refusedWith(401)}"
        rule.runOnUiThread { since.value = there.copy(model = "another") }; said += "401, another model: ${refusedWith(401)}"
        assertEquals(listOf("400: [chat.retry, chat.disableSearch]", "400, another place chosen: [chat.retry]", "400, back: [chat.retry, chat.disableSearch]",
            "403: [chat.retry, chat.keyFix]", "401: [chat.keyFix]",
            "401, another place chosen by then: [chat.retry]", "401, another model: [chat.keyFix]").joinToString("\n"), said.joinToString("\n"))
    }

    /** protects: the key card blames the key only for the send it failed: the next message takes it down, and it is back only if that one is refused too (2026-12-27). */
    @Test fun theKeyCardGoesWithTheNextMessage() {
        val there = Provider.fireworks; val status = intArrayOf(401)
        val wire = object : GenerationTransport { override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            kotlinx.coroutines.delay(30); if (status[0] == 200) { onPartial("an answer"); return TurnResult(content = "an answer") }
            throw LlmError(LlmError.Source.Provider(there.name), "refused", httpStatus = status[0].takeIf { it > 0 }, responseBody = "no") } }
        lateinit var vm: ChatViewModel
        rule.runOnUiThread { vm = ChatViewModel(repo = ChatRepository(FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }), threadId = "t", provider = { there }, session = null,
            credential = { "k" }, generatedTitlesEnabled = { false }, makeTransport = { _, _, _, _, _, _, _ -> wire }).apply { restore(emptyList()) } }
        rule.setContent { TeemoonTheme { ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF, keyFixFor = { kind -> ai.teemoon.providers.KeyFixModel(kind, there) }, keyFixStore = keys,
            whereModel = "a model", wherePlace = "a place", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() }) } }
        fun cardAfter(code: Int): Boolean { status[0] = code; idle(); rule.runOnUiThread { vm.send("hello") }
            for (i in 0 until 400) { idle(); if (!vm.state.value.isTurnUnderWay && vm.state.value.messages.isNotEmpty()) break; Thread.sleep(5) }; idle()
            return rule.onAllNodesWithTag("chat.keyFix", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val said = listOf(401, 404, 403, 0, 401, 200, 401, 401).map { it to cardAfter(it) }
        assertEquals(listOf(401 to true, 404 to false, 403 to true, 0 to false, 401 to true, 200 to false, 401 to true, 401 to true), said)
    }

    private val keys = object : ai.teemoon.providers.KeyFixModel.Store {
        override fun setCredential(apiKey: String, providerID: String) {}
        override val currentProviderID: String? = null
        override fun stands(provider: Provider) = true
        override fun activeKeyChanged() {}
    }

    private val record = AttestationRecord.preview
    private val near = Provider.nearAI.copy(id = record.providerID, model = record.model!!)
    private val scope = CoroutineScope(Dispatchers.Main)
    @After fun down() { scope.cancel(); NearAIModelCatalog.resetTierCache() }
    private fun verified() = ConfidentialSession(scope, { near }, credentialFor = { "" }, sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt })).also {
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        it.attestation = record; it.lastRequestUsedE2EE = true; it.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        it.dcapVerification = RecordDcapVerification(ok, ok); it.gpuAttestation = NrasVerification.Verified; it.tlsAttestation = TlsAttestation.Verified
        assertEquals(TrustSendPolicy.ALLOW, it.sendPolicy)
    }
    private val shown = androidx.compose.runtime.mutableStateOf<ChatViewModel?>(null)
}
