// android leads (docs/SDK_ADOPTION.md, step 5, 2026-12-22); iOS port pending (1.2.2).
//
// near.ai's attestation reports through its shared SDK: the gateway's own, and one for every enclave near.ai lists for the model. The SDK
// fetches (a fresh nonce for every attempt, no redirect, a body limit) and verifies; here is what teemoon puts around it: how often it
// asks again, WHO GETS THE API KEY ([listAsked], one place), and what each refusal means to the gate ([ReportCheck]).
//
// What a report is held to, in the SDK's order (S/AttestationVerifier.kt): the nonce this fetch sent, Intel's or AMD's signature chain with
// the TCB list teemoon passes, the key in the signed report data, the compose and the boot log the hardware measured, the compose
// manager's own quote and action log, for the gateway the TLS key of the connection it came over. NVIDIA is not asked here: teemoon holds the
// evidence to the nonce ([GpuBeside]) and hands the report over without it, and the session asks NVIDIA beside this ([FetchLinks.onList]).
package ai.teemoon.confidential

import ai.near.inference.AttestationClient
import ai.near.inference.AttestationReport
import ai.near.inference.AttestationVerifier
import ai.near.inference.ClientBinding
import ai.near.inference.ErrorCode
import ai.near.inference.FetchedGatewayAttestation
import ai.near.inference.FetchedModelAttestations
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.PinnedTransport
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import ai.near.inference.VerifiedAttestation
import ai.near.inference.verifier.RuntimeMeasurements
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.zip.GZIPInputStream
import kotlin.time.Duration.Companion.milliseconds

/**
 * What one report's check ended in. [verified] is the only pass, and the only source of a key to seal to, of a pin and of a receipt's
 * signer: the SDK alone makes one, after every check. Without it [dcap] and [why] say what failed, in the shapes the gate already reads.
 */
class ReportCheck internal constructor(
    val verified: VerifiedAttestation?,
    /** What the failure means to the gate; null when it passed. Never a value that sends. */
    val outcome: NearSdk.Outcome?,
    /** The report's own hardware evidence, in the slot of the quote's verdict. */
    val dcap: DcapOutcome,
    /** Its compose manager's quote; null when it carries none. */
    val manager: DcapOutcome? = null,
    /** A listed entry's reason ([ModelCandidates.Result.Mismatch]); null when it passed. */
    val why: ModelCandidates.Why? = null,
    /** AMD's verdict, when the evidence is an SEV-SNP report. */
    val snp: SnpAuth? = null,
    /** The SDK's code, for the log and the gateway's line. */
    val code: ErrorCode? = null,
    /** The failure was a service that didn't answer: asked again on the return when the app was away ([AppFront]). */
    val unanswered: Boolean = false,
    /** A busy service named this wait (HTTP 429, or its hold after one); null: it wasn't busy. */
    val retryAfterMs: Long? = null,
    /** Intel's or AMD's documents that stood in because their service couldn't be reached, by address. Nothing on screen reads it (such a check passes like any other). */
    internal val stoodIn: Set<String> = emptySet(),
    /** What the SDK, or a rule of teemoon's, said of a check that didn't pass. For the trust page alone: never read it in a gate. */
    val failures: List<NearFailure> = emptyList(),
) {
    /** Intel's notices for the machine of a report that passed. For the trust page alone. */
    val notices: List<String> get() = verified?.let { it.advisoryIds + it.deployment.composeManager?.advisoryIds.orEmpty() }.orEmpty()
    init { require(verified != null || outcome != null) { "a check that neither passed nor failed" } }
    /** The model's own check only: the same enclaves' ECDSA identities, once asked for ([NearReports.ecdsaSigners]). In memory, with the record. */
    @Volatile internal var ecdsa: EcdsaSigners? = null
    override fun toString() = if (verified != null) "ReportCheck(verified)" else "ReportCheck($outcome, $code, $why)"
}

/**
 * The enclaves of a second list, by their ECDSA identities. The SDK verified each report without its GPU evidence, so nothing waits for NVIDIA,
 * and this list's GPU evidence is never sent there. [checked]: the machines the record's own list names, whose evidence NVIDIA is asked
 * about under the record. [gpuUnasked]: a machine near.ai lists only now; its signature is neither verified nor a mismatch.
 */
internal class EcdsaSigners(val checked: List<VerifiedAttestation>, val gpuUnasked: List<VerifiedAttestation>,
                            /** The addresses of listed machines whose report couldn't be checked just then: no signer, and no evidence either. */
                            val unchecked: Set<String> = emptySet()) {
    /** Whether the list this came from held [address]. */
    fun names(address: String): Boolean = bare(address).let { a -> a in unchecked || (checked + gpuUnasked).any { bare(it.signer.signingAddress) == a } }
    companion object {
        val NONE = EcdsaSigners(emptyList(), emptyList())
        fun bare(address: String) = address.lowercase().removePrefix("0x")
    }
}

/** An AMD SEV-SNP guest's report: no TDX quote, and an envelope ([ModelCandidates.snpEvidenceHex]). */
private val AttestationReport.isSnp: Boolean get() = intelQuote.isEmpty() && dstackAttestation.isNotEmpty()

