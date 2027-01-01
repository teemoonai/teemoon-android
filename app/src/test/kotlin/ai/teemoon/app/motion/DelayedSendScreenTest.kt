// protects: on the chat screen, a tap whose send starts later sends what was tapped, to the place it was tapped for, or nothing;
// and a question the turn waits on is on screen (send-path hunt, 2026-12-22). The decisions have their own JVM tests
// (SendAfterWaitTest, ReverifyGateTest, SendRefetchGateTest); this drives the screen's wiring of them, on the real main looper:
// Dispatchers.Main.immediate resumes a waiting turn inside the call that answers it, as on a phone.
// Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.DuoChatFrame
import ai.teemoon.app.DuoLayout
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.SidebarFold
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.app.trustSnapshot
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KeyAddCopy
import ai.teemoon.providers.KeyFixModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class DelayedSendScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @After fun down() { scope.cancel(); NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val model = "zai-org/DELAYED-SEND-SCREEN"
    private val record = AttestationRecord.preview.copy(model = model)
    private val near = Provider.nearAI.copy(id = record.providerID, model = model)
    private val plain = Provider.fireworks.copy(id = "plain-place")
    private val home = Provider(id = "home", name = "ollama", endpoint = "http://192.168.1.2:11434/v1", model = "llava")
    private val passed = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "").let { RecordDcapVerification(gateway = it, model = it) }

    private var selected by mutableStateOf(near)
    /** Every request: its place, and its question. */
    private val sent = mutableListOf<Pair<String, String>>()
    /** The address each key was stored under: the setup's, as it is then. */
    private val stored = mutableListOf<String>()
    private var refuse401 = false
    private lateinit var vm: ChatViewModel

    /** Three rounds of [ms] on both clocks: the looper's (the session, the view model) and the composition's (the screen's own waits). */
    private fun idle(ms: Long = 0) = repeat(3) { shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); if (ms > 0) rule.mainClock.advanceTimeBy(ms); rule.waitForIdle() }
    private fun type(text: String) { rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput(text); idle() }
    private fun tapSend() { rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick(); idle() }

    private fun screen(session: ConfidentialSession? = null, sees: () -> Boolean = { true }, recheck: suspend () -> Boolean = { false },
                       hasKey: Boolean = true, keyFix: ((KeyFixModel.Kind) -> KeyFixModel?)? = null) {
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        rule.runOnUiThread {
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { selected }, credential = { "sk-test" }, session = session, generatedTitlesEnabled = { false },
                canSeeImages = { sees() }, recheckHomeImages = { recheck() },
                makeTransport = { permit, _, _, _ -> val place = permit.place; object : GenerationTransport {
                    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                        val question = messages.last()["content"].let { c -> (c as? List<*>)?.firstNotNullOfOrNull { (it as? Map<*, *>)?.get("text") } ?: c }.toString()
                        sent += place.id to question
                        if (refuse401) throw LlmError(LlmError.Source.Provider(place.name), "unauthorized", httpStatus = 401)
                        onPartial("an answer"); return TurnResult(content = "an answer")
                    }
                } }).apply { restore(emptyList()) }
        }
        val store = object : KeyFixModel.Store {
            override fun setCredential(apiKey: String, providerID: String) { stored += selected.endpoint }
            override val currentProviderID get() = selected.id
            override fun activeKeyChanged() {}
            override fun stands(provider: Provider) = selected.let { it.id != provider.id || it.endpoint == provider.endpoint }
        }
        rule.setContent { TeemoonTheme { framed {
            val changes = session?.changes?.collectAsState()?.value
            val trust = session?.let { s -> androidx.compose.runtime.key(changes) { trustSnapshot(s, selected) } }
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", trust = trust, hasProvider = true, hasKey = hasKey, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = selected.model, wherePlace = selected.name, whereLocality = WhereLocality.of(selected), onOpenWhere = {}, pickImages = { _, _ -> emptyList() },
                onRetryVerification = { session?.retryVerification() }, keyFixFor = remember(selected) { keyFix?.let { make -> { kind -> make(kind) } } }, keyFixStore = store)
        } } }
        idle()
    }

    /** An unfolded phone on its side: wide and tall enough for the two panes. */
    private var landscape by mutableStateOf(false)
    /** The chat where MainActivity hosts it, in a window of the phone's size (as TurnKeepsTheComposerTest: the JVM has no rotation). */
    @Composable private fun framed(chat: @Composable () -> Unit) {
        val wide = if (landscape) 951 else 669
        Box(Modifier.requiredSize(wide.dp, if (landscape) 669.dp else 951.dp)) {
            DuoChatFrame(DuoLayout.expanded(wide.toFloat(), if (landscape) 669f else 951f), remember { SidebarFold() }, DuoLayout.split(wide.toFloat(), null), forceFold = false, inspector = null, list = { Box(Modifier.fillMaxSize()) }, chat = chat)
        }
    }
    private fun turn(to: Boolean) {
        rule.runOnUiThread { landscape = to }; idle(100)
        assertEquals("precondition: the two panes in landscape only", if (to) 1 else 0, rule.onAllNodesWithTag("duo.list", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    private fun session(fetch: suspend () -> AttestationRecord, dcap: suspend () -> RecordDcapVerification = { passed }, ageSeconds: Long = 0): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return ConfidentialSession(scope, { selected }, credentialFor = { "" }, services = ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> fetch() }, verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = { dcap() }, verifyNras = null, verifyTls = { TlsAttestation.Verified },
            now = { record.fetchedAt.plusSeconds(ageSeconds) }), sealedModels = SealedModels(InMemorySealedModelStore()))
    }

    /** "send anyway" while the record that arrived meanwhile is still being checked: the question about that record is drawn. The alert closed and nothing was. */
    @Test fun theQuestionAskedAgainIsDrawn() {
        val gate = CompletableDeferred<Unit>(); var fetches = 0; var dcaps = 0
        val fresh = record.copy(gpuNonce = "fresh", fetchedAt = record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 100))
        val s = session({ if (++fetches == 1) record else { gate.await(); fresh } }, { if (++dcaps == 1) passed else awaitCancellation() }, ageSeconds = ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1)
        s.verifierSettleTimeoutMs = 300
        s.refreshAttestation(); idle(50)
        screen(s); type("hello"); tapSend(); idle(500)
        rule.onNodeWithTag("iosAlert").assertExists()
        gate.complete(Unit); idle(500)
        assertEquals("precondition: the new record is in", fresh.fetchedAt, s.attestation?.fetchedAt)
        rule.onNodeWithText("send anyway").performClick(); idle(500)
        assertTrue("the turn waits", vm.state.value.isStreaming && sent.isEmpty())
        rule.onNodeWithTag("iosAlert").assertExists()
        rule.onNodeWithText("send anyway").performClick(); idle(500)
        assertEquals(listOf(near.id to "hello"), sent.map { it.first to it.second.lineSequence().first() })
    }

    /** near.ai is asked again before the send's question; what is typed meanwhile is the draft's, not the tap's. */
    @Test fun aDraftEditedWhileNearAiIsAskedAgainStays() {
        var offline = true; val answer = CompletableDeferred<Unit>()
        val s = session({ if (offline) throw IOException("offline") else { answer.await(); record } })
        s.refreshAttestation(); idle(50)
        assertEquals("precondition: the send would ask", TrustSendPolicy.CONFIRM, s.sendPolicy)
        screen(s); offline = false
        type("hello"); tapSend(); type(", and by the w")
        answer.complete(Unit); idle(500)
        assertEquals(emptyList<Any>(), sent)
        assertEquals("precondition: the gate opened", TrustSendPolicy.ALLOW, s.sendPolicy)
        rule.onNodeWithText("hello, and by the w").assertExists()
        tapSend(); idle(500)
        assertEquals(listOf("hello, and by the w"), sent.map { it.second.lineSequence().first() })
    }

    private fun reverified(switched: Boolean) {
        var offline = true; val answer = CompletableDeferred<Unit>()
        val s = session({ if (offline) throw IOException("offline") else { answer.await(); record } })
        s.refreshAttestation(); idle(50)
        screen(s); type("hello"); tapSend(); idle(500)   // asked again once, still offline: the alert
        rule.onNodeWithTag("iosAlert").assertExists()
        offline = false
        rule.onNodeWithText("retry check").performClick(); idle(300)
        assertEquals("near.ai has not answered", emptyList<Any>(), sent)
        if (switched) { rule.runOnUiThread { selected = plain; s.refreshAttestation() }; idle(500) }
        answer.complete(Unit); idle(500)
    }

    /** "retry check" on near.ai's alert, and another place picked while near.ai is slow: that place was sent the draft, with no tap on it. */
    @Test fun aPlacePickedDuringAReverifyGetsNothing() {
        reverified(switched = true)
        assertEquals(emptyList<Any>(), sent)
        rule.onNodeWithTag("iosAlert").assertDoesNotExist()
        rule.onNodeWithText("hello").assertExists()
    }

    /** ...and near.ai answering, with nothing changed, sends it, once. */
    @Test fun aReverifyThatClearsSendsTheDraftOnce() {
        reverified(switched = false)
        assertEquals(listOf(near.id to "hello"), sent.map { it.first to it.second.lineSequence().first() })
    }

    /** The home model's machine is asked whether it reads images; another place picked meanwhile was sent the photo. */
    @Test fun aPlacePickedWhileTheHomeModelIsAskedGetsNothing() {
        selected = home; var sees = false; val answer = CompletableDeferred<Boolean>()
        screen(sees = { sees }, recheck = { answer.await() })
        rule.runOnUiThread { vm.draftImages = listOf(ImageDecodeFrame.Decoded("image/jpeg", 64, 48, byteArrayOf(1), byteArrayOf(1))) }
        type("what is this"); tapSend()
        rule.runOnUiThread { selected = plain; sees = true }; idle()
        answer.complete(true); idle(100)
        assertEquals(emptyList<Any>(), sent)
        assertEquals("the photo stays attached", 1, vm.draftImages.size)
        rule.onNodeWithText("what is this").assertExists()
    }

    private fun card(kind: KeyFixModel.Kind, checked: CompletableDeferred<Unit>) = KeyFixModel(kind, plain, EndpointProbe.Catalog(
        checkWireKey = { _, _ -> 400 to ByteArray(0) },
        detectKind = { LocalServerKind.UNKNOWN }, listOllama = { offline }, listLMStudio = { offline }, liveCatalog = { _, _, _, _ -> checked.await(); offline },
        loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> checked.await(); ProviderKeyValidator.ValidationResult.OTHER_FAILURE },
        checkModels = { _, _, _ -> checked.await(); offline }))   // its default asks the provider over the network
    private val offline = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE)
    private fun saveKey() {
        rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("chat.keyFix"))).performTextInput("fw_key_0123456789"); idle()
        rule.onNodeWithText(KeyAddCopy.SAVE_AND_SEND_AGAIN).performClick(); idle()
    }

    /** The key card's "save and send" checks the key first: the retry goes to the place whose key it was, never one picked during the check. */
    @Test fun aPlacePickedWhileTheCardsKeyIsCheckedGetsNothing() {
        selected = plain; refuse401 = true; val checked = CompletableDeferred<Unit>()
        screen(keyFix = { kind -> if (selected.id == plain.id) card(kind, checked) else null })
        type("hello"); tapSend(); idle(500)
        assertEquals(1, sent.size)
        rule.onNodeWithTag("chat.keyFix").assertExists()
        saveKey()
        rule.runOnUiThread { refuse401 = false; selected = home }; idle()
        checked.complete(Unit); idle(500)
        assertEquals("nothing more was sent", listOf(plain.id), sent.map { it.first })
        assertTrue(vm.state.value.messages.any { it.text == "hello" })
    }

    /** ...and with nothing changed it sends, once. The missing-key card drew itself again: the screen still read "no key". */
    @Test fun saveAndSendAgainSends() {
        selected = plain; val checked = CompletableDeferred<Unit>()
        screen(hasKey = false, keyFix = { card(it, checked) })
        type("hello"); tapSend()
        assertEquals(emptyList<Any>(), sent)
        saveKey(); checked.complete(Unit); idle(500)
        assertEquals(listOf(plain.id to "hello"), sent.map { it.first to it.second.lineSequence().first() })
        rule.onNodeWithTag("chat.keyFix").assertDoesNotExist()
    }

    /** A turn of the phone is no answer and no edit: the tap that waits still sends, once, whether the wait ends sideways or upright again. */
    private fun turned(wait: () -> Unit, end: () -> Unit, place: Provider) {
        wait(); val before = sent.size
        turn(true); turn(false); turn(true)
        assertEquals("nothing goes while it waits", before, sent.size)
        end(); idle(500); turn(false); idle(500)
        assertEquals(listOf(place.id to "hello"), sent.drop(before).map { it.first to it.second.lineSequence().first() })
        rule.onNodeWithTag("iosAlert").assertDoesNotExist()
    }

    @Test fun aTurnDuringTheWaitForNearAiSendsOnce() {
        var offline = true; val answer = CompletableDeferred<Unit>()
        val s = session({ if (offline) throw IOException("offline") else { answer.await(); record } })
        s.refreshAttestation(); idle(50); screen(s); offline = false
        turned({ type("hello"); tapSend() }, { answer.complete(Unit) }, near)
    }

    @Test fun aTurnWhileTheCardsKeyIsCheckedSendsOnce() {
        selected = plain; val checked = CompletableDeferred<Unit>()
        screen(hasKey = false, keyFix = { card(it, checked) })
        turned({ type("hello"); tapSend(); saveKey() }, { checked.complete(Unit) }, plain)
        rule.onNodeWithTag("chat.keyFix").assertDoesNotExist()
    }

    /** The card asks for the key of one address: with the setup moved to another in its form, the key typed is kept for neither, and the card goes. */
    @Test fun aSetupMovedWhileTheCardsKeyIsCheckedIsNotGivenIt() {
        selected = plain; val checked = CompletableDeferred<Unit>()
        screen(hasKey = false, keyFix = { if (selected.endpoint == plain.endpoint) card(it, checked) else null })
        type("hello"); tapSend(); saveKey()
        rule.runOnUiThread { selected = plain.copy(endpoint = "https://elsewhere.example/v1/chat/completions") }; idle()
        checked.complete(Unit); idle(500)
        assertEquals(emptyList<Any>(), sent); assertEquals(emptyList<String>(), stored)
        rule.onNodeWithTag("chat.keyFix").assertDoesNotExist()
        rule.onNodeWithText("hello").assertExists()
    }

    // ---- a question on screen when the check ends under it (2026-12-24) --------------------------------------------------------

    private val silent = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
    private val clock = NrasVerification.Failed(NrasVerification.CLOCK, couldntCheck = true)
    private val stillChecking = "still checking near.ai's hardware"; private val notConfirmed = "couldn't check near.ai's hardware"; private val cantFinish = "couldn't finish the check"
    private val sealedStill = "if you send now, your message is locked to the model's key, but the hardware behind that key isn't confirmed."

    private fun shows(vararg texts: String) { rule.onNodeWithTag("iosAlert").assertExists()
        for (t in texts) assertEquals(t, 1, rule.onAllNodes(hasText(t) and hasAnyAncestor(hasTestTag("iosAlert"))).fetchSemanticsNodes().size) }
    private fun hides(vararg texts: String) { for (t in texts) assertEquals(t, 0, rule.onAllNodes(hasText(t) and hasAnyAncestor(hasTestTag("iosAlert"))).fetchSemanticsNodes().size) }
    /** What a finger already on [button] does as [change] lands: both in one step of the main thread, before anything is drawn again. */
    private fun tapAs(button: String, change: () -> Unit) {
        val tap = rule.onNodeWithText(button).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnUiThread { change(); tap() }; idle(500)
    }

    /** "still checking" over a waiting message: the certificate check is out, and [ends] ends it with NVIDIA's answer. */
    private class Checking(val s: ConfidentialSession, val tls: CompletableDeferred<TlsAttestation>)
    private fun asked(): Checking {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val tls = CompletableDeferred<TlsAttestation>()
        val s = ConfidentialSession(scope, { selected }, credentialFor = { "" }, services = ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> record }, verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = { passed }, verifyNras = null, verifyTls = { tls.await() },
            now = { record.fetchedAt }), sealedModels = SealedModels(InMemorySealedModelStore()))
        s.verifierSettleTimeoutMs = 300
        s.refreshAttestation(); idle(50)
        screen(s); type("hello"); tapSend(); idle(500)
        shows(stillChecking, "send anyway", "wait")
        return Checking(s, tls)
    }
    private fun Checking.ends(gpu: NrasVerification) { s.gpuAttestation = gpu; s.tlsAttestation = TlsAttestation.Verified; tls.complete(TlsAttestation.Verified) }
    private fun questions() = sent.map { it.second.lineSequence().first() }

    /** protects: NVIDIA silent: the question on screen says so and offers what the gate offers there; its "send anyway" sends the waiting message, once. */
    @Test fun aQuestionOnScreenSaysHowItsCheckEnded() {
        val c = asked()
        rule.runOnUiThread { c.ends(silent) }; idle(500)
        shows(notConfirmed, "teemoon couldn't finish NVIDIA's GPU check. $sealedStill", "send anyway", "don't send"); hides(stillChecking, "wait")
        assertEquals(emptyList<String>(), questions())
        rule.onNodeWithText("send anyway").performClick(); idle(500)
        assertEquals(listOf("hello"), questions()); rule.onNodeWithTag("iosAlert").assertDoesNotExist()
    }

    /** protects: the phone's clock blocks the send: the question on screen has no button that sends any more. */
    @Test fun aQuestionOnScreenBecomesTheBlock() {
        val c = asked()
        rule.runOnUiThread { c.ends(clock) }; idle(500)
        shows(cantFinish, "${NrasVerification.CLOCK} nothing is sent until the check finishes. retry to check again.", "retry check", "don't send")
        hides(stillChecking, "send anyway", "wait")
        rule.onNodeWithText("don't send").performClick(); idle(500)
        assertEquals(emptyList<String>(), questions()); rule.onNodeWithText("hello").assertExists()
    }

    /** protects: a green end takes the question down, the message is in the composer, and one tap sends it. */
    @Test fun aQuestionOnScreenGoesWithAGreenEnd() {
        val c = asked()
        rule.runOnUiThread { c.tls.complete(TlsAttestation.Verified) }; idle(500)
        assertEquals(TrustSendPolicy.ALLOW, c.s.sendPolicy); rule.onNodeWithTag("iosAlert").assertDoesNotExist()
        assertEquals(emptyList<String>(), questions())
        tapSend(); idle(500); assertEquals(listOf("hello"), questions())
    }

    /** protects: "send anyway" tapped as its check ends is an answer to the old words: nothing goes on a block, and nothing past a reason that wasn't on screen. */
    @Test fun aTapOnTheOldWordsIsNoConsentToTheNew() = tapsOnTheOldWords(clock)
    @Test fun aTapOnTheOldWordsIsNoConsentToASoftEndEither() = tapsOnTheOldWords(silent)
    private fun tapsOnTheOldWords(end: NrasVerification) {
        val c = asked()
        tapAs("send anyway") { c.ends(end) }
        assertEquals(emptyList<String>(), questions()); assertTrue("it ended unsent", !vm.state.value.isStreaming)
        assertEquals(0, c.s.confirmedDegradeCount)
    }

    /** The same for the question a fresh tap on send raises, whose message never left the composer. */
    private fun askedAfresh(): Checking {
        val c = asked()
        rule.onNodeWithText("wait").performClick(); idle(500)
        rule.runOnUiThread { c.ends(silent) }; idle(500)
        tapSend(); idle(500)
        shows(notConfirmed, "send anyway", "don't send")
        return c
    }
    @Test fun aFreshQuestionOnScreenBecomesTheBlock() {
        val c = askedAfresh()
        rule.runOnUiThread { c.s.gpuAttestation = clock }; idle(500)
        shows(cantFinish, "retry check", "don't send"); hides(notConfirmed, "send anyway")
        assertEquals(emptyList<String>(), questions())
    }
    @Test fun aTapOnAFreshQuestionsOldWordsIsNoConsentToTheBlock() = tapsOnAFreshQuestion(clock)
    @Test fun aTapOnAFreshQuestionsOldWordsIsNoConsentToAnotherReason() = tapsOnAFreshQuestion(NrasVerification.Inconclusive(NrasVerification.TEEMOON_FAULT))
    private fun tapsOnAFreshQuestion(end: NrasVerification) {
        val c = askedAfresh()
        tapAs("send anyway") { c.s.gpuAttestation = end }
        assertEquals(emptyList<String>(), questions()); assertEquals(0, c.s.confirmedDegradeCount)
    }
    /** protects: ...and once the new words are drawn, their "send anyway" is the answer to them. */
    @Test fun aTapOnAFreshQuestionsNewWordsSends() {
        val c = askedAfresh()
        rule.runOnUiThread { c.s.gpuAttestation = NrasVerification.Inconclusive(NrasVerification.TEEMOON_FAULT) }; idle(500)
        shows(notConfirmed, "${NrasVerification.TEEMOON_FAULT} $sealedStill")
        rule.onNodeWithText("send anyway").performClick(); idle(500)
        assertEquals(listOf("hello"), questions())
    }
}
