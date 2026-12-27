// written beside iOS's NearKept.swift (docs/SDK_ADOPTION.md, section 15, 2026-12-24).
//
// Intel's and AMD's documents, kept by teemoon between launches, under near.ai's shared SDK. The SDK kept them itself until 2026-12-24; near.ai's
// own SDKs keep nothing between launches, and it is being cut down to what they have.
package ai.teemoon.confidential

import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.NearAIHosts
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.TransportResponse
import ai.teemoon.nearai.TransportStreamingResponse
import ai.teemoon.nearai.verifier.RejectionCode
import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * The rule (the maintainer's, 2026-12-17 and 2026-12-22; the iPhone's NearKept.swift has the same): a kept document is asked for again once it is an hour old (AMD's certificates: thirty
 * days); while its service cannot be reached, does not answer in time or says 429, the kept copy stands in, however old. Any other answer is the
 * service's answer (403, 404, 5xx) and is handed on. Nothing here decides whether a document is good: the SDK hands every one to near.ai's
 * verifier module on every use, and the module holds it to its signature and to its own end date at that moment.
 *
 * "In time" is six seconds, once ([PATIENCE]): then the service's other documents stand in at once for half a minute ([QUIET_MS]).
 *
 *  - Nothing is written until a verification passed with it ([checked] writes; [send] only holds it in memory).
 *  - A kept document a verification refused is removed and asked for once more, unless the refusal is of the evidence alone
 *    ([mayBeTheDocuments]): else whoever can show the app a bad report empties its files.
 *
 * Several checks run at once and share documents: nothing here is cleared when a check begins.
 *
 * near.ai's verifiers remember a document for 30 seconds after a check passed with it. A copy that stood in is remembered like any other: within
 * those 30 seconds the next check asks nobody (the maintainer's side, 2026-12-24), and [Checked.stoodIn] still names it.
 */
class KeptDocuments internal constructor(
    private val network: HttpTransport,
    private val shelf: Shelf,
    private val now: () -> Instant,
    /** Makes a layer below that shares answers forget them ([AskedOnce.forget]), so that asking again reaches the service. */
    private val forgetShared: () -> Unit = {},
    /** Which requests are for a document, and of which kind; null is passed on untouched. */
    private val kindOf: (url: String) -> Kind? = ::kindOf,
    private val patience: kotlin.time.Duration = PATIENCE,
    /** A clock nobody sets, for [QUIET_MS]. */
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : HttpTransport {
    enum class Kind(val askAgainAfter: Duration) {
        /** Intel's four documents and AMD's revocation list. */
        REVOCABLE(Duration.ofHours(1)),
        /** AMD's certificates for one chip and its chain. */
        CERTIFICATE(Duration.ofDays(30)),
    }

    private enum class Came { NETWORK, KEPT, STOOD_IN }

    /** One document as its service sent it: the body, and the headers that carry its issuer chain. */
    class Kept(val headers: List<Pair<String, String>>, val body: ByteArray, val storedAt: Instant) {
        internal fun sameDocument(other: Kept) = headers == other.headers && body.contentEquals(other.body)
    }

    /** Where copies are kept ([KeptFiles]). Untrusted: whatever is read from it is verified by the module before it counts. */
    interface Shelf {
        suspend fun load(url: String): Kept?
        suspend fun save(url: String, kept: Kept)
        suspend fun remove(url: String)
    }

    /** [stoodIn]: the documents of this check that are, or may be, copies past their hour. The app's own record: the SDK is not told. */
    class Checked<T> internal constructor(val value: T, val stoodIn: Set<String>)

    /** What the SDK was last handed for one address. [documents]: how many different ones so far. [refused]: a check that used it was refused, so no other check writes it. */
    private class Handed(val kept: Kept, val how: Came, val at: Instant, val documents: Int, val lastStoodIn: Instant?, val refused: Boolean = false)

    private val lock = Any()
    private val handed = HashMap<String, Handed>()

    /** The service said "wait": until when, and how often in a row. */
    private class Hold(val until: Instant, val strikes: Int)
    private val holds = HashMap<String, Hold>()
    private val quietUntil = HashMap<Service, Long>()

    /** How many running checks use a document, and what arrived for one of them that no check has passed with yet. */
    private val inUse = HashMap<String, Int>()
    private val arrived = HashMap<String, Kept>()

    /** Intel's two hosts are one service. */
    private enum class Service { INTEL, AMD }
    private fun service(url: String) = if (url.startsWith("${NearAIHosts.AMD_KDS}/")) Service.AMD else Service.INTEL

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = network.stream(request)

    override suspend fun send(request: TransportRequest): TransportResponse {
        val kind = if (request.method == "GET") kindOf(request.url) else null
        kind ?: return network.send(request)
        val url = request.url
        // to the millisecond, as the files keep it: the copy read back is then the one that was written
        val at = now().truncatedTo(ChronoUnit.MILLIS)
        // A copy stored "in the future" is never used: the clock was set back, or the file was written by someone else. Nor one the caller would not take from the service.
        suspend fun copy(at: Instant) = shelf.load(url)?.takeIf { !it.storedAt.isAfter(at) && it.body.size <= request.maxResponseBytes }
        val kept = copy(at)
        // The service said "wait": it is not asked before that time is over, copy or none.
        val waitMs = synchronized(lock) { holds[url] }?.let { Duration.between(at, it.until).toMillis() } ?: 0
        if (kept == null) {
            // the SDK is told what the service said: busy, not out of reach
            // or came for another check that is still at its maths: the SDK joins requests only while one is out
            justArrived(url, request)?.let { return it }
            if (waitMs > 0) return TransportResponse(429, HttpHeaders(listOf("Retry-After" to "${(waitMs + 999) / 1000}")), ByteArray(0))
            val answer = network.send(request)
            noteBusy(url, answer, at)
            return if (answer.status == 429) heldNow(url, request, kind, ::copy) ?: answer else answered(url, at, answer)
        }
        if (Duration.between(kept.storedAt, at) < kind.askAgainAfter) return hand(url, kept, Came.KEPT)
        if (waitMs > 0) return hand(url, kept, Came.STOOD_IN)
        val service = service(url)
        if (synchronized(lock) { quietUntil[service] }?.let { clockMs() < it } == true) return hand(url, kept, Came.STOOD_IN)
        val answer = try {
            // The SDK ends a download after request.timeout, and what stands in must be there before that: a service that takes the
            // request and says nothing is an outage too.
            withTimeoutOrNull(minOf(patience, request.timeout * 4 / 5)) { network.send(request) }
                ?: null.also { synchronized(lock) { quietUntil[service] = clockMs() + QUIET_MS } }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()   // this download's own cancel; a request ended by anything else brought no answer
            null
        } catch (e: Exception) {
            // An answer that could not be used (too long, a request that could not be built) is not an outage.
            if (e is NearAIException && e.code != ErrorCode.API_TRANSPORT_FAILED) throw e
            null
        } ?: return hand(url, kept, Came.STOOD_IN)
        noteBusy(url, answer, at)
        if (answer.status == 429) return heldNow(url, request, kind, ::copy) ?: hand(url, kept, Came.STOOD_IN)
        // Any other answer of the service is the service's answer: 403, 404 and 500 are not an outage.
        return answered(url, at, answer)
    }

    /** The service's own wait, an hour at most; with none named 10 s, doubled for each 429 in a row up to two minutes. */
    private fun noteBusy(url: String, answer: TransportResponse, at: Instant): Unit = synchronized(lock) {
        if (answer.status != 429) { holds.remove(url); return }
        val strikes = (holds[url]?.strikes ?: 0) + 1
        val named = RetryAfter.named(answer.headers["Retry-After-Ms"], answer.headers["Retry-After"], at.toEpochMilli())
        holds[url] = Hold(at.plusMillis(named?.coerceAtMost(3_600_000) ?: minOf(10_000L shl minOf(strikes - 1, 4), 120_000)), strikes)
    }

    /** What is held now that the service said "busy": another part of the check may have got the document, and written it, while this one waited for its answer (2026-12-24). */
    private suspend fun heldNow(url: String, request: TransportRequest, kind: Kind, copy: suspend (Instant) -> Kept?): TransportResponse? {
        val at = now()
        val kept = copy(at)
        if (kept != null && Duration.between(kept.storedAt, at) < kind.askAgainAfter) return hand(url, kept, Came.KEPT)
        return justArrived(url, request) ?: kept?.let { hand(url, it, Came.STOOD_IN) }
    }

    /** The service's own answer to another check that is still running: not written yet, since none has passed with it. */
    private fun justArrived(url: String, request: TransportRequest): TransportResponse? =
        synchronized(lock) { arrived[url] }?.takeIf { it.body.size <= request.maxResponseBytes }?.let { hand(url, it, Came.NETWORK) }

    private fun answered(url: String, at: Instant, answer: TransportResponse): TransportResponse {
        if (answer.status != 200) return answer
        val headers = answer.headers.filter { (name, _) -> name.endsWith("-Issuer-Chain", ignoreCase = true) }
        val kept = Kept(headers, answer.body, at)
        synchronized(lock) { if (url in inUse) arrived[url] = kept }
        record(url, kept, Came.NETWORK)
        return answer
    }

    private fun hand(url: String, kept: Kept, how: Came): TransportResponse {
        record(url, kept, how)
        return TransportResponse(200, HttpHeaders(kept.headers), kept.body)
    }

    private fun record(url: String, kept: Kept, how: Came) = synchronized(lock) {
        val before = handed[url]
        val documents = (before?.documents ?: 0) + if (before?.kept?.sameDocument(kept) == true) 0 else 1
        val at = now()
        handed[url] = Handed(kept, how, at, documents, if (how == Came.STOOD_IN) at else before?.lastStoodIn)
    }

    /**
     * Runs one verification whose documents are [urls] (the app reads them off the report before anything is asked). Passed: what
     * arrived for it is written. Refused with a kept copy in play: the copies are removed and the verification runs once more, which
     * asks the services; if they cannot be reached, the answer is the SDK's "collateral unavailable". Ended on a busy service with every
     * document held by then: it runs once more with those.
     */
    suspend fun <T> checked(urls: Set<String>, verify: suspend () -> T): Checked<T> {
        synchronized(lock) { for (url in urls) inUse[url] = (inUse[url] ?: 0) + 1 }
        try {
            return tried(urls, verify)
        } catch (e: Throwable) {
            // Whatever failed, nobody is handed what it failed with.
            synchronized(lock) { arrived.keys.removeAll(urls) }
            throw e
        } finally {
            synchronized(lock) { for (url in urls) if (inUse.getValue(url) > 1) inUse[url] = inUse.getValue(url) - 1 else { inUse.remove(url); arrived.remove(url) } }
        }
    }

    /** Every one of [urls] is held now: a check with them asks nobody for a document it lacks. */
    internal suspend fun holds(urls: Set<String>): Boolean { val at = now(); return urls.isNotEmpty() && urls.all { url -> shelf.load(url)?.let { !it.storedAt.isAfter(at) } == true } }

    private suspend fun <T> tried(urls: Set<String>, verify: suspend () -> T): Checked<T> {
        val before = snapshot(urls)
        try {
            return passed(urls, before, verify())
        } catch (e: NearAIException) {
            if (busy(e)) { if (!holds(urls)) throw e; val again = snapshot(urls); return passed(urls, again, verify()) }
            if (!mayBeTheDocuments(e)) throw e
            val used = snapshot(urls).filter { (url, last) -> inPlay(last, before[url]) }
            synchronized(lock) { for ((url, last) in used) if (handed[url] === last && last.how == Came.NETWORK) handed[url] = Handed(last.kept, last.how, last.at, last.documents, last.lastStoodIn, refused = true) }
            val copies = used.filter { (_, last) -> last.how != Came.NETWORK }
            if (copies.isEmpty()) throw e
            // only the copy that was refused: another check may have fetched a new one meanwhile
            for ((url, last) in copies) if (shelf.load(url)?.storedAt == last.kept.storedAt) shelf.remove(url)
            synchronized(lock) { arrived.keys.removeAll(used.keys) }
            forgetShared()
        }
        val again = snapshot(urls)
        return passed(urls, again, verify())
    }

    private fun snapshot(urls: Set<String>): Map<String, Handed> = synchronized(lock) { urls.mapNotNull { url -> handed[url]?.let { url to it } }.toMap() }

    /**
     * Whether what was last handed out may be what this check used: handed out during it, or up to [SDK_MEMORY] before. near.ai's
     * verifiers remember a document for 30 seconds after a verification passed with it (go/verified_cache.go, verifiedTTL) and then
     * ask nobody.
     */
    private fun inPlay(last: Handed, before: Handed?) = last !== before || Duration.between(last.at, now()) < SDK_MEMORY

    private suspend fun <T> passed(urls: Set<String>, before: Map<String, Handed>, value: T): Checked<T> {
        val last = snapshot(urls)
        for ((url, it) in last) {
            // Two different documents during one check: this check cannot say which of them it passed with, so it writes neither.
            if (it.how == Came.NETWORK && !it.refused && it.documents - (before[url]?.documents ?: 0) <= 1 && shelf.load(url)?.storedAt != it.kept.storedAt) shelf.save(url, it.kept)
        }
        val at = now()
        return Checked(value, last.filter { (url, it) ->
            it.lastStoodIn != null && (it.lastStoodIn != before[url]?.lastStoodIn || it.how == Came.STOOD_IN && Duration.between(it.at, at) < SDK_MEMORY)
        }.keys)
    }

    companion object {
        private val SDK_MEMORY: Duration = Duration.ofSeconds(30)

        /**
         * How long a service may leave a request unanswered before the kept copy stands in. With no copy the SDK's own limit holds. A send waits
         * 15 s for its key, and the reports and the modules need their share of that.
         */
        internal val PATIENCE = 6.seconds

        /**
         * Once a service left one request unanswered, its other documents that have a copy stand in at once for this long. The SDK asks for Intel's
         * root list only after the others, and one check follows another: a wait for each held one check for 28 s (measured 2026-12-24). Never for
         * a failure that came at once: the next try of a phone back online asks.
         */
        internal const val QUIET_MS = 30_000L

        /** The service said "wait" for a document. Nothing was decided about the evidence. */
        private fun busy(e: NearAIException) = e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && e.details["reason"] == "busy"

        /** Intel's and AMD's documents by their address; every other request is nobody's document. */
        fun kindOf(url: String): Kind? = when {
            url.startsWith("${NearAIHosts.INTEL_PCS}/") || url.startsWith("${NearAIHosts.INTEL_CERTIFICATES}/") -> Kind.REVOCABLE
            url.startsWith("${NearAIHosts.AMD_KDS}/") -> if (url.endsWith("/crl")) Kind.REVOCABLE else Kind.CERTIFICATE
            else -> null
        }

        /** The documents Intel is asked for to check a quote of this platform, as near.ai's SDK asks (S/IntelPcs.kt, `urls`; go/internal/dcap/collateral.go). */
        internal fun intels(pck: PckCertInfo): Set<String> = setOf(
            "${NearAIHosts.INTEL_PCS}/sgx/certification/v4/pckcrl?ca=${pck.ca}&encoding=der",
            "${NearAIHosts.INTEL_PCS}/tdx/certification/v4/tcb?fmspc=${pck.fmspc.uppercase()}",
            "${NearAIHosts.INTEL_PCS}/tdx/certification/v4/qe/identity?update=standard",
            "${NearAIHosts.INTEL_CERTIFICATES}/IntelSGXRootCA.der")

        /** AMD's for one report: the revocation list; with no certificates attached also the chip's certificate and the chain. */
        internal fun amds(vcekPath: String, attached: Boolean): Set<String> =
            (listOf(NearSdkAmd.CRL_PATH) + if (attached) emptyList() else listOf(vcekPath, NearSdkAmd.CHAIN_PATH)).mapTo(HashSet()) { NearAIHosts.AMD_KDS + it }

        /** Those of an SEV-SNP [report]; none when it can't be read. */
        internal fun amds(report: AttestationReport): Set<String> =
            runCatching { SnpEvidence.decode(report.dstackAttestation).let { amds(it.report.vcekPath, attached = it.certChain.size == 2) } }.getOrDefault(emptySet())

        /**
         * Whether a refusal may be the kept documents' fault, so that asking for them again could change the answer. The SDK's own rule
         * (IntelRefusal and AmdCpuVerifier.mayBeTheStoredCollateral): not when the module could not run (the cause is then none of
         * these), and not when it refused the evidence whatever the documents. Words it does not know: yes, because the files are
         * untrusted. It holds for quotes that carry their own certificate chain, the only ones teemoon checks.
         *
         * A document that could not be read, or is too long, never reached the module: the SDK then says "unavailable" and names the piece. With no
         * piece named it is the quote's own fields, which no document changes.
         */
        fun mayBeTheDocuments(e: NearAIException): Boolean {
            if (e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE) return e.details["reason"] == "body_too_large" || (e.details["reason"] == "invalid" && e.details["collateral"] != null)
            if (e.code != ErrorCode.QUOTE_VERIFICATION_FAILED) return false
            val cause = e.cause
            if (cause is VerifierException.InputTooLarge) return true
            if (cause !is VerifierException.Rejected) return cause is VerifierException.Check || cause is VerifierException.InvalidInput
            if (cause.code == RejectionCode.REPORT_SIGNATURE_INVALID) return false
            val words = cause.message
            return OF_THE_QUOTE_ALONE.none { words == it || words.startsWith("$it: ") }
        }

        /** Each is text of the pinned dcap.wasm (KeptDocumentsRuleTest). */
        internal val OF_THE_QUOTE_ALONE = listOf(
            "Failed to decode quote", "Unsupported DCAP quote version", "Unknown QE vendor ID", "Unsupported TEE type",
            "SGX TEE quote must have version 3", "TDX TEE quote must have version 4 or 5", "Unsupported DCAP attestation key type",
            "Invalid QE auth data length", "QE report hash mismatch", "ISV enclave report signature is invalid",
            "Debug mode is enabled", "TD profiling is enabled", "Reserved bits in TD attributes are set", "TD migration is enabled",
            "SERVTD_EXT is enabled", "SEPT_VE_DISABLE is not enabled", "Invalid MR service TD",
            "Signature is invalid for qe_report in quote", "Failed to decode QE report",
        )
    }
}

/**
 * One check over this environment, with the documents of [urls] kept, standing in or asked for again as [KeptDocuments] says. Every check of a quote
 * or a report goes through here; an environment whose transport keeps nothing (a test's) runs the check and no more.
 */
internal suspend fun <T> SdkEnvironment.keptDocuments(urls: Set<String>, log: (String) -> Unit, verify: suspend (SdkEnvironment) -> T): KeptDocuments.Checked<T> {
    val checked = (transport as? KeptDocuments)?.checked(urls) { verify(this) } ?: KeptDocuments.Checked(verify(this), emptySet())
    // how many, never which: an address names a platform or a chip
    if (checked.stoodIn.isNotEmpty()) log("[sdk] a service can't be reached: checked with ${checked.stoodIn.size} of the documents kept here")
    return checked
}

/** Copies that last as long as the process: what a check that nobody wired uses, and a test's files. */
internal class KeptInMemory : KeptDocuments.Shelf {
    val kept = ConcurrentHashMap<String, KeptDocuments.Kept>()
    override suspend fun load(url: String) = kept[url]
    override suspend fun save(url: String, kept: KeptDocuments.Kept) { this.kept[url] = kept }
    override suspend fun remove(url: String) { kept.remove(url) }
}

/**
 * One file per address in [directory], named by the address's SHA-256, written beside and renamed into place. A file that does not read, or whose
 * document is over 16 MiB (the SDK's own bound on one), is no copy. Nothing that goes wrong here fails a check: a document that is not kept is asked for.
 */
internal class KeptFiles(private val directory: File) : KeptDocuments.Shelf {
    override suspend fun load(url: String): KeptDocuments.Kept? = withContext(Dispatchers.IO) {
        try { file(url).takeIf { it.isFile && it.length() <= MAX_BODY + MAX_HEAD }?.let(::read) } catch (e: IOException) { null }
    }

    private fun read(file: File): KeptDocuments.Kept? = DataInputStream(file.inputStream().buffered()).use { from ->
        if (from.readUTF() != FORM) return null
        val storedAt = from.readLong().takeIf { it in 0..MAX_STORED_AT }?.let(Instant::ofEpochMilli) ?: return null
        val headers = List(from.readInt().takeIf { it in 0..MAX_HEADERS } ?: return null) { from.readUTF() to from.readUTF() }
        val size = from.readInt().takeIf { it in 0..MAX_BODY && it <= file.length() } ?: return null
        KeptDocuments.Kept(headers, ByteArray(size).also(from::readFully), storedAt).takeIf { from.read() == -1 }
    }

    override suspend fun save(url: String, kept: KeptDocuments.Kept): Unit = withContext(Dispatchers.IO) {
        if (kept.body.size > MAX_BODY || kept.headers.size > MAX_HEADERS) return@withContext
        try {
            directory.mkdirs()
            val bytes = ByteArrayOutputStream(kept.body.size + 256).also { DataOutputStream(it).run {
                writeUTF(FORM); writeLong(kept.storedAt.toEpochMilli()); writeInt(kept.headers.size)
                kept.headers.forEach { (name, value) -> writeUTF(name); writeUTF(value) }
                writeInt(kept.body.size); write(kept.body)
            } }.toByteArray()
            val beside = File.createTempFile("kept", BESIDE, directory)
            try { beside.writeBytes(bytes); beside.renameTo(file(url)) } finally { beside.delete() }
            // what a crash left half-written
            directory.listFiles { f -> f.name.endsWith(BESIDE) && System.currentTimeMillis() - f.lastModified() > TEN_MINUTES }?.forEach { it.delete() }
        } catch (e: IOException) { /* not kept: the next launch asks */ }
    }

    override suspend fun remove(url: String) { withContext(Dispatchers.IO) { file(url).delete() } }

    internal fun file(url: String) = File(directory, MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8)).toHex())

    private companion object {
        const val FORM = "teemoon-kept-1"
        const val BESIDE = ".tmp"
        const val MAX_BODY = 16 shl 20
        const val MAX_HEAD = 1L shl 20
        const val MAX_HEADERS = 8
        const val MAX_STORED_AT = 253_402_300_799_999L   // the end of the year 9999
        const val TEN_MINUTES = 10 * 60_000L
    }
}
