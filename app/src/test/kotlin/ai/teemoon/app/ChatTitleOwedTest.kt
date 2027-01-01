// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.3.2; requestTitleIfDue, titleSendClear) — milestone 1.2.1
//
// "The chat's title never comes when the first send is made while attestation is pending." ChatTitleTrigger asked for exactly
// one completed reply AND a clear send. A first reply that completed while the send was not clear passed the count without a
// title, and every later reply has a count of 2: the chat never got one. Two ways in, one test each:
//   A. the first send went out on "send anyway" while a check was still running (titleSendClear is false at the gate)
//   B. the gate was clear, but by the time the title would go the send was not (the re-read in requestTitleIfDue), which also
//      used up the launch's one try
// The rule wanted: a chat with no title asks for one once, at the first moment a reply has completed AND the send is clear.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatTitleOwedTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset(); ChatTitlesOwed.reset() }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache(); ChatTitlesOwed.reset() }

    /** The turn's transport: [midTurn] runs while the reply streams, after the gate passed. Sealed exactly when its context has a peer. */
    private class Turn(val sealed: Boolean, val reply: String, val midTurn: () -> Unit) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            midTurn()
            onPartial(reply)
            return TurnResult(content = reply, finishReason = "stop", report = ai.teemoon.inference.TurnReport(isE2eeActive = sealed))
        }
    }

    /** The title's transport: how many requests went out on it. */
    private class Title : GenerationTransport {
        var sent = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            sent++; return TurnResult(content = "paris", finishReason = "stop")
        }
    }

    private class Chat(val vm: ChatViewModel, val session: ConfidentialSession, val place: Provider, val title: Title, val dao: FakeChatDao) {
        var midTurn: (ConfidentialSession) -> Unit = {}
        var turns = 0
    }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    private fun near(model: String): Provider {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model)
    }

    /** A near.ai chat with every verdict in (the gate allows); [verifyTls] stands in for the live TLS check. */
    private fun TestScope.chat(model: String, verifyTls: (suspend () -> TlsAttestation)? = null): Chat {
        val place = near(model)
        val record = AttestationRecord.preview.copy(model = model)
        val services = if (verifyTls == null) ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt })
            else ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" },
                verifyTls = { verifyTls() }, now = { record.fetchedAt })
        val session = ConfidentialSession(this, { place }, credentialFor = { "" }, services = services,
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.verifierSettleTimeoutMs = 300
        session.attestation = record
        session.lastRequestUsedE2EE = true
        session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        session.gpuAttestation = NrasVerification.Verified
        session.tlsAttestation = TlsAttestation.Verified
        runCurrent()
        assertTrue("precondition: the gate allows: ${session.sendPolicy}", session.sendPolicy == TrustSendPolicy.ALLOW && !session.sendPending)
        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
        val title = Title()
        lateinit var c: Chat
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session,
            makeTransport = { permit, _, _, _ -> val tee = permit.seal?.context; c.turns++; Turn(tee?.e2eePeer != null, "reply ${c.turns}") { c.midTurn(session) } },
            generatedTitlesEnabled = { true }, makeTitleTransport = { _ -> title })
        c = Chat(vm, session, place, title, dao)
        return c
    }

    private fun TestScope.assertAnswered(c: Chat, n: Int) {
        assertEquals("precondition: turn $n went out and was answered", "reply $n", c.dao.messages.lastOrNull { it.role == "assistant" }?.content)
    }

    /** A: the first send goes on "send anyway" while the TLS check runs; no title then. The next, clear reply asks once. */
    @Test fun aFirstReplySentWhileStillCheckingIsTitledByTheNextClearReply() = runTest(dispatcher) {
        var checks = 0
        val c = chat("zai-org/TITLE-OWED-PENDING-PROBE", verifyTls = { if (++checks == 1) awaitCancellation() else TlsAttestation.Verified })
        c.session.verifyTls(c.place); runCurrent()
        assertTrue("precondition: a send would wait", c.session.sendPending)
        c.vm.send("a private question"); advanceUntilIdle()
        c.vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertAnswered(c, 1)
        assertEquals("no title while the send was not clear", 0, c.title.sent)
        assertEquals(null, c.dao.threads.single().title)

        c.session.verifyTls(c.place); advanceUntilIdle()
        assertTrue("precondition: the gate is clear again", c.session.sendPolicy == TrustSendPolicy.ALLOW && !c.session.sendPending)
        c.vm.send("and another"); advanceUntilIdle()
        assertAnswered(c, 2)
        assertEquals("the first clear completed reply asks for the title, once", 1, c.title.sent)
        assertEquals("paris", c.dao.threads.single().title)

        c.vm.send("a third"); advanceUntilIdle()
        assertAnswered(c, 3)
        assertEquals("a titled chat is never asked again", 1, c.title.sent)
    }

    /** B: clear at the gate, not clear when the title would go (a verdict failed mid-reply). The next clear reply asks once. */
    @Test fun aTitleStoppedByTheReReadIsAskedByTheNextClearReply() = runTest(dispatcher) {
        val c = chat("zai-org/TITLE-OWED-REREAD-PROBE")
        c.midTurn = { s -> s.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch") }
        c.vm.send("a private question"); advanceUntilIdle()
        assertAnswered(c, 1)
        assertTrue("precondition: the policy forbids a send", c.session.sendPolicy != TrustSendPolicy.ALLOW)
        assertEquals("no title while the send is not clear", 0, c.title.sent)

        c.midTurn = {}
        c.session.tlsAttestation = TlsAttestation.Verified; runCurrent()
        assertTrue("precondition: the gate is clear again", c.session.sendPolicy == TrustSendPolicy.ALLOW && !c.session.sendPending)
        c.vm.send("and another"); advanceUntilIdle()
        assertAnswered(c, 2)
        assertEquals("the first clear completed reply asks for the title, once", 1, c.title.sent)
        assertEquals("paris", c.dao.threads.single().title)

        c.vm.send("a third"); advanceUntilIdle()
        assertEquals("a titled chat is never asked again", 1, c.title.sent)
    }

    /** The control: a chat whose first reply was clear is titled by it, and a second reply never asks again (the kit's second-reply). */
    @Test fun aClearFirstReplyIsTitledOnceAndTheSecondNeverAsks() = runTest(dispatcher) {
        val c = chat("zai-org/TITLE-OWED-CONTROL-PROBE")
        c.vm.send("a private question"); advanceUntilIdle()
        assertEquals(1, c.title.sent)
        c.dao.threads[0] = c.dao.threads[0].copy(title = null, titleSource = null)   // even with the title gone, a 2nd reply does not ask
        c.vm.send("and another"); advanceUntilIdle()
        assertAnswered(c, 2)
        assertEquals("one title per chat: the second reply never asks", 1, c.title.sent)
        assertFalse("a chat titled by its first reply owes nothing", ChatTitlesOwed.contains("t"))
    }
}
