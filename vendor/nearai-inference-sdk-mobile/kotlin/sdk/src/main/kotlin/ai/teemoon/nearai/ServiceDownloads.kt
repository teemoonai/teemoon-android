package ai.teemoon.nearai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

public enum class CollateralUnavailableReason(public val code: String) {
    BUSY("busy"),

    UNREACHABLE("unreachable"),

    TIMEOUT("timeout"),

    HTTP_STATUS("http_status"),

    BODY_TOO_LARGE("body_too_large"),

    INVALID("invalid"),
}

internal class CollateralUnavailable(
    val reason: CollateralUnavailableReason,
    val service: String,
    val collateral: String?,
    val status: Int? = null,
    val retryAfter: Duration? = null,
    cause: Throwable? = null,
) : Exception("collateral unavailable: ${reason.code}", cause) {
    fun toNearAIException(): NearAIException {
        val details = LinkedHashMap<String, Any?>()
        details["reason"] = reason.code
        details["service"] = service
        collateral?.let { details["collateral"] = it }
        status?.let { details["status"] = it }
        retryAfter?.let { wait ->
            val nanos = wait.inWholeNanoseconds.coerceAtLeast(0)
            details["retryAfterMs"] = (nanos / 1_000_000 + if (nanos % 1_000_000 == 0L) 0 else 1).coerceAtMost(86_400_000L).toInt()
        }
        return NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, details, isRetryable = true, cause = cause ?: this)
    }

    companion object {
        fun error(error: Throwable): Throwable = when {
            error is CancellationException -> error
            error is CollateralUnavailable -> error.toNearAIException()
            error is NearAIException && error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE -> error
            else -> NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, isRetryable = true, cause = error)
        }
    }
}

/** Downloads from one collateral service under one budget, honoring its 429 holds. */
internal class ServiceDownloads(
    val service: String,
    private val holds: DownloadHolds,
    val budget: Duration,
    val maxBodyBytes: Int,
    private val retry: RetryRule,
    private val purpose: RequestPurpose,
    private val accepts: (Int) -> Boolean,
    private val transport: HttpTransport,
    private val clock: SdkClock,
    private val scope: CoroutineScope,
) {
    enum class RetryRule {
        NEVER,

        ONCE_WITHIN_BUDGET,
    }

    sealed class Outcome<out V> {
        class Response(val response: TransportResponse) : Outcome<Nothing>()

        class Verified<V>(val value: V) : Outcome<V>()
    }

    fun heldPastBudget(key: String, piece: String): CollateralUnavailable? {
        val held = holds.remaining(key) ?: return null
        if (held < budget) return null
        return failure(CollateralUnavailableReason.BUSY, piece, status = 429, retryAfter = held)
    }

    suspend fun <V : Any> download(
        url: String,
        key: String,
        piece: String,
        method: String = "GET",
        headers: HttpHeaders = HttpHeaders(),
        body: ByteArray? = null,
        maxBodyBytes: Int? = null,
        verified: suspend () -> V?,
    ): Outcome<V> {
        val deadline = clock.monotonicNanos() + budget.inWholeNanoseconds
        val exchange = Exchange(method, url, key, piece, headers, body, minOf(maxBodyBytes ?: this.maxBodyBytes, this.maxBodyBytes))
        try {
            return withBudget(clock, deadline, scope) { attempt(exchange, deadline, verified) }
        } catch (e: BudgetExceeded) {
            throw failure(CollateralUnavailableReason.TIMEOUT, piece, cause = e)
        }
    }

    suspend fun download(
        url: String,
        key: String,
        piece: String,
        method: String = "GET",
        headers: HttpHeaders = HttpHeaders(),
        body: ByteArray? = null,
        maxBodyBytes: Int? = null,
    ): TransportResponse =
        when (val outcome = download<Nothing>(url, key, piece, method, headers, body, maxBodyBytes, verified = { null })) {
            is Outcome.Response -> outcome.response
            is Outcome.Verified -> outcome.value
        }

    fun failure(
        reason: CollateralUnavailableReason,
        piece: String?,
        status: Int? = null,
        retryAfter: Duration? = null,
        cause: Throwable? = null,
    ) = CollateralUnavailable(reason, service, piece, status, retryAfter, cause)

    private class Exchange(
        val method: String,
        val url: String,
        val key: String,
        val piece: String,
        val headers: HttpHeaders,
        val body: ByteArray?,
        val maxBodyBytes: Int,
    )

    private suspend fun <V : Any> attempt(exchange: Exchange, deadline: Long, verified: suspend () -> V?): Outcome<V> {
        val key = exchange.key
        val piece = exchange.piece
        fun left(): Duration = (deadline - clock.monotonicNanos()).nanoseconds

        suspend fun heldNow(): Outcome<V>? = verified()?.let { Outcome.Verified(it) }

        suspend fun waitOutTheHold(): Outcome<V>? {
            while (true) {
                val held = holds.remaining(key) ?: return null
                if (held >= left()) return heldNow() ?: throw failure(CollateralUnavailableReason.BUSY, piece, status = 429, retryAfter = held)
                clock.delay(held)
                verified()?.let { value ->
                    holds.settle(key)
                    return Outcome.Verified(value)
                }
            }
        }

        waitOutTheHold()?.let { return it }
        var response = send(exchange, left())
        if (response.status == 429) {
            // Record the strike before anything can suspend.
            val strike = holds.strike(key, response.headers)
            val wait = strike.retryWait
            if (retry == RetryRule.ONCE_WITHIN_BUDGET && wait != null && wait < left()) {
                clock.delay(wait)
                verified()?.let { value ->
                    holds.settle(key)
                    return Outcome.Verified(value)
                }
                waitOutTheHold()?.let { return it }
                response = send(exchange, left())
                if (response.status == 429) holds.strike(key, response.headers)
            }
        }
        if (!accepts(response.status)) {
            if (response.status == 429) {
                return heldNow() ?: throw failure(CollateralUnavailableReason.BUSY, piece, status = 429, retryAfter = holds.remaining(key) ?: Duration.ZERO)
            }
            throw failure(CollateralUnavailableReason.HTTP_STATUS, piece, status = response.status)
        }
        if (response.body.size > exchange.maxBodyBytes) throw failure(CollateralUnavailableReason.BODY_TOO_LARGE, piece)
        holds.settle(key)
        return Outcome.Response(response)
    }

    private suspend fun send(exchange: Exchange, left: Duration): TransportResponse {
        coroutineContext.ensureActive()
        if (left <= Duration.ZERO) throw failure(CollateralUnavailableReason.TIMEOUT, exchange.piece)
        try {
            val request = TransportRequest(
                exchange.method, exchange.url, exchange.headers, exchange.body,
                timeout = left, maxResponseBytes = exchange.maxBodyBytes, purpose = purpose,
            )
            return transport.send(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is NearAIException && e.code == ErrorCode.API_BODY_TOO_LARGE) {
                throw failure(CollateralUnavailableReason.BODY_TOO_LARGE, exchange.piece, cause = e)
            }
            if (!coroutineContext.isActive) throw CancellationException("the download was cancelled", e)
            throw failure(CollateralUnavailableReason.UNREACHABLE, exchange.piece, cause = e)
        }
    }
}

