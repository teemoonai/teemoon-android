package ai.near.inference.verifier

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Collections

/** Runs NEAR AI's pinned snp-tdx-verifier.wasm. */
public class SnpTdxVerifier @Throws(VerifierException::class) @JvmOverloads constructor(
    engine: VerifierEngine,
    private val limits: VerifierLimits = VerifierLimits(),
) {
    private val module: LoadedModule = engine.wasm.load(VerifierModule.SNP_TDX_VERIFIER)

    @JvmSynthetic
    internal fun call(request: String): String = reply(request).toString()

    /** Reads the evidence out of a dstack attestation. Nothing is verified yet. */
    @Throws(VerifierException::class)
    public fun prepare(attestation: String): PreparedEvidence = PreparedEvidence.fromModuleResult(
        reply(
            buildJsonObject {
                put("op", "prepare")
                put("attestation", attestation)
            }.toString(),
        ),
    )

    @Throws(VerifierException::class)
    public fun snpCollateralPaths(report: SnpReport): SnpCollateralPaths = typed(
        buildJsonObject {
            put("op", "snp_collateral_paths")
            putReport(report)
        },
        SnpCollateralPaths.serializer(),
    )

    /** Verifies an SEV-SNP report against the supplied AMD collateral. */
    @JvmOverloads
    @Throws(VerifierException::class)
    public fun verifySnpReport(report: SnpReport, collateral: SnpCollateral, now: Long, policy: TcbPolicy = TcbPolicy()): HardwareClaims {
        if (TcbStatus.UP_TO_DATE !in policy.acceptedStatuses) {
            throw VerifierException.Check("policy.tcb_status_not_allowed", details = mapOf("actual" to TcbStatus.UP_TO_DATE.value))
        }
        val claims = HardwareClaims.fromModuleResult(
            reply(
                buildJsonObject {
                    put("op", "verify_snp_report")
                    putReport(report)
                    put("now", now)
                    put("crl", hex(collateral.crl))
                    // The VCEK and the chain go together or not at all.
                    val vcek = hex(collateral.vcek ?: ByteArray(0))
                    val chain = hex(collateral.chain ?: ByteArray(0))
                    if (vcek.isNotEmpty() || chain.isNotEmpty()) {
                        put("vcek", vcek)
                        put("chain", chain)
                    }
                }.toString(),
            ),
        )
        if (claims.kind != "sev-snp" || claims.hostData == null || claims.measurement == null) {
            throw VerifierException.InvalidOutput("reply is not a set of SEV-SNP claims")
        }
        if (unhex(claims.reportData)?.size != 64 || unhex(claims.hostData)?.size != 32 || unhex(claims.measurement)?.size != 48) {
            throw VerifierException.Check("quote.invalid_result")
        }
        return claims
    }

    /** Checks the deployment against claims from a verified quote or report. */
    @Throws(VerifierException::class)
    public fun verifyDeployment(attestation: String, appCompose: String, claims: HardwareClaims): RuntimeMeasurements = typed(
        buildJsonObject {
            put("op", "verify_deployment")
            put("attestation", attestation)
            put("app_compose", appCompose)
            put("claims", claims.toModuleJson())
        },
        RuntimeMeasurements.serializer(),
    )

    private fun reply(request: String): JsonElement {
        val bytes = request.toByteArray()
        if (bytes.size > limits.maxInputBytes) throw VerifierException.InputTooLarge(limits.maxInputBytes, bytes.size)
        return decodeReply(module.callAllocRun(bytes, limits))
    }

    internal companion object {

        @JvmSynthetic
        internal fun decodeReply(output: ByteArray): JsonElement {
            val reply: JsonObject
            val check: VerifierException.Check?
            val error: String?
            try {
                reply = json.parseToJsonElement(output.decodeToString()) as? JsonObject
                    ?: throw VerifierException.InvalidOutput("reply is not a JSON object")
                check = reply["check"]?.takeIf { it != JsonNull }?.let { element ->
                    val fields = element as? JsonObject ?: throw VerifierException.InvalidOutput("malformed check")
                    VerifierException.Check(text(fields["code"]), text(fields["reason"]))
                }
                error = reply["error"]?.takeIf { it != JsonNull }?.let(::text)
            } catch (e: IllegalArgumentException) {
                throw VerifierException.InvalidOutput(e.toString())
            }
            if (check != null) throw check
            if (error != null) throw VerifierException.Rejected(error)
            return reply["result"] ?: throw VerifierException.InvalidOutput("missing result")
        }
    }

    private fun <T> typed(request: JsonObject, serializer: KSerializer<T>): T = decode(reply(request.toString()), serializer)

    private fun kotlinx.serialization.json.JsonObjectBuilder.putReport(report: SnpReport) {
        put("report", hex(report.report))
        put("cert_chain", kotlinx.serialization.json.JsonArray(report.certChain.map { kotlinx.serialization.json.JsonPrimitive(hex(it)) }))
    }
}

