package ai.teemoon.app

import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.confidential.StandInNearAI
import ai.teemoon.confidential.StandInNearAI.Fault
import ai.teemoon.confidential.StepState
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.TeemoonHttp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// allow(test-pile): the first flows over the whole encrypted path; the other 76 only moved here
class SealedChatJourneysTest : Journey() {
    @get:Rule(order = 4) val folder = TemporaryFolder()
    private lateinit var near: StandInNearAI

    @Before fun nearAIAnswersHere() {
        near = StandInNearAI(folder.root)
        val guard = TeemoonHttp.hostGuard!!
        TeemoonHttp.hostGuard = { host -> if (host == StandInNearAI.HOST) null else guard(host) }
        TrustReplaySeeding.standIn = near.services
        NearAIModelCatalog.recordTiers(mapOf(Provider.nearAI.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
    }

    @After fun nearAILeaves() {
        near.close(); TrustReplaySeeding.standIn = null
        NearAIModelCatalog.resetTierCache(); SignatureHolds.shared.forgetAll()
    }

    private fun openNearAI() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_TRUST_REPLAY to "stand-in")
    }

    private fun repliesSigned() = appState.session.replySignatures(threadOf(FIRST).first)

    private fun chatWithOneReply() {
        openNearAI()
        send(FIRST)
        waitUntil(15_000) { exists("sealed answer 1") && near.titles.size == 1 && repliesSigned() == StepState.DONE }
        assertTrue("the title doesn't say the chat is encrypted", exists("end-to-end encrypted"))
    }

    private fun nothingReadableWasOnTheWire() {
        val sent = near.requests.joinToString("\n") { "${it.path} ${it.headers} ${it.body}" }
        for (words in listOf(FIRST, SECOND, "louvre", "messages", ANSWER)) assertFalse("\"$words\" was on the wire", words in sent)
        assertTrue("a chat request wasn't sealed", near.chats.all { "encrypted_request" in it.body && it.headers["x-encryption-version"] == "4" })
    }

    private fun theReplyIsNotShownAndRetryBringsOne(fault: Fault) {
        chatWithOneReply()
        near.fault = fault
        send(SECOND)
        waitUntil(15_000) { exists("couldn't be decrypted, so it isn't shown") }
        assertFalse("$fault: the reply's words are on the screen", exists("$ANSWER 2"))
        nothingReadableWasOnTheWire()
        near.fault = null
        tapTag("chat.retry")
        waitUntil(15_000) { exists("$ANSWER 3") }
        assertTrue("the retry lost the question", SECOND in near.question(3))
        nothingReadableWasOnTheWire()
    }

    private fun theNextSendIsHeld(fault: Fault) {
        chatWithOneReply()
        near.fault = fault
        send(SECOND)
        waitUntil(15_000) { exists("$ANSWER 2") && exists("sending blocked") }
        send("should not leave")
        waitUntil(10_000) { exists("a reply failed its signature check") }
        never("a message left while the place was held", 3_000) { near.turns.size > 2 }
        tapLast("don't send")
        assertTrue("don't send lost the draft", exists("should not leave"))
    }

    // protects: "end-to-end encrypted" on the screen means the question, the reply and the chat's title were sealed on the wire, and each reply signed.
    @Test fun aChatIsSealedBothWaysAndItsRepliesAreSigned() {
        chatWithOneReply()
        assertTrue("the enclave didn't get the question", FIRST in near.question(1))
        waitUntil(10_000) { exists("sealed title") }
        send(SECOND)
        waitUntil(15_000) { exists("$ANSWER 2") && near.signaturesAsked.get() >= 2 && repliesSigned() == StepState.DONE }
        assertTrue("the enclave didn't get the second question", SECOND in near.question(2))
        assertTrue("the first reply didn't go back with the second question", "$ANSWER 1" in near.turns[1].toString())
        assertEquals("two questions and one title", 3, near.chats.size)
        nothingReadableWasOnTheWire()
        assertTrue("the title no longer says the chat is encrypted", exists("end-to-end encrypted"))
    }

    // protects: a reply changed on the way is never shown.
    @Test fun aReplyChangedOnTheWayIsNotShown() = theReplyIsNotShownAndRetryBringsOne(Fault.TAMPERED_REPLY)

    // protects: a readable reply to a sealed question is refused, not shown as if it had been private.
    @Test fun aReadableReplyToASealedQuestionIsNotShown() = theReplyIsNotShownAndRetryBringsOne(Fault.PLAIN_REPLY)

    // protects: only the enclave the question was sealed to can answer it.
    @Test fun aReplyFromAnotherEnclaveIsNotShown() = theReplyIsNotShownAndRetryBringsOne(Fault.SEALED_BY_ANOTHER_ENCLAVE)

    // protects: a reply that stops early is said to be cut short.
    @Test fun aReplyCutShortSaysSo() {
        chatWithOneReply()
        near.fault = Fault.CUT_SHORT
        send(SECOND)
        waitUntil(15_000) { exists("this reply was cut short") }
        assertFalse("the whole reply is on the screen", exists("$ANSWER 2"))
    }

    // protects: a reply signed by a key no checked enclave holds stops the next message.
    @Test fun aReplySignedByAnotherKeyHoldsTheNextSend() = theNextSendIsHeld(Fault.SIGNED_BY_ANOTHER_ENCLAVE)

    // protects: a reply that isn't the one the enclave signed stops the next message.
    @Test fun aReplyThatIsNotTheSignedOneHoldsTheNextSend() = theNextSendIsHeld(Fault.SIGNATURE_OF_ANOTHER_REPLY)

    // protects: the right address and the right text with a signature that doesn't fit them stops the next message.
    @Test fun aSignatureThatDoesNotFitHoldsTheNextSend() = theNextSendIsHeld(Fault.BROKEN_SIGNATURE)

    // protects: a server with a valid certificate but another key than the attested one gets no byte.
    @Test fun aServerWithAnotherKeyGetsNothing() {
        chatWithOneReply()
        val before = near.requests.size
        near.fault = Fault.ANOTHER_TLS_KEY
        send(SECOND)
        waitUntil(15_000) { near.handshakesRefused.get() > 0 && exists("nothing was sent") }
        assertEquals("a request reached the other server", before, near.requests.size)
    }

    // protects: hardware that fails its check in the middle of a chat stops the next message, with no way to send it anyway.
    @Test fun hardwareThatFailsMidChatStopsTheNextMessage() {
        chatWithOneReply()
        near.hardwareRefused = true
        tapTag("chat.titleBlock"); tapLast("re-verify"); waitUntil(15_000) { appState.session.degradeIsHardFailure }
        tapClose()
        waitUntil(10_000) { exists("sending blocked") }
        send("should not leave")
        never("a message left, or could be sent anyway", 3_000) { near.turns.size > 1 || exists("send anyway") }
    }

    private companion object {
        const val FIRST = "where is the louvre"
        const val SECOND = "and when does it open"
        const val ANSWER = "sealed answer"
    }
}
