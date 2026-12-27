// What a check costs Intel and AMD, and what it does when they can't be reached (docs/SDK_ADOPTION.md, D5, D6; the maintainer's calls of
// 2026-12-17 and 2026-12-22). iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.nearai.AttestationDecoding
import ai.teemoon.nearai.ClientBinding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

class KeptDocumentsTest {
    init { TestEngine.install() }
    @get:Rule val tmp = TemporaryFolder()

    // protects: "eight listed reports must not cost eight sets of requests" (the maintainer's call, 2026-12-22): Intel's documents are a platform's
    @Test fun eightMachinesOfOnePlatformCostIntelFourRequests() = runBlocking {
        val kit = KitFixtures.StubHttp(); val three = CompletableDeferred<Unit>()
        // Intel answers nothing until every report has asked, and the root list, asked for last, never: what is counted is what eight reports ask for
        val sdk = TestSdk({ url -> if (url.endsWith(".der")) awaitCancellation(); three.await(); if ("/tcb" in url) kit.responses.entries.first { "/tcb" in it.key }.value else kit.get(url) }, KitFixtures.nowSecs)
        val reports = Live20261222.lists.flatMap { it.list }.filter { e -> e["intel_quote"].toString().length > 10 }.map { NearSdkTdxQuotes.raw(it) }
            .distinctBy { PckCertInfo.from(QuoteParser.parse(it))!!.certChainPem }
        val quotes = List(8) { reports[it % reports.size] }
        assertTrue("machines of one platform: ${reports.size}", reports.size >= 4 && reports.map { PckCertInfo.from(QuoteParser.parse(it))!!.fmspc }.toSet().size <= 2)
        val scope = CoroutineScope(Dispatchers.Default)
        repeat(8) { i -> scope.async { sdk.tdx.check(quotes[i], PckCertInfo.from(QuoteParser.parse(quotes[i]))!!) } }
        delay(1_500); three.complete(Unit)
        withTimeout(20_000) { while (sdk.answers.count(".der") == 0) delay(20) }
        delay(500)
        val platforms = quotes.map { PckCertInfo.from(QuoteParser.parse(it))!!.fmspc }.toSet().size
        assertEquals("one TCB info per platform, one PCK list, one QE identity, one root list: ${sdk.answers.asked}", platforms + 3, sdk.answers.asked.size)
        scope.cancel()
    }

    private val chip = LiveDsv41.snpAbliterated.list[0].let(AmdFixtures::evidence)
    private fun crlEnds(): Instant = (java.security.cert.CertificateFactory.getInstance("X.509").generateCRL(AmdFixtures.crl.inputStream()) as java.security.cert.X509CRL).nextUpdate.toInstant()

    // protects: AMD's revocation list is asked for again every hour, and counts to its own end date while AMD can't be reached (the maintainer's call, 2026-12-17)
    @Test fun amdsListIsAskedForHourlyAndCountsToItsEndDateInAnOutage() = runBlocking {
        val at = AmdFixtures.CAPTURED_AT; var up = true
        val kds = KdsFixtures(); val sdk = TestSdk({ url -> if (up) kds.get(url) else throw IOException("offline") }, at)
        assertTrue(sdk.amd.check(chip, at) is SnpAuth.Verified)
        fun later(t: Long) { sdk.setTime(t); sdk.launch(); sdk.answers.asked.clear() }
        later(at + 30 * 60); assertTrue(sdk.amd.check(chip, 0) is SnpAuth.Verified)
        assertEquals("inside the hour nothing is asked", emptyList<String>(), sdk.answers.paths)
        later(at + 2 * 3600); assertTrue(sdk.amd.check(chip, 0) is SnpAuth.Verified)
        assertEquals("the list again, the certificates not", listOf(NearSdkAmd.CRL_PATH), sdk.answers.paths)
        up = false
        val ends = crlEnds().epochSecond; val limit = 400L * 86_400   // the longest the SDK's store allowed, until 2026-12-24; there is no limit now but the document's own
        // two hours later, and just inside whichever ends first, the list's own date or that
        for (t in listOf(at + 4 * 3600, minOf(ends, at + 2 * 3600 + limit) - 60)) { later(t); assertTrue("$t: ${sdk.log}", sdk.amd.check(chip, 0) is SnpAuth.Verified) }
        // past its end it is no list, whatever the limit
        later(maxOf(ends, at + 2 * 3600 + limit) + 60); val lapsed = sdk.amd.check(chip, 0)
        assertTrue("$lapsed", lapsed is SnpAuth.Unreachable || lapsed is SnpAuth.RevocationUnchecked)
    }

