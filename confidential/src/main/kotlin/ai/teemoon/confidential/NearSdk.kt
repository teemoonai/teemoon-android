// android leads (docs/SDK_ADOPTION.md, step 3, 2026-12-22); iOS port pending (1.2.2).
//
// The one adapter between teemoon and near.ai's shared SDK (ai.near.inference, vendor/nearai-inference-sdk-mobile, built by
// :nearai-sdk). Beside NearSdkVerifiers.kt (the engine and the calls on the verifier modules themselves, gone in step 5) it is the only
// file of this module that names the SDK: it builds the environment the SDK runs in, and it turns every error the SDK can throw into
// one of the outcomes teemoon's gate already knows ([outcome]). The session, the gate, the asks and the copy know nothing of the SDK.
package ai.teemoon.confidential

import ai.near.inference.AmdCpuVerifier
import ai.near.inference.ErrorCode
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.IntelCpuVerifier
import ai.near.inference.NearAIException
import ai.near.inference.SdkClock
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigstoreRootUpdates
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import ai.near.inference.okhttp.OkHttpTransport
import ai.near.inference.verifier.EngineUnavailableReason
import ai.near.inference.verifier.RejectionCode
import ai.near.inference.verifier.TcbPolicy
import ai.near.inference.verifier.TcbStatus
import ai.near.inference.verifier.VerifierException
import ai.teemoon.providers.TeemoonHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import java.io.File
import java.net.SocketTimeoutException
import kotlin.time.Duration.Companion.seconds
import ai.near.inference.NvidiaGpuVerifier
import ai.near.inference.SdkClockApi

object NearSdk {
    /**
     * The TCB statuses teemoon accepts for an Intel TDX quote: UpToDate and OutOfDate (DcapTcbStatus.isAccepted), passed on every call.
     * Narrower than the SDK's default, which also accepts TDRelaunchAdvised: nothing may get weaker in the move. An SEV-SNP report
     * counts as UpToDate (upstream go/model_hardware.go), which this accepts.
     */
    val APP_TCB = TcbPolicy(listOf(TcbStatus.UP_TO_DATE, TcbStatus.OUT_OF_DATE))

    /** Where Intel's and AMD's documents are kept across launches ([KeptFiles]), under noBackupFilesDir: public, signed data only. */
    const val KEPT_DIRECTORY = "nearai-kept-documents"

    /**
     * What earlier versions kept in noBackupFilesDir and nothing reads any more: 1.2.1's documents of Intel's, NVIDIA's keys and AMD's certificates, and
     * the folder of the SDK's own store, which builds before 2026-12-24 wrote in another form.
     */
    val RETIRED_FILES = listOf("intel-pcs-collateral.json", "nvidia-nras-jwks.json", "amd-kds", "nearai-sdk-collateral")

    /** Deletes [RETIRED_FILES], once a launch, off the main thread. Best effort: a leftover is never read. */
    fun dropRetired(noBackup: File) { RETIRED_FILES.forEach { File(noBackup, it).deleteRecursively(); File(noBackup, "$it.tmp").delete() } }

    /** The last near.ai provider is gone: what was kept for its checks goes too (iOS ProviderStore.removeProvider). */
    fun clearKept(noBackup: File) {
        File(noBackup, KEPT_DIRECTORY).deleteRecursively(); dropRetired(noBackup)
        File(noBackup, CurrentSigstoreKeys.FILE).delete(); File(noBackup, CurrentSigstoreKeys.FILE + ".tmp").delete()
    }

    /** teemoon's own HTTP client under the SDK's transport: its interceptors, dispatcher and DNS; no redirect, no cookie, no cache; the tests' no-live-host guard sits there too. */
    fun transport(): HttpTransport = OkHttpTransport(TeemoonHttp.builder().build())

    /** What the SDK runs in, for the next check: [transport], and the engine AppState installed, read at every check (none installed fails closed there). */
    fun environment(transport: HttpTransport, sigstore: SigstoreRootUpdates? = null): () -> SdkEnvironment =
        { SdkEnvironment(transport = transport, verifierLimits = NearSdkVerifiers.LIMITS, verifierEngine = NearSdkVerifiers.engine, sigstoreRootUpdates = sigstore) }

    /** Which call of the SDK failed: the same code can mean different things to the gate. */
    enum class Leg {
        /** `fetchGatewayAttestation` and `verifyGatewayAttestation`. */
        GATEWAY,
        /** `fetchModelAttestations` and `verifyModelAttestation`: the key's own report among them. */
        LISTED,
        /** One quote or report checked by itself (`IntelCpuVerifier`, `AmdCpuVerifier`): the direct node's legs. */
        HARDWARE,
        /** teemoon's own call of `NvidiaGpuVerifier`. */
        NVIDIA,
        /** A message on its way and its reply's stream, and the fetch of its signature ([NearWire.io]). The signature itself never gates ([TEESignatureVerifier]). */
        SEND,
    }

    /** What the gate does with a failure. No value lets a send through by itself; SOFT asks. */
    enum class Outcome {
        /** Evidence: blocks, no "send anyway". */
        HARD,
        /** It couldn't be checked: blocks, said as that, retry offered, no "send anyway". */
        CANT,
        /** It couldn't be checked, an outage: the send asks, and "send anyway" goes out sealed. */
        SOFT,
        /** near.ai gave no report: the failed fetch's own rules (retry, then the ask as today). */
        FETCH,
        /** near.ai rejected the key: nothing sends, the ask is fix key or don't send. */
        KEY,
        /** The gateway's certificate is not the attested one, before a byte was written: today's refused pin (refetch, never a hard flag). */
        PIN_REFUSED,
        /** The turn ends and its text stays. */
        TURN,
    }

