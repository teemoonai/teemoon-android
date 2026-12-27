// Ported from nearai/inference-sdk go/retry.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds

internal sealed class RetryDecision {
    object No : RetryDecision() {
        override fun toString() = "No"
    }

    data class After(val delay: Duration) : RetryDecision()

    object Backoff : RetryDecision() {
        override fun toString() = "Backoff"
    }
}

internal val MAX_RETRY_DELAY: Duration = 2.minutes

internal fun responseRetryDelay(status: Int, headers: HttpHeaders, now: Instant): RetryDecision {
    if (status < 300) return RetryDecision.No
    val hint = headers["x-should-retry"]
    if (hint == "false" || (hint != "true" && status != 408 && status != 409 && status != 429 && (status < 500 || status >= 600))) {
        return RetryDecision.No
    }
    for (name in listOf("retry-after-ms", "retry-after")) {
        val raw = headers[name]
        if (raw.isNullOrEmpty()) continue
        val value = parseRetryNumber(raw)
        if (value == null) {
            if (name == "retry-after") {
                val whenTime = parseHttpDate(raw)
                if (whenTime != null) {
                    val delay = nanosecondsUntil(whenTime, now).nanoseconds
                    return if (delay <= MAX_RETRY_DELAY) RetryDecision.After(delay) else RetryDecision.No
                }
            }
            continue
        }
        if (value.isNaN() || value < 0) continue
        val unitNanos = if (name == "retry-after-ms") 1_000_000.0 else 1_000_000_000.0
        if (value > MAX_RETRY_DELAY.inWholeNanoseconds / unitNanos) return RetryDecision.No
        return RetryDecision.After((value * unitNanos).toLong().nanoseconds)
    }
    return RetryDecision.Backoff
}

internal fun serverRetryDelayBeyondCap(headers: HttpHeaders, now: Instant): Duration? {
    val day = 1.days
    for (name in listOf("retry-after-ms", "retry-after")) {
        val raw = headers[name]
        if (raw.isNullOrEmpty()) continue
        val value = parseRetryNumber(raw)
        if (value == null) {
            if (name == "retry-after") {
                val whenTime = parseHttpDate(raw)
                if (whenTime != null) {
                    val delay = nanosecondsUntil(whenTime, now).nanoseconds
                    return if (delay > MAX_RETRY_DELAY) minOf(delay, day) else null
                }
            }
            continue
        }
        if (value.isNaN() || value < 0) continue
        val unitNanos = if (name == "retry-after-ms") 1_000_000.0 else 1_000_000_000.0
        if (value <= MAX_RETRY_DELAY.inWholeNanoseconds / unitNanos) return null
        return minOf(value * unitNanos, day.inWholeNanoseconds.toDouble()).toLong().nanoseconds
    }
    return null
}

private fun nanosecondsUntil(whenTime: Instant, now: Instant): Long {
    val between = java.time.Duration.between(now, whenTime)
    if (between.isNegative) return 0L
    return try { between.toNanos() } catch (e: ArithmeticException) { Long.MAX_VALUE }
}

internal fun parseRetryNumber(raw: String): Double? {
    var digits = 0
    var dots = 0
    for (c in raw) {
        when (c) {
            in '0'..'9' -> digits++
            '.' -> if (++dots > 1) return null
            else -> return null
        }
    }
    if (digits == 0) return null
    return raw.toDouble()
}

internal fun backoffDelay(attempt: Int, random: Double): Duration =
    (Math.scalb(500_000_000.0, minOf(attempt, 4)) * (1 - 0.25 * random)).toLong().nanoseconds

internal const val CONNECT_TIMEOUT: String = "connect_timeout"

internal fun isConnectTimeout(error: Throwable): Boolean =
    error is NearAIException && error.code == ErrorCode.API_TRANSPORT_FAILED && error.details["reason"] == CONNECT_TIMEOUT

internal fun isTransientSendError(error: Throwable): Boolean {
    if (isConnectTimeout(error)) return true
    val chain = generateSequence(error) { it.cause.takeIf { c -> c !== it } }.take(16).toList()
    if (chain.any { it is NearAIException || it is CancellationException || it is CertificateException || it is SSLPeerUnverifiedException }) {
        return false
    }
    return chain.any {
        it is SocketTimeoutException || it is UnknownHostException || it is ConnectException ||
            it is NoRouteToHostException || it is PortUnreachableException || it is EOFException ||
            (it is SocketException && it.message.orEmpty().let { m ->
                m.contains("reset", ignoreCase = true) || m.contains("broken pipe", ignoreCase = true) ||
                    m.contains("unreachable", ignoreCase = true) ||
                    m.contains("unexpected end of file", ignoreCase = true)
            })
    }
}

