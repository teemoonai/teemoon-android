package ai.near.inference.verifier

import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The verifier modules, pinned by SHA-256. */
public enum class VerifierModule(
    public val fileName: String,
    public val pinnedSha256: String,
    public val shape: ModuleShape,
    selfTest: List<SelfTestVector>,
) {
    SNP_TDX_VERIFIER(
        "snp-tdx-verifier.wasm", "8530ddabda45fe16136783576d2510f93042fba938acda8abfbb640ad6842bc3", ModuleShape.ALLOC_RUN,
        listOf(
            SelfTestVector.of(
                "verify-turin-embedded.snp",
                requestSha256 = "e35267577dc5d2451fc260ab3cda7c4ddfc35211f64ef4b496c967de2ffe8f1d",
                replySha256 = "488a22c902fe74c5f837fb8baf9c4f00bb5e5116d5d3f61f3d6b61d910b61b1b",
            ),
            SelfTestVector.of(
                "verify-turin-tampered.snp",
                requestSha256 = "60f75314fcab903ee5008cedd9fbd458be6e4079ba2e5818406d75e2a64faa73",
                replySha256 = "c7c1eba90cbc04f58212e5bd47063582f51428024983520bef28028c638290b7",
            ),
            SelfTestVector.of(
                "deploy-v2.snp",
                requestSha256 = "88011fe3c78de7085791881f0b064c14736cd26eb25d2211b0a36790045eb6ad",
                replySha256 = "5cfba7db0c0b417bcd25e6b580f8ff40731b0987ad676d7b8816c4ef67e41e93",
            ),
            SelfTestVector.of(
                "deploy-v2-tampered.snp",
                requestSha256 = "e704e638337b04985937490151e3e181d53f14a69d55658ee4ad663ae9073bee",
                replySha256 = "0a1b4bd8ace10ccdf4c0556e6a6a782cafc1092d2197321a22523cd0fb6722d6",
            ),
        ),
    ),

    DCAP(
        "dcap.wasm", "754c950896785f37bc64a50f84da5f3dbccd1675cea3f1d9386c1036f8e1b65e", ModuleShape.WASI_COMMAND,
        listOf(
            SelfTestVector.of(
                "verify.dcap",
                requestSha256 = "dd7abc026c6501c9a8d4758da73b738c9c75e9fde5c6a919c8eff5474287968a",
                replySha256 = "1460b78ed91fac078202c14a22fdb93e7bb870926ed141a6c7a0a2f065f3a6c9",
            ),
            SelfTestVector.of(
                "verify-tampered.dcap",
                requestSha256 = "92b3c0a846a09f60943f2f60ba67c1bfc589d428f9d5fa972f62b5100a5f9afa",
                replySha256 = "c91c28a0d65b3fe3f91e6f0528b85ea19b8152be584d934045a3dbfd9b516188",
            ),
        ),
    ),
    ;

    public val selfTest: List<SelfTestVector> = java.util.Collections.unmodifiableList(ArrayList(selfTest))

    @JvmSynthetic
    internal fun shippedBytes(): ByteArray = try {
        VerifierModule::class.java.getResourceAsStream("/ai/near/inference/verifier/$fileName")?.use { it.readBytes() }
            ?: throw VerifierException.Trap("$fileName is missing from the library resources")
    } catch (e: OutOfMemoryError) {
        throw VerifierException.Unavailable("out of memory reading $fileName")
    }

    @JvmSynthetic
    internal fun checkPin(bytes: ByteArray) {
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (actual != pinnedSha256) throw VerifierException.ModuleHashMismatch(fileName, pinnedSha256, actual)
    }
}

/** Bounds on every module call. */
public class VerifierLimits(
    maxInputBytes: Int = 4 shl 20,
    maxOutputBytes: Int = 4 shl 20,
    maxMemoryPages: Int = 512,
    deadline: Duration = 120.seconds,
) {
    public val maxInputBytes: Int = maxInputBytes.coerceIn(0, MAX_IO_BYTES)

    public val maxOutputBytes: Int = maxOutputBytes.coerceIn(0, MAX_IO_BYTES)

    public val maxMemoryPages: Int = maxMemoryPages.coerceIn(1, MAX_PAGES)

    public val deadline: Duration = deadline.coerceIn(1.milliseconds, MAX_DEADLINE)

    override fun equals(other: Any?): Boolean = other is VerifierLimits && maxInputBytes == other.maxInputBytes &&
        maxOutputBytes == other.maxOutputBytes && maxMemoryPages == other.maxMemoryPages && deadline == other.deadline

    override fun hashCode(): Int = listOf(maxInputBytes, maxOutputBytes, maxMemoryPages, deadline).hashCode()

    override fun toString(): String =
        "VerifierLimits(maxInputBytes=$maxInputBytes, maxOutputBytes=$maxOutputBytes, maxMemoryPages=$maxMemoryPages, deadline=$deadline)"

    public companion object {
        private const val MAX_IO_BYTES = 64 shl 20
        private const val MAX_PAGES = 65536
        private val MAX_DEADLINE = 3600.seconds

        @JvmField public val FLOOR: VerifierLimits = VerifierLimits(0, 0, 0, Duration.ZERO)

        @JvmField public val CEILING: VerifierLimits = VerifierLimits(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Duration.INFINITE)

        @JvmField public val MOBILE: VerifierLimits = VerifierLimits(deadline = 15.seconds)
    }
}

