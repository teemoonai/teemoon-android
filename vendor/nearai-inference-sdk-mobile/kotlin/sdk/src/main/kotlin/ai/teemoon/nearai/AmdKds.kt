// Ported from nearai/inference-sdk go/snp_collateral.go, go/snp.go and
// go/internal/snp_tdx_verifier/collateral.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.verifier.HardwareClaims
import ai.teemoon.nearai.verifier.RejectionCode
import ai.teemoon.nearai.verifier.SnpCollateral
import ai.teemoon.nearai.verifier.SnpCollateralPaths
import ai.teemoon.nearai.verifier.SnpReport
import ai.teemoon.nearai.verifier.SnpTdxVerifier
import ai.teemoon.nearai.verifier.TcbPolicy
import ai.teemoon.nearai.verifier.VerifierException
import java.net.URI
import java.net.URISyntaxException

/** Verifies AMD SEV-SNP reports using the trusted AMD roots. */
public class AmdCpuVerifier private constructor(
    private val function: suspend (SnpReport) -> SnpReportVerificationResult,
    @get:JvmSynthetic internal val own: DefaultAmdCpuVerifier?,
) {
    public constructor(verify: suspend (report: SnpReport) -> SnpReportVerificationResult) : this(verify, null)

    public suspend operator fun invoke(report: SnpReport): SnpReportVerificationResult = function(report)

    @JvmOverloads
    public suspend fun verify(report: SnpReport, policy: TcbPolicy = TcbPolicy()): HardwareClaims {
        SnpReportVerificationResult.requireUpToDateAccepted(policy)
        return invoke(report).accepted(policy)
    }

    public companion object {
        /** Omit the URL to use AMD's KDS endpoint. */
        @JvmStatic
        @JvmOverloads
        @JvmName("createDefault")
        public fun default(kdsUrl: String? = null, environment: SdkEnvironment = SdkEnvironment.default): AmdCpuVerifier {
            val base = kdsUrl ?: NearAIHosts.AMD_KDS
            val host = try {
                URI(base).host
            } catch (e: URISyntaxException) {
                null
            }
            val invalid = base.contains('#') || base.contains('?') || host.isNullOrEmpty()
            val own = DefaultAmdCpuVerifier.of(base.trimEnd('/'), invalid, environment)
            return AmdCpuVerifier(own::verify, own)
        }
    }
}

internal class DefaultAmdCpuVerifier private constructor(
    private val kdsUrl: String,
    private val invalidUrl: Boolean,
    private val environment: SdkEnvironment,
) {
    @JvmSynthetic
    suspend fun verify(report: SnpReport): SnpReportVerificationResult = SnpReportVerificationResult.of(claims(report))

    private suspend fun claims(report: SnpReport): HardwareClaims {
        if (invalidUrl) throw NearAIException(ErrorCode.INPUT_INVALID, mapOf("field" to "kdsURL", "reason" to "invalid_url"))
        val environment = this.environment
        val engine = environment.verifierEngine ?: throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "verifierEngine")
        val verifier: SnpTdxVerifier
        val paths: SnpCollateralPaths
        try {
            val prepared = VerifierCall.run {
                val core = SnpTdxVerifier(engine, environment.verifierLimits)
                core to core.snpCollateralPaths(report)
            }
            verifier = prepared.first
            paths = prepared.second
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
        val client = SnpCollateralClient(environment)
        val requests = try {
            client.requests(kdsUrl, paths)
        } catch (e: CollateralUnavailable) {
            throw e.toNearAIException()
        }
        val loader = CollateralLoader(environment.caches.amdKds)
        try {
            return loader.verifyWith(
                requests,
                evictOn = { error -> if ((error as? VerifierException.Rejected)?.code == RejectionCode.CRL_OUTSIDE_VALIDITY) setOf(0) else emptySet() },
            ) { entries ->
                val collateral = SnpCollateral(
                    crl = entries[0].value,
                    vcek = if (entries.size == 3) entries[1].value else null,
                    chain = if (entries.size == 3) entries[2].value else null,
                )
                val now = environment.clock.now().epochSecond.coerceAtLeast(0)
                VerifierCall.run { verifier.verifySnpReport(report, collateral, now) }
            }
        } catch (e: Exception) {
            throw CollateralLoader.callerError(e)
        }
    }

    companion object {
        @JvmSynthetic
        fun of(kdsUrl: String, invalidUrl: Boolean, environment: SdkEnvironment) = DefaultAmdCpuVerifier(kdsUrl, invalidUrl, environment)
    }
}

internal class SnpCollateralClient(private val environment: SdkEnvironment) {
    val downloads = ServiceDownloads(
        service = SERVICE,
        holds = environment.caches.amdKdsHolds,
        budget = environment.timeouts.amdKds,
        maxBodyBytes = MAX_BODY_BYTES,
        retry = ServiceDownloads.RetryRule.ONCE_WITHIN_BUDGET,
        purpose = RequestPurpose.AMD_KDS,
        accepts = { it == 200 },
        transport = environment.transport,
        clock = environment.clock,
        scope = environment.caches.scope,
    )

    fun requests(kdsUrl: String, paths: SnpCollateralPaths): List<CollateralRequest> {
        val vcek = paths.vcekPath ?: ""
        val chain = paths.chainPath ?: ""
        if (paths.crlPath.isEmpty() || vcek.isEmpty() != chain.isEmpty()) throw invalidPaths()
        val pieces = mutableListOf("crl" to paths.crlPath)
        if (vcek.isNotEmpty()) {
            pieces += "vcek" to vcek
            pieces += "chain" to chain
        }
        return pieces.map { (piece, path) ->
            // One leading slash keeps the path on the configured host.
            val text = kdsUrl + path
            val isPath = path.startsWith("/") && !path.startsWith("//") && !path.contains('#') && !path.contains('\\') &&
                path.toByteArray(Charsets.UTF_8).all { it > 0x20 && it < 0x7f } && !hasDotSegment(path)
            if (!isPath || !isUrl(text)) throw invalidPaths()
            CollateralRequest(
                text,
                preflight = { downloads.heldPastBudget(text, piece)?.let { held -> throw held } },
            ) { download(text, key = text, piece = piece) }
        }
    }

    private fun isUrl(text: String): Boolean = try {
        URI(text)
        true
    } catch (e: URISyntaxException) {
        false
    }

    private fun invalidPaths() =
        CollateralUnavailable(CollateralUnavailableReason.INVALID, SERVICE, collateral = null, cause = InvalidKdsPaths())

    internal class InvalidKdsPaths : Exception("invalid AMD KDS paths")

    suspend fun download(url: String, key: String, piece: String): ByteArray {
        val cache = environment.caches.amdKds
        return when (val outcome = downloads.download(url, key = key, piece = piece, verified = { cache.peek(key)?.value })) {
            is ServiceDownloads.Outcome.Response -> outcome.response.body
            is ServiceDownloads.Outcome.Verified -> outcome.value
        }
    }

    companion object {
        const val MAX_BODY_BYTES = 1 shl 20
        const val SERVICE = "amd_kds"

        fun hasDotSegment(path: String): Boolean =
            path.substringBefore('?').split('/').any { segment ->
                val plain = segment.replace("%2e", ".", ignoreCase = true)
                plain == "." || plain == ".."
            }
    }
}
