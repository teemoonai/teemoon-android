// What a report's hardware signed, seen as near.ai's SDK asks its own CPU verifiers for it (docs/SDK_ADOPTION.md, section 15.4): the SDK's answer is handed
// back as it is, asks nobody twice, and is what teemoon's own reading of the report is held to. iOS port pending (1.2.2).
@file:OptIn(ai.near.inference.SdkClockApi::class)

package ai.teemoon.confidential

import ai.near.inference.AttestationDecoding
import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.near.inference.ErrorCode
import ai.near.inference.IntelCpuVerifier
import ai.near.inference.NearAIException
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.json.GoJson
import ai.near.inference.verifier.TeemoonTestEngines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeenHardwareTest {
    init { TestEngine.install() }

    private val quote = KitFixtures.quoteHex
    private fun flipped(q: String, byte: Int) = q.hexToBytes().also { it[byte] = (it[byte].toInt() xor 1).toByte() }.toHex()
    private fun decoded(entry: JsonObject): AttestationReport = AttestationDecoding.decode(GoJson.read(entry.toString().toByteArray()), model = true)

    /** Intel is asked for a quote's four documents once, though two quotes are checked at the same time; the SDK gets what its own verifier said; only the report's own quote is kept. */
    @Test fun theReportsOwnQuoteIsSeenAndNobodyIsAskedTwice() = runBlocking {
        val sdk = TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs); val seen = SeenHardware(); val body = QuoteParser.parseHex(quote).body
        val report = AttestationReport(intelQuote = "0x" + quote.uppercase())
        val intel = watching(report, sdk.env(), seen).intel!!
        // the compose manager's quote is another one: the report's stands for it here in a report that is not it
        val managers = SeenHardware(); val forManager = watching(AttestationReport(intelQuote = flipped(quote, 600)), sdk.env(), managers).intel!!
        val said = coroutineScope { listOf(async(Dispatchers.Default) { intel(quote) }, async(Dispatchers.Default) { forManager(quote) }).awaitAll() }
        assertEquals("four documents, not eight", 4, sdk.answers.asked.size)
        val own = IntelCpuVerifier.default(environment = sdk.env())(quote)
        for (s in said) { assertEquals(own.tcbStatus, s.tcbStatus); assertArrayEquals(own.reportData, s.reportData); assertEquals(own.debugEnabled, s.debugEnabled) }
        assertArrayEquals(body.reportData, seen.tdx!!.reportData); assertArrayEquals(body.mrConfigId, seen.tdx!!.mrConfigId); assertArrayEquals(body.rtmr3, seen.tdx!!.rtmr3); assertNull(seen.snp)
        assertTrue("another quote's fields are not this report's", managers.tdx == null && managers.snp == null)
    }

    /** The same for AMD, through the whole check of a recorded report. */
    @Test fun anAmdReportsFieldsAreSeen() = runBlocking {
        val c = LiveDsv41.snpAbliterated; val sdk = TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT); val report = decoded(c.list[0])
        val passed = ReportVerifier.Sdk(sdk.env()).model(report, ClientBinding(c.nonce)); val own = SnpEvidence.decode(report.dstackAttestation).report
        assertNull(passed.hardware.tdx); val snp = passed.hardware.snp!!
        assertArrayEquals(own.reportData, snp.reportData); assertArrayEquals(own.hostData, snp.hostData); assertArrayEquals(own.measurement, snp.measurement)
        assertEquals("the list, the chain and the chip's certificate, once", 3, sdk.answers.asked.size)
    }

    /**
     * protects: the kept documents outlive a bad report. near.ai's module refuses a changed deployment in the words of a refused quote; checked around the whole report, the
     * good documents of that check were not written, and copies were removed. They are written, they stay, and nobody is asked for them again.
     */
    @Test fun aRefusedDeploymentEmptiesNothing() = runBlocking {
        val c = LiveDsv41.snpAbliterated; val shelf = KeptInMemory(); val amd = object : CollateralHttpClient {
            var up = true; val service = KdsFixtures()
            override suspend fun get(url: String) = if (up) service.get(url) else throw java.io.IOException("offline")
        }
        val sdk = TestSdk(amd, AmdFixtures.CAPTURED_AT, shelf = shelf)
        val info = c.list[0].getValue("info") as JsonObject; val tcb = info.getValue("tcb_info") as JsonObject
        val compose = (tcb.getValue("app_compose") as kotlinx.serialization.json.JsonPrimitive).content
        val changed = JsonObject(c.list[0] + ("info" to JsonObject(info + ("tcb_info" to JsonObject(tcb + ("app_compose" to kotlinx.serialization.json.JsonPrimitive("$compose ")))))))
        suspend fun check(entry: JsonObject) = NearReports(sdk.env).check(decoded(entry), ClientBinding(c.nonce))
        assertEquals(NearSdk.Outcome.HARD, check(changed).outcome)
        assertEquals("the list, the chain and the chip's certificate are kept", 3, shelf.kept.size)
        sdk.setTime(AmdFixtures.CAPTURED_AT + 600); sdk.launch(); amd.up = false; sdk.answers.asked.clear()
        assertEquals("refused again, over the same documents", NearSdk.Outcome.HARD, check(changed).outcome)
        assertEquals(3, shelf.kept.size)
        assertNotNull("the good report passes with them", check(c.list[0]).verified)
        assertEquals("nobody is asked again", emptyList<String>(), sdk.answers.asked.toList())
    }

    /**
     * protects: a check that gave up on AMD's 429 never ends as busy while the phone holds the certificate another part of the same check got after it (2026-12-24). A refusal of
     * evidence stays one, and a missing document asks nobody.
     */
    @Test fun aCheckThatEndedBusyIsMadeAgainWithWhatIsHeldByNow() = runBlocking {
        val c = LiveDsv41.snpAbliterated; var refusals = 2
        val sdk = TestSdk({ url -> if ("SPL=" in url && refusals-- > 0) throw Throttled() else KdsFixtures().get(url) }, AmdFixtures.CAPTURED_AT)
        val good = decoded(c.list[0]); val e = AmdFixtures.evidence(c.list[0])
        val bytes = e.reportBytes.copyOf().also { it[0x90] = (it[0x90].toInt() xor 1).toByte() }   // the measurement, under AMD's signature: the same chip's documents
        val forged = decoded(JsonObject(c.list[0] + ("dstack_attestation" to kotlinx.serialization.json.JsonPrimitive(SnpSynth.encode(SnpEvidence(bytes, e.certChain, e.mrConfig, e.stackReportData, e.vmConfig))))))
        val reports = NearReports(sdk.env); val binding = ClientBinding(c.nonce)
        val list = NearReports.Listed.Given(listOf(c.list[0], c.list[0]), listOf(good, forged), binding, NearEncryption.TODAY)
        val busy = reports.check(good, binding)
        assertTrue("$busy", busy.outcome == NearSdk.Outcome.CANT && busy.retryAfterMs != null && busy.verified == null)
        val asked = sdk.answers.asked.size
        assertTrue("not held: nobody is asked", reports.again(list, listOf(busy, busy)).all { it === busy } && sdk.answers.asked.size == asked)
        // AMD's wait is over, and the node's own check of the same chip gets the certificate
        sdk.clock.advance(kotlin.time.Duration.parse("30s"))
        assertTrue(sdk.amd.check(e, AmdFixtures.CAPTURED_AT) is SnpAuth.Verified)
        val after = sdk.answers.asked.size; val refused = reports.check(forged, binding)
        assertEquals("the forged entry is evidence once its documents are held", NearSdk.Outcome.HARD, refused.outcome)
        val again = reports.again(list, listOf(busy, refused))
        assertNotNull("${again[0]}", again[0].verified); assertTrue(again[1] === refused)
        assertEquals("AMD was asked for what is held", after, sdk.answers.asked.size)
    }

    // protects: the two-reader rule: a report passes only when what the hardware signed is what teemoon reads in it, and it is one kind of hardware
    @Test fun whatTheHardwareSignedMustBeWhatTeemoonReads() = runBlocking {
        val snpCapture = LiveDsv41.snpAbliterated
        for (report in listOf(decoded(NearKit.list.list[0]), decoded(snpCapture.list[0]))) {
            val right = NearKit.signed(report); val tdx = right.tdx; val snp = right.snp
            fun other(b: ByteArray) = b.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            val wrong = buildList {
                add("nothing seen" to SeenHardware())
                add("both kinds" to SeenHardware(tdx ?: SeenHardware.Tdx(ByteArray(64), ByteArray(48), ByteArray(48)), snp ?: SeenHardware.Snp(ByteArray(64), ByteArray(32), ByteArray(48))))
                add("the other kind" to if (tdx != null) SeenHardware(snp = SeenHardware.Snp(tdx.reportData, ByteArray(32), ByteArray(48))) else SeenHardware(tdx = SeenHardware.Tdx(snp!!.reportData, ByteArray(48), ByteArray(48))))
                tdx?.run { add("report data" to SeenHardware(SeenHardware.Tdx(other(reportData), mrConfigId, rtmr3))); add("MRCONFIGID" to SeenHardware(SeenHardware.Tdx(reportData, other(mrConfigId), rtmr3))); add("RTMR3" to SeenHardware(SeenHardware.Tdx(reportData, mrConfigId, other(rtmr3)))) }
                snp?.run { add("report data" to SeenHardware(snp = SeenHardware.Snp(other(reportData), hostData, measurement))); add("host data" to SeenHardware(snp = SeenHardware.Snp(reportData, other(hostData), measurement))); add("measurement" to SeenHardware(snp = SeenHardware.Snp(reportData, hostData, other(measurement)))) }
            }
            suspend fun check(seen: SeenHardware) = NearReports({ SdkEnvironment() }, verifier = { object : ReportVerifier {
                private val yes = VerifiedReport(verifiedReport(SigningIdentity(SigningAlgorithm.ED25519, "00"), report), seen)
                override suspend fun gateway(report: AttestationReport, binding: ClientBinding) = yes
                override suspend fun model(report: AttestationReport, binding: ClientBinding) = yes
                override suspend fun unlikeTeemoons(evidence: SnpEvidence): SnpAuth? = null
            } }).check(report, ClientBinding("00".repeat(32)))
            assertNotNull("precondition: its own fields pass", check(right).verified)
            for ((what, seen) in wrong) check(seen).let { assertNull("$what: $it", it.verified); assertEquals(what, NearSdk.Outcome.HARD, it.outcome) }
        }
    }

    // protects: "couldn't check" is never "failed": what a verifier throws that is no error of the SDK's says nothing of the enclave. The SDK reads it as the evidence refused.
    @Test fun aCheckThatSomethingElseEndedIsNotTheEnclaveFailing() = runBlocking {
        for (thrown in listOf(CancellationException("another's"), IllegalStateException("glue"))) {
            val network = object : ai.near.inference.HttpTransport {
                override suspend fun stream(request: ai.near.inference.TransportRequest) = error("nothing here streams")
                override suspend fun send(request: ai.near.inference.TransportRequest) = throw thrown
            }
            for (entry in listOf(NearKit.list.list[0], LiveDsv41.snpAbliterated.list[0])) {
                val check = NearReports({ SdkEnvironment(network, ai.near.inference.SdkClock.system, verifierEngine = NearSdkVerifiers.engine) }).check(decoded(entry), ClientBinding(if ("intel_quote" in entry && entry["intel_quote"].toString().length > 10) NearKit.list.nonce else LiveDsv41.snpAbliterated.nonce))
                assertNull(check.verified); assertEquals("$thrown: $check", NearSdk.Outcome.CANT, check.outcome)
            }
        }
        // a module call that something else ended: the SDK's own verifiers throw that on as a cancel, and are asked through [watching]
        val ended = TeemoonTestEngines.around { op, call -> if (op == "verify" || op == "verify_snp_report") throw CancellationException("another's") else call() }
        val c = LiveDsv41.snpAbliterated; val amdReport = NearSdkSnp.report(AmdFixtures.evidence(c.list[0]))
        for ((what, ask) in listOf<Pair<String, suspend () -> Any>>(
            "intel" to { watching(AttestationReport(intelQuote = quote), TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs, engine = { ended }).env(), SeenHardware()).intel!!(quote) },
            "amd" to { watching(AttestationReport(), TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT, engine = { ended }).env(), SeenHardware()).amd!!(amdReport) })) {
            val e = runCatching { ask() }.exceptionOrNull()
            assertTrue("$what: $e", e is NearAIException && NearSdk.outcome(e, NearSdk.Leg.LISTED) == NearSdk.Outcome.CANT)
        }
        // and straight at the seam, whatever the SDK's downloads make of it: its verifier itself is ended or breaks
        for (thrown in listOf<Exception>(CancellationException("another's"), IllegalStateException("glue"))) {
            val e = runCatching { orCouldntCheck<Unit> { throw thrown } }.exceptionOrNull()
            assertTrue("$e", e is NearAIException && NearSdk.outcome(e, NearSdk.Leg.LISTED) == NearSdk.Outcome.CANT && e.cause === thrown)
        }
        val own = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE)
        assertTrue("the SDK's own errors as they are", runCatching { orCouldntCheck<Unit> { throw own } }.exceptionOrNull() === own)
    }
}
