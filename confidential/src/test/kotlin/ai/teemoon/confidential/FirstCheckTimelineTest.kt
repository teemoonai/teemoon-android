// What waits for what in a first near.ai check, on the wiring AppState makes: the session, the record fetch, near.ai's SDK, its one NVIDIA
// verifier and its shared Intel requests, teemoon's node leg and TLS probe, over hosts that answer after the delays measured on 2026-12-22.
// Written for the 9 to 12 s first check of 2026-12-23. It asserts only which waits overlap and how often each document is asked for, never a
// duration. TEEMOON_PRINT_TIMELINE=1 runs it at the measured speed and prints the table (docs/SDK_ADOPTION.md, section 3.4).
//
// Stood in, and said so: Intel's verdict on a quote (NearKit.intel; its collateral was not recorded), after the four real requests' delays;
// NVIDIA's token, signed by a key of this test. Everything else decodes and checks the answers near.ai gave on 2026-11-19.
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.Executors

class FirstCheckTimelineTest {
    init { TestEngine.install() }
    private val provenance = ProvenanceService.default
    /** GitHub, for the action logs' files: information only, never waited for. Not reached. */
    @Before fun offline() { ProvenanceService.default = ProvenanceService(http = { _, _ -> throw java.io.IOException("offline test") }) }
    @After fun down() { NearAIModelCatalog.resetTierCache(); ProvenanceService.default = provenance }

    private val print = System.getenv("TEEMOON_PRINT_TIMELINE") == "1"
    private val scale = if (print) 1 else 10
    /** Milliseconds as measured from one line on 2026-12-22 (docs/SDK_ADOPTION.md, sections 3.2 and 3.3). */
    private val took = mapOf("directory" to 600, "model list" to 1_000, "gateway" to 1_700, "list" to 2_300, "node" to 1_000, "probe" to 1_000, "intel" to 300, "nvidia" to 1_000,
        // not measured, and 3 s at any speed: long enough that the record is adopted, and its images would be looked up, well before NVIDIA answers
        "nvidia, slow" to 3_000 * scale)

