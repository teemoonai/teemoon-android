package ai.near.inference.verifier

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Runs NEAR AI's pinned dcap.wasm. */
public class DcapVerifier @Throws(VerifierException::class) @JvmOverloads constructor(
    engine: VerifierEngine,
    private val limits: VerifierLimits = VerifierLimits(),
) {
    private val module: LoadedModule = engine.wasm.load(VerifierModule.DCAP)

    @JvmSynthetic
    internal fun call(request: String): String = reply(request).toString()

    @Throws(VerifierException::class)
    public fun parseQuote(quote: ByteArray): Quote = typed(request("parse", quote), Quote.serializer())

    @Throws(VerifierException::class)
    public fun parsePckExtension(pem: ByteArray): PckExtension = typed(request("pck", pem), PckExtension.serializer())

    /** Verifies a quote against the supplied collateral. The caller applies the TCB policy. */
    @Throws(VerifierException::class)
    public fun verify(quote: ByteArray, collateral: QuoteCollateralV3, now: Long): VerifiedReport = verify(quote, collateral, now, null)

    @JvmSynthetic
    internal fun verify(quote: ByteArray, collateral: QuoteCollateralV3, now: Long, rootCa: ByteArray?): VerifiedReport {
        if (rootCa != null && rootCa.isEmpty()) throw VerifierException.Rejected("empty root CA input")
        return VerifiedReport.fromModuleResult(
            reply(
                buildJsonObject {
                    put("operation", "verify")
                    put("input", hex(quote))
                    put("collateral", json.encodeToJsonElement(QuoteCollateralV3.serializer(), collateral))
                    put("now", now)
                    rootCa?.let { put("root", hex(it)) }
                }.toString(),
            ),
        )
    }

    @Throws(VerifierException::class)
    public fun verify(quote: ByteArray, collateralJson: String, now: Long): VerifiedReport {
        val size = collateralJson.toByteArray().size
        if (size > limits.maxInputBytes) throw VerifierException.InputTooLarge(limits.maxInputBytes, size)
        val collateral = try {
            json.decodeFromString(QuoteCollateralV3.serializer(), collateralJson)
        } catch (e: IllegalArgumentException) {
            throw VerifierException.InvalidInput("collateral is not one QuoteCollateralV3 JSON object: ${e.message}")
        }
        return verify(quote, collateral, now)
    }

    private fun request(operation: String, input: ByteArray) = buildJsonObject {
        put("operation", operation)
        put("input", hex(input))
        put("now", 0)
    }

    private fun reply(request: String): JsonElement {
        val bytes = request.toByteArray()
        if (bytes.size > limits.maxInputBytes) throw VerifierException.InputTooLarge(limits.maxInputBytes, bytes.size)
        return decodeReply(module.runCommand(bytes, limits))
    }

    internal companion object {
        @JvmSynthetic
        internal fun decodeReply(output: ByteArray): JsonElement {
            val reply: JsonObject
            val error: String?
            try {
                reply = json.parseToJsonElement(output.decodeToString()) as? JsonObject
                    ?: throw VerifierException.InvalidOutput("reply is not a JSON object")
                error = reply["error"]?.takeIf { it != JsonNull }?.let(::text)
            } catch (e: IllegalArgumentException) {
                throw VerifierException.InvalidOutput(e.toString())
            }
            if (!error.isNullOrEmpty()) throw VerifierException.Rejected(error)
            return reply["result"]?.takeIf { it != JsonNull } ?: throw VerifierException.InvalidOutput("missing result")
        }
    }

    private fun <T> typed(request: JsonObject, serializer: KSerializer<T>): T = decode(reply(request.toString()), serializer)
}

@Serializable
public data class QuoteCollateralV3(
    @SerialName("pck_crl_issuer_chain") val pckCrlIssuerChain: String,
    @SerialName("root_ca_crl") val rootCaCrl: String,
    @SerialName("pck_crl") val pckCrl: String,
    @SerialName("tcb_info_issuer_chain") val tcbInfoIssuerChain: String,
    @SerialName("tcb_info") val tcbInfo: String,
    @SerialName("tcb_info_signature") val tcbInfoSignature: String,
    @SerialName("qe_identity_issuer_chain") val qeIdentityIssuerChain: String,
    @SerialName("qe_identity") val qeIdentity: String,
    @SerialName("qe_identity_signature") val qeIdentitySignature: String,
    @SerialName("pck_certificate_chain") val pckCertificateChain: String? = null,
)

