// ports: teemoon/Confidential/DCAPService.swift (iOS v1.3.0; 1.1.1 audit A4 read: dcap-qvl's answer memoised by quote for one record's pass);
//        teemoon/Confidential/DCAPVerifier.swift (iOS v1.3.0; DCAPVerifier; the value types are in DcapVerification.kt)
//        teemoon/Confidential/DCAPVerifier.swift (iOS v1.3.0; backlog #48 only: a refusal forgets the collateral; AskedOnce.forget, NearSdk.kt)
//        teemoon/Confidential/DCAPService.swift (iOS v1.3.0; DCAPService; 1.1.1 audit A1: every listed enclave's quote goes through verifyQuote)
//        teemoon/Confidential/DCAPVerifier.swift, DCAPService.swift (iOS v1.3.0; backlog #10 part 2: check, the typed outcome per row 31-39; verify is check(...).verification)
//        android leads (#137, 2026-12-19; iOS port pending (1.2.2)): the engine is near.ai's dcap.wasm through the vendored SDK
//        (NearSdk.kt), replacing the native dcap-qvl binding; the verified report is bound to teemoon's parse of the same bytes.
//        android leads (docs/SDK_ADOPTION.md step 4, 2026-12-22; iOS port pending (1.2.2)): Intel's collateral is the SDK's too.
//
// Real Intel TDX quote verification via Phala's dcap-qvl (the exact library near.ai's own verifier uses), as near.ai builds and ships
// it: `dcap.wasm`, run by the SDK (NearSdkVerifiers.kt). This performs the full DCAP verification the hand-rolled TdxQuoteVerifier does
// NOT: Quoting-Enclave report binding and TCB-status evaluation. The hand-rolled parser is kept as a display parser and a cross-check
// tripwire, and is what the compose commitment and the RTMR3 replay read: so the verified report must say what it says.
//
// The verifier is a seam ([TdxQuoteCheck]); NearSdkDcapKitTest puts the kit's quotes class through the real one.
package ai.teemoon.confidential

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One verified quote as dcap-qvl reports it. [rtmr3Hex]: null from a test's stand-in that has none; the SDK's always carries it. */
data class DcapVerifiedQuote(val status: String, val mrConfigIdHex: String, val reportDataHex: String, val rtmr3Hex: String? = null)

/** Verifies one quote, collateral included ([NearSdkTdx]). [pck]: the quote's own PCK chain fields, already read and in shape. Main-safe. */
fun interface TdxQuoteCheck {
    suspend fun check(rawQuote: ByteArray, pck: PckCertInfo): TdxAnswer
}

sealed interface TdxAnswer {
    /** Genuine and signed. The TCB status may be one teemoon does not accept: the gate's allow-list fails it, and the row names it. */
    data class Verified(val quote: DcapVerifiedQuote) : TdxAnswer
    data class Refused(val outcome: DcapOutcome) : TdxAnswer
}

class DcapVerifier(private val quotes: TdxQuoteCheck, private val log: (String) -> Unit = {}) {
    /** Verifies a hex-encoded TDX quote, at the phone's clock: Intel's documents and every certificate must be in their windows now. */
    /** Main-safe: the parse runs off the caller's thread, the check where the SDK runs it. */
    suspend fun verify(quoteHex: String): DcapVerification = check(quoteHex).verification

    /** [verify], typed by catalogue row. The gates read only its `verification`. Main-safe, as [verify]. */
    suspend fun check(quoteHex: String): DcapOutcome = withContext(Dispatchers.Default) { checkHere(quoteHex) }

