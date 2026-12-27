// ports: teemoon/Confidential/VerifyOutcome.swift (iOS, not in its public tree; backlog #10 part 2: typed outcomes for the DCAP, NRAS and TLS-probe verifiers)
//
// Typed outcomes for the DCAP, NVIDIA NRAS and model-node TLS-probe verifiers, one case per catalogue row
// (docs/VERIFY_FAILURES.md 31-39, 47-69). Display only: the send gate reads the legacy verdict each one maps to
// (`verification`), never the case, and never one of the recorded values. Match on the case or on `row` (the catalogue
// ID), never on a reason string.
//
// Android: each enum is a sealed class whose `verification` returns the verdict and reason bytes the Android verifier
// returned before it was typed (frozen in VerifyOutcomeTest). Where Android's strings already differed from iOS's they
// stay Android's.
package ai.teemoon.confidential

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Which leg a value or a failure belongs to (catalogue `failedLeg`). */
sealed class VerifyLeg {
    data object Gateway : VerifyLeg()
    data object Model : VerifyLeg()
    data object GpuNode : VerifyLeg()
    /** near.ai's enclave list (iOS `.list`). */
    data object EnclaveList : VerifyLeg()
    data object ComposeManager : VerifyLeg()
    data object Probe : VerifyLeg()
    /** Listed enclave N, 1-based, in near.ai's list order. */
    data class Listed(val n: Int) : VerifyLeg()

    val label: String
        get() = when (this) {
            Gateway -> "gateway"
            Model -> "model"
            GpuNode -> "gpu node"
            EnclaveList -> "enclave list"
            ComposeManager -> "compose manager"
            Probe -> "model node probe"
            is Listed -> "listed $n"
        }
}

/**
 * A non-2xx answer whose status a caller keeps (NRAS, NVIDIA's key set). An [IOException], so every existing catch handles it
 * as before; its message and its toString are the ones the plain IOException printed, so no log line changes.
 */
class HttpStatusException(val status: Int, message: String) : IOException(message) {
    override fun toString(): String = "java.io.IOException: $message"
}

/** An HTTP status, or the transport error's class. Never a body. */
sealed class TransportStatus {
    data class Http(val status: Int) : TransportStatus()
    data class Transport(val name: String) : TransportStatus()

    companion object {
        /**
         * The class of a thrown error. Android has no URLError: the names are java.net's exceptions mapped onto iOS's
         * (timedOut, offline, cannotFindHost, cannotConnect, tlsFailed, tooLarge, cancelled, noResponse, other).
         */
        fun of(error: Throwable): TransportStatus = when (error) {
            is HttpStatusException -> Http(error.status)
            is CollateralHttpException -> if (error.status < 0) Transport("noResponse") else Http(error.status)
            is HttpBodyTooLarge -> Transport("tooLarge")
            // the enclave list's 15 s cap (withTimeoutOrNull) reaches the request as a timeout, not a caller's cancel
            is kotlinx.coroutines.TimeoutCancellationException -> Transport("timedOut")
            is kotlin.coroutines.cancellation.CancellationException -> Transport("cancelled")
            is SocketTimeoutException -> Transport("timedOut")
            // OkHttp's call timeout is an InterruptedIOException("timeout")
            is InterruptedIOException -> if (error.message == "timeout") Transport("timedOut") else Transport("cancelled")
            is UnknownHostException -> Transport("cannotFindHost")
            is NoRouteToHostException -> Transport("offline")
            is ConnectException -> Transport("cannotConnect")
            is SSLException -> Transport("tlsFailed")
            else -> Transport("other")
        }
    }
}

