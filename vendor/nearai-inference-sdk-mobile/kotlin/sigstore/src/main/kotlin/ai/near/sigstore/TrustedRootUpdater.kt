package ai.near.sigstore

import ai.near.sigstore.shared.Hex
import ai.near.sigstore.shared.JsonValue
import ai.near.sigstore.shared.Utf8
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Fetches one file. The app owns the connection. */
public fun interface TrustedRootTransport {
    /** Returns null for a 404 and throws for every other status but 200. Stop reading at `limit`. */
    public suspend fun contents(url: String, limit: Int): ByteArray?
}

/** Keeps public data between launches. Whoever can write to it can make the updater forget, not trust. */
public interface TrustedRootStore {
    /** Unique to this store in the process, such as its file's path. */
    public val name: String

    public suspend fun load(): ByteArray?

    /** Replaces everything or nothing. */
    public suspend fun save(state: ByteArray)
}

/** A TUF repository and the root metadata to begin from. */
public class TrustedRootRepository(url: String, startingRoot: ByteArray) {
    public val url: String = url.trimEnd('/')

    @get:JvmSynthetic
    internal val startingRoot: ByteArray = startingRoot.copyOf()

    override fun toString(): String = "TrustedRootRepository($url)"

    public companion object {
        @JvmField
        public val SIGSTORE: TrustedRootRepository = TrustedRootRepository("https://tuf-repo-cdn.sigstore.dev", StartingRoot.json)
    }
}

public class UpdatedTrustedRoot private constructor(
    public val trustedRoot: TrustedRoot,
    public val json: String,
    public val expiration: Instant,
    /** Nobody vouches for the root any more. A withdrawn key may still be in it. */
    public val isExpired: Boolean,
) {
    override fun toString(): String = "UpdatedTrustedRoot($trustedRoot, until $expiration${if (isExpired) ", expired" else ""})"

    internal companion object {
        @JvmSynthetic
        internal fun of(root: TrustedRoot, json: ByteArray, expires: Long, now: Instant) = UpdatedTrustedRoot(
            root, Utf8.decode(json) ?: throw UpdateRefusal(TrustedRootUpdateFailure.TRUSTED_ROOT_INVALID),
            Instant.ofEpochSecond(Math.floorDiv(expires, 1_000_000_000L), Math.floorMod(expires, 1_000_000_000L)), nanoseconds(now) > expires,
        )

        @JvmSynthetic
        internal fun nanoseconds(time: Instant): Long = when {
            time.epochSecond >= Long.MAX_VALUE / 1_000_000_000L -> Long.MAX_VALUE
            time.epochSecond <= Long.MIN_VALUE / 1_000_000_000L -> Long.MIN_VALUE
            else -> time.epochSecond * 1_000_000_000L + time.nano
        }
    }
}

public enum class TrustedRootUpdateFailure(
    public val code: String,
) {
    TRANSPORT_FAILED("transport_failed"),

    STORE_FAILED("store_failed"),

    FILE_MISSING("file_missing"),

    FILE_TOO_LARGE("file_too_large"),

    METADATA_INVALID("metadata_invalid"),

    SIGNATURES_INSUFFICIENT("signatures_insufficient"),

    VERSION_INVALID("version_invalid"),

    CONTENT_MISMATCH("content_mismatch"),

    METADATA_EXPIRED("metadata_expired"),

    TRUSTED_ROOT_INVALID("trusted_root_invalid"),

    /** Newer metadata withdrew the keys behind the root in use, and what replaces it has not been fetched yet. */
    TRUSTED_ROOT_WITHDRAWN("trusted_root_withdrawn"),
}

/** Why an update failed. The last good root is as it was. */
public class TrustedRootUpdateException @JvmOverloads constructor(
    public val reason: TrustedRootUpdateFailure,
    public val file: String,
    cause: Throwable? = null,
) : Exception(if (file.isEmpty()) reason.code else "${reason.code}: $file", cause)

