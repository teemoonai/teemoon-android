// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.3.2; iOS reds 5bd2a5cc, c63a7c31: the question's sealed flag is what was sent,
//        set when the turn ends as the reply's is; only raised, never lowered by a later turn)
//        + android-only (audit 1.2.0 whole review, relayed by release 2026-12-09): a fresh question whose send went out
//        unsealed is NOT marked although the session could seal at the tap (iOS keeps canSeal's tap value); a plain retry
//        keeps the retried question's stored flag (Android's retry writes a new question row).
//
// Audit 1.2.0 (2026-12-09): the incident exposure filter UNDER-MARKED — the question's flag was session.canSeal at the tap
// (2523900f), not what was sent, and a retry re-read it, so a sealed question retried with no seal in hand was stored plain.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.IncidentExposure
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class QuestionSealedAtFinishTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    /** Reports what it sealed, as OpenAiTransport does (TurnReport.isE2eeActive: a peer in the turn's context). */
    private class Recorder : GenerationTransport {
        var sealed = false
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            onPartial("an answer"); return TurnResult(content = "an answer", report = ai.teemoon.inference.TurnReport(isE2eeActive = sealed))
        }
    }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val t0 = System.currentTimeMillis()
    private val clock = t0 + 60_000

    /** An incident window around today (UTC days), so a row sent now is inside it. */
    private val incident = run {
        val day = Instant.ofEpochMilli(t0).atZone(ZoneOffset.UTC).toLocalDate()
        AuditIndex.Incident("closed", "summary", listOf(AuditIndex.Incident.Scope("provider", "nearai")),
            AuditIndex.Incident.Window(day.minusDays(1).toString(), day.plusDays(1).toString()))
    }

    private class Chat(val vm: ChatViewModel, val dao: FakeChatDao, val session: ConfidentialSession?, val transport: Recorder, val sent: MutableList<Boolean>) {
        suspend fun storedQuestion() = dao.messages("t").last { it.role == "user" }
        val shownQuestion get() = vm.state.value.messages.last { it.role == "user" }
    }

    /**
     * A near.ai session whose record is in and verified (it can seal). [place] is what the chat sends to: near.ai (sealed),
     * or another provider (the request goes out plain while the session still reads canSeal). [seed]: rows already stored.
     */
    private fun TestScope.chat(sealable: Boolean, place: Provider? = null, seed: List<MessageEntity> = emptyList()): Chat {
        val model = "zai-org/SEALED-AT-FINISH-PROBE"
        val transport = Recorder(); val sent = mutableListOf<Boolean>()
        val dao = FakeChatDao(); dao.threads += ThreadEntity(id = "t", title = null, timestamp = 0); dao.messages += seed
        var session: ConfidentialSession? = null
        var near: Provider? = null
        if (sealable) {
            NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
            val record = AttestationRecord.preview.copy(model = model)
            val p = Provider.nearAI.copy(id = record.providerID, model = model); near = p
            session = ConfidentialSession(this, { p }, credentialFor = { "" },
                services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())).apply {
                verifierSettleTimeoutMs = 10_000
                attestation = record
                lastRequestUsedE2EE = true
                imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
                dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
                gpuAttestation = NrasVerification.Verified
                tlsAttestation = TlsAttestation.Verified
            }
            runCurrent()
        }
        val to = place ?: near ?: Provider.fireworks
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { to }, credential = { "sk-test" }, session = session, now = { clock },
            makeTransport = { permit, _, _, _ -> val tee = permit.seal?.context; sent += (tee?.e2eePeer != null); transport.also { it.sealed = tee?.e2eePeer != null } })
        if (seed.isNotEmpty()) vm.restore(seed)
        return Chat(vm, dao, session, transport, sent)
    }

    private fun seeded(sealed: Boolean) = listOf(
        MessageEntity(id = "q", threadId = "t", role = "user", content = "why is the sky blue", timestamp = t0, isE2EE = sealed),
        MessageEntity(id = "a", threadId = "t", role = "assistant", content = "OLD ANSWER", timestamp = t0 + 5_000, isE2EE = sealed, status = "complete"))

    private suspend fun Chat.exposure(): IncidentExposure.Result =
        IncidentExposure.exposure(dao.messages("t").map { IncidentExposure.Turn(it.role, it.timestamp, it.isE2EE) }, listOf(incident), clock)

    /** A send that went sealed: the question is stored and shown sealed, and inside the window it is marked. */
    @Test fun aSendThatWentSealedMarksItsQuestion() = runTest(dispatcher) {
        val c = chat(sealable = true)
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals("precondition: the request went out sealed", listOf(true), c.sent)
        assertTrue(c.storedQuestion().isE2EE)
        assertTrue(c.shownQuestion.isE2EE)
        val r = c.exposure()
        assertTrue(r.affected)
        assertTrue("the question is marked", 0 in r.marked)
    }

    /** A session that could seal at the tap, but the request went out plain: the question is NOT marked sealed. */
    @Test fun aSealCapableSessionWhoseSendWentPlainLeavesTheQuestionUnsealed() = runTest(dispatcher) {
        val c = chat(sealable = true, place = Provider.fireworks)
        assertTrue("precondition: the session can seal at the tap", c.session!!.canSeal)
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals("precondition: the request went out plain", listOf(false), c.sent)
        assertFalse("stored sealed, though it went out plain", c.storedQuestion().isE2EE)
        assertFalse("shown sealed, though it went out plain", c.shownQuestion.isE2EE)
        assertFalse("a plain send is not marked", c.exposure().affected)
    }

    /** A sealed question, then a plain retry (no seal in hand): it stays sealed, and stays marked. */
    @Test fun aSealedQuestionRetriedPlainStaysSealed() = runTest(dispatcher) {
        val c = chat(sealable = false, seed = seeded(sealed = true))
        c.vm.retryLastTurn(); advanceUntilIdle()
        assertEquals("precondition: the retry went out plain", listOf(false), c.sent)
        assertEquals("precondition: the retry keeps the question's time", t0, c.storedQuestion().timestamp)
        assertTrue("a plain retry downgraded the sealed question", c.storedQuestion().isE2EE)
        assertTrue(c.shownQuestion.isE2EE)
        val r = c.exposure()
        assertTrue(r.affected)
        assertTrue("the question is still marked: ${r.marked}", 0 in r.marked)
    }

    /** An unsealed question, then a sealed retry: it is sealed now, and marked. */
    @Test fun anUnsealedQuestionRetriedSealedIsSealed() = runTest(dispatcher) {
        val c = chat(sealable = true, seed = seeded(sealed = false))
        c.vm.retryLastTurn(); advanceUntilIdle()
        assertEquals("precondition: the retry went out sealed", listOf(true), c.sent)
        assertTrue(c.storedQuestion().isE2EE)
        assertTrue(c.shownQuestion.isE2EE)
        assertTrue("the question is marked", 0 in c.exposure().marked)
    }

    /** Think Harder (this afternoon's rule, 2523900f): a sealed question re-asked plain keeps its time and its flag, and stays marked. */
    @Test fun aSealedQuestionReaskedPlainKeepsItsTimeAndFlag() = runTest(dispatcher) {
        val c = chat(sealable = false, seed = seeded(sealed = true))
        c.vm.thinkHarder("a"); advanceUntilIdle()
        assertEquals("precondition: the re-ask went out plain", listOf(false), c.sent)
        val q = c.storedQuestion()
        assertEquals("the re-ask keeps the sealed question's time", t0, q.timestamp)
        assertTrue("the re-ask keeps the sealed question's flag", q.isE2EE)
        assertTrue("the question is still marked", 0 in c.exposure().marked)
    }

    /** Think Harder that goes sealed on a plain question: the question is raised to sealed (restamped to the re-ask, as a plain one is). */
    @Test fun aPlainQuestionReaskedSealedIsSealed() = runTest(dispatcher) {
        val c = chat(sealable = true, seed = seeded(sealed = false))
        c.vm.thinkHarder("a"); advanceUntilIdle()
        assertEquals("precondition: the re-ask went out sealed", listOf(true), c.sent)
        val q = c.storedQuestion()
        assertEquals("a plain question is restamped to the re-ask", clock, q.timestamp)
        assertTrue("the sealed re-ask marks its question", q.isE2EE)
        assertTrue(c.shownQuestion.isE2EE)
        assertTrue("the question is marked", 0 in c.exposure().marked)
    }
}
