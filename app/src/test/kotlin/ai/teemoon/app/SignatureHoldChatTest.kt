package ai.teemoon.app

import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.SignatureHold
import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignatureHoldChatTest {
    private val dispatcher = StandardTestDispatcher()
    private val place = Provider(id = "p-near", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1", model = "held-model")
    private val wrong = ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content"))
    private val holds = SignatureHolds()
    private var answer = CompletableDeferred(Unit)

    @Before fun up() {
        Dispatchers.setMain(dispatcher)
        NearAIModelCatalog.recordTiers(mapOf(place.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
    }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache() }

    private fun TestScope.settle() { advanceTimeBy(60_000); runCurrent() }

    private fun TestScope.heldChat(): Pair<ConfidentialSession, ChatViewModel> {
        val session = ConfidentialSession(backgroundScope, { place }, sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds,
            services = ConfidentialSession.Services(fetchRecord = { _, _, _, _, _ -> answer.await(); throw IOException("offline") },
                directBase = { "https://node.completions.near.ai/v1" }, tierDeadlineMs = null))
        val chat = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(FakeChatDao()), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session)
        settle()
        holds.note(wrong, place.model, 0); settle()
        assertEquals("precondition: the first check gave no answer", SignatureHold.Phase.UNFINISHED, session.signatureHold?.phase)
        return session to chat
    }

    // protects: "check again" ended with the chat it was tapped in, and the model stayed on "checking", every send blocked, until the app's next start.
    @Test fun aCheckAskedForAgainEndsThoughItsChatIsGone() = runTest(dispatcher) {
        val (session, chat) = heldChat()
        answer = CompletableDeferred()
        chat.checkSignatureHoldAgain(); runCurrent()
        assertEquals("precondition: it runs", SignatureHold.Phase.CHECKING, session.signatureHold?.phase)
        chat.viewModelScope.cancel()
        answer.complete(Unit); settle()
        assertEquals(SignatureHold.Phase.UNFINISHED, session.signatureHold?.phase)
    }

    // protects: the card's "send" let a later message through when the one it was tapped for didn't go.
    @Test fun aSendThatStartedNoTurnIsNotKeptForTheNextMessage() = runTest(dispatcher) {
        val (session, chat) = heldChat()
        holds.checkStarted(place.model); holds.checkEnded(place.model, SignatureHold.Check.PASSED)
        chat.sendAfterSignatureCheck(asks = { false }) { chat.send("") }
        assertNotNull("the next message is asked about", session.signatureCard)
        chat.sendAfterSignatureCheck(asks = { true }) {}
        assertNull("the question that is up is about this message", session.signatureCard)
        chat.sendAfterSignatureCheck(asks = { true }) { chat.send("hello") }
        assertNotNull("a turn took it", session.signatureCard)
    }
}