@Serializable
public data class Quote(
    val header: QuoteHeader,
    val report: QuoteReport,
    @SerialName("cert_type") val certType: Int,
    @SerialName("cert_chain_pem") val certChainPem: String? = null,
    val fmspc: String? = null,
    val ca: String? = null,
    @SerialName("quote_type") val quoteType: String,
    @SerialName("qe_id") val qeId: String? = null,
    @SerialName("encrypted_ppid") val encryptedPpid: String? = null,
    @SerialName("cert_cpusvn") val certCpuSvn: String? = null,
    @SerialName("cert_pcesvn") val certPceSvn: Int? = null,
    @SerialName("cert_pceid") val certPceId: String? = null,
)

@Serializable
public data class QuoteHeader(
    val version: Int,
    @SerialName("attestation_key_type") val attestationKeyType: Int,
    @SerialName("tee_type") val teeType: Long,
    @SerialName("qe_svn") val qeSvn: Int,
    @SerialName("pce_svn") val pceSvn: Int,
    @SerialName("qe_vendor_id") val qeVendorId: String,
    @SerialName("user_data") val userData: String,
)

@Serializable
public data class QuoteReport(
    val type: String,
    @SerialName("report_data") val reportData: String? = null,
    @SerialName("tee_tcb_svn") val teeTcbSvn: String? = null,
    @SerialName("mr_seam") val mrSeam: String? = null,
    @SerialName("mr_signer_seam") val mrSignerSeam: String? = null,
    @SerialName("seam_attributes") val seamAttributes: String? = null,
    @SerialName("td_attributes") val tdAttributes: String? = null,
    val xfam: String? = null,
    @SerialName("mr_td") val mrTd: String? = null,
    @SerialName("mr_config_id") val mrConfigId: String? = null,
    @SerialName("mr_owner") val mrOwner: String? = null,
    @SerialName("mr_owner_config") val mrOwnerConfig: String? = null,
    @SerialName("rt_mr0") val rtMr0: String? = null,
    @SerialName("rt_mr1") val rtMr1: String? = null,
    @SerialName("rt_mr2") val rtMr2: String? = null,
    @SerialName("rt_mr3") val rtMr3: String? = null,
    @SerialName("tee_tcb_svn2") val teeTcbSvn2: String? = null,
    @SerialName("mr_service_td") val mrServiceTd: String? = null,
    @SerialName("cpu_svn") val cpuSvn: String? = null,
    @SerialName("misc_select") val miscSelect: Long? = null,
    val attributes: String? = null,
    @SerialName("mr_enclave") val mrEnclave: String? = null,
    @SerialName("mr_signer") val mrSigner: String? = null,
    @SerialName("isv_prod_id") val isvProdId: Int? = null,
    @SerialName("isv_svn") val isvSvn: Int? = null,
)

@ConsistentCopyVisibility
public data class VerifiedReport private constructor(
    @get:JvmName("getStatus") val status: TcbStatus,
    val advisoryIds: List<String>,
    val report: QuoteReport,
    val ppid: String?,
    val qeStatus: TcbStatusWithAdvisory,
    val platformStatus: TcbStatusWithAdvisory,
) {
    public val bootMeasurements: TdxBootMeasurements
        get() = TdxBootMeasurements.of(report.mrTd.orEmpty(), report.rtMr0.orEmpty(), report.rtMr1.orEmpty(), report.rtMr2.orEmpty())

    @Serializable
    private class Wire(
        val status: String,
        @SerialName("advisory_ids") val advisoryIds: List<String>,
        val report: QuoteReport,
        val ppid: String? = null,
        @SerialName("qe_status") val qeStatus: TcbStatusWithAdvisory,
        @SerialName("platform_status") val platformStatus: TcbStatusWithAdvisory,
    )

    internal companion object {
        @JvmSynthetic
        internal fun fromModuleResult(result: JsonElement): VerifiedReport = decode(result, Wire.serializer()).let {
            VerifiedReport(TcbStatus(it.status), it.advisoryIds, it.report, it.ppid, it.qeStatus, it.platformStatus)
        }
    }
}

@Serializable
public data class TcbStatusWithAdvisory(
    val status: String,
    @SerialName("advisory_ids") val advisoryIds: List<String>,
)

@Serializable
public data class PckExtension(
    val ppid: String,
    @SerialName("cpu_svn") val cpuSvn: String,
    @SerialName("pce_svn") val pceSvn: Int,
    @SerialName("pce_id") val pceId: String,
    val fmspc: String,
    @SerialName("sgx_type") val sgxType: Long,
    @SerialName("platform_instance_id") val platformInstanceId: String? = null,
    @SerialName("raw_extension") val rawExtension: String,
)