    /**
     * What [e] means on [leg] (docs/SDK_ADOPTION.md section 6.1). Total: a code this build does not know, or one that has no business on
     * the leg, is [unknown]: it never sends. A cancellation is not an error and never comes here: rethrow it.
     */
    fun outcome(e: NearAIException, leg: Leg): Outcome = when (leg) {
        Leg.GATEWAY, Leg.LISTED, Leg.HARDWARE -> attested(e, leg)
        Leg.NVIDIA -> nvidia(e)
        Leg.SEND -> sent(e)
    } ?: unknown(leg)

    /** The outcome of everything the table does not name, a code added upstream included. */
    fun unknown(leg: Leg): Outcome = when (leg) {
        Leg.GATEWAY, Leg.LISTED, Leg.HARDWARE, Leg.NVIDIA -> Outcome.CANT
        Leg.SEND -> Outcome.TURN
    }

    private fun attested(e: NearAIException, leg: Leg): Outcome? = when (e.code) {
        ErrorCode.API_HTTP_STATUS -> if (leg == Leg.HARDWARE) null else if (leg == Leg.LISTED && status(e) in setOf(401, 403)) Outcome.KEY else Outcome.FETCH
        ErrorCode.API_TRANSPORT_FAILED, ErrorCode.API_INVALID_JSON, ErrorCode.API_BODY_TOO_LARGE -> if (leg == Leg.HARDWARE) null else Outcome.FETCH
        ErrorCode.BINDING_SPKI_FINGERPRINT_REQUIRED -> Outcome.CANT
        ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, ErrorCode.BINDING_NONCE_MISMATCH, ErrorCode.BINDING_REPORT_DATA_MISMATCH,
        ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH, ErrorCode.BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH,
        ErrorCode.BINDING_COMPOSE_MANAGER_BOOT_MISMATCH -> Outcome.HARD
        ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE -> collateral(e, leg)
        ErrorCode.QUOTE_VERIFICATION_FAILED -> if (couldntRun(e) || revocationUnchecked(e)) Outcome.CANT else Outcome.HARD
        ErrorCode.QUOTE_INVALID_RESULT, ErrorCode.QUOTE_UNSUPPORTED_REPORT_TYPE,
        ErrorCode.POLICY_DEBUG_ENABLED, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED,
        ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, ErrorCode.MEASUREMENT_RTMR3_MISMATCH -> Outcome.HARD
        ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID, ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED -> if (leg == Leg.LISTED) Outcome.HARD else null
        ErrorCode.VERIFIER_ENGINE_UNAVAILABLE -> Outcome.CANT
        else -> null
    }

    /**
     * Collateral that couldn't be had. AMD: a report carries no certificate, so nothing in it is authenticated: blocks, on every leg.
     * Intel: an outage is soft for a quote checked by itself, the direct node's; the gateway's and a listed report's block, with retry
     * ([INTEL_UNREACHABLE_BLOCKS]). What is no outage stays what the kit says it is (sendgate.json `pcsStatus`): Intel
     * answering 404, 400 or 422 on a request built from the quote's own fields (the TCB info by FMSPC, the PCK CRL by CA), and a quote
     * whose fields name no request at all, are evidence about the quote. An answer too long to use was never an outage either.
     */
    // Q1, open: Intel out of reach and nothing kept blocks here, with retry. To keep asking instead, as 1.2.1 did, empty this set.
    private val INTEL_UNREACHABLE_BLOCKS = setOf(Leg.GATEWAY, Leg.LISTED)

    private fun collateral(e: NearAIException, leg: Leg): Outcome {
        if (e.details["service"] != "intel_pcs") return Outcome.CANT
        val reason = e.details["reason"]; val piece = e.details["collateral"]
        return when {
            reason == "http_status" && status(e) in setOf(404, 400, 422) && piece in setOf("tcb_info", "pck_crl") -> Outcome.HARD
            reason == "invalid" && piece == null -> Outcome.HARD
            reason == "body_too_large" -> Outcome.CANT
            leg in INTEL_UNREACHABLE_BLOCKS -> Outcome.CANT
            else -> Outcome.SOFT
        }
    }

    private fun nvidia(e: NearAIException): Outcome? = when (e.code) {
        ErrorCode.API_TRANSPORT_FAILED, ErrorCode.API_INVALID_JSON, ErrorCode.API_BODY_TOO_LARGE, ErrorCode.GPU_NRAS_REQUEST_FAILED -> Outcome.SOFT
        ErrorCode.API_INVALID_RESPONSE, ErrorCode.GPU_NRAS_RESPONSE_INVALID, ErrorCode.GPU_ATTESTATION_REJECTED -> Outcome.HARD
        // K5: the token's times against this phone's clock, outside the leeway too: it couldn't be checked, and it blocks as today
        ErrorCode.GPU_JWT_VERIFICATION_FAILED -> if (unknownNvidiaKey(e)) Outcome.SOFT else if (e.details["reason"] in setOf("not_yet_valid", "expired")) Outcome.CANT else Outcome.HARD
        else -> null
    }

