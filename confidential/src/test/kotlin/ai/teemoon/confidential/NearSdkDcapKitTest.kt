// protects: Intel TDX quotes are checked by near.ai's own dcap.wasm (the SDK), with every check the native dcap-qvl binding
// made and teemoon's TCB allow-list after it; and the verified report is the one teemoon's own checks read.
//
// The conformance kit (conformance/vendor quotes.json, collateral.json; iOS's cut) through the REAL engine on the JVM: before the SDK adoption the
// engine was a native library for Android ABIs only, so these vectors ran here against a stand-in (the kit's recorded answer) and
// on the device. Now the stand-in is gone from these paths: the kit's quote, its captured PCS answers and its negatives go through
// near.ai's module as the app runs it.
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import ai.near.inference.verifier.TcbPolicy
import ai.near.inference.verifier.TcbStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import ai.near.inference.verifier.TeemoonTestEngines
import org.junit.Test

class NearSdkDcapKitTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private fun verifier(at: Long = KitFixtures.nowSecs) = DcapVerifier(kitQuotes(at = at))

    /** Both of near.ai's modules are on the app's classpath as pinned, and load (the SDK hashes each at load and refuses another). */
    @Test fun bothModulesShipPinnedAndLoad() {
        for (m in ai.near.inference.verifier.VerifierModule.entries) {
            val shipped = NearSdkVerifiers::class.java.getResourceAsStream("/ai/near/inference/verifier/${m.fileName}")!!.readBytes()
            assertEquals(m.fileName, m.pinnedSha256, java.security.MessageDigest.getInstance("SHA-256").digest(shipped).toHex())
        }
        assertEquals("754c950896785f37bc64a50f84da5f3dbccd1675cea3f1d9386c1036f8e1b65e", ai.near.inference.verifier.VerifierModule.DCAP.pinnedSha256)
        NearSdkVerifiers.dcap(); NearSdkVerifiers.snpTdx()
    }

    /** quotes.json `quotes`: verified at now_secs with the recorded TCB status, MRCONFIGID and report_data. */
    @Test fun theKitsQuoteVerifiesWithTheRecordedAnswer() = runTest {
        val q = KitFixtures.realQuote
        val v = verifier(q["nowSecs"]!!.jsonPrimitive.long).verify(q.s("quoteHex")!!) as DcapVerification.Verified
        assertEquals(q.s("tcbStatus"), v.tcbStatus.rawValue)
        assertEquals(q.s("dcapMrConfigIdHex"), v.mrConfigIdHex.lowercase())
        assertEquals(q.s("dcapReportDataHex"), v.reportDataHex.lowercase())
        assertFalse(v.isHardFailure)
    }

    /** quotes.json `negatives`: two years past the collateral's window, and one MRTD byte flipped inside the signed report. */
    @Test fun everyKitNegativeFailsHard() = runTest {
        assertEquals(2, KitFixtures.quoteNegatives.size)
        for (n in KitFixtures.quoteNegatives) {
            val v = verifier(n["nowSecs"]!!.jsonPrimitive.long).verify(n.s("quoteHex")!!)
            assertEquals(n.s("note"), n.s("dcapOutcome"), if (v is DcapVerification.Verified) "verified" else "failed")
            assertTrue(n.s("note"), v.isHardFailure && !v.isUnchecked)
        }
    }

    /** collateral.json: collateral that is not byte for byte what Intel signed fails the quote (the module checks Intel's signatures). */
    @Test fun tamperedCollateralFailsInTheModule() = runTest {
        val tcb = KitFixtures.StubHttp().responses.keys.first { "/tcb?" in it }
        val v = DcapVerifier(kitQuotes(KitFixtures.StubHttp(tamper = setOf(tcb)))).verify(KitFixtures.quoteHex)
        assertTrue("$v", v.isHardFailure && !v.isUnchecked)
    }

    /**
     * teemoon's allow-list is UpToDate and OutOfDate: narrower than the SDK's default, which adds TDRelaunchAdvised. A status the policy
     * refuses comes back as that status (not as a pass, not as a parse failure), and the gate fails it.
     */
    @Test fun theTcbPolicyIsTeemoonsAndARefusedStatusFailsTheGate() = runTest {
        assertEquals(listOf("UpToDate", "OutOfDate"), NearSdk.APP_TCB.acceptedStatuses.map { it.value })
        assertTrue("the SDK's default would accept it", TcbStatus.TD_RELAUNCH_ADVISED in TcbPolicy.DEFAULT_ACCEPTED_STATUSES)
        for (status in TcbPolicy.KNOWN_STATUSES) assertEquals(status.value, status in NearSdk.APP_TCB.acceptedStatuses, DcapTcbStatus.fromRaw(status.value).isAccepted)
        // the kit's quote with the module answering another status: the SDK refuses it under teemoon's list, and the refusal still names the status
        for (status in listOf("TDRelaunchAdvised", "Revoked", "SWHardeningNeeded")) {
            val engine = TeemoonTestEngines.around { op, call -> call().let { r -> if (op == "verify") String(r).replace("\"OutOfDate\"", "\"$status\"").toByteArray() else r } }
            val refused = DcapVerifier(TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs, engine = { engine }).tdx).check(KitFixtures.quoteHex)
            assertEquals(DcapTcbStatus.fromRaw(status), (refused as DcapOutcome.Verified).tcbStatus)
            assertEquals("dcap.tcbNotAccepted", refused.row)
            assertTrue("$status blocks", refused.verification.isHardFailure)
            assertEquals(KitFixtures.realQuote.s("dcapReportDataHex"), refused.reportDataHex.lowercase())
        }
    }

    /** The service, end to end, on the real engine: the parser's cross-check agrees with near.ai's module on the kit's quote. */
    @Test fun theServiceVerifiesTheKitsQuoteWithTheCrossCheck() = runTest {
        val record = AttestationRecord(composeHash = "", mrtd = "", osImageHash = "", intelQuote = KitFixtures.quoteHex, composeManifest = null, gpuArch = null,
            gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, sealedKey = null,
            quoteVerification = TdxQuoteVerifier.verify(KitFixtures.quoteHex), gpuQuoteVerification = null, modelQuoteVerification = null,
            fetchedAt = java.time.Instant.ofEpochSecond(KitFixtures.nowSecs), providerID = "p")
        val result = DcapService(kitQuotes()).verify(record)
        assertTrue("${result.gateway}", result.gateway is DcapVerification.Verified)
        assertTrue(result.allPresentVerified); assertFalse(result.hasHardFailure)
    }
}