    private class Row(val what: String, val start: Long) { @Volatile var end = -1L }
    private inner class Line {
        val rows: MutableList<Row> = Collections.synchronizedList(ArrayList())
        private val zero = System.nanoTime()
        fun now() = (System.nanoTime() - zero) / 1_000_000
        suspend fun <T> timed(what: String, delayOf: String? = null, work: suspend () -> T): T {
            val row = Row(what, now()); rows += row
            try { delayOf?.let { delay(took.getValue(it).toLong() / scale) }; return work() } finally { row.end = now() }
        }
        fun all(what: String) = synchronized(rows) { rows.filter { it.what.startsWith(what) } }
        fun one(what: String) = all(what).single()
        fun print(title: String) {
            if (!print) return
            println("\nTIMELINE $title, ms"); println("%-34s %7s %7s %7s".format("step", "start", "end", "took"))
            synchronized(rows) { rows.sortedWith(compareBy({ it.start }, { it.end })) }.forEach { println("%-34s %7d %7d %7d".format(it.what, it.start, it.end, it.end - it.start)) }
        }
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

    /** One first check, from [ConfidentialSession.refreshAttestation] until no check is pending. [saved]: a directory kept from an earlier launch. */
    private fun firstCheck(title: String, saved: Boolean, nvidia: String = "nvidia", images: (suspend (Line) -> ManifestProvenance)? = null): Line {
        val line = Line(); val at = Instant.parse("2026-11-19T12:00:00Z")
        val hosts = object : HttpTransport {
            override suspend fun stream(request: TransportRequest) = error("nothing here streams")
            override suspend fun send(request: TransportRequest): TransportResponse {
                val piece = request.url.substringBefore('?').substringAfterLast('/')
                return line.timed(if (request.purpose == RequestPurpose.NVIDIA_NRAS) "nvidia $piece" else "intel $piece", if (request.purpose == RequestPurpose.NVIDIA_NRAS) nvidia else "intel") {
                    TransportResponse(200, HttpHeaders(), when { request.purpose != RequestPurpose.NVIDIA_NRAS -> ByteArray(1); request.method == "GET" -> jwks(); else -> token(request.body!!, at) }) }
            }
        }
        ProvenanceService.default = ProvenanceService(http = { _, _ -> line.timed("github, a compose file") { ProvenanceResponse(503, emptyMap(), ByteArray(0)) } })
        val clock = FixedClock(at); val caches = VerifiedCaches(clock)
        val hardware = NearSdkHardware({ SdkEnvironment(hosts, clock = clock, caches = caches, verifierLimits = NearSdkVerifiers.LIMITS, verifierEngine = NearSdkVerifiers.engine) })
        // what the SDK asks Intel for one quote: three documents together, then the root list; through the app's own AskedOnce
        suspend fun intelDocuments() {
            suspend fun ask(url: String) = hardware.environment().transport.send(TransportRequest("GET", url, purpose = RequestPurpose.INTEL_PCS))
            coroutineScope { listOf("pckcrl", "tcb", "identity").map { async { ask("${NearAIHosts.INTEL_PCS}/$it") } }.awaitAll() }
            ask("${NearAIHosts.INTEL_CERTIFICATES}/IntelSGXRootCA.der")
        }
        val quotes = TdxQuoteCheck { quote, _ -> line.timed("  quote checked, by itself") { intelDocuments()
            QuoteParser.parse(quote).body.let { TdxAnswer.Verified(DcapVerifiedQuote("UpToDate", it.mrConfigId.toHex(), it.reportData.toHex(), it.rtmr3.toHex())) } } }
        val reports = NearKit.reports(env = hardware.environment) { quote ->
            // A listed report's check ends only once NVIDIA was asked about every one of them, or after 5 s. By then Intel's documents are in, so it is over at once, and on a busy
            // machine it ended before the thread that asks NVIDIA had run (2026-12-24). One that waits for these checks still starts after they end.
            val isListed = line.all("near.ai list").any { it.end >= 0 }
            line.timed("  quote checked, a report's") { intelDocuments()
                if (isListed) withTimeoutOrNull(5_000) { while (line.all("nvidia gpu").size < NearKit.list.list.size) delay(1) }
                NearKit.intel(quote) } }
        val entry = NearKit.list.list[0]
        val near = NearKit.Near { ask, _ -> line.timed("near.ai ${ask.leg}", ask.leg) { if (ask.leg == "node") 200 to JsonObject(entry + ("model_name" to JsonPrimitive(NearKit.MODEL))).toString().toByteArray() else NearKit.answers(ask) } }
        val tls = TlsAttestationVerifier(probe = { line.timed("near.ai probe", "probe") { TlsProbeResult(200, probeBody(), TlsKit.certDer) } }, quotes = quotes, snp = { null }, nonces = { TlsKit.nonce })
        val dcap = DcapService(quotes)
        val main = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }; val mainDispatcher = main.asCoroutineDispatcher()
        val scope = CoroutineScope(mainDispatcher + SupervisorJob())
        val provider = Provider.nearAI.copy(id = "id", model = NearKit.MODEL)
        NearAIModelCatalog.resetTierCache()
        try {
            runBlocking(mainDispatcher) {
                val s = ConfidentialSession(scope, { provider }, credentialFor = { "sk-fake-0" }, warn = { if (print) println("  log: $it") }, sealedModels = SealedModels(InMemorySealedModelStore()),
                    services = ConfidentialSession.Services(
                        directBase = { line.timed("near.ai directory", "directory") { NearKit.NODE } }, savedDirectBase = { if (saved) NearKit.NODE else null },
                        fetchRecord = { base, key, model, id, node -> line.timed("fetch") { AttestationService.fetch(base, key, model, id, node.ifEmpty { null }, http = near.http, directBase = { NearKit.NODE },
                            now = { at }, reports = reports, transport = near.transport, snp = null)
                            // the node's recorded answer was asked with the list's nonce; the fetch draws its own
                            .let { it.copy(gpuNonce = NearKit.list.nonce) } } },
                        fetchTiers = { line.timed("near.ai model list", "model list") { NearAIModelCatalog.recordTiers(mapOf(NearKit.MODEL to NearAIModelCatalog.Confidentiality.TEE_OWN)); true } },
                        checkDcap = { r -> line.timed("dcap after the adopt") { dcap.check(r) } }, checkNras = { p, n -> hardware.nvidia.check(p, n) }, checkTls = { tls.check(it) },
                        fetchModelLayerManifest = { _, _, _ -> line.timed("github, the recipe") { ModelLayerFetch.FetchFailed } },
                        verifyManifests = { line.timed("github, the images") { images?.invoke(line) ?: ManifestProvenance.Incomplete(emptyList(), emptyList(), emptyList()) } },
                        warmVerifiers = hardware::nvidiaAhead, now = { at }, offMainWork = Dispatchers.Default))
                s.onScopesDerived = { read -> line.rows += Row(if (read) "scopes derived in a read" else "scopes derived", line.now()).also { it.end = it.start } }
                withTimeout(60_000) { while (s.attestation == null || s.sendPending) delay(2) }
                line.rows += Row("every check in, ${s.attestationState}", 0).also { it.end = line.now() }
                withTimeout(60_000) { while (!s.provenanceSettled || s.composeFilesRunning) delay(2) }
            }
        } finally { scope.cancel(); main.shutdown() }
        line.print(title)
        return line
    }

