package ai.near.inference

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal class CollateralRequest private constructor(
    val fetch: suspend () -> Fetched,
    val key: String,
    val preflight: (() -> Unit)?,
    val forget: () -> Unit,
    val verified: () -> Unit,
) {
    constructor(key: String, preflight: (() -> Unit)? = null, download: suspend () -> ByteArray) :
        this({ Fetched(download()) }, key, preflight, forget = {}, verified = {})

    companion object {
        fun ofParts(key: String, preflight: () -> Unit, forget: () -> Unit, verified: () -> Unit, fetch: suspend () -> Fetched) =
            CollateralRequest(fetch, key, preflight, forget, verified)
    }
}

internal class Fetched(val bytes: ByteArray, val since: Long? = null)

/** Collateral is verified on every use and remembered only after it verified. */
internal class CollateralLoader(private val cache: VerifiedCache<String, ByteArray>) {
    class VerifyFailure(val underlying: Throwable) : Exception("the verification step failed", underlying)

    suspend fun <R> verifyWith(requests: List<CollateralRequest>, evictOn: (Throwable) -> Set<Int>, verify: suspend (List<Download<String, ByteArray>>) -> R): R {
        val remembered = requests.map { cache.peek(it.key) }
        val entries = complete(requests, remembered)
        val value = try {
            verify(entries)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            for (i in evictOn(e)) {
                cache.evict(entries.getOrNull(i) ?: continue)
                requests[i].forget()
            }
            throw VerifyFailure(e)
        }
        for ((i, entry) in entries.withIndex()) {
            cache.remember(entry)
            if (remembered[i] == null) requests[i].verified()
        }
        return value
    }

    private suspend fun complete(requests: List<CollateralRequest>, remembered: List<Download<String, ByteArray>?>): List<Download<String, ByteArray>> {
        val missing = requests.indices.filter { remembered[it] == null }
        if (missing.isNotEmpty()) coroutineContext.ensureActive()
        for (i in missing) requests[i].preflight?.invoke()
        return coroutineScope {
            requests.mapIndexed { i, request -> async { remembered[i] ?: download(request) } }.awaitAll()
        }
    }

    private suspend fun download(request: CollateralRequest): Download<String, ByteArray> = cache.getEntry(request.key) {
        val fetched = request.fetch()
        cache.entry(request.key, fetched.bytes, since = fetched.since)
    }

    companion object {
        fun callerError(error: Throwable): Throwable =
            if (error is VerifyFailure) NearAIException.fromVerifierCall(error.underlying) else CollateralUnavailable.error(error)
    }
}
