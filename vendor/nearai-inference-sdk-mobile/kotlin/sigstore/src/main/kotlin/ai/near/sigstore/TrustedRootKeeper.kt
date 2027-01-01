package ai.near.sigstore

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Root metadata first: the targets may start again after a key was replaced. */
internal data class TrustedRootVersion(val root: Long, val targets: Long) : Comparable<TrustedRootVersion> {
    override fun compareTo(other: TrustedRootVersion): Int = compareValuesBy(this, other, { it.root }, { it.targets })
}

internal class BuiltInTrustedRoot(val trustedRoot: TrustedRoot, val version: TrustedRootVersion) {
    companion object {
        val sigstore: BuiltInTrustedRoot by lazy { BuiltInTrustedRoot(TrustedRoot.fromJson(BuiltInRoot.json), BuiltInRoot.version) }
    }
}

/** The root to check a bundle with now. */
public class CurrentTrustedRoot private constructor(
    public val trustedRoot: TrustedRoot,
    public val source: Source,
    /** The root is known to be behind. A withdrawn key may still be in it. */
    public val isStale: Boolean,
    @get:JvmSynthetic internal val version: TrustedRootVersion,
    /** The store fails, so the root is not kept up to date. */
    public val isStoreFailing: Boolean,
) {
    public enum class Source(
        public val code: String,
    ) {
        UPDATED("updated"),

        BUILT_IN("built_in"),
    }

    override fun toString(): String = "CurrentTrustedRoot(${source.code}${if (isStale) ", stale" else ""}${if (isStoreFailing) ", store failing" else ""})"

    @JvmSynthetic
    internal fun with(isStoreFailing: Boolean) = CurrentTrustedRoot(trustedRoot, source, isStale, version, isStoreFailing)

    internal companion object {
        @JvmSynthetic
        internal fun of(root: TrustedRoot, source: Source, isStale: Boolean, version: TrustedRootVersion) = CurrentTrustedRoot(root, source, isStale, version, false)

        @JvmSynthetic
        internal fun of(builtIn: BuiltInTrustedRoot, isStale: Boolean) = CurrentTrustedRoot(builtIn.trustedRoot, Source.BUILT_IN, isStale, builtIn.version, false)
    }
}

internal data class UpdateTimes(val asked: Long? = null, val succeeded: Long? = null, val askedForUnknownKey: Long? = null) {
    enum class Occasion { DUE, UNKNOWN_KEY, WITHDRAWN }

    /** Weekly after a success, daily after a failure, once a day more for an unknown key, and every minute while there is no root to use. */
    fun allow(occasion: Occasion, now: Instant): Boolean = when (occasion) {
        Occasion.DUE -> since(succeeded, now) >= WEEK && since(asked, now) >= DAY
        Occasion.UNKNOWN_KEY -> since(askedForUnknownKey, now) >= DAY && minOf(since(asked, now), since(succeeded, now)) >= HOUR
        Occasion.WITHDRAWN -> minOf(since(asked, now), since(askedForUnknownKey, now)) >= MINUTE
    }

    fun lacks(known: UpdateTimes): Boolean =
        (known.asked ?: Long.MIN_VALUE) > (asked ?: Long.MIN_VALUE) || (known.askedForUnknownKey ?: Long.MIN_VALUE) > (askedForUnknownKey ?: Long.MIN_VALUE)

    fun isOverdue(now: Instant): Boolean = since(succeeded, now) >= WEEK

    fun noting(occasion: Occasion, now: Instant): UpdateTimes = when (occasion) {
        Occasion.DUE, Occasion.WITHDRAWN -> copy(asked = now.epochSecond)
        Occasion.UNKNOWN_KEY -> copy(askedForUnknownKey = now.epochSecond)
    }

    private fun since(time: Long?, now: Instant): Long {
        if (time == null || time > now.epochSecond) return Long.MAX_VALUE
        val gone = now.epochSecond - time
        return if (gone < 0) Long.MAX_VALUE else gone
    }

    private companion object {
        const val MINUTE = 60L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val WEEK = 7 * DAY
    }
}

internal enum class StoreFailure { READ, WRITE }

internal data class UpdateMemory(val times: UpdateTimes = UpdateTimes(), val storeFailure: StoreFailure? = null, val storeHung: Long? = null) {
    // Leave a store that hung alone for a minute.
    fun isStoreResting(now: Instant): Boolean = storeHung != null && storeHung <= now.epochSecond && now.epochSecond - storeHung < 60
}

