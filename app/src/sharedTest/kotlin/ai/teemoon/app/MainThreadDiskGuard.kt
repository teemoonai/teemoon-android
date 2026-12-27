// Android-only, test-only: a main-thread disk read or write fails the test (1.2.2). The debug app keeps penaltyLog
// (DebugDiagnostics): the maintainer's dev phone must never crash on a violation. Tests are where one should fail.
package ai.teemoon.app

import android.os.StrictMode
import android.os.strictmode.Violation
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * StrictMode on the main thread, with a listener that records every disk read and write not on [ALLOWED].
 *
 * Shared by the Robolectric suite ([MainThreadDiskRule]) and the instrumented runner (TeemoonTestRunner). Under
 * Robolectric, platform SQLite reports through StrictMode as it does on a phone (SQLiteConnection.applyBlockGuardPolicy);
 * java.io does not (the JVM's file classes have no BlockGuard), so there the guard sees the database, and on a device
 * it sees both.
 */
object MainThreadDiskGuard {
    /** A known main-thread disk access: matched by a frame (`Class.method` prefix) anywhere in the violation's stack. */
    class Allowed(val frame: String, val reason: String)

    /**
     * Known and unavoidable, each with its reason. Add one only with a reason that would convince a reviewer; a new
     * call site that does store work on the main thread is a bug to fix, not an entry.
     */
    val ALLOWED: List<Allowed> = listOf(
        Allowed("ai.teemoon.chat.ChatDatabase\$Companion.open",
            "launch: the store is opened and probed in MainActivity.onCreate before the first frame, so a corrupt or unmigratable " +
                "file fails loud at launch (crash, never a wipe) instead of mid-chat. Moving it means a loading state first."),
        Allowed("android.app.SharedPreferencesImpl",
            "settings are SharedPreferences read from composition (AppSettings); the first read of a file waits for its load. " +
                "One small XML file per process, loaded once."),
        Allowed("android.app.ContextImpl.getDataDir", "filesDir/cacheDir getters create their directory once per process"),
        Allowed("android.app.ContextImpl.getFilesDir", "filesDir/cacheDir getters create their directory once per process"),
        Allowed("android.app.ContextImpl.getCacheDir", "filesDir/cacheDir getters create their directory once per process"),
        Allowed("ai.teemoon.app.DevStartup.onProcessStart",
            "dev builds only (the store's does nothing): a restore a kill stopped must be settled before any screen can add a " +
                "row, or a row typed after the kill could be taken for the restore's, so it runs in Application.onCreate. " +
                "Every start: the no-backup directory and two file names; the store only when a journal is there."),
        Allowed("ai.teemoon.app.ScrollTraceFile.",
            "the test's own instrument: the geometry trace a run asks for (the `scroll_trace` launch extra, src/seeding only) truncates its file and appends a " +
                "line as each layout lands, in order with it. No launch without that extra writes one."),
        Allowed("ai.teemoon.app.MainStallWatch.report",
            "the test's own instrument (androidTest only): SendGlideJankTest's `-e stallwatch true` arm appends each stall to its " +
                "file from the main looper's printer, after the stalled message has ended. Without this the first stall ends the run."),
    )

    private val seen = CopyOnWriteArrayList<Violation>()

    fun allowed(v: Violation): Boolean {
        val frames = v.stackTrace.map { "${it.className}.${it.methodName}" }
        return ALLOWED.any { a -> frames.any { it.startsWith(a.frame) } }
    }

    /** The policy; [onViolation] runs on the thread that reports (a direct executor) for every violation NOT allowed. */
    fun policy(onViolation: (Violation) -> Unit = { seen += it }): StrictMode.ThreadPolicy =
        StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites()
            .penaltyListener({ it.run() }) { v -> if (!allowed(v)) onViolation(v) }
            .build()

    /** Violations recorded since the last [take], cleared. */
    fun take(): List<Violation> = seen.toList().also { seen.clear() }

    fun describe(vs: List<Violation>): String = vs.joinToString("\n\n", prefix = "disk I/O on the main thread (${vs.size}); move it off, or allow it in MainThreadDiskGuard.ALLOWED with a reason:\n") { v ->
        v.javaClass.simpleName + "\n" + v.stackTrace.asSequence()
            .map { "${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})" }
            .filterNot { it.startsWith("android.os.StrictMode") || it.startsWith("android.os.strictmode") || it.startsWith("java.lang.Throwable") || "\$\$robo\$\$" in it }
            .take(24).joinToString("\n") { "    at $it" }
    }
}

/**
 * Fails the test when the main thread read or wrote the disk. [onMain] runs a block on the main thread (Robolectric:
 * the test thread is main); [drain] runs what the main looper has queued, because StrictMode hands a main-thread
 * violation to the listener from a posted message (it times the frame first).
 */
class MainThreadDiskRule(private val onMain: (() -> Unit) -> Unit, private val drain: () -> Unit) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            var before: StrictMode.ThreadPolicy? = null
            onMain { MainThreadDiskGuard.take(); before = StrictMode.getThreadPolicy(); StrictMode.setThreadPolicy(MainThreadDiskGuard.policy()) }
            try {
                base.evaluate()
                drain()
            } finally {
                onMain { before?.let(StrictMode::setThreadPolicy) }
            }
            val found = MainThreadDiskGuard.take()
            if (found.isNotEmpty()) throw AssertionError(MainThreadDiskGuard.describe(found))
        }
    }
}
