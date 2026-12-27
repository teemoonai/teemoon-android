// android leads (docs/SDK_ADOPTION.md, section 15.4, 2026-12-24); iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.nearai.AmdCpuVerifier
import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.CpuVerifiers
import ai.teemoon.nearai.IntelCpuVerifier
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.VerifiedAttestation
import ai.teemoon.nearai.VerifierFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What Intel's or AMD's hardware signed in ONE report, in bytes, as near.ai's own CPU verifier read it: seen as the SDK asks for it ([watching]), since its result
 * does not say. teemoon holds its own reading of the report to these ([NearReports]). The one that is there is the kind of hardware; exactly one is, or the report is refused.
 */
internal class SeenHardware(@Volatile var tdx: Tdx? = null, @Volatile var snp: Snp? = null) {
    /** Intel's or AMD's documents that stood in for this report's check, by address. */
    val stoodIn: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    class Tdx(val reportData: ByteArray, val mrConfigId: ByteArray, val rtmr3: ByteArray)
    class Snp(val reportData: ByteArray, val hostData: ByteArray, val measurement: ByteArray)
}

/** A report whose every check of the SDK's passed, and what its hardware signed. */
internal class VerifiedReport(val attestation: VerifiedAttestation, val hardware: SeenHardware)

/**
 * The SDK's default CPU verifiers, each asked once for what the SDK asks and its answer handed back unchanged; what they said of [report]'s own evidence stays in
 * [seen]. One verification asks Intel twice when there is a compose manager's quote, at the same time and in no order: only the report's own quote is kept.
 *
 * The kept documents are checked here, around the CPU's verifier alone ([KeptDocuments.checked]). Never around the whole report: its deployment is refused in the words of
 * a refused quote, so a changed Compose file would empty the files, and good documents would stay unwritten.
 */
internal fun watching(report: AttestationReport, environment: SdkEnvironment, seen: SeenHardware, log: (String) -> Unit = {}): CpuVerifiers {
    suspend fun <T> kept(urls: Set<String>, verify: suspend (SdkEnvironment) -> T): T =
        orCouldntCheck { environment.keptDocuments(urls, log, verify).also { seen.stoodIn += it.stoodIn }.value }
    // evidence that names no document has none to keep: the SDK's own reading refuses it
    fun intels(quote: String) = runCatching { QuoteParser.parseHex(quote).let(PckCertInfo::from)?.let(KeptDocuments::intels) }.getOrNull().orEmpty()
    fun amds() = KeptDocuments.amds(report)
    fun digits(quote: String) = quote.removePrefix("0x").removePrefix("0X")
    return CpuVerifiers(
        IntelCpuVerifier { quote -> kept(intels(quote)) { IntelCpuVerifier.default(environment = it)(quote) }.also { if (digits(quote).equals(digits(report.intelQuote), ignoreCase = true)) seen.tdx = SeenHardware.Tdx(it.reportData, it.mrConfigId, it.rtmr3) } },
        AmdCpuVerifier { r -> kept(amds()) { AmdCpuVerifier.default(environment = it)(r) }.also { seen.snp = SeenHardware.Snp(it.reportData, it.hostData, it.measurement) } })
}

/**
 * The SDK reads whatever a verifier of the caller's throws, but for its own errors, as the evidence refused (S/Verifiers.kt, `cpu`): a call that something other than this check
 * ended, or one that broke, would block as a failure of the enclave. Neither looked at anything: couldn't check.
 */
internal suspend fun <T> orCouldntCheck(ask: suspend () -> T): T = try { ask() } catch (e: NearAIException) { throw e } catch (e: Exception) {
    if (e is CancellationException) currentCoroutineContext().ensureActive()   // this check's own cancel is a cancel
    throw NearAIException.verifierFailure(VerifierFailure.UNAVAILABLE, e)
}