/** Intel PCS's answer as a value (catalogue `pcsStatus`): which endpoint, its status, the quote's FMSPC. */
data class PcsStatus(
    /** `tcb`, `pckcrl`, `qeIdentity`, `rootCrl` (sendgate.json's names), or null when no request named one. */
    val endpoint: String? = null,
    val status: TransportStatus? = null,
    val fmspc: String? = null,
    /** teemoon's own reading when no answer explains it: noPCKChain, quoteFieldsInvalid, missingHeader, malformed (Android adds quoteUnreadable). */
    val problem: String? = null,
) {
    companion object {
        fun of(error: Throwable, fmspc: String?): PcsStatus = when (error) {
            is CollateralHttpException -> PcsStatus(endpoint(error.path), TransportStatus.of(error), fmspc)
            is CollateralException.QuoteMissingPckChain -> PcsStatus(fmspc = fmspc, problem = "noPCKChain")
            is CollateralException.QuoteFieldsInvalid -> PcsStatus(fmspc = fmspc, problem = "quoteFieldsInvalid")
            is CollateralException.MissingHeader -> PcsStatus(fmspc = fmspc, problem = "missingHeader")
            is CollateralException.MalformedResponse -> PcsStatus(fmspc = fmspc, problem = "malformed")
            is CollateralException.QuoteUnreadable -> PcsStatus(fmspc = fmspc, problem = "quoteUnreadable")
            // an IOException carries no URL on Android (iOS reads URLError.failingURL): the endpoint stays unnamed
            else -> PcsStatus(status = TransportStatus.of(error), fmspc = fmspc)
        }

        fun endpoint(path: String): String = when {
            path.endsWith("/tcb") -> "tcb"
            path.endsWith("/pckcrl") -> "pckcrl"
            path.endsWith("/qe/identity") -> "qeIdentity"
            else -> "rootCrl"
        }

        /** The quote's FMSPC, read from its embedded PCK certificate; null when it can't be read. */
        fun fmspcOf(rawQuote: ByteArray): String? =
            runCatching { PckCertInfo.from(QuoteParser.parse(rawQuote))?.fmspc }.getOrNull()
    }
}

// MARK: - DCAP (rows 31-39)

sealed class DcapOutcome {
    /** dcap-qvl verified it. Row 37 when Intel's TCB status is outside the allow-list. */
    data class Verified(override val tcbStatus: DcapTcbStatus, val mrConfigIdHex: String, val reportDataHex: String) : DcapOutcome()
    data object DebugTD : DcapOutcome()                                              // 31
    data object AdvertisedReportData : DcapOutcome()                                 // 32
    data object QuoteHex : DcapOutcome()                                             // 33
    /** 34. [detail] is the collateral error as today's reason prints it. */
    data class CollateralEvidence(val pcs: PcsStatus, val detail: String) : DcapOutcome()
    data class CollateralOutage(val pcs: PcsStatus, val detail: String) : DcapOutcome()   // 35
    /** 35's outage on a report teemoon seals by, the gateway's or a listed enclave's, with nothing kept (Q1, 2026-12-22): couldn't check, and it blocks, with retry. */
    data class CollateralMissing(val pcs: PcsStatus, val detail: String) : DcapOutcome()
    /** The report failed another of near.ai's checks first ([code]), so nothing was decided about its quote: that check's own line says what failed, and it blocks ([AttestationRecord.gatewayReportBroken], [AttestationRecord.candidatesBroken]). */
    data class OtherCheckFailed(val code: String) : DcapOutcome()
    data class VerifyFailed(val dcapError: String) : DcapOutcome()                   // 36
    data object CrossCheck : DcapOutcome()                                           // 38
    data object ListedNoQuote : DcapOutcome()                                        // 39
    /**
     * near.ai's verifier could not run on this phone (#137 round 2; no catalogue row yet, iOS port pending (1.2.2)): not loaded, its pin
     * refused, out of time or memory, trapped. Not evidence about the quote; blocks under [ConfidentialSession.DCAP_LOCAL_FAULT].
     */
    data class LocalFault(val detail: String, val engineUnavailable: Boolean = false) : DcapOutcome()
    // AMD SEV-SNP (1.2.2, android leads: no catalogue row yet; iOS port pending (1.2.2)). The verdict is the fetch's ([SnpAuth]), repeated here
    // so the gates that read a DCAP slot read one for an SNP enclave too. A report at or above the TCB floor reads "up to date": AMD has no
    // status beyond the floor and the chip key's own level.
    data class SnpVerified(val reportDataHex: String) : DcapOutcome() { override val tcbStatus: DcapTcbStatus get() = DcapTcbStatus.UP_TO_DATE }
    data class SnpRefused(val reason: String) : DcapOutcome()
    data class SnpUnreachable(val detail: String) : DcapOutcome()
    /** near.ai's verifier could not run on this phone for an SEV-SNP report (#137 round 2): as [LocalFault], in AMD's slot. */
    data class SnpLocalFault(val detail: String, val engineUnavailable: Boolean = false) : DcapOutcome()
    /** AMD's revocation list outside its window after a fresh fetch (round 4): revocation unchecked. Hard (it blocks), not a verifier fault. */
    data class SnpRevocationUnchecked(val detail: String) : DcapOutcome()
    /**
     * AMD's revocation list, or a VCEK or chain this phone fetched from AMD, could not be used: unreadable, or refused for anything but its
     * window (security review of #137, 2026-12-19). Not evidence about the enclave: couldn't check, and it blocks.
     */
    data class SnpCollateralUnusable(val detail: String) : DcapOutcome()
    /**
     * AMD's key server answered HTTP 429 for the chip's certificate after one quiet retry, or is inside the back-off after it (#155).
     * Reached, not unreachable: couldn't check yet, and it blocks (a hard failure, never the soft ask an outage gets).
     */
    data class SnpBusy(val detail: String) : DcapOutcome()
    /**
     * Intel's revocation list in the collateral this phone fetched was outside its window (dcap-qvl's CrlExpired; security review of
     * #137, 2026-12-19): revocation couldn't be checked, as [SnpRevocationUnchecked] for AMD. Was [VerifyFailed] ("the hardware quote
     * failed intel dcap verification"). It blocks; the collateral is dropped so the next check fetches it again.
     */
    data class RevocationUnchecked(val detail: String) : DcapOutcome()

