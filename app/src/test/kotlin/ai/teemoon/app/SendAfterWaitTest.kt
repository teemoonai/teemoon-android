// protects: a tap sends one message, as it was at the tap, to the place chosen at the tap. If
// the place, its key, the record or the gate changed during a wait, nothing is sent; nothing typed or attached is ever lost; and a
// turn never waits on a question that is not on screen. Each test is a fault the send-path hunt of 2026-12-22 reproduced.
//
// Main is an UNCONFINED test dispatcher here, not the queued one: the app's view models run on Dispatchers.Main.immediate, where a
// waiting turn resumes inside the call that answers it. A queued dispatcher runs the caller's next line first, which hid the
// parked "send anyway" from every test that had it.
//
// Fakes stand in for the wire, near.ai's fetch and a slow or failing store; every class under test is the shipped one.
package ai.teemoon.app

import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.chat.AttachmentEntity
import ai.teemoon.chat.AttachmentFiles
import ai.teemoon.chat.ChatDao
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ReplyStatus
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.FetchLinks
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SendAfterWaitTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @get:Rule val tmp = TemporaryFolder()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    /** The wire: every request, with the place it was built for and the record it was sealed with. */
    private class Wire(val hold: CompletableDeferred<Unit>? = null) {
        class Request(val place: Provider, val sealed: Boolean, val recordAt: Instant?, val record: AttestationRecord?, val messages: List<Map<String, Any>>) {
            val images get() = messages.sumOf { m -> (m["content"] as? List<*>).orEmpty().count { (it as? Map<*, *>)?.containsKey("image_url") == true } }
        }
        val requests = ArrayList<Request>()
        var asItLeaves: () -> Unit = {}
        /** The main thread's turn while the transport's IO thread builds and seals request [n] (1, 2, ...). */
        var whileSealing: (n: Int) -> Unit = {}
        /** The same while request [n]'s connection is made: the request was handed over, and no byte of it is written. */
        var whileConnecting: (n: Int) -> Unit = {}
        /** Request [n] asks for a tool (one the engine does not have: it answers "not found" and asks again), having said this much. */
        var toolRounds = 0
        /** After request [n] was answered, before the turn goes on. */
        var afterReply: suspend (n: Int) -> Unit = {}
        /** False: a transport that never reads the context's word (a scripted one, a test's): only the turn's own read can stop it. */
        var readsTheSeal = true
        private var asked = 0
        fun transport(place: Provider, tee: TeeContext?) = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                val n = ++asked
                asItLeaves()
                // as OpenAiTransport: the context's word is read last thing before the request is handed to the network
                whileSealing(n); kotlinx.coroutines.yield()
                if (readsTheSeal) tee?.refusalAtSeal()?.let { throw ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider(place.name), it.reason, underlyingError = it) }
                val earlier = tee?.requestLeft == true
                tee?.noteRequestLeaves()
                // as NearWire: asked once more with the connection up, before the first byte
                whileConnecting(n); kotlinx.coroutines.yield()
                if (readsTheSeal) tee?.refusalBeforeTheFirstByte(earlier)?.let { throw ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider(place.name), it.reason, underlyingError = it) }
                requests += Request(place, tee?.e2eePeer != null, tee?.attestation?.fetchedAt, tee?.attestation, messages)
                // a read that outlives the stop (a blocked socket, an on-device step): the stop window
                hold?.let { withContext(NonCancellable) { it.await() } }
                if (n <= toolRounds) { onPartial("part $n. "); afterReply(n); return TurnResult(content = "part $n. ", report = ai.teemoon.inference.TurnReport(isE2eeActive = tee?.e2eePeer != null), toolCalls = mapOf(0 to ai.teemoon.inference.ToolCallState("c$n", "no_such_tool", "{}"))) }
                onPartial("an answer"); afterReply(n); return TurnResult(content = "an answer", report = ai.teemoon.inference.TurnReport(isE2eeActive = tee?.e2eePeer != null))
            }
        }
    }

    /** The store, with a question's write or a gate save that waits, or fails. */
    private class SlowDao(val inner: FakeChatDao = FakeChatDao().apply { threads += ThreadEntity(id = "t", title = null, timestamp = 0) }) : ChatDao by inner {
        var question: CompletableDeferred<Unit>? = null
        var gateSave: CompletableDeferred<Unit>? = null
        /** Every write throws: a full disk. */
        var broken = false
        private fun check() { if (broken) throw IOException("disk full") }
        override suspend fun replaceQuestion(ids: List<String>, question: MessageEntity, photos: List<AttachmentEntity>) { this.question?.await(); check(); inner.replaceQuestion(ids, question, photos) }
        override suspend fun gateSave(questionId: String, at: Long?, reply: MessageEntity) { gateSave?.await(); check(); inner.gateSave(questionId, at, reply) }
        override suspend fun upsertMessage(message: MessageEntity) { check(); inner.upsertMessage(message) }
        override suspend fun setSealed(id: String, sealed: Boolean) { check(); inner.setSealed(id, sealed) }
        override suspend fun setSentMark(id: String, mark: String?) { check(); inner.setSentMark(id, mark) }
        val questions get() = inner.messages.filter { it.role == "user" }
        val replies get() = inner.messages.filter { it.role == "assistant" }
    }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val bothUpToDate = RecordDcapVerification(gateway = upToDate, model = upToDate)
    private val model = "zai-org/SEND-AFTER-WAIT"
    private val record = AttestationRecord.preview.copy(model = model)
    private val fresh = record.copy(gpuNonce = "fresh", fetchedAt = record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 100))
    private val near = Provider.nearAI.copy(id = record.providerID, model = model)
    private val plain = Provider.fireworks.copy(id = "plain-place")
    private val other = Provider.fireworks.copy(id = "other-place", name = "other", endpoint = "https://other.example/v1")
    private val photo = ImageDecodeFrame.Decoded("image/jpeg", 64, 48, byteArrayOf(1, 1, 1, 1), byteArrayOf(11))

    private fun TestScope.session(selected: () -> Provider, services: ConfidentialSession.Services): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return ConfidentialSession(backgroundScope, { selected() }, credentialFor = { "" }, services = services, sealedModels = SealedModels(InMemorySealedModelStore()))
    }

    /** A session holding [record] with every verdict in and passed. */
    private fun TestScope.verified(selected: () -> Provider = { near }) = session(selected, ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt })).also { s ->
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        s.dcapVerification = bothUpToDate; s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    private fun vm(wire: Wire, dao: ChatDao = SlowDao(), session: ConfidentialSession? = null, key: () -> Int = { 0 }, files: AttachmentFiles? = null,
                   stands: (Provider) -> Boolean = { true }, beforeSend: suspend (Provider) -> Unit = {}, held: HeldSendMachine? = null, selected: () -> Provider): ChatViewModel {
        var clock = 1_770_000_000_000L
        val repo = ChatRepository(dao, files = files)
        return ChatViewModel(repo = repo, threadId = "t", provider = { selected() }, credential = { "sk-test" }, session = session, now = { clock += 5; clock },
            generatedTitlesEnabled = { false }, canSeeImages = { true }, imageBytes = { repo.attachmentBytes(it.path) }, keyRevision = { key() },
            placeStands = stands, beforeSend = beforeSend, heldSends = held,
            makeTransport = { permit, _, _, _ -> val place = permit.place; val tee = permit.seal?.context; wire.transport(place, tee) })
    }

    // ---- a re-verify, and the stop window ------------------------------------------------------------------------------------

    /**
     * "retry check" on near.ai's alert, then a plain place is picked while near.ai is still being asked: the switch ends
     * the wait, and the alert's continuation sent the composer's draft to that place, in plain, with no tap on it.
     */
    @Test fun aReverifyTappedOnOnePlaceSendsNothingToThePlacePickedMeanwhile() = runTest(dispatcher) {
        var selected = near; var offline = true
        val session = session({ selected }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (offline) throw IOException("offline") else awaitCancellation() },
            verifyManifests = null, fetchModelLayerManifest = null, now = { record.fetchedAt }))
        session.refreshAttestation(); runCurrent()
        assertEquals("precondition: the send asks", TrustSendPolicy.CONFIRM, session.sendPolicy)
        offline = false
        val vm = vm(Wire(), session = session) { selected }
        val gate = ReverifyGate(); gate.raised()
        // the alert's "retry check", as ChatScreen runs it
        val wasHard = vm.composerPolicy() == TrustSendPolicy.BLOCK
        val captured = vm.reverifyCapture(); val ticket = gate.tapped(vm.draftTap("hello", emptyList()))
        session.retryVerification()
        var then: ReverifyGate.Then? = null
        launch { then = gate.then(vm.afterReverify(wasHard, captured), ticket, vm.draftTap("hello", emptyList()), gatedRetry = false) }
        runCurrent()
        assertNull("near.ai has not answered", then)
        selected = plain; session.refreshAttestation()   // AppState.select
        advanceTimeBy(1_000); runCurrent()
        assertEquals(ReverifyGate.Then.NOTHING, then)
    }

    /** Stopped, asked again, and another place picked while the stopped read winds down: the question goes where it was tapped for. */
    @Test fun aSendInTheStopWindowKeepsThePlaceOfItsTap() = runTest(dispatcher) {
        for (retry in listOf(false, true)) {
            var selected = plain
            val hold = CompletableDeferred<Unit>(); val wire = Wire(hold); val vm = vm(wire) { selected }
            vm.send("first"); vm.stop()
            assertFalse("the composer is free", vm.state.value.isStreaming)
            if (retry) vm.retryLastTurn() else assertTrue(vm.send("second"))
            assertTrue("no held release starts beside it", vm.turnLive())
            selected = other
            hold.complete(Unit); advanceUntilIdle()
            assertEquals("retry=$retry", listOf(plain.id, plain.id), wire.requests.map { it.place.id })
        }
    }

    /** ...but an attested place no longer selected has no gate to read, and a changed key is not the one tapped with: nothing goes, and the question comes back. */
    @Test fun aSendInTheStopWindowThatCantGoComesBack() = runTest(dispatcher) {
        for (change in listOf("place", "key")) for (retry in listOf(false, true)) {
            var selected = if (change == "place") near else plain; var key = 1
            val hold = CompletableDeferred<Unit>(); val wire = Wire(hold)
            val vm = vm(wire, session = if (change == "place") verified { selected } else null, key = { key }) { selected }
            vm.send("first"); advanceUntilIdle(); vm.stop()
            assertEquals(1, wire.requests.size)
            if (retry) vm.retryLastTurn() else assertTrue(vm.send("second", images = listOf(photo)))
            if (change == "place") selected = plain else key = 2
            hold.complete(Unit); advanceUntilIdle()
            val s = vm.state.value
            assertEquals("$change retry=$retry: nothing more was sent", 1, wire.requests.size)
            assertFalse(s.isStreaming)
            if (retry) { assertTrue("the question is still in its chat", s.messages.any { it.text == "first" }); assertEquals(HeldSendMachine.Copy.NOT_SENT, s.error) }
            else assertEquals("back in the composer, photo and all", ReturnedQuestion("second", listOf(photo)), s.returnedQuestion)
        }
    }

    /**
     * The chat's delete tapped while a question waits out a stopped reply: nothing is sent, and if the delete fails and the chat
     * comes back, so does the question. It was in no chat, no store and no composer.
     */
    @Test fun aQuestionWaitingWhenTheChatsDeleteFailsComesBackWithTheChat() = runTest(dispatcher) {
        val hold = CompletableDeferred<Unit>(); val wire = Wire(hold); val vm = vm(wire) { plain }
        vm.send("first"); vm.stop()
        assertTrue(vm.send("second", images = listOf(photo)))
        vm.threadDeleted()
        hold.complete(Unit); advanceUntilIdle()
        assertEquals("nothing is sent to a chat being deleted", 1, wire.requests.size)
        vm.threadRestored()
        assertEquals(ReturnedQuestion("second", listOf(photo)), vm.state.value.returnedQuestion)
    }

    /** Two questions sent before the stopped reply wound down: the second was dropped after the composer had cleared for it. */
    @Test fun aSecondSendInTheStopWindowIsNotTaken() = runTest(dispatcher) {
        val hold = CompletableDeferred<Unit>(); val wire = Wire(hold); val vm = vm(wire) { plain }
        vm.send("first"); vm.stop()
        assertTrue(vm.send("second"))
        assertFalse("the composer keeps what the view model did not take", vm.send("third", images = listOf(photo)))
        vm.retryLastTurn()
        assertEquals("nor does a retry take a question out of the chat", listOf("first"), vm.state.value.messages.filter { it.role == "user" }.map { it.text })
        hold.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("first", "second"), vm.state.value.messages.filter { it.role == "user" }.map { it.text })
        assertTrue("free again", vm.send("third"))
    }

    // ---- the gate, and the record the request is sealed with -----------------------------------------------------------------

    /** near.ai's record is past its age and its refetch is slow, so a send asks "still checking"; [dcap] checks the refetched one. */
    private fun TestScope.asking(wire: Wire, dcap: suspend () -> RecordDcapVerification): Triple<ChatViewModel, ConfidentialSession, CompletableDeferred<Unit>> {
        val fetchGate = CompletableDeferred<Unit>(); var fetches = 0; var dcaps = 0
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (++fetches == 1) record else { fetchGate.await(); fresh } },
            verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = { if (++dcaps == 1) bothUpToDate else dcap() },
            verifyNras = null, verifyTls = { TlsAttestation.Verified }, now = { record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1) }))
        session.verifierSettleTimeoutMs = 300
        session.refreshAttestation(); runCurrent()
        val vm = vm(wire, session = session) { near }
        vm.send("hello"); advanceTimeBy(1_000); runCurrent()
        assertTrue("precondition: the settle timeout asked", vm.state.value.hardwareConfirmRequested)
        fetchGate.complete(Unit); advanceTimeBy(1_000); runCurrent()
        assertEquals("precondition: the refetched record is in", fresh.fetchedAt, session.attestation?.fetchedAt)
        return Triple(vm, session, fetchGate)
    }

    // protects: "send anyway" is there exactly when NVIDIA is down: NVIDIA silent for 20 s holds back no record
    // and no key, the send waits its 15 s, asks, and what goes out on the answer is sealed
    @Test fun nvidiaSilentForTwentySecondsAsksAndSendAnywayGoesOutSealed() = runTest(dispatcher) {
        val wire = Wire(); val nonce = record.modelQuoteVerification!!.measurements.reportData.copyOfRange(32, 64).joinToString("") { "%02x".format(it) }
        val evidence = record.copy(nvidiaPayload = "evidence", modelNonce = nonce); val asked = ArrayList<Long>()
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" }, fetchRecord = { _, _, _, _, _ ->
                FetchLinks.current()!!.onList(listOf("evidence"), nonce); kotlinx.coroutines.delay(1_000); evidence },
            verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = { bothUpToDate }, verifyTls = { TlsAttestation.Verified }, now = { record.fetchedAt },
            verifyNras = { _, _ -> asked += testScheduler.currentTime; kotlinx.coroutines.delay(20_000); NrasVerification.Inconclusive("NVIDIA attestation service unreachable") }))
        runCurrent()   // the session starts its check itself
        val vm = vm(wire, session = session) { near }
        vm.send("hello"); advanceTimeBy(14_000); runCurrent()
        assertTrue("the record is in, and with it the key", session.attestation != null && session.canSeal)
        assertTrue("it waits", vm.state.value.isStreaming && !vm.state.value.hardwareConfirmRequested)
        advanceTimeBy(3_000); runCurrent()
        assertTrue("it asks", vm.state.value.hardwareConfirmRequested); assertEquals(0, wire.requests.size)
        assertNull("NVIDIA has still not answered", session.gpuAttestation); assertEquals("asked once, as the list landed", listOf(0L), asked)
        vm.answerStillChecking(sendIt = true); runCurrent()
        assertEquals(listOf(true), wire.requests.map { it.sealed })
        assertEquals(evidence.fetchedAt, wire.requests.single().recordAt)
    }

    /**
     * "send anyway" while the record that arrived meanwhile is still being checked: the turn asks about that one, inside the
     * answer, and the answer then took the new question off the screen. The turn waited on it until stop.
     */
    @Test fun aQuestionAskedAgainInsideItsAnswerIsOnScreen() = runTest(dispatcher) {
        val wire = Wire(); val (vm, _, _) = asking(wire) { awaitCancellation() }
        val first = vm.state.value.askSerial
        vm.answerStillChecking(sendIt = true); advanceTimeBy(60_000); runCurrent()
        assertTrue("streaming=${vm.state.value.isStreaming} sent=${wire.requests.size}", vm.state.value.hardwareConfirmRequested)
        assertTrue("a new question, for the screen to draw", vm.state.value.askSerial > first)
        assertEquals(0, wire.requests.size)
        vm.answerStillChecking(sendIt = true); runCurrent()
        assertEquals("its answer sends, once", listOf<Instant?>(fresh.fetchedAt), wire.requests.map { it.recordAt })
        assertFalse(vm.state.value.hardwareConfirmRequested)
    }

    /**
     * The refetched record's checks pass while the question is up: it goes down and nothing is sent, not even by a late "send anyway". The next
     * tap on send is sealed to that record, not to the one it replaced.
     */
    @Test fun theNextSendSealsToTheRecordTheGateWasReadOn() = runTest(dispatcher) {
        val wire = Wire(); val (vm, session, _) = asking(wire) { bothUpToDate }
        assertFalse("precondition: its checks are in", session.sendPending)
        vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertFalse(vm.state.value.hardwareConfirmRequested); assertEquals(0, wire.requests.size); assertEquals("hello", vm.state.value.returnedQuestion?.text)
        vm.send("hello"); advanceUntilIdle()
        assertEquals(listOf<Instant?>(fresh.fetchedAt), wire.requests.map { it.recordAt })
        assertTrue(wire.requests.single().sealed)
    }

    /** ...and a refetched record with no key to seal to sends nothing, whatever the replaced one had. */
    @Test fun sendAnywayWithNoKeyOnTheNewRecordSendsNothing() = runTest(dispatcher) {
        val wire = Wire(); val (vm, session, _) = asking(wire) { awaitCancellation() }
        session.attestation = fresh.copy(sealedKey = null)
        vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertEquals(0, wire.requests.size); assertFalse(vm.state.value.isStreaming)
        assertTrue("the question is kept", vm.state.value.messages.any { it.text == "hello" })
    }

    /**
     * What can land while a sealed send's rows are being written. Nothing read the gate after that write: the question left to a
     * record that had just failed, or to one already replaced. Nothing was sent, so no row stays marked sealed.
     */
    @Test fun aChangeDuringTheGateSaveSendsNothing() = runTest(dispatcher) {
        var selected = near; var key = 1; var stands = true
        val changes = mapOf<String, (ConfidentialSession) -> Unit>(
            // the rule, read at the last moment: the model, address and key of the tap, and no soft change nobody answered
            "a soft change nobody answered" to { s -> s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable"); assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy); assertFalse(s.sendPending) },
            "the place's model or address edited" to { _ -> stands = false },
            "a failed check" to { s -> s.dcapVerification = bothUpToDate.copy(model = DcapVerification.Failed("signature invalid")) },
            "a new record, its checks not in" to { s -> s.attestation = fresh; s.dcapVerification = null; s.gpuAttestation = null; s.tlsAttestation = null; s.imageProvenance = null; s.lastRequestUsedE2EE = false },
            "a record with no key" to { s -> s.attestation = record.copy(sealedKey = null) },
            "another place" to { _ -> selected = plain },
            "another key" to { _ -> key++ })
        for ((what, change) in changes) {
            selected = near; stands = true
            val dao = SlowDao().apply { gateSave = CompletableDeferred() }; val wire = Wire()
            val session = verified { selected }; val vm = vm(wire, dao, session, key = { key }, stands = { stands }) { selected }
            vm.send("hello"); runCurrent()
            assertEquals("$what: nothing leaves before the gate save", 0, wire.requests.size)
            change(session); dao.gateSave!!.complete(Unit); advanceUntilIdle()
            val s = vm.state.value
            assertEquals("$what: sent", 0, wire.requests.size)
            assertFalse(what, s.isStreaming); assertTrue("$what: refused on screen", !s.error.isNullOrBlank())
            assertEquals("$what: the question is kept", listOf("hello"), s.messages.filter { it.role == "user" }.map { it.text })
            assertTrue("$what: no row says something was sent sealed: ${dao.inner.messages}", dao.inner.messages.none { it.isE2EE } && s.messages.none { it.isE2EE })
            assertEquals("$what: stored as any unsent turn", listOf<String?>(ReplyStatus.FAILED.rawValue), dao.replies.map { it.status })
        }
    }

    // protects: a check that began after the gate let the send on has had no answer, whatever was confirmed about this record before
    @Test fun aCheckThatBeganDuringTheGateSaveIsNotCoveredByAnEarlierAnswer() = runTest(dispatcher) {
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" },
            verifyTls = { awaitCancellation() }, now = { record.fetchedAt }))
        pass(session, record); session.rememberConfirmation(pending = true)
        val dao = SlowDao().apply { gateSave = CompletableDeferred() }; val wire = Wire(); val vm = vm(wire, dao, session) { near }
        vm.send("hello"); runCurrent()
        session.verifyTls(near)
        assertTrue("precondition: pending, with an answer from before", session.sendPending && session.hasConfirmed(pending = true))
        dao.gateSave!!.complete(Unit); runCurrent()
        assertEquals(0, wire.requests.size); assertEquals(SendRefusalCopy.STILL_RUNNING, vm.state.value.error)
        session.clearDerivedState(resetCounts = true)
    }

    /** The marks come off only for the send that sent nothing: a question sealed before stays sealed, and its reply is kept. */
    @Test fun aRefusalAfterTheGateSaveKeepsAnEarlierMark() = runTest(dispatcher) {
        val dao = SlowDao(); val wire = Wire(); val session = verified(); val vm = vm(wire, dao, session) { near }
        vm.send("hello"); advanceUntilIdle()
        assertTrue("precondition: sent sealed", dao.questions.single().isE2EE)
        val replyId = dao.replies.single().id
        dao.gateSave = CompletableDeferred()
        vm.thinkHarder(replyId); if (!vm.state.value.isStreaming) vm.retryLastTurn(effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER)
        runCurrent(); assertTrue(vm.state.value.isStreaming)
        session.dcapVerification = bothUpToDate.copy(model = DcapVerification.Failed("signature invalid"))
        dao.gateSave!!.complete(Unit); advanceUntilIdle()
        assertEquals(1, wire.requests.size)
        assertTrue("the first send's mark stays", dao.questions.single().isE2EE)
        assertEquals("the refused Think Harder's row is gone, the old reply stands", listOf(replyId), dao.replies.map { it.id })
        assertEquals(listOf("hello", "an answer"), vm.state.value.messages.map { it.text })
    }

    // ---- where the request is sealed, and between the rounds of one turn (the review of 2026-12-22) ---------------------------

    private val failed get() = bothUpToDate.copy(model = DcapVerification.Failed("signature invalid"))
    private val hardMessage get() = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = null).message.substringAfter("provider. ")

    /**
     * The transport builds and seals the request on an IO thread, after the last gate was read on the main thread. A check that
     * fails or a record that arrives in those milliseconds left word nowhere, and the request went. Nothing was sent, so no row
     * says sealed; a turn whose place only stopped being selected... is refused the same way.
     */
    @Test fun aChangeWhileTheRequestIsSealedSendsNothing() = runTest(dispatcher) {
        val changes = mapOf<String, (ConfidentialSession) -> Unit>(
            "a failed check" to { s -> s.dcapVerification = failed },
            "a new record, its checks not in" to { s -> s.attestation = fresh; s.dcapVerification = null; s.gpuAttestation = null; s.tlsAttestation = null; s.imageProvenance = null; s.lastRequestUsedE2EE = false },
            "a record with no key" to { s -> s.attestation = record.copy(sealedKey = null) })
        for ((what, change) in changes) {
            val dao = SlowDao(); val wire = Wire(); val session = verified(); val vm = vm(wire, dao, session) { near }
            wire.whileSealing = { change(session) }
            vm.send("hello"); advanceUntilIdle()
            val s = vm.state.value
            assertEquals("$what: sent", 0, wire.requests.size)
            assertFalse(what, s.isStreaming); assertTrue("$what: refused on screen", !s.error.isNullOrBlank())
            assertEquals("$what: the question is kept", listOf("hello"), s.messages.filter { it.role == "user" }.map { it.text })
            assertTrue("$what: no row says something was sent sealed: ${dao.inner.messages}", dao.inner.messages.none { it.isE2EE } && s.messages.none { it.isE2EE })
            assertEquals("$what: stored as any unsent turn", listOf<String?>(ReplyStatus.FAILED.rawValue), dao.replies.map { it.status })
        }
    }

    /**
     * protects: the last look before the first byte is the whole gate (2026-12-24). A request waits up to 15 s for its connection. A check that became "couldn't confirm" in
     * that time, or a record that passed its hour with nothing else changing, left no word for the transport, and the message went.
     */
    @Test fun aChangeWhileTheRequestConnectsSendsNothing() = runTest(dispatcher) {
        for (what in listOf("nothing", "a failed check", "a soft change", "its hour", "a new record", "the place edited")) {
            val clocks = Clocks(); val dao = SlowDao(); val wire = Wire(); var stands = true
            val session = verifiedOn(clocks); clocks.wallS = limit - 60; clocks.bootS = limit - 60
            val vm = vm(wire, dao, session, stands = { stands }) { near }
            wire.whileConnecting = { when (what) {
                "a failed check" -> session.dcapVerification = failed
                "a soft change" -> session.gpuAttestation = NrasVerification.Inconclusive("couldn't reach nvidia")
                "its hour" -> { clocks.wallS = limit + 60; clocks.bootS = limit + 60 }
                "a new record" -> session.attestation = fresh
                "the place edited" -> stands = false
            } }
            vm.send("hello"); advanceUntilIdle()
            val s = vm.state.value
            if (what == "nothing") { assertEquals("precondition: it goes", 1, wire.requests.size); assertNull(s.error); continue }
            assertEquals("$what: sent", 0, wire.requests.size)
            assertTrue("$what: refused on screen", !s.isStreaming && !s.error.isNullOrBlank())
            assertEquals("$what: the question is kept", listOf("hello"), s.messages.filter { it.role == "user" }.map { it.text })
            assertTrue("$what: no row says something was sent sealed", dao.inner.messages.none { it.isE2EE } && s.messages.none { it.isE2EE })
            if (what == "its hour") assertEquals("the stale record is asked for again, once", 1, clocks.refetches)
        }
    }

    /**
     * After a tool, the follow-up request reads the gate again: a hard failure of near.ai's checks since the turn began stops the
     * turn there. No further request leaves, the text so far stays, the hard block's message shows, and what was sent sealed stays
     * marked. It used to go on to the host that had just failed.
     */
    @Test fun aHardFailureBetweenTwoRoundsStopsTheTurn() = runTest(dispatcher) {
        // landing as the first reply ends (read by the turn before its next request), or while that request is being sealed (the word left for the IO thread)
        for (lands in listOf("after the reply", "while the follow-up is sealed")) {
            val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }; val session = verified(); val vm = vm(wire, dao, session) { near }
            // the turn reads it itself before its next request, whatever the transport; the word left on the context is for the IO thread
            if (lands == "after the reply") { wire.readsTheSeal = false; wire.afterReply = { n -> if (n == 1) session.dcapVerification = failed } }
            else wire.whileSealing = { n -> if (n == 2) session.dcapVerification = failed }
            vm.send("hello"); advanceUntilIdle()
            val s = vm.state.value
            assertEquals("$lands: no further request", 1, wire.requests.size)
            assertFalse(lands, s.isStreaming)
            assertTrue("$lands: the hard block's own message, never 'nothing was sent': ${s.error}", s.error.orEmpty().endsWith(hardMessage) && "nothing was sent" !in s.error.orEmpty())
            assertEquals("$lands: the text so far stays", listOf("hello", "part 1. "), s.messages.map { it.text })
            assertEquals("$lands: stored as cut short, with its text", listOf(ReplyStatus.CUT_OFF.rawValue to "part 1. "), dao.replies.map { it.status to it.content })
            assertTrue("$lands: what left sealed stays marked", dao.questions.single().isE2EE && dao.replies.single().isE2EE)
        }
    }

    /** ...and nothing else does: a check still running, a soft state, or another place picked meanwhile leave a running turn to finish at its own place. */
    @Test fun aPendingOrSoftStateBetweenTwoRoundsDoesNotStopTheTurn() = runTest(dispatcher) {
        var selected = near
        val changes = mapOf<String, (ConfidentialSession) -> Unit>(
            "a check with no answer yet" to { s -> s.tlsAttestation = null },
            "a check that could not finish" to { s -> s.gpuAttestation = null },
            "another place" to { _ -> selected = plain })
        for ((what, change) in changes) for (lands in listOf("after the reply", "while the follow-up is sealed", "while it connects")) {
            selected = near
            val wire = Wire().apply { toolRounds = 1 }; val session = verified { selected }; val vm = vm(wire, session = session) { selected }
            var hard = false   // read as it lands: the fake wire's reply is booked as unsealed when the turn ends
            val land = { change(session); hard = session.degradeIsHardFailure }
            if (lands == "after the reply") wire.afterReply = { n -> if (n == 1) land() } else if (lands == "while it connects") wire.whileConnecting = { n -> if (n == 2) land() } else wire.whileSealing = { n -> if (n == 2) land() }
            vm.send("hello"); advanceUntilIdle()
            assertFalse("precondition: $what is not a hard failure", hard)
            assertEquals("$what, $lands: the turn's own place and record, both requests", listOf(near.id to record.fetchedAt, near.id to record.fetchedAt), wire.requests.map { it.place.id to it.recordAt })
            assertEquals("$what, $lands", "part 1. an answer", vm.state.value.messages.last().text)
            assertNull("$what, $lands", vm.state.value.error)
        }
    }

    // ---- the record's age, the record's identity, and a refused key or pin (docs/SDK_ADOPTION.md section 4) ----------

    /** A verified session whose wall clock and boot clock the test moves. */
    private class Clocks { var wallS = 0L; var bootS = 0L; var refetches = 0 }
    /** ...holding [record], passed; every fetch after that brings [next], checked by [dcap]. */
    private fun TestScope.verifiedOn(clocks: Clocks = Clocks(), next: suspend () -> AttestationRecord = { awaitCancellation() },
                                     dcap: suspend () -> RecordDcapVerification = { bothUpToDate }): ConfidentialSession {
        var held = false
        val s = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (!held) record else { clocks.refetches++; next() } }, verifyManifests = null, fetchModelLayerManifest = null,
            verifyDcap = { if (!held) bothUpToDate else dcap() }, verifyNras = null, verifyTls = { TlsAttestation.Verified },
            now = { record.fetchedAt.plusSeconds(clocks.wallS) }, bootClockMs = { clocks.bootS * 1000 }))
        s.verifierSettleTimeoutMs = 1_000
        s.refreshAttestation(); runCurrent()
        assertTrue("precondition: a passing record, nothing pending", s.attestation === record && s.sendPolicy == TrustSendPolicy.ALLOW && !s.sendPending)
        held = true
        return s
    }
    private fun pass(s: ConfidentialSession, r: AttestationRecord) {
        s.attestation = r; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        s.dcapVerification = bothUpToDate; s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
    }
    /** A re-verify whose fetch has just brought [next]: it is the session's record, its checks begun. */
    private suspend fun replacedBy(s: ConfidentialSession, next: AttestationRecord) {
        s.reverify()
        repeat(100) { if (s.attestation !== next) kotlinx.coroutines.yield() }
        assertTrue("precondition: replaced", s.attestation === next)
    }
    private val limit = ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS

    /**
     * N1. The gate was passed with a record inside its age, and the record passed it while the rows were being written: nothing is sent,
     * the marks come off, and the stale record is asked for again. On either clock: a wall clock set back does not make it young.
     */
    @Test fun aRecordThatPassesItsAgeDuringTheGateSaveSendsNothing() = runTest(dispatcher) {
        for (clock in listOf("wall", "boot, the wall clock set back")) {
            val clocks = Clocks()
            val dao = SlowDao().apply { gateSave = CompletableDeferred() }; val wire = Wire()
            val session = verifiedOn(clocks)
            clocks.wallS = limit - 60; clocks.bootS = limit - 60
            val vm = vm(wire, dao, session) { near }
            vm.send("hello"); runCurrent()
            assertEquals("$clock: precondition: waiting for the gate save", 0, clocks.refetches)
            clocks.bootS = limit + 60
            clocks.wallS = if (clock == "wall") limit + 60 else -3_600
            dao.gateSave!!.complete(Unit); advanceUntilIdle()
            assertEquals("$clock: sent", 0, wire.requests.size)
            assertEquals("$clock: the stale record is asked for again, once", 1, clocks.refetches)
            val s = vm.state.value
            assertFalse(clock, s.isStreaming); assertTrue("$clock: refused on screen", !s.error.isNullOrBlank())
            assertEquals("$clock: the question is kept", listOf("hello"), s.messages.filter { it.role == "user" }.map { it.text })
            assertTrue("$clock: no row says something was sent sealed", dao.inner.messages.none { it.isE2EE } && s.messages.none { it.isE2EE })
        }
    }

    // protects: a check counts for one hour, also when the phone sleeps while a send waits for near.ai's checks
    @Test fun aSleepPastTheHourWhileTheSendWaitsForTheChecksSendsNothing() = runTest(dispatcher) {
        for ((sleptS, sent) in listOf(60L to 1, limit + 60 to 0)) {
            val checks = CompletableDeferred<Unit>(); var slept = 0L; var askedAgain = 0
            val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
                fetchRecord = { _, _, _, _, _ -> if (slept == 0L) record else { askedAgain++; awaitCancellation() } }, verifyManifests = null, fetchModelLayerManifest = null,
                verifyDcap = { checks.await(); bothUpToDate }, verifyNras = null, verifyTls = { TlsAttestation.Verified },
                now = { record.fetchedAt.plusSeconds(slept) }, bootClockMs = { slept * 1000 }))
            session.refreshAttestation(); runCurrent()
            val wire = Wire(); val vm = vm(wire, session = session) { near }
            vm.send("hello"); advanceTimeBy(1_000); runCurrent()
            assertTrue("precondition: it waits for the checks", vm.state.value.isStreaming && session.sendPending)
            slept = sleptS; checks.complete(Unit); advanceTimeBy(5_000); runCurrent()
            assertEquals("asleep for $sleptS s", sent, wire.requests.size)
            assertEquals("asleep for $sleptS s: a new check is asked for", 1 - sent, askedAgain)
            assertEquals("asleep for $sleptS s: said on screen", sent == 0, !vm.state.value.error.isNullOrBlank())
        }
    }

    /** N1 between rounds: the follow-up request of a turn is not sealed to a record that passed its age meanwhile. The text so far stays. */
    @Test fun aRecordThatPassesItsAgeBetweenTwoRoundsEndsTheTurn() = runTest(dispatcher) {
        val clocks = Clocks(); val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }
        val session = verifiedOn(clocks); val vm = vm(wire, dao, session) { near }
        wire.afterReply = { n -> if (n == 1) { clocks.wallS = limit + 60; clocks.bootS = limit + 60 } }
        vm.send("hello"); advanceUntilIdle()
        stoppedAfterOne("the record's age", vm, dao, wire)
    }

    private fun stoppedAfterOne(what: String, vm: ChatViewModel, dao: SlowDao, wire: Wire) {
        val s = vm.state.value
        assertEquals("$what: no further request", 1, wire.requests.size)
        assertFalse(what, s.isStreaming)
        assertTrue("$what: said on screen, and never 'nothing was sent': ${s.error}", !s.error.isNullOrBlank() && "nothing" !in s.error.orEmpty())
        assertEquals("$what: the text so far stays", listOf("hello", "part 1. "), s.messages.map { it.text })
        assertEquals("$what: stored as cut short, with its text", listOf(ReplyStatus.CUT_OFF.rawValue to "part 1. "), dao.replies.map { it.status to it.content })
        assertTrue("$what: what left sealed stays marked", dao.questions.single().isE2EE && dao.replies.single().isE2EE)
    }

    /**
     * protects: a message goes out under the record it was marked and answered under. A record that lands during the gate save, passing or not, is
     * another one: nothing is sent, and the retry reads it from the start. The record that was there all along is the one the request is sealed with.
     */
    @Test fun aRecordThatLandsDuringTheGateSaveSendsNothing() = runTest(dispatcher) {
        for (lands in listOf(true, false)) {
            val dao = SlowDao().apply { gateSave = CompletableDeferred() }; val wire = Wire(); val session = verified(); val vm = vm(wire, dao, session) { near }
            val before = session.attestation
            vm.send("hello"); runCurrent()
            if (lands) pass(session, rotated)
            dao.gateSave!!.complete(Unit); advanceUntilIdle()
            if (!lands) { assertTrue("prepared with that record itself", wire.requests.single().record === before); continue }
            assertEquals("sent under a record nobody asked about", 0, wire.requests.size)
            assertTrue("refused on screen", !vm.state.value.error.isNullOrBlank())
            assertTrue("no row says something was sent sealed", dao.inner.messages.none { it.isE2EE } && vm.state.value.messages.none { it.isE2EE })
            dao.gateSave = null; vm.retryLastTurn(); advanceUntilIdle()
            assertTrue("the retry goes out under the new one", wire.requests.single().record === rotated)
        }
    }

    /** near.ai's next record. Its key is the preview's (another would not be the one its quote binds); which record was sealed with is what is asserted. */
    private val rotated = record.copy(gpuNonce = "rotated", fetchedAt = record.fetchedAt.plusSeconds(30))

    /** N2. A passing record that replaced the turn's between two rounds is the one the next round is sealed to; never the old key. */
    @Test fun aNewRecordBetweenRoundsNeverSealsToTheOldKey() = runTest(dispatcher) {
        for (checks in listOf("in", "in a moment later")) {
            val wire = Wire().apply { toolRounds = 2 }
            val session = verifiedOn(next = { rotated }, dcap = { if (checks != "in") kotlinx.coroutines.delay(500); bothUpToDate })
            val vm = vm(wire, session = session) { near }
            wire.afterReply = { n -> if (n == 1) replacedBy(session, rotated) }
            vm.send("hello"); advanceUntilIdle()
            assertEquals("checks $checks: every request", 3, wire.requests.size)
            assertTrue("checks $checks", wire.requests[0].record === record && wire.requests[1].record === rotated && wire.requests[2].record === rotated)
            assertTrue(wire.requests.all { it.sealed })
            assertEquals("part 1. part 2. an answer", vm.state.value.messages.last().text)
            assertNull(vm.state.value.error)
        }
    }

    /** N2: a record whose checks never come is not sealed to, nor is the one it replaced: the turn waits as a send does, then ends. */
    @Test fun aNewRecordStillBeingCheckedBetweenRoundsEndsTheTurn() = runTest(dispatcher) {
        val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }
        val session = verifiedOn(next = { rotated }, dcap = { awaitCancellation() }); val vm = vm(wire, dao, session) { near }
        wire.afterReply = { n -> if (n == 1) replacedBy(session, rotated) }
        vm.send("hello"); advanceTimeBy(5_000); runCurrent()
        stoppedAfterOne("its checks never in", vm, dao, wire)
    }

    /** N2, the rest: a record that replaced the turn's and does not let a send through without asking ends the turn. */
    @Test fun aNewRecordThatDoesNotPassBetweenRoundsEndsTheTurn() = runTest(dispatcher) {
        val changes = mapOf<String, (ConfidentialSession) -> Unit>(
            "a check that asks" to { s -> pass(s, rotated); s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable") },
            "no key" to { s -> pass(s, rotated.copy(sealedKey = null)) },
            "no record" to { s -> s.attestation = null })
        for ((what, change) in changes) for (lands in listOf("after the reply", "while the follow-up is sealed")) {
            val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }; val session = verified(); val vm = vm(wire, dao, session) { near }
            if (lands == "after the reply") { wire.readsTheSeal = false; wire.afterReply = { n -> if (n == 1) change(session) } }
            else wire.whileSealing = { n -> if (n == 2) change(session) }
            vm.send("hello"); advanceUntilIdle()
            stoppedAfterOne("$what, $lands", vm, dao, wire)
        }
    }

    /** N3. near.ai rejected the key, or a send refused the record's gateway pin, since the turn began: no further request of the turn leaves. */
    @Test fun aRefusedKeyOrPinBetweenRoundsEndsTheTurn() = runTest(dispatcher) {
        val changes = mapOf<String, (ConfidentialSession) -> Unit>(
            "the key" to { s -> s.attestationKeyRejected = true },
            "the pin" to { s -> s.gatewayPinRefused(near, requestBytesWritten = true) })
        for ((what, change) in changes) {
            val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }; val session = verified(); val vm = vm(wire, dao, session) { near }
            wire.afterReply = { n -> if (n == 1) change(session) }
            vm.send("hello"); advanceUntilIdle()
            stoppedAfterOne(what, vm, dao, wire)
        }
    }

    /** "send anyway" answered about a record past its age whose refetch is still out covers that record's later rounds too: asked, not refused again. */
    @Test fun anAgeAnsweredAtTheAskDoesNotEndTheTurn() = runTest(dispatcher) {
        var held = false; var late = 0L
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (!held) record else awaitCancellation() }, verifyManifests = null, fetchModelLayerManifest = null,
            verifyDcap = { bothUpToDate }, verifyNras = null, verifyTls = { TlsAttestation.Verified }, now = { record.fetchedAt.plusSeconds(late) }))
        session.verifierSettleTimeoutMs = 300
        session.refreshAttestation(); runCurrent()
        held = true; late = limit + 1
        val wire = Wire().apply { toolRounds = 1 }; val vm = vm(wire, session = session) { near }
        vm.send("hello"); advanceTimeBy(1_000); runCurrent()
        assertTrue("precondition: asked", vm.state.value.hardwareConfirmRequested)
        vm.answerStillChecking(sendIt = true); advanceTimeBy(5_000); runCurrent()
        assertEquals(listOf<Instant?>(record.fetchedAt, record.fetchedAt), wire.requests.map { it.recordAt })
    }

    /** protects: the same hour. The answer about the old record's age is not one about the record whose refetch lands during the gate save: nothing is sent, in its hour or past it. */
    @Test fun anAgeAnsweredDoesNotCoverTheRecordThatLandsDuringTheGateSave() = runTest(dispatcher) {
        for (past in listOf(false, true)) {
            var held = false; var late = 0L; val refetch = CompletableDeferred<AttestationRecord>()
            val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
                fetchRecord = { _, _, _, _, _ -> if (!held) record else refetch.await() }, verifyManifests = null, fetchModelLayerManifest = null,
                verifyDcap = { bothUpToDate }, verifyNras = null, verifyTls = { TlsAttestation.Verified }, now = { record.fetchedAt.plusSeconds(late) }))
            session.verifierSettleTimeoutMs = 300
            session.refreshAttestation(); runCurrent()
            held = true; late = limit + 1
            val dao = SlowDao().apply { gateSave = CompletableDeferred() }; val wire = Wire()
            val vm = vm(wire, dao, session) { near }
            vm.send("hello"); advanceTimeBy(1_000); runCurrent()
            assertTrue("precondition: asked about the old record", vm.state.value.hardwareConfirmRequested && session.attestation === record)
            vm.answerStillChecking(sendIt = true); runCurrent()
            assertEquals("precondition: waiting for the gate save", 0, wire.requests.size)
            refetch.complete(fresh); runCurrent()
            assertTrue("precondition: the refetch landed", session.attestation === fresh)
            pass(session, fresh)
            if (past) late = 3 * limit
            dao.gateSave!!.complete(Unit); advanceTimeBy(5_000); runCurrent()
            assertEquals("sent, past its hour: $past", 0, wire.requests.size)
        }
    }

    /**
     * protects: a check counts for one hour; past it a message is sealed to the old record only when the person said "send anyway" to that (the
     * iPhone's security review, 2026-12-23). The answer to the fresh record's still-checking ask covered the send an hour later, to the expired one.
     */
    @Test fun aSendAnywayGivenToAFreshRecordDoesNotCoverTheSendAnHourLater() = runTest(dispatcher) {
        var late = 0L; var held = false
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (!held) record else awaitCancellation() }, verifyManifests = null, fetchModelLayerManifest = null,
            verifyDcap = { awaitCancellation() }, verifyNras = null, verifyTls = { TlsAttestation.Verified }, now = { record.fetchedAt.plusSeconds(late) }))
        session.verifierSettleTimeoutMs = 300
        session.refreshAttestation(); runCurrent(); held = true
        val wire = Wire(); val vm = vm(wire, session = session) { near }
        vm.send("hello"); advanceTimeBy(1_000); runCurrent()
        assertTrue("precondition: asked, about a record in its hour", vm.state.value.hardwareConfirmRequested && !session.heldRecordExpired)
        vm.answerStillChecking(sendIt = true); advanceTimeBy(1_000); runCurrent()
        assertEquals("precondition: its answer sent", 1, wire.requests.size)
        session.lastRequestUsedE2EE = true   // the fake wire reports nothing about its seal
        vm.send("another, soon after"); advanceTimeBy(1_000); runCurrent()
        assertEquals("one answer covers the record while it counts", 2, wire.requests.size)
        session.lastRequestUsedE2EE = true; late = limit + 1
        vm.send("an hour later"); advanceTimeBy(1_000); runCurrent()
        assertEquals("sealed to the expired record, unasked", 2, wire.requests.size)
        assertTrue("it asks", vm.state.value.hardwareConfirmRequested)
        vm.answerStillChecking(sendIt = false); runCurrent()
    }

    /** protects: the same hour, for a turn whose place is no longer the one picked: another place's session says nothing about it, its own record's age still counts. */
    @Test fun aTurnOffTheSessionStillReadsItsOwnRecordsHour() = runTest(dispatcher) {
        var late = 0L; var selected = near
        val session = session({ selected }, ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt.plusSeconds(late) }))
        pass(session, record)
        val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }; val vm = vm(wire, dao, session) { selected }
        wire.afterReply = { n -> if (n == 1) { selected = plain; late = limit + 60 } }
        vm.send("hello"); advanceUntilIdle()
        stoppedAfterOne("off the session, past its hour", vm, dao, wire)
    }

    /** protects: nothing is sent after stop. A turn's gate waits (a refetch, the checks settling), and a stop given meanwhile ends the turn there. */
    @Test fun aStopWhileTheGateWaitsSendsNothing() = runTest(dispatcher) {
        // before the first request
        val checks = CompletableDeferred<Unit>()
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" }, fetchRecord = { _, _, _, _, _ -> record },
            verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = { checks.await(); bothUpToDate }, verifyNras = null, verifyTls = { TlsAttestation.Verified }, now = { record.fetchedAt }))
        session.refreshAttestation(); runCurrent()
        val first = Wire(); val vm = vm(first, session = session) { near }
        vm.send("hello"); advanceTimeBy(1_000); runCurrent()
        assertTrue("precondition: it waits for the checks", vm.state.value.isStreaming && session.sendPending)
        vm.stop(); checks.complete(Unit); advanceTimeBy(60_000); runCurrent()
        assertFalse("precondition: the checks came in", session.sendPending)
        assertEquals("before the first request", 0, first.requests.size)
        // between two rounds, while the record that replaced the turn's is checked
        val later = CompletableDeferred<Unit>(); val wire = Wire().apply { toolRounds = 1 }
        val replaced = verifiedOn(next = { rotated }, dcap = { later.await(); bothUpToDate }).also { it.verifierSettleTimeoutMs = 15_000 }
        val two = vm(wire, session = replaced) { near }
        wire.afterReply = { n -> if (n == 1) replacedBy(replaced, rotated) }
        two.send("hello"); advanceTimeBy(1_000); runCurrent()
        assertTrue("precondition: the next round waits", two.state.value.isStreaming && replaced.sendPending && wire.requests.size == 1)
        two.stop(); later.complete(Unit); advanceTimeBy(60_000); runCurrent()
        assertEquals("between two rounds", 1, wire.requests.size)
    }

    /** A place deleted or edited in a form while a send waits is not the place that was tapped for, selected or not. */
    @Test fun aSendWhosePlaceWasEditedOrDeletedMeanwhileSendsNothing() = runTest(dispatcher) {
        // in the stop window
        var stands = true
        val hold = CompletableDeferred<Unit>(); val wire = Wire(hold); val vm = vm(wire, stands = { stands }) { plain }
        vm.send("first"); vm.stop()
        assertTrue(vm.send("second", images = listOf(photo)))
        stands = false
        hold.complete(Unit); advanceUntilIdle()
        assertEquals(1, wire.requests.size)
        assertEquals("back in the composer, photo and all", ReturnedQuestion("second", listOf(photo)), vm.state.value.returnedQuestion)
        // ...and under a home server's first-send probe
        stands = true
        val probe = CompletableDeferred<Unit>(); val wire2 = Wire(); val vm2 = vm(wire2, stands = { stands }, beforeSend = { probe.await() }) { plain }
        vm2.send("hello"); runCurrent()
        stands = false; probe.complete(Unit); advanceUntilIdle()
        assertEquals(0, wire2.requests.size)
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm2.state.value.error)
        assertEquals("the question is kept", listOf("hello"), vm2.state.value.messages.map { it.text })
    }

    // protects: a deleted or edited place gets nothing more (send faults, 2026-12-22): a turn's follow-up after a web search went to the address
    // and with the key it was tapped with, though the place had been deleted, moved or given another key meanwhile
    @Test fun aPlaceDeletedOrEditedBetweenTwoRoundsEndsTheTurn() = runTest(dispatcher) {
        for (place in listOf(plain, near)) for (what in listOf("deleted or moved", "another key")) {
            var stands = true; var key = 1
            val dao = SlowDao(); val wire = Wire().apply { toolRounds = 1 }; val session = if (place === near) verified() else null
            val vm = vm(wire, dao, session, key = { key }, stands = { stands }) { place }
            wire.afterReply = { n -> if (n == 1) { if (what == "another key") key = 2 else stands = false } }
            vm.send("hello"); advanceUntilIdle()
            val s = vm.state.value; val case = "${place.name}, $what"
            assertEquals("$case: no further request", 1, wire.requests.size)
            assertEquals("$case: said, and never 'nothing was sent'", ReplyMarkerCopy.CUT_SHORT, s.error)
            assertEquals("$case: the text so far stays", listOf("hello", "part 1. "), s.messages.map { it.text })
            assertEquals(case, listOf<String?>(ReplyStatus.CUT_OFF.rawValue), dao.replies.map { it.status })
        }
    }

    /**
     * A retry refused because its tap no longer stands keeps the reply it would have replaced. The home server's probe (up to 2 s)
     * ran after the retry had deleted that reply from the store, so a key changed under it lost the reply for a retry that sent nothing.
     */
    @Test fun aRetryRefusedUnderTheFirstSendProbeKeepsItsReply() = runTest(dispatcher) {
        var key = 1; var probe: CompletableDeferred<Unit>? = null
        val dao = SlowDao(); val wire = Wire(); val vm = vm(wire, dao, key = { key }, beforeSend = { probe?.await() }) { plain }
        vm.send("hello"); advanceUntilIdle()
        val reply = dao.replies.single()
        probe = CompletableDeferred()
        vm.retryLastTurn(); runCurrent()
        key = 2; probe.complete(Unit); advanceUntilIdle()
        assertEquals("nothing more was sent", 1, wire.requests.size)
        assertEquals("the chat as it was", listOf("hello", "an answer"), vm.state.value.messages.map { it.text })
        assertEquals("and the store", listOf(reply.id to "an answer"), dao.replies.map { it.id to it.content })
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
    }

    private class HeldKey : HeldSendMachine.Storage { var v: String? = null; override fun read() = v; override fun write(json: String?): Boolean { v = json; return true } }

    /**
     * protects: a question that may not leave the phone never does (the send-path security review, 2026-12-23; iOS port pending (1.2.2)). Which
     * questions those are can stop being readable while a retry waits: for a stopped reply to wind down, for the home server's probe, for
     * the answer to near.ai's ask. The question asked again may be one of them, so nothing is sent; and nothing is deleted, whatever its
     * last reply was, for the row it would be saved into again carries no mark.
     */
    @Test fun aRetryWhoseHeldStateCantBeReadAfterItsWaitSendsAndDeletesNothing() = runTest(dispatcher) {
        fun row(id: String, role: String, text: String, at: Long, status: String? = null) = MessageEntity(id = id, threadId = "t", role = role, content = text, timestamp = at, status = status)
        val retries = mapOf<String, (ChatViewModel) -> Unit>("an older question" to { vm -> vm.retryQuestion(vm.state.value.messages.first { it.text == "older" }.id) }, "the last question" to { it.retryLastTurn() },
            "think harder" to { it.retryLastTurn(effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER) })
        for (wait in listOf("the stop window", "the probe", "the ask")) for ((name, retry) in retries) for (status in listOf(ReplyStatus.COMPLETE, ReplyStatus.CUT_OFF, ReplyStatus.FAILED)) for (goesBad in listOf(true, false)) {
            val what = "$wait, $name, a ${status.rawValue} reply, goesBad=$goesBad"
            val key = HeldKey(); val wire: Wire; val dao = SlowDao(); val vm: ChatViewModel; var expected = 0
            val text = if (status == ReplyStatus.FAILED) "" else "its answer"
            dao.inner.messages += listOf(row("m-1", "user", "older", 1), row("a-1", "assistant", text, 2, status.rawValue), row("m-3", "user", "last", 3), row("a-3", "assistant", text, 4, status.rawValue))
            val chat = dao.inner.messages.sortedBy { it.timestamp }
            val release: () -> Unit
            when (wait) {
                "the probe" -> { val probe = CompletableDeferred<Unit>(); wire = Wire(); vm = vm(wire, dao, held = HeldSendMachine(key), beforeSend = { probe.await() }) { plain }; vm.restore(chat); retry(vm); release = { probe.complete(Unit) } }
                "the stop window" -> { val hold = CompletableDeferred<Unit>(); wire = Wire(hold); vm = vm(wire, dao, held = HeldSendMachine(key)) { plain }; vm.restore(chat)
                    // a turn that was stopped, its read still out; the retry waits for it
                    retry(vm); runCurrent(); vm.stop(); runCurrent(); expected = wire.requests.size; assertEquals("$what: precondition", 1, expected); retry(vm); release = { hold.complete(Unit) } }
                else -> { val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" }, fetchRecord = { _, _, _, _, _ -> fresh }, verifyManifests = null,
                        fetchModelLayerManifest = null, verifyDcap = { awaitCancellation() }, verifyNras = null, verifyTls = { TlsAttestation.Verified }, now = { fresh.fetchedAt }))
                    session.verifierSettleTimeoutMs = 300; session.refreshAttestation(); runCurrent()
                    wire = Wire(); vm = vm(wire, dao, session, held = HeldSendMachine(key)) { near }; vm.restore(chat); retry(vm); advanceTimeBy(1_000); runCurrent()
                    assertTrue("$what: precondition: it asks", vm.state.value.hardwareConfirmRequested); release = { vm.answerStillChecking(sendIt = true) } }
            }
            runCurrent()
            val stored = dao.inner.messages.toSet(); val shown = vm.state.value.messages.filter { !it.streaming }.map { it.text }
            if (goesBad) key.v = "{not json"
            release(); advanceTimeBy(5_000); runCurrent()
            if (!goesBad) { assertEquals("$what: the control sends", expected + 1, wire.requests.size); continue }
            assertEquals("$what: it was sent", expected, wire.requests.size); assertFalse(what, vm.state.value.isStreaming)
            assertEquals("$what: the store changed", stored.sortedBy { it.id }, dao.inner.messages.sortedBy { it.id })
            if (wait != "the stop window") assertEquals("$what: the chat changed ($shown)", chat.map { it.id to it.content }, vm.state.value.messages.map { it.id to it.text })
            assertEquals(what, HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        }
    }

    /**
     * After a hard break nothing is sent automatically: also a hard failure that came and went while "retry check" waited.
     * Only the end of the wait was read, so a second fetch that replaced the failed record read as clean, and the draft went. The chat is green by then, so
     * nothing is asked either (2026-12-24): the draft waits for its next tap.
     */
    @Test fun aHardFailureThatCameAndWentDuringAReverifySendsNothing() = runTest(dispatcher) {
        for (transient in listOf(false, true)) {
            val fetchGate = CompletableDeferred<Unit>(); var fetches = 0
            val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
                fetchRecord = { _, _, _, _, _ -> if (++fetches == 1) record else { fetchGate.await(); fresh } },
                verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = { bothUpToDate }, verifyNras = null, verifyTls = { TlsAttestation.Verified },
                now = { record.fetchedAt }))
            session.refreshAttestation(); advanceTimeBy(1_000); runCurrent()
            val vm = vm(Wire(), session = session) { near }
            val captured = vm.reverifyCapture()
            session.retryVerification()
            var after: ChatViewModel.AfterReverify? = null; var ended = false
            launch { after = vm.afterReverify(wasHardBlock = false, captured = captured); ended = true }
            runCurrent()
            assertFalse("precondition: near.ai has not answered", ended)
            if (transient) {
                session.dcapVerification = failed
                assertTrue("precondition: a hard failure", session.degradeIsHardFailure)
                runCurrent()
                session.dcapVerification = bothUpToDate
            }
            fetchGate.complete(Unit); advanceTimeBy(2_000); runCurrent()
            assertFalse("precondition: clean at the end", session.degradeIsHardFailure || session.sendPolicy == TrustSendPolicy.BLOCK)
            assertTrue(ended)
            if (transient) assertNull(after)
            else assertTrue("precondition: without it the end is not forced to an ask by this rule: $after", after != null)
        }
    }

    /** ...and "retry check" tapped on an alert drawn before a hard verdict landed is a tap on a hard block. */
    @Test fun aReverifyTappedAsAHardVerdictLandsIsATapOnABlock() = runTest(dispatcher) {
        val session = verified(); val vm = vm(Wire(), session = session) { near }
        assertFalse(vm.reverifyTappedOnABlock(drawnBlocked = false))
        session.dcapVerification = failed
        assertTrue("the alert on screen was drawn before it", vm.reverifyTappedOnABlock(drawnBlocked = false))
    }

    // ---- the store, and the photos -------------------------------------------------------------------------------------------

    /** A plain send's request leaves only once its question, photos included, is stored: a kill after it lost a question that was sent. */
    @Test fun aPlainSendWaitsUntilItsQuestionIsStored() = runTest(dispatcher) {
        val dao = SlowDao().apply { question = CompletableDeferred() }; val wire = Wire()
        val vm = vm(wire, dao, files = AttachmentFiles(tmp.newFolder())) { plain }
        wire.asItLeaves = { assertEquals("stored as it left", listOf("hello"), dao.questions.map { it.content }); assertEquals(1, dao.inner.attachments.size) }
        vm.send("hello", images = listOf(photo)); runCurrent()
        assertEquals(0, wire.requests.size)
        dao.question!!.complete(Unit); advanceUntilIdle()
        assertEquals(1, wire.requests.size); assertNull(vm.state.value.error)
    }

    /** A store that refuses every write: nothing is sent, the question stays with its retry (no crash takes the screen), and once there is room it goes, whole. */
    @Test fun aQuestionThatCantBeStoredIsNotSent() = runTest(dispatcher) {
        for (place in listOf(plain, near)) {
            val dao = SlowDao().apply { broken = true }; val wire = Wire()
            val vm = vm(wire, dao, if (place == near) verified() else null, files = AttachmentFiles(tmp.newFolder())) { place }
            vm.send("hello", images = listOf(photo)); advanceUntilIdle()
            assertEquals(0, wire.requests.size)
            assertEquals(GATE_SAVE_FAILED, vm.state.value.error)
            assertEquals(listOf("hello"), vm.state.value.messages.map { it.text })
            dao.broken = false
            vm.retryLastTurn(); advanceUntilIdle()
            assertEquals(listOf(1), wire.requests.map { it.images })
            assertEquals("one question, with its photo", listOf(1), dao.questions.map { q -> dao.inner.attachments.count { it.messageId == q.id } })
        }
    }

    /** Asked again before its photo is on the disk: the photo in memory goes with it. The empty path read as no photo, and the text went alone. */
    @Test fun aRetryBeforeItsPhotoIsStoredSendsThePhoto() = runTest(dispatcher) {
        val dao = SlowDao().apply { question = CompletableDeferred() }; val wire = Wire()
        val vm = vm(wire, dao, files = AttachmentFiles(tmp.newFolder())) { plain }
        vm.send("look at this", images = listOf(photo)); vm.stop(); runCurrent()
        assertEquals("precondition: stopped before its photo was stored", 0, wire.requests.size)
        vm.retryLastTurn(); dao.question!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(1), wire.requests.map { it.images })
        val question = vm.state.value.messages.single { it.role == "user" }
        assertEquals("one question stored, with its photo", listOf(question.id), dao.inner.attachments.map { it.messageId })
        assertTrue(question.images.single().path.isNotEmpty())
    }

    /** The 15 s wait for near.ai's key is elapsed time: a clock set back during it made the send wait for as long as the fetch ran. */
    @Test fun aClockSetBackDoesNotLengthenTheKeyWait() = runTest(dispatcher) {
        var clock = record.fetchedAt
        val session = session({ near }, ConfidentialSession.Services(tierDeadlineMs = null, directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> awaitCancellation() }, verifyManifests = null, fetchModelLayerManifest = null, now = { clock.plusMillis(testScheduler.currentTime) }))
        session.refreshAttestation(); runCurrent()
        val vm = vm(Wire(), session = session) { near }
        vm.send("hello"); advanceTimeBy(5_000); runCurrent()
        assertTrue(vm.state.value.isStreaming)
        clock = clock.minusSeconds(3_600)
        advanceTimeBy(11_000); runCurrent()
        assertFalse(vm.state.value.isStreaming)
    }

    // ---- the screen's other delayed sends ------------------------------------------------------------------------------------

    /** The home model's image recheck and the key card's save act only for what was tapped (ChatScreen's attemptSend re-enters through them). */
    @Test fun aRecheckOrAKeySaveSendsOnlyWhatWasTapped() = runTest(dispatcher) {
        val tap = SendTap(TapPlace("p", "m", "https://p.example/v1", key = 1), GatedSend("hello", listOf(photo)))
        val newKey = tap.copy(place = tap.place!!.copy(key = 2))
        val moved = listOf(tap.copy(place = tap.place.copy(id = "q")), tap.copy(place = tap.place.copy(model = "n")), tap.copy(place = null),
            tap.copy(message = GatedSend("hello,", listOf(photo))), tap.copy(message = GatedSend("hello", emptyList<Any>())))
        for ((now, runs) in moved.map { it to false } + (newKey to false) + (tap to true)) for (sees in listOf(true, false)) {
            val answer = CompletableDeferred<Boolean>(); var at = tap; var said: Boolean? = null; val gate = ImageRecheckGate()
            gate.ask(this, { at }, { answer.await() }) { said = it }
            assertTrue(gate.running); at = now; answer.complete(sees); runCurrent()
            assertEquals("$now", if (runs) sees else null, said); assertFalse(gate.running)
        }
        val card = plain.copy(id = "p", endpoint = "https://p.example/v1")
        for (now in moved) assertFalse("$now", KeyFixTap().apply { tapped(tap, card) }.saved(now))
        val fix = KeyFixTap().apply { tapped(tap, card) }
        assertTrue("the new key is the point of that card", fix.saved(newKey)); assertFalse("once per tap", fix.saved(newKey))
        assertFalse("the card's own place only", KeyFixTap().apply { tapped(tap, card.copy(id = "q")) }.saved(tap))
    }
}