    /**
     * The token names a key that is not in NVIDIA's set, asked for again: NVIDIA's keys are being changed, an outage (sendgate.json
     * nrasTlsCases `signing-key-unknown-after-refetch`). The SDK gives the same reason to a token that names no key at all, which NVIDIA's never is: that one is
     * evidence (`token-unrecognised`) and blocks. Its detail `kid` tells them apart, `unknown` and `absent`; any other word, or none, blocks.
     */
    fun unknownNvidiaKey(e: NearAIException): Boolean = e.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED && e.details["reason"] == "key_not_found" && e.details["kid"] == "unknown"

    /** A refused pin wrote no byte; every other failure ends the turn, and never sends it again. An HTTP status is an answer here, not a failure. */
    private fun sent(e: NearAIException): Outcome? = if (e.code == ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) Outcome.PIN_REFUSED else null

    private fun status(e: NearAIException): Int? = (e.details["status"] as? Number)?.toInt()

    /**
     * near.ai's verifier could not run to a verdict on this phone: nothing was decided about the evidence. The SDK says so itself but for
     * one case it counts as a refusal: a request that was not in a shape to hand to the module ([VerifierException.InvalidInput]), which
     * is teemoon's or the SDK's assembly, never the enclave's.
     */
    fun couldntRun(e: NearAIException): Boolean = e.code == ErrorCode.VERIFIER_ENGINE_UNAVAILABLE ||
        (e.code == ErrorCode.QUOTE_VERIFICATION_FAILED && (e.details[NearAIException.VERIFIER_DETAIL_KEY] != null || e.cause is VerifierException.InvalidInput))

    /** The engine cannot run on this phone at all ([NearSdkVerifiers.engineUnavailable]): the phone's own line. */
    fun engineUnavailable(e: NearAIException): Boolean = e.code == ErrorCode.VERIFIER_ENGINE_UNAVAILABLE &&
        when (e.engineUnavailableReason) {
            EngineUnavailableReason.NO_SANDBOX, EngineUnavailableReason.WASM_UNSUPPORTED -> true
            EngineUnavailableReason.SELF_TEST_FAILED, EngineUnavailableReason.ASSET_HASH_MISMATCH, null -> false
        }

    /**
     * A revocation list outside its window, AMD's or Intel's: revocation couldn't be checked (this phone's clock, or a stale list served),
     * which says nothing against the enclave and is no pass.
     */
    fun revocationUnchecked(e: NearAIException): Boolean = e.code == ErrorCode.QUOTE_VERIFICATION_FAILED &&
        (e.rejectionCode == RejectionCode.CRL_OUTSIDE_VALIDITY || (e.cause?.let(NearSdkVerifiers::intelCrlExpired) == true))
}

/**
 * near.ai's SDK for one process, over one environment: the reports ([reports]), the direct node's hardware checks ([tdx], [amd]) and NVIDIA
 * ([nvidia]). AppState makes one ([at]); a test makes one over scripted answers.
 */
@OptIn(SdkClockApi::class)
class NearSdkHardware(environment: () -> SdkEnvironment, private val log: (String) -> Unit = {}, bootClockMs: () -> Long = { System.nanoTime() / 1_000_000 },
                      /** Where Intel's and AMD's documents are kept between launches ([KeptDocuments]). */ shelf: KeptDocuments.Shelf = KeptInMemory(),
                      /** For the app's own check of build proofs. */ val sigstoreKeys: SigstoreKeys = SigstoreKeys.BuiltIn) {
    // on the clock that counts the phone's sleep, as the record's and the gateway's hour are: on System.nanoTime, which stands still then, a
    // check after hours of sleep got the earlier check's documents as if Intel and AMD had just answered (security review, 2026-12-23)
    private val askedOnce = AskedOnce(TimedTransport(environment().transport), nowMs = bootClockMs)
    /** The documents kept between launches, over the one answer that everyone who asks at a time shares. On the environment's wall clock: a document's hour is the hour its dates are read at. */
    internal val kept = KeptDocuments(askedOnce, shelf, now = { environment().clock.now() }, forgetShared = askedOnce::forget, clockMs = bootClockMs)
    private var given: Pair<SdkEnvironment, SdkEnvironment>? = null
    internal val environment: () -> SdkEnvironment = { environment().let { now -> synchronized(kept) { given?.takeIf { it.first === now }?.second ?: now.over(kept).also { given = now to it } } } }
    /** What the SDK last said of each check, for the trust page alone. */
    val failures = NearFailureLog()
    val tdx: TdxQuoteCheck = NearSdkTdx(this.environment, askedOnce::forget, log, failures)
    val amd: SnpHardwareCheck = NearSdkAmd(this.environment, askedOnce::forget, log, failures)
    val nvidia: NearSdkNvidia by lazy { NearSdkNvidia(this.environment(), log, failures) }
    /**
     * NVIDIA's public keys asked for as a check starts, so that its connection stands when near.ai's list lands and the evidence can leave at
     * once: setting one up took 0.5 s on a good network and 5 s where a packet was lost (2026-12-24). Every check needs them. Nothing of the
     * check is in the request, and nothing is decided from the answer here: the first check of a verdict takes it as its own.
     */
    fun nvidiaAhead() = askedOnce.ahead(TransportRequest("GET", NvidiaGpuVerifier.DEFAULT_JWKS_URL, HttpHeaders.of("Content-Type" to "application/json"), timeout = NVIDIA_WAIT))
    val reports: NearReports = NearReports(this.environment, askedOnce::forget, log, bootClockMs = bootClockMs, failures = failures)

    companion object {
        /** On the phone: the documents' folder and Sigstore's keys under [noBackup]. Nothing is asked here. */
        fun at(noBackup: File, log: (String) -> Unit = {}, bootClockMs: () -> Long = { System.nanoTime() / 1_000_000 }): NearSdkHardware {
            val transport = NearSdk.transport(); val keys = CurrentSigstoreKeys(File(noBackup, CurrentSigstoreKeys.FILE), transport, log)
            return NearSdkHardware(NearSdk.environment(transport, keys.updates), log, bootClockMs, KeptFiles(File(noBackup, NearSdk.KEPT_DIRECTORY)), keys)
        }

        private val NVIDIA_WAIT = 20.seconds

        /** Nothing kept across launches: what a check that nobody wired uses. */
        val inMemory: NearSdkHardware by lazy { NearSdkHardware(NearSdk.environment(NearSdk.transport())) }
    }
}