    /** The catalogue ID; null when it passed. */
    val row: String?
        get() = when (this) {
            is Verified -> if (tcbStatus.isAccepted) null else "dcap.tcbNotAccepted"
            DebugTD -> "dcap.debugTD"
            AdvertisedReportData -> "dcap.advertisedReportData"
            QuoteHex -> "dcap.quoteHex"
            is CollateralEvidence -> "dcap.collateral.evidence"
            is CollateralOutage, is CollateralMissing -> "dcap.collateral.outage"
            is OtherCheckFailed -> "dcap.otherCheckFailed"
            is VerifyFailed -> "dcap.verifyFailed"
            CrossCheck -> "dcap.crossCheck"
            ListedNoQuote -> "dcap.listed.noQuote"
            is LocalFault -> "dcap.localFault"
            is SnpVerified -> null
            is SnpRefused -> "snp.reportRefused"
            is SnpUnreachable -> "snp.collateral.outage"
            is SnpLocalFault -> "snp.localFault"
            is SnpRevocationUnchecked -> "snp.crl.stale"
            is SnpCollateralUnusable -> "snp.collateral.unusable"
            is SnpBusy -> "snp.collateral.busy"
            is RevocationUnchecked -> "dcap.crl.stale"
        }

    /**
     * The verdict the gates read. Its strings are the ones each row printed before it was typed: never edit one here. The rows #137
     * added carry no SDK text: an exception's message is the log's and the request card's ([logDetail]), never a user-visible reason
     * (security review of #137, 2026-12-19).
     */
    val verification: DcapVerification
        get() = when (this) {
            is Verified -> DcapVerification.Verified(tcbStatus, mrConfigIdHex, reportDataHex)
            DebugTD -> DcapVerification.Failed(QuoteChecks.DEBUG_TD)
            AdvertisedReportData -> DcapVerification.Failed(QuoteChecks.REPORT_DATA_DISAGREES)
            QuoteHex -> DcapVerification.Failed("quote hex undecodable")
            is CollateralEvidence -> DcapVerification.Failed("collateral: $detail")
            is CollateralOutage -> DcapVerification.Unchecked("collateral: $detail")
            is CollateralMissing -> DcapVerification.Failed("collateral: $detail", DcapVerification.CouldntCheck.INTEL_UNREACHABLE)
            is OtherCheckFailed -> DcapVerification.Unchecked("not checked: $code")
            is VerifyFailed -> DcapVerification.Failed(dcapError)
            CrossCheck -> DcapVerification.Failed("measurement cross-check mismatch between verifiers")
            ListedNoQuote -> DcapVerification.Failed("listed enclave carries no quote")
            // the engine cannot run on this phone at all (#137 §11): the phone's own kind and line, whichever vendor's quote it was
            is LocalFault -> if (engineUnavailable) DcapVerification.Failed(ENGINE_UNAVAILABLE_REASON, DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE)
                else DcapVerification.Failed(ConfidentialSession.DCAP_LOCAL_FAULT_REASON, DcapVerification.CouldntCheck.INTEL_LOCAL_FAULT)
            is SnpVerified -> DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", reportDataHex)
            is SnpRefused -> DcapVerification.Failed("amd sev-snp: $reason")
            is SnpUnreachable -> DcapVerification.Unchecked("collateral: amd: $detail")
            is SnpLocalFault -> if (engineUnavailable) DcapVerification.Failed(ENGINE_UNAVAILABLE_REASON, DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE)
                else DcapVerification.Failed(SNP_LOCAL_FAULT_REASON, DcapVerification.CouldntCheck.AMD_LOCAL_FAULT)
            is SnpRevocationUnchecked -> DcapVerification.Failed(SNP_CRL_STALE_REASON, DcapVerification.CouldntCheck.AMD_REVOCATION)
            is SnpCollateralUnusable -> DcapVerification.Failed(SNP_COLLATERAL_REASON, DcapVerification.CouldntCheck.AMD_COLLATERAL)
            is SnpBusy -> DcapVerification.Failed(SNP_BUSY_REASON, DcapVerification.CouldntCheck.AMD_BUSY)
            is RevocationUnchecked -> DcapVerification.Failed(INTEL_CRL_STALE_REASON, DcapVerification.CouldntCheck.INTEL_REVOCATION)
        }

