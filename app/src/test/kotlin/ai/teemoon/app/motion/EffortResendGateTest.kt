// protects: a deleted, edited or re-keyed place gets nothing more, and a request is never sealed past a check that changed
// a provider that refuses the effort field answers HTTP 400 and the turn is sent once more without it, up to a second
// later, and that second request went out on what was read before the first (docs/SDK_ADOPTION.md, section 4, row 7b). The real transport over a
// scripted network; iOS port pending (1.2.2).
//
// In the motion JVM (testDebugMotionCheck), as RefusedSealedSendTest: it builds real OkHttp clients, which fail under Paparazzi's layoutlib.
package ai.teemoon.app.motion

import androidx.lifecycle.viewModelScope
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.app.ChatTitlesThisLaunch
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.SendRefusalCopy
import ai.teemoon.app.ReplyMarkerCopy
import ai.teemoon.app.TurnWarnings
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.StubWire
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.withPeer
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.ReasoningControl
import ai.teemoon.inference.ReasoningEffort
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EffortResendGateTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val logger = TurnWarnings.logger
    @Before fun up() { TurnWarnings.logger = {}; Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset(); ReasoningEffort.forgetRefusals() }
    private val vms = ArrayList<ChatViewModel>()
    @After fun down() { drain(vms, dispatcher.scheduler); vms.forEach { it.viewModelScope.cancel() }; dispatcher.scheduler.advanceUntilIdle(); TurnWarnings.logger = logger; Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache(); ReasoningEffort.forgetRefusals() }

    private val model = "zai-org/EFFORT-RESEND"
    private val record = AttestationRecord.preview.copy(model = model)
    private val rotated = record.copy(gpuNonce = "rotated", fetchedAt = record.fetchedAt.plusSeconds(30))
    private val near = Provider.nearAI.copy(id = record.providerID, model = model)
    private val plain = Provider.fireworks
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    private fun pass(s: ConfidentialSession, r: AttestationRecord) {
        s.attestation = r; s.lastRequestUsedE2EE = true; s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        s.dcapVerification = RecordDcapVerification(upToDate, upToDate); s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
    }
    private fun TestScope.verified(): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return ConfidentialSession(backgroundScope, { near }, credentialFor = { "" }, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt })).also { pass(it, record); assertEquals(TrustSendPolicy.ALLOW, it.sendPolicy) }
    }

    /** The network: refuses the effort field, and [meanwhile] happens before that answer is read; anything else gets "ok". */
    private inner class Net(val meanwhile: () -> Unit) {
        val sealedWith = ArrayList<AttestationRecord?>()
        private val enclave = ModelEnclave()
        fun transport(place: Provider, tee: TeeContext?): GenerationTransport {
            ReasoningControl.note(ReasoningControl.Effort(null), place)
            val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                fun answer(status: Int, type: String, body: String) = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x").header("Content-Type", type).body(body.toResponseBody(type.toMediaType())).build()
                if ("/signature/" in chain.request().url.encodedPath) return@Interceptor answer(404, "application/json", "{}")   // the receipt, after the turn
                val n = synchronized(sealedWith) { sealedWith += tee?.attestation; sealedWith.size }
                val (status, type, body) = when {
                    n == 1 -> { meanwhile(); Triple(400, "application/json", """{"error":"Invalid reasoning effort."}""") }
                    tee != null -> Triple(200, "text/event-stream", enclave.open(chain.request().header("X-Client-Pub-Key"), okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()).answer("ok"))
                    else -> Triple(200, "text/event-stream", "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
                }
                answer(status, type, body)
            }).build()
            return OpenAiTransport(place.chatCompletionsUrl, place.model, apiKey = "k", client = client,
                // sealed to a key the test can open; a context of its own, so the word left for the transport is not read: only the turn's own read can stop it
                teeContext = tee?.withPeer(enclave.peer()), nearWire = tee?.let { StubWire(client).wire },
                providerName = place.name, sleepMs = {}, effort = ReasoningEffort.For(ReasoningEffort.FAST, place))
        }
    }
    /** The transport answers from its own threads. */
    private fun TestScope.settled(done: () -> Boolean) { for (i in 0 until 2_000) { advanceUntilIdle(); if (done()) break; Thread.sleep(5) }; advanceUntilIdle(); assertTrue("it ended", done()) }

    private class Case(val what: String, val near: Boolean, val requests: Int, val said: String?, val change: (Setup) -> Unit)
    private class Setup(val session: ConfidentialSession?) { @Volatile var stands = true; @Volatile var key = 1 }

    @Test fun theSecondRequestReadsEverythingAgain() = runTest(dispatcher) {
        val cases = listOf(
            Case("nothing changed", false, 2, null) {},
            Case("deleted or moved", false, 1, ReplyMarkerCopy.CUT_SHORT) { it.stands = false },
            Case("another key", false, 1, ReplyMarkerCopy.CUT_SHORT) { it.key = 2 },
            Case("nothing changed", true, 2, null) {},
            Case("deleted or moved", true, 1, ReplyMarkerCopy.CUT_SHORT) { it.stands = false },
            Case("another key", true, 1, ReplyMarkerCopy.CUT_SHORT) { it.key = 2 },
            Case("a check failed", true, 1, null) { it.session!!.dcapVerification = RecordDcapVerification(upToDate, DcapVerification.Failed("signature invalid")) },
            Case("near.ai's next record, passing", true, 2, null) { pass(it.session!!, rotated) },
            Case("near.ai's next record, no key", true, 1, SendRefusalCopy.CHECKS_CHANGED_MID_TURN) { pass(it.session!!, rotated.copy(sealedKey = null)) })
        for (c in cases) {
            ReasoningEffort.forgetRefusals()
            val at = "${c.what}, ${if (c.near) "near.ai" else "plain"}"; val place = if (c.near) near else plain
            val setup = Setup(if (c.near) verified() else null); val net = Net { c.change(setup) }
            val dao = FakeChatDao().apply { threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
            val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = setup.session, generatedTitlesEnabled = { false },
                keyRevision = { setup.key }, placeStands = { setup.stands }, makeTransport = { permit, _, _, _ -> val p = permit.place; val tee = permit.seal?.context; net.transport(p, tee) }).also { vms += it }
            vm.send("hello"); settled { !vm.state.value.isStreaming }
            assertEquals(at, c.requests, net.sealedWith.size)
            if (c.requests == 1) {
                assertFalse("$at: said, and never 'nothing was sent': ${vm.state.value.error}", vm.state.value.error.isNullOrBlank() || "nothing was sent" in vm.state.value.error.orEmpty())
                c.said?.let { assertEquals(at, it, vm.state.value.error) }
            } else {
                assertEquals("$at: ${vm.state.value.error}", "ok", vm.state.value.messages.last().text)
                if (c.near) assertTrue("$at: sealed to the record the gate read last", net.sealedWith[1] === setup.session!!.attestation)
            }
        }
    }

    /** The title request has the same second, and is nobody's but the turn's place's. */
    @Test fun theTitlesSecondRequestReadsEverythingAgain() = runTest(dispatcher) {
        for ((what, change) in mapOf<String, (Setup) -> Unit>("nothing changed" to {}, "deleted or moved" to { it.stands = false }, "another key" to { it.key = 2 },
            "a check failed" to { it.session!!.dcapVerification = RecordDcapVerification(upToDate, DcapVerification.Failed("signature invalid")) },
            "near.ai's next record, passing" to { pass(it.session!!, rotated) })) {
            ReasoningEffort.forgetRefusals(); ChatTitlesThisLaunch.reset()
            val setup = Setup(verified()); val net = Net { change(setup) }
            val dao = FakeChatDao().apply { threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
            val answered = object : GenerationTransport {
                override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                    onPartial("The Louvre."); return TurnResult(content = "The Louvre.", finishReason = "stop", report = ai.teemoon.inference.TurnReport(isE2eeActive = true))
                }
            }
            var working = false; var worked = false
            val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { near }, credential = { "sk-test" }, session = setup.session, generatedTitlesEnabled = { true },
                keyRevision = { setup.key }, placeStands = { setup.stands }, makeTransport = { _, _, _, _ -> answered },
                makeTitleTransport = { permit -> val p = permit.place; val tee = permit.seal?.context; net.transport(p, tee) }).also { vms += it; it.onTitleWork = { on -> working = on; if (on) worked = true } }
            vm.send("hello"); settled { worked && !working }
            assertEquals("$what ${vm.state.value.titleRequestDebugInfo?.responseBody}", if (what == "nothing changed" || what.endsWith("passing")) 2 else 1, net.sealedWith.size)
            if (net.sealedWith.size == 2) assertTrue("$what: sealed to the record the gate read last", net.sealedWith[1] === setup.session!!.attestation)
        }
    }
}