/** The same environment asking [transport]. */
@OptIn(SdkClockApi::class)
private fun SdkEnvironment.over(transport: HttpTransport) =
    if (clock === SdkClock.system) SdkEnvironment(transport, verifierLimits, verifierEngine, sigstoreRootUpdates)
    else SdkEnvironment(transport, clock, verifierLimits, verifierEngine, sigstoreRootUpdates)

/**
 * Intel's documents once per platform: the SDK keeps them per machine, by the quote's own certificate
 * chain, so the eight machines of one list would each ask Intel for the same four documents. AMD's list and chain likewise: the SDK shares
 * one download only while it runs, and the reports of a list reach it a few milliseconds apart. Here one answer to a URL serves whoever
 * asks for it at the same time and for [REUSE_MS] after, on a clock that counts the phone's sleep: the length of one check, no more. It holds bytes and decides nothing: every
 * document is verified again for every quote, a refusal is an answer too but is not kept, and a refused quote's documents are dropped
 * ([forget]).
 *
 * Still needed on the SDK of 2026-12-23, which shares Intel's documents by address too (its D66) and counts sleep: it shares a download with who
 * waits for it and a document once a quote has verified with it, and not in between. Without this a list of four AMD machines asked for AMD's
 * list and chain three times (NearSdkAmdTest.aListAsksAmdForEachThingOnceAndAllAtOnce; docs/SDK_ADOPTION.md, section 12).
 */
internal class AskedOnce(private val network: HttpTransport, private val slowMs: Long = SLOW_MS, private val serviceOf: (url: String) -> DocumentService? = DocumentService::of,
                         private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) : HttpTransport {
    /** [waiting]: who still wants the answer; read and written under the lock. */
    private class Asked(val at: Long, val answer: Deferred<TransportResponse>) { var waiting = 0 }
    private val asked = HashMap<String, Asked>()
    // a caller that leaves does not end the request for the others. The last one to leave does ([left]): until 2026-12-24 a check that was stopped, or had waited long
    // enough, left its requests running, OkHttp holds five for one host, and the next check stood in line behind them.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = network.stream(request)

    /** One GET sent before anyone needs it ([ahead]), by address. */
    private val early = HashMap<String, Asked>()

    /**
     * Sends [request], a GET, now. Whoever asks for its address within [AHEAD_MS] gets this answer, until its host has answered a POST: a verdict
     * that finds NVIDIA's keys changed asks for them again, and that must reach NVIDIA. No answer, or a refusal, and each asks itself.
     */
    fun ahead(request: TransportRequest) {
        val now = nowMs()
        synchronized(asked) {
            early.values.removeAll { now - it.at >= AHEAD_MS }
            if (request.url !in early) early[request.url] = Asked(now, scope.async { withTimeoutOrNull(request.timeout) { network.send(request) } ?: throw SocketTimeoutException(CheckTimes.host(request.url)) })
        }
    }

    private suspend fun sentAhead(request: TransportRequest): TransportResponse? {
        if (request.method != "GET") return null
        val flight = synchronized(asked) { early[request.url]?.takeIf { nowMs() - it.at < AHEAD_MS } } ?: return null
        return try { flight.answer.await().takeIf { it.status in 200..299 && it.body.size <= request.maxResponseBytes } }
            catch (e: CancellationException) { currentCoroutineContext().ensureActive(); null } catch (e: Exception) { null }
    }

    /**
     * One of Intel's documents, asked for again beside the first request when that one has had no answer for [slowMs]: the first answer counts.
     * Each request of a check sets up its own connection, and one whose packets were lost waited seconds for them while the others' stood
     * (2026-12-24: 4.5 s for one list, a check 5 s longer). AMD is asked once: it counts requests, and answers 429.
     */
    private suspend fun answered(request: TransportRequest): TransportResponse {
        if (serviceOf(request.url) != DocumentService.INTEL) return network.send(request)
        return coroutineScope {
            suspend fun once() = try { Result.success(network.send(request)) } catch (e: Exception) { currentCoroutineContext().ensureActive(); Result.failure(e) }
            val first = async { once() }
            withTimeoutOrNull(slowMs) { first.await() }?.let { return@coroutineScope it.getOrThrow() }
            val second = async { once() }
            val (answer, other) = select<Pair<Result<TransportResponse>, Deferred<Result<TransportResponse>>>> { first.onAwait { it to second }; second.onAwait { it to first } }
            // a failure of one is not the answer while the other may still come
            (if (answer.isSuccess) answer.also { other.cancel() } else other.await()).getOrThrow()
        }
    }

    override suspend fun send(request: TransportRequest): TransportResponse {
        sentAhead(request)?.let { return it }
        if (request.method == "POST") return network.send(request).also { val host = CheckTimes.host(request.url); synchronized(asked) { early.keys.removeAll { CheckTimes.host(it) == host } } }
        if (serviceOf(request.url) == null || request.method != "GET") return network.send(request)
        val now = nowMs()
        val flight = synchronized(asked) {
            asked.values.removeAll { now - it.at >= REUSE_MS }
            asked.getOrPut(request.url) { Asked(now, scope.async { withTimeoutOrNull(request.timeout * 2) { answered(request) } ?: throw SocketTimeoutException(CheckTimes.host(request.url)) }) }.also { it.waiting++ }
        }
        val answer = try { flight.answer.await() } catch (e: Throwable) { drop(request.url, flight); throw e } finally { left(request.url, flight) }
        if (answer.status !in 200..299) drop(request.url, flight)
        return answer
    }

    /** Drops what was answered. A request still on its way stays shared: its answer is new to everyone, and a second one beside it is what AMD answers 429 (2026-12-24). */
    fun forget(): Unit = synchronized(asked) { asked.values.removeAll { it.answer.isCompleted } }
    /** One who waited for [flight] has gone; when nobody waits for it any more, the request goes with them. */
    private fun left(url: String, flight: Asked) {
        val isLast = synchronized(asked) { (--flight.waiting == 0 && !flight.answer.isCompleted).also { if (it && asked[url] === flight) asked.remove(url) } }
        if (isLast) flight.answer.cancel()
    }
    private fun drop(url: String, flight: Asked) = synchronized(asked) { if (flight.answer.isCompleted && asked[url] === flight) asked.remove(url) }

    companion object {
        const val REUSE_MS = 60_000L
        /** How long an answer sent for ahead may be taken: a check's own length. */
        const val AHEAD_MS = 20_000L
        const val SLOW_MS = 2_000L
    }
}

