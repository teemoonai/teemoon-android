// ports: teemoonTests/teemoonTests.swift (iOS v1.3.0; the ChatGeneration suite: alreadyRunning, generateStreamsThroughAStubTransport,
//        emptyReplyBecomesAStatedFailure; the two waitUntilStopped tests are Swift-continuation plumbing with no Kotlin counterpart —
//        the coroutine Job is awaited directly)
//        teemoonTests/SendPrepTests.swift (iOS v1.3.0; postPrepareRefusalHonoursTheSettledGate); AppStateTests' postPrepareRefusal
//        halves (9f4aa84, 4ea1dda) ride the send-level cases below
//        teemoonTests/ConfirmPendingSendAnywayTests.swift (iOS v1.3.0; aConfirmationDoesNotCarryOverToADifferentReason) and
//        (iOS v1.3.0; a hard verdict while asked sends nothing)
package ai.teemoon.app

import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.sealedModelWentPlain
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.ToolCallState
import ai.teemoon.inference.ToolRoundPolicy
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    /** These sessions read the send gate while a near.ai tier is still unknown, run to idle: no tier deadline inside them. */
    private val TIER_WAITS: Long? = null
    // NO saved tier list (2026-10-31): a list recorded "seen" here hid a fresh install's plain-TLS near.ai send
    // (UnseenTierSendGateTest). The gate must hold from the first launch, so every case starts where a new user does.

    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    private class Scripted(private val turns: List<TurnResult>) : GenerationTransport {
        var calls = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            val t = turns[minOf(calls, turns.lastIndex)]; calls++
            if (t.content.isNotEmpty()) onPartial(t.content)
            return t
        }
    }
    private val place = Provider.braveAnswers.copy(endpoint = "https://api.example.com/v1")

    private fun vm(transport: GenerationTransport) = ChatViewModel(provider = { place }, credential = { "sk-test" }, makeTransport = { _, _, _, _, _, _, _ -> transport })

    /**
     * The sources a reply keeps are what it CITES (iOS ChatViewModel: GroundingSource.citedOrAll) — its markdown
     * links, carrying the search snippet where one matched — or every grounding source when it cites none. The port
     * had the function and never called it: Android kept the whole search haul and no link of the reply's own.
     */
    @Test fun aReplyKeepsTheSourcesItCites() = runTest(dispatcher) {
        val vm = ChatViewModel(provider = { Provider.fireworks }, credential = { "sk-test" },
            makeTransport = { _, _, _, _, _, _, _ -> Scripted(listOf(TurnResult(content = "See [the chart](https://example.org/chart) for more."))) })
        vm.send("a link please"); advanceUntilIdle()
        val sources = vm.state.value.messages.last().sources
        assertEquals("the cited link is not the reply's source: $sources", listOf("https://example.org/chart"), sources.map { it.url })
    }

    /**
     * The transport streams from a network thread (OpenAiTransport's IO loop calls onPartial there) while the main
     * thread writes the same state. Every write is an atomic update: a partial from a worker thread lands, and the
     * turn's settle after it is not overwritten by it.
     */
    @Test fun aPartialFromAWorkerThreadLandsAndTheSettleAfterItHolds() = runTest(dispatcher) {
        val transport = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                val worker = Thread { onPartial("from the wire") }
                worker.start(); worker.join()
                return TurnResult(content = "from the wire")
            }
        }
        val vm = vm(transport)
        vm.send("hello"); advanceUntilIdle()
        val last = vm.state.value.messages.last()
        assertEquals("from the wire", last.text)
        assertTrue("the settle was lost: the reply is still streaming", !last.streaming && !vm.state.value.isStreaming)
    }

    @Test fun alreadyRunning_sendsNothing() = runTest(dispatcher) {
        val transport = Scripted(listOf(TurnResult(content = "hi")))
        val vm = vm(transport)
        vm.generation.beginTurn(0)   // iOS: llm.running = true
        vm.send("hello"); advanceUntilIdle()
        assertEquals(0, transport.calls); assertTrue(vm.state.value.messages.isEmpty())
    }
    @Test fun generateStreamsThroughAStubTransport() = runTest(dispatcher) {
        val vm = vm(Scripted(listOf(TurnResult(content = "hi from the stub"))))
        vm.send("hello"); advanceUntilIdle()
        val s = vm.state.value
        assertEquals("hi from the stub", s.messages.last().text); assertEquals("hi from the stub", vm.generation.output)
        assertNull(s.error); assertNull(vm.generation.lastError); assertTrue(!s.isStreaming); assertTrue(!vm.generation.running)
        assertNotNull("the developer card is seeded and completed", s.lastRequestDebugInfo?.totalDuration)
    }
    /**
     * stop() cancels the turn's job, and the cancellation unwinds through the transport. It used to land in the
     * blanket catch as "An unexpected error occurred … StandaloneCoroutine was cancelled" — an error card for the
     * user's own tap (Pixel 10 Pro, 2026-09-16). A stop keeps what streamed and records no error anywhere.
     */
    @Test fun stoppingMidStreamIsNotAnError() = runTest(dispatcher) {
        val transport = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                onPartial("Jupiter is the largest"); awaitCancellation()
            }
        }
        val vm = vm(transport)
        vm.send("tell me about jupiter"); advanceUntilIdle()
        assertTrue("the turn should be streaming", vm.state.value.isStreaming)
        vm.stop(); advanceUntilIdle()
        val s = vm.state.value
        assertNull("a stop must not raise an error card: ${s.error}", s.error); assertNull(vm.generation.lastError)
        assertTrue(!s.isStreaming); assertTrue(!vm.generation.running)
        assertEquals("what streamed stays", "Jupiter is the largest", s.messages.last().text)
    }

    /** A transport whose first turn holds its read past a stop (a blocked read, an on-device step), then answers. */
    private class OutlivesTheStop : GenerationTransport {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            if (calls++ == 0) { onPartial("partial"); kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }; return TurnResult(content = "partial") }
            onPartial("the second answer"); return TurnResult(content = "the second answer")
        }
    }

    /**
     * A2 (review sweep 2026-11-06): stop() settles the screen at once (isStreaming false) while the stopped turn's job
     * runs until its read returns. A send in that window passed the screen's check, the composer cleared, and the
     * turn refused to begin: the message was lost. It now waits for the stopped turn, then goes.
     */
    @Test fun aSendWhileTheStoppedTurnWindsDownIsNotLost() = runTest(dispatcher) {
        val transport = OutlivesTheStop()
        val vm = vm(transport)
        vm.send("first"); advanceUntilIdle()
        vm.stop(); advanceUntilIdle()
        assertTrue("the stop window: settled on screen, the turn still running", !vm.state.value.isStreaming && vm.generation.running)
        vm.send("second"); advanceUntilIdle()
        transport.release.complete(Unit); advanceUntilIdle()
        assertEquals(2, transport.calls)
        assertEquals(listOf("user" to "first", "assistant" to "partial", "user" to "second", "assistant" to "the second answer"),
            vm.state.value.messages.map { it.role to it.text })
    }

    /** A2: retry in the same window deleted the question, then its send refused to begin — the question was gone. */
    @Test fun aRetryWhileTheStoppedTurnWindsDownKeepsAndAsksTheQuestion() = runTest(dispatcher) {
        val transport = OutlivesTheStop()
        val vm = vm(transport)
        vm.send("first"); advanceUntilIdle()
        vm.stop(); advanceUntilIdle()
        vm.retryLastTurn(); advanceUntilIdle()
        transport.release.complete(Unit); advanceUntilIdle()
        assertEquals(2, transport.calls)
        assertEquals(listOf("user" to "first", "assistant" to "the second answer"), vm.state.value.messages.map { it.role to it.text })
    }

    @Test fun emptyReplyBecomesAStatedFailure() = runTest(dispatcher) {
        val vm = vm(Scripted(listOf(TurnResult(content = ""))))
        vm.send("hello"); advanceUntilIdle()
        assertTrue(vm.state.value.error?.contains("empty answer") == true)
        assertEquals(vm.state.value.error, vm.generation.lastError?.userMessage)
        assertEquals("no reply row without output, as iOS", "user", vm.state.value.messages.last().role)
    }
    /**
     * A failure before the first token takes the placeholder reply row with it: iOS never had one (the message exists
     * only when there is output), and left behind it was padding between the prompt and the card, and "a reply" to
     * the transcript's reserve, so the card was never pinned into view (Pixel 10 Pro, 2026-09-17).
     */
    @Test fun aFailedTurnLeavesNoEmptyReplyRow() = runTest(dispatcher) {
        val transport = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult =
                throw LlmError(LlmError.Source.BraveGrounding, "Brave web search rejected the API key (HTTP 422).", httpStatus = 422)
        }
        val vm = vm(transport)
        vm.send("hello"); advanceUntilIdle()
        val s = vm.state.value
        assertEquals(422, s.lastError?.httpStatus)
        assertEquals(1, s.messages.size); assertEquals("user", s.messages.last().role)
        assertTrue(!s.isStreaming)
    }
    /**
     * THE TOOL-ROUND CEILING IS THE MODEL'S, NOT THE APP'S. iOS sets it in two places:
     * GenerationEngine.defaultMaxToolRounds = 4 for everything dialled over the wire, and
     * LocalLanguageModel.swift:136 passes 2 — because on the phone each extra round is a
     * full re-prefill plus a serial decode. Android applied the on-device number to every
     * provider, so a hosted model researched two rounds shallower than the same model on
     * iOS and hit "I've used up my searches" early (2026-09 port review, B3).
     *
     * Counting turns through the transport is the observable: a tool call per turn runs
     * until the budget is spent, so the number of turns is the ceiling plus the final answer.
     */
    private class ToolLooper(private val answerAfter: Int) : GenerationTransport {
        var turns = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            turns++
            if (turns > answerAfter) { onPartial("done"); return TurnResult(content = "done") }
            return TurnResult(content = "", toolCalls = mapOf(0 to ToolCallState(id = "c$turns", name = "web_search", arguments = """{"query":"oil"}""")))
        }
    }

    @Test fun hostedProvidersGetTheFullToolRoundBudget() = runTest(dispatcher) {
        val transport = ToolLooper(answerAfter = 99)
        val vm = ChatViewModel(provider = { place }, credential = { "sk-test" }, groundingKey = { "brave-key" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("what is the oil price"); advanceUntilIdle()
        assertEquals("a hosted place gets iOS's 4 rounds, not the on-device 2",
            ToolRoundPolicy.DEFAULT_MAX_ROUNDS, transport.turns - 1)
    }

    @Test fun onDeviceKeepsTheNarrowerBudget() = runTest(dispatcher) {
        val transport = ToolLooper(answerAfter = 99)
        val local = Provider.braveAnswers.copy(endpoint = "https://api.example.com/v1", localModelID = "gemma-3n-e2b")
        val vm = ChatViewModel(provider = { local }, credential = { "sk-test" }, groundingKey = { "brave-key" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("what is the oil price"); advanceUntilIdle()
        assertEquals("each extra round on the phone is a re-prefill plus a serial decode", 2, transport.turns - 1)
    }

    /**
     * "this model can't search the web — turn off & retry": keyless, the tool still attaches (it is the offer's
     * trigger), so the retry must go out WITHOUT it or the model refuses it again with the same 400.
     */
    @Test fun turnOffSearchAndRetrySendsNoSearchTool() = runTest(dispatcher) {
        val toolsPerCall = ArrayList<Int>()
        val transport = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                toolsPerCall += tools.size; onPartial("ok"); return TurnResult(content = "ok")
            }
        }
        val vm = ChatViewModel(provider = { Provider.fireworks }, credential = { "sk-test" }, groundingKey = { null }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("what is the weather"); advanceUntilIdle()
        vm.disableWebSearchAndRetry(); advanceUntilIdle()
        assertEquals("the first turn should carry the keyless tool, the retry none", listOf(1, 0), toolsPerCall)
    }

    @Test fun theSystemPromptGoesOutFirst() = runTest(dispatcher) {
        var seen: List<Map<String, Any>>? = null
        val transport = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult { seen = messages; onPartial("ok"); return TurnResult(content = "ok") }
        }
        // Brave Answers omits the system prompt by preset; Fireworks does not.
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { "be brief {{datetime}}" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("hello"); advanceUntilIdle()
        assertEquals("system", seen!!.first()["role"]); assertTrue(!(seen.first()["content"] as String).contains("{{"))
        // The question's own time rides on the wire (iOS); the stored message is what was typed.
        val sent = seen.last()["content"] as String
        assertTrue(sent, sent.startsWith("hello\n\n[Sent at ") && sent.endsWith("]"))
        assertEquals("hello", vm.state.value.messages.first { it.role == "user" }.text)
    }

    /** The gate re-read after `prepareTurn`: a hard block never proceeds; a soft degrade proceeds only if the user already chose "send anyway"; a verdict still pending is not a pass. */
    @Test fun postPrepareRefusalHonoursTheSettledGate() {
        assertNull(postPrepareRefusal(TrustSendPolicy.ALLOW, acceptedDegrade = false, verdictsPending = false))
        assertNotNull(postPrepareRefusal(TrustSendPolicy.BLOCK, acceptedDegrade = true, verdictsPending = false))
        assertNotNull(postPrepareRefusal(TrustSendPolicy.CONFIRM, acceptedDegrade = false, verdictsPending = false))
        assertNull(postPrepareRefusal(TrustSendPolicy.CONFIRM, acceptedDegrade = true, verdictsPending = false))
        assertNotNull(postPrepareRefusal(TrustSendPolicy.ALLOW, acceptedDegrade = false, verdictsPending = true))
        assertNotNull(postPrepareRefusal(TrustSendPolicy.CONFIRM, acceptedDegrade = true, verdictsPending = true))
    }

    /**
     * The whole path (iOS): the composer saw ALLOW, prepareTurn waited for a TLS verdict still in flight, it
     * failed, and NOTHING reached the wire — the card reads the refusal, and the session books no unsealed request.
     */
    @Test fun aVerdictThatFailsDuringPrepareSendsNothing() = runTest(dispatcher) {
        val preview = AttestationRecord.preview
        val near = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val session = ConfidentialSession(this, { near }, credentialFor = { "" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, tierDeadlineMs = TIER_WAITS,
                verifyTls = { delay(300); TlsAttestation.Failed("certificate does not match") }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.attestation = preview
        session.lastRequestUsedE2EE = true
        session.verifyTls(near)
        assertEquals("precondition: the composer's read", TrustSendPolicy.ALLOW, session.sendPolicy)
        val transport = Scripted(listOf(TurnResult(content = "must not be asked")))
        val vm = ChatViewModel(provider = { near }, credential = { "sk-test" }, session = session, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("hello"); advanceUntilIdle()
        assertEquals("nothing reached the wire", 0, transport.calls)
        assertEquals(postPrepareRefusal(TrustSendPolicy.BLOCK, false, false, ai.teemoon.confidential.BlockFraming.FAILED), vm.state.value.error)
        assertNull("a refusal is abandoned, not booked as an unsealed request", session.lastRequestUsedE2EE)
    }

    /**
     * C1b (iOS, ChatViewModel): a send whose gateway pin was refused went nowhere. The turn ends as the transport's
     * refusal, the session books no unsealed request and is not hard, and the record is refetched before the next send
     * (formal GatewayPin RotationRecovers).
     */
    @Test fun aRefusedGatewayPinMarksTheRecordForRefetchAndNothingElse() = runTest(dispatcher) {
        val preview = AttestationRecord.preview
        val near = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val session = ConfidentialSession(this, { near }, credentialFor = { "" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, tierDeadlineMs = TIER_WAITS,
                verifyTls = { TlsAttestation.Verified }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.attestation = preview
        session.lastRequestUsedE2EE = true
        session.verifyTls(near)
        assertEquals("precondition: the composer's read", TrustSendPolicy.ALLOW, session.sendPolicy)
        val calls = intArrayOf(0)
        session.lastSealedE2EEVersion = "3"   // the turn before went out sealed v3
        val refusing = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult =
                run { calls[0]++; throw ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("near.ai"), ai.teemoon.confidential.GatewayPinRefused.USER_MESSAGE,
                    underlyingError = ai.teemoon.confidential.GatewayPinRefused()) }
        }
        val vm = ChatViewModel(provider = { near }, credential = { "sk-test" }, session = session, makeTransport = { _, _, _, _, _, _, _ -> refusing })
        assertFalse("precondition", session.recordNeedsRefetch(preview))
        vm.send("hello"); advanceUntilIdle()
        // the other checks of this bare preview session are unsettled: the user answers the ask, and the turn goes to the transport
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertTrue("the record is refetched before the next send; state=${vm.state.value} calls=${calls[0]} policy=${session.sendPolicy}", session.recordNeedsRefetch(preview))
        assertNull("nothing went out: never booked as unsealed", session.lastRequestUsedE2EE)
        assertNull("nor as sealed: the refused turn carries no E2EE version", session.lastSealedE2EEVersion)
        assertFalse(session.degradeIsHardFailure)
        assertNotEquals(TrustSendPolicy.BLOCK, session.sendPolicy)
    }

    /**
     * The still-checking question is answered on the SAME reply (reply-machine.json: awaitingConfirm → confirm → requesting;
     * ios, 2026-11-06): "send anyway" sends the waiting turn — its row, first written "interrupted", ends complete and
     * carries the pending sent-before-confirmed mark. It used to be a retry: a new reply, and the mark lost.
     */
    @Test fun theStillCheckingQuestionIsAnsweredOnTheSameReply() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        vm.send("hello"); advanceUntilIdle()
        assertTrue("the question is asked", vm.state.value.hardwareConfirmRequested)
        assertEquals("nothing sent while it waits", 0, transport.calls)
        val waiting = dao.messages.single { it.role == "assistant" }
        assertEquals("interrupted", waiting.status)
        vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertEquals(1, transport.calls)
        val reply = dao.messages.single { it.role == "assistant" }
        assertEquals("the same reply", waiting.id, reply.id)
        assertEquals("complete", reply.status)
        assertTrue("marked sent before confirmed: ${reply.sentBeforeConfirmed}", reply.sentBeforeConfirmed?.startsWith("pending|") == true)
        stillCheckingSession?.clearDerivedState(resetCounts = true)   // the TLS check that never answers
    }

    /**
     * "don't send" on a fresh send (reply-machine.json 0.6.1 "returned"; the maintainer's rule via 2026-11-06): the
     * question leaves the chat and the store, its text goes back to the composer, nothing is sent, no marker shows.
     */
    @Test fun dontSendReturnsTheQuestionToTheComposer() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        vm.send("hello"); advanceUntilIdle()
        vm.answerStillChecking(sendIt = false); advanceUntilIdle()
        assertEquals(0, transport.calls)
        assertTrue("nothing left in the store: ${dao.messages}", dao.messages.none { it.threadId == "t" })
        assertTrue("nothing left in the chat", vm.state.value.messages.isEmpty())
        assertEquals("hello", vm.state.value.returnedQuestion?.text)
        assertNull("a decline shows no card: the user chose not to send (iOS returnGatedQuestion)", vm.state.value.error)
        vm.returnedQuestionTaken()
        assertNull(vm.state.value.returnedQuestion)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /**
     * protects: a message that never left carries no line that says it was sent (2026-12-24: the card said "it wasn't sent" right under "sent while near.ai's hardware was
     * still being checked"). One that may have left keeps it. The request is counted as the transport is asked for it, one sent again for a tool or a busy service too.
     */
    @Test fun aSendThatNeverLeftIsNotMarkedAsSent() = runTest(dispatcher) {
        fun card(line: String, cause: Throwable) = ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("near.ai"), line, underlyingError = cause)
        val notSealed = card("the request couldn't be encrypted, so it wasn't sent.", ai.teemoon.confidential.E2EEError.EncryptionFailed)
        val call = TurnResult(content = "", toolCalls = mapOf(0 to ai.teemoon.inference.ToolCallState("c1", "no_such_tool", "{}")), finishReason = "tool_calls")
        val cases = listOf(
            Triple("not sealed", listOf<Any>(notSealed), true), Triple("sealed away", listOf<Any>(card("changed", ai.teemoon.confidential.SealRevoked("changed", afterARequest = false))), true),
            Triple("the pin refused", listOf<Any>(card(ai.teemoon.confidential.GatewayPinRefused.USER_MESSAGE, ai.teemoon.confidential.GatewayPinRefused())), true),
            Triple("no secure connection", listOf<Any>(javax.net.ssl.SSLHandshakeException("x")), true),
            Triple("cut", listOf<Any>(java.net.SocketException("reset")), false), Triple("not sealed after an earlier request", listOf(call, notSealed), false),
            Triple("no secure connection after an earlier request", listOf(call, javax.net.ssl.SSLHandshakeException("x")), false))
        for ((name, answers, neverLeft) in cases) {
            val left = answers.toMutableList()
            val (vm, dao, _) = stillChecking(transport = object : GenerationTransport {
                override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult =
                    left.removeAt(0).let { if (it is Throwable) throw it else it as TurnResult }
            })
            vm.send("hello"); advanceUntilIdle(); vm.answerStillChecking(sendIt = true); advanceUntilIdle()
            assertTrue("$name: asked for all of it", left.isEmpty()); assertNotNull("$name: the card", vm.state.value.error)
            val marks = dao.messages.filter { it.role == "assistant" }.map { it.sentBeforeConfirmed } + vm.state.value.messages.filter { it.role == "assistant" }.map { it.sentBeforeConfirmed }
            assertTrue("$name: ${vm.state.value.error} $marks", marks.isNotEmpty())
            assertTrue("$name: ${vm.state.value.error} $marks", marks.all { if (neverLeft) it == null else it?.startsWith("pending|") == true })
            stillCheckingSession?.clearDerivedState(resetCounts = true)
        }
    }

    /**
     * protects: a question on screen is about something that is still so (2026-12-24; the shared rows, sendgate-legs.json `question`): "still checking" goes down when the checks
     * end, and the message is back in the composer. Nothing is sent without a tap, and a block keeps the question, whose words are then the block's.
     */
    @Test fun theStillCheckingQuestionEndsWithTheChecks() = runTest(dispatcher) {
        assertEquals(5, ai.teemoon.confidential.SendGateLegs.question.size)
        // a known tier: an unknown one is itself still being checked
        val model = "zai-org/QUESTION-ENDS-PROBE"
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        for ((end, question) in ai.teemoon.confidential.SendGateLegs.question.filterValues { it != "says still checking" }) {   // that row: SendChoicesTest
            val tls = kotlinx.coroutines.CompletableDeferred<TlsAttestation>()
            val (vm, dao, transport) = stillChecking(tls, model = model)
            vm.send("hello"); advanceUntilIdle()
            assertTrue("$end: the question is asked", vm.state.value.hardwareConfirmRequested)
            val s = stillCheckingSession!!
            when (end) { "nvidia no answer" -> s.gpuAttestation = NrasVerification.Inconclusive("unreachable"); "nvidia refused" -> s.gpuAttestation = NrasVerification.Failed("rejected") }
            if (end != "nothing yet") tls.complete(TlsAttestation.Verified)
            advanceUntilIdle()
            val closes = question == "closes"; val now = vm.state.value
            assertEquals("$end: the question", !closes, now.hardwareConfirmRequested); assertEquals(end, if (closes) 1 else 0, now.askEnded)
            assertEquals("$end: the message", if (closes) "hello" else null, now.returnedQuestion?.text)
            assertEquals("$end: sent without a tap", 0, transport.calls); assertNull(end, now.error)
            assertEquals("$end: what the screen asks", end == "nothing yet", asksStillChecking(now.hardwareConfirmRequested, s.sendPolicy, s.sendPending))
            if (closes) assertTrue("$end: nothing left in the chat", now.messages.isEmpty() && dao.messages.none { it.threadId == "t" }) else vm.answerStillChecking(sendIt = false)
            // the gate decides whether the words it has by then offer a send
            val page = trustSnapshot(s, stillCheckingPlace!!)
            assertEquals("$end: says the end, and offers a send", question == "says the end", page.alertTitle == E2EEAsk.TIER_GAVE_UP_TITLE && page.sendChoices.contains(E2EESendChoice.SendSealedUnconfirmed) && !page.sendPending)
            advanceUntilIdle(); s.clearDerivedState(resetCounts = true)
        }
    }

    /**
     * "Never destroy a reply the user had" (reply-machine.json 0.6.2; the maintainer's rule via 2026-11-06): a retry
     * changes nothing on disk until its request goes out. Declined at the still-checking question, the reply the user
     * already had stands as it was — in the chat and in the store, no marker — and nothing is sent.
     */
    @Test fun aDeclinedRetryLeavesTheReplyTheUserHad() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        val had = listOf(ai.teemoon.chat.MessageEntity("m-1", "t", "user", "hello", 1),
            ai.teemoon.chat.MessageEntity("a-2", "t", "assistant", "Old answer", 2, status = "complete"))
        dao.messages += had
        vm.restore(had)
        vm.retryLastTurn(); advanceUntilIdle()
        assertTrue("the question is asked", vm.state.value.hardwareConfirmRequested)
        assertEquals("nothing written while it waits", had, dao.messages.sortedBy { it.timestamp })
        vm.answerStillChecking(sendIt = false); advanceUntilIdle()
        assertEquals(0, transport.calls)
        assertEquals("the store as it was", had, dao.messages.sortedBy { it.timestamp })
        assertEquals(listOf("m-1" to "hello", "a-2" to "Old answer"), vm.state.value.messages.map { it.id to it.text })
        assertNull("no marker", vm.state.value.messages.last().marker)
        assertFalse(vm.state.value.isStreaming)
        assertNull("a decline shows no card: the user chose not to send (iOS returnGatedQuestion)", vm.state.value.error)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /**
     * A hard verdict that lands while the still-checking question is up (reply-machine.json 0.6.4
     * lifecycle/hard-verdict-while-awaiting-confirm-sends-nothing): "send" re-reads the gate. Under BLOCK nothing goes
     * out, the question goes back to the composer (awaitingConfirm × gateRefused) and the existing hard refusal shows.
     * It used to send: no mark (the verdict was no longer pending), to a host that had just failed its TLS check.
     */
    @Test fun aSendAnswerUnderAHardVerdictSendsNothing() = runTest(dispatcher) {
        val tls = kotlinx.coroutines.CompletableDeferred<TlsAttestation>()
        val (vm, dao, transport) = stillChecking(tls)
        vm.send("hello"); advanceUntilIdle()
        assertTrue("the question is asked", vm.state.value.hardwareConfirmRequested)
        tls.complete(TlsAttestation.Failed("certificate does not match")); advanceUntilIdle()
        assertEquals("precondition: the verdict is hard", TrustSendPolicy.BLOCK, stillCheckingSession?.sendPolicy)
        vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertEquals("nothing reached the wire", 0, transport.calls)
        // the maintainer's call (2026-12-18, review of the pin-refusal round item 1): a refusal keeps the question in its chat, unsent, with
        // retry — only a tapped decline returns it to the composer. Its reply row stays FAILED, empty and unsealed.
        assertNull("only a tapped decline returns the question", vm.state.value.returnedQuestion)
        assertEquals("hello", vm.state.value.messages.last { it.role == "user" }.text)
        assertTrue(dao.messages.filter { it.role == "assistant" }.all { it.status == "failed" && !it.isE2EE && it.content.isEmpty() })
        assertFalse(vm.state.value.hardwareConfirmRequested)
        assertFalse(vm.state.value.isStreaming)
        assertEquals("the existing hard refusal shows", postPrepareRefusal(TrustSendPolicy.BLOCK, false, false, ai.teemoon.confidential.BlockFraming.FAILED), vm.state.value.error)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /**
     * F4 (sendgate.json 0.5.14 confirmScope; iOS ConfirmPendingSendAnywayTests.aConfirmationDoesNotCarryOverToADifferentReason):
     * the still-checking answer is for (this record, pending). TLS came back inconclusive while it was up — a different,
     * soft reason with its own question — and the answer must not carry the send past it. Since 2026-12-24 the question stays up in the words of
     * what the checks ended on, and an answer to THOSE words sends, sealed.
     */
    @Test fun aStillCheckingAnswerDoesNotCarryOverToADifferentReason() = runTest(dispatcher) {
        // a known tier: since S30 an unknown one is itself pending, and the soft TLS reason would never be the only thing left
        val model = "zai-org/F4-DIFFERENT-REASON-PROBE"
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        for (answers in listOf("the old words", "the new words")) {
            val tls = kotlinx.coroutines.CompletableDeferred<TlsAttestation>()
            val (vm, dao, transport) = stillChecking(tls, model = model)
            vm.send("hello"); advanceUntilIdle()
            assertTrue("the question is asked", vm.state.value.hardwareConfirmRequested)
            val old = vm.askKey()
            tls.complete(TlsAttestation.Inconclusive("probe unreachable")); advanceUntilIdle()
            val s = stillCheckingSession!!
            assertTrue("precondition: a different, soft reason", !s.verdictsPending && s.sendPolicy == TrustSendPolicy.CONFIRM)
            assertTrue("the question stays, for its answer", vm.state.value.hardwareConfirmRequested && vm.state.value.returnedQuestion == null)
            vm.answerStillChecking(sendIt = true, askedKey = if (answers == "the old words") old else vm.askKey()); advanceUntilIdle()
            if (answers == "the new words") {
                assertEquals(answers, 1, transport.calls); assertNull(vm.state.value.error)
                s.clearDerivedState(resetCounts = true); continue
            }
            assertEquals("the still-checking answer carried the send past an unconfirmed reason", 0, transport.calls)
            // the maintainer's call (2026-12-18, review of the pin-refusal round item 1): a refusal keeps the question in its chat, unsent, with
            // retry — only a tapped decline returns it to the composer. Its reply row stays FAILED, empty and unsealed.
            assertNull("only a tapped decline returns the question", vm.state.value.returnedQuestion)
            assertEquals("hello", vm.state.value.messages.last { it.role == "user" }.text)
            assertTrue(dao.messages.filter { it.role == "assistant" }.all { it.status == "failed" && !it.isE2EE && it.content.isEmpty() })
            s.clearDerivedState(resetCounts = true)
        }
    }

    /** The question's offered choices follow the live policy, not the gate its screen captured. */
    @Test fun theStillCheckingQuestionGivesWayToAHardBlock() {
        assertTrue(asksStillChecking(pendingAsk = true, policy = TrustSendPolicy.CONFIRM))
        assertTrue(asksStillChecking(pendingAsk = true, policy = TrustSendPolicy.ALLOW))
        assertFalse("a hard verdict landed: the hard choices", asksStillChecking(pendingAsk = true, policy = TrustSendPolicy.BLOCK))
        assertFalse(asksStillChecking(pendingAsk = false, policy = TrustSendPolicy.CONFIRM))
    }

    /**
     * reply-machine.json 0.6.5 lifecycle/reverify-on-a-retry-keeps-it-pending (iOS; the maintainer 2026-11-07, "1.1
     * should match"): Re-verify on a held retry declines it — the reply the user had stands, nothing is sent — and keeps
     * the retry pending, so the re-shown alert's "send anyway" resends it; only then is the old reply replaced.
     */
    @Test fun aReverifiedRetryStaysPendingAndSendAnywayResendsIt() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        val had = listOf(ai.teemoon.chat.MessageEntity("m-1", "t", "user", "hello", 1),
            ai.teemoon.chat.MessageEntity("a-2", "t", "assistant", "Old answer", 2, status = "complete"))
        dao.messages += had
        vm.restore(had)
        vm.retryLastTurn(); advanceUntilIdle()
        assertTrue("the question is asked", vm.state.value.hardwareConfirmRequested)
        val kept = vm.reverifyHeldTurn(); advanceUntilIdle()
        assertEquals("the retry is kept, at its effort", ai.teemoon.inference.ReasoningEffort.CHAT_DEFAULT, kept)
        assertEquals(0, transport.calls)
        assertEquals("the reply the user had stands", had, dao.messages.sortedBy { it.timestamp })
        assertNull("a retry's question does not go to the composer", vm.state.value.returnedQuestion)
        // the re-shown alert, still checking: "send sealed unconfirmed" resends the kept retry, without asking again
        val shown = vm.askKey()   // the screen reads it when the alert appears (1.1.1 audit B8)
        vm.confirmStillChecking(shown)
        vm.retryLastTurn(acceptedDegrade = true, effort = kept!!, askedKey = shown); advanceUntilIdle()
        assertFalse("asked twice for one answer", vm.state.value.hardwareConfirmRequested)
        assertEquals("the kept retry went out", 1, transport.calls)
        assertEquals(listOf("hello", "a sealed answer"), vm.state.value.messages.map { it.text })
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /** The same Re-verify on a fresh send: its question goes back to the composer and nothing is kept. */
    @Test fun aReverifiedSendReturnsItsQuestion() = runTest(dispatcher) {
        val (vm, _, transport) = stillChecking()
        vm.send("hello"); advanceUntilIdle()
        assertNull(vm.reverifyHeldTurn()); advanceUntilIdle()
        assertEquals(0, transport.calls)
        assertEquals("hello", vm.state.value.returnedQuestion?.text)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /** After the re-verify: a hard verdict re-shows the block; a newer turn meanwhile means nothing runs (G6). */
    @Test fun afterAReverifyTheAlertComesBackOrNothingRuns() = runTest(dispatcher) {
        val tls = kotlinx.coroutines.CompletableDeferred<TlsAttestation>()
        val (vm, _, _) = stillChecking(tls)
        tls.complete(TlsAttestation.Failed("certificate does not match")); advanceUntilIdle()
        assertEquals(ChatViewModel.AfterReverify.BLOCKED, vm.afterReverify(wasHardBlock = false, captured = vm.reverifyCapture()))
        val captured = vm.reverifyCapture()
        vm.send("a newer question"); advanceUntilIdle()
        assertNull("a newer turn started", vm.afterReverify(wasHardBlock = true, captured = captured))
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /** C2 (iOS retryE2EEAndGenerate): after a hard block nothing is sent on its own, even once the state reads allow. Nor is anything asked over a green chat (2026-12-24): the message waits for its next tap. */
    @Test fun afterAHardBlockNothingGoesByItselfAndNothingIsAskedOverAGreenChat() = runTest(dispatcher) {
        val tls = kotlinx.coroutines.CompletableDeferred<TlsAttestation>()
        // a known tier: an unknown one is itself still being checked
        val model = "zai-org/CLEAN-AFTER-A-BLOCK-PROBE"
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        val (vm, _, _) = stillChecking(tls, model = model)
        tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        assertTrue("precondition", stillCheckingSession!!.checkedClean)
        assertNull(vm.afterReverify(wasHardBlock = true, captured = vm.reverifyCapture()))
        assertEquals(ChatViewModel.AfterReverify.GO, vm.afterReverify(wasHardBlock = false, captured = vm.reverifyCapture()))
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /**
     * F4 strict (sendgate.json 0.5.15; the maintainer 2026-11-07; iOS ConfirmPendingSendAnywayTests (iOS v1.3.0)): Intel's
     * couldn't-check is already known while TLS still runs. The ask answers that reason — one answer covers the record —
     * and the send goes out.
     */
    @Test fun aKnownCouldntCheckWhileChecksRunAsksItsOwnQuestion() = runTest(dispatcher) {
        val (vm, _, transport) = stillChecking()
        val s = stillCheckingSession!!
        s.dcapVerification = ai.teemoon.confidential.RecordDcapVerification(model = ai.teemoon.confidential.DcapVerification.Unchecked("collateral: pcs unreachable"))
        assertTrue("precondition: couldn't-check known, checks running", s.sendPolicy == TrustSendPolicy.CONFIRM && s.verdictsPending)
        assertEquals("the ask answers 'still checking', not the known couldn't-check", s.confirmationKey(pending = false), s.confirmationKey(pending = true))
        vm.send("hello"); advanceUntilIdle()
        assertTrue("precondition: the gate asked", vm.state.value.hardwareConfirmRequested)
        vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertTrue("the answer did not cover the record's couldn't-check", s.hasConfirmed(pending = false))
        assertEquals("the answered send did not go out", 1, transport.calls)
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * Window B (reply-machine.json 0.6.6 lifecycle/confirm-for-a-sealed-send-never-goes-plain; iOS v1.3.0): "send" to
     * the still-checking question for a sealed send, but near.ai's tier resolved to third-party meanwhile. Nothing goes
     * out; the held turn ends like a decline and the question comes back.
     */
    @Test fun aConfirmForASealedSendNeverGoesPlain() = runTest(dispatcher) {
        val model = "zai-org/S1-SEALED-CONFIRM-PROBE"
        try {
            val (vm, dao, transport) = stillChecking(model = model)
            vm.send("hello"); advanceUntilIdle()
            assertTrue("precondition: the still-checking ask for a sealed send", vm.state.value.hardwareConfirmRequested)
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))
            vm.answerStillChecking(sendIt = true); advanceUntilIdle()
            assertEquals("the confirmed sealed send went out", 0, transport.calls)
            assertFalse(vm.state.value.isStreaming)
            // the maintainer's call (2026-12-18, review of the pin-refusal round item 1): a refusal keeps the question in its chat, unsent, with
            // retry — only a tapped decline returns it to the composer. Its reply row stays FAILED, empty and unsealed.
            assertNull("only a tapped decline returns the question", vm.state.value.returnedQuestion)
            assertEquals("hello", vm.state.value.messages.last { it.role == "user" }.text)
            assertTrue(dao.messages.filter { it.role == "assistant" }.all { it.status == "failed" && !it.isE2EE && it.content.isEmpty() })
            assertEquals("the unsent row's line, not an error card", ai.teemoon.chat.HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        } finally { stillCheckingSession?.clearDerivedState(resetCounts = true); ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
    }

    /**
     * 1.1.1 audit cut review item 1: a "send anyway" tapped on another ask (soft, list-failed, still-checking) while the tier
     * flipped to plain is not the downgrade consent. Nothing goes out plain, the model stays armed, and only the
     * tier-downgrade ask's own answer (downgradeAskShown) accepts it.
     */
    @Test fun aSendAnywayOnAnotherAskNeverAcceptsTheTierDowngrade() = runTest(dispatcher) {
        val model = "zai-org/CUT-REVIEW-1-PROBE"
        try {
            val (vm, _, transport) = stillChecking(model = model)
            val sealed = stillCheckingSession!!.sealedModels
            sealed.arm(model)
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))
            vm.send("hello", acceptedDegrade = true, downgradeAskShown = false); advanceUntilIdle()
            assertEquals("a soft ask's answer sent the message plain", 0, transport.calls)
            assertEquals("the model was accepted by another ask's answer", setOf(model.lowercase()), sealed.ids)
            vm.send("hello", acceptedDegrade = true, downgradeAskShown = true); advanceUntilIdle()
            assertTrue("the downgrade ask's own answer accepts it", sealed.ids.isEmpty())
        } finally { stillCheckingSession?.clearDerivedState(resetCounts = true); ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
    }

    /**
     * Audit line/112 read: B8's askedKey meets cut review item 1's downgradeAskShown in send's "send anyway". The second
     * clause (downgradeAskShown && sealedModelWentPlain) lets the downgrade ask's answer through when the record moved
     * between the ask and the tap, and reaches rememberConfirmation's plain branch, which only accepts the model. A soft
     * hardware degrade on the record (Intel couldn't be checked) is never answered by it: once near.ai lists the model
     * own-fleet again, the next send asks about the hardware.
     */
    @Test fun theDowngradeAsksAnswerAcceptsTheModelButNeverTheRecordsSoftDegrade() = runTest(dispatcher) {
        val model = "zai-org/AUDIT-112-DOWNGRADE-SOFT-PROBE"
        val own = mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN)
        try {
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(own)
            val (vm, _, transport) = stillChecking(model = model)
            val s = stillCheckingSession!!
            val unchecked = ai.teemoon.confidential.RecordDcapVerification(model = ai.teemoon.confidential.DcapVerification.Unchecked("collateral: pcs unreachable"))
            s.dcapVerification = unchecked
            assertTrue("precondition: couldn't check Intel", s.couldntCheckHardware)
            assertEquals("precondition: the soft hardware ask", TrustSendPolicy.CONFIRM, s.sendPolicyAfterConfirmations)
            s.sealedModels.arm(model)   // a send went to it sealed
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))   // near.ai demotes it
            assertTrue("precondition: the downgrade ask is owed", s.sealedModelWentPlain)
            val shown = vm.askKey()   // the screen reads it when the ask appears (B8)
            // the record moves between the ask and the tap; its couldn't-check stays
            s.attestation = s.attestation!!.let { it.copy(fetchedAt = it.fetchedAt.plusSeconds(60)) }
            s.dcapVerification = unchecked
            assertTrue("precondition: another record", vm.askKey() != shown)
            // "send without encryption" on the downgrade ask
            vm.send("hello", acceptedDegrade = true, downgradeAskShown = true, askedKey = shown); advanceUntilIdle()
            // (a) the downgrade ask's own answer accepts the model
            assertTrue("the downgrade ask's answer did not accept the model", s.sealedModels.ids.isEmpty())
            // (b) but it never answers the record's soft degrade: near.ai lists it own-fleet again, on the new record
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(own)
            assertFalse(s.sealedModelWentPlain)
            // the plain send just made marks the request unsealed, a hard break on an attested record; the case here is the
            // soft one alone, so the record's last request reads sealed again
            s.lastRequestUsedE2EE = true
            assertTrue("precondition: the couldn't-check is still there", s.couldntCheckHardware)
            assertEquals("precondition: soft, not a block", TrustSendPolicy.CONFIRM, s.sendPolicy)
            for (pending in listOf(false, true)) assertFalse("the downgrade answer confirmed the hardware (pending=$pending)", s.hasConfirmed(pending))
            assertEquals("the hardware ask was skipped", TrustSendPolicy.CONFIRM, s.sendPolicyAfterConfirmations)
            val sent = transport.calls
            vm.send("again"); advanceUntilIdle()
            assertTrue("the gate did not ask about the hardware", vm.state.value.hardwareConfirmRequested)
            assertEquals("sent past the hardware ask", sent, transport.calls)
            vm.answerStillChecking(sendIt = false); advanceUntilIdle()
        } finally { stillCheckingSession?.clearDerivedState(resetCounts = true); ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
    }

    /**
     * Audit line/112 read, structural: the downgrade ask's answer is consent per model and may only accept the model. It never
     * writes the (record, reason) memory — not even the empty-reason "record|" entry a plain tier's key carries, which today
     * matches no attested key only by luck of the reason half. Any entry at all fails here, whatever its key.
     */
    @Test fun theDowngradeAsksAnswerNeverWritesTheSoftDegradeMemory() = runTest(dispatcher) {
        val model = "zai-org/AUDIT-112-DOWNGRADE-MEMORY-PROBE"
        val own = mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN)
        try {
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(own)
            val (vm, _, _) = stillChecking(model = model)
            val s = stillCheckingSession!!
            s.sealedModels.arm(model)   // a send went to it sealed
            ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))
            assertTrue("precondition: the downgrade ask is owed", s.sealedModelWentPlain)
            val shown = vm.askKey()
            s.attestation = s.attestation!!.let { it.copy(fetchedAt = it.fetchedAt.plusSeconds(60)) }   // the record moves before the tap
            assertTrue("precondition: another record", vm.askKey() != shown)
            val before = s.confirmedDegradeCount
            vm.send("hello", acceptedDegrade = true, downgradeAskShown = true, askedKey = shown); advanceUntilIdle()
            assertTrue("the downgrade ask's answer did not accept the model", s.sealedModels.ids.isEmpty())
            assertEquals("the downgrade ask's answer wrote the soft-degrade memory", before, s.confirmedDegradeCount)
        } finally { stillCheckingSession?.clearDerivedState(resetCounts = true); ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
    }

    /**
     * Window A (0.6.6 lifecycle/a-turn-started-attestable-never-goes-plain; iOS v1.3.0): the turn starts attestable
     * (unknown tier) and the tier resolves to third-party while prepareTurn waits, before the gate, with no ask. It must
     * not leave unsealed: nothing is sent, the question comes back.
     */
    @Test fun aTurnStartedAttestableNeverGoesPlain() = runTest(dispatcher) {
        val model = "zai-org/S1-WINDOW-A-PROBE"
        try {
            val (vm, dao, transport) = stillChecking(model = model)
            assertEquals("precondition: the tier is unknown", ai.teemoon.providers.NearAIModelCatalog.Confidentiality.UNKNOWN,
                ai.teemoon.providers.NearAIModelCatalog.confidentiality(model))
            launch { delay(150); ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY)) }
            vm.send("hello"); advanceUntilIdle()
            assertEquals("a turn that started attestable went out unsealed", 0, transport.calls)
            // the maintainer's call (2026-12-18, review of the pin-refusal round item 1): a refusal keeps the question in its chat, unsent, with
            // retry — only a tapped decline returns it to the composer. Its reply row stays FAILED, empty and unsealed.
            assertNull("only a tapped decline returns the question", vm.state.value.returnedQuestion)
            assertEquals("hello", vm.state.value.messages.last { it.role == "user" }.text)
            assertTrue(dao.messages.filter { it.role == "assistant" }.all { it.status == "failed" && !it.isE2EE && it.content.isEmpty() })
        } finally { stillCheckingSession?.clearDerivedState(resetCounts = true); ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
    }

    /**
     * 1.1.1 audit B8: "send anyway" answers the record the ask showed, never the one in hand when the tap lands. The
     * composer's still-checking ask is up on one record; a refetch brings another before the tap. The send must not go
     * out on the new record unasked: nothing is sent and the ask comes back. With no change, the same answer sends.
     */
    @Test fun sendAnywayAnswersTheRecordTheAskShowed() = runTest(dispatcher) {
        val (vm, _, transport) = stillChecking()
        val s = stillCheckingSession!!
        assertTrue("precondition: still checking", s.sendPending)
        val shown = vm.askKey()
        assertNotNull(shown)
        // the record changes between the ask and the tap
        s.attestation = s.attestation!!.let { it.copy(fetchedAt = it.fetchedAt.plusSeconds(60)) }
        assertTrue("precondition: another record", vm.askKey() != shown)
        vm.confirmStillChecking(shown)
        vm.send("hello", acceptedDegrade = true, askedKey = shown); advanceUntilIdle()
        assertEquals("sent on a record nobody was asked about", 0, transport.calls)
        assertTrue("the ask did not come back", vm.state.value.hardwareConfirmRequested)
        vm.answerStillChecking(sendIt = false); advanceUntilIdle()
        vm.returnedQuestionTaken()
        // the control: the same answer, on the record it was asked about, sends without asking again
        val again = vm.askKey()
        vm.confirmStillChecking(again)
        vm.send("hello", acceptedDegrade = true, askedKey = again); advanceUntilIdle()
        assertFalse("asked twice for one answer", vm.state.value.hardwareConfirmRequested)
        assertEquals(1, transport.calls)
        s.clearDerivedState(resetCounts = true)
    }

    /** A switch to another model of the same setup while the question is up: the turn is no longer the selected place's (ownsTurn), so nothing goes out. */
    @Test fun aConfirmAfterAModelSwitchSendsNothing() = runTest(dispatcher) {
        try {
            val (vm, dao, transport) = stillChecking()
            vm.send("hello"); advanceUntilIdle()
            assertTrue("precondition: asked", vm.state.value.hardwareConfirmRequested)
            val asked = stillCheckingSession!!.activeProvider!!
            activeOverride = asked.copy(model = "zai-org/another-model")
            vm.answerStillChecking(sendIt = true); advanceUntilIdle()
            assertEquals("sent for a model no longer selected", 0, transport.calls)
            // the maintainer's call (2026-12-18, review of the pin-refusal round item 1): a refusal keeps the question in its chat, unsent, with
            // retry — only a tapped decline returns it to the composer. Its reply row stays FAILED, empty and unsealed.
            assertNull("only a tapped decline returns the question", vm.state.value.returnedQuestion)
            assertEquals("hello", vm.state.value.messages.last { it.role == "user" }.text)
            assertTrue(dao.messages.filter { it.role == "assistant" }.all { it.status == "failed" && !it.isE2EE && it.content.isEmpty() })
        } finally { activeOverride = null; stillCheckingSession?.clearDerivedState(resetCounts = true) }
    }

    /** A stop before the request goes out leaves it too. */
    @Test fun aRetryStoppedBeforeItsRequestLeavesTheReplyTheUserHad() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        val had = listOf(ai.teemoon.chat.MessageEntity("m-1", "t", "user", "hello", 1),
            ai.teemoon.chat.MessageEntity("a-2", "t", "assistant", "Old answer", 2, status = "stopped"))
        dao.messages += had
        vm.restore(had)
        vm.retryLastTurn(); advanceUntilIdle()
        vm.stop(); advanceUntilIdle()
        assertEquals(0, transport.calls)
        assertEquals("the store as it was", had, dao.messages.sortedBy { it.timestamp })
        assertEquals(listOf("m-1" to "hello", "a-2" to "Old answer"), vm.state.value.messages.map { it.id to it.text })
        assertEquals("its own marker, as saved", "marker.stopped", vm.state.value.messages.last().marker)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /** Nothing to restore (the reply had failed): the decline ends the retry stopped, and the failed row goes. */
    @Test fun aDeclinedRetryOfAFailedReplyEndsStopped() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        val had = listOf(ai.teemoon.chat.MessageEntity("m-1", "t", "user", "hello", 1),
            ai.teemoon.chat.MessageEntity("a-2", "t", "assistant", "", 2, status = "failed"))
        dao.messages += had
        vm.restore(had)
        vm.retryLastTurn(); advanceUntilIdle()
        vm.answerStillChecking(sendIt = false); advanceUntilIdle()
        assertEquals(0, transport.calls)
        assertTrue("the failed row went: ${dao.messages}", dao.messages.none { it.id == "a-2" })
        val questions = dao.messages.filter { it.role == "user" }
        assertEquals("the question once, at its own time", listOf("hello" to 1L), questions.map { it.content to it.timestamp })
        assertEquals("stopped", dao.messages.single { it.role == "assistant" }.status)
        assertEquals("marker.stopped", vm.state.value.messages.last().marker)
        assertNull("a decline shows no card: the user chose not to send (iOS returnGatedQuestion)", vm.state.value.error)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    /** "send anyway" on a retry: the request goes out, and only then do the old turn's rows go. */
    @Test fun aRetrySentAnywayReplacesTheReplyWhenItGoesOut() = runTest(dispatcher) {
        val (vm, dao, transport) = stillChecking()
        val had = listOf(ai.teemoon.chat.MessageEntity("m-1", "t", "user", "hello", 1),
            ai.teemoon.chat.MessageEntity("a-2", "t", "assistant", "Old answer", 2, status = "complete"))
        dao.messages += had
        vm.restore(had)
        vm.retryLastTurn(); advanceUntilIdle()
        vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertEquals(1, transport.calls)
        assertTrue("the old reply went: ${dao.messages}", dao.messages.none { it.id == "a-2" || it.id == "m-1" })
        assertEquals(listOf("user" to "hello", "assistant" to "a sealed answer"), dao.messages.sortedBy { it.timestamp }.map { it.role to it.content })
        assertEquals("complete", dao.messages.single { it.role == "assistant" }.status)
        stillCheckingSession?.clearDerivedState(resetCounts = true)
    }

    private var stillCheckingSession: ConfidentialSession? = null
    private var stillCheckingPlace: Provider? = null
    /** The selected provider, once a test switches it; null = the rig's near.ai setup. */
    private var activeOverride: Provider? = null
    /** [tls] is the TLS check's answer; by default it never comes, so the verdict stays pending. */
    /** [model]: stamp the record for a model id no other test uses, so its near.ai tier can be moved safely. */
    private fun kotlinx.coroutines.test.TestScope.stillChecking(tls: kotlinx.coroutines.Deferred<TlsAttestation>? = null, model: String? = null, transport: GenerationTransport? = null): Triple<ChatViewModel, FakeChatDao, Scripted> {
        val preview = AttestationRecord.preview.let { if (model != null) it.copy(model = model) else it }
        val near = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val session = ConfidentialSession(this, { activeOverride ?: near }, credentialFor = { "" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, tierDeadlineMs = TIER_WAITS,
                verifyTls = { tls?.await() ?: awaitCancellation() }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.attestation = preview
        session.lastRequestUsedE2EE = true
        session.verifyTls(near)
        stillCheckingSession = session; stillCheckingPlace = near
        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
        val scripted = Scripted(listOf(TurnResult(content = "a sealed answer")))
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { activeOverride ?: near }, credential = { "sk-test" }, session = session,
            makeTransport = { _, _, _, _, _, _, _ -> transport ?: scripted })
        return Triple(vm, dao, scripted)
    }

    /** A plain-TLS provider never waits on verdicts it does not have (iOS, NVIDIA): the send goes out. */
    @Test fun aPlainTlsSendIsNotHeldByAnotherSessionsVerifier() = runTest(dispatcher) {
        val preview = AttestationRecord.preview
        var active: Provider = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val session = ConfidentialSession(this, { active }, credentialFor = { "" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, tierDeadlineMs = TIER_WAITS,
                verifyTls = { awaitCancellation() }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.attestation = preview
        session.verifyTls(active)
        active = Provider.nvidia.copy(endpoint = "https://api.example.com/v1")
        val transport = Scripted(listOf(TurnResult(content = "hi from nvidia")))
        val vm = ChatViewModel(provider = { active }, credential = { "sk-test" }, session = session, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("hello"); advanceUntilIdle()
        assertEquals(1, transport.calls)
        assertNull(vm.state.value.error)
        session.clearDerivedState(resetCounts = true)
    }

    /**
     * WITH NO PLACE, NOTHING GOES OUT. The state used to carry a compiled default endpoint (the emulator's fake server,
     * http://10.0.2.2:8765) that send() fell back to; the composer's SendPrep gate stopped a first send, but the error
     * card's retries — search off & retry, accept a search key, retry — call send() directly and went to it in clear.
     * Flagged by the local audit (a LOW since 3910, 2026-10-13).
     */
    @Test fun withNoPlaceTheRetriesSendNothing() = runTest(dispatcher) {
        var current: Provider? = Provider.fireworks
        val endpoints = mutableListOf<String>()
        val transport = Scripted(listOf(TurnResult(content = "an answer")))
        val vm = ChatViewModel(provider = { current }, credential = { "sk-test" }, groundingKey = { "brave-key" },
            makeTransport = { _, endpoint, _, _, _, _, _ -> endpoints += endpoint; transport })
        vm.send("a question"); advanceUntilIdle()
        assertEquals(1, transport.calls)
        current = null
        vm.retryLastTurn(); advanceUntilIdle()
        vm.disableWebSearchAndRetry(); advanceUntilIdle()
        vm.acceptSearchKey("brave-key"); advanceUntilIdle()
        vm.send("another question"); advanceUntilIdle()
        assertEquals("a turn went out with no place: $endpoints", 1, transport.calls)
        assertTrue("an endpoint nobody chose: $endpoints", endpoints.none { "10.0.2.2" in it })
    }

    /** protects: a turn whose place has no model sends nothing and loses nothing, whatever the tap asked: a model can go while the gate's question is up. */
    @Test fun aTurnWithNoModelSendsNothingAndLosesNothing() = runTest(dispatcher) {
        var current = Provider.fireworks; val transport = Scripted(listOf(TurnResult(content = "an answer")))
        val vm = ChatViewModel(provider = { current }, credential = { "sk-test" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("a question"); advanceUntilIdle(); val before = vm.state.value.messages.map { it.role to it.text }
        current = current.copy(model = "", equippedModels = null)
        for (go in listOf<() -> Unit>({ assertTrue("the composer keeps it", !vm.send("another", acceptedDegrade = true)) }, { vm.retryLastTurn(acceptedDegrade = true) }, { vm.thinkHarder(vm.state.value.messages.last().id) })) {
            go(); advanceUntilIdle(); assertEquals(before, vm.state.value.messages.map { it.role to it.text }); assertTrue(vm.state.value.needsModel); vm.placeRequestShown(); assertTrue(!vm.state.value.needsModel)
        }
        assertEquals(1, transport.calls)
    }

    /**
     * A RETRY WITH NO PLACE KEEPS THE QUESTION. retry() dropped the question (state and Room) before send() found no
     * place and returned, so the question simply vanished (the local audit's re-run, 2026-10-13). It now stays, and
     * the screen is asked to say why — the composer's "no provider configured" alert.
     */
    @Test fun aRetryWithNoPlaceKeepsTheQuestionAndAsksForOne() = runTest(dispatcher) {
        var current: Provider? = Provider.fireworks
        val transport = Scripted(listOf(TurnResult(content = "an answer")))
        val vm = ChatViewModel(provider = { current }, credential = { "sk-test" }, groundingKey = { "brave-key" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("a question"); advanceUntilIdle()
        val before = vm.state.value.messages.map { it.role to it.text }
        current = null
        for (retry in listOf<() -> Unit>({ vm.retryLastTurn() }, { vm.disableWebSearchAndRetry() }, { vm.acceptSearchKey("brave-key") })) {
            retry(); advanceUntilIdle()
            assertEquals("the question went missing", before, vm.state.value.messages.map { it.role to it.text })
            assertTrue("nothing told the user why the retry did nothing", vm.state.value.needsPlace)
            vm.placeRequestShown()
            assertTrue(!vm.state.value.needsPlace)
        }
        assertEquals(1, transport.calls)
    }

    /**
     * Found on the maintainer's Pixel (2026-11-12, the device check): changing the font size rebuilt the screen and the
     * composer's attached photos were gone — the text survived (rememberSaveable), the photos were a plain remember. The
     * activity handles rotation and dark mode itself, not font scale. The draft's photos and their note live on the chat's
     * view model, which a rebuild keeps.
     */
    @Test fun theComposersPhotosLiveOnTheViewModelAndOutliveARebuild() {
        val vm = vm(object : GenerationTransport { override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<ai.teemoon.inference.Tool>, onPartial: (String) -> Unit) = error("no send") })
        assertEquals(emptyList<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>(), vm.draftImages)
        val photo = ai.teemoon.app.imaging.ImageDecodeFrame.Decoded("image/jpeg", 64, 48, byteArrayOf(1), byteArrayOf(2))
        vm.draftImages = listOf(photo); vm.draftImageNote = "note"
        assertEquals("what a rebuilt composer reads back", listOf(photo), vm.draftImages)
        assertEquals("note", vm.draftImageNote)
    }
}