    /**
     * What went wrong, for the log and the request card's detail only: the SDK's or the collateral's own words. Never a user-visible
     * reason ([verification] carries none of it for the #137 rows). Null for rows that carry nothing beyond their reason.
     */
    val logDetail: String?
        get() = when (this) {
            is LocalFault -> detail
            is SnpLocalFault -> detail
            is SnpRevocationUnchecked -> detail
            is SnpCollateralUnusable -> detail
            is SnpBusy -> detail
            is RevocationUnchecked -> detail
            is SnpRefused -> reason
            is SnpUnreachable -> detail
            is VerifyFailed -> dcapError
            is CollateralEvidence -> detail
            is CollateralOutage -> detail
            is CollateralMissing -> detail
            is OtherCheckFailed -> code
            else -> null
        }

    val pcsStatus: PcsStatus?
        get() = when (this) {
            is CollateralEvidence -> pcs
            is CollateralOutage -> pcs
            is CollateralMissing -> pcs
            else -> null
        }

    /** Intel's TCB status when dcap-qvl verified the quote; null otherwise. */
    open val tcbStatus: DcapTcbStatus? get() = null

    companion object {
        // DRAFT for the maintainer's sign-off (security review of #137, 2026-12-19; iOS port pending (1.2.2)): the reasons of the
        // couldn't-check rows, as the DCAP row and failureReason print them. Each says what couldn't be checked, "on this phone" for
        // Intel and AMD alike, and none blames the hardware.
        const val SNP_LOCAL_FAULT_REASON = "amd sev-snp: couldn't check this amd hardware report on this phone"
        /** [ListedEnclaveReason.ENGINE_UNAVAILABLE] (DRAFT) as a quote's reason, without its full stop. */
        const val ENGINE_UNAVAILABLE_REASON = "this phone's web engine can't run the check"
        const val SNP_CRL_STALE_REASON = "amd sev-snp: couldn't check amd's revocation list"
        const val SNP_COLLATERAL_REASON = "amd sev-snp: couldn't use amd's revocation list or certificates"
        const val SNP_BUSY_REASON = "amd sev-snp: amd's key server is busy"
        const val INTEL_CRL_STALE_REASON = "couldn't check intel's revocation list"
    }
}