    private fun probeBody(): ByteArray = JsonObject(mapOf("intel_quote" to TlsKit.intelQuote, "signing_address" to TlsKit.signingAddress, "signing_algo" to TlsKit.signingAlgo,
        "tls_cert_fingerprint" to TlsKit.tlsCertFingerprint).mapValues { JsonPrimitive(it.value) }).toString().toByteArray()

    private infix fun Row.beside(o: Row) = start < o.end && o.start < end

    @Test fun aFirstCheckAsksEverythingItCanAtOnceAndNothingTwice() {
        firstCheck("warm-up", saved = false)
        val t = firstCheck("fresh install, no saved directory", saved = false)
        val directory = t.one("near.ai directory")
        for (leg in listOf("near.ai gateway", "near.ai list")) assertTrue("$leg waited for the directory, which only the node's own legs need", t.one(leg) beside directory)
        assertTrue("the node's report waited for the list", t.one("near.ai node") beside t.one("near.ai list"))
        assertTrue("the probe waited for the list", t.one("near.ai probe") beside t.one("near.ai list"))
        // each of Intel's documents once for the whole check, NVIDIA's keys once, one verdict per listed enclave
        assertEquals("Intel's documents", 4, t.all("intel ").size)
        assertEquals("NVIDIA's keys", 1, t.all("nvidia jwks").size)
        assertEquals("NVIDIA's verdicts", NearKit.list.list.size, t.all("nvidia gpu").size)
        val list = t.one("near.ai list")
        assertTrue("NVIDIA waited for the adopt", t.all("nvidia gpu").all { it.start < t.one("dcap after the adopt").start && it.start >= list.end })
        assertTrue("NVIDIA waited until the list had been decoded and its reports' checks had begun", t.all("nvidia gpu").all { n -> t.all("  quote checked, a report's").filter { it.start >= list.end }.all { n.start <= it.end } })
        assertEquals("scopes derived in a read", 0, t.all("scopes derived in a read").size)
        // NVIDIA's connection is set up while near.ai's list is still on its way
        assertTrue("NVIDIA's connection waited for the list", t.one("nvidia jwks").start < list.end && t.one("nvidia jwks") beside t.one("near.ai gateway"))
    }

