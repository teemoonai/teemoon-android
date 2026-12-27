// android leads (docs/SDK_ADOPTION.md, step 5, 2026-12-22); iOS port pending (1.2.2).
//
// What a check's parts share with the session while they run, bound as context elements the way FetchLegLog is: near.ai's list landing (so
// NVIDIA is asked at once), and the app leaving and coming back.
package ai.teemoon.confidential

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * What a fetch and whoever started it tell each other. [onList]: near.ai's list landed; its reports' GPU evidence and the nonce they answer,
 * called off the main thread. [nodeHost]: the model's direct host, for a fetch started before near.ai's directory has answered (a first
 * check, no saved copy): only the node's own report waits for it. [movedHost]: near.ai's directory's answer when the fetch started on a saved copy: the model's new direct
 * host, or null when the copy was right.
 */
class FetchLinks(val onList: (payloads: List<String>, nonce: String) -> Unit, val movedHost: (suspend () -> String?)? = null,
                 val nodeHost: (suspend () -> String?)? = null) : AbstractCoroutineContextElement(FetchLinks) {
    companion object Key : CoroutineContext.Key<FetchLinks> { suspend fun current(): FetchLinks? = currentCoroutineContext()[FetchLinks] }
}

/**
 * NVIDIA's answers for one check, one per (evidence, nonce) whoever asks: the fetch the moment the list lands, the session at adopt. Until
 * the record is adopted nothing reads them, so the gate sees NVIDIA pending exactly when it did before. A check that adopts nothing cancels
 * them. [scope] is the session's; [ask] never throws but a cancellation. [on]: where [ask] runs, off the main thread in the app: started on
 * the session's own, NVIDIA's request waited for a launch's frames (2026-12-23). The answers are still read by the session alone, at adopt.
 */
internal typealias GpuAnswer = Pair<NrasVerification, NrasOutcome?>

internal class GpuAnswers<T>(private val scope: CoroutineScope, private val on: CoroutineContext, private val ask: suspend (payload: String, nonce: String?) -> T) {
    private val running = HashMap<Pair<String, String?>, Deferred<T>>()
    fun of(payload: String, nonce: String?): Deferred<T> = synchronized(running) { running.getOrPut(payload to nonce) { scope.async(on) { ask(payload, nonce) } } }
    fun cancel() = synchronized(running) { running.values.forEach { it.cancel() }; running.clear() }
}

/**
 * Whether the app is in front, for the parts of a check (decision 6, the maintainer 2026-12-22). Android cuts a background app's network, so
 * a part that got no answer while the app was away says nothing about the service: it waits for the return and asks once more, inside the
 * same check, so its verdict stays "checking" and never becomes "couldn't be reached". A part that failed with the app in front all along
 * failed. iOS port pending (1.2.2). Nine seconds in another app left "nvidia couldn't be reached" until the person re-verified.
 */
class AppFront : AbstractCoroutineContextElement(AppFront) {
    companion object Key : CoroutineContext.Key<AppFront> {
        /** The one bound for the calling coroutine; one that is always in front when there is none. */
        suspend fun current(): AppFront = currentCoroutineContext()[AppFront] ?: AppFront()
    }

    /** How often the app left; odd while it is away. */
    private val leaves = MutableStateFlow(0)
    fun left() { if (leaves.value % 2 == 0) leaves.value += 1 }
    fun returned() { if (leaves.value % 2 == 1) leaves.value += 1 }

    /** Returns once the app is in front. */
    suspend fun untilInFront() { leaves.first { it % 2 == 0 } }

    /** [part], and once more after each return when it ended [unanswered] and the app was away while it ran. */
    suspend fun <T> leg(unanswered: (T) -> Boolean, part: suspend () -> T): T {
        while (true) {
            val before = leaves.value
            val answer = part()
            if (!unanswered(answer) || (before == leaves.value && before % 2 == 0)) return answer
            leaves.first { it % 2 == 0 }
        }
    }
}