/**
 * The record's DCAP outcomes, slot for slot with [RecordDcapVerification]. Android's record also carries the compose
 * managers' quotes ([manager], [listedManagers]), checked in the same pass; like the verdict's, they are not among [legs].
 */
data class RecordDcapOutcome(
    val gateway: DcapOutcome? = null,
    val model: DcapOutcome? = null,
    val gpu: DcapOutcome? = null,
    val listed: List<DcapOutcome> = emptyList(),
    val manager: DcapOutcome? = null,
    val listedManagers: List<DcapOutcome?> = emptyList(),
) {
    val verification: RecordDcapVerification
        get() = RecordDcapVerification(gateway = gateway?.verification, model = model?.verification, gpu = gpu?.verification,
            manager = manager?.verification, listed = listed.map { it.verification }, listedManagers = listedManagers.map { it?.verification })

    /** In [RecordDcapVerification.failureReason]'s order. */
    val legs: List<Pair<VerifyLeg, DcapOutcome>>
        get() = buildList {
            gateway?.let { add(VerifyLeg.Gateway to it) }
            model?.let { add(VerifyLeg.Model to it) }
            gpu?.let { add(VerifyLeg.GpuNode to it) }
            listed.forEachIndexed { i, o -> add(VerifyLeg.Listed(i + 1) to o) }
        }

    /** The leg `failureReason` names, else the first quote Intel couldn't check. */
    val failedLeg: Pair<VerifyLeg, DcapOutcome>?
        get() = legs.firstOrNull { it.second.verification.isHardFailure } ?: legs.firstOrNull { it.second.verification.isUnchecked }
}

// MARK: - NVIDIA NRAS (rows 47-56)

sealed class NrasOutcome {
    data object Verified : NrasOutcome()
    data object EvidenceAbsent : NrasOutcome()                                       // 47
    data object PayloadUnparseable : NrasOutcome()                                   // 48
    data object NonceNotRecorded : NrasOutcome()                                     // 49
    data object PayloadNonce : NrasOutcome()                                         // 50
    data class Unreachable(val status: TransportStatus) : NrasOutcome()              // 51
    data object Response : NrasOutcome()                                             // 52
    data class Token(val problem: TokenProblem) : NrasOutcome()                      // 53
    data class JwksUnreachable(val status: TransportStatus) : NrasOutcome()          // 54
    data class JwksKeyMissing(val kid: String) : NrasOutcome()                       // 54
    data object Signature : NrasOutcome()                                            // 55
    data object VerdictFail : NrasOutcome()                                          // 56
    /** An answer of near.ai's SDK this build does not know (2026-12-22): nothing was decided, and it blocks. */
    data object NotChecked : NrasOutcome()

    enum class TokenProblem { UNRECOGNIZED, NOT_ES384, NO_KID, ISSUER, NONCE, NO_WINDOW, OUTSIDE_WINDOW }

    val row: String?
        get() = when (this) {
            Verified -> null
            EvidenceAbsent -> "nras.evidenceAbsent"
            PayloadUnparseable -> "nras.payloadUnparseable"
            NonceNotRecorded -> "nras.nonceNotRecorded"
            PayloadNonce -> "nras.payloadNonce"
            is Unreachable -> "nras.unreachable"
            Response -> "nras.response"
            is Token -> "nras.token"
            is JwksUnreachable, is JwksKeyMissing -> "nras.jwks"
            Signature -> "nras.signature"
            VerdictFail -> "nras.verdictFail"
            NotChecked -> "nras.notChecked"
        }