/** Why a call returned no result. */
public sealed class VerifierException(message: String) : Exception(message) {
    public data class ModuleHashMismatch(val module: String, val expected: String, val actual: String) :
        VerifierException("$module has SHA-256 $actual, expected $expected")

    public data class UnexpectedImports @JvmOverloads constructor(val imports: List<String>, val moreCount: Int = 0) :
        VerifierException("unexpected imports: $imports" + if (moreCount > 0) " and $moreCount more" else "")

    public data class InputTooLarge(val limit: Int, val actual: Int) : VerifierException("input of $actual bytes exceeds $limit")

    public data class OutputTooLarge(val limit: Int) : VerifierException("output exceeds $limit bytes")

    public class DeadlineExceeded : VerifierException("deadline exceeded")

    public class Cancelled : VerifierException("cancelled")

    public data class EngineUnavailable @JvmOverloads constructor(
        val detail: String,
        val reason: EngineUnavailableReason,
        val detailCode: EngineUnavailableDetail? = null,
        val minWebViewMajor: Int? = null,
        val webViewMajor: Int? = null,
    ) : VerifierException("$detail (${listOfNotNull(reason.code, detailCode?.code).joinToString()})")

    public class CalledOnMainThread : VerifierException(MESSAGE) {
        public companion object {
            public const val MESSAGE: String = "verifier called on the main thread while its engine is not ready; call it from a background thread"
        }
    }

    public data class Unavailable(val detail: String) : VerifierException(detail)

    public class MemoryLimitExceeded : VerifierException("memory limit exceeded")

    public data class Trap(val detail: String) : VerifierException(detail)

    public data class InvalidOutput(val detail: String) : VerifierException(detail)

    public data class Check @JvmOverloads constructor(
        val code: String,
        val reason: String? = null,
        val details: Map<String, String> = emptyMap(),
    ) : VerifierException(listOfNotNull(code, reason, details.takeIf { it.isNotEmpty() }?.toString()).joinToString(": "))

    public data class Rejected(override val message: String) : VerifierException(message) {
        val code: RejectionCode? get() = RejectionCode.of(message)
    }

    public data class InvalidInput(val detail: String) : VerifierException(detail)
}

/** Why the engine cannot run on this device. */
public enum class EngineUnavailableReason(public val code: String) {
    NO_SANDBOX("no_sandbox"),

    WASM_UNSUPPORTED("wasm_unsupported"),

    SELF_TEST_FAILED("self_test_failed"),

    ASSET_HASH_MISMATCH("asset_hash_mismatch"),
}

public enum class EngineUnavailableDetail(public val code: String) {
    WEBVIEW_MISSING("webview_missing"),

    SANDBOX_MISSING("sandbox_missing"),

    WEBVIEW_OLD("webview_old"),

    SANDBOX_FEATURES_MISSING("sandbox_features_missing"),

    SANDBOX_BIND_REFUSED("sandbox_bind_refused"),
}

/** Stable codes for refusals that callers tell apart. */
public enum class RejectionCode(public val code: String, private val messages: List<String>) {
    /** Fetch the CRL again, then retry. */
    CRL_OUTSIDE_VALIDITY("amd.crl_outside_validity", listOf("AMD CRL outside validity period")),

    CERTIFICATE_OUTSIDE_VALIDITY(
        "amd.certificate_outside_validity",
        listOf("ARK-Turin outside validity period", "SEV-Turin outside validity period", "SEV-VCEK outside validity period"),
    ),

    VCEK_CHIP_MISMATCH("amd.vcek_chip_mismatch", listOf("VCEK chip ID mismatch")),

    VCEK_TCB_MISMATCH("amd.vcek_tcb_mismatch", listOf("VCEK TCB mismatch")),

    REVOKED("amd.revoked", listOf("revoked AMD signing certificate")),

    VLEK_OR_MASKED_REPORT("amd.vlek_or_masked_report", listOf("expected an unmasked SNP VCEK report")),

    REPORT_SIGNATURE_INVALID("amd.report_signature_invalid", listOf("invalid SNP report signature")),

    CERTIFICATE_SIGNATURE_INVALID("amd.certificate_signature_invalid", listOf("invalid AMD signature", "invalid RSA signature")),
    ;

    public companion object {
        @JvmStatic
        public fun of(message: String): RejectionCode? =
            entries.firstOrNull { code -> code.messages.any { message == it || message.startsWith("$it: ") } }
    }
}