    // protects: an Intel outage keeps today's meaning: kept documents inside their own dates still verify, silently, and nothing is kept past them
    @Test fun intelsDocumentsStandInWhileIntelCantBeReached() = runBlocking {
        val at = KitFixtures.nowSecs; var up = true; val kit = KitFixtures.StubHttp()
        val sdk = TestSdk({ url -> if (up) kit.get(url) else throw IOException("offline") }, at)
        assertTrue(DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex).isVerified); assertEquals(4, sdk.answers.asked.size)
        up = false
        sdk.setTime(at + 5 * 3600); sdk.launch()
        assertTrue("${sdk.log}", DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex).isVerified)
        sdk.setTime(at + 400L * 86_400); sdk.launch()
        assertTrue("a lapsed document never stands in", DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex).isUnchecked)
    }

    /** The app's files keep the documents an outage needs: a new one deletes no other, however old. */
    @Test fun aNewDocumentDoesNotDeleteTheOnesAnOutageNeeds() = runBlocking {
        val store = KeptFiles(java.io.File(tmp.root, NearSdk.KEPT_DIRECTORY)); val old = "https://a.invalid/one platform"; val new = "https://a.invalid/another"
        store.save(old, KeptDocuments.Kept(emptyList(), byteArrayOf(1), Instant.now().minus(Duration.ofHours(30))))
        store.save(new, KeptDocuments.Kept(emptyList(), byteArrayOf(2), Instant.now()))
        assertNotNull(store.load(old)); assertNotNull(store.load(new))
        NearSdk.clearKept(tmp.root)
        assertNull("the last near.ai provider's removal takes them", store.load(new))
    }

    // protects: "asked for again after an hour" holds across the phone's sleep (security review, 2026-12-23). The minute for which one answer
    // is shared was read on System.nanoTime, which stands still while the phone sleeps: a check made after hours of sleep was handed the
    // documents of the check before it as if Intel and AMD had just answered, and the SDK then kept them as new for another hour. The app
    // gives its checks the clock that counts sleep; the shared answers are a minute old on that one.
    @Test fun aSharedAnswerIsAMinuteOldOnTheClockThatCountsSleep() = runBlocking {
        var boot = 0L; var sent = 0
        val network = object : ai.teemoon.nearai.HttpTransport {
            override suspend fun stream(request: ai.teemoon.nearai.TransportRequest) = error("nothing here streams")
            override suspend fun send(request: ai.teemoon.nearai.TransportRequest): ai.teemoon.nearai.TransportResponse { sent++; return ai.teemoon.nearai.TransportResponse(200, ai.teemoon.nearai.HttpHeaders(), ByteArray(0)) }
        }
        val shared = NearSdkHardware({ ai.teemoon.nearai.SdkEnvironment(network) }, bootClockMs = { boot }).environment().transport
        val list = ai.teemoon.nearai.TransportRequest("GET", "https://kdsintf.amd.com/vcek/v1/Turin/crl", purpose = ai.teemoon.nearai.RequestPurpose.AMD_KDS)
        shared.send(list); shared.send(list)
        assertEquals("precondition: one answer serves the reports of one check", 1, sent)
        boot = AskedOnce.REUSE_MS   // the phone slept: for the process itself no time passed
        shared.send(list)
        assertEquals("the check after the sleep was handed the answer of the check before it", 2, sent)
    }

    /** One answer serves who asks at the same time and for a minute after; a refusal, a failure and a refused document do not stay. */
    @Test fun oneAnswerServesOneCheckAndNoMore() = runBlocking {
        var now = 0L; val asked = ArrayList<String>(); var status = 200
        val once = AskedOnce(object : ai.teemoon.nearai.HttpTransport {
            override suspend fun stream(request: ai.teemoon.nearai.TransportRequest) = error("nothing here streams")
            override suspend fun send(request: ai.teemoon.nearai.TransportRequest): ai.teemoon.nearai.TransportResponse { asked += request.url; if (status < 0) throw IOException("offline"); return ai.teemoon.nearai.TransportResponse(status, ai.teemoon.nearai.HttpHeaders(), ByteArray(0)) }
        }) { now }
        suspend fun ask(url: String = "https://a.invalid/1", purpose: ai.teemoon.nearai.RequestPurpose = ai.teemoon.nearai.RequestPurpose.INTEL_PCS) = runCatching { once.send(ai.teemoon.nearai.TransportRequest("GET", url, purpose = purpose)).status }.getOrNull()
        ask(); ask(); assertEquals(1, asked.size)
        now = AskedOnce.REUSE_MS; ask(); assertEquals("a minute, no more", 2, asked.size)
        once.forget(); ask(); assertEquals(3, asked.size)
        once.forget(); status = 503; ask(); ask(); assertEquals("a refusal is not kept", 5, asked.size)
        status = -1; assertNull(ask()); assertNull(ask()); assertEquals(7, asked.size)
        status = 200; asked.clear(); repeat(2) { ask(purpose = ai.teemoon.nearai.RequestPurpose.ATTESTATION) }; assertEquals("near.ai's own requests are never answered from memory", 2, asked.size)
    }

    private class Net(val answer: suspend (Int, ai.teemoon.nearai.TransportRequest) -> Int) : ai.teemoon.nearai.HttpTransport {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        override suspend fun stream(request: ai.teemoon.nearai.TransportRequest) = error("nothing here streams")
        override suspend fun send(request: ai.teemoon.nearai.TransportRequest): ai.teemoon.nearai.TransportResponse {
            val n = asked.incrementAndGet(); return ai.teemoon.nearai.TransportResponse(answer(n, request), ai.teemoon.nearai.HttpHeaders(), byteArrayOf(n.toByte())) }
    }
    private fun get(purpose: ai.teemoon.nearai.RequestPurpose) = ai.teemoon.nearai.TransportRequest("GET", "https://a.invalid/1", purpose = purpose)

    /** protects: a request whose connection lost its packets does not hold the check for as long as they take: Intel is asked once more beside it, and the first answer counts. */
    @Test fun aSlowIntelRequestIsAskedOnceMoreBesideIt() = runBlocking {
        val intel = ai.teemoon.nearai.RequestPurpose.INTEL_PCS
        suspend fun sent(purpose: ai.teemoon.nearai.RequestPurpose, answer: suspend (Int, ai.teemoon.nearai.TransportRequest) -> Int): Pair<Any?, Int> {
            val net = Net(answer); val once = AskedOnce(net, slowMs = 20)
            val got = kotlinx.coroutines.withTimeoutOrNull(5_000) { runCatching { once.send(get(purpose)).body[0].toInt() }.getOrElse { it.message } }
            return got to net.asked.get()
        }
        assertEquals("the second answer, the first never came", 2 to 2, sent(intel) { n, _ -> if (n == 1) kotlinx.coroutines.awaitCancellation() else 200 })
        assertEquals("the first, late but before the second", 1 to 2, sent(intel) { n, _ -> if (n == 1) { kotlinx.coroutines.delay(60); 200 } else kotlinx.coroutines.awaitCancellation() })
        assertEquals("the second failed, the first still counts", 1 to 2, sent(intel) { n, _ -> if (n == 1) { kotlinx.coroutines.delay(60); 200 } else throw IOException("reset") })
        assertEquals("an answer in time is asked for once", 1 to 1, sent(intel) { _, _ -> 200 })
        assertEquals("a failure in time too", "offline" to 1, sent(intel) { _, _ -> throw IOException("offline") })
        assertEquals("both failed", "2" to 2, sent(intel) { n, _ -> if (n == 1) { kotlinx.coroutines.delay(60); throw IOException("1") } else { kotlinx.coroutines.delay(60); throw IOException("2") } }.let { if (it.first == "1") "2" to it.second else it })
        assertEquals("AMD counts requests: never twice", 1 to 1, sent(ai.teemoon.nearai.RequestPurpose.AMD_KDS) { _, _ -> kotlinx.coroutines.delay(60); 200 })
    }

    /** protects: keys asked for ahead serve one check's verdicts: one that asks again once NVIDIA has answered (its keys changed) gets NVIDIA's answer and not that one. */
    @Test fun anAnswerSentForAheadServesUntilItsHostHasAnsweredAVerdict() = runBlocking {
        val nvidia = ai.teemoon.nearai.RequestPurpose.NVIDIA_NRAS
        var now = 0L; var status = 200; val net = Net { _, _ -> status }; val once = AskedOnce(net) { now }
        suspend fun ask() = once.send(get(nvidia)).body[0].toInt()
        once.ahead(get(nvidia)); once.ahead(get(nvidia))
        assertEquals("the answer sent for ahead", listOf(1, 1), listOf(ask(), ask()))
        assertEquals(2, once.send(ai.teemoon.nearai.TransportRequest("POST", "https://a.invalid/verdict", purpose = nvidia)).body[0].toInt())
        assertEquals("asked again after a verdict", listOf(3, 4), listOf(ask(), ask()))
        once.ahead(get(nvidia)); now += AskedOnce.AHEAD_MS; val before = net.asked.get(); assertEquals("too old", before + 1, ask())
        status = 503; once.ahead(get(nvidia)); kotlinx.coroutines.delay(50); status = 200; assertEquals("a refusal is not the answer", net.asked.get() + 1, ask())
    }

    // protects: a kept document that stood in is not taken for a fresh one: AMD is asked again by the next check. "Next" is one over 30 seconds later:
    // near.ai's verifiers remember for that long what a check passed with, and are not told that this copy stood in (the maintainer's side, 2026-12-24)
    @Test fun aDocumentThatStoodInIsAskedForAgainAtTheNextCheck() = runBlocking {
        val at = AmdFixtures.CAPTURED_AT; var up = true; val kds = KdsFixtures()
        val sdk = TestSdk({ url -> if (up) kds.get(url) else throw IOException("offline") }, at)
        assertTrue(sdk.amd.check(chip, at) is SnpAuth.Verified)
        up = false; sdk.setTime(at + 2 * 3600); sdk.launch()
        assertTrue("${sdk.log}", sdk.amd.check(chip, 0) is SnpAuth.Verified)
        up = true; sdk.answers.asked.clear(); sdk.clock.advance(31.seconds)
        assertTrue(sdk.amd.check(chip, 0) is SnpAuth.Verified)
        assertEquals("AMD's list, by the next check, in the same process", listOf(NearSdkAmd.CRL_PATH), sdk.answers.paths)
    }

    // protects: an outage costs AMD one request a check. (Until 2026-12-24 the check ran a second time on what was kept, and this said that the
    // second pass asks nobody; now the kept copy stands in under the first, docs/SDK_ADOPTION.md section 15.)
    @Test fun anOutageCostsAmdOneRequestACheck() = runBlocking {
        val at = AmdFixtures.CAPTURED_AT; var up = true; val kds = KdsFixtures(); val tried = ArrayList<String>()
        val sdk = TestSdk({ url -> if (up) kds.get(url) else { tried += url; throw IOException("offline") } }, at)
        assertTrue(sdk.amd.check(chip, at) is SnpAuth.Verified)
        up = false; sdk.setTime(at + 2 * 3600); sdk.launch()
        assertTrue("${sdk.log}", sdk.amd.check(chip, 0) is SnpAuth.Verified)
        assertEquals("AMD's list was asked for once: $tried", 1, tried.size)
    }

    /** A check says which kept documents stood in; nothing on screen reads it (the maintainer's call: today's meaning). */
    @Test fun theOriginOfAStandInIsOnTheResult() = runBlocking {
        val c = LiveDsv41.snpAbliterated; val at = AmdFixtures.CAPTURED_AT; var up = true; val kds = KdsFixtures()
        val sdk = TestSdk({ url -> if (up) kds.get(url) else throw IOException("offline") }, at)
        val report = AttestationDecoding.decode(ai.teemoon.nearai.json.GoJson.read(c.list[0].toString().toByteArray()), model = true)
        suspend fun check() = NearKit.reports(env = sdk.env).check(report, ClientBinding(c.nonce)).also { assertNotNull("${sdk.log}", it.verified) }.stoodIn
        assertEquals(emptySet<String>(), check())
        up = false; sdk.setTime(at + 2 * 3600); sdk.launch()
        assertEquals(setOf(ai.teemoon.nearai.NearAIHosts.AMD_KDS + NearSdkAmd.CRL_PATH), check())
    }
}

internal object NearSdkTdxQuotes {
    fun raw(entry: kotlinx.serialization.json.JsonObject): ByteArray = (entry.getValue("intel_quote") as kotlinx.serialization.json.JsonPrimitive).content.hexToBytes()
}