internal class DownloadHolds(
    private val clock: SdkClock,
    private val capacity: Int = 64,
    private val defaultDelay: Duration = DEFAULT_DELAY,
) {
    data class Hold(
        val untilNanos: Long,
        val strikes: Int,
    )

    data class Strike(val hold: Duration, val retryWait: Duration?)

    private val lock = Any()
    private val holds = HashMap<String, Hold>()

    fun remaining(key: String): Duration? {
        val now = clock.monotonicNanos()
        return synchronized(lock) {
            val hold = holds[key] ?: return null
            val left = hold.untilNanos - now
            if (left > 0) left.nanoseconds else null
        }
    }

    fun strike(key: String, headers: HttpHeaders): Strike {
        val wall = clock.now()
        val decision = responseRetryDelay(429, headers, wall)
        val noHint = headers["retry-after"].isNullOrEmpty() && headers["retry-after-ms"].isNullOrEmpty()
        val now = clock.monotonicNanos()
        return synchronized(lock) {
            val strikes = minOf((holds[key]?.strikes ?: 0) + 1, MAX_STRIKES)
            val escalated = minOf(defaultDelay * (1 shl minOf(strikes - 1, 8)), MAX_HOLD)
            val strike = when (decision) {
                is RetryDecision.After -> Strike(hold = decision.delay, retryWait = decision.delay)
                RetryDecision.Backoff -> Strike(hold = escalated, retryWait = if (noHint) escalated else null)
                // Honor longer holds without waiting for them in this call.
                RetryDecision.No -> Strike(
                    hold = minOf(maxOf(serverRetryDelayBeyondCap(headers, wall) ?: Duration.ZERO, MAX_HOLD), MAX_SERVICE_HOLD),
                    retryWait = null,
                )
            }
            val until = maxOf(holds[key]?.untilNanos ?: now, now + strike.hold.inWholeNanoseconds)
            if (key !in holds && holds.size >= capacity) {
                holds.entries.minByOrNull { it.value.untilNanos }?.let { holds.remove(it.key) }
            }
            holds[key] = Hold(until, strikes)
            strike
        }
    }

    fun settle(key: String) {
        synchronized(lock) { holds.remove(key) }
    }

    fun hold(key: String): Hold? = synchronized(lock) { holds[key] }
    val count: Int get() = synchronized(lock) { holds.size }

    companion object {
        val DEFAULT_DELAY: Duration = 10.seconds

        val MAX_HOLD: Duration = 120.seconds

        val MAX_SERVICE_HOLD: Duration = 3600.seconds
        const val MAX_STRIKES = 16
    }
}