/** The SDK's two verifications, and what the report's hardware signed. A test stands its own hardware verdict in; every other check stays the SDK's. */
internal interface ReportVerifier {
    suspend fun gateway(report: AttestationReport, binding: ClientBinding): VerifiedReport
    suspend fun model(report: AttestationReport, binding: ClientBinding): VerifiedReport
    /** near.ai's module reads the report teemoon reads from the attestation, and asks AMD for the collateral its fields name ([NearSdkAmd.readAlike]); null when so. */
    suspend fun unlikeTeemoons(evidence: SnpEvidence): SnpAuth?
    /** teemoon's own reading of a gateway's report ([leg], as served) that the SDK passed: the TLS key its quote names is the connection's, and its boot log is the quote's. */
    fun teemoonTakes(leg: JsonObject, peerSpki: String, sdk: ReportCheck? = null): Boolean {
        fun s(k: String) = (leg[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        val quote = s("intel_quote")?.let { runCatching { TdxQuoteVerifier.verify(it) }.getOrNull() }?.takeIf { it.isVerified } ?: return false
        return GatewayTLSBinding.check(quote.measurements.reportData, s("signing_address"), s("tls_cert_fingerprint"), peerSpki) == GatewayTLSBinding.Bound &&
            GatewayBootLog.check(leg, sdk) !is BootLogReplay.Mismatch
    }

    /** [over]: the SDK's verifier for one report; a test's gives the hardware's verdict itself, and says what the hardware signed. */
    class Sdk(private val environment: SdkEnvironment, private val log: (String) -> Unit = {}, private val over: (AttestationReport, SeenHardware) -> AttestationVerifier = { _, _ -> AttestationVerifier(environment) }) : ReportVerifier {
        private val tcb = NearSdk.APP_TCB.acceptedStatuses.toList()
        override suspend fun gateway(report: AttestationReport, binding: ClientBinding): VerifiedReport {
            requireAnAlgorithmTheAppAsksFor(report, CLASSIC)
            val seen = SeenHardware()
            return VerifiedReport(over(report, seen).verifyGatewayAttestation(report, binding, tcb, cpu = watching(report, environment, seen, log)), seen)
        }
        private fun requireAnAlgorithmTheAppAsksFor(report: AttestationReport, asked: Set<SigningAlgorithm>) {
            val algorithm = report.signer?.signingAlgorithm ?: return
            if (algorithm !in asked) throw teemoonsRule(ErrorCode.INPUT_INVALID)
        }
        // NVIDIA being unreachable must not cost the verified key; GPU evidence that is absent is teemoon's own soft line
        override suspend fun model(report: AttestationReport, binding: ClientBinding): VerifiedReport {
            requireAnAlgorithmTheAppAsksFor(report, CLASSIC + NearEncryption.POST_QUANTUM.signingAlgorithm)
            GpuBeside.requireThisRequests(report, binding)
            val seen = SeenHardware()
            return VerifiedReport(over(report, seen).verifyModelAttestation(GpuBeside.without(report), binding, tcb, requireGpuEvidence = false, cpu = watching(report, environment, seen, log)).also(GpuBeside::requireNotVouchedFor), seen)
        }
        override suspend fun unlikeTeemoons(evidence: SnpEvidence): SnpAuth? =
            try { NearSdkAmd.readAlike(evidence); null } catch (e: CancellationException) { throw e } catch (e: Exception) { NearSdkAmd.unread(e) }
        private companion object { val CLASSIC = setOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA) }
    }
}

class NearReports internal constructor(
    private val environment: () -> SdkEnvironment,
    /** A refused quote's documents are not used again ([AskedOnce.forget]). */
    private val forget: () -> Unit = {},
    private val log: (String) -> Unit = {},
    private val client: (NearSdk.Leg, apiKey: String?, baseUrl: String, SdkEnvironment) -> AttestationClient = { _, key, base, env -> AttestationClient(key, base, environment = env) },
    /** The boot clock beside the wall clock, in ms: a verified gateway's hour is read on both. */
    private val bootClockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val verifier: (SdkEnvironment) -> ReportVerifier = { ReportVerifier.Sdk(it, log) },
    /** For the trust page alone. */
    private val failures: NearFailureLog = NearFailureLog(),
) {
    // MARK: the gateway

    /**
     * One gateway answer. [leg]: `gateway_attestation` as served, for display and the app's own reads; null, as [nonce] and [peerSpki],
     * when what came back was no report the SDK reads. [keyPin]: the TLS key a request with the API key may be pinned to; only when the SDK's
     * check and teemoon's own both passed. [check] is the SDK's alone: teemoon's reading is the record's to say ([AttestationRecord.gatewayEvidenceBroken]).
     */
    class Gateway(val leg: JsonObject?, val nonce: String?, val peerSpki: String?, val check: ReportCheck, val keyPin: ByteArray? = null)

    /** The gateway's report over [over], checked. Without the API key, always. Null: near.ai gave no report (an outage: rule 7's ask). */
    suspend fun gateway(baseUrl: String, over: HttpTransport, attempts: Int = ATTEMPTS): Gateway? {
        val asked = ask("gateway", over, attempts = attempts) { client(NearSdk.Leg.GATEWAY, null, baseUrl, it).fetchGatewayAttestation(SigningAlgorithm.ECDSA) }
        val fetched = when (asked) {
            is Asked.Refused -> return (if (NearSdk.outcome(asked.e, NearSdk.Leg.GATEWAY) == NearSdk.Outcome.FETCH) null
                // an answer that is no report, or one that names no TLS key: it couldn't be checked, and that blocks
                else Gateway(null, null, null, failed(asked.e, null, NearSdk.Leg.GATEWAY)).also { lastGateway.remove(baseUrl) })
                .also { failures.note(NearFailureLog.Subject.Gateway(baseUrl), listOf(NearFailure.of(asked.e, NearSdk.Leg.GATEWAY))) }
            is Asked.Given -> asked.value.also { failures.note(NearFailureLog.Subject.Gateway(baseUrl), emptyList()) }
        }
        val leg = runCatching { Json.parseToJsonElement(String(asked.body, Charsets.UTF_8)).jsonObject["gateway_attestation"] as? JsonObject }.getOrNull()
        val check = check(fetched); val peer = fetched.clientBinding.spkiFingerprint
        // THE KEY GOES ONLY TO A GATEWAY BOTH CHECKS PASS (security review, 2026-12-23): kept here, before anything can ask for it. A key save had the
        // SDK's yes alone, and sent the key to a gateway whose boot log or TLS key teemoon refuses.
        val pin = peer?.takeIf { check.verified != null && leg != null && verifier(environment()).teemoonTakes(leg, it, check) }?.hexToBytesOrNull()
        if (pin != null) lastGateway[baseUrl] = VerifiedGateway(pin, bootClockMs(), wallClockMs()) else lastGateway.remove(baseUrl)
        return Gateway(leg, fetched.clientBinding.nonce, peer, check, pin)
    }

    private class VerifiedGateway(val spki: ByteArray, val boot: Long, val wall: Long)
    /** The gateway verified last, by address, in memory. Its key is only ever the pin of a request ([listAsked]); it is not a verdict and nothing gates on it. */
    private val lastGateway = java.util.concurrent.ConcurrentHashMap<String, VerifiedGateway>()

    /** The key of the gateway verified under an hour ago, on both clocks. */
    private fun knownGateway(baseUrl: String): ByteArray? = lastGateway[baseUrl]?.takeIf {
        val hour = ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS * 1000
        bootClockMs() - it.boot in 0..hour && wallClockMs() - it.wall in 0..hour }?.spki

    /**
     * [send], a request with the key, on a connection pinned to a verified gateway: the one verified under an hour ago, else one verified here
     * first, in one attempt (rule). Null: none verified, and [send] was not called. A pin refused within the hour
     * wrote no byte (near.ai renewed its certificate): the gateway is verified again; one refused right after that is thrown, with no byte
     * written either.
     */
    internal suspend fun <T : Any> toVerifiedGateway(baseUrl: String, over: HttpTransport, send: suspend (HttpTransport) -> T): T? {
        knownGateway(baseUrl)?.let { known ->
            try { return send(PinnedTransport(over, known)) } catch (e: NearAIException) { if (e.code != ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) throw e }
            log("[key] the gateway's key is not the one verified before"); lastGateway.remove(baseUrl)
        }
        val pin = gateway(baseUrl, over, attempts = 1)?.keyPin
            ?: return null.also { log("[key] near.ai's gateway isn't verified: the key was not sent") }
        return send(PinnedTransport(over, pin))
    }

    // MARK: the list

    sealed interface Listed {
        /** [entries] as served and [reports] as the SDK read them, in one order, asked with [nonce]. */
        class Given(val entries: List<JsonObject>, val reports: List<AttestationReport>, val binding: ClientBinding, val encryption: NearEncryption) : Listed { val nonce: String get() = binding.nonce }
        /** near.ai rejected the API key on a request that carried it. */
        class KeyRejected(val status: Int) : Listed
        /** No list: an outage, an answer that is none, or one over the limits. Never a verdict. */
        class None(val unanswered: Boolean) : Listed
    }

    /**
     * Every enclave near.ai lists for [model], unverified. [verifiedGateway] waits for this fetch's own gateway check and gives the TLS key it
     * attested, or null when it did not verify. [onList]: the entries' GPU evidence and the nonce asked with, as the answer lands. Nothing is
     * decided from it: NVIDIA's answers are read under the record the list ends up in, for the very evidence and nonce it holds, or not at all.
     */
    suspend fun list(baseUrl: String, model: String, apiKey: String, over: HttpTransport, onList: ((payloads: List<String>, nonce: String) -> Unit)? = null,
                     confirmOver: HttpTransport = over, verifiedGateway: suspend () -> ByteArray?): Listed {
        val legs = FetchLegLog.current()
        // teemoon's reading of each answer, made as it lands and before the SDK's: NVIDIA is asked from it, and its checks and screens read it
        var read: Pair<ByteArray, List<JsonObject>> = ByteArray(0) to emptyList()
        fun landed(body: ByteArray, nonce: String?) {
            val entries = ModelCandidates.list(body); read = body to entries
            if (nonce != null && entries.size in 1..AttestationService.MAX_LISTED_ENCLAVES) onList?.invoke(entries.mapNotNull(ModelCandidates::nvidiaPayload), nonce)
        }
        val subject = NearFailureLog.Subject.ListOf(baseUrl, model)
        fun rule(why: String) = failures.note(subject, listOf(NearFailure.teemoons(why, NearFailure.Sentence.LIST_UNREAD, isUnfinished = true)))
        var encryption = NearEncryption.POST_QUANTUM
        val first = CheckTimes.timed("the list asked for and read") { listAsked(encryption, knownGateway(baseUrl), baseUrl, model, apiKey, over, ::landed, verifiedGateway) }
        var asked = first.answer
        if (notOffered(asked)) {
            val todays = CheckTimes.timed("today's list asked for and read") {
                listAsked(NearEncryption.TODAY, first.pin?.let { knownGateway(baseUrl) }, baseUrl, model, apiKey, over, ::landed, verifiedGateway) }
            val pin = first.pin ?: verifiedGateway()
            val saidByTheGateway = pin != null && (first.pin != null ||
                notOffered(CheckTimes.timed("the list asked for again, pinned") { listFetched(encryption, null, baseUrl, model, PinnedTransport(confirmOver, pin), { _, _ -> }) }))
            if (saidByTheGateway) { log("[list] near.ai offers no post-quantum key for this model"); encryption = NearEncryption.TODAY; asked = todays.answer }
            else { log("[list] \"not offered\" is not the verified gateway's own answer: not taken"); read = ByteArray(0) to emptyList() }
        }
        return when (asked) {
            is Asked.Refused -> { failures.note(subject, listOf(NearFailure.of(asked.e, NearSdk.Leg.LISTED))); when {
                asked.keyed && NearSdk.outcome(asked.e, NearSdk.Leg.LISTED) == NearSdk.Outcome.KEY -> Listed.KeyRejected((asked.e.details["status"] as Number).toInt())
                else -> Listed.None(unanswered = asked.e.code == ErrorCode.API_TRANSPORT_FAILED)
            } }
            is Asked.Given -> {
                val entries = if (read.first === asked.body) read.second else ModelCandidates.list(asked.body)
                val reports = asked.value.attestations
                failures.note(subject, emptyList())
                when {
                    reports.isEmpty() -> { legs?.note(ListFailure.EMPTY); rule("near.ai's list names no machine"); Listed.None(false) }
                    // F2: every entry costs a hardware check inside the send's hold (audit 1.1.1 A11); the SDK has no such cap
                    reports.size > AttestationService.MAX_LISTED_ENCLAVES -> { legs?.note(ListFailure.OVER8); rule("near.ai's list names more than ${AttestationService.MAX_LISTED_ENCLAVES} machines"); Listed.None(false) }
                    // teemoon's own reading of the same bytes must be the same entries, or its checks would speak of another report
                    entries.size != reports.size || entries.indices.any { !sameEntry(entries[it], reports[it]) } -> { log("[list] teemoon and the SDK read different entries"); rule("teemoon and near.ai's sdk read different entries in near.ai's list"); Listed.None(false) }
                    else -> Listed.Given(entries, reports, asked.value.clientBinding, encryption)
                }
            }
        }
    }

    /**
     * THE API KEY NEVER GOES TO A GATEWAY THAT ISN'T VERIFIED, and this is the one place that decides it:
     *
     *  1. a gateway verified under an hour ago: the key goes at once, on a connection pinned to that gateway's attested TLS key. A refused
     *     pin wrote no byte (near.ai renewed its key): on to 2.
     *  2. otherwise the list is asked for WITHOUT the key, beside the gateway's own report.
     *  3. near.ai answers 401 or 403 to that, which it did not on 2026-12-22 and 23 (measured with no key: 200, the same reports, at the same
     *     speed) and may one day: it wants a key for the list. It gets it once this fetch's gateway report has verified, pinned to
     *     it. A keyless refusal is never "your key was rejected"; a gateway that did not verify gets no key, and there is no list.
     *
     * What each costs in seconds is in docs/SDK_ADOPTION.md, section 3.2. The other requests that carry the key: [toVerifiedGateway] for the
     * check of a key when it is saved, [ecdsaSigners], and the chat's own ([NearWire]).
     */
    private class ListAnswer(val answer: Asked<FetchedModelAttestations>, val pin: ByteArray?)

    private fun notOffered(asked: Asked<FetchedModelAttestations>) = asked is Asked.Refused && NearKeyOffer.isNotOffered(asked.e, asked.said)

    private suspend fun listFetched(encryption: NearEncryption, key: String?, baseUrl: String, model: String, over: HttpTransport, landed: (ByteArray, String?) -> Unit) =
        ask("list", over, keyed = key != null, landed = landed) { client(NearSdk.Leg.LISTED, key, baseUrl, it).fetchModelAttestations(model, signingAlgorithm = encryption.signingAlgorithm) }

    private suspend fun listAsked(encryption: NearEncryption, known: ByteArray?, baseUrl: String, model: String, apiKey: String, over: HttpTransport,
                                  landed: (ByteArray, String?) -> Unit, verifiedGateway: suspend () -> ByteArray?): ListAnswer {
        suspend fun fetch(key: String?, over: HttpTransport) = listFetched(encryption, key, baseUrl, model, over, landed)
        val key = apiKey.takeIf { it.isNotEmpty() }
        if (key != null && known != null) {
            val answer = fetch(key, PinnedTransport(over, known))
            if ((answer as? Asked.Refused)?.e?.code != ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) return ListAnswer(answer, known)
            log("[list] the gateway's key is not the one verified before"); lastGateway.remove(baseUrl)
        }
        val open = fetch(null, over)
        val refused = (open as? Asked.Refused)?.e?.takeIf { it.code == ErrorCode.API_HTTP_STATUS && (it.details["status"] as? Number)?.toInt() in setOf(401, 403) }
        if (refused == null || key == null) return ListAnswer(open, null)
        val pin = verifiedGateway() ?: return ListAnswer(open, null).also { log("[list] near.ai wants a key and its gateway isn't verified: not sent") }
        return ListAnswer(fetch(key, PinnedTransport(over, pin)), pin)
    }

    /**
     * The enclaves near.ai lists for the turn's model, by the key they sign answers with in ECDSA: asked for once for a record, on the first
     * answer signed that way, and verified like any report (docs/SDK_ADOPTION.md). With the key, so only pinned to the record's gateway.
     * None when there is no pin, no answer or none verified: the signature then reads "signer unattested"; it never gates a send.
     * Which machine an entry is, is read from what its hardware measured ([ModelCandidates.instanceID]), never from the name it gives itself.
     */
    internal suspend fun ecdsaSigners(context: TeeContext, /** Ask even when a list is held: a signer it does not name may have joined since. */ again: Boolean = false): EcdsaSigners {
        val held = context.attestation.modelCheck ?: return EcdsaSigners.NONE
        if (!again) held.ecdsa?.let { return it }
        val pin = context.pinnedFingerprint?.hexToBytesOrNull() ?: return EcdsaSigners.NONE
        val asked = ask("receipt", PinnedTransport(environment().transport, pin), keyed = context.apiKey.isNotEmpty()) {
            client(NearSdk.Leg.LISTED, context.apiKey.takeIf { k -> k.isNotEmpty() }, context.baseUrl, it).fetchModelAttestations(context.model, signingAlgorithm = SigningAlgorithm.ECDSA) }
        val given = (asked as? Asked.Given)?.value?.takeIf { it.attestations.size in 1..AttestationService.MAX_LISTED_ENCLAVES } ?: return EcdsaSigners.NONE
        val entries = ModelCandidates.list(asked.body)
        val known = context.attestation.modelCandidates?.enclaves.orEmpty().map { it.instanceID }.filter { it.isNotEmpty() }.toSet()
        val checks = coroutineScope { given.attestations.map { async { check(it, given.clientBinding) } }.awaitAll() }
        val verified = checks.map { it.verified }
        val unchecked = checks.indices.filter { checks[it].verified == null && checks[it].outcome != NearSdk.Outcome.HARD }
            .mapNotNull { given.attestations[it].signer?.signingAddress?.let(EcdsaSigners::bare) }.toSet()
        val (checked, unasked) = verified.withIndex().filter { it.value != null }.partition { (i, _) ->
            entries.getOrNull(i)?.takeIf { entries.size == given.attestations.size && sameEntry(it, given.attestations[i]) }?.let(ModelCandidates::instanceID) in known }
        // held only when every report was checked: one that couldn't be is asked for again with the next signature
        return EcdsaSigners(checked.mapNotNull { it.value }, unasked.mapNotNull { it.value }, unchecked).also { if (checked.isNotEmpty() && unchecked.isEmpty()) held.ecdsa = it }
    }

    private fun sameEntry(entry: JsonObject, report: AttestationReport): Boolean {
        fun s(k: String) = (entry[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        return s("intel_quote") == report.intelQuote && s("dstack_attestation") == report.dstackAttestation && s("signing_public_key") == report.signingPublicKey
    }

    // MARK: asking near.ai

    private sealed interface Asked<out T> {
        class Given<T>(val value: T, val body: ByteArray) : Asked<T>
        class Refused(val e: NearAIException, val keyed: Boolean, val said: ByteArray? = null) : Asked<Nothing>
    }

    /**
     * Up to three attempts (D8: teemoon's rule around the SDK's single attempt): a transport failure or a 5xx after 1 s, then 2 s; 408, 425 and
     * 429 after near.ai's hint or that wait ([AttestationService.hintedRetryWait]); anything else is final. A new nonce every time is
     * the SDK's. [CALL_MS] bounds one attempt whole: the SDK's own limit is between bytes.
     */
    private suspend fun <T : Any> ask(label: String, over: HttpTransport, keyed: Boolean = false, attempts: Int = ATTEMPTS,
                                            landed: ((ByteArray, String?) -> Unit)? = null, fetch: suspend (SdkEnvironment) -> T): Asked<T> {
        var last = NearAIException(ErrorCode.API_TRANSPORT_FAILED, isRetryable = true)
        var hinted: Long? = null
        var said: ByteArray? = null
        for (attempt in 0 until attempts) {
            if (attempt > 0) delay(hinted ?: (1_000L shl (attempt - 1)))
            hinted = null
            val tap = Tap(over, landed)
            try {
                withTimeoutOrNull(CALL_MS) { fetch(SdkEnvironment(tap)) }?.let { return Asked.Given(it, tap.body()) }
                last = NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "timeout"), isRetryable = true)
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()   // this fetch's own cancel; a call stopped by anything else gave no answer
                last = NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "cancelled"), isRetryable = true)
            } catch (e: NearAIException) { last = e; said = tap.body() }
            val status = (last.details["status"] as? Number)?.toInt().takeIf { last.code == ErrorCode.API_HTTP_STATUS }
            log("[$label] attempt ${attempt + 1}: ${last.code}${status?.let { " HTTP $it" } ?: last.cause?.let { " ${it::class.simpleName}" } ?: ""}")
            when {
                last.code == ErrorCode.API_TRANSPORT_FAILED || (status != null && status >= 500) -> Unit
                status != null && attempt < attempts - 1 -> hinted = AttestationService.hintedRetryWait(status, tap.hint(), 1_000L shl attempt) ?: return Asked.Refused(last, keyed, said)
                else -> return Asked.Refused(last, keyed, said)
            }
        }
        return Asked.Refused(last, keyed, said)
    }

    /** Keeps the answer the SDK was handed: its bytes, which teemoon reads its own fields from, and its retry hint. */
    private class Tap(private val over: HttpTransport, private val landed: ((ByteArray, String?) -> Unit)? = null) : HttpTransport {
        @Volatile private var last: TransportResponse? = null
        private val body: ByteArray by lazy(::read)
        override suspend fun send(request: TransportRequest): TransportResponse =
            over.send(request.copy(timeout = minOf(request.timeout, CALL_MS.milliseconds), maxResponseBytes = minOf(request.maxResponseBytes, AttestationService.MAX_LIST_BYTES))).also {
                last = it; if (it.status in 200..299) landed?.invoke(body, NONCE.find(request.url)?.groupValues?.get(1)) }
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse = over.stream(request)
        fun hint(): RetryAfter = last?.let { RetryAfter.read(it.headers["Retry-After-Ms"], it.headers["Retry-After"], System.currentTimeMillis()) } ?: RetryAfter.Absent
        /** As the SDK read it: a gzip body is decoded there too ([AttestationClient]), within the same limit. */
        fun body(): ByteArray = body
        private fun read(): ByteArray {
            val r = last ?: return ByteArray(0)
            val bytes = r.body
            if (r.headers["Content-Encoding"]?.trim()?.lowercase() != "gzip" || bytes.size < 2 || bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()) return bytes
            return runCatching { GZIPInputStream(bytes.inputStream()).use { it.readNBytes(AttestationService.MAX_LIST_BYTES + 1) } }.getOrNull()?.takeIf { it.size <= AttestationService.MAX_LIST_BYTES } ?: ByteArray(0)
        }
    }

    // MARK: checking a report

    /** The gateway's report, held to the nonce it was asked with and the TLS key its connection showed. Main-safe. */
    suspend fun check(fetched: FetchedGatewayAttestation): ReportCheck = check(fetched.attestation, NearSdk.Leg.GATEWAY) { it.gateway(fetched.attestation, fetched.clientBinding) }

    /** One listed enclave's report. Main-safe. */
    suspend fun check(report: AttestationReport, binding: ClientBinding): ReportCheck = check(report, NearSdk.Leg.LISTED) { it.model(report, binding) }

    /**
     * [checks] of this list, where one that ended on a busy AMD is made once more if every document it needs is held by now: another part of the same
     * check got them after this one had given up (2026-12-24). Any other answer stays, a refusal of evidence above all, and nobody is asked for a
     * document that is missing.
     */
    internal suspend fun again(list: Listed.Given, checks: List<ReportCheck>): List<ReportCheck> = coroutineScope {
        val kept = environment().transport as? KeptDocuments ?: return@coroutineScope checks
        checks.mapIndexed { i, check -> async {
            val report = list.reports[i]
            if (check.outcome == NearSdk.Outcome.CANT && check.retryAfterMs != null && report.isSnp && kept.holds(KeptDocuments.amds(report))) check(report, list.binding) else check
        } }.awaitAll()
    }

    private suspend fun check(report: AttestationReport, leg: NearSdk.Leg, verify: suspend (ReportVerifier) -> VerifiedReport): ReportCheck = CheckTimes.timed("a report checked ($leg)") { checked(report, leg, verify) }

    private suspend fun checked(report: AttestationReport, leg: NearSdk.Leg, verify: suspend (ReportVerifier) -> VerifiedReport): ReportCheck = withContext(Dispatchers.Default) {
        beforeAnyRequest(report, leg)?.let { return@withContext it }
        val env = environment()
        if (report.isSnp) verifier(env).unlikeTeemoons(SnpEvidence.decode(report.dstackAttestation))?.let { return@withContext amd(it, null, null) }
        val checked = try { verify(verifier(env)) } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()   // a call stopped by anything but this coroutine's cancel checked nothing
            return@withContext localFault("cancelled", report)
        } catch (e: NearAIException) {
            log("[reports] $leg $e: ${e.cause?.message}")
            // a refused set of documents must not be served to the re-verify (iOS, row 36); a genuine quote's status says nothing about it
            if (e.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !NearSdk.couldntRun(e)) forget()
            return@withContext failed(e, report, leg)
        }
        passed(checked.attestation, checked.hardware, report, checked.hardware.stoodIn.toSet(), leg)
    }

    /**
     * teemoon's own rules the SDK has no equal for, before anything is asked of Intel or AMD: a quote carries its own certificate chain
     * (the SDK would look one up by an encrypted id), and an SEV-SNP report has none or exactly ASK then VCEK attached, from a processor
     * teemoon has a firmware floor for ([SnpReport.parse]).
     */
    private fun beforeAnyRequest(report: AttestationReport, leg: NearSdk.Leg): ReportCheck? {
        if (report.isSnp) {
            val bad = try { SnpEvidence.decode(report.dstackAttestation).let { it.report; if (it.certChain.size in setOf(0, 2)) null else NearSdkAmd.UNSUPPORTED_CHAIN } } catch (e: SnpException) { e.message ?: "invalid SNP report" }
            if (bad != null) return ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.SnpRefused(bad), why = ModelCandidates.Why.QUOTE_INVALID, snp = SnpAuth.Failed(bad), failures = listOf(NearFailure.teemoons(SnpAuth.Failed(bad))))
        } else DcapVerifier.namesNoCollateral(report.intelQuote)?.let {
            return ReportCheck(null, NearSdk.Outcome.HARD, it, why = ModelCandidates.Why.QUOTE_INVALID, failures = listOf(own("the quote names no collateral of its own", leg, quote = true))) }
        return report.composeManagerAttestation?.let { DcapVerifier.namesNoCollateral(it.intelQuote) }?.let {
            ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.OtherCheckFailed("the compose manager's quote names no collateral"), it, ModelCandidates.Why.MR_CONFIG,
                failures = listOf(own("the compose manager's quote names no collateral", leg, quote = false)))
        }
    }

    /** What passed, held to teemoon's own reading of the same bytes (F1's tripwire): the app's checks and its screens read those fields. */
    private fun passed(v: VerifiedAttestation, seen: SeenHardware, report: AttestationReport, stoodIn: Set<String>, leg: NearSdk.Leg): ReportCheck {
        val manager = report.composeManagerAttestation?.let { m -> v.deployment.composeManager?.let { ok ->
            val body = QuoteParser.parseHex(m.intelQuote).body
            DcapOutcome.Verified(DcapTcbStatus.fromRaw(ok.tcbStatus.value), body.mrConfigId.toHex(), body.reportData.toHex())
        } ?: DcapOutcome.OtherCheckFailed("the compose manager's evidence was not checked") }
        val tdx = seen.tdx; val snp = seen.snp
        if (report.isSnp) {
            val evidence = SnpEvidence.decode(report.dstackAttestation)
            val same = tdx == null && snp != null && snp.reportData.contentEquals(evidence.report.reportData) &&
                snp.hostData.contentEquals(evidence.report.hostData) && snp.measurement.contentEquals(evidence.report.measurement)
            if (!same) return ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.SnpRefused(NearSdkSnp.CLAIMS_DIFFER), why = ModelCandidates.Why.QUOTE_INVALID, snp = SnpAuth.Failed(NearSdkSnp.CLAIMS_DIFFER),
                failures = listOf(NearFailure.teemoons(SnpAuth.Failed(NearSdkSnp.CLAIMS_DIFFER))))
            return ReportCheck(v, null, DcapOutcome.SnpVerified(evidence.report.reportData.toHex()), manager, snp = SnpAuth.Verified(VerifiedReportProof(evidence.attestationHex, v.deployment.appCompose, v.deployment.runtimeMeasurements)), stoodIn = stoodIn)
        }
        val quote = tdx?.let { DcapVerifiedQuote(v.tcbStatus.value, it.mrConfigId.toHex(), it.reportData.toHex(), it.rtmr3.toHex()) }
        if (snp != null || quote == null || !DcapVerifier.boundToQuote(report.intelQuote.removePrefix("0x").hexToBytes(), quote))
            return ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.CrossCheck, why = ModelCandidates.Why.QUOTE_POLICY, failures = listOf(own("measurement cross-check mismatch between verifiers", leg, quote = true)))
        return ReportCheck(v, null, DcapOutcome.Verified(DcapTcbStatus.fromRaw(quote.status), quote.mrConfigIdHex, quote.reportDataHex), manager, stoodIn = stoodIn)
    }

    /** A rule of teemoon's own on an Intel report. */
    private fun own(words: String, leg: NearSdk.Leg, quote: Boolean) = NearFailure.teemoons(words, when {
        leg == NearSdk.Leg.GATEWAY -> NearFailure.Sentence.GATEWAY_QUOTE
        quote -> NearFailure.Sentence.LISTED_QUOTE
        else -> NearFailure.Sentence.LISTED_FAILED
    }, NearFailure.Maker.INTEL, home = if (quote) null else if (leg == NearSdk.Leg.GATEWAY) NearHome.GATEWAY_ENCLAVE else NearHome.MODEL_ENCLAVE)

    private fun localFault(words: String, report: AttestationReport?): ReportCheck =
        if (report?.isSnp != true) ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.LocalFault(words), why = ModelCandidates.Why.LOCAL_FAULT,
            failures = listOf(NearFailure.teemoons("the check broke off on this phone", NearFailure.Sentence.QUOTE_HERE, NearFailure.Maker.INTEL, isUnfinished = true)))
        else ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.SnpLocalFault(words), why = ModelCandidates.Why.LOCAL_FAULT, snp = SnpAuth.Fault(words), failures = listOf(NearFailure.teemoons(SnpAuth.Fault("the check broke off on this phone"))))

    companion object {
        const val ATTEMPTS = 3
        /** The nonce the SDK drew, off the request it made. */
        private val NONCE = Regex("[?&]nonce=([0-9a-fA-F]{64})(?:&|$)")
        /** One attempt, whole: 1.2.1's call timeout. */
        const val CALL_MS = 15_000L

        /** The codes that say the hardware evidence itself was refused or couldn't be checked; every other one is about what it carries. */
        private val ABOUT_THE_QUOTE = setOf(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, ErrorCode.QUOTE_VERIFICATION_FAILED, ErrorCode.QUOTE_INVALID_RESULT,
            ErrorCode.QUOTE_UNSUPPORTED_REPORT_TYPE, ErrorCode.POLICY_DEBUG_ENABLED, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, ErrorCode.VERIFIER_ENGINE_UNAVAILABLE)

        /** What a failed AMD check says ([NearSdkAmd.refused]), in every slot that reads it. */
        internal fun amd(auth: SnpAuth, outcome: NearSdk.Outcome?, code: ErrorCode?, wait: Long? = null, failures: List<NearFailure> = listOf(NearFailure.teemoons(auth))): ReportCheck {
            val (dcap, why) = when (auth) {
                is SnpAuth.Failed -> DcapOutcome.SnpRefused(auth.reason) to ModelCandidates.Why.QUOTE_INVALID
                is SnpAuth.Unreachable -> DcapOutcome.SnpUnreachable(auth.reason) to ModelCandidates.Why.HARDWARE_UNREACHABLE
                is SnpAuth.Busy -> DcapOutcome.SnpBusy(auth.reason) to ModelCandidates.Why.HARDWARE_BUSY
                is SnpAuth.Fault -> DcapOutcome.SnpLocalFault(auth.reason, auth.engineUnavailable) to if (auth.engineUnavailable) ModelCandidates.Why.ENGINE_UNAVAILABLE else ModelCandidates.Why.LOCAL_FAULT
                is SnpAuth.RevocationUnchecked -> DcapOutcome.SnpRevocationUnchecked(auth.reason) to ModelCandidates.Why.REVOCATION_UNCHECKED
                is SnpAuth.CollateralUnusable -> DcapOutcome.SnpCollateralUnusable(auth.reason) to ModelCandidates.Why.COLLATERAL_UNUSABLE
                is SnpAuth.Verified -> error("a refusal is never a pass")
            }
            return ReportCheck(null, outcome ?: if (auth is SnpAuth.Failed) NearSdk.Outcome.HARD else NearSdk.Outcome.CANT, dcap, why = why, snp = auth, code = code, unanswered = auth is SnpAuth.Unreachable, retryAfterMs = wait, failures = failures)
        }

        /** A refusal of the SDK on [leg], in the shapes the gate reads. [NearSdk.outcome] is the verdict; this only finds its words. */
        internal fun failed(e: NearAIException, report: AttestationReport?, leg: NearSdk.Leg): ReportCheck {
            val outcome = NearSdk.outcome(e, leg)
            val words = e.cause?.message ?: e.message ?: e.code.value
            val unanswered = e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && e.details["reason"] in setOf("unreachable", "timeout")
            val wait = if (e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && e.details["reason"] == "busy") (e.details["retryAfterMs"] as? Number)?.toLong()?.coerceAtLeast(0) ?: 0 else null
            fun made(dcap: DcapOutcome, why: ModelCandidates.Why, snp: SnpAuth? = null) = ReportCheck(null, outcome, dcap, null, why, snp, e.code, unanswered, wait, failures = listOf(NearFailure.of(e, leg, snp)))
            if (e.code !in ABOUT_THE_QUOTE) {
                val amd = report?.isSnp == true
                // an answer that is no report, or names no TLS key: nothing was read, so nothing is said of the hardware
                if (report == null) return made(DcapOutcome.OtherCheckFailed(e.code.value), ModelCandidates.Why.LOCAL_FAULT)
                // nothing about the evidence was decided (an answer or an input the SDK doesn't read, a code this build doesn't know)
                if (outcome != NearSdk.Outcome.HARD) return if (amd) made(DcapOutcome.SnpLocalFault(words), ModelCandidates.Why.LOCAL_FAULT, SnpAuth.Fault(words)) else made(DcapOutcome.LocalFault(words), ModelCandidates.Why.LOCAL_FAULT)
                return made(DcapOutcome.OtherCheckFailed(e.code.value), when (e.code) {
                    ErrorCode.BINDING_NONCE_MISMATCH -> ModelCandidates.Why.NONCE
                    // the action log is not the one the manager's quote signs: what runs is not what the hardware vouches for
                    ErrorCode.BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH, ErrorCode.BINDING_COMPOSE_MANAGER_BOOT_MISMATCH, ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH -> ModelCandidates.Why.MR_CONFIG
                    ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, ErrorCode.MEASUREMENT_RTMR3_MISMATCH -> ModelCandidates.Why.BOOT_LOG
                    else -> ModelCandidates.Why.KEY_NOT_IN_QUOTE
                }, if (amd) SnpAuth.Failed(e.code.value) else null)
            }
            if (report?.isSnp == true) {
                val attached = runCatching { SnpEvidence.decode(report.dstackAttestation).certChain.size == 2 }.getOrDefault(false)
                // the compose manager of an SEV-SNP guest would be a TDX quote's words here; near.ai's have none
                val auth = NearSdkAmd.refused(e, attached)
                return amd(auth, outcome, e.code, wait, listOf(NearFailure.of(e, leg, auth)))
            }
            val raw = report?.intelQuote?.removePrefix("0x")?.hexToBytesOrNull() ?: ByteArray(0)
            val pck = runCatching { PckCertInfo.from(QuoteParser.parse(raw)) }.getOrNull()
            val dcap = NearSdkTdx.refused(e, raw, pck?.fmspc ?: "", leg)
            return made(dcap, when (dcap) {
                is DcapOutcome.LocalFault -> if (dcap.engineUnavailable) ModelCandidates.Why.ENGINE_UNAVAILABLE else ModelCandidates.Why.LOCAL_FAULT
                is DcapOutcome.RevocationUnchecked -> ModelCandidates.Why.REVOCATION_UNCHECKED
                is DcapOutcome.CollateralMissing, is DcapOutcome.CollateralOutage -> ModelCandidates.Why.HARDWARE_UNREACHABLE
                DcapOutcome.DebugTD, is DcapOutcome.Verified -> ModelCandidates.Why.QUOTE_POLICY
                else -> ModelCandidates.Why.QUOTE_INVALID
            })
        }
    }
}