/**
 * One Intel TDX quote through the SDK's IntelCpuVerifier: Intel's documents and near.ai's dcap.wasm, and then teemoon's own policy on what it said, since authentic is
 * not accepted: the debug bit and [NearSdk.APP_TCB] ([requireAccepted]).
 * What comes back is what the verifier read ([DcapVerifier] holds it to teemoon's own parse), or the catalogue row of the failure.
 */
internal class NearSdkTdx(private val environment: () -> SdkEnvironment, private val forget: () -> Unit, private val log: (String) -> Unit, private val failures: NearFailureLog = NearFailureLog()) : TdxQuoteCheck {
    override suspend fun check(rawQuote: ByteArray, pck: PckCertInfo): TdxAnswer {
        val failure = try {
            val said = environment().keptDocuments(KeptDocuments.intels(pck), log) { env ->
                IntelCpuVerifier.default(environment = env)(rawQuote.toHex()).also { requireAccepted(it.reportData, it.mrConfigId, it.rtmr3, it.debugEnabled, it.tcbStatus) } }.value
            failures.note(NearFailureLog.evidence(rawQuote.toHex()), emptyList(), said.advisoryIds)
            return TdxAnswer.Verified(DcapVerifiedQuote(said.tcbStatus.value, said.mrConfigId.toHex(), said.reportData.toHex(), said.rtmr3.toHex()))
        } catch (e: CancellationException) {
            // this coroutine's cancel is its own; a call stopped by anything else checked nothing here, and must not end the caller unseen
            currentCoroutineContext().ensureActive()
            return TdxAnswer.Refused(DcapOutcome.LocalFault("cancelled"))
        } catch (e: NearAIException) { quotesOwnFault(e, pck) ?: e }
        log("[dcap] $failure: ${failure.cause?.message}")
        failures.note(NearFailureLog.evidence(rawQuote.toHex()), listOf(NearFailure.of(failure, NearSdk.Leg.HARDWARE)))
        val outcome = refused(failure, rawQuote, pck.fmspc)
        // A refused set (past its nextUpdate, or corrupted) must not be served to the re-verify: it would fail the same way until relaunch
        // (iOS, row 36). A verifier that could not run here says nothing about it, nor does an outage, nor a genuine quote
        // refused for its TCB status or its debug bit.
        if (failure.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !NearSdk.couldntRun(failure)) forget()
        return TdxAnswer.Refused(outcome)
    }

