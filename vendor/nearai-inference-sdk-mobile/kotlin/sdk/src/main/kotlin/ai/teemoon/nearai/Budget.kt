package ai.teemoon.nearai

import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class BudgetExceeded : Exception("budget exceeded")

internal class BudgetScopeCancelled(cause: Throwable?) : IllegalStateException("the scope that runs downloads was cancelled", cause)

internal suspend fun <T> withBudget(clock: SdkClock, deadlineNanos: Long, scope: CoroutineScope, operation: suspend () -> T): T {
    val outcome = CompletableDeferred<Result<T>>()
    val work = scope.launch {
        val result = try {
            Result.success(operation())
        } catch (e: Throwable) {
            Result.failure(if (e is CancellationException && !scope.isActive) BudgetScopeCancelled(e) else e)
        }
        outcome.complete(result)
    }
    val watchdog = scope.launch {
        val ended = try {
            clock.awaitMonotonic(deadlineNanos)
            BudgetExceeded()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
        outcome.complete(Result.failure(ended))
    }
    watchdog.invokeOnCompletion { cause ->
        if (cause != null && !scope.isActive) outcome.complete(Result.failure(BudgetScopeCancelled(cause)))
    }
    try {
        return outcome.await().getOrThrow()
    } finally {
        work.cancel()
        watchdog.cancel()
    }
}

internal object VerifierCall {
    const val AT_ONCE: Int = 4

    private val line = Semaphore(AT_ONCE)

    suspend fun <T> run(body: () -> T): T =
        try {
            line.withPermit { runInterruptible(Dispatchers.IO) { body() } }
        } catch (e: VerifierException.Cancelled) {
            throw CancellationException("verifier call cancelled", e)
        } catch (e: InterruptedException) {
            throw CancellationException("verifier call interrupted", e)
        }
}
