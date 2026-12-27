// android leads (#137, 2026-12-19): the hardware checks are near.ai's own code. iOS port pending (1.2.2).
//
// near.ai's two verifier modules, `dcap.wasm` (Intel TDX quotes; Phala's dcap-qvl as near.ai builds it) and `snp-tdx-verifier.wasm`
// (AMD SEV-SNP reports and dstack deployments), byte for byte what near.ai's SDKs ship, run in V8 in Android's JavaScript sandbox
// (Jetpack JavaScriptEngine, WebView's isolated process; the maintainer's call 2026-12-20, docs/JSENGINE_VERIFIER_DESIGN.md) through the
// vendored SDK's engine and verifiers (vendor/nearai-inference-sdk-mobile, built by :nearai-verifier and :nearai-verifier-android).
// AppState installs the engine ([NearSdkVerifiers.engine]). Since 2026-12-22 the quote and report checks themselves are the shared SDK's
// (NearSdk.kt); here stay the engine, and the calls teemoon makes on a module directly (prepare, verify_deployment). What stays teemoon's: the protocol
// (TLS key binding, E2EE, ephemeral model keys, receipts) and the policy checks after the SDK's answer: the TCB allow-list below, the
// report's own policy and firmware floor (SnpReport.parse), the launch recomputation and KMS key provider (SnpLaunch.verify), the
// compose and boot-log bindings, the deployment checks.
//
// The glue between SDK calls is trust-path code. verify_deployment trusts the claims it is handed, so a genuine report's claims paired
// with another attestation is the failure ruled out here, explicitly, at every hand-off:
//  - attestation → report: the report handed to `verify_snp_report` is the one `prepare` read from the attestation as served, byte for
//    byte what teemoon parsed from it, certificates included ([NearSdkSnp.report]). Until near.ai's module of 2026-12-21 the module took
//    the attestation itself; it takes the report now, so this step is the host's.
//  - report → fetch: the AMD collateral teemoon fetches must be the collateral near.ai's module names for that report
//    (`snp_collateral_paths`, [NearSdkAmd]); a disagreement fails the report.
//  - verify_snp_report → teemoon's reading: the claims must be the report_data, HOST_DATA and MEASUREMENT teemoon parsed from the same
//    attestation bytes ([NearSdkSnp.proof]); the policy checks read those parsed fields, so they read verified bytes.
//  - verify_snp_report → verify_deployment: the claims travel only inside a [SnpProof] that names the attestation they came from, and it
//    refuses any other ([NearSdkSnpProof.deployment]); checkSnp also refuses a proof for another entry's report before asking.
//  - dcap verify → teemoon's reading: the verified report's report_data, MRCONFIGID and RTMR3 must be what teemoon's parser reads from
//    the same quote bytes ([DcapVerifier]); the compose commitment and the RTMR3 replay read the parser's fields.
// Fail closed: a module that does not load or does not match its pin, a deadline, a trap, an unreadable reply, any refusal: not verified.
// Two kinds of "not verified" (round 2): a refusal is evidence about the enclave; a local fault ([NearSdkVerifiers.isLocalFault]: the
// verifier could not run here) is not, and is said as a fault on this phone. Both block. A local fault never discards Intel collateral.
package ai.teemoon.confidential

import ai.teemoon.nearai.verifier.DcapVerifier as SdkDcapVerifier
import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.HardwareClaims
import ai.teemoon.nearai.verifier.SnpReport as SdkSnpReport
import ai.teemoon.nearai.verifier.SnpTdxVerifier
import ai.teemoon.nearai.verifier.VerifierEngine
import ai.teemoon.nearai.verifier.VerifierException
import ai.teemoon.nearai.verifier.VerifierLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

/**
 * What a failed call on a module says. Both block; neither is a pass. EVIDENCE: about the enclave. LOCAL_FAULT: the verifier could not
 * run on this phone. The SDK's own calls carry their errors as codes, read by [NearSdk.outcome].
 */
enum class SdkFailure { EVIDENCE, LOCAL_FAULT }

/**
 * near.ai's two pinned modules, run by the SDK's engine ([engine]). A verifier is a cheap handle on it, so one is made per use, with
 * [VerifierLimits.MOBILE]: the SDK's defaults with a 15 s deadline, for a call a user waits on (the engine runs one
 * module call at a time, so a stuck one holds the next chat's). An engine that cannot run here is the SDK's
 * [VerifierException.EngineUnavailable] or [VerifierException.Unavailable], thrown to that caller and tried again at the next use: nothing negative is kept.
 */
object NearSdkVerifiers {
    /** Every call's bounds: the SDK's mobile limits (15 s). */
    val LIMITS: VerifierLimits = VerifierLimits.MOBILE