public class SnpCollateral @JvmOverloads constructor(
    public val crl: ByteArray,
    public val vcek: ByteArray? = null,
    public val chain: ByteArray? = null,
)

public class SnpReport @JvmOverloads constructor(report: ByteArray, certChain: List<ByteArray> = emptyList()) {
    private val reportBytes = report.copyOf()
    private val chainBytes = certChain.map { it.copyOf() }

    public val report: ByteArray get() = reportBytes.copyOf()

    public val certChain: List<ByteArray> get() = chainBytes.map { it.copyOf() }

    override fun equals(other: Any?): Boolean = other is SnpReport && reportBytes.contentEquals(other.reportBytes) &&
        chainBytes.size == other.chainBytes.size && chainBytes.indices.all { chainBytes[it].contentEquals(other.chainBytes[it]) }

    override fun hashCode(): Int = 31 * reportBytes.contentHashCode() + chainBytes.map { it.contentHashCode() }.hashCode()

    override fun toString(): String = "SnpReport(${reportBytes.size} bytes, ${chainBytes.size} certificates)"
}

/** Relative to the KDS base URL. The VCEK and chain are absent when the report embeds them. */
@Serializable
public data class SnpCollateralPaths(
    @SerialName("crl_path") val crlPath: String,
    @SerialName("vcek_path") val vcekPath: String? = null,
    @SerialName("chain_path") val chainPath: String? = null,
)

/** A TDX quote or an SEV-SNP report, unverified. */
public class PreparedEvidence private constructor(
    public val kind: String,
    public val quote: String?,
    public val snpReport: SnpReport?,
) {
    public fun quoteBytes(): ByteArray? = quote?.let(::unhex)

    override fun equals(other: Any?): Boolean = other is PreparedEvidence && kind == other.kind && quote == other.quote && snpReport == other.snpReport

    override fun hashCode(): Int = listOf(kind, quote, snpReport).hashCode()

    override fun toString(): String = "PreparedEvidence(kind=$kind, quote=${quote?.length?.div(2)} bytes, snpReport=$snpReport)"

    @Serializable
    private class Wire(
        val kind: String,
        val quote: String? = null,
        val report: String? = null,
        @SerialName("cert_chain") val certChain: List<String>? = null,
    )

    internal companion object {
        @JvmSynthetic
        internal fun fromModuleResult(result: JsonElement): PreparedEvidence {
            val wire = decode(result, Wire.serializer())
            return when (wire.kind) {
                "tdx" -> PreparedEvidence(wire.kind, wire.quote ?: throw VerifierException.InvalidOutput("prepare: a tdx reply without a quote"), null)
                "sev-snp" -> {
                    val report = wire.report?.let(::unhex) ?: throw VerifierException.InvalidOutput("prepare: an sev-snp reply without a report")
                    val chain = (wire.certChain ?: throw VerifierException.InvalidOutput("prepare: an sev-snp reply without cert_chain"))
                        .map { unhex(it) ?: throw VerifierException.InvalidOutput("prepare: a certificate that is not hex") }
                    PreparedEvidence(wire.kind, null, SnpReport(report, chain))
                }
                else -> throw VerifierException.InvalidOutput("prepare: unknown kind ${wire.kind.take(40)}")
            }
        }
    }
}

public class TdxBootMeasurements private constructor(public val mrTd: String, public val rtmr0: String, public val rtmr1: String, public val rtmr2: String) {
    override fun equals(other: Any?): Boolean = other is TdxBootMeasurements && mrTd == other.mrTd && rtmr0 == other.rtmr0 && rtmr1 == other.rtmr1 && rtmr2 == other.rtmr2