internal suspend fun retryInference(
    maxRetries: Int,
    clock: SdkClock,
    random: () -> Double = Math::random,
    send: suspend () -> TransportResponse,
): TransportResponse {
    if (maxRetries < 0) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "MaxRetries")
    var attempt = 0
    while (true) {
        coroutineContext.ensureActive()
        var response: TransportResponse? = null
        var failure: Throwable? = null
        val decision: RetryDecision = try {
            response = send()
            responseRetryDelay(response.status, response.headers, clock.now())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure = e
            if (isTransientSendError(e)) RetryDecision.Backoff else RetryDecision.No
        }
        if (decision == RetryDecision.No || attempt >= maxRetries) {
            failure?.let { throw it }
            return response!!
        }
        val delay = when (decision) {
            is RetryDecision.After -> decision.delay
            else -> backoffDelay(attempt, random())
        }
        clock.delay(delay)
        attempt++
    }
}

internal fun parseHttpDate(raw: String): Instant? =
    HttpDate.parse(raw, HttpDate.RFC1123) ?: HttpDate.parse(raw, HttpDate.RFC850) ?: HttpDate.parse(raw, HttpDate.ANSIC)

internal object HttpDate {
    sealed class Token {
        data class Literal(val text: String) : Token()
        object ShortWeekday : Token()
        object LongWeekday : Token()
        object ShortMonth : Token()
        object ZeroDay : Token()
        object UnderDay : Token()
        object Hour : Token()
        object ZeroMinute : Token()
        object ZeroSecond : Token()
        object LongYear : Token()
        object TwoDigitYear : Token()
        object Zone : Token()
    }

    private fun lit(s: String) = Token.Literal(s)

    val RFC1123 = listOf(
        Token.ShortWeekday, lit(", "), Token.ZeroDay, lit(" "), Token.ShortMonth, lit(" "), Token.LongYear, lit(" "),
        Token.Hour, lit(":"), Token.ZeroMinute, lit(":"), Token.ZeroSecond, lit(" GMT"),
    )
    val RFC850 = listOf(
        Token.LongWeekday, lit(", "), Token.ZeroDay, lit("-"), Token.ShortMonth, lit("-"), Token.TwoDigitYear, lit(" "),
        Token.Hour, lit(":"), Token.ZeroMinute, lit(":"), Token.ZeroSecond, lit(" "), Token.Zone,
    )
    val ANSIC = listOf(
        Token.ShortWeekday, lit(" "), Token.ShortMonth, lit(" "), Token.UnderDay, lit(" "),
        Token.Hour, lit(":"), Token.ZeroMinute, lit(":"), Token.ZeroSecond, lit(" "), Token.LongYear,
    )