    /** The verdict the gates read, with today's strings. Never edit one here. */
    val verification: NrasVerification
        get() = when (this) {
            Verified -> NrasVerification.Verified
            EvidenceAbsent -> NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT)
            PayloadUnparseable -> NrasVerification.Failed("GPU evidence payload unparseable")
            NonceNotRecorded -> NrasVerification.Inconclusive(NrasVerification.TEEMOON_FAULT)
            PayloadNonce -> NrasVerification.Failed("GPU evidence nonce mismatch (possible replay)")
            is Unreachable -> NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
            Response -> NrasVerification.Failed("unrecognized NRAS response")
            is Token -> when (problem) {
                TokenProblem.UNRECOGNIZED -> NrasVerification.Failed("unrecognized NRAS token")
                TokenProblem.NOT_ES384 -> NrasVerification.Failed("NRAS token is not ES384-signed")
                TokenProblem.NO_KID -> NrasVerification.Failed("NRAS token names no signing key")
                TokenProblem.ISSUER -> NrasVerification.Failed("NRAS token issuer is not NVIDIA")
                TokenProblem.NONCE -> NrasVerification.Failed("NRAS token nonce mismatch (possible replay)")
                TokenProblem.NO_WINDOW -> NrasVerification.Failed("NRAS token has no validity window")
                // this phone's clock against NVIDIA's, two minutes apart allowed: couldn't check, which blocks, and never NVIDIA's "no" (D9, 2026-12-22)
                TokenProblem.OUTSIDE_WINDOW -> NrasVerification.Failed(NrasVerification.CLOCK, couldntCheck = true)
            }
            is JwksUnreachable -> NrasVerification.Inconclusive("NVIDIA signing keys unreachable")
            is JwksKeyMissing -> NrasVerification.Inconclusive("NRAS signing key $kid not in NVIDIA's key set")
            Signature -> NrasVerification.Failed("NRAS token signature invalid")
            VerdictFail -> NrasVerification.Failed("NVIDIA attestation verdict: FAIL")
            NotChecked -> NrasVerification.Failed(KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.UNFINISHED), couldntCheck = true)
        }

    /** Catalogue `nrasStatus`: NRAS's (51) or NVIDIA's key set's (54) answer. */
    val nrasStatus: TransportStatus?
        get() = when (this) {
            is Unreachable -> status
            is JwksUnreachable -> status
            else -> null
        }
}

// MARK: - Model-node TLS probe (rows 57-69)

sealed class TlsProbeOutcome {
    data object Verified : TlsProbeOutcome()
    data object NotPerformed : TlsProbeOutcome()                                     // 57
    data object TeemoonFault : TlsProbeOutcome()                                     // 58
    data object RequestFailed : TlsProbeOutcome()                                    // 59
    data object NoCertCaptured : TlsProbeOutcome()                                   // 60
    data object MissingFields : TlsProbeOutcome()                                    // 61
    data object SpkiUnreadable : TlsProbeOutcome()                                   // 62
    data object LiveCertDiffers : TlsProbeOutcome()                                  // 63
    data object QuoteUnparseable : TlsProbeOutcome()                                 // 64
    data object ReportDataShort : TlsProbeOutcome()                                  // 65
    data object Encoding : TlsProbeOutcome()                                         // 66
    data object NotInReportData : TlsProbeOutcome()                                  // 67
    data object Nonce : TlsProbeOutcome()                                            // 68
    /** 69, soft: Intel couldn't check the probe's quote. [dcapReason] is DCAP's own reason. */
    data class QuoteUnchecked(val dcapReason: String) : TlsProbeOutcome()
    data class QuoteFailed(val dcapReason: String, val couldntCheck: DcapVerification.CouldntCheck? = null) : TlsProbeOutcome()   // 69, hard
    data class QuoteTCB(val tcb: DcapTcbStatus) : TlsProbeOutcome()                 // 69, hard
    // AMD SEV-SNP (1.2.2, android leads: no catalogue row yet; iOS port pending (1.2.2)). Both hard: AMD not answering included, since
    // without it nothing in the report is authenticated (the maintainer's call, 2026-12-17).
    /**
     * The probe's SNP report failed [ModelCandidates.checkSnp] (AMD's verdict, the binding, the nonce or the launch), or, set by the
     * session, its guest names another key service than the record's list ([ModelCandidates.Why.KEY_PROVIDER_DIFFERS], rule A).
     */
    data class Snp(val why: ModelCandidates.Why) : TlsProbeOutcome()
    /** The guest that answered the probe is not a listed, clean entry (the session checks it against the record's list). */
    data object SnpUnlisted : TlsProbeOutcome()

