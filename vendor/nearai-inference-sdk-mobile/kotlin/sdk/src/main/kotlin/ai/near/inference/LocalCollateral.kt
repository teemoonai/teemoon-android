// Ported from nearai/inference-sdk go/local_attestation.go and go/snp.go, localSNPReport
// (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Hex
import ai.near.inference.json.Utf8
import ai.near.inference.verifier.DcapVerifier
import ai.near.inference.verifier.HardwareClaims
import ai.near.inference.verifier.Quote
import ai.near.inference.verifier.QuoteCollateralV3
import ai.near.inference.verifier.SnpCollateral
import ai.near.inference.verifier.SnpReport
import ai.near.inference.verifier.SnpTdxVerifier
import ai.near.inference.verifier.TcbPolicy
import ai.near.inference.verifier.VerifierEngine
import ai.near.inference.verifier.VerifierException
import kotlinx.coroutines.CancellationException

/** One PCS or PCCS reply as received, headers included. */
public class IntelPcsResponse @JvmOverloads constructor(body: ByteArray, public val headers: HttpHeaders = HttpHeaders()) {
    private val bodyBytes = body.copyOf()

    public val body: ByteArray get() = bodyBytes.copyOf()

    override fun toString(): String = "IntelPcsResponse(${bodyBytes.size} bytes)"
}

/** Caller-supplied collateral for one TDX quote. */
public class IntelTdxCollateral @JvmOverloads constructor(
    public val pckCrl: IntelPcsResponse,
    public val tcbInfo: IntelPcsResponse,
    public val qeIdentity: IntelPcsResponse,
    rootCaCrl: ByteArray,
    public val pckCertificate: IntelPcsResponse? = null,
) {
    private val rootCaCrlBytes = rootCaCrl.copyOf()

    public val rootCaCrl: ByteArray get() = rootCaCrlBytes.copyOf()

    override fun toString(): String = "IntelTdxCollateral(pckCertificate=${pckCertificate != null})"
}

/** A caller-supplied NVIDIA verdict and the keys to check it with. */
public class GpuCollateral(
    /** The exact request body the verdict was obtained for. */
    public val requestPayload: String,
    public val attestationJwt: String,
    trustedJwks: ByteArray,
) {
    private val trustedJwksBytes = trustedJwks.copyOf()

    /** Obtain this independently: whoever supplies it decides which verdicts verify. */
    public val trustedJwks: ByteArray get() = trustedJwksBytes.copyOf()

    override fun toString(): String = "GpuCollateral(${requestPayload.length} characters of payload)"
}

public sealed class CpuCollateral {
    public class Intel(public val collateral: IntelTdxCollateral) : CpuCollateral() {
        override fun toString(): String = "CpuCollateral.Intel"
    }

    public class Amd(collateral: SnpCollateral) : CpuCollateral() {
        private val crl = collateral.crl.copyOf()
        private val vcek = collateral.vcek?.copyOf()
        private val chain = collateral.chain?.copyOf()

        public val collateral: SnpCollateral get() = SnpCollateral(crl.copyOf(), vcek?.copyOf(), chain?.copyOf())

        override fun toString(): String = "CpuCollateral.Amd"
    }
}

/** Everything one model report needs. Supplying it disables the SDK's lookups. */
public class ModelCollateral @JvmOverloads constructor(
    public val cpu: CpuCollateral,
    public val gpu: GpuCollateral? = null,
    public val composeManager: IntelTdxCollateral? = null,
) {
    override fun toString(): String = "ModelCollateral(cpu=$cpu, gpu=${gpu != null}, composeManager=${composeManager != null})"
}

internal object LocalCollateral {
    class Invalid(message: String) : Exception(message)

    @JvmSynthetic
    fun invalid(why: String, cause: Throwable? = null): NearAIException = NearAIException(ErrorCode.INPUT_INVALID, cause = cause ?: Invalid(why))

    @JvmSynthetic
    fun crlBytes(body: ByteArray): ByteArray? {
        val decoded = Utf8.decode(body)?.let { Hex.decodePlain(Utf8.trimGoSpace(it)) }
        if (decoded != null && decoded.isNotEmpty()) return decoded
        return body.takeIf { it.isNotEmpty() && it[0].toInt() == 0x30 }
    }

