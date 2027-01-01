// protects: 2026-12-27: near.ai, the chat's second message: the reply was all there, and the chip under it said "thinking…" with a counter that never stopped.
//
// The whole turn through ChatViewModel on the E2EE v4 wire, with a server that never says the end. In the motion JVM for its OkHttp clients, as ChatTitleNearV4Test.
package ai.teemoon.app.motion

import ai.teemoon.app.ActivityState
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.app.ChatUiState
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.activityLabel
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.StubWire
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.StreamTimeouts
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TurnEndsScreenTest {
    private val dispatcher = StandardTestDispatcher()
    private val vms = ArrayList<ChatViewModel>()
    @Before fun up() = Dispatchers.setMain(dispatcher)
    @After fun down() { drain(vms, dispatcher.scheduler); vms.forEach { it.viewModelScope.cancel() }; dispatcher.scheduler.advanceUntilIdle(); Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache() }

    private val enclave = ModelEnclave()
    private val sse = "text/event-stream".toMediaType()
    private var asked = 0

    /** [text], then a comment line every 100 ms for as long as the app listens. */
    private fun keptAlive(text: String, call: okhttp3.Call) = object : ResponseBody() {
        private val body = object : okio.ForwardingSource(Buffer().writeUtf8(text)) {
            override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).let { n ->
                if (n > 0) return n
                Thread.sleep(100); if (call.isCanceled()) throw IOException("Canceled")
                sink.writeUtf8(": keep-alive\n\n"); 14
            }
        }.buffer()
        override fun contentType() = sse
        override fun contentLength() = -1L
        override fun source() = body
    }

    private val finish = ModelEnclave.chunk(emptyMap(), "stop")
    private val thinks = ModelEnclave.chunk(mapOf("reasoning_content" to "hm "))
    /** What the second message's reply says after its words, before the comments go on alone. */
    private var after = listOf(finish)
    private var end = false

    /** Every reply but the second is whole; the second has its words, [after], and then only comments. */
    private val stub = StubWire(OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request(); val answer = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("m")
        if (req.body == null) return@Interceptor answer.code(404).body("".toResponseBody(null)).build()   // the reply's signature
        val opened = enclave.open(req.header("X-Client-Pub-Key"), Buffer().also { req.body!!.writeTo(it) }.readUtf8())
        val words = ModelEnclave.chunk(mapOf("content" to "The Louvre."))
        answer.code(200).header("Content-Type", "$sse").body(if (++asked != 2) ModelEnclave.sse(listOf(words, finish), opened.session).toResponseBody(sse)
            else keptAlive(ModelEnclave.sse(listOf(words) + after, opened.session, end = end, done = false), chain.call())).build()
    }).build())
    private fun rekey(c: TeeContext) = TeeContext(c.baseUrl, c.model, c.apiKey, c.attestation.copy(sealedKey = NearSealedKey.today(enclave.edPub)), c.gpuNodeUrl, enclave.peer()).also { it.sealedModels = c.sealedModels }

    /** The chip under words that stand still, as ChatScreen and the row draw it. */
    private fun chip(s: ChatUiState, seconds: Double): String? = if (!s.isStreaming || s.isReplyFinished) null
        else activityLabel(ActivityState.of(s.isExecutingTools, s.sources.size, s.waitingOn, gateWaiting = s.waitingForVerification, busy = s.providerBusy), seconds)

    private fun TestScope.until(ms: Long, done: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { dispatcher.scheduler.runCurrent(); if (done()) return true; Thread.sleep(20) }
        return false
    }

    /** The chat with its first turn done and the second reply's words on the screen. */
    private fun TestScope.secondReply(noProgressMs: Long = StreamTimeouts.NO_PROGRESS_MS): ChatViewModel {
        val model = "deepseek-ai/TURN-ENDS-PROBE"
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val record = AttestationRecord.preview.copy(model = model, attestedModelName = model)
        val place = Provider.nearAI.copy(id = record.providerID, model = model)
        val session = ConfidentialSession(this, { place }, credentialFor = { "sk-test" },
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.verifierSettleTimeoutMs = 300; session.attestation = record; session.lastRequestUsedE2EE = true
        session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        session.dcapVerification = RecordDcapVerification(gateway = ok, model = ok)
        session.gpuAttestation = NrasVerification.Verified; session.tlsAttestation = TlsAttestation.Verified
        runCurrent()
        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = "t", timestamp = 0)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session,
            makeTransport = { permit, events, _, _ -> val endpoint = permit.place.chatCompletionsUrl; val m = permit.place.model; val tee = permit.seal?.context; OpenAiTransport(endpoint, m, apiKey = "sk-test", teeContext = tee?.let(::rekey), nearWire = stub.wire, providerName = place.name,
                newProgress = { StreamTimeouts.Progress(noProgressMs) }, onReasoningStarted = events::onModelStarted, onReplyFinished = events::onReplyFinished) }).also { vms += it }
        vm.send("what should i see in paris?"); assertTrue("precondition: the first turn ends", until(10_000) { asked == 1 && !vm.state.value.isStreaming })
        vm.send("and then?")
        assertTrue("precondition: the second reply is on the screen", until(5_000) { asked == 2 && vm.state.value.messages.last().text == "The Louvre." })
        return vm
    }
    private fun ended(vm: ChatViewModel, row: Int = -1) = vm.state.value.messages.let { it[if (row < 0) it.lastIndex else row] }.let { it.text to it.status }
    private val cut = "The Louvre." to "cutOff"

    /** near.ai as recorded: the sealed end comes with the words, and [DONE] up to 4 s later. The turn is over at the end, and its reply is whole. */
    @Test fun aReplyIsWholeAtItsSealedEnd() = runTest(dispatcher) {
        end = true; val vm = secondReply()
        assertTrue("waited for [DONE]", until(1_000) { !vm.state.value.isStreaming }); assertEquals("The Louvre." to "complete", ended(vm))
        assertTrue(vm.send("and after that?")); assertTrue("the next message waited", until(1_500) { asked == 3 })
    }

    /** The reported picture, with the shipped waits: a finished answer, and a server that never says the end. */
    @Test fun aFinishedReplyIsOverForThePersonAtOnceAndEndsByItself() = runTest(dispatcher) {
        val vm = secondReply()
        assertTrue("send is back at the finish", until(1_000) { !vm.state.value.isAnswering })
        assertEquals("no chip under it", null, chip(vm.state.value, 4.0))
        assertTrue("the turn never ended", until(StreamTimeouts.AFTER_FINISH_MS + 3_000) { !vm.state.value.isStreaming })
        assertEquals("the words stay, and are not called whole", cut, ended(vm)); assertEquals("no error card", null, vm.state.value.error)
    }

    /** protects: send is back, so a message sent now is not lost: it goes once the end is given up. */
    @Test fun aMessageSentWhileTheEndIsAwaitedGoesOut() = runTest(dispatcher) {
        val vm = secondReply()
        assertTrue(until(1_000) { !vm.state.value.isAnswering })
        assertTrue("send refused", vm.send("and after that?"))
        assertTrue("the third message was never answered", until(StreamTimeouts.AFTER_FINISH_MS + 6_000) { asked == 3 && !vm.state.value.isTurnUnderWay })
        assertEquals(listOf("user", "assistant", "user", "assistant", "user", "assistant"), vm.state.value.messages.map { it.role })
        assertEquals(cut, ended(vm, 3)); assertEquals("The Louvre." to "complete", ended(vm))
    }

    /** protects: words that stand still are not "thinking…": the chip names who is waited for, and the turn ends at its limit. */
    @Test fun wordsThatStandStillWaitForTheProviderAndEnd() = runTest(dispatcher) {
        after = emptyList(); val vm = secondReply(noProgressMs = 2_000)
        assertEquals("waiting for near.ai… 4s", chip(vm.state.value, 4.0)); assertTrue(vm.state.value.isAnswering)
        assertTrue("the turn never ended", until(6_000) { !vm.state.value.isStreaming })
        assertEquals(cut, ended(vm)); assertEquals("no error card", null, vm.state.value.error)
    }

    /** protects: reasoning that is really being written after words still says so. */
    @Test fun reasoningAfterWordsSaysThinking() = runTest(dispatcher) {
        after = listOf(thinks); val vm = secondReply(noProgressMs = 2_000)
        assertTrue(until(1_000) { chip(vm.state.value, 4.0) == "thinking… 4s" })
        assertTrue(until(6_000) { !vm.state.value.isStreaming }); assertEquals(cut, ended(vm))
    }
}
