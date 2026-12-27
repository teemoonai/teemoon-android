// Ported from nearai/inference-sdk go/types.go (the CPU and GPU verifier callbacks and what the CPU
// ones return), go/quote.go quoteResult, go/snp.go snpResult and go/verification.go verifyQuote and
// cpuVerificationError (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.verifier.HardwareClaims
import ai.teemoon.nearai.verifier.SnpReport
import ai.teemoon.nearai.verifier.TcbPolicy
import ai.teemoon.nearai.verifier.TcbStatus
import ai.teemoon.nearai.verifier.TdxBootMeasurements
import ai.teemoon.nearai.verifier.VerifiedReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Collections

/** An authenticated TDX quote. The TCB policy and the debug bit are still to be checked. */
public class QuoteVerificationResult private constructor(
    private val verified: VerifiedReport,
    reportData: ByteArray,
    mrConfigId: ByteArray,
    rtmr3: ByteArray,
) {
    private val reportDataBytes = reportData
    private val mrConfigIdBytes = mrConfigId
    private val rtmr3Bytes = rtmr3

    public val bootMeasurements: TdxBootMeasurements = verified.bootMeasurements

    @get:JvmName("getTcbStatus")
    public val tcbStatus: TcbStatus get() = verified.status

    public val advisoryIds: List<String> = Collections.unmodifiableList(ArrayList(verified.advisoryIds))

    /** A debug TD's memory can be read from outside. */
    public val debugEnabled: Boolean = Hex.decode(verified.report.tdAttributes.orEmpty())?.firstOrNull()?.let { it.toInt() and 1 != 0 } ?: true

    public val reportData: ByteArray get() = reportDataBytes.copyOf()

    public val mrConfigId: ByteArray get() = mrConfigIdBytes.copyOf()

    public val rtmr3: ByteArray get() = rtmr3Bytes.copyOf()

    override fun toString(): String = "QuoteVerificationResult(tcbStatus=$tcbStatus, debugEnabled=$debugEnabled)"

    @JvmSynthetic
    internal fun accepted(policy: TcbPolicy): HardwareClaims = try {
        HardwareClaims.fromVerifiedTdx(verified, policy)
    } catch (e: Exception) {
        throw NearAIException.fromVerifierCall(e)
    }

    internal companion object {
        @JvmSynthetic
        // Hidden from Java too: only the verifier may make one.
        internal fun of(verified: VerifiedReport): QuoteVerificationResult {
            val fields = verified.report
            if (fields.type !in REPORT_TYPES || fields.tdAttributes?.let(Hex::decode)?.size != 8) throw NearAIException(ErrorCode.QUOTE_UNSUPPORTED_REPORT_TYPE)
            fun bytes(text: String?) = text?.let(Hex::decode) ?: ByteArray(0)
            return QuoteVerificationResult(verified, bytes(fields.reportData), bytes(fields.mrConfigId), bytes(fields.rtMr3))
        }

        private val REPORT_TYPES = listOf("TD10", "TD15", "TD15Ex")
    }
}

/** Authenticated fields of an AMD SEV-SNP report. */
public class SnpReportVerificationResult private constructor(
    private val claims: HardwareClaims,
) {
    private val reportDataBytes = bytes(claims.reportData)
    private val hostDataBytes = bytes(claims.hostData)
    private val measurementBytes = bytes(claims.measurement)

    public val reportData: ByteArray get() = reportDataBytes.copyOf()

    public val hostData: ByteArray get() = hostDataBytes.copyOf()

    public val measurement: ByteArray get() = measurementBytes.copyOf()

    override fun toString(): String = "SnpReportVerificationResult(${reportDataBytes.size} bytes of report data)"

    @JvmSynthetic
    internal fun accepted(policy: TcbPolicy): HardwareClaims {
        requireUpToDateAccepted(policy)
        if (claims.kind != "sev-snp" || reportDataBytes.size != 64 || hostDataBytes.size != 32 || measurementBytes.size != 48) throw NearAIException(ErrorCode.QUOTE_INVALID_RESULT)
        return claims
    }

    internal companion object {
        @JvmSynthetic
        // Hidden from Java too: only the verifier may make one.
        internal fun of(claims: HardwareClaims) = SnpReportVerificationResult(claims)

        @JvmSynthetic
        internal fun requireUpToDateAccepted(policy: TcbPolicy) {
            if (TcbStatus.UP_TO_DATE !in policy.acceptedStatuses) {
                throw NearAIException.detail(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, "actual", TcbStatus.UP_TO_DATE.value)
            }
        }

        private fun bytes(text: String?): ByteArray = text?.let(Hex::decode) ?: ByteArray(0)
    }
}

/** Selects the verifier for each CPU vendor. Unset ones are built in. */
public class CpuVerifiers @JvmOverloads constructor(
    public val intel: IntelCpuVerifier? = null,
    public val amd: AmdCpuVerifier? = null,
) {
    @get:JvmSynthetic internal val isEmpty: Boolean get() = intel == null && amd == null

    override fun toString(): String = "CpuVerifiers(intel=${intel != null}, amd=${amd != null})"
}

/** Selects the verifier for each GPU vendor. Unset ones are built in. */
public class GpuVerifiers @JvmOverloads constructor(public val nvidia: NvidiaGpuVerifier? = null) {
    override fun toString(): String = "GpuVerifiers(nvidia=${nvidia != null})"
}

internal object VerifierCallback {
    @JvmSynthetic
    suspend fun intel(verifier: IntelCpuVerifier, quoteHex: String): QuoteVerificationResult =
        if (verifier.own != null) verifier.own.verify(quoteHex) else cpu { verifier(quoteHex) }

    @JvmSynthetic
    suspend fun amd(verifier: AmdCpuVerifier, report: SnpReport): SnpReportVerificationResult =
        if (verifier.own != null) verifier.own.verify(report) else cpu { verifier(report) }

    private suspend fun <T : Any> cpu(call: suspend () -> T?): T {
        val result = try {
            call()
        } catch (e: Exception) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            throw sdkError(e) ?: NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = e)
        }
        return result ?: throw NearAIException(ErrorCode.QUOTE_INVALID_RESULT)
    }

    @JvmSynthetic
    suspend fun gpu(verifier: NvidiaGpuVerifier, payload: String, nonce: String) {
        try {
            if (verifier.own != null) verifier.own.verify(payload, nonce) else verifier.verify(payload)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw NearAIException(ErrorCode.GPU_NRAS_REQUEST_FAILED, isRetryable = true, cause = e)
        }
    }

    private fun sdkError(error: Throwable): NearAIException? = generateSequence(error) { it.cause }.take(MAX_CAUSES).firstNotNullOfOrNull { it as? NearAIException }

    private const val MAX_CAUSES = 32
}
