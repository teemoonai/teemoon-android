// protects (android-only, 2026-12-23): what a first check asks at the same time on a phone. On an emulator its services answered one after
// another: near.ai, Intel, NVIDIA, AMD. FirstCheckTimelineTest showed none of it: its engine answers at once and its main thread is idle.
// Here the verifier engine takes the time a phone's takes, one call at a time and nothing before it has started, and the main thread has a
// launch to draw. near.ai's modules, its SDK, AMD's certificates and every check run for real over near.ai's recorded answers.
//
// Stood in: Intel's verdict on a quote (NearKit.intel) after the engine calls and the four requests it takes; NVIDIA's token, signed by a key
// of this test. TEEMOON_PRINT_TIMELINE=1 runs it at the emulator's delays and prints the tables of docs/SDK_ADOPTION.md, section 3.5.
@file:OptIn(ai.teemoon.nearai.SdkClockApi::class)

package ai.teemoon.confidential

import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.NearAIHosts
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.TransportResponse
import ai.teemoon.nearai.VerifiedCaches
import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.verifier.TeemoonTestEngines
import ai.teemoon.nearai.verifier.VerifierEngine
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class FirstCheckOnTheEngineTest {
    init { TestEngine.install() }
    private val provenance = ProvenanceService.default
    private val installed = NearSdkVerifiers.engine
    @Before fun offline() { ProvenanceService.default = ProvenanceService(http = { _, _ -> throw java.io.IOException("offline test") }) }
    @After fun down() { NearSdkVerifiers.replaceEngineForTest(installed); NearAIModelCatalog.resetTierCache(); ProvenanceService.default = provenance }

    private val print = System.getenv("TEEMOON_PRINT_TIMELINE") == "1"
    private val scale = if (print) 1 else 10

    /**
     * Milliseconds, from the emulator's first checks of 2026-12-23 (release-like build): near.ai's list, Intel's two rounds, NVIDIA and AMD as
     * their requests took; the engine ready when Intel was first asked. One engine call is fitted (a Pixel 10 Pro takes 20 to 29), and so is
     * the launch's drawing on the main thread. The rest is section 3.2's.
     */
    private val took = mapOf("gateway" to 1_200, "list" to 1_700, "node" to 1_000, "probe" to 1_000, "intel" to 255, "nvidia" to 400, "amd" to 260, "model list" to 1_000,
        "engine ready" to 1_900, "engine call" to 80, "frame" to 350, "drawing" to 3_000)
    private fun ms(what: String) = took.getValue(what).toLong() / scale

    private class Row(val what: String, val start: Long) { @Volatile var end = -1L }
    private inner class Line {
        val rows: MutableList<Row> = Collections.synchronizedList(ArrayList())
        private val zero = System.nanoTime()
        fun now() = (System.nanoTime() - zero) / 1_000_000
        suspend fun <T> timed(what: String, delayOf: String? = null, work: suspend () -> T): T {
            val row = Row(what, now()); rows += row
            try { delayOf?.let { delay(ms(it)) }; return work() } finally { row.end = now() }
        }
        fun all(what: String) = synchronized(rows) { rows.filter { it.what.startsWith(what) } }
        fun print(title: String) {
            if (!print) return
            println("\nTIMELINE $title, ms"); println("%-34s %7s %7s %7s".format("step", "start", "end", "took"))
            synchronized(rows) { rows.sortedWith(compareBy({ it.start }, { it.end })) }.forEach { println("%-34s %7d %7d %7d".format(it.what, it.start, it.end, it.end - it.start)) }
        }
    }

    /** near.ai's modules behind one lock: nothing before the engine has started, then each call as long as a phone's. */
    private inner class Phone(line: Line) {
        private val lock = ReentrantLock(true)
        private val ready = line.now() + ms("engine ready")
        val calls = AtomicInteger()
        private val clock = line::now
        fun <T> call(work: () -> T): T = lock.withLock { calls.incrementAndGet(); (ready - clock()).let { if (it > 0) Thread.sleep(it) }; Thread.sleep(ms("engine call")); work() }
        val engine: VerifierEngine = TeemoonTestEngines.around { _, module -> call(module) }
    }

    // NVIDIA's signed verdict for the nonce in the evidence, by a key of this test
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
    private fun url64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun fixed(n: BigInteger) = n.toByteArray().let { b -> ByteArray(48).also { out -> b.takeLast(48).toByteArray().let { it.copyInto(out, 48 - it.size) } } }
    private fun jwks(): ByteArray = (pair.public as ECPublicKey).w.let { """{"keys":[{"kty":"EC","crv":"P-384","kid":"k","x":"${url64(fixed(it.affineX))}","y":"${url64(fixed(it.affineY))}"}]}""" }.toByteArray()
    private fun token(evidence: ByteArray, at: Instant): ByteArray {
        val nonce = Json.parseToJsonElement(String(evidence)).jsonObject.getValue("nonce").jsonPrimitive.content; val t = at.epochSecond
        val signed = url64("""{"alg":"ES384","kid":"k"}""".toByteArray()) + "." +
            url64("""{"iss":"https://nras.attestation.nvidia.com","eat_nonce":"$nonce","x-nvidia-overall-att-result":true,"iat":$t,"nbf":$t,"exp":${t + 3600}}""".toByteArray())
        val der = Signature.getInstance("SHA384withECDSA").run { initSign(pair.private); update(signed.toByteArray()); sign() }
        var i = 2
        fun int(): ByteArray { val n = der[i + 1].toInt(); return fixed(BigInteger(1, der.copyOfRange(i + 2, i + 2 + n))).also { i += 2 + n } }
        return """[["JWT","$signed.${url64(int() + int())}"]]""".toByteArray()
    }

    /** What near.ai lists: [nonce] it was asked with, [body] its answer, [node] what the direct host says of itself, [at] when. */
    private class Fleet(val model: String, val nonce: String, val body: ByteArray, val node: ByteArray, val at: Instant)
    /** DeepSeek, four AMD SEV-SNP machines, as recorded. NVIDIA's evidence is put back at the nonce it was cut from. */
    private val amd: Fleet by lazy { LiveDsv41.snpAbliterated.let { c ->
        fun served(o: JsonObject) = JsonObject(o + ("nvidia_payload" to JsonPrimitive("""{"arch":"HOPPER","nonce":"${o.getValue("request_nonce").jsonPrimitive.content}","evidence_list":["${o.getValue("info").jsonObject.getValue("instance_id").jsonPrimitive.content}"]}""")))
        val direct = Json.parseToJsonElement(String(javaClass.getResource("/fixtures/nearai-trust/nearai_live_dsv41_1214_abliterated_direct_gpu_20261217.json")!!.readBytes())).jsonObject
        Fleet(c.model, c.nonce, JsonObject(mapOf("model_attestations" to kotlinx.serialization.json.JsonArray(c.list.map(::served)))).toString().toByteArray(), served(direct).toString().toByteArray(), Instant.ofEpochSecond(AmdFixtures.CAPTURED_AT))
    } }
    /** GLM, three Intel TDX machines, as recorded. */
    private val tdx: Fleet by lazy { Fleet(NearKit.MODEL, NearKit.list.nonce, NearKit.list.body, JsonObject(NearKit.list.list[0] + ("model_name" to JsonPrimitive(NearKit.MODEL))).toString().toByteArray(), Instant.parse("2026-11-19T12:00:00Z")) }

    /** One first check of [fleet] with a saved directory, until nothing is pending. [onList]: called as near.ai's list arrives, with the main thread. */
    private fun firstCheck(title: String, fleet: Fleet, drawing: Boolean = true, onList: (java.util.concurrent.ExecutorService) -> Unit = {}, onNvidia: () -> Unit = {}): Pair<Line, ConfidentialSession> {
        val line = Line(); val phone = Phone(line)
        NearSdkVerifiers.replaceEngineForTest(phone.engine)
        val kds = KdsFixtures()
        val hosts = object : HttpTransport {
            override suspend fun stream(request: TransportRequest) = error("nothing here streams")
            override suspend fun send(request: TransportRequest): TransportResponse {
                val piece = request.url.substringBefore('?').substringAfterLast('/')
                return when (request.purpose) {
                    RequestPurpose.NVIDIA_NRAS -> { onNvidia(); line.timed("nvidia $piece", "nvidia") { TransportResponse(200, HttpHeaders(), if (request.method == "GET") jwks() else token(request.body!!, fleet.at)) } }
                    RequestPurpose.AMD_KDS -> line.timed("amd ${piece.take(12)}", "amd") { TransportResponse(200, HttpHeaders(), kds.get(request.url).first) }
                    else -> line.timed("intel $piece", "intel") { TransportResponse(200, HttpHeaders(), ByteArray(1)) }
                }
            }
        }
        val clock = FixedClock(fleet.at); val caches = VerifiedCaches(clock)
        val hardware = NearSdkHardware({ SdkEnvironment(hosts, clock = clock, caches = caches, verifierLimits = NearSdkVerifiers.LIMITS, verifierEngine = NearSdkVerifiers.engine) })
        // the SDK's order for one quote: the module reads it, Intel's three documents and the root list, the module verifies it. Off the shared threads, as there
        suspend fun <T> verified(quote: () -> T): T {
            suspend fun module() = withContext(Dispatchers.IO) { phone.call {} }
            suspend fun ask(url: String) = hardware.environment().transport.send(TransportRequest("GET", url, purpose = RequestPurpose.INTEL_PCS))
            module()
            coroutineScope { listOf("pckcrl", "tcb", "identity").map { async { ask("${NearAIHosts.INTEL_PCS}/$it") } }.awaitAll() }
            ask("${NearAIHosts.INTEL_CERTIFICATES}/IntelSGXRootCA.der")
            module()
            return quote()
        }
        val quotes = TdxQuoteCheck { quote, _ -> verified { QuoteParser.parse(quote).body.let { TdxAnswer.Verified(DcapVerifiedQuote("UpToDate", it.mrConfigId.toHex(), it.reportData.toHex(), it.rtmr3.toHex())) } } }
        val reports = NearKit.reports(listNonce = fleet.nonce, env = hardware.environment) { quote -> verified { NearKit.intel(quote) } }
        val main = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }; val mainDispatcher = main.asCoroutineDispatcher()
        val near = NearKit.Near { ask, _ -> line.timed("near.ai ${ask.leg}", ask.leg) { when (ask.leg) { "node" -> 200 to fleet.node; "list" -> { onList(main); 200 to fleet.body }; else -> NearKit.answers(ask) } } }
        val tls = TlsAttestationVerifier(probe = { line.timed("near.ai probe", "probe") { TlsProbeResult(200, probeBody(), TlsKit.certDer) } }, quotes = quotes, snp = { null }, nonces = { TlsKit.nonce })
        val dcap = DcapService(quotes)
        val scope = CoroutineScope(mainDispatcher + SupervisorJob())
        val provider = Provider.nearAI.copy(id = "id", model = fleet.model)
        NearAIModelCatalog.resetTierCache()
        try {
            val session = runBlocking(mainDispatcher) {
                ConfidentialSession(scope, { provider }, credentialFor = { "sk-fake-0" }, warn = { if (print) println("  log: $it") }, sealedModels = SealedModels(InMemorySealedModelStore()),
                    services = ConfidentialSession.Services(directBase = { NearKit.NODE }, savedDirectBase = { NearKit.NODE },
                        fetchRecord = { base, key, model, id, node -> AttestationService.fetch(base, key, model, id, node.ifEmpty { null }, http = near.http, directBase = { NearKit.NODE },
                            now = { fleet.at }, reports = reports, transport = near.transport, snp = hardware.amd) },
                        fetchTiers = { line.timed("near.ai model list", "model list") { NearAIModelCatalog.recordTiers(mapOf(fleet.model to NearAIModelCatalog.Confidentiality.TEE_OWN)); true } },
                        checkDcap = { r -> dcap.check(r) }, checkNras = { p, n -> hardware.nvidia.check(p, n) }, checkTls = { tls.check(it) },
                        fetchModelLayerManifest = null, verifyManifests = null, now = { fleet.at }, offMainWork = Dispatchers.Default))
            }
            // a launch's frames: one long piece of work behind the other
            if (drawing) scope.launch { while (line.now() < ms("drawing")) { Thread.sleep(ms("frame")); kotlinx.coroutines.yield() } }
            runBlocking { withTimeout(60_000) { while (withContext(mainDispatcher) { session.attestation == null || session.sendPending }) delay(5) } }
            line.rows += Row("every check in", 0).also { it.end = line.now() }
            if (print) println("engine calls: ${phone.calls.get()}")
            line.print(title)
            return line to session
        } finally { scope.cancel(); main.shutdown() }
    }

    private fun probeBody(): ByteArray = JsonObject(mapOf("intel_quote" to TlsKit.intelQuote, "signing_address" to TlsKit.signingAddress, "signing_algo" to TlsKit.signingAlgo,
        "tls_cert_fingerprint" to TlsKit.tlsCertFingerprint).mapValues { JsonPrimitive(it.value) }).toString().toByteArray()

    /** Reports that wait for the engine leave the threads every other part of a check runs on: four AMD machines took all of an emulator's. */
    @Test fun aReportThatWaitsForTheEngineHoldsNoSharedThread() {
        val answer = CountDownLatch(1); val waiting = AtomicInteger()
        NearSdkVerifiers.replaceEngineForTest(TeemoonTestEngines.around { _, module -> waiting.incrementAndGet(); answer.await(); module() })
        val evidence = AmdFixtures.evidence(LiveDsv41.snpAbliterated.list[0])
        val threads = Runtime.getRuntime().availableProcessors()
        runBlocking {
            val reports = List(threads + 4) { async(Dispatchers.Default) { NearSdkAmd.readAlike(evidence) } }
            withTimeout(20_000) { while (waiting.get() < threads) delay(5) }
            val ran = CountDownLatch(1)
            Dispatchers.Default.dispatch(coroutineContext, Runnable { ran.countDown() })
            val free = ran.await(3, TimeUnit.SECONDS)
            answer.countDown()
            assertEquals("each report is read", threads + 4, reports.awaitAll().size)
            assertTrue("every shared thread waits for the engine: nothing else of the check runs, NVIDIA's part included", free)
        }
    }

    /** NVIDIA is asked when near.ai's list lands, whatever the main thread is drawing. */
    @Test fun nvidiaIsAskedWhileTheMainThreadIsBusy() {
        val asked = CountDownLatch(1); val whileBusy = java.util.concurrent.CompletableFuture<Boolean>()
        firstCheck("busy main thread", tdx, drawing = false, onList = { main -> main.execute { whileBusy.complete(asked.await(5, TimeUnit.SECONDS)) } }, onNvidia = { asked.countDown() })
        assertTrue("NVIDIA waited for the main thread", whileBusy.get(1, TimeUnit.SECONDS))
    }

    @Test fun nvidiaIsAskedBesideTheEnginesWorkOnAmdMachines() {
        val (t, session) = List(if (print) 3 else 1) { firstCheck("DeepSeek, four AMD machines", amd) }.last()
        assertEquals(List(4) { ModelCandidates.Result.Clean }, session.attestation!!.modelCandidates!!.enclaves.map { it.result })
        assertEquals(NrasVerification.Verified, session.gpuAttestation)
        val list = t.all("near.ai list").single(); val amdAsked = t.all("amd ").minOf { it.start }
        assertTrue("NVIDIA was asked after AMD, which waits for the engine", t.all("nvidia ").minOf { it.start } < amdAsked && list.end <= amdAsked)
        assertEquals("AMD: its list, its chain and a certificate for each machine", 6, t.all("amd ").size)
        assertEquals("Intel's documents, once", 4, t.all("intel ").size)
        assertEquals("NVIDIA's keys once and a verdict for each machine", 5, t.all("nvidia ").size)
    }

    /**
     * Why near.ai's gateway and the model's own host are each asked twice at the start of a check: two questions, and no answer near.ai gave
     * serves both. The recorded answers, held to each other's rule.
     */
    @Test fun theTwoReportsOfOneHostAreTwoAnswers() {
        // the gateway: its own report is signed for by its ECDSA key and names its TLS key, which every request with the API key is pinned to;
        // the copy beside the list is the list's kind of key (Ed25519, what a message is sealed to) and names no TLS key
        val alone = Json.parseToJsonElement(String(NearKit.gateway.body)).jsonObject.getValue("gateway_attestation").jsonObject
        val beside = Json.parseToJsonElement(String(NearKit.list.body)).jsonObject.getValue("gateway_attestation").jsonObject
        assertEquals("ecdsa" to true, alone.s("signing_algo") to ("tls_cert_fingerprint" in alone))
        assertEquals("ed25519" to false, beside.s("signing_algo") to ("tls_cert_fingerprint" in beside))
        // the direct host: the hardware signs either the node's address by itself or its hash with the TLS key, as it was asked
        fun direct(name: String) = Json.parseToJsonElement(String(javaClass.getResource("/fixtures/nearai-trust/nearai_live_dsv41_1214_abliterated_direct_${name}_20261217.json")!!.readBytes())).jsonObject
        fun signed(o: JsonObject) = AmdFixtures.evidence(o).report.reportData.copyOf(32).toHex()
        val node = direct("gpu"); val tls = direct("tls")
        val address = AttestationService.nodeBinding(node.s("signing_address"))!!.toHex(); val withKey = AttestationService.tlsBinding(tls.s("signing_address"), tls.s("tls_cert_fingerprint"))!!.toHex()
        assertEquals("the same machine", node.s("signing_address"), tls.s("signing_address"))
        assertEquals("the node's report", address, signed(node)); assertEquals("the probe's", withKey, signed(tls))
        // and a check asks each once
        val (t, _) = firstCheck("each question once", tdx)
        for (leg in listOf("gateway", "list", "node", "probe")) assertEquals(leg, 1, t.all("near.ai $leg").count { it.what == "near.ai $leg" })
    }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content

    @Test fun theTimelineOnIntelMachines() {
        val (t, session) = List(if (print) 3 else 1) { firstCheck("GLM, three Intel machines", tdx) }.last()
        assertEquals(List(3) { ModelCandidates.Result.Clean }, session.attestation!!.modelCandidates!!.enclaves.map { it.result })
        assertEquals("Intel's documents, once", 4, t.all("intel ").size)
        assertEquals("AMD is not asked", 0, t.all("amd ").size)
    }
}