    val row: String?
        get() = when (this) {
            Verified -> null
            NotPerformed -> "tls.notPerformed"
            TeemoonFault -> "tls.teemoonFault"
            RequestFailed -> "tls.requestFailed"
            NoCertCaptured -> "tls.noCertCaptured"
            MissingFields -> "tls.missingFields"
            SpkiUnreadable -> "tls.spkiUnreadable"
            LiveCertDiffers -> "tls.liveCertDiffers"
            QuoteUnparseable -> "tls.quoteUnparseable"
            ReportDataShort -> "tls.reportDataShort"
            Encoding -> "tls.encoding"
            NotInReportData -> "tls.notInReportData"
            Nonce -> "tls.nonce"
            is QuoteUnchecked, is QuoteFailed, is QuoteTCB -> "tls.quoteDcap"
            is Snp -> "tls.snp"
            SnpUnlisted -> "tls.snpUnlisted"
        }

    /** The verdict the gates read, with today's strings (row 62's apostrophe is U+2019). Never edit one here. */
    val verification: TlsAttestation
        get() = when (this) {
            Verified -> TlsAttestation.Verified
            NotPerformed -> TlsAttestation.NotPerformed
            TeemoonFault -> TlsAttestation.Inconclusive(NrasVerification.TEEMOON_FAULT)
            RequestFailed -> TlsAttestation.Inconclusive("TLS attestation request failed")
            NoCertCaptured -> TlsAttestation.Inconclusive("no server certificate captured")
            MissingFields -> TlsAttestation.Failed("attestation response missing TLS fields")
            SpkiUnreadable -> TlsAttestation.Failed("could not read the TLS certificate’s public key")
            LiveCertDiffers -> TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint")
            QuoteUnparseable -> TlsAttestation.Failed("could not parse the attestation quote")
            ReportDataShort -> TlsAttestation.Failed("unexpected report_data length")
            Encoding -> TlsAttestation.Failed("bad signing address or fingerprint encoding")
            NotInReportData -> TlsAttestation.Failed("report_data does not bind the signing key + TLS certificate")
            Nonce -> TlsAttestation.Failed("report_data nonce mismatch (possible replay)")
            is QuoteUnchecked -> TlsAttestation.Inconclusive("TLS attestation quote couldn't be checked ($dcapReason)")
            is QuoteFailed -> TlsAttestation.Failed(if (couldntCheck == null) "TLS attestation quote failed DCAP verification ($dcapReason)" else "TLS attestation quote couldn't be checked ($dcapReason)", couldntCheck)
            is QuoteTCB -> TlsAttestation.Failed("TLS attestation quote TCB status ${tcb.rawValue} is not accepted")
            is Snp -> TlsAttestation.Failed(ReadEnclaveReason.TLS_SNP_FAILED + why.name.lowercase() + ")")
            SnpUnlisted -> TlsAttestation.Failed(ReadEnclaveReason.TLS_SNP_UNLISTED)
        }
}

/**
 * One probe run: its outcome and what it saw (catalogue `probeFingerprint`, `probeLiveSPKI`, `probeStatus`, `server`).
 * iOS names this TLSProbeResult; on Android that name is the probe seam's answer (TlsAttestationVerifier.kt).
 */
data class TlsProbeCheck(
    val outcome: TlsProbeOutcome,
    /** The node's attested `tls_cert_fingerprint`. */
    val fingerprint: String? = null,
    /** SHA-256 of the SPKI the probe connection saw. */
    val liveSPKI: String? = null,
    val status: TransportStatus? = null,
    val host: String? = null,
    /** Not recorded on Android: the probe's own request is left exactly as it was (no listener outside the attestation fetch). */
    val remoteAddress: String? = null,
    /** DCAP on the probe's own quote (row 69's `pcsStatus`). */
    val quoteDCAP: DcapOutcome? = null,
    /** An SEV-SNP guest answered the probe (1.2.2): the guest its verified launch names, which must be a listed, clean entry. */
    val snp: Boolean = false,
    val snpInstanceId: String? = null,
    /** The key service that guest's signed launch names; null when it names none. The session holds it to the list's (rule A). */
    val snpKeyProviderId: String? = null,
) {
    val verification: TlsAttestation get() = outcome.verification
}
