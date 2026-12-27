// ports: teemoonTests/CollateralServiceTests.swift (iOS v1.2.1) — over the kit's collateral class (dcap-qvl's own verdicts on
//        the assembled JSON run on the device: see DcapQvlDeviceTest in :app)
//        teemoonTests/CollateralServiceTests.swift (iOS v1.2.1; : re-verify after a collateral failure, row 36)
//        android leads (docs/SDK_ADOPTION.md step 4, 2026-12-22; iOS port pending (1.2.2)): over near.ai's shared SDK, which fetches now
// protects: the kit's collateral class (byte for byte what Intel signed reaches the verifier), and that an outage at Intel is "couldn't
// check" for a good quote, never for a bad one, and refused documents are not served to the re-verify.
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import ai.teemoon.nearai.IntelPcsClient
import ai.teemoon.nearai.verifier.TeemoonTestEngines
import java.net.URI
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollateralTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val rawQuote = KitFixtures.quoteHex.hexToBytes()

    /** Every document handed to the verifier equals the one iOS handed dcap-qvl — byte-exact, including tcb_info and qe_identity. */
    @Test fun assembledCollateralMatchesTheKitFieldForField() = runTest {
        val handed = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
        val engine = TeemoonTestEngines.seeing { op, request -> if (op == "verify") handed += request }
        val sdk = TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs, engine = { engine })
        assertTrue(DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex).isVerified)
        val fields = Json.parseToJsonElement(String(handed.single())).jsonObject.getValue("collateral").jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(KitFixtures.assembledFields.keys, fields.keys)
        for ((k, v) in KitFixtures.assembledFields) assertEquals(k, v, fields[k])
        val tcb = fields["tcb_info"]!!; assertTrue(tcb.startsWith("{") && tcb.endsWith("}"))
        assertEquals("the root list, at the address Intel's root certificate names", KitFixtures.collateral.s("crlDistributionPointFromQEIssuerRoot"), sdk.answers.asked.last())
        assertEquals("each of Intel's four documents, once", 4, sdk.answers.asked.size)
    }

    /** The kit's extraction vectors through the SDK's own extraction: the exact bytes of the member, since Intel's signature covers them. */
    @Test fun extractionsAreByteExact() {
        fun extracted(key: String, body: ByteArray) = IntelPcsClient.signedDocument(body, key)?.document?.ifEmpty { null }
        for (e in KitFixtures.collateral["extractions"]!!.jsonArray.map { it.jsonObject })
            assertEquals(e.s("key"), e.s("rawObject"), extracted(e.s("key")!!, KitFixtures.StubHttp().responses[e.s("url")!!]!!.first))
        for (v in KitFixtures.collateral["rawJSONObject"]!!.jsonArray.map { it.jsonObject })
            assertEquals(v.s("note"), v.s("rawObject"), extracted(v.s("key")!!, v.s("body")!!.toByteArray()))
    }

    /**
     * Never verified without collateral, and keeps the reason. Since near-send-gate-rule (the maintainer 2026-11-06) an Intel
     * outage is couldn't-check (Unchecked, soft — the send asks), not evidence: it used to be a hard Failed.
     */
    @Test fun unavailableCollateral_failsClosedWithTheReason() = runTest {
        val verifier = DcapVerifier(kitQuotes({ url -> throw CollateralHttpException(503, URI(url).host, URI(url).path) }))
        val r = verifier.verify(KitFixtures.quoteHex) as DcapVerification.Unchecked
        assertTrue(!r.isVerified && !r.isHardFailure)
        assertTrue(r.reason, r.reason.contains("collateral") && r.reason.contains("503"))
        assertTrue(DcapVerifier(kitQuotes()).verify("zz").isHardFailure)
    }

    /** iOS, the rule itself: Intel down is couldn't-check for a good quote, and changes nothing for a bad one. */
    @Test fun anOutageIsUncheckedOnlyForAQuoteThatCouldBeChecked() = runTest {
        for (down in listOf<(String) -> Nothing>({ throw java.net.SocketTimeoutException("timeout") }, { throw java.net.UnknownHostException("no network") },
                { url -> throw CollateralHttpException(503, URI(url).host, URI(url).path) })) {
            val verifier = DcapVerifier(kitQuotes({ down(it) }))
            assertTrue(verifier.verify(KitFixtures.quoteHex).isUnchecked)
            for (bad in listOf("zz", "", "00".repeat(64)))
                assertTrue("quote '${bad.take(8)}…' must stay hard with Intel down", verifier.verify(bad).isHardFailure)
        }
    }

    // MARK: - Re-verify after a collateral failure (VERIFY_FAILURES gap 10, row 36)

    /**
     * Serves the snapshot, counting `/tcb` fetches. [badTcbFetches] of the first TCB answers are bit-flipped: a copy
     * dcap-qvl rejects (stale past `nextUpdate`, or corrupted), which used to sit in the per-FMSPC cache for the app's
     * life, so every re-verify reused it and failed the same way until relaunch.
     */
    private class CountingPcs(private val badTcbFetches: Int) : CollateralHttpClient {
        private val stub = KitFixtures.StubHttp()
        private val tcbUrl = stub.responses.keys.first { it.contains("/tcb?") }
        private val tamperedStub = KitFixtures.StubHttp(tamper = setOf(tcbUrl))
        var tcbFetches = 0; private set

        override suspend fun get(url: String): Pair<ByteArray, Map<String, String>> {
            if (!url.contains("/tcb?")) return stub.get(url)
            tcbFetches += 1
            return (if (tcbFetches <= badTcbFetches) tamperedStub else stub).get(url)
        }
    }

    /** These four run against the real verifier, as iOS runs them against the real dcap-qvl. */
    @Test fun aReverifyAfterARejectedCollateralFetchesItAgain() = runTest {
        val pcs = CountingPcs(badTcbFetches = 1)
        val verifier = DcapVerifier(TestSdk(pcs, KitFixtures.nowSecs).tdx)

        val first = verifier.verify(KitFixtures.quoteHex)
        assertTrue("the bad copy must fail hard: $first", first.isHardFailure && !first.isUnchecked)
        val reverify = verifier.verify(KitFixtures.quoteHex)
        assertEquals("re-verify reused the rejected collateral", 2, pcs.tcbFetches)
        assertTrue("the fresh copy verifies: $reverify", reverify.isVerified)
    }

    @Test fun aPassingVerificationKeepsTheCachedCollateral() = runTest {
        val pcs = CountingPcs(badTcbFetches = 0)
        val verifier = DcapVerifier(TestSdk(pcs, KitFixtures.nowSecs).tdx)
        repeat(3) {
            val result = verifier.verify(KitFixtures.quoteHex)
            assertTrue("$result", result.isVerified)
        }
        assertEquals(1, pcs.tcbFetches)
    }

    @Test fun aFreshCopyThatIsAlsoRejectedStillFailsClosed() = runTest {
        val pcs = CountingPcs(badTcbFetches = Int.MAX_VALUE)
        val verifier = DcapVerifier(TestSdk(pcs, KitFixtures.nowSecs).tdx)
        repeat(2) {
            val result = verifier.verify(KitFixtures.quoteHex)
            assertTrue("$result", result.isHardFailure && !result.isUnchecked)
        }
        assertEquals(2, pcs.tcbFetches)
    }

    /**
     * Expired at the verify time (row 36's other face): the re-verify asks Intel again; the same expired window still
     * fails — refetching never widens what dcap-qvl accepts.
     */
    @Test fun expiredCollateralIsRefetchedAndStillFailsAtTheSameTime() = runTest {
        val pcs = CountingPcs(badTcbFetches = 0)
        val sdk = TestSdk(pcs, KitFixtures.nowSecs + 2L * 365 * 86400)
        val verifier = DcapVerifier(sdk.tdx)
        repeat(2) {
            val result = verifier.verify(KitFixtures.quoteHex)
            assertTrue("$result", result.isHardFailure && !result.isUnchecked)
        }
        assertEquals(2, pcs.tcbFetches)
        sdk.setTime(KitFixtures.nowSecs)
        assertTrue(verifier.verify(KitFixtures.quoteHex).isVerified)
        assertEquals(3, pcs.tcbFetches)
    }
}
