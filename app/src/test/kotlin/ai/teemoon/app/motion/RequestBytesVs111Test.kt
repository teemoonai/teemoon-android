// android-only: the request BYTES 1.1.2 sends equal 1.1.1's
// (sealed and plain bodies against v1.1.1-3919, with a mutant that goes red).
// It stands in for the release's device cache gate under "gates follow the diff": that gate runs only when the bytes
// change, and this is how a diff shows whether they do.
//
// The path is the app's: ChatViewModel.send / thinkHarder → GenerationEngine → OpenAiTransport (makeBody, and for
// near.ai the seal) → an OkHttp client whose one interceptor stands in for the network. The transport is built
// exactly as AppState.transportFor builds it (the line is the same at beta/1.1.1-3919.2 and release/1.1.2); only the
// client is the test's. Plain bodies are the bytes the interceptor received. A sealed body's wire bytes are fresh
// ciphertext on every send, so near.ai's case is the PLAINTEXT handed to the seal — the transport reports it as
// requestBodyJson (its prettyBody), and every plain case checks that report against its own wire bytes first.
//
// Pinned: the clock (ChatViewModel's `now`, so message ids, the turns' "[Sent at …]" notes and their order), the zone
// (Asia/Kolkata, a fixed +05:30 with no DST, so the PRIVATE tier's zone line cannot drift with the season), the
// locale, the keys (fake), and the system prompt (AppSettings.DEFAULT_SYSTEM_PROMPT, with its {{date}}). The DAY is
// the one thing neither tree can pin: resolvePromptTemplates and the search tool's "Today is …" read the wall clock
// with no seam (ZonedDateTime.now / Instant.now in ChatViewModel.send). Both trees replace that day, spelled by this
// file's own formatter ("EEEE, MMMM d, yyyy", English, in the local zone and in UTC), with «TODAY» before recording
// or comparing — so a change to how production spells the day still shows as a difference.
//
// Record: REQUEST_BYTES_RECORD=1 writes each case to src/test/resources/requestbytes/<RECORD_AS>/<case>.json.
// The committed baseline (1.1.1) was recorded by this file in a worktree at beta/1.1.1-3919.2.
package ai.teemoon.app.motion

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import ai.teemoon.app.*

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.hexToBytesOrNull
import ai.teemoon.confidential.toHex
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.ReasoningControl
import ai.teemoon.inference.ReasoningEffort
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
class RequestBytesVs111Test {
    private val dispatcher = StandardTestDispatcher()
    private val savedZone = TimeZone.getDefault()
    private val savedLocale = Locale.getDefault()

