// Android-only (1.2.2, no Swift source): a store's file work, off the main thread and in order. docs/ANDROID_NATIVE.md lists it.
package ai.teemoon.providers

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Where a store does its file work. The stores here (ConfigStore, LiveCatalogStore, LocalModelStorage, the key facts)
 * answer from memory and are called from the main thread — from composition, a tap, the launch — and each used to touch
 * its files on whichever thread called. Under the device tests' MainThreadDiskGuard that is a failed run (1.2.2), and on
 * a phone it is a frame held for flash.
 *
 * Two rules keep behaviour what it was:
 * - a WRITE changes memory first, on the caller's thread, then its file work is queued with [run]: one thread, in the
 *   order asked, so two saves land in the order they were made and a delete never overtakes the write before it;
 * - a READ the store needs before it can answer is started early with [start] (at construction, or when what it read is
 *   invalidated), and a caller that arrives before it lands WAITS for that same read ([Loaded.get]). Nobody answers from
 *   a half-loaded store, and nobody reads the file twice. The wait is the ordering guarantee: it replaces the read the
 *   caller used to do itself, and it is over as soon as the lane's read is.
 *
 * [Inline] is the default everywhere: work runs on the caller's thread when asked, as before this existed. Tests, previews
 * and in-memory stores use it and see no thread. The app hands each store an [ordered] lane.
 */
interface DiskLane {
    /** Queues [work] behind everything queued before it. */
    fun run(work: () -> Unit)
    /** Starts [work] behind everything queued before it; [Loaded.get] waits for it. */
    fun <T> start(work: () -> T): Loaded<T>
    /** Returns once everything queued before this call has run: for a re-read of a file this lane writes, and for the app going to the background. */
    fun flush()
    /** True on a lane with its own thread: a caller may prefer to keep answering from memory while a refill runs. */
    val background: Boolean

    interface Loaded<T> { fun get(): T }

    private object InlineLane : DiskLane {
        override val background = false
        override fun run(work: () -> Unit) = work()
        // lazily, as the stores read before: the first caller does the read, on its own thread
        override fun <T> start(work: () -> T): Loaded<T> = object : Loaded<T> { private val value by lazy(work); override fun get(): T = value }
        override fun flush() = Unit
    }

    private class Ordered(name: String) : DiskLane {
        private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }
        @Volatile private var lane: Thread? = null
        init { thread.execute { lane = Thread.currentThread() } }
        override val background = true
        private fun onLane() = Thread.currentThread() === lane
        // work queued from the lane's own thread runs in place: it is already off the main thread, and waiting on its own queue would never end
        override fun run(work: () -> Unit) { if (onLane()) work() else thread.execute { runCatching(work).onFailure { log("[disk] queued file work failed: $it") } } }
        override fun <T> start(work: () -> T): Loaded<T> {
            if (onLane()) { val now = work(); return object : Loaded<T> { override fun get(): T = now } }
            val future: Future<T> = thread.submit(Callable(work))
            return object : Loaded<T> {
                override fun get(): T = try { future.get() } catch (e: ExecutionException) { throw e.cause ?: e }
            }
        }
        override fun flush() { if (!onLane()) thread.submit {}.get() }
    }

    companion object {
        val Inline: DiskLane = InlineLane
        /** Where file work that failed is told: the debug build's log, nowhere in a release (a file's name can hold a server's address; 2026-12-27). */
        @Volatile var log: (String) -> Unit = {}
        /** One daemon thread named [name], for one store's files. */
        fun ordered(name: String): DiskLane = Ordered(name)
    }
}