    /**
     * Intel is asked for all of a quote's documents at once and the SDK names the first that failed, the PCK CRL before the TCB info.
     * teemoon read them the other way round, and a TCB info Intel answers 404, 400 or 422 for is evidence about the quote whatever else is
     * down: it must not hide behind the CRL's outage and turn a block into an ask. So then, and only then, the TCB info is asked about.
     */
    private suspend fun quotesOwnFault(e: NearAIException, pck: PckCertInfo): NearAIException? {
        if (NearSdk.outcome(e, NearSdk.Leg.HARDWARE) != NearSdk.Outcome.SOFT || e.details["collateral"] != "pck_crl") return null
        val url = "${DocumentService.INTEL_PCS}/tdx/certification/v4/tcb?fmspc=${pck.fmspc.uppercase()}"
        val env = environment()
        val status = try { env.transport.send(TransportRequest("GET", url, timeout = INTEL_WAIT)).status }
            catch (c: CancellationException) { throw c } catch (x: Exception) { return null }
        return NearAIException(e.code, e.details + mapOf("reason" to "http_status", "collateral" to "tcb_info", "status" to status), e.isRetryable, e.cause)
            .takeIf { NearSdk.outcome(it, NearSdk.Leg.HARDWARE) == NearSdk.Outcome.HARD }
    }

    companion object {
        private val INTEL_WAIT = 15.seconds

        /**
         * What a quote that Intel's documents vouch for must still be, in the SDK's order and with its codes, so that the outcome table reads them as it reads a whole
         * report's: fields of their length, no debug TD (its memory can be read from outside), and a TCB status teemoon accepts.
         */
        internal fun requireAccepted(reportData: ByteArray, mrConfigId: ByteArray, rtmr3: ByteArray, debugEnabled: Boolean, status: TcbStatus) {
            if (reportData.size != 64 || mrConfigId.size != 48 || rtmr3.size != 48) throw teemoonsRule(ErrorCode.QUOTE_INVALID_RESULT)
            if (debugEnabled) throw teemoonsRule(ErrorCode.POLICY_DEBUG_ENABLED)
            if (status !in NearSdk.APP_TCB.acceptedStatuses) throw teemoonsRule(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, mapOf("actual" to status.value))
        }

        /** The catalogue row of [e] on [leg]. Its verdict is [NearSdk.outcome]'s: soft only for SOFT (NearSdkTdxTest). */
        internal fun refused(e: NearAIException, rawQuote: ByteArray, fmspc: String, leg: NearSdk.Leg = NearSdk.Leg.HARDWARE): DcapOutcome {
            val words = e.cause?.message ?: e.message ?: e.code.value
            // the module refused the quote. Intel's list outside its window has the module's own words here: its codes name refusals of an AMD
            // report alone, matched from the text, and are not read on this path
            if (e.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !NearSdk.couldntRun(e))
                return if (e.cause?.let(NearSdkVerifiers::intelCrlExpired) == true) DcapOutcome.RevocationUnchecked(words) else DcapOutcome.VerifyFailed(words)
            return when (NearSdk.outcome(e, leg)) {
                NearSdk.Outcome.SOFT -> DcapVerifier.collateralOutcome(asCollateralError(e), fmspc)
                NearSdk.Outcome.HARD -> when (e.code) {
                    ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE -> DcapVerifier.collateralOutcome(asCollateralError(e), fmspc)
                    ErrorCode.POLICY_DEBUG_ENABLED -> DcapOutcome.DebugTD
                    // genuine and signed, at a status teemoon does not accept: reported as that status, which the gate fails and the row names.
                    // The error carries the status alone; the fields are teemoon's reading of the bytes the verifier has just passed.
                    ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED -> {
                        val status = DcapTcbStatus.fromRaw(e.details["actual"] as? String ?: "")
                        val body = runCatching { QuoteParser.parse(rawQuote) }.getOrNull()?.body
                        if (body == null || status.isAccepted) DcapOutcome.VerifyFailed(words) else DcapOutcome.Verified(status, body.mrConfigId.toHex(), body.reportData.toHex())
                    }
                    else -> DcapOutcome.VerifyFailed(words)
                }
                // the same outage on a leg it blocks: the outage's own words, and no "send anyway"
                else -> (DcapVerifier.collateralOutcome(asCollateralError(e), fmspc) as? DcapOutcome.CollateralOutage)
                    ?.takeIf { e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && e.details["reason"] != "body_too_large" }?.let { DcapOutcome.CollateralMissing(it.pcs, it.detail) }
                    ?: DcapOutcome.LocalFault(words, NearSdk.engineUnavailable(e))
            }
        }

        /** The SDK's "collateral unavailable" as the error teemoon's own classification and the re-verify card already read. */
        private fun asCollateralError(e: NearAIException): Exception {
            val (host, path) = when (e.details["collateral"]) {
                "tcb_info" -> DocumentService.INTEL_PCS to "/tdx/certification/v4/tcb"
                "pck_crl" -> DocumentService.INTEL_PCS to "/sgx/certification/v4/pckcrl"
                "qe_identity" -> DocumentService.INTEL_PCS to "/tdx/certification/v4/qe/identity"
                "root_ca_crl" -> DocumentService.INTEL_CERTIFICATES to "/IntelSGXRootCA.der"
                else -> { if (e.details["reason"] == "invalid" && e.details["collateral"] == null) return CollateralException.QuoteFieldsInvalid(e.cause?.message ?: "unreadable"); DocumentService.INTEL_PCS to "/" }
            }
            val status = when (e.details["reason"]) { "busy" -> 429; "http_status" -> (e.details["status"] as? Number)?.toInt() ?: -1; "invalid" -> null; else -> -1 }
            return if (status == null) CollateralException.MalformedResponse(e.cause?.message ?: "unreadable") else CollateralHttpException(status, host.removePrefix("https://"), path)
        }
    }
}

