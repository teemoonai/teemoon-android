// protects (and s; docs/SDK_ADOPTION.md step 4): AMD's key server through near.ai's shared SDK, as
// teemoon's gate reads it. Throttled is "busy" and no answer is "unreachable": each its own line, both block, neither is a pass; what AMD
// served and could not be used is never said as the enclave failing; a forged report cannot empty what is kept nor read as busy; and what is
// kept (across launches too) is verified again at every use. How the SDK downloads, waits and holds is its own suites' (AmdKdsTest,
// AmdCpuVerifierTest, ServiceDownloadsTest), which run in this build; what teemoon keeps, KeptDocumentsRuleTest's. iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

class NearSdkAmdTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val capture = LiveDsv41.snpAbliterated
    private val evidence = AmdFixtures.evidence(capture.list[0])
    private val otherChip = capture.list.map(AmdFixtures::evidence).first { !it.report.chipId.contentEquals(evidence.report.chipId) }
    private val at = AmdFixtures.CAPTURED_AT

    /** AMD's key server that refuses with [refusals], in order, then serves the day's fixtures. A refusal answers the paths [on] takes. */
    private class Kds(vararg refusals: Exception, private val on: (String) -> Boolean = { "SPL=" in it }) : CollateralHttpClient {
        val refusals = ArrayDeque(refusals.toList())
        override suspend fun get(url: String) = (if (on(url)) refusals.removeFirstOrNull() else null)?.let { throw it } ?: KdsFixtures().get(url)
    }
    private fun down(status: Int = -1) = CollateralHttpClient { url -> throw CollateralHttpException(status, "kdsintf.amd.com", url) }

    /** The app's files, whose entries a test can read and spoil. */
    private class Store : KeptDocuments.Shelf {
        val items = ConcurrentHashMap<String, KeptDocuments.Kept>()
        override suspend fun load(url: String) = items[url]
        override suspend fun save(url: String, kept: KeptDocuments.Kept) { items[url] = kept }
        override suspend fun remove(url: String) { items.remove(url) }
        fun bytes() = items.map { (k, v) -> k to v.body.toList() }.toMap()
    }

    private fun blocks(auth: SnpAuth, why: ModelCandidates.Why, line: String) {
        assertEquals("$auth", ModelCandidates.Result.Mismatch(why), ModelCandidates.checkSnp(capture.list[0], capture.key, capture.nonce, auth).first)
        assertEquals("$auth", line, ReadEnclaveReason.snp(why))
        val leg = SnpLeg(auth, why, null, null)
        assertFalse("$auth", leg.clean)
        // the hardware slot says AMD's outage as unchecked; the mismatch above is what blocks (docs/SNP_RULES.md section 8)
        assertEquals("$auth", why != ModelCandidates.Why.HARDWARE_UNREACHABLE, leg.dcap.verification.isHardFailure)
    }

    /** One 429 is waited out for as long as AMD asks, and the report verifies. */
    @Test fun oneThrottledAnswerIsWaitedOut() = runBlocking {
        val sdk = TestSdk(Kds(Throttled(mapOf("Retry-After" to "2"))), at)
        assertTrue(sdk.amd.check(evidence, at) is SnpAuth.Verified)
        assertEquals("the hint, not a delay of our own", listOf(2_000L), sdk.clock.delays.map { it.inWholeMilliseconds })
        assertEquals(4, sdk.answers.asked.size)
    }

    /** Throttled again is busy (AMD was reached), and AMD is left alone meanwhile; no answer, or a failing one, is unreachable. */
    @Test fun busyAndUnreachableReadDifferentlyAndBothBlock() = runBlocking {
        val throttled = TestSdk(Kds(Throttled(mapOf("Retry-After" to "2")), Throttled(mapOf("Retry-After" to "60"))), at)
        val busy = throttled.amd.check(evidence, at)
        assertTrue("$busy", busy is SnpAuth.Busy)
        blocks(busy, ModelCandidates.Why.HARDWARE_BUSY, ListedEnclaveReason.AMD_BUSY)
        val asked = throttled.answers.asked.size
        assertTrue("still held", throttled.amd.check(evidence, at) is SnpAuth.Busy)
        assertEquals("nothing is asked while AMD's hold runs", asked, throttled.answers.asked.size)
        for (status in listOf(-1, 500, 503, 404)) {
            val auth = TestSdk(down(status), at).amd.check(evidence, at)
            assertTrue("$status: $auth", auth is SnpAuth.Unreachable)
            blocks(auth, ModelCandidates.Why.HARDWARE_UNREACHABLE, ListedEnclaveReason.AMD_UNREACHABLE)
        }
    }

    /** An answer over the size of any AMD document is AMD's collateral that couldn't be used. */
    @Test fun anAnswerTooLongToUseIsNotTheEnclaveFailing() = runBlocking {
        val auth = TestSdk(KdsFixtures(crl = { ByteArray((1 shl 20) + 1) }), at).amd.check(evidence, at)
        assertTrue("$auth", auth is SnpAuth.CollateralUnusable)
        blocks(auth, ModelCandidates.Why.COLLATERAL_UNUSABLE, ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE)
    }

    /** What verified is kept: after a restart with AMD out of reach the same chip verifies, asking nothing; a chip nothing is kept for blocks. */
    @Test fun whatIsKeptSurvivesARestartAndAnOutageWithNothingKeptBlocks() = runBlocking {
        val store = Store()
        assertTrue(TestSdk(KdsFixtures(), at + 90 * 86_400, shelf = store).amd.check(evidence, at) is SnpAuth.RevocationUnchecked)
        assertEquals("a report that did not verify keeps nothing", 0, store.items.size)
        assertTrue(TestSdk(KdsFixtures(), at, shelf = store).amd.check(evidence, at) is SnpAuth.Verified)
        assertEquals("the list, the chain and the chip's certificate", 3, store.items.size)
        val restarted = TestSdk(down(), at + 600, shelf = store)
        assertTrue(restarted.amd.check(evidence, at) is SnpAuth.Verified)
        assertEquals(emptyList<String>(), restarted.answers.asked)
        assertTrue(restarted.amd.check(otherChip, at) is SnpAuth.Unreachable)
        // and the kept certificates do not outlive their own window: past it nothing passes
        assertTrue(TestSdk(down(), at + 90 * 86_400, shelf = store).amd.check(evidence, at) !is SnpAuth.Verified)
    }

    /**
     * A report whose signature is not AMD's, naming a chip whose certificates are kept, while AMD throttles: evidence,
     * never "busy"; nothing kept is dropped, AMD is asked nothing, and a good report afterwards verifies from what is kept.
     */
    @Test fun aForgedReportNeverEvictsKeptCertificates() = runBlocking {
        val store = Store()
        assertTrue(TestSdk(KdsFixtures(), at, shelf = store).amd.check(evidence, at) is SnpAuth.Verified)
        val kept = store.bytes()
        val report = evidence.reportBytes.copyOf().also { it[0x2a0] = (it[0x2a0].toInt() xor 1).toByte() }
        val forged = SnpEvidence.decode(SnpSynth.encode(SnpEvidence(report, evidence.certChain, evidence.mrConfig, evidence.stackReportData, evidence.vmConfig)))
        val sdk = TestSdk({ throw Throttled() }, at, shelf = store)
        val auth = sdk.amd.check(forged, at)
        assertTrue("a forged report fails: $auth", auth is SnpAuth.Failed)
        blocks(auth, ModelCandidates.Why.QUOTE_INVALID, ReadEnclaveReason.snp(ModelCandidates.Why.QUOTE_INVALID))
        assertEquals(kept, store.bytes())
        assertTrue(sdk.amd.check(evidence, at) is SnpAuth.Verified)
        assertEquals("AMD is asked nothing for either", emptyList<String>(), sdk.answers.asked)
    }

    /** Kept bytes are never trusted for having been kept: spoiled ones cost a download, never a pass and never the enclave. */
    @Test fun aSpoiledKeptCertificateIsFetchedAgainNeverPassed() = runBlocking {
        val store = Store()
        assertTrue(TestSdk(KdsFixtures(), at, shelf = store).amd.check(evidence, at) is SnpAuth.Verified)
        fun spoil() { for ((k, v) in store.items) store.items[k] = KeptDocuments.Kept(v.headers, v.body.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }, v.storedAt) }
        spoil()
        val offline = TestSdk(down(), at, shelf = store).amd.check(evidence, at)
        assertTrue("AMD out of reach: $offline", offline !is SnpAuth.Verified && offline !is SnpAuth.Failed)
        assertTrue(TestSdk(KdsFixtures(), at, shelf = store).amd.check(evidence, at) is SnpAuth.Verified)
    }

    /**
     * protects: verifying a list on AMD hardware costs what its machines cost and no more, through the whole of near.ai's SDK (its decoder,
     * the modules, AMD's real chain): four enclaves on four chips are six requests, the revocation list, the chain and each chip's
     * certificate, each once. An AMD that never answers costs one wait of 15 s, not one per entry, and blocks every entry.
     */
    @Test fun aListAsksAmdForEachThingOnceAndAllAtOnce() = runBlocking {
        suspend fun check(sdk: TestSdk): List<ReportCheck> = NearKit.reports(listNonce = capture.nonce, env = sdk.env).let { reports ->
            val list = reports.list(NearKit.GATEWAY, capture.model, "", SeamTransport { url, _ -> if ("ml-dsa-65" in url) NearKit.NOT_OFFERED.let { Triple(it.first, it.second, NearKit.gateway.peerSPKI) } else Triple(200, capture.body, NearKit.gateway.peerSPKI) }) { NearKit.gateway.peerSPKI.hexToBytes() } as NearReports.Listed.Given
            kotlinx.coroutines.coroutineScope { list.reports.map { async(kotlinx.coroutines.Dispatchers.Default) { reports.check(it, list.binding) } }.awaitAll() }
        }
        val sdk = TestSdk(KdsFixtures(), at)
        val checks = check(sdk)
        assertTrue("$checks", checks.size == capture.list.size && checks.all { it.verified != null && it.snp is SnpAuth.Verified })
        val listed = ModelCandidates.enclaves(capture.list, capture.nonce, capture.key, emptyMap(), checks)!!
        assertEquals(List(checks.size) { ModelCandidates.Result.Clean }, listed.enclaves.map { it.result })
        val chips = capture.list.map { AmdFixtures.evidence(it).report.vcekPath }.toSet()
        assertEquals((chips + NearSdkAmd.CRL_PATH + NearSdkAmd.CHAIN_PATH).sorted(), sdk.answers.paths.sorted())

        val silent = TestSdk({ kotlinx.coroutines.awaitCancellation() }, at)
        val all = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { check(silent) }
        kotlinx.coroutines.withTimeout(20_000) { while (silent.answers.paths.toSet().size < chips.size + 2 || silent.clock.pendingWaits == 0) kotlinx.coroutines.delay(10) }
        kotlinx.coroutines.delay(200)
        silent.clock.advance(16.seconds)
        val out = kotlinx.coroutines.withTimeout(20_000) { all.await() }
        assertTrue("$out", out.all { it.snp is SnpAuth.Unreachable && it.why == ModelCandidates.Why.HARDWARE_UNREACHABLE && it.unanswered })
    }

    /** A report teemoon refuses to read never reaches AMD. */
    @Test fun aMalformedReportAsksNothing() = runBlocking {
        val sdk = TestSdk(KdsFixtures(), at)
        assertTrue(sdk.amd.check(SnpEvidence(evidence.reportBytes.copyOf(100), emptyList(), evidence.mrConfig, evidence.stackReportData, evidence.vmConfig), at) is SnpAuth.Failed)
        assertEquals(emptyList<String>(), sdk.answers.asked)
    }
}