    @Test fun gitHubIsAskedForNothingUntilNvidiaHasAnswered() {
        val t = firstCheck("NVIDIA slow to answer", saved = false, nvidia = "nvidia, slow")
        assertTrue("NVIDIA answered before the record was adopted: nothing to hold", t.all("nvidia gpu").any { it.end > t.one("dcap after the adopt").start })
        assertTrue("GitHub was not asked at all: ${t.rows.map { it.what }}", t.all("github, the recipe").size == 1 && t.all("github, the images").size == 1 && t.all("github, a compose file").isNotEmpty())
        assertTrue("GitHub was asked beside NVIDIA", t.all("github").all { g -> t.all("nvidia").all { it.end <= g.start } })
    }

    /**
     * protects: Sigstore's keys are asked for beside everything. Its server takes the request and never answers: every check is in while the proofs still wait for it, and
     * a check without it asks near.ai, Intel and NVIDIA for the same things. (That the proofs themselves wait eight seconds at most: SigstoreKeysTest.)
     */
    @Test fun aSilentSigstoreHoldsNoCheck() {
        val kit = SigstoreKit.positives.first(); val dir = java.nio.file.Files.createTempDirectory("sigstore").toFile()
        val before = firstCheck("without Sigstore", saved = false)
        val t = firstCheck("Sigstore silent", saved = false) { line ->
            val silent = object : HttpTransport {
                override suspend fun stream(request: TransportRequest) = error("nothing here streams")
                override suspend fun send(request: TransportRequest): TransportResponse = line.timed("sigstore") { kotlinx.coroutines.awaitCancellation() }
            }
            ProvenanceService(ProvenanceVerifier(keys = CurrentSigstoreKeys(java.io.File(dir, "keys"), silent)), http = { _, _ -> ProvenanceResponse(200, emptyMap(), kit.attestationJson) })
                .verifyManifest("services:\n  a:\n    image: nearaidev/cloud-api@sha256:${kit.expectedDigest}\n")
        }
        dir.deleteRecursively()
        val done = t.one("every check in, OK"); val images = t.one("github, the images")
        assertEquals("Sigstore was asked once", 1, t.all("sigstore").size)
        assertTrue("the checks waited for the proofs: in at ${done.end}, proofs ${images.start} to ${images.end}", done.end < images.end && images.end - images.start > 6_000)
        // not the model list: whether it is asked for again hangs on the tier list, which every session of this process shares
        fun asked(l: Line) = listOf("near.ai gateway", "near.ai list", "near.ai node", "near.ai probe", "near.ai directory", "intel ", "nvidia").map { l.all(it).size }
        assertEquals(asked(before), asked(t))
        assertEquals("every check in, OK", before.one("every check in").what)
    }

    /** What a debug build logs (CheckTimes): each request's host and each step, with its times, and nothing that names a key, a nonce, a platform or a model. */
    @Test fun theDebugLinesNameHostsAndTimesOnly() {
        val lines: MutableList<String> = Collections.synchronizedList(ArrayList())
        CheckTimes.log = { lines += it }
        try { firstCheck("with the debug lines", saved = false) } finally { CheckTimes.log = null }
        val seen = synchronized(lines) { lines.toList() }
        if (print) seen.forEach { println("  $it") }
        val shape = Regex("""\[check] [a-zA-Z.,'() -]+ (\d+\.\.\d+ ms \(\d+\)( no answer)?|at \d+ ms)""")
        assertEquals("lines of another shape", emptyList<String>(), seen.filterNot { shape.matches(it) })
        for (host in listOf("cloud-api.near.ai", "api.trustedservices.intel.com", "certificates.trustedservices.intel.com", "nras.attestation.nvidia.com", "node.invalid"))
            assertTrue("no line for $host: $seen", seen.any { "request $host" in it })
        // not a count: a tier list touches every session of this process, another test's among them
        assertTrue("the end of the check", seen.any { "every check in, ok" in it })
    }

    @Test fun aSavedDirectoryIsNotWaitedFor() {
        firstCheck("warm-up", saved = true)   // classes loading for the first time take longer than the directory does here
        val t = firstCheck("saved directory", saved = true)
        val directory = t.one("near.ai directory")
        for (leg in listOf("near.ai gateway", "near.ai list", "near.ai node", "near.ai probe")) assertTrue("$leg waited for the directory", t.one(leg) beside directory)
    }
}
