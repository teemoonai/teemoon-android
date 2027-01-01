package ai.near.inference

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal class SharedFlight<V> {
    private val lock = Any()
    private var members = 0
    private var abandoned = false
    private var job: Job? = null
    private var nextWaiter = 0
    private val waiters = HashMap<Int, CancellableContinuation<Result<V>>>()

    private var outcome: Result<V>? = null

    private var settling = false

    fun start(scope: CoroutineScope, work: suspend () -> V, completed: (Result<V>) -> Unit) {
        fun report(result: Result<V>) {
            synchronized(lock) {
                if (settling) return
                settling = true
            }
            completed(result)
            val waiting = synchronized(lock) {
                outcome = result
                waiters.values.toList().also { waiters.clear() }
            }
            for (waiter in waiting) waiter.resume(result)
        }
        val started = scope.launch {
            val result = try {
                Result.success(work())
            } catch (e: Throwable) {
                Result.failure(e)
            }
            report(result)
        }
        started.invokeOnCompletion { cause -> report(Result.failure(cause ?: CancellationException("the work never ran"))) }
        val cancelNow = synchronized(lock) {
            job = started
            abandoned
        }
        if (cancelNow) started.cancel()
    }

    fun join(): Boolean = synchronized(lock) {
        if (abandoned) return false
        members++
        true
    }

    val isAbandoned: Boolean get() = synchronized(lock) { abandoned }

    suspend fun wait(onAbandon: () -> Unit): V {
        val result = suspendCancellableCoroutine<Result<V>> { continuation ->
            val id: Int
            val known = synchronized(lock) {
                id = ++nextWaiter
                outcome ?: run {
                    waiters[id] = continuation
                    null
                }
            }
            if (known != null) {
                continuation.resume(known)
            } else {
                continuation.invokeOnCancellation {
                    val waiting = synchronized(lock) { waiters.remove(id) != null }
                    if (waiting) leave(onAbandon)
                }
            }
        }
        return result.getOrThrow()
    }

    private fun leave(onAbandon: () -> Unit) {
        val toCancel = synchronized(lock) {
            members--
            if (members != 0 || outcome != null || settling || abandoned) return
            abandoned = true
            job
        }
        toCancel?.cancel()
        onAbandon()
    }

    fun cancel() {
        synchronized(lock) { job }?.cancel()
    }

    suspend fun finished() {
        synchronized(lock) { job }?.join()
    }
}
