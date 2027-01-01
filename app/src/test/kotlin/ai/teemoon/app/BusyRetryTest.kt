// protects: "the app waits and tries again when near.ai is overloaded" (docs/SDK_ADOPTION.md, section 14;
// TLA+ busy-retry; iOS port pending (1.2.2)). A message is tried again up to four times within 20 s of waiting, each try held to all a first
// send is; a stop, a switch or a check that changed ends it with nothing more sent; the chat shows one question and one answer, or one failure.
//
// The wire and near.ai's checks are stood in for; the view model, the session and the policy are the shipped ones, on the test's clock.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.confidential.NearSealedKey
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
import ai.teemoon.inference.ToolCallState
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
class BusyRetryTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache() }

    private val model = "zai-org/BUSY"
    private val record = AttestationRecord.preview.copy(model = model)
    private val near = Provider.nearAI.copy(id = record.providerID, model = model)
    private val other = Provider.fireworks.copy(id = "other-place")
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val bothUpToDate = RecordDcapVerification(gateway = upToDate, model = upToDate)
    private val sentence = """{"error":{"message":"The service is temporarily overloaded. Please retry with exponential backoff.","type":"service_overloaded"}}"""

    /** near.ai: request n answers what [says] holds for it, and "an answer" once that is used up. */
    private inner class Wire(private val clock: () -> Long, private vararg val says: LlmError?) {
        val at = ArrayList<Long>(); val sealedWith = ArrayList<AttestationRecord?>(); var toolFirst = false
        /** Runs as request n (from 0) is handed over, before the transport's last read of its context. */
        var atSeal: (Int) -> Unit = {}
        fun transport(tee: TeeContext?) = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                kotlinx.coroutines.yield()
                atSeal(at.size); kotlinx.coroutines.yield()
                tee?.refusalAtSeal()?.let { throw LlmError(LlmError.Source.Provider("near.ai"), it.reason, underlyingError = it) }
                tee?.noteRequestLeaves()
                at += clock(); sealedWith += tee?.attestation
                if (toolFirst && at.size == 1) { onPartial("some words. "); return TurnResult(content = "some words. ", toolCalls = mapOf(0 to ToolCallState("c", "no_such_tool", "{}"))) }
                says.getOrNull(at.size - 1)?.let { throw it }
                onPartial("an answer"); return TurnResult(content = "an answer")
            }
        }
        /** Seconds from each request to the next. */
        val gaps get() = at.zipWithNext { a, b -> (b - a) / 1000.0 }
    }
    private fun busy(status: Int = 429, named: RetryAfter = RetryAfter.Absent) =
        LlmError(LlmError.Source.Provider("near.ai"), LlmError.apiErrorMessage(sentence, status, "near.ai"), httpStatus = status, responseBody = sentence, retryAfter = named)

    private fun pass(s: ConfidentialSession, r: AttestationRecord) {
        s.attestation = r; s.lastRequestUsedE2EE = true; s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        s.dcapVerification = bothUpToDate; s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
    }

    private inner class Chat(scope: TestScope, val wire: Wire, val random: Double = 0.0, var place: Provider = near, fetch: suspend () -> AttestationRecord = { awaitCancellation() }) {
        var ageS = 0L; var fetches = 0; var key = 1; var stands = true
        val session: ConfidentialSession
        val dao = FakeChatDao().apply { threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val vm: ChatViewModel
        init {
            NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
            session = ConfidentialSession(scope.backgroundScope, { place }, credentialFor = { "" }, sealedModels = SealedModels(InMemorySealedModelStore()),
                services = ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" }, now = { record.fetchedAt.plusSeconds(ageS) }, bootClockMs = { ageS * 1000 },
                    fetchRecord = { _, _, _, _, _ -> fetches++; fetch() }, verifyManifests = null, fetchModelLayerManifest = null,
                    verifyDcap = { bothUpToDate }, verifyNras = null, verifyTls = { TlsAttestation.Verified }))
            session.verifierSettleTimeoutMs = 1_000
            pass(session, record); fetches = 0   // the session's own first check, at its start
            assertEquals(TrustSendPolicy.ALLOW, session.sendPolicy)
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, session = session, generatedTitlesEnabled = { false }, keyRevision = { key }, placeStands = { stands },
                busyJitter = { random }, makeTransport = { permit, _, _, _ -> val tee = permit.seal?.context; wire.transport(tee) })
        }
        val shown get() = vm.state.value
        val questions get() = shown.messages.count { it.role == "user" }
        val answers get() = shown.messages.filter { it.role == "assistant" && it.text.isNotBlank() }
    }
    private fun TestScope.wire(vararg says: LlmError?) = Wire({ testScheduler.currentTime }, *says)

    private fun oneFailure(what: String, c: Chat, requests: Int, line: String) {
        assertEquals("$what: requests", requests, c.wire.at.size)
        assertFalse("$what: the turn ended", c.shown.isStreaming || c.shown.providerBusy)
        assertEquals(what, line, c.shown.lastError?.userMessage)
        assertEquals("$what: one question", 1, c.questions); assertEquals("$what: no answer", 0, c.answers.size)
        assertFalse("$what: a request left", "nothing was sent" in line)
    }

    @Test fun aBusyAnswerThenAReplyIsOneQuestionAndOneAnswer() = runTest(dispatcher) {
        for (status in listOf(429, 503)) {
            val c = Chat(this, wire(busy(status))); c.vm.send("hello"); runCurrent()
            assertEquals("the chip says so while it waits", BusyCopy.WAITING, activityLabel(ActivityState.of(false, 0, busy = c.shown.providerBusy), 3.0))
            assertEquals("then the next try waits for near.ai again", near.name, c.shown.waitingOn)
            assertTrue(c.shown.providerBusy && c.shown.isStreaming); assertEquals("no failure meanwhile", null, c.shown.error)
            advanceUntilIdle()
            assertEquals("$status: sent twice", 2, c.wire.at.size)
            assertEquals("$status: ${c.shown.error}", listOf("an answer"), c.answers.map { it.text }); assertEquals(1, c.questions)
            assertEquals(null, c.shown.lastError); assertFalse(c.shown.providerBusy)
            assertEquals("stored once each", listOf("user", "assistant"), c.dao.messages.sortedBy { it.timestamp }.map { it.role })
        }
    }

    @Test fun theWaitsDoubleAreShortenedAtRandomAndANamedOneWins() = runTest(dispatcher) {
        val five = Array<LlmError?>(5) { busy() }
        val whole = Chat(this, wire(*five)); whole.vm.send("hello"); advanceUntilIdle()
        assertEquals(listOf(1.0, 2.0, 4.0, 8.0), whole.wire.gaps)
        oneFailure("five in a row", whole, 5, "near.ai is busy right now. try again in a minute.")
        assertTrue("near.ai's own sentence is in the details", "exponential backoff" in ErrorCardText.debugText(whole.shown.lastError!!))
        val short = Chat(this, wire(*five), random = 1.0); short.vm.send("hello"); advanceUntilIdle()
        assertEquals("a quarter shorter at most", listOf(0.75, 1.5, 3.0, 6.0), short.wire.gaps)
        val named = Chat(this, wire(busy(named = RetryAfter.Delay(7_000)), busy()), random = 1.0); named.vm.send("hello"); advanceUntilIdle()
        assertEquals("near.ai's own wait, whole; then teemoon's", listOf(7.0, 1.5), named.wire.gaps); assertEquals(1, named.answers.size)
    }

    @Test fun aLongerWaitThanTwentySecondsInAllIsNotBegun() = runTest(dispatcher) {
        val long = Chat(this, wire(busy(named = RetryAfter.Delay(45_000)))); long.vm.send("hello"); advanceUntilIdle()
        oneFailure("45 s asked for", long, 1, "near.ai is busy right now. try again in a minute.")
        val sum = Chat(this, wire(busy(named = RetryAfter.Delay(15_000)), busy(named = RetryAfter.Delay(6_000)))); sum.vm.send("hello"); advanceUntilIdle()
        oneFailure("15 and then 6", sum, 2, "near.ai is busy right now. try again in a minute.")
        val more = Chat(this, wire(busy(named = RetryAfter.TooLong))); more.vm.send("hello"); advanceUntilIdle()
        oneFailure("over two minutes", more, 1, "near.ai is busy right now. try again in a few minutes.")
    }

    @Test fun aStopDuringTheWaitSendsNothingMore() = runTest(dispatcher) {
        val c = Chat(this, wire(busy(), busy())); c.vm.send("hello"); advanceTimeBy(1_600)
        assertEquals("precondition: in the second wait", 2, c.wire.at.size); assertTrue(c.shown.providerBusy)
        c.vm.stop(); advanceUntilIdle()
        assertEquals(2, c.wire.at.size); assertFalse(c.shown.isStreaming || c.shown.providerBusy)
        assertEquals("a stop is no failure", null, c.shown.lastError)
    }

    @Test fun aPlaceLeftOrChangedDuringTheWaitEndsItAtOnceAndSendsNothing() = runTest(dispatcher) {
        for ((what, change) in mapOf<String, (Chat) -> Unit>("another place" to { it.place = other }, "another model" to { it.place = near.copy(model = "zai-org/OTHER") },
            "another address" to { it.place = near.copy(endpoint = "https://cloud-api.near.ai/v2") }, "deleted or edited" to { it.stands = false }, "another key" to { it.key = 2 })) {
            val c = Chat(this, wire(busy(named = RetryAfter.Delay(15_000)))); c.vm.send("hello"); runCurrent()
            change(c); val from = testScheduler.currentTime
            advanceTimeBy(300); runCurrent()
            assertFalse("$what: it ended at once, not after the wait (${testScheduler.currentTime - from} ms)", c.shown.isStreaming)
            advanceUntilIdle(); oneFailure(what, c, 1, BusyCopy.PLACE_CHANGED)
        }
    }

    /** What a first send would wait for, ask about or refuse. Each is made during the wait, and undone by nobody. */
    @Test fun eachTryIsHeldToAllAFirstSendIs() = runTest(dispatcher) {
        for ((what, change) in mapOf<String, (Chat) -> Unit>(
            "a check failed" to { it.session.dcapVerification = RecordDcapVerification(upToDate, DcapVerification.Failed("signature invalid")) },
            "NVIDIA can't be reached" to { it.session.gpuAttestation = NrasVerification.Inconclusive("couldn't reach nvidia") },
            "a record with no key" to { pass(it.session, record.copy(gpuNonce = "next", sealedKey = null)) })) {
            val c = Chat(this, wire(busy())); c.vm.send("hello"); runCurrent(); change(c); advanceUntilIdle()
            assertEquals("$what: nothing more leaves", 1, c.wire.at.size)
            val said = c.shown.lastError?.userMessage.orEmpty()
            assertTrue("$what: said, and never 'nothing was sent': $said", said.isNotBlank() && "nothing was sent" !in said)
        }
    }

    /**
     * protects: "a try is held to all a first send is" up to the moment it is handed to the network. Its gate is read on the main thread;
     * the request is built and sealed after that, and a check that changes in between leaves word for the transport
     * ([TeeContext.tryStoppedBecause]). A running turn goes on through such a change; a try does not. Without the word, or with the
     * transport not reading it, every suite stayed green (the security review of 2026-12-23).
     */
    @Test fun aCheckThatChangesWhileATryIsHandedOverStopsIt() = runTest(dispatcher) {
        val w = wire(busy()); val c = Chat(this, w)
        w.atSeal = { n -> if (n == 1) c.session.gpuAttestation = NrasVerification.Inconclusive("couldn't reach nvidia") }
        c.vm.send("hello"); advanceUntilIdle()
        oneFailure("NVIDIA's answer was lost as the try left", c, 1, BusyCopy.CHECKS_CHANGED)
    }

    /** The hour runs out during the wait: near.ai's report is asked for again first, and the try is sealed to the new record. */
    @Test fun aCheckThatRunsOutDuringTheWaitIsMadeAgainBeforeTheNextTry() = runTest(dispatcher) {
        val next = record.copy(gpuNonce = "next", fetchedAt = record.fetchedAt.plusSeconds(3_700))
        val c = Chat(this, wire(busy()), fetch = { next }); c.vm.send("hello"); runCurrent()
        c.ageS = 3_700; advanceUntilIdle()
        assertEquals("asked for once: ${c.shown.error}", 1, c.fetches)
        assertEquals("the first to the old record, the try to the new one", listOf(record.gpuNonce, "next"), c.wire.sealedWith.map { it?.gpuNonce })
        assertEquals(1, c.answers.size)
        // near.ai doesn't answer that: nothing goes out on the old record
        val dark = Chat(this, wire(busy())); dark.vm.send("hello"); runCurrent(); dark.ageS = 3_700; advanceUntilIdle()
        oneFailure("no new record", dark, 1, BusyCopy.CHECKS_CHANGED)
    }

    /**
     * protects: "the sealed marks come off only when the turn provably sent nothing" (the sealed-mark rule, 2026-12-18), for a try. The
     * first request left sealed and was answered "busy"; the try's connection is refused at the gateway's pin before a byte. That refusal
     * proves nothing about the turn: its question stays marked sealed, and the card does not say nothing was sent. A try that was not
     * counted as a request took the marks off, with every suite green (the security review of 2026-12-23).
     */
    @Test fun aTryRefusedAtThePinDoesNotUnmarkWhatTheFirstRequestSent() = runTest(dispatcher) {
        val refused = LlmError(LlmError.Source.Provider("near.ai"), ai.teemoon.confidential.GatewayPinRefused.USER_MESSAGE, underlyingError = ai.teemoon.confidential.GatewayPinRefused())
        val c = Chat(this, wire(busy(named = RetryAfter.Delay(1_000)), refused)); c.vm.send("hello"); advanceUntilIdle()
        assertEquals("the first request and one try", 2, c.wire.at.size)
        assertEquals("precondition: both sealed", listOf(true, true), c.wire.sealedWith.map { it != null })
        assertTrue("the question left sealed once, and stays marked", c.shown.messages.first { it.role == "user" }.isE2EE)
        val said = c.shown.lastError?.userMessage.orEmpty()
        assertTrue("said, and never 'nothing was sent': $said", said.isNotBlank() && "nothing was sent" !in said && said != ai.teemoon.confidential.GatewayPinRefused.USER_MESSAGE)
    }

    // protects: every verified machine's key went stale: near.ai is checked again and the message is sealed once more, to the new record; a second time ends the turn with near.ai's answer
    @Test fun whenEveryKeyWentStaleTheCheckRunsAgainAndTheMessageGoesOnceMore() = runTest(dispatcher) {
        val body = """{"error":{"message":"the model key is stale","code":"stale_model_key"}}"""
        fun spent() = LlmError(LlmError.Source.Provider("near.ai"), LlmError.apiErrorMessage(body, 409, "near.ai"), httpStatus = 409, responseBody = body).because(ai.teemoon.inference.OpenAiTransport.KeysSpent())
        val next = record.copy(gpuNonce = "next", fetchedAt = record.fetchedAt.plusSeconds(60))
        val once = wire(spent()); val c = Chat(this, once, fetch = { next })
        once.atSeal = { n -> if (n == 0) c.session.staleKeys.note(record.sealedKey!!, record) }
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals("checked again once: ${c.shown.error}", 1, c.fetches)
        assertEquals("the first to the old record, the second to the new one", listOf(record.gpuNonce, "next"), once.sealedWith.map { it?.gpuNonce })
        assertEquals(listOf("an answer"), c.answers.map { it.text }); assertEquals(1, c.questions); assertEquals(null, c.shown.lastError)

        val twice = wire(spent(), spent()); val d = Chat(this, twice, fetch = { next })
        twice.atSeal = { n -> d.session.staleKeys.note(record.sealedKey!!, if (n == 0) record else next) }
        d.vm.send("hello"); advanceUntilIdle()
        oneFailure("the new record's keys are stale too", d, 2, spent().userMessage)
        assertEquals(listOf(record.gpuNonce, "next"), twice.sealedWith.map { it?.gpuNonce })
    }

    /** Something of the reply is there (a search round's words): the turn ends as it always did. */
    @Test fun afterWordsOfTheReplyNothingIsTriedAgain() = runTest(dispatcher) {
        val c = Chat(this, wire(null, busy()).also { it.toolFirst = true }); c.vm.send("hello"); advanceUntilIdle()
        assertEquals(2, c.wire.at.size); assertEquals("near.ai is busy right now. try again in a minute.", c.shown.lastError?.userMessage)
    }

    /** Another provider: no try of teemoon's own, and plain words, unless its own say what a wait won't fix. */
    @Test fun otherProvidersAreNotTriedAgainAndSayItPlainly() = runTest(dispatcher) {
        fun said(status: Int, body: String) = LlmError(LlmError.Source.Provider("fireworks"), LlmError.apiErrorMessage(body, status, "fireworks"), httpStatus = status, responseBody = body)
        for ((error, line) in listOf(said(429, """{"error":{"message":"Rate limit exceeded for requests"}}""") to "Fireworks isn't taking more requests right now. try again in a minute.",
            said(503, "") to "Fireworks is busy right now. try again in a minute.",
            said(429, """{"error":{"message":"You exceeded your current quota, please check your plan and billing details."}}""") to "fireworks (http 429): You exceeded your current quota, please check your plan and billing details.")) {
            val c = Chat(this, wire(error), place = other); c.vm.send("hello"); advanceUntilIdle()
            assertEquals(1, c.wire.at.size); assertEquals(line, c.shown.lastError?.userMessage)
        }
    }
}
