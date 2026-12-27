// ports: teemoon/Confidential/CollateralService.swift (iOS v1.2.1)
//        teemoon/Confidential/CollateralService.swift (iOS v1.2.1; backlog #52: the four per-FMSPC requests at once, read in
//        the serial order; one fetch in flight per FMSPC)
//        teemoon/Confidential/CollateralService.swift (iOS v1.2.1; backlog #48 only: discardCollateral, the shared cache key)
//        teemoon/Confidential/CollateralService.swift (iOS v1.2.1; backlog #52 part 2: the per-FMSPC fields kept on disk across
//        launches, CollateralDiskCache; sorted-key JSON so dcap-qvl's input is byte-identical from disk or Intel)
//
// What stays of teemoon's own Intel client since near.ai's shared SDK fetches the collateral (docs/SDK_ADOPTION.md step 4, 2026-12-22;
// IntelCpuVerifier through NearSdk.kt): the errors its failures are read as ([DcapVerifier.couldntCheck], [PcsStatus]), and the retry
// hints of near.ai's own endpoints ([RetryAfter], [RetryHint]), which AttestationService and NearReports read. The documents on disk are [KeptDocuments]'. The fetch recipe, the
// byte-exact sub-objects Intel's signature covers and the root CRL's address are the SDK's (IntelPcs.kt) and its tests'.
package ai.teemoon.confidential

/** A non-2xx (or missing) response from a collateral endpoint, carrying which host/path failed so the reason survives to the UI. */
class CollateralHttpException(val status: Int, val host: String, val path: String) : Exception(
    if (status < 0) "no response from $host" else "HTTP $status from $host (${path.split('/').lastOrNull { it.isNotEmpty() } ?: path})")

/**
 * A retry hint on a refused answer, read as near.ai's inference SDK reads it (go/retry.go responseRetryDelay, read 2026-12-19; #155):
 * `Retry-After-Ms` first (milliseconds), then `Retry-After` (seconds, or an HTTP date); a number may have a fraction. Over two minutes,
 * the hint means "don't retry" ([TooLong]). A header that can't be read is skipped for the next; when a hint is there and none can be
 * read, upstream does not retry ([Unreadable]; security review of #155, F6). A date already past is "now".
 *
 * A number is ASCII digits with at most one dot between digits (".5" too), nothing else: Kotlin's `toDoubleOrNull` also takes "NaN",
 * "Infinity", exponents ("1e999") and type suffixes ("5d", "5f"), none of which is a delay a server meant.
 */
sealed interface RetryAfter {
    /** No hint at all: the caller's default applies. */
    data object Absent : RetryAfter
    data class Delay(val ms: Long) : RetryAfter
    /** Asked to wait longer than two minutes: upstream does not retry at all. */
    data object TooLong : RetryAfter
    /** A hint was there but none could be read (security review of #155, F6): upstream does not retry. */
    data object Unreadable : RetryAfter

    companion object {
        const val MAX_MS = 120_000L
        private val NUMBER = Regex("[0-9]+(\\.[0-9]+)?|\\.[0-9]+")

        fun read(retryAfterMs: String?, retryAfter: String?, nowMs: Long): RetryAfter {
            var present = false
            for ((raw, unitMs) in listOf(retryAfterMs to 1L, retryAfter to 1000L)) {
                val v = raw?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                present = true
                if (NUMBER.matches(v)) {
                    // digits only: never NaN; a run of digits too long for a double is Infinity, which is TooLong
                    val ms = v.toDouble() * unitMs
                    return if (ms > MAX_MS) TooLong else Delay(ms.toLong())
                }
                if (unitMs == 1000L) date(v)?.let { at -> val d = maxOf(0L, at - nowMs); return if (d <= MAX_MS) Delay(d) else TooLong }
            }
            return if (present) Unreadable else Absent
        }

        /** The wait an answer names, in ms, however long; null when it names none in whole digits or as a date (the iPhone's `NearRetryAfter.read`). */
        fun named(retryAfterMs: String?, retryAfter: String?, nowMs: Long): Long? {
            // a number too long to count is still a number: the longest wait there is, never "no wait named"
            fun digits(v: String?) = v?.trim()?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.let { minOf(it.toLongOrNull() ?: Long.MAX_VALUE, 1_000_000_000_000) }
            return digits(retryAfterMs) ?: digits(retryAfter)?.let { it * 1000 } ?: retryAfter?.trim()?.let(::date)?.let { maxOf(0L, it - nowMs) }
        }

        private fun date(v: String): Long? = try {
            java.time.ZonedDateTime.parse(v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (e: java.time.format.DateTimeParseException) { null } catch (e: java.time.DateTimeException) { null } catch (e: ArithmeticException) { null }
    }
}

/**
 * Where an attestation request's retry hint goes (#155 round 2): the attestation seam answers only (status, body), so the production
 * client notes a refused answer's [RetryAfter] here, in the calling coroutine's context, and the leg that asked reads it
 * ([AttestationService] legs, [hinted]). Outside a [hinted] call nothing is noted. A test seam notes one the same way.
 */
class RetryHint : kotlin.coroutines.AbstractCoroutineContextElement(RetryHint) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<RetryHint> {
        /** Notes [hint] for the request in flight, if a leg asked for it. */
        suspend fun note(hint: RetryAfter) { kotlin.coroutines.coroutineContext[RetryHint]?.value = hint }

        /** Runs [call] and returns what it answered with the hint it noted ([RetryAfter.Absent] when none). */
        suspend fun <T> hinted(call: suspend () -> T): Pair<T, RetryAfter> {
            val sink = RetryHint()
            val r = kotlinx.coroutines.withContext(sink) { call() }
            return r to sink.value
        }
    }
    @Volatile var value: RetryAfter = RetryAfter.Absent
}

sealed class CollateralException(message: String) : Exception(message) {
    object QuoteMissingPckChain : CollateralException("quote does not embed a PCK certificate chain (cert_type != 5)")
    class MissingHeader(name: String) : CollateralException("PCS response missing header $name")
    class MalformedResponse(what: String) : CollateralException("malformed PCS response: $what")
    /** The quote itself can't be parsed: evidence about the quote, not an Intel outage — stays hard. */
    class QuoteUnreadable(what: String) : CollateralException("quote can't be parsed: $what")
    /** The quote's own FMSPC or CA can't name collateral: a fault in the quote, not in Intel — hard (iOS). */
    class QuoteFieldsInvalid(what: String) : CollateralException("quote fields can't name collateral: $what")
}