    private val SHORT_DAYS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    private val LONG_DAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    private val SHORT_MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    fun parse(input: String, layout: List<Token>): Instant? {
        var value = input
        var year = 0
        var month = -1
        var day = -1
        var hour = 0
        var minute = 0
        var second = 0
        var nanos = 0L
        for (token in layout) {
            when (token) {
                is Token.Literal -> value = skip(value, token.text) ?: return null
                Token.ShortWeekday -> value = lookup(SHORT_DAYS, value)?.second ?: return null
                Token.LongWeekday -> value = lookup(LONG_DAYS, value)?.second ?: return null
                Token.ShortMonth -> {
                    val (i, rest) = lookup(SHORT_MONTHS, value) ?: return null
                    month = i + 1
                    value = rest
                }
                Token.ZeroDay, Token.UnderDay -> {
                    if (token == Token.UnderDay && value.startsWith(" ")) value = value.substring(1)
                    val (n, rest) = getNum(value, fixed = token == Token.ZeroDay) ?: return null
                    day = n
                    value = rest
                }
                Token.Hour -> {
                    val (n, rest) = getNum(value, fixed = false) ?: return null
                    if (n >= 24) return null
                    hour = n
                    value = rest
                }
                Token.ZeroMinute -> {
                    val (n, rest) = getNum(value, fixed = true) ?: return null
                    if (n >= 60) return null
                    minute = n
                    value = rest
                }
                Token.ZeroSecond -> {
                    val (n, rest) = getNum(value, fixed = true) ?: return null
                    if (n >= 60) return null
                    second = n
                    value = rest
                    if (value.length >= 2 && (value[0] == '.' || value[0] == ',') && value[1].isAsciiDigit()) {
                        var end = 2
                        while (end < value.length && value[end].isAsciiDigit()) end++
                        nanos = fractionNanos(value.substring(1, end))
                        value = value.substring(end)
                    }
                }
                Token.LongYear -> {
                    if (value.length < 4 || !value[0].isAsciiDigit()) return null
                    year = atoi(value.substring(0, 4)) ?: return null
                    value = value.substring(4)
                }
                Token.TwoDigitYear -> {
                    if (value.length < 2) return null
                    val y = atoi(value.substring(0, 2)) ?: return null
                    year = if (y >= 69) y + 1900 else y + 2000
                    value = value.substring(2)
                }
                Token.Zone -> {
                    if (value.startsWith("UTC")) {
                        value = value.substring(3)
                    } else {
                        val n = timeZoneLength(value) ?: return null
                        value = value.substring(n)
                    }
                }
            }
        }
        if (value.isNotEmpty()) return null
        if (day < 1 || day > daysIn(month, year)) return null
        val days = daysFromCivil(year.toLong(), month, day)
        val seconds = days * 86_400 + hour * 3_600L + minute * 60L + second
        return Instant.ofEpochSecond(seconds, nanos)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    private fun skip(value: String, prefix: String): String? {
        var v = value
        var p = prefix
        while (p.isNotEmpty()) {
            if (p[0] == ' ') {
                if (v.isNotEmpty() && v[0] != ' ') return null
                p = p.trimStart(' ')
                v = v.trimStart(' ')
                continue
            }
            if (v.isEmpty() || v[0] != p[0]) return null
            p = p.substring(1)
            v = v.substring(1)
        }
        return v
    }

    private fun lookup(names: List<String>, value: String): Pair<Int, String>? {
        for ((i, name) in names.withIndex()) {
            if (value.length >= name.length && asciiEqualFold(value.substring(0, name.length), name)) {
                return i to value.substring(name.length)
            }
        }
        return null
    }

    private fun asciiEqualFold(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        for (i in a.indices) {
            var x = a[i]
            var y = b[i]
            if (x == y) continue
            if (x in 'A'..'Z') x += 32
            if (y in 'A'..'Z') y += 32
            if (x != y || x !in 'a'..'z') return false
        }
        return true
    }

    private fun getNum(s: String, fixed: Boolean): Pair<Int, String>? {
        if (s.isEmpty() || !s[0].isAsciiDigit()) return null
        if (s.length < 2 || !s[1].isAsciiDigit()) {
            if (fixed) return null
            return (s[0] - '0') to s.substring(1)
        }
        return ((s[0] - '0') * 10 + (s[1] - '0')) to s.substring(2)
    }

    private fun atoi(s: String): Int? {
        var t = s
        var negative = false
        if (t.isNotEmpty() && (t[0] == '-' || t[0] == '+')) {
            negative = t[0] == '-'
            t = t.substring(1)
        }
        if (!t.all { it.isAsciiDigit() }) return null
        val n = if (t.isEmpty()) 0 else t.toInt()
        return if (negative) -n else n
    }

    private fun fractionNanos(digits: String): Long {
        val used = digits.take(9)
        var n = used.toLong()
        repeat(9 - used.length) { n *= 10 }
        return n
    }

    private fun timeZoneLength(value: String): Int? {
        if (value.length < 3) return null
        if (value.length >= 4 && (value.startsWith("ChST") || value.startsWith("MeST"))) return 4
        if (value.startsWith("GMT")) return 3 + signedOffsetLength(value.substring(3))
        if (value[0] == '+' || value[0] == '-') return signedOffsetLength(value).takeIf { it > 0 }
        var upper = 0
        while (upper < 6 && upper < value.length && value[upper] in 'A'..'Z') upper++
        return when (upper) {
            5 -> if (value[4] == 'T') 5 else null
            4 -> if (value[3] == 'T' || value.startsWith("WITA")) 4 else null
            3 -> 3
            else -> null
        }
    }

    private fun signedOffsetLength(value: String): Int {
        if (value.isEmpty() || (value[0] != '-' && value[0] != '+')) return 0
        var end = 1
        var x = 0L
        while (end < value.length && value[end].isAsciiDigit()) {
            x = x * 10 + (value[end] - '0')
            if (x > Int.MAX_VALUE) return 0
            end++
        }
        if (end == 1 || x > 23) return 0
        return end
    }

    private fun daysIn(month: Int, year: Int): Int = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        in 1..12 -> 31
        else -> 0
    }

    private fun daysFromCivil(y0: Long, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = Math.floorDiv(y, 400L)
        val yoe = y - era * 400
        val mp = (m + 9) % 12
        val doy = (153 * mp + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }
}