object NearKeyOffer {
    private val REFUSED_PARAMETERS = setOf("key_mode", "signing_algo")

    fun isNotOffered(e: NearAIException, said: ByteArray?): Boolean {
        if (e.code != ErrorCode.API_HTTP_STATUS || (e.details["status"] as? Number)?.toInt() != 400 || said == null) return false
        val error = runCatching { Json.parseToJsonElement(String(said, Charsets.UTF_8)).jsonObject["error"] as? JsonObject }.getOrNull() ?: return false
        fun s(k: String) = (error[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        return s("type") == "invalid_request_error" && s("param") in REFUSED_PARAMETERS
    }
}

/**
 * What the SDK measured for a listed SEV-SNP report whose every check passed ([VerifiedAttestation.deployment]), as the proof
 * [ModelCandidates.checkSnp] asks its deployment of: for that attestation and that compose only.
 */
internal class VerifiedReportProof(override val attestationHex: String, private val appCompose: String, private val measured: RuntimeMeasurements) : SnpProof {
    override fun deployment(attestationHex: String, appCompose: String): SnpDeployment {
        if (attestationHex != this.attestationHex || appCompose != this.appCompose) throw SnpException(NearSdkSnp.MISPAIRED)
        return SnpDeployment(
            measured.composeHash?.lowercase() ?: throw SnpException("near.ai's verifier measured no compose hash"),
            measured.snpLaunchMeasurement?.lowercase() ?: throw SnpException("near.ai's verifier measured no sev-snp launch"),
            measured.osImageHash?.lowercase())
    }
}

/**
 * [AttestationHttp] and [AttestationHttpCapturing] as the SDK's transport, for a caller that hands the fetch its own HTTP (tests, the live
 * smoke run). A pin is held to the peer [capturing] reports, and a seam learns its peer only with the answer: the request, its key
 * included, has reached [capturing] by then, and what is refused is the answer. So this is no transport for a real connection (security
 * review, 2026-12-23: it said a seam "never sees a key"). The app's fetch never comes here: its reports ride [OkHttpTransport], which holds
 * the pin in the handshake ([AttestationService.openFetchHttp]), and the default seam under [AttestationService.fetch] is a client that
 * refuses any key for near.ai before it connects ([ai.teemoon.providers.NearKeyWire.noKeyToNear]). A test that counts who saw the key checks
 * the pin before it calls this (the tests' NearKit).
 */
internal class SeamTransport(private val capturing: AttestationHttpCapturing) : HttpTransport {
    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
    override suspend fun send(request: TransportRequest): TransportResponse {
        val pin = request.pinnedSpkiSha256?.toHex()
        val headers = request.headers.associate { it.first to it.second }
        val (answer, hint) = RetryHint.hinted { capturing(request.url, headers) }
        val (status, body, peer) = answer
        if (pin != null && !pin.equals(peer, ignoreCase = true)) throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        if (body.size > request.maxResponseBytes) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE, mapOf("limit" to request.maxResponseBytes))
        val retry = when (hint) {
            RetryAfter.Absent -> emptyList()
            is RetryAfter.Delay -> listOf("Retry-After-Ms" to "${hint.ms}")
            RetryAfter.TooLong -> listOf("Retry-After" to "3600")
            RetryAfter.Unreadable -> listOf("Retry-After" to "soon")
        }
        return TransportResponse(status, HttpHeaders(retry), body, peer?.hexToBytesOrNull())
    }
}
