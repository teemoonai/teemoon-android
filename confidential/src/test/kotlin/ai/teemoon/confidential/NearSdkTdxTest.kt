// protects (docs/SDK_ADOPTION.md step 4; near-send-gate-rule, the maintainer 2026-11-06): what near.ai's shared SDK says about an Intel quote
// keeps teemoon's meaning. Only an outage at Intel asks; Intel not knowing the quote's platform, or a quote that names none, is evidence and
// blocks whatever else is down; and a quote the SDK would look up by an encrypted id is refused before any request, as it always was.
// iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.nearai.CollateralUnavailableReason
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.VerifierFailure
import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.TcbStatus
import ai.teemoon.nearai.verifier.TeemoonTestEngines
import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearSdkTdxTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val raw = KitFixtures.quoteHex.hexToBytes()
    private val pck = PckCertInfo.from(QuoteParser.parse(raw))!!

    /** Every error the SDK can give for a quote: its catalogue row and [NearSdk.outcome] agree on the one thing the gate reads, asks or blocks. */
    @Test fun aRowIsSoftExactlyWhenTheOutcomeIs() {
        val collateral = buildList {
            for (reason in CollateralUnavailableReason.entries) for (piece in listOf("tcb_info", "pck_crl", "qe_identity", "root_ca_crl", "pck_certificate", null)) for (status in listOf(null, 400, 403, 404, 422, 429, 500))
                add(NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "intel_pcs", "reason" to reason.code, "collateral" to piece, "status" to status), isRetryable = true))
        }
        val failures = VerifierFailure.entries.map { NearAIException.verifierFailure(it) } + EngineUnavailableReason.entries.map { NearAIException.engineUnavailable(it) } +
            listOf("Signature is invalid", "TCBInfo expired", "CrlExpired { time: 1 }").map { NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.Rejected(it)) }
        val codes = ErrorCode.ALL.map { NearAIException(it) }
        var soft = 0
        for (e in collateral + failures + codes) {
            val row = NearSdkTdx.refused(e, raw, pck.fmspc).verification
            val asks = NearSdk.outcome(e, NearSdk.Leg.HARDWARE) == NearSdk.Outcome.SOFT
            assertEquals("${e.code} ${e.details}: $row", asks, row.isUnchecked)
            assertEquals("${e.code} ${e.details}: blocks unless it asks", !asks, row.isHardFailure)
            if (asks) soft++
        }
        assertTrue("$soft of them ask", soft in 1 until collateral.size)
    }

    /**
     * Intel is asked for all of a quote's documents at once, and the SDK names the first that failed: the revocation list, before the TCB info
     * teemoon read first. A platform Intel does not know stays evidence with the list's server down: it must not become "send anyway".
     */
    @Test fun aPlatformIntelDoesNotKnowBlocksWhateverElseIsDown() = runBlocking {
        for (status in listOf(404, 400, 422)) {
            val verdict = DcapVerifier(kitQuotes({ url ->
                when { "/pckcrl" in url -> throw CollateralHttpException(-1, "", url); "/tcb?" in url -> throw CollateralHttpException(status, "", url); else -> KitFixtures.StubHttp().get(url) }
            })).verify(KitFixtures.quoteHex)
            assertTrue("$status: $verdict", verdict.isHardFailure && !verdict.isUnchecked)
        }
        // and with the TCB info in, or down too, the list's outage is an outage
        for (tcbDown in listOf(false, true)) {
            val verdict = DcapVerifier(kitQuotes({ url -> if ("/pckcrl" in url || (tcbDown && "/tcb?" in url)) throw CollateralHttpException(-1, "", url) else KitFixtures.StubHttp().get(url) })).verify(KitFixtures.quoteHex)
            assertTrue("$verdict", verdict.isUnchecked)
        }
    }

    /** A quote with no certificate chain of its own (certification type 3, an encrypted id), one that does not parse, and no hex: evidence, and Intel is asked nothing. */
    @Test fun aQuoteThatNamesNoCollateralNeverReachesIntel() = runBlocking {
        val sdk = TestSdk({ url -> throw AssertionError("asked for $url") }, KitFixtures.nowSecs)
        val chainAt = indexOf(raw, "-----BEGIN CERTIFICATE-----".toByteArray())
        val typeAt = chainAt - 6   // the certification data: a type in two bytes, a length in four, the chain
        assertEquals("precondition: type 5, the quote's own chain", 5, raw[typeAt].toInt())
        val encrypted = raw.copyOf().also { it[typeAt] = 3 }.toHex()
        for (quote in listOf(encrypted, "00".repeat(64), "zz", "")) {
            val verdict = DcapVerifier(sdk.tdx).verify(quote)
            assertTrue("${quote.take(8)}…: $verdict", verdict.isHardFailure && !verdict.isUnchecked)
        }
        assertEquals(emptyList<String>(), sdk.answers.asked)
    }

    /** near.ai's SDK vouches for a quote before any policy since 2026-12-24; what a genuine one must still be is teemoon's: each thing broken alone is refused, in the SDK's order, with its code. */
    @Test fun whatIntelVouchesForIsHeldToTeemoonsPolicy() {
        val up = TcbStatus.UP_TO_DATE; val data = ByteArray(64); val m = ByteArray(48)
        fun code(reportData: ByteArray = data, mrConfigId: ByteArray = m, rtmr3: ByteArray = m, debug: Boolean = false, status: TcbStatus = up) =
            (runCatching { NearSdkTdx.requireAccepted(reportData, mrConfigId, rtmr3, debug, status) }.exceptionOrNull() as NearAIException?)?.also { assertEquals("$it", NearSdk.Outcome.HARD, NearSdk.outcome(it, NearSdk.Leg.HARDWARE)) }?.code
        for (status in listOf(up, TcbStatus.OUT_OF_DATE)) assertEquals(null, code(status = status))
        for (size in listOf(0, 63, 65)) assertEquals(ErrorCode.QUOTE_INVALID_RESULT, code(reportData = ByteArray(size)))
        for (size in listOf(0, 47, 49)) { assertEquals(ErrorCode.QUOTE_INVALID_RESULT, code(mrConfigId = ByteArray(size))); assertEquals(ErrorCode.QUOTE_INVALID_RESULT, code(rtmr3 = ByteArray(size))) }
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED, code(debug = true))
        for (status in listOf("TDRelaunchAdvised", "Revoked", "ConfigurationNeeded", "SWHardeningNeeded", "Unknown", "", "uptodate")) assertEquals(status, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, code(status = TcbStatus(status)))
        assertEquals("a length first, then the debug bit, then the status", listOf(ErrorCode.QUOTE_INVALID_RESULT, ErrorCode.POLICY_DEBUG_ENABLED),
            listOf(code(rtmr3 = data, debug = true, status = TcbStatus.REVOKED), code(debug = true, status = TcbStatus.REVOKED)))
    }

    /** And [NearSdkTdx.check] asks for it: the module's own yes to the kit's quote, with one field of its answer changed, is no pass. */
    @Test fun aDebugQuoteOrAStatusTeemoonDoesNotAcceptNeverPasses() = runBlocking {
        suspend fun check(edit: (String) -> String): DcapOutcome {
            val engine = TeemoonTestEngines.around { op, call -> if (op == "verify") String(call()).let { reply -> edit(reply).also { if (it == reply && edit("probe") != "probe") error("nothing changed in: ${reply.take(400)}") } }.toByteArray() else call() }
            return DcapVerifier(TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs, engine = { engine }).tdx).check(KitFixtures.quoteHex)
        }
        assertTrue(check { it } is DcapOutcome.Verified && check { it }.verification.isVerified)
        fun changing(from: Regex, to: String): (String) -> String = { if (it == "probe") "changes" else from.replace(it, to) }
        val debug = check(changing(Regex(""""td_attributes":"00"""), """"td_attributes":"01"""))
        assertEquals(DcapOutcome.DebugTD, debug); assertTrue(debug.verification.isHardFailure)
        for (status in listOf("TDRelaunchAdvised", "Revoked", "SomethingNew")) {
            val outcome = check(changing(Regex(""""status":"(UpToDate|OutOfDate)""""), """"status":"$status""""))
            // said as that status, which the gate fails on every leg (DcapTcbStatus.isAccepted): the row names it
            assertEquals("$status: $outcome", false, (outcome as DcapOutcome.Verified).tcbStatus.isAccepted)
            assertTrue("$status: $outcome", RecordDcapVerification(gpu = outcome.verification).hasHardFailure && RecordDcapVerification(gateway = outcome.verification).hasHardFailure)
        }
    }

    /** What the SDK does not decide is a fault that blocks: a check that throws anything of its own is never a pass and never an ask. */
    @Test fun aCheckThatThrowsBlocks() = runBlocking {
        val verdict = DcapVerifier(TdxQuoteCheck { _, _ -> throw IllegalStateException("glue") }).check(KitFixtures.quoteHex)
        assertTrue("$verdict", verdict is DcapOutcome.LocalFault)
        assertTrue(verdict.verification.isHardFailure)
        assertFalse(verdict.verification.isUnchecked)
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int = (0..hay.size - needle.size).first { i -> needle.indices.all { hay[i + it] == needle[it] } }
}
