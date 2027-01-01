// Android-only, test-only (1.2.2): the start's clear of a copied key, now that its flag is read off the main thread.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Clipboard.onProcessStart under MainThreadDiskGuard: the pending flag is read on another thread, and what the start
 * did before still happens — a key whose clear was pending when the process died is cleared, and something copied in
 * this process is left alone.
 */
@RunWith(MainThreadDiskRunner::class)
@Config(application = android.app.Application::class, shadows = [DiskAwareContextImpl::class])
class ClipboardStartTest {
    @get:Rule val mainThreadDisk = robolectricMainThreadDisk()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val clipboard get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val threads = mutableListOf<Thread>()
    /** Another thread, joined: the start's read has finished when [start] returns, and what it posted waits on the looper. */
    private val offMain = Executor { r -> Thread(r).also { threads += it; it.start(); it.join(5_000) } }

    private fun start() { Clipboard.onProcessStart(context, offMain); Shadows.shadowOf(Looper.getMainLooper()).idle() }
    /** A key copied by a process that then died without its alarm: the clip and the flag on disk are all that is left. */
    private fun aKeyLeftByADeadProcess() {
        val t = Thread { Clipboard.copySensitive(context, "sk-left-behind") }   // not the main thread: the copy is the earlier process's
        t.start(); t.join(5_000)
        Clipboard.simulateProcessDeath(); Clipboard.simulateForceStop(context)
    }

    @Before fun fresh() { Clipboard.simulateProcessDeath() }

    @Test fun aKeyPendingAtTheStartIsCleared() {
        aKeyLeftByADeadProcess()
        assertEquals("sk-left-behind", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        start()
        assertNotEquals("the key outlived a force-stop and a restart", "sk-left-behind", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue("the flag's file was read on the main thread", threads.isNotEmpty() && threads.none { it === Thread.currentThread() })
    }

    @Test fun somethingCopiedInThisProcessBeforeTheReadLandsIsLeftAlone() {
        aKeyLeftByADeadProcess()
        // the read finds the flag set, and its clear is posted; the user copies before the looper reaches it
        Clipboard.onProcessStart(context, offMain)
        Clipboard.copy(context, "copied since")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals("copied since", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test fun nothingPendingClearsNothing() {
        clipboard.setPrimaryClip(ClipData.newPlainText("other", "from another app"))
        start()
        assertEquals("from another app", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }
}
