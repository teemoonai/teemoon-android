// Android-only (no Swift source): where the held-send machine keeps its state on this platform (#65 4a). Was AppState's
// inline object; a class of its own so a Robolectric test runs it over real SharedPreferences and real files (security
// check of the write-ahead round, F5).
package ai.teemoon.app

import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.providers.DiskLane
import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream

/**
 * #65 4a: HELD and the phone-only marks under the settings key [HeldSendMachine.KEY] in [prefs]; the write-failed latch
 * (an ARM, a write-ahead record, or a reported failure) in a file of its own in [dir], read by every launch.
 *
 * All of it runs on [disk], never on the main thread that asks (1.2.2: the launch sweep and every draw of a chat read the
 * files there). Both are read once, started as this is built; every look after that is answered from memory.
 * - NOT LOADED YET is a wait, never an answer: a look that arrives before the read has landed (a send, a chat drawn, a
 *   delete, the sweep) waits for that same read, so nothing can take "not known" for "nothing held". A process killed
 *   before it lands has changed nothing.
 * - UNREADABLE is a read that answered: it threw (to that look, as before; the next look reads the disk again), or what it
 *   found is no value the machine knows.
 * - A write is still on the disk when the call returns (the machine's order: arm, key, arm down); the caller waits for it.
 *   What it left is read back behind it, so memory is what the disk has, a refused or failed write included.
 * - One look or write at a time (each is synchronized): queueing a read and keeping it are one step. A look off the main
 *   thread whose read threw queued its retry, Main wrote and kept the read behind its write, and the look then kept its
 *   own, queued before that write: every later look was answered from before it (review of 1.2.2). The lane's own work
 *   takes no lock, so a caller that waits here is never waited for by it.
 */
internal class HeldSendDisk(
    private val dir: File,
    private val prefs: SharedPreferences,
    private val disk: DiskLane = DiskLane.Inline,
    private val log: (String) -> Unit,
) : HeldSendMachine.Storage {
    /**
     * The prefs-reset gap (F3, closed in the parity round, 2026-12-18): a prefs file that is reset — or that Android finds
     * corrupt and silently reads as empty — gave back NO key, which reads as nothing held: every phone-only mark gone,
     * fail-open. A marker FILE beside it says a key was written; present with no key, the key reads as a value no one can
     * parse, so the machine fails closed (unreadable). No schema change: a file in the app's own files directory.
     */
    private val present get() = File(dir, "held-sends.present")
    private val latchFile get() = File(dir, "held-sends.write-failed")
    private val latchTemp get() = File(dir, "held-sends.write-failed.tmp")

    /** A test's kill between the arm's temp file and its rename (F4): nothing after it happens. */
    internal var beforeRename: () -> Unit = {}

    private var latch = disk.start(::readLatchFile)
    private var key = disk.start(::readKey)

    // Throwable: a read that died of an Error is not kept either, or every look of this process would get it again
    @Synchronized override fun readLatch(): String? = try { latch.get() } catch (e: Throwable) { latch = disk.start(::readLatchFile); throw e }

    @Synchronized override fun writeLatch(value: String?) {
        val written = disk.start { writeLatchFile(value) }
        latch = disk.start(::readLatchFile)
        written.get()
    }

    @Synchronized override fun read(): String? = try { key.get() } catch (e: Throwable) { key = disk.start(::readKey); throw e }

    @Synchronized override fun write(json: String?): Boolean {
        val written = disk.start { writeKey(json) }
        key = disk.start(::readKey)
        return written.get()
    }

    // an empty file (from before arms) held nothing: it reads as a reported failure (not an arm). The temp file is never
    // read: a kill inside a latch write leaves it, and the latch as it was.
    private fun readLatchFile(): String? = if (latchFile.exists()) latchFile.readText().ifEmpty { HeldSendMachine.LATCH_FAILED } else null

    /**
     * ATOMIC (security check of the write-ahead round, F4): the value goes to a temp file, fsynced, then renamed over the latch, and the
     * directory is synced — a kill inside it leaves the old latch or the new one, never a torn arm. Fsynced (I1): an arm or
     * a failure is on the disk before the write it guards.
     */
    private fun writeLatchFile(value: String?) {
        if (value == null) {
            if (!latchFile.delete() && latchFile.exists()) throw java.io.IOException("the held-send latch was not deleted")
            return
        }
        FileOutputStream(latchTemp).use { it.write(value.toByteArray()); it.fd.sync() }
        beforeRename()
        if (!latchTemp.renameTo(latchFile)) throw java.io.IOException("the held-send latch was not renamed into place")
        // the rename itself is durable once the directory is synced (best effort: not every filesystem lets one open it)
        runCatching { java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) } }
    }

    private fun readKey(): String? {
        val v = prefs.getString(HeldSendMachine.KEY, null)?.ifEmpty { null }
        return v ?: if (present.exists()) LOST else null
    }

    // F3 (Fable review of the stopping-turn round): commit(), not apply() — the phone-only mark is on disk before the question's Room row
    // is written (ChatViewModel.hold writes the mark first), so a kill between them never leaves an unmarked question.
    // The marker is written before a value and removed after the key is cleared: never a value without it.
    // A commit that returns false has already changed the prefs map in memory (security check of the write-id round, L3): what was
    // refused would read back, and the next save would write it — a ghost hold. The map goes back to what it held, and a
    // marker this call made goes with it.
    private fun writeKey(json: String?): Boolean {
        val created = json != null && !present.exists()
        if (created && !runCatching { present.createNewFile() }.getOrDefault(false) && !present.exists()) return false
        val before = prefs.getString(HeldSendMachine.KEY, null)
        val ok = commit(json ?: "")
        if (!ok) {
            log("[held] the held-send key was not written")
            prefs.edit().apply { if (before == null) remove(HeldSendMachine.KEY) else putString(HeldSendMachine.KEY, before) }.commit()
            if (created) present.delete()
        } else if (json == null) present.delete()
        return ok
    }

    /** The commit itself: a test makes it return false the way a full disk does (the map already changed). */
    internal var commit: (String) -> Boolean = { value -> prefs.edit().putString(HeldSendMachine.KEY, value).commit() }

    companion object {
        /** What [read] gives for a key that was written and is gone: a value no one can parse, so the machine fails closed. */
        internal const val LOST = "\u0000held-sends key lost"
    }
}