    /**
     * What runs the modules: set once, by AppState, to the SDK's Jetpack JavaScriptEngine engine (and by the JVM tests to the same
     * engine over node). Unset is [VerifierException.Unavailable] ("no engine") on every call: a test or a wiring mistake fails
     * closed, as a local fault that blocks, never as a pass.
     */
    @Volatile
    private var installed: VerifierEngine? = null

    /**
     * Set once (security review of #137, round 3): what computes the verdict is not swapped after it is installed, nor cleared.
     * Setting the same engine again is allowed; another one, or null, throws IllegalStateException.
     */
    var engine: VerifierEngine?
        get() = installed
        set(value) = synchronized(this) {
            val current = installed
            check(value != null && (current == null || current === value)) { "the verifier engine is set once" }
            installed = value
        }

    /** Tests only: puts [replacement] in (or clears it) whatever is installed, and returns what was. */
    @JvmSynthetic
    internal fun replaceEngineForTest(replacement: VerifierEngine?): VerifierEngine? = synchronized(this) { installed.also { installed = replacement } }

    private fun current(): VerifierEngine = engine ?: throw VerifierException.Unavailable("no engine")

    fun snpTdx(): SnpTdxVerifier = SnpTdxVerifier(current(), LIMITS)
    fun dcap(): SdkDcapVerifier = SdkDcapVerifier(current(), LIMITS)

    /**
     * Prepares the engine ahead of the first verify when a near.ai setup becomes active ([ConfidentialSession.Services.warmVerifiers]),
     * beside the attestation fetch (design #137 §4): connecting the JavaScript sandbox (about 484 ms once per process on a Pixel 10
     * Pro), then per module an isolate, the pinned glue, the wasm probe, the pinned module and its self-test. Not at launch: users
     * who never pick a near.ai model do not pay for it or hold a sandbox process.
     *
     * It verifies nothing and decides nothing: [VerifierEngine.warmUp] returns nothing and keeps no failure, so the verify that follows a
     * failed warm-up does the same steps itself and fails closed there (a local fault), exactly as without it.
     *
     * Once per process; a warm-up that failed may be tried again by the next near.ai setup. Returns whether this call started one.
     */
    fun warmUp(): Boolean = warmUp { current().warmUp() }

