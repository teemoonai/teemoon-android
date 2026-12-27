// ports: teemoonTests/DCAPServiceTests.swift (iOS v1.3.0) — the engine is near.ai's dcap.wasm through the SDK, on the kit's quote and captured PCS answers
//        (the real engine also runs on the device: DcapQvlDeviceTest)
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DcapServiceTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    /** near.ai's dcap.wasm through the SDK: the real engine, on the kit's quote and captured PCS answers (until, the kit's recorded answer stood in). */
    private fun record(quoteHex: String = KitFixtures.quoteHex, parse: TdxVerificationResult? = null) = AttestationRecord(
        composeHash = "", mrtd = "", osImageHash = "", intelQuote = quoteHex, composeManifest = null, gpuArch = null, gpuNodeComposeHash = null,
        modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = null,
        quoteVerification = parse, gpuQuoteVerification = null, modelQuoteVerification = null,
        fetchedAt = Instant.ofEpochSecond(KitFixtures.nowSecs), providerID = "p")
    private fun service(at: Long = KitFixtures.nowSecs) = DcapService(kitQuotes(at = at))

    @Test fun realQuote_verifiesThroughService_withCrossCheck() = runTest {
        val result = service().verify(record(parse = TdxQuoteVerifier.verify(KitFixtures.quoteHex)))
        val gw = result.gateway as DcapVerification.Verified
        assertTrue(gw.tcbStatus == DcapTcbStatus.OUT_OF_DATE || gw.tcbStatus == DcapTcbStatus.UP_TO_DATE)
        assertTrue(gw.mrConfigIdHex.startsWith("01"))   // MRCONFIGID carries "01" + compose_hash
        assertEquals(128, gw.reportDataHex.length)
        assertNull(result.model); assertNull(result.gpu); assertFalse(result.hasHardFailure); assertTrue(result.allPresentVerified)
    }

    @Test fun crossCheckMismatch_failsTheQuote() = runTest {
        val real = TdxQuoteVerifier.verify(KitFixtures.quoteHex); val m = real.measurements
        val mismatch = TdxVerificationResult(TdxMeasurements(m.mrtd, m.mrSeam, ByteArray(48), m.mrOwner, m.rtmr0, m.rtmr1, m.rtmr2, m.rtmr3, m.reportData), true, true, null)
        val result = service().verify(record(parse = mismatch))
        val gw = result.gateway as DcapVerification.Failed
        assertTrue(gw.reason.contains("cross-check")); assertTrue(result.hasHardFailure)
    }

    @Test fun hardFailurePolicy_matchesPlan() {
        val outOfDate = DcapVerification.Verified(DcapTcbStatus.OUT_OF_DATE, "01", ""); assertFalse(outOfDate.isHardFailure)
        val revoked = DcapVerification.Verified(DcapTcbStatus.REVOKED, "01", ""); assertTrue(revoked.isHardFailure)
        assertTrue(DcapVerification.Failed("no collateral").isHardFailure)
        var r = RecordDcapVerification(gateway = outOfDate); assertFalse(r.hasHardFailure); assertEquals(DcapTcbStatus.OUT_OF_DATE, r.worstTcbStatus)
        r = r.copy(model = revoked); assertTrue(r.hasHardFailure); assertEquals(DcapTcbStatus.REVOKED, r.worstTcbStatus)
    }

    @Test fun emptyQuotes_produceNoOutcomes() = runTest {
        val result = service().verify(record(quoteHex = ""))
        assertNull(result.gateway); assertNull(result.model); assertNull(result.gpu); assertFalse(result.hasHardFailure); assertFalse(result.allPresentVerified)
    }

    /** The quote is judged at the phone's clock now, not at the record's fetch time: collateral past its window fails, whatever the record says. */
    @Test fun theQuoteIsJudgedAtThePhonesClock() = runTest {
        assertTrue(service(at = KitFixtures.nowSecs + 2L * 365 * 86400).verify(record()).gateway is DcapVerification.Failed)
        assertTrue(service().verify(record()).gateway is DcapVerification.Verified)
    }

    /**
     * review sweep 2026-11-06 (Android-only): `catch (e: Exception)` caught CancellationException too, so a cancelled check
     * became Failed — a hard verdict — and kept running. A cancel must stay a cancel.
     */
    @Test fun aCancelledCheckIsACancelNotAFailedQuote() = runTest {
        val cancelled = kotlinx.coroutines.CancellationException("switched away")
        val verifier = DcapVerifier(TdxQuoteCheck { _, _ -> throw cancelled })
        assertThrowsCancellation { verifier.verify(KitFixtures.quoteHex) }
        // and through the SDK: the coroutine cancelled while Intel is being asked
        val asking = kotlinx.coroutines.CompletableDeferred<Unit>()
        val check = DcapVerifier(kitQuotes({ asking.complete(Unit); kotlinx.coroutines.awaitCancellation() }))
        val running = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { check.verify(KitFixtures.quoteHex) }
        asking.await(); running.cancel()
        assertThrowsCancellation { running.await() }
    }

    private suspend fun assertThrowsCancellation(block: suspend () -> Any?) {
        val outcome = runCatching { block() }
        org.junit.Assert.assertTrue("expected a cancel, got $outcome", outcome.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }
}