    private suspend fun checkHere(quoteHex: String): DcapOutcome {
        val rawQuote = quoteHex.removePrefix("0x").hexToBytesOrNull() ?: return DcapOutcome.QuoteHex
        val pck = try { pckOf(rawQuote) } catch (e: CollateralException) { log("[dcap] the quote names no collateral: $e"); return collateralOutcome(e, PcsStatus.fmspcOf(rawQuote)) }
        // A cancel stays a cancel: `catch (e: Exception)` turned it into Failed — a hard verdict — and the check ran
        // on (pm sweep 2026-11-06).
        val report = when (val answer = try { quotes.check(rawQuote, pck) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            // nothing the check throws is a verdict, and nothing was verified: a fault here, which blocks
            log("[dcap] the check itself failed: $e"); return DcapOutcome.LocalFault(e.message ?: e.toString())
        }) {
            is TdxAnswer.Refused -> return answer.outcome
            is TdxAnswer.Verified -> answer.quote
        }
        // The hand-off from the verifier to teemoon's own checks (#137). The compose commitment (MRCONFIGID), the key binding
        // (report_data) and the RTMR3 replay read teemoon's parse of the quote, not the verifier's answer, so the two must be the same
        // bytes: a verified report paired with another quote's reading would let those checks pass on what nothing verified.
        if (!boundToQuote(rawQuote, report)) {
            log("[dcap] CROSS-CHECK MISMATCH — the verified report is not teemoon's reading of the quote")
            return DcapOutcome.CrossCheck
        }
        log("[dcap] verified — tcb=${report.status}")
        return DcapOutcome.Verified(DcapTcbStatus.fromRaw(report.status), report.mrConfigIdHex, report.reportDataHex)
    }

    companion object {
        /**
         * The quote's own faults first, before any request leaves: unreadable, no PCK chain of its own, or fields that name no collateral.
         * near.ai quotes embed the PCK chain (cert_type 5); the encrypted-PPID lookup, which the SDK can do, stays unsupported (fail-closed).
         */
        private fun pckOf(rawQuote: ByteArray): PckCertInfo {
            val quote = try { QuoteParser.parse(rawQuote) } catch (e: QuoteParseException) { throw CollateralException.QuoteUnreadable("${e.message}") }
            return (PckCertInfo.from(quote)?.takeIf { quote.signature.embedsItsChain } ?: throw CollateralException.QuoteMissingPckChain).also { PckCertInfo.requireCollateralFields(it.fmspc, it.ca) }
        }

        /** Why [quoteHex] can't be asked about at all ([pckOf]); null when it can. */
        internal fun namesNoCollateral(quoteHex: String): DcapOutcome? {
            val raw = quoteHex.removePrefix("0x").hexToBytesOrNull() ?: return DcapOutcome.QuoteHex
            return try { pckOf(raw); null } catch (e: CollateralException) { collateralOutcome(e, PcsStatus.fmspcOf(raw)) }
        }

        /**
         * The verifier's report_data, MRCONFIGID and RTMR3 (when it gives one) are the ones teemoon's parser reads from [rawQuote].
         * A quote the parser cannot read is never bound: its fields reach no check, so it fails rather than pass unread.
         */
        internal fun boundToQuote(rawQuote: ByteArray, report: DcapVerifiedQuote): Boolean {
            val body = runCatching { QuoteParser.parse(rawQuote) }.getOrNull()?.body ?: return false
            return body.reportData.toHex() == report.reportDataHex.lowercase() && body.mrConfigId.toHex() == report.mrConfigIdHex.lowercase() &&
                (report.rtmr3Hex == null || body.rtmr3.toHex() == report.rtmr3Hex.lowercase())
        }

        /**
         * What a quote's verdict is when its collateral couldn't be had. Only an outage or an unreadable PCS answer is
         * "couldn't check" (soft); a quote that can't be parsed, one missing its PCK chain, and anything unrecognised
         * are evidence and stay hard (near-send-gate-rule, the maintainer 2026-11-06; iOS DCAPVerifier.couldntCheck).
         */
        fun collateralUnavailable(e: Exception): DcapVerification = collateralOutcome(e, null).verification

        /** [collateralUnavailable], typed: row 35 (outage, soft) or row 34 (evidence, hard), with Intel's answer as a value ([PcsStatus]). */
        fun collateralOutcome(e: Exception, fmspc: String?): DcapOutcome {
            val pcs = PcsStatus.of(e, fmspc)
            val detail = "${e.message ?: e}"
            return if (couldntCheck(e)) DcapOutcome.CollateralOutage(pcs, detail) else DcapOutcome.CollateralEvidence(pcs, detail)
        }

        internal fun couldntCheck(e: Exception): Boolean = when (e) {
            is java.io.IOException -> true
            // the maintainer 2026-11-06: a 404/400/422 on a request built from the quote's own fields (the TCB info by FMSPC, the
            // PCK CRL by CA) is evidence against the quote — Intel doesn't know this platform, or the quote named it
            // wrong. Everything else — those statuses on what Intel serves everyone (QE identity, the root CRL), no
            // response, 401/403/408/429, 5xx — is outside our control: an outage, never a block. Aligned with iOS's
            // sendgate.json status list when it lands.
            is CollateralHttpException -> !(e.status in setOf(404, 400, 422) && quoteFieldsRequest(e.path))
            is CollateralException.MissingHeader, is CollateralException.MalformedResponse -> true
            else -> false   // QuoteMissingPckChain, QuoteUnreadable, anything unknown
        }

        /** The collateral requests built from the quote's own fields: the TCB info by FMSPC and the PCK CRL by CA. */
        private fun quoteFieldsRequest(path: String) = path.endsWith("/tcb") || path.endsWith("/pckcrl")
    }
}