private val BundleRefusal.mayNeedNewerRoot: Boolean
    get() = when (this) {
        BundleRefusal.LOG_UNKNOWN, BundleRefusal.CERTIFICATE_UNTRUSTED, BundleRefusal.SCT_INVALID, BundleRefusal.TIMESTAMP_INVALID -> true
        else -> false
    }

/** Decides when to ask Sigstore for a newer root and which root to use. Make one per process and store. */
public class TrustedRootKeeper internal constructor(
    repository: TrustedRootRepository,
    transport: TrustedRootTransport,
    store: TrustedRootStore,
    private val builtIn: BuiltInTrustedRoot,
    private val limits: Limits,
) {
    internal class Limits(val wait: Duration = 7.seconds, val store: Duration = 1.seconds, val storeInUpdate: Duration = 5.seconds, val update: Duration = 60.seconds)

    private val updater = TrustedRootUpdater(transport, store, repository, limits.update).apply { storeLimit = limits.storeInUpdate }
    private val running = RunningUpdate()

    public constructor(transport: TrustedRootTransport, store: TrustedRootStore) :
        this(TrustedRootRepository.SIGSTORE, transport, store, BuiltInTrustedRoot.sigstore, Limits())

    /** Runs `check` with the best root, and again with a newer one when a key was missing. `TRUSTED_ROOT_WITHDRAWN` means nothing was decided. */
    public suspend fun <T> withRoot(now: Instant, check: (CurrentTrustedRoot) -> T): T {
        val deadline = TimeSource.Monotonic.markNow() + limits.wait
        update(now, UpdateTimes.Occasion.DUE, deadline)
        val root = best(now, deadline) ?: run {
            update(now, UpdateTimes.Occasion.WITHDRAWN, deadline)
            best(now, deadline) ?: throw withdrawn()
        }
        val refused = try {
            return check(root)
        } catch (e: BundleRefusedException) {
            if (!e.refusal.mayNeedNewerRoot) throw e
            e
        }
        update(now, UpdateTimes.Occasion.UNKNOWN_KEY, deadline)
        val other = best(now, deadline) ?: throw withdrawn()
        if (other.version < root.version || (other.source == root.source && other.version == root.version)) throw refused
        return check(other)
    }

    private suspend fun update(now: Instant, occasion: UpdateTimes.Occasion, deadline: TimeMark) {
        val current = running.join { updater.update(now, occasion, it) }
        firstOf(earlier(deadline, current.began + limits.wait)) { current.job.join() }
    }

    private fun withdrawn() = TrustedRootUpdateException(TrustedRootUpdateFailure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json")

    private suspend fun best(now: Instant, deadline: TimeMark): CurrentTrustedRoot? {
        val found = if (running.memory.isStoreResting(now)) null else firstOf(earlier(deadline, TimeSource.Monotonic.markNow()) + limits.store) {
            try {
                BestRoot(updater.best(now, builtIn))
            } catch (e: TrustedRootUpdateException) {
                if (e.reason == TrustedRootUpdateFailure.TRUSTED_ROOT_WITHDRAWN) BestRoot(null) else null
            }
        }
        // The store cannot be read now, as on a locked device.
        val best = found?.value ?: return (running.last ?: BestRoot(CurrentTrustedRoot.of(builtIn, isStale = false))).root?.with(isStoreFailing = true)
        running.last = best
        return best.root?.with(isStoreFailing = running.memory.storeFailure != null)
    }

    private fun earlier(a: TimeMark, b: TimeMark): TimeMark = if (a.elapsedNow() > b.elapsedNow()) a else b
}

private class BestRoot(val root: CurrentTrustedRoot?)

private class RunningUpdate {
    class Current(val began: TimeMark, val job: Deferred<Unit>)

    private var current: Current? = null
    @Volatile var memory = UpdateMemory()
        private set

    @Volatile var last: BestRoot? = null

    @Synchronized
    fun join(update: suspend (UpdateMemory) -> UpdateMemory): Current {
        current?.let { if (it.job.isActive) return it }
        val job = CoroutineScope(threads).async { memory = update(memory) }
        return Current(TimeSource.Monotonic.markNow(), job).also { current = it }
    }
}

private val threads = Dispatchers.IO.limitedParallelism(16)

internal class InTime<T>(val value: T)

@JvmSynthetic
internal suspend fun <T> firstOf(deadline: TimeMark, body: suspend () -> T): InTime<T>? {
    val work = CoroutineScope(threads).async { runCatching { body() } }
    try {
        return withContext(Dispatchers.Default) { withTimeoutOrNull(-deadline.elapsedNow()) { work.await() } }?.let { InTime(it.getOrThrow()) }
    } finally {
        work.cancel()
    }
}
