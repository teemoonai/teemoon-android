// ports: iOS port pending (1.2.2) (backlog #10 part 2: the values the re-verify card shows)
//        teemoon/Inference/HTTPClient.swift (iOS v1.2.1; the fetch legs' answering address: LegMetricsTap → an OkHttp EventListener here)
//
// The raw values a re-verify card shows (docs/REVERIFY.md "What's stored"), per context, in memory. Display only: nothing
// that decides a send, a verdict or a re-check may read them (VerifyValuesGateGuardTest). Never store a body, a key or a
// nonce here.
package ai.teemoon.confidential

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One leg's last answer in a fetch: the host, the address that answered, its HTTP status or error class. */
data class LegRecord(val leg: VerifyLeg, val host: String, val remoteAddress: String? = null, val status: TransportStatus? = null)

/** Why near.ai's enclave list didn't load (catalogue `listFailure`). */
enum class ListFailure { UNREACHABLE, STATUS, EMPTY, OVER8, OVER4MB, TIMEOUT }

/** What one fetch's legs answered (catalogue `server`, `legStatus`, `listFailure`). */
data class FetchValues(val legs: List<LegRecord> = emptyList(), val listFailure: ListFailure? = null) {
    fun legs(leg: VerifyLeg): List<LegRecord> = legs.filter { it.leg == leg }
}

/** The recipe hash pair (catalogue `recipeDigests`, row 27): what the action log pinned and what the file hashed to. */
data class RecipeDigests(
    val pinned: String,
    /** null when the file couldn't be fetched (row 28). */
    val fetched: String?,
    val commit: String,
    val path: String,
)

/** Everything the current context's last run recorded beside its verdicts. */
data class VerifyValues(
    val fetch: FetchValues? = null,
    val dcap: RecordDcapOutcome? = null,
    /** [VerifyLeg.Model] and [VerifyLeg.Listed]. */
    val nras: Map<VerifyLeg, NrasOutcome> = emptyMap(),
    val tlsProbe: TlsProbeCheck? = null,
    val recipe: RecipeDigests? = null,
) {
    /** Catalogue `failedLeg` for the DCAP rows (31-38). */
    val dcapFailedLeg: VerifyLeg? get() = dcap?.failedLeg?.first
}

/**
 * Collects one fetch's leg answers. Bound for the fetch's coroutines as a context element (iOS: a TaskLocal); AttestationService
 * wraps each leg's client in [LegRecordingHttp] only while one is bound, and the production client attaches its
 * [LegConnectionTap] only then. Thread-safe: the legs run concurrently.
 */
class FetchLegLog : AbstractCoroutineContextElement(FetchLegLog) {
    companion object Key : CoroutineContext.Key<FetchLegLog> {
        /** The log bound for the calling coroutine, or null outside a recorded fetch. */
        suspend fun current(): FetchLegLog? = currentCoroutineContext()[FetchLegLog]
    }

    /** The leg whose request is on the wire, for the production client's connection tap (iOS `FetchLegLog.leg`). */
    class Leg(val leg: VerifyLeg) : AbstractCoroutineContextElement(Leg) {
        companion object Key : CoroutineContext.Key<Leg>
    }

    private var values = FetchValues()

    fun note(leg: VerifyLeg, host: String, status: TransportStatus) = synchronized(this) {
        val legs = values.legs.toMutableList()
        val i = legs.indexOfLast { it.leg == leg && it.host == host }
        if (i >= 0) legs[i] = legs[i].copy(status = status) else legs += LegRecord(leg, host, status = status)
        values = values.copy(legs = legs)
    }

    fun note(leg: VerifyLeg, host: String, remoteAddress: String) = synchronized(this) {
        val legs = values.legs.toMutableList()
        val i = legs.indexOfLast { it.leg == leg && it.host == host }
        if (i >= 0) legs[i] = legs[i].copy(remoteAddress = remoteAddress) else legs += LegRecord(leg, host, remoteAddress = remoteAddress)
        values = values.copy(legs = legs)
    }

    fun note(listFailure: ListFailure) = synchronized(this) { values = values.copy(listFailure = listFailure) }

    val snapshot: FetchValues get() = synchronized(this) { values }

    /** The list leg's failure read off its last answer, when nothing more specific was noted. */
    fun settleListFailure(listLoaded: Boolean) = synchronized(this) {
        if (listLoaded) { values = values.copy(listFailure = null); return@synchronized }
        if (values.listFailure != null) return@synchronized
        val failure = when (val status = values.legs.lastOrNull { it.leg == VerifyLeg.EnclaveList }?.status) {
            is TransportStatus.Http -> if (status.status >= 300) ListFailure.STATUS else ListFailure.EMPTY   // a 2xx that gave no usable list
            is TransportStatus.Transport -> when (status.name) {
                "tooLarge" -> ListFailure.OVER4MB
                "timedOut" -> ListFailure.TIMEOUT
                else -> ListFailure.UNREACHABLE
            }
            null -> ListFailure.TIMEOUT   // no answer inside the 15 s cap
        }
        values = values.copy(listFailure = failure)
    }
}

