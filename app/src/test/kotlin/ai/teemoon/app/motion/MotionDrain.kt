// The motion JVM runs every Robolectric class in one process. A view model whose coroutine is inside withContext(IO) when its
// test ends resumes on Dispatchers.Main afterwards; with Main reset that throws, and the NEXT runTest in the JVM fails with
// "uncaught exceptions before the test started" (RefusedSealedSendTest, RequestBytesVs111Test: final lows, 2026-12-18).
// A test that builds view models over real I/O drains them before it resets Main.
package ai.teemoon.app.motion

import ai.teemoon.app.ChatViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestCoroutineScheduler

/** Steps [scheduler] and waits on real time until none of [vms]' own coroutines is left running (or [timeoutMs] passes). */
internal fun drain(vms: Collection<ChatViewModel>, scheduler: TestCoroutineScheduler, timeoutMs: Long = 10_000) {
    val until = System.currentTimeMillis() + timeoutMs
    fun busy() = vms.any { vm -> vm.viewModelScope.coroutineContext[Job]?.children?.any { !it.isCompleted } == true }
    while (busy() && System.currentTimeMillis() < until) { scheduler.advanceUntilIdle(); Thread.sleep(5) }
    scheduler.advanceUntilIdle()
}
