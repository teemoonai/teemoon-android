// Android-only (no Swift source): the held-send machine over its real storage adapter (security check of the write-ahead round, F5) —
// Robolectric SharedPreferences and real files, the same class AppState builds. Robolectric, so it lives in the motion
// package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.HeldSendDisk
import ai.teemoon.chat.HeldSendMachine
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class HeldSendDiskTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val gemma = "gemma-4-e2b"
    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences
    private val latchFile get() = File(dir, "held-sends.write-failed")
    private val latchTemp get() = File(dir, "held-sends.write-failed.tmp")

    @Before fun fresh() {
        dir = File(context.filesDir, "held-send-disk-test").apply { deleteRecursively(); mkdirs() }
        prefs = context.getSharedPreferences("held-send-disk-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    }

    /** A launch: a new adapter over the same prefs and files, as AppState builds it. */
    private fun disk() = HeldSendDisk(dir, prefs) {}

    /** The process is killed: at its next key write (or when [dead] is set), and nothing after that reaches the disk. */
    private class Killable(private val d: HeldSendMachine.Storage) : HeldSendMachine.Storage by d {
        var killOnWrite = false
        var dead = false
        /** Recording a reported failure throws (the disk took the arm, then filled). */
        var failedFails = false
        override fun write(json: String?): Boolean {
            if (dead) return false
            if (killOnWrite) { dead = true; throw IllegalStateException("killed") }
            return d.write(json)
        }
        override fun writeLatch(value: String?) {
            if (dead) return
            if (failedFails && value == HeldSendMachine.LATCH_FAILED) throw java.io.IOException("no space left on device")
            d.writeLatch(value)
        }
    }

    /** A completed phone turn that carried q1 records it kept on the phone: a write that latches when it fails. */
    private fun HeldSendMachine.keep() = turnCompleted("t", gemma, carried = setOf("q1"))

    @Test fun aWriteLandsAndTakesItsArmDown() {
        val m = HeldSendMachine(disk())
        assertTrue(m.hold("q1", "t", gemma))
        assertFalse("the arm came down", latchFile.exists())
        assertFalse(latchTemp.exists())
        assertTrue(File(dir, "held-sends.present").exists())
        assertTrue(prefs.getString(HeldSendMachine.KEY, null)!!.contains("q1"))
        assertNotNull(HeldSendMachine(disk()).held("t", gemma))
    }

    /**
     * F1 on the real adapter: launch 1 is killed in a write (its arm on disk, the key not); launch 2's FIRST call is the
     * downloads re-check, a write. It must read after the roll-forward: launch 3 has both q1's keep and launch 2's write.
     */
    @Test fun aLaunchWhoseFirstCallIsAWriteKeepsTheRolledForwardState() {
        val killable = Killable(disk())
        HeldSendMachine(killable).let { launch1 ->
            assertTrue(launch1.hold("q1", "t", gemma)); assertTrue(launch1.hold("q9", "w", gemma))
            killable.killOnWrite = true
            launch1.keep()
        }
        assertTrue("the arm survived the kill", latchFile.readText().startsWith(HeldSendMachine.ARM))
        HeldSendMachine(disk()).downloadsChanged(running = emptySet(), installed = { false })
        val launch3 = HeldSendMachine(disk())
        assertFalse(launch3.unreadable)
        assertFalse(latchFile.exists())
        assertTrue("the rolled-forward keep survived launch 2's write", "q1" in launch3.keptOnPhone("t"))
        assertNotNull("launch 2's own write landed", launch3.ended("w"))
    }

    /**
     * F1, the case the check found: a commit that failed (SharedPreferences: false, its map already changed) and a failure
     * that couldn't be recorded — the arm stays, and the next launch's first write keeps what it carries.
     */
    @Test fun aFailedCommitWhoseFailureCantBeRecordedSurvivesTheNextLaunch() {
        val d = disk()
        val killable = Killable(d)
        val launch1 = HeldSendMachine(killable)
        assertTrue(launch1.hold("q1", "t", gemma)); assertTrue(launch1.hold("q9", "w", gemma))
        val real = d.commit
        d.commit = { value -> prefs.edit().putString(HeldSendMachine.KEY, value).commit(); false }
        killable.failedFails = true
        launch1.keep()
        assertFalse("the refused commit's value is not left in the map", prefs.getString(HeldSendMachine.KEY, null)!!.contains("carried\":{\"t\""))
        assertTrue("the arm stays", latchFile.readText().startsWith(HeldSendMachine.ARM))
        d.commit = real
        HeldSendMachine(disk()).downloadsChanged(running = emptySet(), installed = { false })
        val launch3 = HeldSendMachine(disk())
        assertFalse(launch3.unreadable)
        assertTrue("q1" in launch3.keptOnPhone("t"))
        assertNotNull(launch3.ended("w"))
    }

    /** F4: a kill inside the arm's own write leaves the old latch or the new one — never a torn arm. */
    @Test fun aKillInsideTheArmWriteLeavesNoTornArm() {
        // the adapter alone: the latch as it was, the temp file never read
        val d = disk()
        d.writeLatch(HeldSendMachine.LATCH_FAILED)
        d.beforeRename = { throw IllegalStateException("killed") }
        assertTrue(runCatching { d.writeLatch(HeldSendMachine.ARM + "{\"v\":1,\"wid\":\"x\",\"raw\":\"{}\"}") }.isFailure)
        assertTrue("the kill left the temp file", latchTemp.exists())
        assertEquals("the latch as it was", HeldSendMachine.LATCH_FAILED, disk().readLatch())
        d.writeLatch(null)
        // ...and under the machine: killed inside its arm, the next launch reads the store as it was, readable
        val d2 = disk()
        val killable = Killable(d2)
        val launch1 = HeldSendMachine(killable)
        assertTrue(launch1.hold("q1", "t", gemma))
        d2.beforeRename = { killable.dead = true; throw IllegalStateException("killed") }
        launch1.keep()
        val launch2 = HeldSendMachine(disk())
        assertFalse("no torn arm: nothing latched", launch2.unreadable)
        assertNull(disk().readLatch())
        assertNotNull("the store as it was", launch2.held("t", gemma))
        assertFalse("q1" in launch2.keptOnPhone("t"))
    }

    /** L3 on the real adapter: a refused hold, whose commit already changed the prefs map, never comes back as a ghost. */
    @Test fun aRefusedHoldLeavesNoGhostInThePrefsMap() {
        val d = disk()
        val m = HeldSendMachine(d)
        assertTrue(m.hold("q1", "t", gemma))
        val real = d.commit
        d.commit = { value -> prefs.edit().putString(HeldSendMachine.KEY, value).commit(); false }
        assertFalse(m.hold("q2", "u", gemma))
        d.commit = real
        assertFalse("the map is back", prefs.getString(HeldSendMachine.KEY, null)!!.contains("q2"))
        assertNull(m.held("u", gemma))
        assertFalse("nothing latched: nothing was lost", latchFile.exists())
        assertTrue(m.hold("q3", "v", gemma))
        val relaunched = HeldSendMachine(disk())
        assertNull("no ghost hold", relaunched.held("u", gemma))
        assertNotNull(relaunched.held("v", gemma))
    }

    /** I1 on the real adapter: a refused FIRST hold leaves no marker and no latch — the key reads as never written. */
    @Test fun aRefusedFirstHoldLeavesNoMarker() {
        val d = disk()
        d.commit = { value -> prefs.edit().putString(HeldSendMachine.KEY, value).commit(); false }
        val m = HeldSendMachine(d)
        assertFalse(m.hold("q1", "t", gemma))
        assertFalse(File(dir, "held-sends.present").exists())
        assertFalse(latchFile.exists())
        assertFalse(HeldSendMachine(disk()).unreadable)
    }
}
