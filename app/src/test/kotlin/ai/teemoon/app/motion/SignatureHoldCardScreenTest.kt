// The held place's card on the chat screen: it comes with a tap on send, never by itself; its words and buttons change where it
// stands as the new check ends; and each button does what it says. The session, the holds and the view model are the app's own.
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TeemoonTheme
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
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.SignatureHold
import ai.teemoon.confidential.SignatureHoldCopy
import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.SignatureRelease
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Before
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
class SignatureHoldCardScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val record = AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now(), nvidiaPayload = "{}")
    private val model = record.model ?: Provider.nearAI.model
    private val place = Provider.nearAI.copy(id = record.providerID, model = model)
    private val holds = SignatureHolds()
    /** What each turn that reached the transport carried as its release. */
    private val sent = ArrayList<Int?>()
    private var changedModel = 0
    private var checks = 0
    private var sessionRunsItsOwnChecks = false

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
    }

    private fun idle() = repeat(4) { shadowOf(android.os.Looper.getMainLooper()).idle(); rule.waitForIdle() }

    /** The chat with a place held: [to] where its check stands. */
    private fun screen(to: SignatureHold.Phase) {
        lateinit var vm: ChatViewModel; lateinit var session: ConfidentialSession
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        rule.runOnUiThread {
            val launches = CoroutineScope(object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { if (sessionRunsItsOwnChecks) Dispatchers.Main.dispatch(context, block) }
            })
            session = ConfidentialSession(launches, { place }, services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds)
            session.attestation = record; session.lastRequestUsedE2EE = true
            val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
            session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
            session.gpuAttestation = NrasVerification.Verified; session.tlsAttestation = TlsAttestation.Verified
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, generatedTitlesEnabled = { false }, canSeeImages = { false }, session = session,
                makeTransport = { _, _, _, _ -> object : GenerationTransport {
                    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                        sent += coroutineContext[SignatureRelease]?.ticket; onPartial("an answer"); return TurnResult(content = "an answer")
                    }
                } }).apply { restore(emptyList()) }
        }
        holds.onChange { if (holds.hold(model)?.phase == SignatureHold.Phase.CHECKING) checks++ }
        holds.note(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content")), model, 0)
        move(to)
        rule.setContent { TeemoonTheme {
            val changes by session.changes.collectAsState()
            val moved by heldChanges.collectAsState()
            val trust = remember(changes, moved) { trustSnapshot(session, place) }
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", trust = trust, hasProvider = true, whereModel = model, wherePlace = "near.ai",
                whereLocality = WhereLocality.CLOUD, onOpenWhere = { changedModel++ })
        } }
        idle()
    }

    private val heldChanges = kotlinx.coroutines.flow.MutableStateFlow(0).also { flow -> holds.onChange { flow.value++ } }

    /** The check moved as the session's own would move it. */
    private fun move(to: SignatureHold.Phase) {
        if (to == SignatureHold.Phase.DUE) return
        holds.checkStarted(model)
        when (to) {
            SignatureHold.Phase.PASSED -> holds.checkEnded(model, SignatureHold.Check.PASSED)
            SignatureHold.Phase.FAILED -> holds.checkEnded(model, SignatureHold.Check.FAILED)
            SignatureHold.Phase.UNFINISHED -> holds.checkEnded(model, SignatureHold.Check.UNFINISHED)
            SignatureHold.Phase.BLOCKED -> holds.note(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureMismatch("a key", "0x11")), model, 0)
            else -> Unit
        }
    }

    private fun typeAndSend() {
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("a question"); idle()
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick(); idle()
    }

    private fun tap(label: String) { rule.onNodeWithText(label).assertIsDisplayed().performClick(); idle() }

    /** The card's title, its one message for [phase], and exactly [buttons]. */
    private fun card(phase: SignatureHold.Phase, vararg buttons: String) {
        rule.onNodeWithText(SignatureHoldCopy.TITLE).assertIsDisplayed()
        // where it stands first, then what differed, then why: the order they are drawn in, and the one TalkBack reads
        val hold = holds.hold(model)!!
        val parts = listOfNotNull(SignatureHoldCopy.TITLE, SignatureHoldCopy.state(phase), SignatureHoldCopy.cause(hold.cause), SignatureHoldCopy.WHY.takeIf { phase != SignatureHold.Phase.BLOCKED })
        val tops = parts.map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("$phase", tops.sorted(), tops)
        if (phase == SignatureHold.Phase.BLOCKED) rule.onAllNodesWithText(SignatureHoldCopy.WHY).assertCountEquals(0)
        for (b in listOf(SignatureHoldCopy.SEND, SignatureHoldCopy.DONT_SEND, SignatureHoldCopy.CHECK_AGAIN, SignatureHoldCopy.CHANGE_MODEL))
            if (b in buttons) rule.onNodeWithText(b).assertIsDisplayed() else rule.onAllNodesWithText(b).assertCountEquals(0)
    }

    private fun noCard() = rule.onAllNodesWithText(SignatureHoldCopy.TITLE).assertCountEquals(0)
    private fun draftKept() = rule.onNodeWithText("a question").assertExists()

    /** The chat with a send that waits on the "still checking near.ai's hardware" question: one check never answers. */
    private fun waitingScreen(): Pair<ChatViewModel, () -> Unit> {
        lateinit var vm: ChatViewModel; lateinit var session: ConfidentialSession
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val main = CoroutineScope(Dispatchers.Main)
        rule.runOnUiThread {
            session = ConfidentialSession(main, { place }, services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" },
                tierDeadlineMs = null, verifyTls = { kotlinx.coroutines.awaitCancellation() }), sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds)
            session.verifierSettleTimeoutMs = 200
            session.attestation = record; session.lastRequestUsedE2EE = true
            session.verifyTls(place)
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, generatedTitlesEnabled = { false }, canSeeImages = { false }, session = session,
                makeTransport = { _, _, _, _ -> object : GenerationTransport {
                    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                        sent += coroutineContext[SignatureRelease]?.ticket; return TurnResult(content = "an answer")
                    }
                } }).apply { restore(emptyList()) }
        }
        rule.setContent { TeemoonTheme {
            val changes by session.changes.collectAsState()
            val trust = remember(changes) { trustSnapshot(session, place) }
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", trust = trust, hasProvider = true, whereLocality = WhereLocality.CLOUD, onOpenWhere = { changedModel++ })
        } }
        idle()
        return vm to { rule.runOnUiThread { session.clearDerivedState(resetCounts = true) } }
    }

    private fun elapse(ms: Long = 1_000) { repeat(4) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms / 4)); rule.waitForIdle() } }

    /** A mismatch arrives while "send anyway" is on screen: the hold's card takes its place, and the waiting turn is not left behind. */
    @Test fun aHoldThatArrivesWhileAnotherQuestionIsUpTakesItsPlace() {
        val (vm, end) = waitingScreen()
        typeAndSend(); elapse()
        assertEquals("precondition: a turn waits on the question", true, vm.state.value.hardwareConfirmRequested)
        rule.onNodeWithText("send anyway").assertIsDisplayed()
        rule.runOnUiThread { holds.note(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content")), model, 0) }
        elapse()
        rule.onAllNodesWithText("send anyway").assertCountEquals(0)
        rule.onNodeWithText(SignatureHoldCopy.TITLE).assertIsDisplayed()
        assertEquals("the waiting turn is declined", false to false, vm.state.value.hardwareConfirmRequested to vm.state.value.isTurnUnderWay)
        draftKept(); assertEquals(emptyList<Int?>(), sent)
        tap(SignatureHoldCopy.CHANGE_MODEL)
        noCard(); draftKept(); assertEquals(emptyList<Int?>(), sent)
        end()
    }

    @Test fun whileCheckingThereIsOnlyDontSendAndTheCardChangesInPlace() {
        screen(SignatureHold.Phase.CHECKING)
        noCard()   // not by itself
        typeAndSend()
        card(SignatureHold.Phase.CHECKING, SignatureHoldCopy.DONT_SEND)
        rule.runOnIdle { holds.checkEnded(model, SignatureHold.Check.PASSED) }; idle()
        card(SignatureHold.Phase.PASSED, SignatureHoldCopy.SEND, SignatureHoldCopy.DONT_SEND)
        assertEquals("nothing goes by itself", emptyList<Int?>(), sent)
    }

    @Test fun dontSendWhileCheckingKeepsTheDraft() {
        screen(SignatureHold.Phase.CHECKING); typeAndSend()
        tap(SignatureHoldCopy.DONT_SEND)
        noCard(); draftKept(); assertEquals(emptyList<Int?>(), sent)
    }

    @Test fun passedSendLetsOneTurnThrough() {
        screen(SignatureHold.Phase.PASSED); noCard(); typeAndSend()
        card(SignatureHold.Phase.PASSED, SignatureHoldCopy.SEND, SignatureHoldCopy.DONT_SEND)
        tap(SignatureHoldCopy.SEND)
        noCard(); assertEquals("one turn, with the release", listOf<Int?>(1), sent)
        assertEquals("still held until a verified reply", SignatureHold.Phase.PASSED, holds.hold(model)?.phase)
        typeAndSend()
        card(SignatureHold.Phase.PASSED, SignatureHoldCopy.SEND, SignatureHoldCopy.DONT_SEND)
        assertEquals(1, sent.size)
    }

    @Test fun passedDontSendSendsNothing() {
        screen(SignatureHold.Phase.PASSED); typeAndSend()
        tap(SignatureHoldCopy.DONT_SEND)
        noCard(); draftKept(); assertEquals(emptyList<Int?>(), sent)
    }

    private fun checkAgainAndChangeModel(phase: SignatureHold.Phase) {
        screen(phase); noCard(); typeAndSend()
        card(phase, SignatureHoldCopy.CHECK_AGAIN, SignatureHoldCopy.CHANGE_MODEL)
        val before = checks
        sessionRunsItsOwnChecks = true
        tap(SignatureHoldCopy.CHECK_AGAIN)
        assertEquals("a new check is made", true, checks > before)
        // no network here, so it does not finish: the card is still up, saying so
        card(SignatureHold.Phase.UNFINISHED, SignatureHoldCopy.CHECK_AGAIN, SignatureHoldCopy.CHANGE_MODEL)
        tap(SignatureHoldCopy.CHANGE_MODEL)
        noCard(); draftKept(); assertEquals(1, changedModel); assertEquals(emptyList<Int?>(), sent)
    }

    @Test fun failedOffersCheckAgainAndChangeModel() = checkAgainAndChangeModel(SignatureHold.Phase.FAILED)
    @Test fun unfinishedOffersCheckAgainAndChangeModel() = checkAgainAndChangeModel(SignatureHold.Phase.UNFINISHED)

    @Test fun blockedOffersChangeModelAndDontSend() {
        screen(SignatureHold.Phase.BLOCKED); noCard(); typeAndSend()
        card(SignatureHold.Phase.BLOCKED, SignatureHoldCopy.CHANGE_MODEL, SignatureHoldCopy.DONT_SEND)
        tap(SignatureHoldCopy.DONT_SEND)
        noCard(); draftKept(); assertEquals(0, changedModel)
        typeAndSend()
        tap(SignatureHoldCopy.CHANGE_MODEL)
        noCard(); assertEquals(1, changedModel); assertEquals(emptyList<Int?>(), sent)
    }

    /** Back, or a tap outside, is the dialog's dismissal: the card closes, the text stays, nothing goes. */
    @Test fun backClosesTheCardAndKeepsTheText() {
        screen(SignatureHold.Phase.PASSED); typeAndSend()
        rule.runOnUiThread { val d = org.robolectric.shadows.ShadowDialog.getLatestDialog(); for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) d.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_BACK)) }; idle()
        noCard(); draftKept(); assertEquals(emptyList<Int?>(), sent)
    }
}