/**
 * Forwards every call unchanged and notes the answer's status (or error class) for its leg. It keeps both client capabilities
 * the fetch asks for by type, answering them exactly as [AttestationService] would for the wrapped client: a capped GET on a
 * client that can't cap checks the size afterwards, and a capturing GET on a client that can't capture captures nothing.
 */
class LegRecordingHttp private constructor(
    private val base: AttestationHttp,
    private val leg: VerifyLeg,
    private val log: FetchLegLog,
) : suspend (String, Map<String, String>) -> Pair<Int, ByteArray>, AttestationService.LimitedHttp, AttestationService.CapturingHttp {

    companion object {
        /** [base] itself when no log is bound: nothing is wrapped outside a recorded fetch. */
        suspend fun wrap(base: AttestationHttp, leg: VerifyLeg): AttestationHttp {
            val log = FetchLegLog.current() ?: return base
            return LegRecordingHttp(base, leg, log)
        }

        /** The gateway's capturing client, recorded the same way; [base] itself when no log is bound. */
        suspend fun wrapCapturing(base: AttestationHttpCapturing, leg: VerifyLeg): AttestationHttpCapturing {
            val log = FetchLegLog.current() ?: return base
            return { u, h -> recorded(log, leg, u) { base(u, h) }.also { log.note(leg, host(u), TransportStatus.Http(it.first)) } }
        }

        private fun host(url: String): String = runCatching { URI(url).host }.getOrNull() ?: ""

        private suspend fun <T> recorded(log: FetchLegLog, leg: VerifyLeg, url: String, call: suspend () -> T): T =
            try { withContext(FetchLegLog.Leg(leg)) { call() } } catch (e: Throwable) { log.note(leg, host(url), TransportStatus.of(e)); throw e }
    }

    override suspend fun invoke(url: String, headers: Map<String, String>): Pair<Int, ByteArray> =
        recorded(log, leg, url) { base(url, headers) }.also { log.note(leg, host(url), TransportStatus.Http(it.first)) }

    override suspend fun getLimited(url: String, headers: Map<String, String>, limit: Int): Pair<Int, ByteArray> =
        recorded(log, leg, url) {
            if (base is AttestationService.LimitedHttp) base.getLimited(url, headers, limit)
            else base(url, headers).also { if (it.second.size > limit) throw HttpBodyTooLarge() }
        }.also { log.note(leg, host(url), TransportStatus.Http(it.first)) }

    override suspend fun getCapturingPeer(url: String, headers: Map<String, String>): Triple<Int, ByteArray, String?> =
        recorded(log, leg, url) {
            if (base is AttestationService.CapturingHttp) base.getCapturingPeer(url, headers)
            else base(url, headers).let { Triple(it.first, it.second, null) }
        }.also { log.note(leg, host(url), TransportStatus.Http(it.first)) }
}

/**
 * The address that answered a recorded leg (catalogue `server`): an OkHttp [EventListener] the production attestation client
 * attaches ONLY inside a recorded fetch ([forCall]), so every other request goes out exactly as before. It observes; it never
 * changes the request, the connection or its trust.
 */
class LegConnectionTap(private val log: FetchLegLog, private val leg: VerifyLeg) : EventListener() {
    companion object {
        /** null outside a recorded fetch, so the caller keeps its client untouched. */
        suspend fun forCall(): LegConnectionTap? {
            val context = currentCoroutineContext()
            val log = context[FetchLegLog] ?: return null
            val leg = context[FetchLegLog.Leg]?.leg ?: return null
            return LegConnectionTap(log, leg)
        }

        /** [client] itself when [tap] is null; otherwise the same client (pool, dispatcher, trust) with the tap listening. */
        fun client(client: OkHttpClient, tap: LegConnectionTap?): OkHttpClient =
            if (tap == null) client else client.newBuilder().eventListener(tap).build()
    }

    private fun note(call: Call, address: InetSocketAddress?) {
        val ip = address?.address?.hostAddress ?: return
        log.note(leg, call.request().url.host, ip)
    }

    /** A new connection: the address it reached. */
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) = note(call, inetSocketAddress)

    /** A pooled or new connection carrying this call. */
    override fun connectionAcquired(call: Call, connection: Connection) = note(call, connection.route().socketAddress)
}