    @Before fun up() {
        Dispatchers.setMain(dispatcher)
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE))
        Locale.setDefault(Locale.US)
        ReasoningEffort.forgetRefusals()
    }
    // Teardown: each ChatViewModel's viewModelScope runs on Dispatchers.Main; its work is drained (MotionDrain), then the scope is
    // cancelled and the dispatcher drained before resetMain(),
    // or a job left behind fails a later test in this JVM with a Dispatchers.Main error (trust review LOW, 2026-12-18).
    private val vms = ArrayList<ChatViewModel>()
    private fun closeViewModels() { drain(vms, dispatcher.scheduler); vms.forEach { it.viewModelScope.cancel() }; vms.clear(); dispatcher.scheduler.advanceUntilIdle() }
    @After fun down() {
        closeViewModels()
        Dispatchers.resetMain()
        TimeZone.setDefault(savedZone); Locale.setDefault(savedLocale)
        NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache()
    }

    // MARK: - The wire

    /** One request as it left: its URL, headers and bytes. */
    private class Sent(val url: String, val headers: Map<String, String>, val bytes: ByteArray)

    /** What the stand-in server answers the Nth chat request of a chat with. */
    private sealed interface Reply {
        data class Text(val text: String) : Reply
        /** A web_search call (keyless, so the tool answers from its own refusal and nothing leaves the JVM). */
        data class Search(val query: String) : Reply
        /** near.ai: the answer sealed to the client key the request carried (near.ai's v4 stream). */
        data class Sealed(val text: String) : Reply
    }

    private class Server(val script: (Int) -> Reply) : Interceptor {
        val sent = ArrayList<Sent>()
        /** The model a sealed request is for. */
        val enclave = ai.teemoon.confidential.ModelEnclave()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            if (req.method != "POST" || !req.url.encodedPath.endsWith("/chat/completions")) return respond(chain, 404, "application/json", "{}")
            val bytes = Buffer().also { req.body!!.writeTo(it) }.readByteArray()
            sent += Sent(req.url.toString(), req.headers.toMap(), bytes)
            // No "id" in any answer: no completion id, so no late signature fetch.
            return when (val r = script(sent.size)) {
                is Reply.Text -> respond(chain, 200, "text/event-stream",
                    "data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":${q(r.text)}}}]}\n\n" +
                        "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
                is Reply.Search -> respond(chain, 200, "text/event-stream",
                    "data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call-1\",\"type\":\"function\"," +
                        "\"function\":{\"name\":\"web_search\",\"arguments\":${q("{\"query\":${q(r.query)}}")}}}]}}]}\n\n" +
                        "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n")
                is Reply.Sealed -> {
                    respond(chain, 200, "text/event-stream", enclave.open(req.header("X-Client-Pub-Key"), String(bytes)).answer(r.text))
                }
            }
        }
        private fun respond(chain: Interceptor.Chain, code: Int, type: String, body: String) = Response.Builder().request(chain.request())
            .protocol(Protocol.HTTP_1_1).code(code).message("ok").header("Content-Type", type).body(body.toResponseBody(type.toMediaType())).build()
        private fun q(s: String) = Json.encodeToString(JsonElement.serializer(), kotlinx.serialization.json.JsonPrimitive(s))
    }

    /** One chat: a view model wired as MainActivity wires it, with AppState.transportFor's OpenAiTransport over [server]. */
    private class Chat(val vm: ChatViewModel, val server: Server, var clock: Long)

    private fun chat(place: Provider, server: Server, groundingKey: String? = null, session: ConfidentialSession? = null): Chat {
        val client = OkHttpClient.Builder().addInterceptor(server).build()
        lateinit var c: Chat
        val vm = ChatViewModel(provider = { place }, credential = { FAKE_KEY }, groundingKey = { groundingKey }, session = session,
            systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, now = { c.clock },
            reasoningControl = { ReasoningControl.resolve(it, null, null) },
            // AppState.transportFor's cloud branch, argument for argument; the client is the only addition.
            makeTransport = { permit, _, effort, affinityID -> val endpoint = permit.place.chatCompletionsUrl; val model = permit.place.model; val context = permit.seal?.context;
                OpenAiTransport(endpoint, model, apiKey = FAKE_KEY, authHeaderName = place.authHeaderName,
                    client = client, nearWire = ai.teemoon.confidential.StubWire(client).wire, teeContext = context?.let { TeeContext(it.baseUrl, it.model, it.apiKey, it.attestation, it.gpuNodeUrl, server.enclave.peer()) }, extraParams = place.extraParams, providerName = place.name,
                    effort = effort?.let { ReasoningEffort.For(it, place) }, affinityID = affinityID)
            })
        vms += vm
        c = Chat(vm, server, CLOCK0)
        return c
    }

    /** The transport runs on Dispatchers.IO: step the test clock and wait on the real one until the turn has ended. */
    private fun TestScope.settle(c: Chat, requests: Int) {
        repeat(1_000) {
            advanceUntilIdle()
            val s = c.vm.state.value
            if (c.server.sent.size >= requests && !s.isStreaming) {
                assertEquals("the turn failed: ${s.error}", null, s.error)
                return
            }
            Thread.sleep(5)
        }
        fail("the turn never ended: ${c.server.sent.size} of $requests requests, streaming ${c.vm.state.value.isStreaming}, error ${c.vm.state.value.error}")
    }

    private fun TestScope.send(c: Chat, text: String, requests: Int) { c.vm.send(text); settle(c, requests); c.clock += 60_000 }
    private fun TestScope.thinkHarder(c: Chat, requests: Int) {
        val reply = c.vm.state.value.messages.last { it.role == "assistant" }.id
        assertTrue("think harder is offered on the reply", c.vm.canThinkHarder(reply))
        c.vm.thinkHarder(reply); settle(c, requests); c.clock += 60_000
    }

    /** The plaintext the transport reported for the last request (its prettyBody: what makeBody returned). */
    private fun reported(c: Chat): ByteArray = c.vm.state.value.lastRequestDebugInfo!!.requestBodyJson!!.toByteArray(Charsets.UTF_8)

    /** A plain chat's request: the wire bytes, after checking the transport's report says the same bytes. */
    private fun plain(c: Chat, index: Int): ByteArray {
        val wire = c.server.sent[index].bytes
        if (index == c.server.sent.size - 1) assertTrue("the reported body is the wire body", wire.contentEquals(reported(c)))
        assertFalse("a plain request carries no E2EE header", c.server.sent[index].headers.keys.any { it.startsWith("X-Client-Pub-Key", ignoreCase = true) })
        return wire
    }

    // MARK: - The cases

    private val cases = LinkedHashMap<String, ByteArray>()

    /** Every case, in a fixed order. Each block is one chat. */
    private fun TestScope.runAll() {
        // Fireworks' preset, search off (no Brave key: the keyless tool still rides, so the model can say it wanted the web).
        run {
            val c = chat(Provider.fireworks, Server { n -> Reply.Text("answer $n") })
            send(c, "why is the sky blue?", 1); cases["fireworks-1-first"] = plain(c, 0)
            send(c, "and sunsets?", 2); cases["fireworks-2-second"] = plain(c, 1)
            thinkHarder(c, 3); cases["fireworks-3-think-harder"] = plain(c, 2)
            send(c, "thanks", 4); cases["fireworks-4-after-think-harder"] = plain(c, 3)
        }
        // Web search on: a Brave key is stored, so the keyed tool rides.
        run {
            val c = chat(Provider.fireworks, Server { n -> Reply.Text("answer $n") }, groundingKey = "fake-brave-key")
            send(c, "what happened in the news today?", 1); cases["fireworks-search-on-1-first"] = plain(c, 0)
            send(c, "and yesterday?", 2); cases["fireworks-search-on-2-second"] = plain(c, 1)
        }
        // A turn that searches: the first request is answered with a web_search call, the second carries the call and its result.
        run {
            val c = chat(Provider.fireworks, Server { n -> if (n == 1) Reply.Search("why is the sky blue") else Reply.Text("answer $n") })
            send(c, "why is the sky blue?", 2)
            cases["fireworks-tool-round-1-call"] = plain(c, 0); cases["fireworks-tool-round-2-result"] = plain(c, 1)
            send(c, "and sunsets?", 3); cases["fireworks-tool-round-3-next-send"] = plain(c, 2)
        }
        // The offer declined in this chat while keyless: no tools at all.
        run {
            val c = chat(Provider.fireworks, Server { n -> Reply.Text("answer $n") })
            c.vm.generation.declineOffer("", emptyList())
            send(c, "why is the sky blue?", 1); cases["fireworks-no-tools-1-first"] = plain(c, 0)
        }
        // Other presets: OpenRouter (two turns; its preset model offers no Think Harder), Grok and NVIDIA (a first turn), Brave Answers (the
        // preset with extra parameters, its own key header, one message and no system prompt).
        run {
            val c = chat(Provider.openRouter, Server { n -> Reply.Text("answer $n") })
            send(c, "why is the sky blue?", 1); cases["openrouter-1-first"] = plain(c, 0)
            send(c, "and sunsets?", 2); cases["openrouter-2-second"] = plain(c, 1)
        }
        run {
            val c = chat(Provider.grok, Server { n -> Reply.Text("answer $n") })
            send(c, "why is the sky blue?", 1); cases["grok-1-first"] = plain(c, 0)
        }
        run {
            val c = chat(Provider.nvidia, Server { n -> Reply.Text("answer $n") })
            send(c, "why is the sky blue?", 1); cases["nvidia-1-first"] = plain(c, 0)
        }
        run {
            val c = chat(Provider.braveAnswers, Server { n -> Reply.Text("answer $n") })
            send(c, "why is the sky blue?", 1); cases["brave-answers-1-first"] = plain(c, 0)
            send(c, "and sunsets?", 2); cases["brave-answers-2-second"] = plain(c, 1)
        }
        // near.ai, sealed: the plaintext handed to the seal, for the same turns.
        run {
            val model = "z-ai/glm-5.3-flash"   // 1.1.1's own starting model, which its bodies name; the preset starts on another since 2026-12-27
            NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
            val record = AttestationRecord.preview.copy(model = model)
            val near = Provider.nearAI.copy(id = record.providerID, model = model)
            val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
            val session = ConfidentialSession(this, { near }, credentialFor = { FAKE_KEY },
                services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            session.attestation = record
            session.lastRequestUsedE2EE = true
            session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
            session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
            session.gpuAttestation = NrasVerification.Verified
            session.tlsAttestation = TlsAttestation.Verified
            runCurrent()
            val c = chat(near, Server { n -> Reply.Sealed("answer $n") }, session = session)
            fun sealed(index: Int): ByteArray {
                val s = c.server.sent[index]
                assertEquals("the last request is the one reported", c.server.sent.size - 1, index)
                assertTrue("sealed under E2EE", s.headers.keys.any { it.equals("X-Client-Pub-Key", ignoreCase = true) })
                val plaintext = reported(c)
                assertFalse("the wire body is not the plaintext", s.bytes.contentEquals(plaintext))
                return plaintext
            }
            send(c, "why is the sky blue?", 1); cases["nearai-sealed-1-first"] = sealed(0)
            send(c, "and sunsets?", 2); cases["nearai-sealed-2-second"] = sealed(1)
            thinkHarder(c, 3); cases["nearai-sealed-3-think-harder"] = sealed(2)
        }
    }

    // MARK: - The day

    /** The days the wall clock can put in a body, spelled by this file (never by production's DisclosurePolicy). */
    private fun days(at: Instant): Set<String> = setOf(ZoneId.of(ZONE), ZoneOffset.UTC).map { DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH).format(at.atZone(it)) }.toSet()

    private fun normalized(bytes: ByteArray, days: Set<String>): ByteArray {
        var s = String(bytes, Charsets.UTF_8)
        // the longer spelling first, so a day that is the prefix of another cannot leave a tail
        for (d in days.sortedByDescending { it.length }) s = s.replace(d, "«TODAY»")
        return s.toByteArray(Charsets.UTF_8)
    }

    // MARK: - The test

    @Test fun everyRequestBodyIsByteIdenticalTo111s() = runTest(dispatcher) {
        val before = days(Instant.now())
        runAll()
        val after = days(Instant.now())
        assertEquals("the day turned while the cases ran: run again", before, after)
        val dir = File("src/test/resources/requestbytes")
        if (System.getenv("REQUEST_BYTES_RECORD") == "1") {
            val out = File(dir, System.getenv("RECORD_AS") ?: BASELINE).also { it.mkdirs() }
            for ((name, bytes) in cases) File(out, "$name.json").writeBytes(normalized(bytes, before))
            println("recorded ${cases.size} cases to ${out.absolutePath}")
            return@runTest
        }
        val baseline = File(dir, BASELINE)
        val recorded = baseline.listFiles { f -> f.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") }?.toSet() ?: emptySet()
        assertEquals("the cases are the ones recorded on $BASELINE", recorded, cases.keys)
        val diffs = ArrayList<String>()
        for ((name, raw) in cases) {
            val now = normalized(raw, before)
            val then = File(baseline, "$name.json").readBytes()
            if (!now.contentEquals(then)) diffs += "$name: ${diff(then, now)}"
            else println("byte-identical: $name (${now.size} bytes)")
        }
        if (diffs.isNotEmpty()) fail("${diffs.size} of ${cases.size} request bodies differ from $BASELINE's:\n\n" + diffs.joinToString("\n\n"))
        println("all ${cases.size} request bodies are byte-identical to $BASELINE's")
    }

    /** The first differing byte, with context, and the differing lines of both bodies pretty-printed. */
    private fun diff(then: ByteArray, now: ByteArray): String {
        val at = (0 until minOf(then.size, now.size)).firstOrNull { then[it] != now[it] } ?: minOf(then.size, now.size)
        fun around(b: ByteArray) = String(b.copyOfRange(maxOf(0, at - 80), minOf(b.size, at + 80)), Charsets.UTF_8)
        val pretty = Json { prettyPrint = true }
        fun lines(b: ByteArray) = runCatching { pretty.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(String(b, Charsets.UTF_8))).lines() }.getOrElse { listOf(String(b, Charsets.UTF_8)) }
        val a = lines(then); val b = lines(now)
        val changed = (0 until maxOf(a.size, b.size)).filter { a.getOrNull(it) != b.getOrNull(it) }.take(12)
            .joinToString("\n") { "    line ${it + 1}\n      $BASELINE: ${a.getOrNull(it)}\n      now:   ${b.getOrNull(it)}" }
        return "${then.size} → ${now.size} bytes, first difference at byte $at\n  $BASELINE: …${around(then)}…\n  now:   …${around(now)}…\n$changed"
    }

    private companion object {
        const val BASELINE = "1.1.1"
        const val ZONE = "Asia/Kolkata"
        const val FAKE_KEY = "fake-key-not-a-secret"
        const val CLOCK0 = 1_770_000_000_000L
    }
}