/**
 * One AMD SEV-SNP report through the SDK's AmdCpuVerifier: AMD's certificates and revocation list, near.ai's snp-tdx-verifier.wasm, which
 * pins AMD's Turin root. teemoon's own rules stay around it, in this order: the report's own policy and firmware floor
 * ([SnpReport.parse]); attached certificates only as ASK then VCEK; the report the module reads from the attestation is the one teemoon
 * parsed, and the collateral the module names for it is what the report's fields name ([NearSdkSnp.report], before any request); and the
 * verified claims are the fields teemoon parsed ([NearSdkSnp.proof]). AMD not answering is never "send anyway": without its certificates
 * nothing in the report is authenticated.
 *
 * What the SDK does that teemoon's own client did until 1.2.2 (S/AmdKds.kt, S/ServiceDownloads.kt): everything verified again at every use; a 429's
 * delay waited once if it fits the 15 s of a download, the path held after it; one download for all who ask. What is kept between launches, and a
 * kept file that is refused, are teemoon's ([KeptDocuments]). [nowSecs] is not handed on: the SDK verifies at the phone's clock.
 */
internal class NearSdkAmd(private val environment: () -> SdkEnvironment, private val forget: () -> Unit, private val log: (String) -> Unit, private val failures: NearFailureLog = NearFailureLog()) : SnpHardwareCheck {
    override suspend fun check(evidence: SnpEvidence, nowSecs: Long): SnpAuth {
        var said: NearAIException? = null
        val auth = checked(evidence) { said = it }
        failures.note(NearFailureLog.evidence(evidence.attestationHex), if (auth is SnpAuth.Verified) emptyList()
            else listOf(said?.let { NearFailure.of(it, NearSdk.Leg.HARDWARE, auth) } ?: NearFailure.teemoons(auth)))
        return auth
    }

    /** [said]: told the SDK's error, when it gave one. */
    private suspend fun checked(evidence: SnpEvidence, said: (NearAIException) -> Unit): SnpAuth {
        val vcekPath = try { evidence.report.vcekPath } catch (e: SnpException) { return SnpAuth.Failed(e.message ?: "invalid SNP report") }
        if (evidence.certChain.size !in setOf(0, 2)) return SnpAuth.Failed(UNSUPPORTED_CHAIN)
        val attached = evidence.certChain.size == 2
        val report = try { readAlike(evidence, vcekPath) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            log("[snp] near.ai's verifier on the attestation: $e"); return unread(e)
        }
        return try {
            SnpAuth.Verified(NearSdkSnp.proof(evidence, environment().keptDocuments(KeptDocuments.amds(vcekPath, attached), log) { AmdCpuVerifier.default(environment = it).verify(report, NearSdk.APP_TCB) }.value))
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()   // as NearSdkTdx: a call stopped by anything but this coroutine's cancel checked nothing
            SnpAuth.Fault("cancelled")
        } catch (e: SnpException) { log("[snp] ${e.message}"); SnpAuth.Failed(e.message ?: NearSdkSnp.CLAIMS_DIFFER)
        } catch (e: NearAIException) {
            log("[snp] $e: ${e.cause?.message}"); said(e)
            if (e.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !NearSdk.couldntRun(e)) forget()
            refused(e, attached)
        }
    }

    companion object {
        const val CRL_PATH = "/vcek/v1/Turin/crl"
        const val CHAIN_PATH = "/vcek/v1/Turin/cert_chain"
        /** The report near.ai's module reads from the attestation, held to teemoon's reading of it and to the AMD collateral its fields name. Throws when they differ. */
        internal suspend fun readAlike(evidence: SnpEvidence, vcekPath: String = evidence.report.vcekPath): ai.near.inference.verifier.SnpReport = CheckTimes.timed("an AMD report read by near.ai's verifier, its turn waited for") { NearSdkVerifiers.interruptible {
            val attached = evidence.certChain.size == 2
            val report = NearSdkSnp.report(evidence)
            val paths = NearSdkVerifiers.snpTdx().snpCollateralPaths(report)
            val agrees = paths.crlPath == CRL_PATH && (if (attached) paths.vcekPath == null && paths.chainPath == null else paths.vcekPath == vcekPath && paths.chainPath == CHAIN_PATH)
            if (!agrees) throw SnpException(PREPARE_DIFFERS)
            report
        } }

        /** What a failed [readAlike] says. */
        internal fun unread(e: Exception): SnpAuth =
            if (NearSdkVerifiers.isLocalFault(e)) SnpAuth.Fault(e.message ?: e.toString(), NearSdkVerifiers.engineUnavailable(e)) else SnpAuth.Failed(e.message ?: "invalid dstack attestation")

        /** near.ai's verifier asks for collateral other than what the report's fields name: nothing is fetched, the report fails. */
        const val PREPARE_DIFFERS = "near.ai's verifier names other AMD collateral than the report"
        /** A certificate table that is not ASK then VCEK (one entry included): evidence, never half-read. */
        const val UNSUPPORTED_CHAIN = "unsupported SNP certificate chain"

        /**
         * What a failed check says. Every one blocks. [attached]: the certificates came with the report; else the phone fetched them from
         * AMD, and then only what can be the report's alone is evidence (its signature, a VLEK or masked report, a revoked chain): any other
         * refusal is about what AMD served.
         */
        internal fun refused(e: NearAIException, attached: Boolean): SnpAuth {
            val words = e.cause?.message ?: e.message ?: e.code.value
            return when {
                e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE -> when (e.details["reason"]) {
                    "busy" -> SnpAuth.Busy("amd key server is throttling requests")
                    // AMD was reached, and what it served couldn't be used
                    "body_too_large" -> SnpAuth.CollateralUnusable("answer from $HOST over the limit")
                    "invalid" -> SnpAuth.Failed(words)   // the paths are the module's reading of the report: not paths
                    "http_status" -> SnpAuth.Unreachable("HTTP ${e.details["status"]} from $HOST (${e.details["collateral"]})")
                    "timeout" -> SnpAuth.Unreachable("amd key server timed out")
                    else -> SnpAuth.Unreachable("no response from $HOST")
                }
                NearSdk.couldntRun(e) -> SnpAuth.Fault(words, NearSdk.engineUnavailable(e))
                NearSdk.revocationUnchecked(e) -> SnpAuth.RevocationUnchecked(words)
                e.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !attached && e.rejectionCode !in
                    setOf(RejectionCode.REPORT_SIGNATURE_INVALID, RejectionCode.VLEK_OR_MASKED_REPORT, RejectionCode.REVOKED) -> SnpAuth.CollateralUnusable(words)
                NearSdk.outcome(e, NearSdk.Leg.HARDWARE) == NearSdk.Outcome.HARD -> SnpAuth.Failed(words)
                else -> SnpAuth.Fault(words)
            }
        }

        private val HOST = DocumentService.AMD_KDS.removePrefix("https://")
    }
}

