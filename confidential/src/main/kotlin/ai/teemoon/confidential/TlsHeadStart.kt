// ports: teemoon/Confidential/TLSHeadStart.swift (iOS v1.2.1; backlog #52)
//
// The model node's TLS probe needs only the direct host, not the record, so it starts beside the record fetch and
// `adopt` hands it to `verifyTls`. Until then nothing reads it: `tlsJob` is still set only at adopt, so the gate
// (verdictsPending / tlsPending) sees the probe exactly when it saw it before — only the work started earlier.
//
// Android: the session's scope runs every call here on one dispatcher (the main thread in the app, the test scheduler
// under test), as iOS's @MainActor class does; nothing here is shared across threads.
package ai.teemoon.confidential

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * One TLS probe's answer: the verdict the session writes, and the typed seam's probe values beside it (display only; null from the
 * legacy seam or a throw). Android merge of backlog #52 onto #10 part 2: the head start runs the same seam [ConfidentialSession.verifyTls]
 * would, so a probe started early keeps its values exactly as one started at adopt.
 */
data class TlsProbeRun(val verification: TlsAttestation, val probe: TlsProbeCheck? = null)

class TlsHeadStart(private val scope: CoroutineScope) {
    private class Running(val context: String?, val attempt: Int, val task: Deferred<TlsProbeRun>)

    private var running: Running? = null

    /**
     * Starts [probe] for the fetch of ([context], [attempt]). Never hand this task to the gate before its record is adopted;
     * [take] is the only way out. Android starts it once the fetch's direct host is resolved and probes THAT host (T4,
     * 2026-11-06), where iOS's head start asks the directory itself: the same moment (the host is the probe's only input).
     */
    fun start(context: String?, attempt: Int, probe: suspend () -> TlsProbeRun) {
        cancel()
        running = Running(context, attempt, scope.async { probe() })
    }

    /** The probe started for this fetch, once. Any other probe is cancelled: a later fetch probes again. */
    fun take(context: String?, attempt: Int): Deferred<TlsProbeRun>? {
        val r = running ?: return null
        running = null
        if (r.context != context || r.attempt != attempt) { r.task.cancel(); return null }
        return r.task
    }

    /** A fetch that adopts no record: its probe answers nobody. Null cancels whichever probe is running. */
    fun cancel(attempt: Int? = null) {
        val r = running ?: return
        if (attempt != null && r.attempt != attempt) return
        r.task.cancel()
        running = null
    }

    val isRunning: Boolean get() = running != null
}
