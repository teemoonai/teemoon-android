// ports: teemoonTests/CollateralServiceTests.swift (iOS v1.2.1) — over the kit's collateral class (dcap-qvl's own verdicts on
//        the assembled JSON run on the device: see DcapQvlDeviceTest in :app)
//        teemoonTests/CollateralServiceTests.swift (iOS v1.2.1; backlog #48: re-verify after a collateral failure, row 36)
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CollateralTest {
    private val rawQuote = KitFixtures.quoteHex.hexToBytes()

    /** Every assembled field equals the one iOS handed dcap-qvl — byte-exact, including tcb_info and qe_identity. */
    @Test fun assembledCollateralMatchesTheKitFieldForField() = runTest {
        val fields = IntelPcsCollateralProvider(KitFixtures.StubHttp()).collateralFields(rawQuote)
        assertEquals(KitFixtures.assembledFields.keys, fields.keys)
        for ((k, v) in KitFixtures.assembledFields) assertEquals(k, v, fields[k])
        val tcb = fields["tcb_info"]!!; assertTrue(tcb.startsWith("{") && tcb.endsWith("}"))
    }

    @Test fun extractionsAreByteExact() {
        for (e in KitFixtures.collateral["extractions"]!!.jsonArray.map { it.jsonObject }) {
            val body = KitFixtures.StubHttp().responses[e.s("url")!!]!!.first
            assertEquals(e.s("key"), e.s("rawObject"), IntelPcsCollateralProvider.rawJsonObject(e.s("key")!!, body))
        }
        for (v in KitFixtures.collateral["rawJSONObject"]!!.jsonArray.map { it.jsonObject })
            assertEquals(v.s("note"), v.s("rawObject"), IntelPcsCollateralProvider.rawJsonObject(v.s("key")!!, v.s("body")!!.toByteArray()))
    }

    @Test fun crlDistributionPoint_extractsIntelURL() {
        val qeUrl = KitFixtures.StubHttp().responses.keys.first { it.contains("qe/identity") }
        val pem = URLDecoder.decode(KitFixtures.StubHttp().responses[qeUrl]!!.second["SGX-Enclave-Identity-Issuer-Chain"]!!.replace("+", "%2B"), "UTF-8")
        val root = IntelPcsCollateralProvider.pemCertificatesDer(pem).last()
        assertEquals(KitFixtures.collateral.s("crlDistributionPointFromQEIssuerRoot"), IntelPcsCollateralProvider.crlDistributionPointUri(root))
    }

    /** Same-FMSPC quotes reuse the cached per-FMSPC collateral: no new PCS GETs on the second assembly. */
    @Test fun sameFmspcQuotes_fetchPerFmspcCollateralOnce() = runTest {
        val http = KitFixtures.StubHttp(); val provider = IntelPcsCollateralProvider(http)
        provider.collateralJson(rawQuote); val afterFirst = http.count
        provider.collateralJson(rawQuote)
        assertTrue(afterFirst > 0); assertEquals(afterFirst, http.count)
    }

    /**
     * Never verified without collateral, and keeps the reason. Since near-send-gate-rule (the maintainer 2026-11-06) an Intel
     * outage is couldn't-check (Unchecked, soft — the send asks), not evidence: it used to be a hard Failed.
     */
    @Test fun unavailableCollateral_failsClosedWithTheReason() = runTest {
        val verifier = DcapVerifier(IntelPcsCollateralProvider(http = CollateralHttpClient { url -> throw CollateralHttpException(503, URI(url).host, URI(url).path) }), engine = { _, _, _ -> error("must not verify without collateral") })
        val r = verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs) as DcapVerification.Unchecked
        assertTrue(!r.isVerified && !r.isHardFailure)
        assertTrue(r.reason, r.reason.contains("collateral") && r.reason.contains("503"))
        assertNull((DcapVerifier(IntelPcsCollateralProvider(KitFixtures.StubHttp()), engine = { _, _, _ -> error("x") }).verify("zz", 0) as? DcapVerification.Verified))
    }

    /** iOS, the rule itself: Intel down is couldn't-check for a good quote, and changes nothing for a bad one. */
    @Test fun anOutageIsUncheckedOnlyForAQuoteThatCouldBeChecked() = runTest {
        for (down in listOf<(String) -> Nothing>({ throw java.net.SocketTimeoutException("timeout") }, { throw java.net.UnknownHostException("no network") },
                { url -> throw CollateralHttpException(503, URI(url).host, URI(url).path) })) {
            val verifier = DcapVerifier(IntelPcsCollateralProvider(http = CollateralHttpClient { down(it) }), engine = { _, _, _ -> error("no collateral, no verify") })
            assertTrue(verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs).isUnchecked)
            for (bad in listOf("zz", "", "00".repeat(64)))
                assertTrue("quote '${bad.take(8)}…' must stay hard with Intel down", verifier.verify(bad, KitFixtures.nowSecs).isHardFailure)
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

    /**
     * Android divergence: iOS runs these four against the real dcap-qvl, whose native library exists for Android ABIs
     * only (DcapQvlDeviceTest). On the JVM this stand-in makes dcap-qvl's two rejections these tests lean on: collateral
     * that is not byte-for-byte what Intel signed (the kit's assembled fields — a flipped TCB body fails its
     * signature), and a verify time outside the collateral's issueDate..nextUpdate window. Otherwise it answers what
     * dcap-qvl answered for the kit's quote.
     */
    private val kitDcapQvl = DcapQvlEngine { _, collateralJson, now ->
        val fields = Json.parseToJsonElement(String(collateralJson)).jsonObject.mapValues { it.value.jsonPrimitive.content }
        for ((k, v) in KitFixtures.assembledFields) if (fields[k] != v) throw IllegalStateException("Signature is invalid for $k")
        val window = listOf("tcb_info", "qe_identity").map { k -> Json.parseToJsonElement(fields.getValue(k)).jsonObject }
        val issued = window.maxOf { Instant.parse(it["issueDate"]!!.jsonPrimitive.content).epochSecond }
        val next = window.minOf { Instant.parse(it["nextUpdate"]!!.jsonPrimitive.content).epochSecond }
        if (now < issued || now > next) throw IllegalStateException("TCBInfo expired")
        DcapVerifiedQuote(KitFixtures.realQuote.s("tcbStatus")!!, KitFixtures.realQuote.s("dcapMrConfigIdHex")!!, KitFixtures.realQuote.s("dcapReportDataHex")!!)
    }

    @Test fun aReverifyAfterARejectedCollateralFetchesItAgain() = runTest {
        val pcs = CountingPcs(badTcbFetches = 1)
        val verifier = DcapVerifier(IntelPcsCollateralProvider(http = pcs), kitDcapQvl)

        val first = verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs)
        assertTrue("the bad copy must fail hard: $first", first.isHardFailure && !first.isUnchecked)
        val reverify = verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs)
        assertEquals("re-verify reused the rejected collateral", 2, pcs.tcbFetches)
        assertTrue("the fresh copy verifies: $reverify", reverify.isVerified)
    }

    @Test fun aPassingVerificationKeepsTheCachedCollateral() = runTest {
        val pcs = CountingPcs(badTcbFetches = 0)
        val verifier = DcapVerifier(IntelPcsCollateralProvider(http = pcs), kitDcapQvl)
        repeat(3) {
            val result = verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs)
            assertTrue("$result", result.isVerified)
        }
        assertEquals(1, pcs.tcbFetches)
    }

    @Test fun aFreshCopyThatIsAlsoRejectedStillFailsClosed() = runTest {
        val pcs = CountingPcs(badTcbFetches = Int.MAX_VALUE)
        val verifier = DcapVerifier(IntelPcsCollateralProvider(http = pcs), kitDcapQvl)
        repeat(2) {
            val result = verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs)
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
        val verifier = DcapVerifier(IntelPcsCollateralProvider(http = pcs), kitDcapQvl)
        val late = KitFixtures.nowSecs + 2L * 365 * 86400
        repeat(2) {
            val result = verifier.verify(KitFixtures.quoteHex, late)
            assertTrue("$result", result.isHardFailure && !result.isUnchecked)
        }
        assertEquals(2, pcs.tcbFetches)
        assertTrue(verifier.verify(KitFixtures.quoteHex, KitFixtures.nowSecs).isVerified)
        assertEquals(3, pcs.tcbFetches)
    }
}