/**
 * The hand-off from the verifier to teemoon's checks: the compose commitment, the key binding and the RTMR3 replay read teemoon's
 * parse of the quote, so the verified report must be that parse. An engine answering for another quote stands for a glue bug: it fails.
 */
class DcapHandOffBindingTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val parse = QuoteParser.parseHex(KitFixtures.quoteHex).body
    private fun answering(reportData: String = parse.reportData.toHex(), mrConfig: String = parse.mrConfigId.toHex(), rtmr3: String? = parse.rtmr3.toHex()) =
        ai.teemoon.confidential.answering { DcapVerifiedQuote("UpToDate", mrConfig, reportData, rtmr3) }
    private fun check(quotes: TdxQuoteCheck) = kotlinx.coroutines.runBlocking { DcapVerifier(quotes).check(KitFixtures.quoteHex) }
    private fun String.flipped() = LiveGlm53Reports.flipped(this)

    @Test fun theVerifiedReportOfThisQuoteIsAccepted() {
        assertTrue(check(answering()) is DcapOutcome.Verified)
        assertTrue("upper-case hex is the same bytes", check(answering(reportData = parse.reportData.toHex().uppercase())) is DcapOutcome.Verified)
    }

    @Test fun aVerifiedReportOfAnotherQuoteFails() {
        assertEquals(DcapOutcome.CrossCheck, check(answering(reportData = parse.reportData.toHex().flipped())))
        assertEquals(DcapOutcome.CrossCheck, check(answering(mrConfig = parse.mrConfigId.toHex().flipped())))
        assertEquals(DcapOutcome.CrossCheck, check(answering(rtmr3 = parse.rtmr3.toHex().flipped())))
    }

    @Test fun theRealEnginesReportCarriesRtmr3AndIsBound() {
        val raw = KitFixtures.quoteHex.hexToBytes()
        val report = (kotlinx.coroutines.runBlocking { kitQuotes().check(raw, PckCertInfo.from(QuoteParser.parse(raw))!!) } as TdxAnswer.Verified).quote
        assertEquals(parse.rtmr3.toHex(), report.rtmr3Hex?.lowercase())
        assertTrue(DcapVerifier.boundToQuote(raw, report))
        assertFalse("not bound to a quote the parser cannot read", DcapVerifier.boundToQuote(ByteArray(10), report))
    }
}