/**
 * NVIDIA's answer about one report's GPU evidence, through the SDK's NvidiaGpuVerifier: the evidence goes to NVIDIA's attestation service as
 * near.ai served it, and the signed verdict is checked against NVIDIA's published keys. One verifier for the process: its keys are kept
 * 30 s in memory, so the reports of one list cost one request for them. Nothing of it is on disk.
 *
 * teemoon's own rules before anything is asked: the evidence names a nonce (else it is malformed: evidence), and it is the one teemoon
 * sent (else a possible replay). The token's times get two minutes of leeway, as since 1.0.
 */
class NearSdkNvidia(environment: SdkEnvironment, private val log: (String) -> Unit = {}, private val failures: NearFailureLog = NearFailureLog()) {
    private val verifier = NvidiaGpuVerifier.default(environment = environment, clockLeeway = NvidiaGpuVerifier.MAX_CLOCK_LEEWAY)

    suspend fun check(payload: String, expectedNonceHex: String?): NrasOutcome = withContext(Dispatchers.Default) {
        val nonce = GpuBeside.nonce(payload) ?: return@withContext NrasOutcome.PayloadUnparseable
        // teemoon lost its own nonce: our fault, not evidence and not an outage: soft, with the approved line
        if (expectedNonceHex == null) return@withContext NrasOutcome.NonceNotRecorded
        if (!GpuBeside.sameHex(nonce, expectedNonceHex)) { log("[nras] evidence nonce mismatch — possible replay"); return@withContext NrasOutcome.PayloadNonce }
        try { verifier.verify(payload); failures.note(NearFailureLog.Subject.Gpu(payload), emptyList()); NrasOutcome.Verified } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            NrasOutcome.Unreachable(TransportStatus.Transport("cancelled"))
        } catch (e: NearAIException) { log("[nras] $e: ${e.cause?.message}"); failures.note(NearFailureLog.Subject.Gpu(payload), listOf(NearFailure.of(e, NearSdk.Leg.NVIDIA))); refused(e) }
    }

    companion object {
        /** The one address GPU evidence goes to (the privacy text names its host: DocsClaimsTest). */
        const val ENDPOINT = NvidiaGpuVerifier.DEFAULT_NRAS_URL

        /** What the SDK's refusal is called; its verdict is [NearSdk.outcome]'s (NearSdkNvidiaTest holds the two to each other). */
        internal fun refused(e: NearAIException): NrasOutcome = when (NearSdk.outcome(e, NearSdk.Leg.NVIDIA)) {
            NearSdk.Outcome.SOFT -> {
                val status = (e.details["status"] as? Number)?.toInt()?.let { TransportStatus.Http(it) }
                    ?: when { e.code == ErrorCode.API_BODY_TOO_LARGE -> TransportStatus.Transport("tooLarge"); e.details["reason"] == "timeout" -> TransportStatus.Transport("timedOut"); else -> TransportStatus.of(NearWire.io(e.cause ?: e)) }
                if (NearSdk.unknownNvidiaKey(e)) NrasOutcome.JwksKeyMissing("the token names") else if (e.details["collateral"] == "jwks") NrasOutcome.JwksUnreachable(status) else NrasOutcome.Unreachable(status)
            }
            NearSdk.Outcome.HARD -> when {
                e.code == ErrorCode.GPU_ATTESTATION_REJECTED -> NrasOutcome.VerdictFail
                e.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED && e.details["reason"] == "invalid_signature" -> NrasOutcome.Signature
                e.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED -> NrasOutcome.Token(NrasOutcome.TokenProblem.UNRECOGNIZED)
                else -> NrasOutcome.Response
            }
            // couldn't check, and it blocks: the token's times against this phone's clock, or a code this build does not know
            else -> if (e.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED) NrasOutcome.Token(NrasOutcome.TokenProblem.OUTSIDE_WINDOW) else NrasOutcome.NotChecked
        }
    }
}