    internal fun warmUp(load: () -> Unit): Boolean {
        if (!warming.compareAndSet(false, true)) return false
        val thread = Thread({
            // a failure is the verify's to report (it runs the same steps and fails closed); here it only means the warm-up may run again
            try { load() } catch (e: Throwable) { warming.set(false) }
        }, "nearai-verifier-warmup")
        thread.isDaemon = true
        // An ordinary thread's priority: behind the launch's frames still (the UI thread runs above it), but not last. The engine's own threads
        // inherit it, they build while they hold the engine's one lock, and every verify of a first check waits for that lock: at the lowest
        // priority a busy launch starved the build the check was waiting for (2026-12-23)
        thread.priority = Thread.NORM_PRIORITY
        thread.start()
        return true
    }

    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)

    /** For tests: as if no warm-up had run in this process. */
    internal fun resetWarmUp() = warming.set(false)

    /**
     * The engine cannot run on this phone at all (design #137 §11): no WebView, no JavaScript sandbox, a WebView too old, or a V8 that
     * runs no WebAssembly (a JIT turned off). Permanent for the phone, about the phone and not about Intel or AMD: the session says so
     * under its own line ([DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE]). A self-test mismatch, an asset off its pin or any other
     * fault is a plain local fault, with today's per-vendor lines. Either way it blocks, with no send-anyway.
     */
    fun engineUnavailable(e: Throwable): Boolean = e is VerifierException.EngineUnavailable && when (e.reason) {
        EngineUnavailableReason.NO_SANDBOX, EngineUnavailableReason.WASM_UNSUPPORTED -> true
        EngineUnavailableReason.SELF_TEST_FAILED, EngineUnavailableReason.ASSET_HASH_MISMATCH -> false
    }

    /**
     * A blocking SDK call that a cancelled verification stops: the coroutine's cancel interrupts the calling thread, and the SDK stops
     * the module and gives the thread back at once ([VerifierException.Cancelled]). So a verification nobody waits for any more does
     * not hold the engine for the next chat. A cancel is never a pass: it is a local fault, and the
     * cancelled caller's result is dropped with it.
     *
     * On [Dispatchers.IO], as the SDK's own calls: the engine runs one call at a time and is started once, so a call can wait seconds for its
     * turn. On the caller's thread, one of Dispatchers.Default's few, four AMD reports waiting here stopped every other part of a first check
     * on a phone with four processors, NVIDIA's and Intel's requests included (2026-12-23).
     */
    suspend fun <T> interruptible(block: () -> T): T = try { runInterruptible(Dispatchers.IO) { block() } } catch (e: VerifierException.Cancelled) {
        // a cancel of this coroutine is the coroutine's: rethrown as CancellationException, so structured cancellation still works
        // (the caller's catch rethrows it, and nothing it returned is read). An interrupt nobody asked for stays a local fault.
        currentCoroutineContext().ensureActive()
        throw e
    }

    /**
     * What a failed call says. LOCAL_FAULT: the verifier could not run on this phone (it could not load or did not link, its pin was
     * refused, the call was cancelled, ran out of time or memory, trapped, or its reply broke the calling convention): not evidence,
     * blocks under its own line, and keeps Intel's collateral. EVIDENCE: the module refused what it was handed, a host-side check
     * failed, or teemoon's own glue refused it. The module's rejection codes are NOT read here (round 4, L4): they name refusals of
     * `verify_snp_report` alone, matched from the message text, so a `prepare` or verify_deployment refusal whose words happened to
     * match one must not be relabelled. That one call is the SDK's ([NearSdkAmd.refused] reads its code).
     */
    fun classify(e: Throwable): SdkFailure = when (e) {
        // every SDK exception decided one by one, exhaustively (security review of #137, 2026-12-19): a new one from a re-vendored SDK
        // must be decided here before it compiles. Until then anything not listed fell to EVIDENCE.
        is VerifierException -> when (e) {
            // CalledOnMainThread: a call on the main thread that would have had to start the engine, refused by the engine: teemoon's own
            // mistake (every check runs off the main thread), nothing was looked at
            is VerifierException.EngineUnavailable, is VerifierException.CalledOnMainThread,
            is VerifierException.Unavailable, is VerifierException.Cancelled, is VerifierException.DeadlineExceeded,
            is VerifierException.MemoryLimitExceeded, is VerifierException.Trap, is VerifierException.InvalidOutput,
            is VerifierException.ModuleHashMismatch, is VerifierException.UnexpectedImports, is VerifierException.OutputTooLarge -> SdkFailure.LOCAL_FAULT
            // The request was refused before any module ran. InputTooLarge: the request (an attestation with the collateral teemoon put
            // beside it) is over the phone's limit (VerifierLimits.MOBILE, 4 MiB); InvalidInput: the collateral teemoon assembled is not
            // one JSON object. Neither says anything about the enclave: the verifier could not be asked, a fault here.
            is VerifierException.InputTooLarge, is VerifierException.InvalidInput -> SdkFailure.LOCAL_FAULT
            // the module refused what it was handed, or upstream's host-side check of its answer failed: evidence
            is VerifierException.Rejected, is VerifierException.Check -> SdkFailure.EVIDENCE
        }
        // teemoon's own glue refusing the SDK's answer (the claims not the report teemoon parsed, a proof for another attestation): evidence
        else -> SdkFailure.EVIDENCE
    }

    /**
     * An Intel quote refused because a revocation list in the collateral this phone fetched was outside its window: dcap-qvl's
     * `CrlExpired { time: ..., next_update: ... }`, alone or after "Failed to verify certificate chain: " (measured on dcap.wasm,
     * 2026-12-19). Revocation couldn't be checked (security review of #137, 2026-12-19): [DcapOutcome.RevocationUnchecked], as AMD's.
     */
    fun intelCrlExpired(e: Throwable): Boolean =
        e is VerifierException.Rejected && Regex("""(^|: )CrlExpired \{""").containsMatchIn(e.message)

    fun isLocalFault(e: Throwable): Boolean = classify(e) == SdkFailure.LOCAL_FAULT

}

/**
 * What near.ai's `verify_snp_report` established about ONE attestation: its claims, which only the SDK can make, bound to the
 * attestation they were verified from. The only thing a caller can do with them is ask for that attestation's deployment.
 */
interface SnpProof {
    /** The dstack attestation, hex as served, the claims came from. */
    val attestationHex: String

    /** `verify_deployment` for [attestationHex] and [appCompose] on these claims. Throws when [attestationHex] is another attestation, or the SDK refuses. */
    fun deployment(attestationHex: String, appCompose: String): SnpDeployment
}

/** What `verify_deployment` measured for an SEV-SNP guest; all hex. near.ai's module gives no OS image hash for SNP (null). */
class SnpDeployment(val composeHash: String, val launchMeasurement: String, val osImageHash: String?)

/**
 * A proof whose `verify_deployment` for one compose was already asked, interruptibly, in the fetch's suspend path (round 4, L3:
 * [withDeployment]); checkSnp, which is not a suspend function, reads that answer. Asked about anything else, it asks [inner].
 */