    override fun hashCode(): Int = listOf(mrTd, rtmr0, rtmr1, rtmr2).hashCode()

    override fun toString(): String = "TdxBootMeasurements(mrTd=$mrTd, rtmr0=$rtmr0, rtmr1=$rtmr1, rtmr2=$rtmr2)"

    internal companion object {
        @JvmSynthetic
        internal fun of(mrTd: String, rtmr0: String, rtmr1: String, rtmr2: String) = TdxBootMeasurements(mrTd, rtmr0, rtmr1, rtmr2)
    }
}

/** Signed hardware fields. Build them only from a verified report. */
@ConsistentCopyVisibility
public data class HardwareClaims private constructor(
    val kind: String,
    val reportData: String,
    val rtmr3: String?,
    val mrConfigId: String?,
    val hostData: String?,
    val measurement: String?,
    val bootMeasurements: TdxBootMeasurements?,
    @get:JvmName("getTcbStatus") val tcbStatus: TcbStatus,
    val advisoryIds: List<String>,
) {
    @Serializable
    private class Wire(
        val kind: String,
        @SerialName("report_data") val reportData: String,
        val rtmr3: String? = null,
        @SerialName("mr_config_id") val mrConfigId: String? = null,
        @SerialName("host_data") val hostData: String? = null,
        val measurement: String? = null,
    )

    @JvmSynthetic
    internal fun toModuleJson(): JsonElement =
        json.encodeToJsonElement(Wire.serializer(), Wire(kind, reportData, rtmr3, mrConfigId, hostData, measurement))

    public companion object {
        @JvmSynthetic
        internal fun fromModuleResult(result: JsonElement): HardwareClaims =
            decode(result, Wire.serializer()).let {
                HardwareClaims(it.kind, it.reportData, it.rtmr3, it.mrConfigId, it.hostData, it.measurement, null, TcbStatus.UP_TO_DATE, emptyList())
            }

        @JvmStatic
        @JvmOverloads
        @Throws(VerifierException::class)
        public fun fromVerifiedTdx(report: VerifiedReport, policy: TcbPolicy = TcbPolicy()): HardwareClaims {
            val fields = report.report
            val attributes = fields.tdAttributes?.let(::unhex)
            if (fields.type !in listOf("TD10", "TD15", "TD15Ex") || attributes == null || attributes.size != 8) {
                throw VerifierException.Check("quote.unsupported_report_type")
            }
            val reportData = fields.reportData
            val mrConfigId = fields.mrConfigId
            val rtmr3 = fields.rtMr3
            if (reportData == null || unhex(reportData)?.size != 64 || mrConfigId == null ||
                unhex(mrConfigId)?.size != 48 || rtmr3 == null || unhex(rtmr3)?.size != 48
            ) {
                throw VerifierException.Check("quote.invalid_result")
            }
            if (report.status !in TcbPolicy.known) throw VerifierException.Check("quote.invalid_result")
            if (attributes[0].toInt() and 1 != 0) throw VerifierException.Check("policy.debug_enabled")
            if (report.status !in policy.acceptedStatuses) {
                throw VerifierException.Check("policy.tcb_status_not_allowed", details = mapOf("actual" to report.status.value))
            }
            val advisoryIds = Collections.unmodifiableList(ArrayList(report.advisoryIds))
            return HardwareClaims("tdx", reportData, rtmr3, mrConfigId, null, null, report.bootMeasurements, report.status, advisoryIds)
        }
    }
}

@JvmInline
public value class TcbStatus(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val UNKNOWN: TcbStatus = TcbStatus("Unknown")
        public val UP_TO_DATE: TcbStatus = TcbStatus("UpToDate")
        public val OUT_OF_DATE: TcbStatus = TcbStatus("OutOfDate")
        public val REVOKED: TcbStatus = TcbStatus("Revoked")
        public val CONFIGURATION_NEEDED: TcbStatus = TcbStatus("ConfigurationNeeded")
        public val SW_HARDENING_NEEDED: TcbStatus = TcbStatus("SWHardeningNeeded")
        public val CONFIGURATION_AND_SW_HARDENING_NEEDED: TcbStatus = TcbStatus("ConfigurationAndSWHardeningNeeded")
        public val OUT_OF_DATE_CONFIGURATION_NEEDED: TcbStatus = TcbStatus("OutOfDateConfigurationNeeded")
        public val TD_RELAUNCH_ADVISED: TcbStatus = TcbStatus("TDRelaunchAdvised")
        public val TD_RELAUNCH_ADVISED_CONFIGURATION_NEEDED: TcbStatus = TcbStatus("TDRelaunchAdvisedConfigurationNeeded")

        @JvmStatic
        public fun listOf(vararg names: String): List<TcbStatus> = names.map { TcbStatus(it) }
    }
}