    @JvmSynthetic
    fun decode(supplied: IntelTdxCollateral, quote: Quote, environment: SdkEnvironment): QuoteCollateralV3 {
        fun chain(response: IntelPcsResponse, vararg names: String): String =
            IntelPcsClient.issuerChain(response.headers, names.toList()) ?: throw Invalid("missing header \"${names[0]}\"")
        val pck = chain(supplied.pckCrl, "SGX-PCK-CRL-Issuer-Chain")
        val tcb = chain(supplied.tcbInfo, "SGX-TCB-Info-Issuer-Chain", "TCB-Info-Issuer-Chain")
        val qe = chain(supplied.qeIdentity, "SGX-Enclave-Identity-Issuer-Chain")
        val rootCrl = crlBytes(supplied.rootCaCrl) ?: throw Invalid("invalid CRL encoding")
        val pckCrl = crlBytes(supplied.pckCrl.body) ?: throw Invalid("invalid CRL encoding")
        val tcbInfo = IntelPcsClient.signedDocument(supplied.tcbInfo.body, "tcbInfo") ?: throw Invalid("failed to parse TCB info JSON")
        val identity = IntelPcsClient.signedDocument(supplied.qeIdentity.body, "enclaveIdentity") ?: throw Invalid("failed to parse QE identity JSON")
        val certificate = supplied.pckCertificate
        val pckChain = certificate?.let { IntelPcsClient(ServiceHosts.INTEL_PCS, environment).decodePckCertificate(quote, it.headers, it.body) }
        return QuoteCollateralV3(
            pckCrlIssuerChain = pck, rootCaCrl = Hex.encode(rootCrl), pckCrl = Hex.encode(pckCrl), tcbInfoIssuerChain = tcb, tcbInfo = tcbInfo.document,
            tcbInfoSignature = Hex.encode(tcbInfo.signature), qeIdentityIssuerChain = qe, qeIdentity = identity.document,
            qeIdentitySignature = Hex.encode(identity.signature), pckCertificateChain = pckChain,
        )
    }

    @JvmSynthetic
    suspend fun tdx(quoteHex: String, supplied: IntelTdxCollateral, policy: TcbPolicy, environment: SdkEnvironment, engine: VerifierEngine): HardwareClaims {
        val quote = Hex.decode(quoteHex)
            ?: throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.InvalidInput("the quote is not hex"))
        val verifier: DcapVerifier
        val parsed: Quote
        try {
            val prepared = VerifierCall.run {
                val core = DcapVerifier(engine, environment.verifierLimits)
                core to core.parseQuote(quote)
            }
            verifier = prepared.first
            parsed = prepared.second
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
        val collateral = try {
            decode(supplied, parsed, environment)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw invalid("the supplied Intel collateral is not collateral", e)
        }
        try {
            val now = environment.clock.now().epochSecond.coerceAtLeast(0)
            val report = VerifierCall.run { verifier.verify(quote, collateral, now) }
            return HardwareClaims.fromVerifiedTdx(report, policy)
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
    }

    @JvmSynthetic
    suspend fun snp(report: SnpReport, collateral: SnpCollateral, policy: TcbPolicy, environment: SdkEnvironment, engine: VerifierEngine): HardwareClaims {
        val detached = report.certChain.isEmpty()
        val vcek = collateral.vcek
        val chain = collateral.chain
        if (collateral.crl.isEmpty() || (detached && (vcek == null || vcek.isEmpty() || chain == null || chain.isEmpty())) ||
            (!detached && (vcek != null || chain != null))
        ) {
            throw invalid("invalid AMD SNP collateral")
        }
        try {
            val now = environment.clock.now().epochSecond.coerceAtLeast(0)
            return VerifierCall.run { SnpTdxVerifier(engine, environment.verifierLimits).verifySnpReport(report, collateral, now, policy) }
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
    }

    @JvmSynthetic
    suspend fun gpu(payload: String, nonce: String, collateral: GpuCollateral?, environment: SdkEnvironment) {
        if (collateral == null || collateral.requestPayload != payload) throw invalid("missing or mismatched GPU collateral")
        val keys = NvidiaJwks.parse(collateral.trustedJwks) ?: throw NearAIException(ErrorCode.GPU_NRAS_RESPONSE_INVALID)
        NvidiaGpuVerifier.verifyVerdict(collateral.attestationJwt, nonce, environment.clock.now()) { keys }
    }
}