internal class AskedSnpProof(private val inner: SnpProof, private val compose: String, private val answer: Result<SnpDeployment>) : SnpProof {
    override val attestationHex: String get() = inner.attestationHex
    override fun deployment(attestationHex: String, appCompose: String): SnpDeployment =
        if (attestationHex == inner.attestationHex && appCompose == compose) answer.getOrThrow() else inner.deployment(attestationHex, appCompose)
}

/**
 * A verified answer with its `verify_deployment` for [compose] asked now, through [NearSdkVerifiers.interruptible]: a cancelled fetch
 * stops it and frees the one verification worker, as it does every other SDK call. A refusal or a fault is kept and rethrown when
 * checkSnp asks; a cancel is rethrown now. Anything else (no compose, not verified) is returned as it is.
 */
suspend fun SnpAuth.withDeployment(compose: String?): SnpAuth {
    if (this !is SnpAuth.Verified || compose == null) return this
    val answer = try { Result.success(NearSdkVerifiers.interruptible { proof.deployment(proof.attestationHex, compose) }) }
        catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
    return SnpAuth.Verified(AskedSnpProof(proof, compose, answer))
}

/** The production [SnpProof]: built only by [NearSdkSnp.proof], from claims `verify_snp_report` returned for [attestationHex]. */
internal class NearSdkSnpProof(override val attestationHex: String, private val claims: HardwareClaims) : SnpProof {
    override fun deployment(attestationHex: String, appCompose: String): SnpDeployment {
        // the pairing rule: these claims are this attestation's, and verify_deployment is never handed them with another
        if (attestationHex != this.attestationHex) throw SnpException(NearSdkSnp.MISPAIRED)
        val m = NearSdkVerifiers.snpTdx().verifyDeployment(attestationHex, appCompose, claims)
        return SnpDeployment(
            m.composeHash?.lowercase() ?: throw SnpException("near.ai's verifier measured no compose hash"),
            m.snpLaunchMeasurement?.lowercase() ?: throw SnpException("near.ai's verifier measured no sev-snp launch"),
            m.osImageHash?.lowercase())
    }

    override fun equals(other: Any?) = other is NearSdkSnpProof && other.attestationHex == attestationHex && other.claims == claims
    override fun hashCode() = attestationHex.hashCode()
}

object NearSdkSnp {
    /** A proof asked about an attestation it was not verified from. */
    const val MISPAIRED = "near.ai's claims belong to another attestation"
    /** The SDK's claims are not the report teemoon parsed from the same attestation. */
    const val CLAIMS_DIFFER = "near.ai's verifier and teemoon read different reports"

    /**
     * The report near.ai's module reads (`prepare`) from [evidence]'s attestation as served, held to the bytes teemoon parsed from the
     * same attestation: the report by its hash, the attached certificates one by one. This is what `verify_snp_report` is handed, so its
     * claims are about these bytes. Throws the module's refusal, or [SnpException] with [CLAIMS_DIFFER].
     */
    fun report(evidence: SnpEvidence): SdkSnpReport {
        val report = NearSdkVerifiers.snpTdx().prepare(evidence.attestationHex).snpReport ?: throw SnpException(CLAIMS_DIFFER)
        val chain = report.certChain
        if (!java.security.MessageDigest.isEqual(sha256(report.report), sha256(evidence.reportBytes)) || chain.size != evidence.certChain.size ||
            chain.indices.any { !chain[it].contentEquals(evidence.certChain[it]) }) throw SnpException(CLAIMS_DIFFER)
        return report
    }

    /**
     * What `verify_snp_report` claimed of [report]`(evidence)`, held to what teemoon parsed from the same attestation: report_data, HOST_DATA
     * and MEASUREMENT. The module's claims carry no report hash of their own, so these three fields are held to the parsed bytes, and those
     * bytes to the attestation, read again here by teemoon's decoder (round 2, L5). Throws [SnpException] with [CLAIMS_DIFFER].
     */
    fun proof(evidence: SnpEvidence, claims: HardwareClaims): SnpProof {
        val served = try { SnpEvidence.decode(evidence.attestationHex) } catch (e: SnpException) { throw SnpException(CLAIMS_DIFFER) }
        if (!java.security.MessageDigest.isEqual(sha256(served.reportBytes), sha256(evidence.reportBytes))) throw SnpException(CLAIMS_DIFFER)
        val report = evidence.report
        if (claims.kind != "sev-snp" || claims.reportData.lowercase() != report.reportData.toHex() ||
            claims.hostData?.lowercase() != report.hostData.toHex() || claims.measurement?.lowercase() != report.measurement.toHex())
            throw SnpException(CLAIMS_DIFFER)
        return NearSdkSnpProof(evidence.attestationHex, claims)
    }

    private fun sha256(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b)
}
