package ai.near.inference.testing

import ai.near.inference.ErrorCode
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.SdkClock
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import java.security.MessageDigest
import java.time.Instant
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Answers recorded exchanges and enforces pins and body limits as a real transport must. */
public class FixtureTransport @JvmOverloads constructor(
    exchanges: List<Exchange>,
    private val defaultPeerSpkiSha256: ByteArray? = null,
) : HttpTransport {
    public class Exchange(public val method: String, public val url: String, replies: List<Reply>) {
        internal val queue = ArrayDeque(replies)

        public constructor(method: String, url: String, vararg replies: Reply) : this(method, url, replies.toList())
    }

    public sealed class Reply {
        public class Response @JvmOverloads constructor(
            public val status: Int,
            public val headers: HttpHeaders = HttpHeaders(),
            body: ByteArray = ByteArray(0),
            peerSpkiSha256: ByteArray? = null,
        ) : Reply() {
            internal val body = body.copyOf()
            internal val peer = peerSpkiSha256?.copyOf()
        }

        public class Failure(public val error: Throwable) : Reply()

        public class Wait @JvmOverloads constructor(
            public val gate: kotlinx.coroutines.Deferred<Unit>,
            public val then: Reply,
            public val ignoresCancellation: Boolean = false,
        ) : Reply()
    }

    private val lock = Any()
    private val exchanges = exchanges.toList()
    private val written = mutableListOf<TransportRequest>()
    private val refusedRequests = mutableListOf<TransportRequest>()
    private val unexpectedRequests = mutableListOf<TransportRequest>()

    /** Requests that were written, in order. */
    public val requests: List<TransportRequest> get() = synchronized(lock) { written.toList() }

    /** Pinned requests refused before any byte was written. */
    public val refused: List<TransportRequest> get() = synchronized(lock) { refusedRequests.toList() }

    /** Requests no exchange matched. Assert that this is empty. */
    public val unexpected: List<TransportRequest> get() = synchronized(lock) { unexpectedRequests.toList() }

    public fun count(method: String, url: String): Int = requests.count { it.method == method && it.url == url }

    override suspend fun send(request: TransportRequest): TransportResponse {
        if (request.pinnedSpkiSha256 != null && !request.url.startsWith("https://", ignoreCase = true)) {
            synchronized(lock) { refusedRequests += request }
            throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "pinnedSpkiSha256")
        }
        val reply = take(request)
        return answer(request, reply)
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val response = send(request)
        val body = response.body
        val chunks = if (body.isEmpty()) emptyList() else body.toList().chunked(7).map { it.toByteArray() }
        return TransportStreamingResponse(response.status, response.headers, chunks.asFlow(), response.peerSpkiSha256)
    }

    private fun take(request: TransportRequest): Reply = synchronized(lock) {
        val exchange = exchanges.firstOrNull { it.method == request.method && it.url == request.url && it.queue.isNotEmpty() }
        if (exchange == null) {
            unexpectedRequests += request
            throw IllegalStateException("FixtureTransport: no exchange left for ${request.method} ${request.url}")
        }
        exchange.queue.removeFirst()
    }

    private suspend fun answer(request: TransportRequest, reply: Reply): TransportResponse {
        if (reply is Reply.Wait) {
            if (reply.ignoresCancellation) withContext(NonCancellable) { reply.gate.await() } else reply.gate.await()
            return answer(request, reply.then)
        }
        val pin = request.pinnedSpkiSha256
        val https = request.url.startsWith("https://", ignoreCase = true)
        val peer = when (reply) {
            is Reply.Response -> reply.peer ?: defaultPeerSpkiSha256
            else -> defaultPeerSpkiSha256
        }.takeIf { https }
        if (pin != null && (peer == null || !MessageDigest.isEqual(peer, pin))) {
            synchronized(lock) { refusedRequests += request }
            throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        }
        synchronized(lock) { written += request }
        return when (reply) {
            is Reply.Failure -> throw reply.error
            is Reply.Wait -> error("unreachable")
            is Reply.Response -> {
                if (reply.body.size > request.maxResponseBytes) {
                    throw NearAIException(ErrorCode.API_BODY_TOO_LARGE, mapOf("limit" to request.maxResponseBytes))
                }
                TransportResponse(reply.status, reply.headers, reply.body, peer)
            }
        }
    }
}

/** Fails every request. Use it where none may happen. */
public class BlockingTransport : HttpTransport {
    private val lock = Any()
    private val attempted = mutableListOf<TransportRequest>()

    public val attempts: List<TransportRequest> get() = synchronized(lock) { attempted.toList() }

    override suspend fun send(request: TransportRequest): TransportResponse = block(request)
    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = block(request)

    private fun block(request: TransportRequest): Nothing {
        synchronized(lock) { attempted += request }
        throw BlockedRequestException(request.method, request.url)
    }
}

public class BlockedRequestException(public val method: String, public val url: String) :
    IllegalStateException("BlockingTransport: $method $url was blocked")

/** A clock that moves only when told to. Sleeping advances it at once. */
public class FixedClock @JvmOverloads constructor(start: Instant = Instant.parse("2026-12-20T00:00:00Z")) : SdkClock {
    private class Waiter(val deadline: Long, val continuation: CancellableContinuation<Unit>)

    private val lock = Any()
    private var wall: Instant = start
    private var monotonic: Long = 1_000_000_000L
    private val recorded = mutableListOf<Duration>()
    private val waiters = LinkedHashSet<Waiter>()

    public val delays: List<Duration> get() = synchronized(lock) { recorded.toList() }

    public val pendingWaits: Int get() = synchronized(lock) { waiters.size }

    override fun now(): Instant = synchronized(lock) { wall }
    override fun monotonicNanos(): Long = synchronized(lock) { monotonic }

    override suspend fun delay(duration: Duration) {
        coroutineContext.ensureActive()
        synchronized(lock) { recorded += duration }
        advance(duration)
        yield()
    }

    public fun advance(duration: Duration) {
        require(!duration.isNegative()) { "a clock does not go back" }
        val due = synchronized(lock) {
            wall = wall.plusNanos(duration.inWholeNanoseconds)
            monotonic += duration.inWholeNanoseconds
            waiters.filter { it.deadline <= monotonic }.also { waiters.removeAll(it.toSet()) }
        }
        for (waiter in due) waiter.continuation.resume(Unit)
    }

    override suspend fun awaitMonotonic(nanos: Long) {
        coroutineContext.ensureActive()
        suspendCancellableCoroutine { continuation ->
            val waiter = Waiter(nanos, continuation)
            val dueNow = synchronized(lock) {
                if (monotonic >= nanos) true else { waiters += waiter; false }
            }
            if (dueNow) {
                continuation.resume(Unit)
            } else {
                continuation.invokeOnCancellation { synchronized(lock) { waiters -= waiter } }
            }
        }
    }

    public fun setWallClock(instant: Instant): Unit = synchronized(lock) { wall = instant }
}