/** Updates a trusted root over TUF, checking every signature from the root metadata it carries. */
public class TrustedRootUpdater @JvmOverloads constructor(
    private val transport: TrustedRootTransport,
    private val store: TrustedRootStore,
    private val repository: TrustedRootRepository = TrustedRootRepository.SIGSTORE,
    private val timeLimit: Duration = 60.seconds,
) {
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var storeLimit: Duration = 5.seconds

    /** Fetches and keeps the newest root. The last good one stays when this throws. */
    @Throws(TrustedRootUpdateException::class, CancellationException::class)
    public suspend fun update(now: Instant): UpdatedTrustedRoot = UpdateTurns.inTurn(store.name) { updateInTurn(now, keepsTime = false) }

    @JvmSynthetic
    internal suspend fun update(now: Instant, occasion: UpdateTimes.Occasion, known: UpdateMemory): UpdateMemory {
        if (known.isStoreResting(now)) return known
        var memory = known
        var isWriting = false
        try {
            UpdateTurns.inTurn(store.name) {
                val state = loadState()
                val hasLost = state.times.lacks(memory.times)
                if (hasLost) memory = memory.copy(storeFailure = StoreFailure.WRITE)
                else if (memory.storeFailure == StoreFailure.READ) memory = memory.copy(storeFailure = null)
                if (!state.times.allow(occasion, now) || !memory.times.allow(occasion, now)) return@inTurn
                state.times = state.times.noting(occasion, now)
                isWriting = true
                inStore { store.save(state.encoded()) }
                memory = memory.copy(times = memory.times.noting(occasion, now), storeFailure = if (hasLost) StoreFailure.WRITE else null)
                updateInTurn(now, keepsTime = true)
                memory = memory.copy(times = memory.times.copy(succeeded = now.epochSecond))
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (e is TrustedRootUpdateException && e.reason == TrustedRootUpdateFailure.STORE_FAILED) {
                memory = memory.copy(storeFailure = if (isWriting) StoreFailure.WRITE else StoreFailure.READ, storeHung = if (e.cause is StoreHangs) now.epochSecond else memory.storeHung)
            }
        }
        return memory
    }

    private suspend fun updateInTurn(now: Instant, keepsTime: Boolean): UpdatedTrustedRoot {
        val deadline = TimeSource.Monotonic.markNow() + timeLimit
        return keeping { state ->
            val trusted = refresh(state, now, deadline)
            val json = fetch(TARGET, trusted, state.good?.trustedRoot ?: ByteArray(0), deadline)
            val root = usable(json) ?: throw TrustedRootUpdateException(TrustedRootUpdateFailure.TRUSTED_ROOT_INVALID, TARGET)
            val updated = at(TARGET) { UpdatedTrustedRoot.of(root, json, trusted.expires, now) }
            state.good = State.Good(trusted.timestamp!!.bytes, trusted.snapshot!!.bytes, trusted.targets!!.bytes, json)
            if (keepsTime) state.times = state.times.copy(succeeded = now.epochSecond)
            updated
        }
    }

    @JvmSynthetic
    internal suspend fun best(now: Instant, builtIn: BuiltInTrustedRoot): CurrentTrustedRoot {
        val state = loadState()
        val good = state.good
        val standing = good?.let { standing(it, chain(state)) }
        if (standing == null || standing.version < builtIn.version) return CurrentTrustedRoot.of(builtIn, isStale = false)
        // Never go back to the older built-in root: it may still hold a key that the last good one had dropped.
        if (standing.isWithdrawn && builtIn.version < standing.version) throw TrustedRootUpdateException(TrustedRootUpdateFailure.TRUSTED_ROOT_WITHDRAWN, TARGET)
        val root = if (standing.isWithdrawn) null else usable(good.trustedRoot)
        if (root == null) return CurrentTrustedRoot.of(builtIn, isStale = builtIn.version < standing.version)
        val isStale = !standing.isConfirmed || (UpdatedTrustedRoot.nanoseconds(now) > standing.expires && state.times.isOverdue(now))
        return CurrentTrustedRoot.of(root, CurrentTrustedRoot.Source.UPDATED, isStale, standing.version)
    }

    /** The last good root without a request, unless its keys were withdrawn. */
    @Throws(TrustedRootUpdateException::class, CancellationException::class)
    public suspend fun lastGood(now: Instant): UpdatedTrustedRoot? {
        val state = loadState()
        val good = state.good ?: return null
        val standing = standing(good, chain(state))?.takeIf { it.isConfirmed } ?: return null
        val root = usable(good.trustedRoot) ?: return null
        return accepted { UpdatedTrustedRoot.of(root, good.trustedRoot, standing.expires, now) }
    }

    /** Newer metadata withdrew the last good root's keys. A root the app carries may be older still. */
    @Throws(TrustedRootUpdateException::class, CancellationException::class)
    public suspend fun isLastGoodWithdrawn(): Boolean {
        val state = loadState()
        return state.good?.let { standing(it, chain(state)) }?.isConfirmed == false
    }

    private class Standing(
        val expires: Long,
        val version: TrustedRootVersion,
        /** The newest root metadata vouches for all of it. If not, one of the keys behind it was withdrawn, maybe only one for its freshness. */
        val isConfirmed: Boolean,
        /** Nor does it accept who signed the targets, which name the root. */
        val isWithdrawn: Boolean,
    )

    /** Null when no root metadata ever vouched for it, as when the store was changed. */
    private fun standing(good: State.Good, chain: List<TrustedMetadata>): Standing? {
        val first = chain.firstNotNullOfOrNull { vouched(good, it) } ?: return null
        val now = vouched(good, chain.last())
        return Standing(now?.expires ?: first.expires, first.version, isConfirmed = now != null, isWithdrawn = now == null && !chain.last().isSigned(good.targets))
    }

    private fun chain(state: State): List<TrustedMetadata> {
        val trusted = accepted { TrustedMetadata(repository.startingRoot, 0) } ?: return emptyList()
        val chain = arrayListOf(trusted.withRootOnly())
        for (bytes in state.roots) accepted { trusted.updateRoot(bytes) }?.let { chain.add(trusted.withRootOnly()) }
        return chain
    }

    private class Vouched(val expires: Long, val version: TrustedRootVersion)

    private fun vouched(good: State.Good, root: TrustedMetadata): Vouched? = accepted {
        val trusted = root.withRootOnly()
        trusted.updateTimestamp(good.timestamp)
        trusted.updateSnapshot(good.snapshot, isStored = false)
        trusted.updateTargets(good.targets)
        val targets = trusted.targets
        if (targets?.target(TARGET)?.fits(good.trustedRoot) == true) Vouched(trusted.expires, TrustedRootVersion(trusted.root.version, targets.version)) else null
    }

    private fun usable(json: ByteArray): TrustedRoot? = try {
        TrustedRoot.fromJson(json).takeIf { it.data.isUsable }
    } catch (e: BundleRefusedException) {
        null
    }

    @JvmSynthetic
    internal suspend fun <T> keeping(step: suspend (State) -> T): T {
        val state = loadState()
        val before = state.encoded()
        val result = try {
            step(state)
        } catch (e: Exception) {
            val after = state.encoded()
            if (e !is CancellationException && !after.contentEquals(before)) {
                try {
                    inStore { store.save(after) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                }
            }
            throw e
        }
        val after = state.encoded()
        if (!after.contentEquals(before)) inStore { store.save(after) }
        return result
    }

    @JvmSynthetic
    internal suspend fun refresh(state: State, now: Instant, deadline: TimeMark? = null): TrustedMetadata {
        val trusted = at("root.json") { TrustedMetadata(repository.startingRoot, UpdatedTrustedRoot.nanoseconds(now)) }

        state.roots = state.roots.filterTo(ArrayList()) { accepted { trusted.updateRoot(it) } != null }
        for (rotation in 0 until MAX_ROOT_ROTATIONS) {
            val file = "${trusted.root.version + 1}.root.json"
            val bytes = fetch(file, MAX_ROOT_BYTES, deadline) ?: break
            at(file) { trusted.updateRoot(bytes) }
            state.roots.add(bytes)
        }
        at("root.json") { trusted.checkRoot() }

        // Replaced keys invalidate the stored timestamp, which lets a repository recover from versions that ran ahead.
        state.timestamp?.let { stored -> accepted { trusted.updateTimestamp(stored) } }
        val timestamp = fetchRequired("timestamp.json", MAX_TIMESTAMP_BYTES, deadline)
        if (at("timestamp.json") { trusted.updateTimestamp(timestamp) }) state.timestamp = timestamp

        val isVersioned = trusted.root.isConsistentSnapshot
        if (!uses(state.snapshot) { trusted.updateSnapshot(it, isStored = true) }) {
            val entry = at("timestamp.json") { trusted.snapshotEntry() }
            val file = if (isVersioned) "${entry.version}.snapshot.json" else "snapshot.json"
            val bytes = fetchRequired(file, limit(entry, MAX_SNAPSHOT_BYTES), deadline)
            at(file) { trusted.updateSnapshot(bytes, isStored = false) }
            state.snapshot = bytes
        }

        if (state.targets?.let { stored -> accepted { trusted.updateTargets(stored) } } == null) {
            val entry = at("snapshot.json") { trusted.targetsEntry() }
            val file = if (isVersioned) "${entry.version}.targets.json" else "targets.json"
            val bytes = fetchRequired(file, limit(entry, MAX_TARGETS_BYTES), deadline)
            at(file) { trusted.updateTargets(bytes) }
            state.targets = bytes
        }
        return trusted
    }

    @JvmSynthetic
    internal suspend fun fetch(name: String, trusted: TrustedMetadata, have: ByteArray, deadline: TimeMark? = null): ByteArray {
        val entry = at("targets.json") { trusted.targets?.target(name) } ?: throw TrustedRootUpdateException(TrustedRootUpdateFailure.FILE_MISSING, name)
        val length = entry.length?.takeIf { it <= TrustedRootData.MAX_BYTES } ?: throw TrustedRootUpdateException(TrustedRootUpdateFailure.FILE_TOO_LARGE, name)
        if (entry.fits(have)) return have
        val bytes = fetchRequired("targets/" + (if (trusted.root.isConsistentSnapshot) hashed(name, entry) else name), length.toInt(), deadline)
        if (!entry.fits(bytes)) throw TrustedRootUpdateException(TrustedRootUpdateFailure.CONTENT_MISMATCH, name)
        return bytes
    }

    private fun hashed(name: String, entry: TufFile.Entry): String {
        val hash = Hex.encode(entry.hashes["sha256"] ?: entry.hashes["sha512"] ?: ByteArray(0))
        val folder = name.substring(0, name.lastIndexOf('/') + 1)
        return "$folder$hash.${name.substring(folder.length)}"
    }

    private fun limit(entry: TufFile.Entry, most: Int): Int = entry.length?.takeIf { it > 0 && it < most }?.toInt() ?: most

    private suspend fun fetch(file: String, limit: Int, deadline: TimeMark?): ByteArray? {
        val url = "${repository.url}/$file"
        val body = try {
            if (deadline == null) transport.contents(url, limit) else (firstOf(deadline) { transport.contents(url, limit) } ?: throw IOException("timeout")).value
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw TrustedRootUpdateException(TrustedRootUpdateFailure.TRANSPORT_FAILED, file, e)
        }
        if (body != null && body.size > limit) throw TrustedRootUpdateException(TrustedRootUpdateFailure.FILE_TOO_LARGE, file)
        return body?.copyOf()
    }

    private suspend fun fetchRequired(file: String, limit: Int, deadline: TimeMark?): ByteArray = fetch(file, limit, deadline) ?: throw TrustedRootUpdateException(TrustedRootUpdateFailure.FILE_MISSING, file)

    private suspend fun loadState(): State = State.decode(inStore { store.load() })

    private class StoreHangs : IOException("timeout")

    private suspend fun <T> inStore(step: suspend () -> T): T = try {
        (firstOf(TimeSource.Monotonic.markNow() + storeLimit, step) ?: throw StoreHangs()).value
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw TrustedRootUpdateException(TrustedRootUpdateFailure.STORE_FAILED, "", e)
    }

    private inline fun <T> at(file: String, step: () -> T): T = try {
        step()
    } catch (e: UpdateRefusal) {
        throw TrustedRootUpdateException(e.reason, file)
    }

    private inline fun uses(stored: ByteArray?, step: (ByteArray) -> Unit): Boolean {
        if (stored == null) return false
        return try {
            step(stored)
            true
        } catch (e: UpdateRefusal) {
            if (e.reason == TrustedRootUpdateFailure.CONTENT_MISMATCH) throw TrustedRootUpdateException(e.reason, "snapshot.json")
            false
        }
    }

    private inline fun <T : Any> accepted(step: () -> T?): T? = try {
        step()
    } catch (e: UpdateRefusal) {
        null
    }

    internal class State(
        var roots: ArrayList<ByteArray> = ArrayList(),
        var timestamp: ByteArray? = null,
        var snapshot: ByteArray? = null,
        var targets: ByteArray? = null,
        var good: Good? = null,
        var times: UpdateTimes = UpdateTimes(),
    ) {
        class Good(val timestamp: ByteArray, val snapshot: ByteArray, val targets: ByteArray, val trustedRoot: ByteArray)

        fun encoded(): ByteArray {
            fun text(bytes: ByteArray) = "\"${Base64Std.encode(bytes)}\""
            val members = sortedMapOf("version" to "1", "roots" to roots.joinToString(",", "[", "]", transform = ::text))
            for ((name, bytes) in listOf(
                "timestamp" to timestamp, "snapshot" to snapshot, "targets" to targets,
                "goodTimestamp" to good?.timestamp, "goodSnapshot" to good?.snapshot, "goodTargets" to good?.targets, "trustedRoot" to good?.trustedRoot,
            )) if (bytes != null) members[name] = text(bytes)
            for ((name, time) in listOf("asked" to times.asked, "succeeded" to times.succeeded, "askedForUnknownKey" to times.askedForUnknownKey)) {
                if (time != null) members[name] = time.toString()
            }
            return Utf8.encode(members.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" })
        }

        companion object {
            fun decode(data: ByteArray?): State {
                val fields = data?.let(StrictJson::parse) as? JsonValue.Obj ?: return State()
                if (StrictJson.int64(fields["version"]) != 1L) return State()
                val roots = (fields["roots"] as? JsonValue.Arr)?.items?.map { StrictJson.bytes(it) ?: return State() } ?: return State()
                fun bytes(name: String) = StrictJson.bytes(fields[name])
                val good = bytes("goodTimestamp")?.let { t -> bytes("goodSnapshot")?.let { s -> bytes("goodTargets")?.let { g -> bytes("trustedRoot")?.let { r -> Good(t, s, g, r) } } } }
                fun time(name: String) = StrictJson.int64(fields[name])
                val times = UpdateTimes(time("asked"), time("succeeded"), time("askedForUnknownKey"))
                return State(ArrayList(roots), bytes("timestamp"), bytes("snapshot"), bytes("targets"), good, times)
            }
        }
    }

    private companion object {
        const val TARGET = "trusted_root.json"

        const val MAX_ROOT_ROTATIONS = 256
        const val MAX_ROOT_BYTES = 512_000
        const val MAX_TIMESTAMP_BYTES = 16_384
        const val MAX_SNAPSHOT_BYTES = 2_000_000
        const val MAX_TARGETS_BYTES = 5_000_000
    }
}

private object UpdateTurns {
    private class Line {
        val mutex = Mutex()
        var users = 0
    }

    private val lines = HashMap<String, Line>()

    suspend fun <T> inTurn(name: String, step: suspend () -> T): T {
        val line = synchronized(lines) { lines.getOrPut(name, ::Line).also { it.users++ } }
        try {
            return line.mutex.withLock { step() }
        } finally {
            synchronized(lines) { if (--line.users == 0) lines.remove(name) }
        }
    }
}
