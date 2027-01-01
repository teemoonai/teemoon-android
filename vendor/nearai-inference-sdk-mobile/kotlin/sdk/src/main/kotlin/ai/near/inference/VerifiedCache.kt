// Ported from nearai/inference-sdk go/verified_cache.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal class Download<K : Any, V : Any>(
    val key: K,
    val value: V,
    val expiresNanos: Long,
) {
    override fun toString() = "Download($key)"
}

/** Remembers downloads, never verdicts. */
internal class VerifiedCache<K : Any, V : Any>(
    val ttl: Duration = 30.seconds,
    val capacity: Int = 64,
    val maxCost: Int? = null,
    private val cost: (V) -> Int = { 0 },
    private val clock: SdkClock,
    private val scope: CoroutineScope,
) {
    private class Flight<K : Any, V : Any> {
        val done = CompletableDeferred<Unit>()
        var entry: Download<K, V>? = null
        var error: Throwable? = null

        var canceled = false

        var starterLeft = false

        var abandoned = false
        var waiters = 0
        var job: Job? = null
    }

    private val lock = Any()
    private val entries = HashMap<K, Download<K, V>>()
    private val pending = HashMap<K, Flight<K, V>>()

    fun entry(key: K, value: V, since: Long? = null): Download<K, V> =
        Download(key, value, (since ?: clock.monotonicNanos()) + ttl.inWholeNanoseconds)

    fun peek(key: K): Download<K, V>? = synchronized(lock) { lookup(key) }

    private fun lookup(key: K): Download<K, V>? {
        val entry = entries[key]
        if (entry != null && clock.monotonicNanos() < entry.expiresNanos) return entry
        entries.remove(key)
        return null
    }

    fun monotonicNanos(): Long = clock.monotonicNanos()

    fun arrived(entry: Download<K, V>): Long = entry.expiresNanos - ttl.inWholeNanoseconds

    fun clear() = synchronized(lock) { entries.clear() }

    fun evict(entry: Download<K, V>) = synchronized(lock) {
        if (entries[entry.key] === entry) entries.remove(entry.key)
    }

    suspend fun get(key: K, load: suspend () -> V): Download<K, V> = getEntry(key) { entry(key, load()) }

    suspend fun getEntry(key: K, load: suspend () -> Download<K, V>): Download<K, V> {
        while (true) {
            coroutineContext.ensureActive()
            val caller = coroutineContext
            val flight: Flight<K, V>
            val isStarter: Boolean
            synchronized(lock) {
                lookup(key)?.let { return it }
                val existing = pending[key]
                if (existing != null) {
                    flight = existing
                    isStarter = false
                } else {
                    flight = Flight()
                    isStarter = true
                    pending[key] = flight
                    val job = scope.launch {
                        try {
                            val entry = load()
                            finish(key, flight, entry, null, caller)
                        } catch (e: Throwable) {
                            finish(key, flight, null, e, caller)
                        }
                    }
                    flight.job = job
                    job.invokeOnCompletion { cause ->
                        finish(key, flight, null, cause ?: CancellationException("the download ended without an outcome"), caller)
                    }
                }
                flight.waiters++
            }
            try {
                flight.done.await()
            } catch (e: CancellationException) {
                leave(flight, isStarter)
                throw e
            }
            if (flight.canceled) continue
            flight.error?.let { throw it }
            return flight.entry!!
        }
    }

    private fun leave(flight: Flight<K, V>, isStarter: Boolean) {
        val abandon = synchronized(lock) {
            flight.waiters--
            if (flight.done.isCompleted) return
            if (isStarter) flight.starterLeft = true
            if (flight.waiters > 0 || flight.abandoned) return
            flight.abandoned = true
            flight.job
        }
        abandon?.cancel()
    }

    private fun finish(key: K, flight: Flight<K, V>, entry: Download<K, V>?, error: Throwable?, starter: CoroutineContext) = synchronized(lock) {
        if (flight.done.isCompleted) return@synchronized
        if (entry != null) {
            flight.entry = entry
        } else if (flight.abandoned) {
            flight.canceled = true
        } else if (error is CancellationException) {
            flight.canceled = flight.starterLeft || !starter.isActiveContext()
            if (!flight.canceled) {
                // Waiters must not see a cancellation that looks like their own.
                flight.error = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, isRetryable = true, cause = error)
            }
        } else {
            flight.error = error
        }
        if (pending[key] === flight) pending.remove(key)
        flight.done.complete(Unit)
    }

    fun remember(entry: Download<K, V>) = synchronized(lock) {
        if (lookup(entry.key) != null || clock.monotonicNanos() >= entry.expiresNanos) return@synchronized
        if (maxCost != null) {
            val weight = cost(entry.value).toLong()
            if (weight > maxCost) return@synchronized
            var total = entries.values.sumOf { cost(it.value).toLong() }
            while (total + weight > maxCost) {
                val oldest = entries.values.minByOrNull { it.expiresNanos } ?: break
                entries.remove(oldest.key)
                total -= cost(oldest.value)
            }
        }
        if (entries.size >= capacity) {
            entries.values.minByOrNull { it.expiresNanos }?.let { entries.remove(it.key) }
        }
        entries[entry.key] = entry
    }

    internal fun rememberedCount(): Int = synchronized(lock) { entries.size }

    internal fun waiterCount(key: K): Int? = synchronized(lock) { pending[key]?.waiters }

    private fun CoroutineContext.isActiveContext(): Boolean = this[Job]?.isActive ?: true
}

/** The caches that clients share. */
internal class VerifiedCaches(clock: SdkClock) {
    constructor() : this(SdkClock.system)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val amdKds = VerifiedCache<String, ByteArray>(clock = clock, scope = scope)

    val intelCollateral =
        VerifiedCache<String, ByteArray>(maxCost = INTEL_COLLATERAL_MAX_BYTES, cost = { it.size }, clock = clock, scope = scope)

    val intelDocuments = VerifiedCache<String, IntelDocument>(maxCost = INTEL_DOCUMENTS_MAX_BYTES, cost = { it.weight }, clock = clock, scope = scope)

    val nvidiaJwks = VerifiedCache<String, ByteArray>(clock = clock, scope = scope)

    val amdKdsHolds = DownloadHolds(clock)
    val intelPcsHolds = DownloadHolds(clock)
    val nvidiaHolds = DownloadHolds(clock)

    companion object {
        const val INTEL_COLLATERAL_MAX_BYTES = 16 shl 20

        const val INTEL_DOCUMENTS_MAX_BYTES = 4 shl 20

        val shared: VerifiedCaches = VerifiedCaches()
    }
}
