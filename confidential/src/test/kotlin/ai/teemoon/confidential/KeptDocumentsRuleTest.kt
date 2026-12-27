// The rule for Intel's and AMD's kept documents ([KeptDocuments]; docs/SDK_ADOPTION.md, section 15), over near.ai's shared SDK and the kit's quote with
// the documents Intel answered for it. Each guard here was seen failing once with the guard taken out (docs/TLA_MAPPING.md). iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.IntelCpuVerifier
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.NearAIHosts
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.TransportResponse
import ai.teemoon.nearai.TransportStreamingResponse
import ai.teemoon.nearai.okhttp.OkHttpTransport
import ai.teemoon.nearai.testing.LocalTestServer
import ai.teemoon.nearai.testing.TestCertificate
import ai.teemoon.nearai.verifier.VerifierException
import ai.teemoon.providers.TeemoonHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class KeptDocumentsRuleTest {
    init { TestEngine.install() }
    @get:Rule val tmp = TemporaryFolder()

    private val quote = KitFixtures.quoteHex.hexToBytes()
    private val documents = KeptDocuments.intels(PckCertInfo.from(QuoteParser.parse(quote))!!)
    private val tcb = documents.single { "/tcb?" in it }
    private val at = KitFixtures.nowSecs

    /** The kit's documents that Intel answers with; null, and Intel can't be reached. */
    private class Intel(var answers: (suspend (String) -> Pair<ByteArray, Map<String, String>>)? = KitFixtures.StubHttp()::get) : CollateralHttpClient {
        override suspend fun get(url: String) = (answers ?: throw IOException("offline"))(url)
    }

    /** The same phone over its launches: [files] stay, the SDK's memory does not. */
    private class Phone(at: Long, val intel: Intel = Intel(), val files: KeptInMemory = KeptInMemory()) {
        val sdk = TestSdk(intel, at, shelf = files)
        val asked: List<String> get() = synchronized(sdk.answers.asked) { sdk.answers.asked.sorted() }
        fun later(at: Long) { sdk.setTime(at); sdk.launch(); sdk.answers.asked.clear() }
    }

    private suspend fun Phone.check(raw: ByteArray = quote, urls: Set<String> = documents): Set<String> =
        sdk.env().keptDocuments(urls, {}) { IntelCpuVerifier.default(environment = it)(raw.toHex()) }.stoodIn
    private suspend fun Phone.refusal(raw: ByteArray = quote): NearAIException = try { check(raw); throw AssertionError("it passed") } catch (e: NearAIException) { e }
    private fun spoiled(k: KeptDocuments.Kept, at: Int = k.body.size / 2) = KeptDocuments.Kept(k.headers, k.body.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }, k.storedAt)

    /** When the first of the kit's documents ends, by the dates in them. */
    private fun firstEnds(): Long = runBlocking {
        val kit = KitFixtures.StubHttp(); val x509 = java.security.cert.CertificateFactory.getInstance("X.509")
        documents.minOf { url -> kit.get(url).first.let { body ->
            if ("/tcb?" in url || "/identity" in url) Instant.parse(Regex(""""nextUpdate":"([^"]+)"""").find(String(body))!!.groupValues[1]).epochSecond
            else (x509.generateCRL(body.inputStream()) as java.security.cert.X509CRL).nextUpdate.toInstant().epochSecond } }
    }

    // MARK: which documents

    /** The addresses are read off a report before anything is asked, and they are the ones near.ai's SDK asks for: a wrong one would keep nothing, unseen. */
    @Test fun theDocumentsOfAReportAreTheOnesTheSdkAsksFor() = runBlocking {
        val phone = Phone(at); phone.check()
        assertEquals(documents.sorted(), phone.asked); assertEquals(documents, phone.files.kept.keys.toSet())
        val capture = LiveDsv41.snpAbliterated; val evidence = AmdFixtures.evidence(capture.list[0]); val files = KeptInMemory()
        val sdk = TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT, shelf = files)
        assertTrue(sdk.amd.check(evidence, 0) is SnpAuth.Verified)
        assertEquals(KeptDocuments.amds(evidence.report.vcekPath, attached = false), sdk.answers.asked.toSet()); assertEquals(sdk.answers.asked.toSet(), files.kept.keys.toSet())
        assertEquals("certificates that came with the report are not asked for", setOf(NearAIHosts.AMD_KDS + NearSdkAmd.CRL_PATH), KeptDocuments.amds(evidence.report.vcekPath, attached = true))
        assertEquals(setOf(KeptDocuments.Kind.REVOCABLE), documents.map(KeptDocuments::kindOf).toSet())
        for (other in listOf("https://nras.attestation.nvidia.com/.well-known/jwks.json", "https://cloud-api.near.ai/v1/attestation/report", "${NearAIHosts.AMD_KDS}.evil.example/vcek/v1/Turin/crl"))
            assertNull(other, KeptDocuments.kindOf(other))
    }

    // MARK: how long, and what stands in

    @Test fun keptForAnHourAskedAgainAfterItAndStandingInWhileIntelCannotBeReached() = runBlocking {
        val phone = Phone(at)
        assertEquals(emptySet<String>(), phone.check()); assertEquals(documents.sorted(), phone.asked)
        phone.later(at + 600); phone.intel.answers = null
        assertEquals("ten minutes later, a new launch: no request at all", emptySet<String>(), phone.check()); assertEquals(emptyList<String>(), phone.asked)
        val later = at + 3_660; phone.later(later); phone.intel.answers = KitFixtures.StubHttp()::get
        assertEquals(emptySet<String>(), phone.check()); assertEquals("past the hour, once for each", documents.sorted(), phone.asked)
        assertTrue("the fresh copies replace the kept ones", phone.files.kept.values.all { it.storedAt.epochSecond == later })
        phone.later(later + 3 * 3_600); phone.intel.answers = null
        assertEquals("Intel out of reach: asked first, then all four stand in", documents, phone.check()); assertEquals(documents, phone.asked.toSet())
        assertTrue("a copy that stood in is not written back as a fresh one", phone.files.kept.values.all { it.storedAt.epochSecond == later })
        val ends = firstEnds()
        phone.later(ends - 60); assertEquals("a minute before the first one's own end", documents, phone.check())
        phone.later(ends + 60); val e = phone.refusal()
        assertEquals("a minute after it: not a pass, and not a refusal of the enclave", ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, e.code)
        assertEquals("what near.ai's module refused is not kept", emptySet<String>(), phone.files.kept.keys.toSet())
    }

    /** protects: within 30 seconds near.ai's verifiers ask nobody, and a copy that stood in is not taken for a fresh one by the app meanwhile. */
    @Test fun theNextCheckWithinHalfAMinuteAsksNobodyAndStillSaysWhatStoodIn() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200); phone.intel.answers = null
        assertEquals(documents, phone.check()); phone.sdk.answers.asked.clear(); phone.intel.answers = KitFixtures.StubHttp()::get
        phone.sdk.clock.advance(20.seconds)
        assertEquals(documents, phone.check()); assertEquals(emptyList<String>(), phone.asked)
        assertTrue("and none was written back", phone.files.kept.values.all { it.storedAt.epochSecond == at })
        phone.sdk.clock.advance(11.seconds)
        assertEquals("half a minute on, Intel is asked", emptySet<String>(), phone.check()); assertEquals(documents, phone.asked.toSet())
    }

    /** protects: "busy" is an outage, and the service is left alone for as long as it said; an answer is an answer. */
    @Test fun busyStandsInAndAServiceThatAnsweredDoesNot() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200)
        phone.intel.answers = { throw Throttled(mapOf("Retry-After" to "120")) }
        assertEquals(documents, phone.check()); assertEquals(documents.sorted(), phone.asked)
        phone.sdk.clock.advance(60.seconds)
        assertEquals(documents, phone.check()); assertEquals("asked once, not once a check, while it says wait", documents.sorted(), phone.asked)
        phone.sdk.clock.advance(61.seconds)
        assertEquals(documents, phone.check()); assertEquals("its time is over", 2 * documents.size, phone.asked.size)
        for (status in listOf(403, 404, 500, 503)) {
            phone.later(at + 7_200); phone.intel.answers = { url -> throw CollateralHttpException(status, "", url) }
            val e = phone.refusal()
            assertEquals("$status", ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, e.code); assertEquals("http_status", e.details["reason"]); assertEquals(status, e.details["status"])
        }
    }

    /** protects: a service that says "busy" is asked less and less often when it names no wait, and without a copy the SDK hears "busy", not "out of reach" (the iPhone's rule). */
    @Test fun aBusyServiceIsAskedLessOftenAndWithNoCopyItIsStillBusy() = runBlocking {
        var now = Instant.ofEpochSecond(at); var asked = 0; var headers = HttpHeaders(emptyList())
        val kept = KeptDocuments(object : HttpTransport {
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
            override suspend fun send(request: TransportRequest) = TransportResponse(429, headers, ByteArray(0)).also { asked++ }
        }, KeptInMemory(), { now })
        val request = TransportRequest("GET", tcb, timeout = 15.seconds, purpose = RequestPurpose.INTEL_PCS)
        assertEquals(429, kept.send(request).status)
        kept.send(request).let { assertEquals(429, it.status); assertEquals("10", it.headers["Retry-After"]) }
        assertEquals("held, with no copy", 1, asked)
        for (wait in listOf(10L, 20, 40, 80, 120, 120)) {
            now = now.plusSeconds(wait - 1); kept.send(request); val before = asked
            now = now.plusSeconds(1); kept.send(request)
            assertEquals("after $wait s", before + 1, asked)
        }
        for ((named, seconds) in listOf(mapOf("Retry-After" to "300") to 300L, mapOf("Retry-After" to "99999") to 3_600L, mapOf("Retry-After-Ms" to "2500", "Retry-After" to "60") to 3L)) {
            headers = HttpHeaders(named.toList()); now = now.plusSeconds(4_000); kept.send(request)
            assertEquals("$named", "$seconds", kept.send(request).headers["Retry-After"])
        }
    }

    /**
     * protects: a check never ends as "busy" over a document the phone holds (2026-12-24, AMD's certificate of one chip). Another part of the check got it while this one waited for
     * its 429: written already, or arrived and not verified yet.
     */
    @Test fun aBusyAnswerIsNotTheEndWhenAnotherPartGotTheDocument() = runBlocking {
        val chip = "https://kdsintf.amd.com/vcek/v1/Turin/aa?blSPL=1"
        for (written in listOf(true, false)) {
            var now = Instant.ofEpochSecond(at); val late = CompletableDeferred<TransportResponse>(); var asked = 0; val shelf = KeptInMemory()
            val kept = KeptDocuments(object : HttpTransport {
                override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
                override suspend fun send(request: TransportRequest) = if (asked++ == 0) late.await() else TransportResponse(200, HttpHeaders(emptyList()), byteArrayOf(7))
            }, shelf, { now })
            val request = TransportRequest("GET", chip, timeout = 15.seconds, purpose = RequestPurpose.AMD_KDS)
            val first = async(start = CoroutineStart.UNDISPATCHED) { kept.send(request) }
            now = now.plusSeconds(1)
            suspend fun laterAnswer() {
                assertEquals(if (written) 1 else 0, shelf.kept.size)
                now = now.plusSeconds(1); late.complete(TransportResponse(429, HttpHeaders(emptyList()), ByteArray(0)))
                first.await().let { assertEquals("written=$written", 200, it.status); assertEquals(7, it.body.single().toInt()) }
                assertEquals("on hold, and it is still there", 200, kept.send(request).status)
                assertEquals(2, asked)
            }
            val stoodIn = kept.checked(setOf(chip)) { kept.send(request); if (!written) laterAnswer() }.stoodIn
            if (written) laterAnswer()
            assertEquals("a fresh copy is no copy of an outage", emptySet<String>(), stoodIn)
            assertEquals(emptySet<String>(), kept.checked(setOf(chip)) { kept.send(request) }.stoodIn)
        }
    }

    /** protects: two parts of a check share one request, also when a refused quote has the shared answers forgotten while it is on its way. */
    @Test fun aRequestOnItsWayStaysSharedWhenAnswersAreForgotten() = runBlocking {
        var asked = 0; val answer = CompletableDeferred<TransportResponse>()
        val once = AskedOnce(object : HttpTransport {
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
            override suspend fun send(request: TransportRequest): TransportResponse { asked++; return answer.await() }
        })
        val request = TransportRequest("GET", "https://kdsintf.amd.com/vcek/v1/Turin/aa?blSPL=1", timeout = 15.seconds, purpose = RequestPurpose.AMD_KDS)
        val first = async(start = CoroutineStart.UNDISPATCHED) { once.send(request) }
        once.forget()
        val second = async(start = CoroutineStart.UNDISPATCHED) { once.send(request) }
        answer.complete(TransportResponse(200, HttpHeaders(emptyList()), byteArrayOf(7)))
        assertEquals(listOf(200, 200), listOf(first.await().status, second.await().status)); assertEquals(1, asked)
        once.forget(); once.send(request); assertEquals("an answer that was forgotten is asked for again", 2, asked)
    }

    /** protects: a service that takes the request and never answers is an outage: the copy is there before the SDK gives the download up, which it does at the very end of the request's time. */
    // protects: a check that is stopped, by a switch of the model, ends its own requests (2026-12-24: the new model's check waited behind the old one's, which Intel left hanging)
    @Test fun aRequestNobodyWaitsForEnds() = runBlocking {
        val certificates = java.nio.file.Files.createTempDirectory("asked-once").toFile()
        try {
            val a = TestCertificate.generate(certificates, "a", "ip:127.0.0.1")
            LocalTestServer(a).use { s ->
                val shared = AskedOnce(OkHttpTransport(TeemoonHttp.builder().build(), TestCertificate.trustRoots(a)), slowMs = 60_000)
                fun intel(path: String) = TransportRequest("GET", s.url(path), timeout = 20.seconds, purpose = RequestPurpose.INTEL_PCS)
                // five that hang, each wanted by two: all OkHttp lets out to one host
                val (first, second) = List(2) { launch(Dispatchers.IO) { (1..5).map { n -> async { shared.send(intel("/hang?$n")) } }.awaitAll() } }
                while (s.requests.size < 5) delay(5)
                first.cancel(); first.join(); delay(200)
                assertFalse("the other check still waits for them", s.awaitHangClosed(0))
                second.cancel(); second.join()
                assertEquals("the next check's request is not held up", 200, withTimeout(5_000) { shared.send(intel("/ok")) }.status)
                assertEquals(true, s.awaitHangClosed(5))
            }
        } finally { certificates.deleteRecursively() }
    }

    @Test fun aSilentServiceIsAnOutageBeforeTheRequestsTimeIsOver() = runBlocking {
        val phone = Phone(at); phone.check()
        val silent = object : HttpTransport {
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = awaitCancellation()
            override suspend fun send(request: TransportRequest): TransportResponse = awaitCancellation()
        }
        val kept = KeptDocuments(silent, phone.files, { Instant.ofEpochSecond(at + 7_200) })
        repeat(5) { assertEquals(200, withTimeout(500) { kept.send(TransportRequest("GET", tcb, timeout = 500.milliseconds, purpose = RequestPurpose.INTEL_PCS)) }.status) }
    }

    private suspend fun seconds(ask: suspend () -> Unit): Double { val start = System.nanoTime(); ask(); return (System.nanoTime() - start) / 1e9 }

    /** protects: Intel taking every request and saying nothing holds a check for seconds, not once per round of its requests: the root list is asked for only after the others, and a send waits 15 s for its key. */
    @Test fun aSilentServiceHoldsAWholeCheckOnce() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200)
        phone.intel.answers = { awaitCancellation() }
        val first = seconds { assertEquals(documents, phone.check()) }
        assertTrue("$first s", first >= 6 && first < 9)
        phone.sdk.clock.advance(60.seconds); phone.sdk.answers.asked.clear()   // past near.ai's own memory
        val second = seconds { assertEquals(documents, phone.check()) }
        assertTrue("the next check, the same outage: $second s", second < 3); assertEquals(emptyList<String>(), phone.asked)
    }

    /** protects: one document left unanswered while the others come: the copy for that one, and one wait. */
    @Test fun oneSilentDocumentHoldsACheckOnce() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200)
        phone.intel.answers = { url -> if (url == tcb || url.endsWith(".der")) awaitCancellation() else KitFixtures.StubHttp().get(url) }
        val took = seconds { assertEquals(documents.filter { it == tcb || it.endsWith(".der") }.toSet(), phone.check()) }
        assertTrue("$took s", took < 9)
    }

    /** protects: a phone back online asks again at once: a failure that came at once is no silence. */
    @Test fun aFailureThatCameAtOnceSilencesNobody() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200); phone.intel.answers = null
        assertEquals(documents, phone.check()); assertEquals(4, phone.asked.size)
        phone.intel.answers = KitFixtures.StubHttp()::get; phone.sdk.clock.advance(60.seconds)
        assertEquals(emptySet<String>(), phone.check()); assertEquals(8, phone.asked.size)
    }

    /** protects: Intel's silence is not AMD's, it ends, and with no copy the SDK's own limit holds, not the copy's. */
    @Test fun aSilenceIsOneServicesAndNeedsACopy() = runBlocking {
        val crl = NearAIHosts.AMD_KDS + NearSdkAmd.CRL_PATH; val root = documents.single { it.endsWith(".der") && NearAIHosts.INTEL_CERTIFICATES in it }
        val files = KeptInMemory(); for (url in listOf(tcb, root, crl)) files.kept[url] = KeptDocuments.Kept(emptyList(), byteArrayOf(1), Instant.ofEpochSecond(at - 7_200))
        var asked = listOf<String>(); var clock = 0L
        val kept = KeptDocuments(object : HttpTransport {
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
            override suspend fun send(request: TransportRequest): TransportResponse { asked = asked + request.url; delay(200); return TransportResponse(200, HttpHeaders(), byteArrayOf(2)) }
        }, files, { Instant.ofEpochSecond(at) }, patience = 50.milliseconds, clockMs = { clock })
        suspend fun body(url: String) = kept.send(TransportRequest("GET", url, timeout = 15.seconds, purpose = RequestPurpose.INTEL_PCS)).body.single().toInt()
        assertEquals(1, body(tcb)); assertEquals(1, body(root)); assertEquals("its other host is the same service", listOf(tcb), asked)
        assertEquals(1, body(crl)); assertEquals("AMD's is its own", listOf(tcb, crl), asked)
        assertEquals("no copy", 2, body(documents.first { it != tcb && it != root }))
        clock = 29_999; body(root); assertEquals(3, asked.size); clock = 30_000; body(root); assertEquals("half a minute on", 4, asked.size)
    }

    /** The times both apps hold; the rows are the tests above, SeenHardwareTest's (aCheckThatEndedBusyIsMadeAgainWithWhatIsHeldByNow), NearSdkAmdTest's (aListAsksAmdForEachThingOnceAndAllAtOnce) and EndpointDirectoryTest's (the iPhone's conformance/keptdocuments.json). */
    @Test fun theTimesAreTheSharedOnes() {
        val shared = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/keptdocuments.json")!!.readText()) as kotlinx.serialization.json.JsonObject
        assertEquals("${KeptDocuments.PATIENCE.inWholeSeconds}", shared["patienceSeconds"].toString()); assertEquals("${KeptDocuments.QUIET_MS / 1000}", shared["quietSeconds"].toString())
    }

    /** protects: a check never ends as busy with everything it needs in the files; any other failure is not tried again. */
    @Test fun aBusyCheckLooksAtWhatIsHeldNow() = runBlocking {
        val full = Phone(at).also { it.check() }.files
        suspend fun run(reason: String, stored: Set<String>): Pair<Int, NearAIException?> {
            val files = KeptInMemory(); var runs = 0
            val kept = KeptDocuments(object : HttpTransport {
                override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
                override suspend fun send(request: TransportRequest): TransportResponse = throw IOException("offline")
            }, files, { Instant.ofEpochSecond(at) })
            val failure = try { kept.checked(documents) {
                if (++runs == 1) { for (url in stored) files.save(url, full.load(url)!!); throw NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("reason" to reason, "service" to "intel_pcs")) } }; null } catch (e: NearAIException) { e }
            return runs to failure
        }
        assertEquals(2 to null, run("busy", documents))
        run("busy", documents - tcb).let { (runs, e) -> assertEquals(1, runs); assertEquals(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, e?.code) }
        assertEquals(1, run("http_status", documents).first)
    }

    /** protects: a new dcap.wasm that words a refusal otherwise: unseen, it would have good documents thrown away and asked for again for every bad quote. */
    @Test fun everyRefusalOfTheQuoteAloneIsTextOfThePinnedModule() {
        val module = String(ai.teemoon.nearai.verifier.VerifierModule::class.java.getResourceAsStream("dcap.wasm")!!.readBytes(), Charsets.ISO_8859_1)
        assertEquals(19, KeptDocuments.OF_THE_QUOTE_ALONE.size)
        for (message in KeptDocuments.OF_THE_QUOTE_ALONE) assertTrue("dcap.wasm no longer says \"$message\"", message in module)
        assertFalse("Failed to parse TD attributes" in module)
    }

    /** A request that something other than this check ended brought no answer: an outage, not a check that ends unseen. */
    @Test fun aRequestEndedByAnotherIsAnOutage() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200)
        phone.intel.answers = { throw CancellationException("another's") }
        assertEquals(documents, phone.check())
    }

    /** protects: a phone whose clock was set back, or a file somebody wrote, never makes a document fresh. */
    @Test fun aCopyStoredInTheFutureIsNeverUsed() = runBlocking {
        val phone = Phone(at + 86_400); phone.check()
        phone.later(at); phone.check(); assertEquals("asked, though a copy is there", documents.sorted(), phone.asked)
        phone.later(at - 60); phone.intel.answers = null
        assertEquals(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, phone.refusal().code)
    }

    // MARK: what is written, what is removed

    @Test fun nothingIsWrittenUntilAVerificationPassedWithIt() = runBlocking {
        val kit = KitFixtures.StubHttp(); val lower = kit.responses.keys.single { "/tcb?" in it }
        val phone = Phone(at, Intel(KitFixtures.StubHttp(tamper = setOf(lower))::get))
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, phone.refusal().code)
        assertEquals(emptySet<String>(), phone.files.kept.keys.toSet())
    }

    /** What one check was refused with is not written by another that passed without it: with what near.ai's verifier still remembered, say. */
    @Test fun whatACheckWasRefusedWithIsNotWrittenByTheNextOne() = runBlocking {
        val files = KeptInMemory()
        val kept = KeptDocuments(object : HttpTransport {
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
            override suspend fun send(request: TransportRequest) = TransportResponse(200, HttpHeaders(), byteArrayOf(1))
        }, files, { Instant.ofEpochSecond(at) })
        suspend fun ask() = kept.send(TransportRequest("GET", tcb, purpose = RequestPurpose.INTEL_PCS))
        runCatching { kept.checked(setOf(tcb)) { ask(); throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.Rejected("something about the TCB info")) } }
        kept.checked(setOf(tcb)) { }
        assertEquals(emptySet<String>(), files.kept.keys.toSet())
        kept.checked(setOf(tcb)) { ask() }
        assertEquals("asked for again, and passed with", setOf(tcb), files.kept.keys.toSet())
    }

    /** protects: a file on the phone can fail a check, never pass one, and costs one more request, not an hour of checks that fail. */
    @Test fun aKeptCopyThatIsRefusedIsRemovedAndAskedForOnce() = runBlocking {
        // refused by near.ai's module; unreadable to its SDK, which then never reaches the module; and longer than any document may be
        val spoils = mapOf<String, (KeptDocuments.Kept) -> KeptDocuments.Kept>("another byte" to { spoiled(it) }, "no JSON" to { spoiled(it, 0) },
            "no issuer chain" to { KeptDocuments.Kept(emptyList(), it.body, it.storedAt) }, "too long" to { KeptDocuments.Kept(it.headers, it.body + ByteArray(17 shl 20) { ' '.code.toByte() }, it.storedAt) })
        for ((what, spoil) in spoils) {
            val phone = Phone(at); phone.check(); val good = phone.files.kept.getValue(tcb)
            phone.files.kept[tcb] = spoil(good); phone.later(at + 600)
            assertEquals(what, emptySet<String>(), phone.check())
            assertTrue("$what: asked for once: ${phone.asked}", phone.asked.size == phone.asked.toSet().size && tcb in phone.asked)
            assertArrayEquals(what, good.body, phone.files.kept.getValue(tcb).body)
            // and with Intel out of reach it couldn't be had: neither a pass nor the enclave's fault
            phone.files.kept[tcb] = spoil(good); phone.later(at + 1_200); phone.intel.answers = null
            assertEquals(what, ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, phone.refusal().code)
        }
    }

    /** protects: whoever can show the app one bad report does not empty its files, nor make it ask Intel. */
    @Test fun aBadQuoteEmptiesNothingAndAsksNobody() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 600)
        val e = phone.refusal(quote.copyOf().also { it[600] = (it[600] + 1).toByte() })   // in the report data: the quote's own signature fails
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, e.code)
        assertEquals(documents, phone.files.kept.keys.toSet()); assertEquals(emptyList<String>(), phone.asked)
    }

    /** Eight checks run at once and share documents: one that begins while another runs takes nothing from the other's record. */
    @Test fun checksAtOnceEachKnowWhatStoodIn() = runBlocking {
        val phone = Phone(at); phone.check(); phone.later(at + 7_200); phone.intel.answers = null
        val first = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>(); val env = phone.sdk.env()
        suspend fun verify() = IntelCpuVerifier.default(environment = env)(quote.toHex())
        coroutineScope {
            val a = async { env.keptDocuments(documents, {}) { verify().also { first.complete(Unit); go.await() } } }
            first.await()
            val b = async { env.keptDocuments(documents, {}) { go.await(); verify() } }
            kotlinx.coroutines.yield(); go.complete(Unit)
            assertEquals(documents, a.await().stoodIn); assertEquals(documents, b.await().stoodIn)
        }
    }

    /** Only what near.ai's module needs is kept beside a document: its issuer chain. */
    @Test fun noOtherHeaderIsKept() = runBlocking {
        val kit = KitFixtures.StubHttp(); val phone = Phone(at, Intel { url -> kit.get(url).let { (body, headers) -> body to headers + ("Set-Cookie" to "a=b") } })
        phone.check()
        val headers = phone.files.kept.values.flatMap { it.headers }
        assertTrue("$headers", headers.isNotEmpty() && headers.all { it.first.endsWith("-Issuer-Chain", ignoreCase = true) })
    }

    // MARK: the files

    /** The same through the app's files, over a new process each time. */
    @Test fun theFilesOutliveAProcess() = runBlocking {
        val folder = File(tmp.root, "kept"); val intelNow = Intel()
        suspend fun launch(at: Long) = TestSdk(intelNow, at, shelf = KeptFiles(folder)).let { sdk -> DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex) to sdk.answers.asked.size }
        assertEquals(4, launch(at).also { assertTrue(it.first.isVerified) }.second)
        assertEquals("one file per document, nothing half-written", 4, folder.listFiles()!!.size); assertTrue(folder.listFiles()!!.all { Regex("[0-9a-f]{64}").matches(it.name) })
        intelNow.answers = null
        assertEquals(0, launch(at + 600).also { assertTrue(it.first.isVerified) }.second)
        assertTrue(launch(at + 7_200).first.isVerified)
    }

    /** A file that does not read as one of these is no copy, and nothing it holds fails a check. */
    @Test fun aFileThatDoesNotReadIsNoCopy() = runBlocking {
        val files = KeptFiles(File(tmp.root, "kept")); val url = "https://a.invalid/1"; val stored = Instant.ofEpochMilli(1_766_000_000_123)
        assertNull("no folder yet", files.load(url)); files.remove(url)
        files.save(url, KeptDocuments.Kept(listOf("X-Issuer-Chain" to "a%0Ab"), byteArrayOf(1, 2, 3), stored))
        val back = files.load(url)!!
        assertEquals(listOf("X-Issuer-Chain" to "a%0Ab"), back.headers); assertArrayEquals(byteArrayOf(1, 2, 3), back.body); assertEquals(stored, back.storedAt)
        val file = files.file(url); val good = file.readBytes()
        for (bad in listOf(ByteArray(0), good.copyOf(good.size - 1), good + 0, good.copyOf().also { it[2] = 'x'.code.toByte() }, "{}".toByteArray(), ByteArray(64) { 0xff.toByte() },
            "nearai-collateral-v1\n".toByteArray() + ByteArray(40))) { file.writeBytes(bad); assertNull("${bad.size} bytes", files.load(url)) }
        file.writeBytes(good); assertNotNull(files.load(url))
        files.save(url, KeptDocuments.Kept(emptyList(), ByteArray((16 shl 20) + 1), stored)); assertEquals("too long: the one before stays", 3, files.load(url)!!.body.size)
        java.io.RandomAccessFile(file, "rw").use { it.setLength(40L shl 20) }; assertNull(files.load(url))
        files.remove(url); assertFalse(file.exists())
        // a folder that can't be written: no copy, no failure
        val blocked = File(tmp.root, "a file").also { it.writeText("x") }
        KeptFiles(blocked).save(url, KeptDocuments.Kept(emptyList(), ByteArray(1), stored)); assertNull(KeptFiles(blocked).load(url))
    }
}
