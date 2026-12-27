// ports: teemoonTests/PendingReplyPhaseTests.swift (iOS v1.3.0)
//
// S32 (the maintainer 2026-11-07, seen on this Pixel): since S30 prepareTurn can hold a send up to 15 s, and the reply
// placeholder read "thinking…" the whole time although nothing had been sent — the log showed the tap at 28.796, the
// last check at 30.626 and the request's first bytes at 30.791. While the gate holds the send it reads "waiting for
// verification…"; then "waiting for <provider>…" until the model's first text, and "thinking…" only from there (2026-12-26). A plain-TLS or on-device turn never waits at the gate
// and never shows the waiting label. An engine load line keeps priority. TLA+ ThinkingOnlyAfterSend,
// WaitingOnlyWhenTheGateCanHold.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingReplyPhaseTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache() }

    // the rule

    @Test fun aHeldGateReadsWaitingForVerification() {
        assertEquals(PendingReplyPhase.WAITING_FOR_VERIFICATION, PendingReplyPhase.of(gateWaiting = true, loadLine = null, thinkingHarder = false))
        assertEquals("a think harder waits at the gate like any send", PendingReplyPhase.WAITING_FOR_VERIFICATION,
            PendingReplyPhase.of(gateWaiting = true, loadLine = null, thinkingHarder = true))
    }

    @Test fun afterTheGateItWaitsForTheProviderThenThinks() {
        assertEquals(PendingReplyPhase.WAITING_FOR_PROVIDER, PendingReplyPhase.of(gateWaiting = false, loadLine = null, thinkingHarder = false, waitingOn = "near.ai"))
        assertEquals(PendingReplyPhase.WAITING_FOR_PROVIDER, PendingReplyPhase.of(gateWaiting = false, loadLine = null, thinkingHarder = true, waitingOn = "near.ai"))
        assertEquals("the gate first", PendingReplyPhase.WAITING_FOR_VERIFICATION, PendingReplyPhase.of(gateWaiting = true, loadLine = null, thinkingHarder = false, waitingOn = "near.ai"))
        assertEquals(PendingReplyPhase.THINKING, PendingReplyPhase.of(gateWaiting = false, loadLine = null, thinkingHarder = false))
        assertEquals(PendingReplyPhase.THINKING_HARDER, PendingReplyPhase.of(gateWaiting = false, loadLine = null, thinkingHarder = true))
    }

    @Test fun aModelLoadLineWins() {
        assertEquals(PendingReplyPhase.LOADING_MODEL, PendingReplyPhase.of(gateWaiting = false, loadLine = "loading", thinkingHarder = false))
        assertEquals(PendingReplyPhase.LOADING_MODEL, PendingReplyPhase.of(gateWaiting = true, loadLine = "loading", thinkingHarder = true))
        assertEquals(ActivityState.LoadingModel("loading"), ActivityState.of(false, 0, loadLine = "loading", gateWaiting = true))
    }

    /** The approved words (the maintainer 2026-11-07T22:37:08Z, the ellipsis 22:46Z), with U+2026. No clock. */
    @Test fun theWaitingLabelSaysExactlyThis() {
        assertEquals("waiting for verification…", activityLabel(ActivityState.WaitingForVerification, null))
        assertEquals("waiting for verification…", activityLabel(ActivityState.WaitingForVerification, 9.0))
        assertEquals(ActivityState.WaitingForVerification, ActivityState.of(false, 0, gateWaiting = true))
        assertEquals(ActivityState.Thinking, ActivityState.of(false, 0, gateWaiting = false))
    }

    // through the chat

    private class Recorder(val onRun: () -> Unit) : GenerationTransport {
        var calls = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            onRun(); calls++; onPartial("an answer"); return TurnResult(content = "an answer")
        }
    }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    /** near.ai, every verdict in and verified except TLS, which answers when [tls] completes: prepareTurn holds the send. */
    private fun kotlinx.coroutines.test.TestScope.heldChat(tls: CompletableDeferred<TlsAttestation>, transport: (ai.teemoon.inference.StreamCallbacks) -> GenerationTransport): ChatViewModel {
        val model = "zai-org/S32-HELD-PROBE"
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val record = AttestationRecord.preview.copy(model = model)
        val near = Provider.nearAI.copy(id = record.providerID, model = model)
        val session = ConfidentialSession(this, { near }, credentialFor = { "" }, services = ConfidentialSession.Services(skipLiveAttestation = true,
            directBase = { "https://model.example" }, verifyTls = { tls.await() }, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.attestation = record; session.lastRequestUsedE2EE = true
        session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        session.gpuAttestation = NrasVerification.Verified
        session.verifyTls(near)
        return ChatViewModel(provider = { near }, credential = { "sk-test" }, session = session, makeTransport = { _, _, _, _, events, _, _ -> transport(events) })
    }
    private fun kotlinx.coroutines.test.TestScope.held(tls: CompletableDeferred<TlsAttestation>, atSend: MutableList<Boolean>): Pair<ChatViewModel, Recorder> {
        lateinit var vm: ChatViewModel
        val transport = Recorder { atSend += vm.state.value.waitingForVerification }
        vm = heldChat(tls) { transport }
        return vm to transport
    }

    /**
     * protects: the maintainer, 2026-12-26: the chip says "thinking…" only once the model has really started. Every label the turn shows, in
     * order: the gate, the request out, its headers (no change), the first reasoning, a stall, a search, the follow-up request, its reasoning.
     */
    @Test fun thinkingShowsOnlyFromTheModelsFirstText() = runTest(dispatcher) {
        val tls = CompletableDeferred<TlsAttestation>(); val steps = List(8) { CompletableDeferred<Unit>() }
        lateinit var vm: ChatViewModel
        val shown = ArrayList<String>()
        fun note() { val s = vm.state.value; if (s.isStreaming) label(s).let { if (shown.lastOrNull() != it) shown += it } }
        var request = 0
        vm = heldChat(tls) { events -> object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult = error("the headers-aware one is called")
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onResponse: () -> Unit, onPartial: (String) -> Unit): TurnResult {
                if (++request == 1) {
                    steps[0].await(); onResponse()
                    steps[1].await(); events.onModelStarted()      // the first reasoning text (OpenAiTransport.onReasoningStarted)
                    steps[2].await(); events.onQueriesFound(listOf("q"))
                    steps[3].await(); events.onToolExecutionEnded()
                    return TurnResult(content = "", toolCalls = mapOf(0 to ai.teemoon.inference.ToolCallState("c", "no_such_tool", "{}")))
                }
                steps[4].await(); onResponse()
                steps[5].await(); events.onModelStarted()
                steps[6].await(); onPartial("an answer"); return TurnResult(content = "an answer")
            }
        } }
        val watch = backgroundScope.launch { vm.state.collect { note() } }
        vm.send("hello"); runCurrent()
        val gate = "waiting for verification…"; val wait = "waiting for near.ai…"; val at = ArrayList<String>()
        fun now() { runCurrent(); at += label(vm.state.value) }
        now(); tls.complete(TlsAttestation.Verified); dispatcher.scheduler.advanceTimeBy(1_000); now()
        assertEquals("precondition: the request is out", 1, request)
        dispatcher.scheduler.advanceTimeBy(20_000); now()
        for (s in steps.take(3)) { s.complete(Unit); now() }
        steps[3].complete(Unit); now(); assertEquals("precondition: the follow-up is out", 2, request)
        for (s in steps.slice(4..5)) { s.complete(Unit); now() }
        assertEquals("at each step", listOf(gate, wait, wait, wait, "thinking…", "searching…", wait, wait, "thinking…"), at)
        assertEquals("and nothing between", listOf(gate, wait, "thinking…", "searching…", wait, "thinking…"), shown)
        steps[6].complete(Unit); advanceUntilIdle(); watch.cancel()
        assertEquals("an answer", vm.state.value.messages.last().text); assertEquals(null, vm.state.value.waitingOn)
    }
    /** conformance/vendor/turnends.json `chip`: what was written last decides; words standing still are no thought (2026-12-27). */
    @Test fun theChipSaysWhatTheKitSays() = runTest(dispatcher) {
        val kit = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResourceAsStream("/turnends.json")!!.reader().readText()).jsonObject
        for (case in kit["chip"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }) {
            val wrote = case["wrote"]!!.jsonArray.map { it.jsonPrimitive.content }; val drawn = case["textDrawn"]!!.jsonPrimitive.content == "true"; val end = CompletableDeferred<Unit>()
            val vm = ChatViewModel(provider = { Provider.fireworks }, credential = { "sk-test" }, makeTransport = { _, _, _, _, events, _, _ -> object : GenerationTransport {
                override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                    var text = ""
                    for (w in wrote) if (w == "reasoning") events.onModelStarted() else { text += "word "; if (drawn) onPartial(text) }
                    end.await(); return TurnResult(content = "word ")
                }
            } })
            vm.send("hello"); runCurrent()
            assertEquals("$case", if (case["says"]!!.jsonPrimitive.content == "waiting") "waiting for ${Provider.fireworks.name}…" else "thinking…", label(vm.state.value))
            end.complete(Unit); advanceUntilIdle()
        }
    }

    private fun label(s: ChatUiState) = activityLabel(ActivityState.of(s.isExecutingTools, s.sources.size, s.waitingOn, gateWaiting = s.waitingForVerification, busy = s.providerBusy), null)

    /** The bug: during a held prepareTurn the placeholder read "thinking…". From the tap on it reads waiting; once the request leaves, the provider's wait. */
    @Test fun aHeldGateReadsWaitingFromTheTapAndTheProviderOnceTheRequestLeaves() = runTest(dispatcher) {
        val tls = CompletableDeferred<TlsAttestation>()
        val atSend = mutableListOf<Boolean>()
        val (vm, transport) = held(tls, atSend)
        vm.send("hello")
        assertTrue("the tap's own frame read thinking", vm.state.value.waitingForVerification)
        dispatcher.scheduler.advanceTimeBy(2_000); runCurrent()
        assertEquals("precondition: the gate holds the send", 0, transport.calls)
        assertTrue("a held gate read thinking", vm.state.value.waitingForVerification)
        assertTrue("the placeholder is the streaming row, never a didn't-finish one", vm.state.value.messages.last().let { it.role == "assistant" && it.streaming && it.marker == null })
        tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        assertEquals(1, transport.calls)
        assertEquals("the request left under the waiting label", listOf(false), atSend)
        assertFalse(vm.state.value.waitingForVerification)
    }

    /**
     * The device journey anUnavailableE2EEKeyRefusesTheSendAndSaysNothingWasSent, on a virtual clock: the seeded session (the
     * verdict allows, no record can land) with near.ai's tier list not seen yet, as a fresh install has it. The refusal shows
     * 15 s after the tap; it came at 30 s, past the journey's 25 s, still reading "waiting for verification…".
     */
    @Test fun aSendWithNoKeyIsRefusedFifteenSecondsAfterTheTap() = runTest(dispatcher) {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.tierListSeenOverride = false
        try {
            val near = Provider.nearAI
            val session = ConfidentialSession(this, { near }, credentialFor = { "" }, services = ConfidentialSession.Services(tierDeadlineMs = null,
                now = { java.time.Instant.ofEpochMilli(dispatcher.scheduler.currentTime) }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()),
                trustSeeds = object : ai.teemoon.confidential.TrustSeedSource {
                    override val verdict = ai.teemoon.confidential.TrustSeedSource.Verdict(ai.teemoon.confidential.AttestationState.OK, suppressLiveAttestation = true)
                })
            val transport = Recorder {}
            val vm = ChatViewModel(provider = { near }, credential = { "sk-test" }, session = session, makeTransport = { _, _, _, _, _, _, _ -> transport })
            vm.send("seal-me-or-refuse")
            dispatcher.scheduler.advanceTimeBy(14_900); runCurrent()
            assertTrue("precondition: still waiting for the key", vm.state.value.waitingForVerification)
            dispatcher.scheduler.advanceTimeBy(600); runCurrent()
            assertFalse("still waiting past the key wait", vm.state.value.waitingForVerification)
            assertTrue("no refusal shown: ${vm.state.value.error}", vm.state.value.error.orEmpty().contains("nothing was sent"))
            assertFalse(vm.state.value.isStreaming)
            advanceUntilIdle()
            assertEquals("a refusal never becomes a send", 0, transport.calls)
        } finally { NearAIModelCatalog.tierListSeenOverride = null }
    }

    /** A plain-TLS provider's gate never waits: the label never shows, not for a frame. */
    @Test fun aPlainTlsProviderNeverShowsTheWaitingLabel() = runTest(dispatcher) {
        val atSend = mutableListOf<Boolean>()
        lateinit var vm: ChatViewModel
        val transport = Recorder { atSend += vm.state.value.waitingForVerification }
        val fireworks = Provider.fireworks.copy(endpoint = "https://api.example.com/v1")
        vm = ChatViewModel(provider = { fireworks }, credential = { "sk-test" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("hello")
        assertFalse("a plain-TLS send showed the waiting label", vm.state.value.waitingForVerification)
        advanceUntilIdle()
        assertEquals(1, transport.calls); assertEquals(listOf(false), atSend)
    }

    /** An on-device turn never waits at the gate: no waiting label. */
    @Test fun anOnDeviceTurnNeverShowsTheWaitingLabel() = runTest(dispatcher) {
        val atSend = mutableListOf<Boolean>()
        lateinit var vm: ChatViewModel
        val transport = Recorder { atSend += vm.state.value.waitingForVerification }
        val phone = Provider.fireworks.copy(id = "on-device-probe", localModelID = "gemma-probe")
        assertTrue("precondition: on-device", phone.isLocal)
        vm = ChatViewModel(provider = { phone }, credential = { "" }, makeTransport = { _, _, _, _, _, _, _ -> transport })
        vm.send("hello")
        assertFalse("an on-device send showed the waiting label", vm.state.value.waitingForVerification)
        assertEquals("the phone's own model has no provider to wait for", null, vm.state.value.waitingOn)
        advanceUntilIdle()
        assertEquals(listOf(false), atSend)
    }
}
