// protects: "the app waits and tries again when near.ai is overloaded" (docs/SDK_ADOPTION.md, section 14;
// iOS port pending (1.2.2)), on the shipped transport over a scripted network: the wait near.ai names is read from the answer's headers, and
// each try is built and encrypted afresh, with a key pair of its own. The turn's rules are BusyRetryTest's.
//
// In the motion JVM (testDebugMotionCheck), as EffortResendGateTest: it builds real OkHttp clients, which fail under Paparazzi's layoutlib.
package ai.teemoon.app.motion

import androidx.lifecycle.viewModelScope
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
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
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.withPeer
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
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
class BusyRetryWireTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val logger = TurnWarnings.logger
    private val vms = ArrayList<ChatViewModel>()
    @Before fun up() { TurnWarnings.logger = {}; Dispatchers.setMain(dispatcher) }
    @After fun down() { drain(vms, dispatcher.scheduler); vms.forEach { it.viewModelScope.cancel() }; dispatcher.scheduler.advanceUntilIdle(); TurnWarnings.logger = logger; Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache() }

    private val model = "zai-org/BUSY-WIRE"
    private val record = AttestationRecord.preview.copy(model = model)
    private val near = Provider.nearAI.copy(id = record.providerID, model = model)
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    private class Seen(val clientKey: String?, val body: String, val question: String, val at: Long)

    @Test fun eachTryIsEncryptedAfreshAfterTheWaitTheHeadersName() = runTest(dispatcher) {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val session = ConfidentialSession(backgroundScope, { near }, credentialFor = { "" }, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt })).also {
            it.attestation = record; it.lastRequestUsedE2EE = true; it.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
            it.dcapVerification = RecordDcapVerification(upToDate, upToDate); it.gpuAttestation = NrasVerification.Verified; it.tlsAttestation = TlsAttestation.Verified
            assertEquals(TrustSendPolicy.ALLOW, it.sendPolicy)
        }
        val seen = java.util.Collections.synchronizedList(ArrayList<Seen>()); val enclave = ModelEnclave()
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            fun answer(status: Int, type: String, body: String, vararg headers: Pair<String, String>) = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x")
                .header("Content-Type", type).apply { headers.forEach { (k, v) -> header(k, v) } }.body(body.toResponseBody(type.toMediaType())).build()
            if ("/signature/" in chain.request().url.encodedPath) return@Interceptor answer(404, "application/json", "{}")   // the receipt, after the turn
            val key = chain.request().header("X-Client-Pub-Key"); val body = okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            val opened = enclave.open(key, body)
            seen += Seen(key, body, opened.plaintext, testScheduler.currentTime)
            val busy = """{"error":{"message":"The service is temporarily overloaded. Please retry with exponential backoff."}}"""
            when (seen.size) {
                1 -> answer(429, "application/json", busy, "Retry-After-Ms" to "1500", "Retry-After" to "9")
                2 -> answer(503, "application/json", busy, "Retry-After" to "3")
                else -> answer(200, "text/event-stream", opened.answer("ok"))
            }
        }).build()
        val dao = FakeChatDao().apply { threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { near }, credential = { "sk-test" }, session = session, generatedTitlesEnabled = { false },
            makeTransport = { permit, _, _, _ -> val p = permit.place; val tee = permit.seal?.context; OpenAiTransport(p.chatCompletionsUrl, p.model, apiKey = "k", client = client,
                teeContext = tee?.withPeer(enclave.peer()), nearWire = StubWire(client).wire, providerName = p.name, sleepMs = {}) }).also { vms += it }
        vm.send("hello")
        for (i in 0 until 2_000) { advanceUntilIdle(); if (!vm.state.value.isStreaming) break; Thread.sleep(5) }   // the transport answers from its own threads
        assertFalse(vm.state.value.isStreaming)
        assertEquals("${vm.state.value.error}", "ok", vm.state.value.messages.last().text)
        assertEquals("near.ai's waits, in ms, the finer header first", listOf(1_500L, 3_000L), seen.zipWithNext { a, b -> b.at - a.at })
        assertEquals("three requests, each with a key pair of its own", 3, seen.map { it.clientKey }.toSet().size)
        assertEquals("and no ciphertext twice", 3, seen.map { it.body }.toSet().size)
        assertTrue("the same question each time, readable only to the enclave", seen.all { "hello" in it.question && "hello" !in it.body })
    }
}