/** The TCB statuses a caller accepts. */
public class TcbPolicy @JvmOverloads constructor(acceptedStatuses: List<TcbStatus> = DEFAULT_ACCEPTED_STATUSES) {
    public val acceptedStatuses: List<TcbStatus> = Collections.unmodifiableList(ArrayList(acceptedStatuses))

    override fun equals(other: Any?): Boolean = other is TcbPolicy && acceptedStatuses == other.acceptedStatuses

    override fun hashCode(): Int = acceptedStatuses.hashCode()

    override fun toString(): String = "TcbPolicy(acceptedStatuses=$acceptedStatuses)"

    public companion object {
        private val defaults = listOf(TcbStatus.UP_TO_DATE, TcbStatus.OUT_OF_DATE, TcbStatus.TD_RELAUNCH_ADVISED)

        @get:JvmSynthetic
        internal val known: Set<TcbStatus> = Collections.unmodifiableSet(
            linkedSetOf(
                TcbStatus.UNKNOWN, TcbStatus.UP_TO_DATE, TcbStatus.OUT_OF_DATE, TcbStatus.REVOKED, TcbStatus.CONFIGURATION_NEEDED,
                TcbStatus.SW_HARDENING_NEEDED, TcbStatus.CONFIGURATION_AND_SW_HARDENING_NEEDED, TcbStatus.OUT_OF_DATE_CONFIGURATION_NEEDED,
                TcbStatus.TD_RELAUNCH_ADVISED, TcbStatus.TD_RELAUNCH_ADVISED_CONFIGURATION_NEEDED,
            ),
        )

        @JvmField public val DEFAULT_ACCEPTED_STATUSES: List<TcbStatus> = Collections.unmodifiableList(ArrayList(defaults))

        @JvmField public val KNOWN_STATUSES: Set<TcbStatus> = Collections.unmodifiableSet(LinkedHashSet(known))
    }
}

@Serializable
public data class RuntimeMeasurements(
    @SerialName("app_id") val appId: String? = null,
    @SerialName("mr_kms") val mrKms: String? = null,
    @SerialName("instance_id") val instanceId: String? = null,
    @SerialName("snp_launch_measurement") val snpLaunchMeasurement: String? = null,
    @SerialName("os_image_hash") val osImageHash: String? = null,
    @SerialName("compose_hash") val composeHash: String? = null,
)

@get:JvmSynthetic
internal val json = Json {
    explicitNulls = false
    ignoreUnknownKeys = true
}

@JvmSynthetic
internal fun <T> decode(element: JsonElement, serializer: KSerializer<T>): T = try {
    json.decodeFromJsonElement(serializer, element)
} catch (e: IllegalArgumentException) {
    throw VerifierException.InvalidOutput(e.toString())
}

@JvmSynthetic
internal fun text(element: JsonElement?): String {
    val primitive = element as? kotlinx.serialization.json.JsonPrimitive
    require(primitive != null && primitive.isString) { "expected a JSON string, got $element" }
    return primitive.content
}

@JvmSynthetic
internal fun hex(bytes: ByteArray): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(bytes.size * 2)
    for (byte in bytes) {
        out.append(digits[(byte.toInt() shr 4) and 15]).append(digits[byte.toInt() and 15])
    }
    return out.toString()
}

@JvmSynthetic
internal fun unhex(text: String): ByteArray? {
    if (text.length % 2 != 0) return null
    fun nibble(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
    return ByteArray(text.length / 2) { index ->
        val high = nibble(text[2 * index])
        val low = nibble(text[2 * index + 1])
        if (high < 0 || low < 0) return null
        ((high shl 4) or low).toByte()
    }
}