/**
 * Runs real DCAP verification over every TDX quote in an attestation record —
 * gateway, model TEE, and direct GPU node. This is the authoritative quote
 * verdict; if the hand-rolled parser's MRCONFIGID/report_data ever disagrees
 * with dcap-qvl's, the quote is treated as failed and the disagreement logged
 * loudly. Out-of-date TCB is flagged, not hard; failed, or any TCB
 * status outside the allow-list (UpToDate, OutOfDate), is hard.
 */
class DcapService(quotes: TdxQuoteCheck, private val log: (String) -> Unit = {}) {
    private val verifier = DcapVerifier(quotes, log)

    /** Main-safe: nothing here runs on the caller's thread. */
    suspend fun verify(record: AttestationRecord): RecordDcapVerification = check(record).verification

    /** [verify], typed by catalogue row. The gates read only its `verification`. Main-safe, as [verify]. */
    suspend fun check(record: AttestationRecord): RecordDcapOutcome = withContext(Dispatchers.Default) { checkHere(record) }

    private suspend fun checkHere(record: AttestationRecord): RecordDcapOutcome {
        // dcap-qvl's answer per quote for this record (iOS DCAPService.forOneRecord, 52743e5f): a quote two legs carry, the read enclave being one of the
        // listed, goes to Intel once. teemoon's own checks, the advertised report_data and the cross-check still run per caller on that answer.
        val answers = HashMap<String, DcapOutcome>()
        val listed = ArrayList<DcapOutcome>()
        for ((i, enclave) in (record.modelCandidates?.enclaves ?: emptyList()).withIndex()) {
            // A listed enclave with no quote is evidence, never skipped (ModelCandidates.check says so too). Each holds the sealed
            // key, so each quote goes through the model leg's own path and the same gates read it (audit 1.1.1 A1).
            val quote = enclave.quoteHex
            // near.ai's SDK judged the whole report at the fetch ([NearReports]): its answer, never a second one
            if (enclave.check != null) { listed.add(checkQuote(answers, quote, "listed ${i + 1}", null, enclave.advertisedReportData, enclave.check.dcap) ?: enclave.check.dcap); continue }
            if (quote.isNullOrEmpty()) {
                // an SEV-SNP entry's verdict was reached at the fetch, under AMD's chain: repeated here, never re-derived (1.2.2)
                listed.add(when (val snp = enclave.snp) {
                    null -> DcapOutcome.ListedNoQuote
                    is SnpAuth.Verified -> enclave.report?.let(ModelCandidates::snpEvidenceHex)?.let { hex -> runCatching { SnpEvidence.decode(hex).report.reportData.toHex() }.getOrNull() }
                        ?.let(DcapOutcome::SnpVerified) ?: DcapOutcome.ListedNoQuote
                    is SnpAuth.Failed -> DcapOutcome.SnpRefused(snp.reason)
                    is SnpAuth.Unreachable -> DcapOutcome.SnpUnreachable(snp.reason)
                    is SnpAuth.Busy -> DcapOutcome.SnpBusy(snp.reason)
                    is SnpAuth.Fault -> DcapOutcome.SnpLocalFault(snp.reason, snp.engineUnavailable)
                    is SnpAuth.RevocationUnchecked -> DcapOutcome.SnpRevocationUnchecked(snp.reason)
                    is SnpAuth.CollateralUnusable -> DcapOutcome.SnpCollateralUnusable(snp.reason)
                })
                continue
            }
            listed.add(checkQuote(answers, quote, "listed ${i + 1}", runCatching { TdxQuoteVerifier.verify(quote) }.getOrNull(), enclave.advertisedReportData)
                ?: DcapOutcome.ListedNoQuote)
        }
        // Each listed enclave's compose-manager quote, in the same pass (1.1.1 audit A4; iOS: each quote of a record goes to Intel once)
        val listedManagers = (record.modelCandidates?.enclaves ?: emptyList()).mapIndexed { i, enclave ->
            val cm = enclave.report?.get("compose_manager_attestation") as? kotlinx.serialization.json.JsonObject
            val quote = (cm?.get("quote") as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            if (enclave.check != null) enclave.check.manager ?: DcapOutcome.OtherCheckFailed("compose manager").takeIf { !quote.isNullOrEmpty() }
            else checkQuote(answers, quote, "listed ${i + 1} compose-manager", null)
        }
        return RecordDcapOutcome(
            listed = listed, listedManagers = listedManagers,
            gateway = checkQuote(answers, record.intelQuote, "gateway", record.quoteVerification, record.gatewayAdvertisedReportData, record.gatewayCheck?.dcap) ?: record.gatewayCheck?.dcap,
            // an SEV-SNP leg's verdict was reached at the fetch, under AMD's chain: repeated here, never re-derived (1.2.2). A leg with a TDX quote is TDX.
            model = checkQuote(answers, record.modelIntelQuote, "model", record.modelQuoteVerification, record.modelAdvertisedReportData, record.modelCheck?.dcap) ?: record.modelSnp?.dcap,
            gpu = checkQuote(answers, record.gpuIntelQuote, "gpu", record.gpuQuoteVerification, record.gpuAdvertisedReportData) ?: record.gpuSnp?.dcap,
            manager = checkQuote(answers, record.managerQuote, "compose-manager", null))
    }

    private suspend fun checkQuote(answers: MutableMap<String, DcapOutcome>, quoteHex: String?, label: String, crossCheck: TdxVerificationResult?, advertised: String? = null,
                                   /** What near.ai's SDK said of the report that carries it, when it was asked ([ReportCheck.dcap]): Intel is not asked again. */
                                   known: DcapOutcome? = null): DcapOutcome? {
        if (quoteHex.isNullOrEmpty()) return null
        // teemoon's own evidence first (S37 B1/B2): it must not wait on Intel answering, nor lean on dcap-qvl's policy
        QuoteChecks.finding(quoteHex, advertised)?.let { finding ->
            log("[dcap] $label quote failed teemoon's own check: ${(finding.verification as DcapVerification.Failed).reason}"); return finding
        }
        val outcome = known ?: answers.getOrPut(quoteHex) { verifier.check(quoteHex) }
        val verified = outcome as? DcapOutcome.Verified ?: run { log("[dcap] $label quote failed: ${outcome.verification}"); return outcome }
        if (!QuoteChecks.advertisedMatches(advertised, verified.reportDataHex)) {
            log("[dcap] $label advertised report_data is not the verified quote's")
            return DcapOutcome.AdvertisedReportData
        }
        // Cross-check tripwire: the Kotlin parser and dcap-qvl must agree on the measurements. A disagreement means one of them
        // is wrong about security-critical bytes — fail the quote and say so.
        crossCheck?.measurements?.let { m ->
            if (m.mrConfigId.toHex() != verified.mrConfigIdHex.lowercase() || m.reportData.toHex() != verified.reportDataHex.lowercase()) {
                log("[dcap] $label CROSS-CHECK MISMATCH — parser and dcap-qvl disagree on measurements")
                return DcapOutcome.CrossCheck
            }
        }
        log("[dcap] $label quote verified — tcb=${verified.tcbStatus.rawValue}")
        return outcome
    }
}
