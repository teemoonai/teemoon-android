// ports: teemoonTests/HeldSendTests.swift @ iOS port pending (1.2.2) (rule 3 on the app's downloads: a delete of landed weights)
//
// The security review of the held send's rules round (2026-12-18), item 1: AppState ended holds only when the downloader's
// jobs emitted, and deleting a file that had landed (no job) emits nothing — the hold survived, and a later download of
// the same model sent the question by itself. Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AppState
import ai.teemoon.providers.LocalModelCatalog
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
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
class HeldSendDeleteWeightsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    // AppState launches on Main: a test dispatcher of its own, set and torn down, so no other motion test inherits it (Fable F5)
    private val dispatcher = StandardTestDispatcher()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @After fun teardown() {
        // Close every AppState and DRAIN it before Main is reset: a coroutine of AppState's that is inside withContext(IO)
        // when the test ends resumes on Main afterwards, and with Main reset that throws — reported by the next runTest in
        // this JVM (RefusedSealedSendTest's "uncaught exceptions before the test started", final lows).
        built.forEach { it.cancel() }
        val until = System.currentTimeMillis() + 10_000
        while (built.any { job -> job.children.any { !it.isCompleted } } && System.currentTimeMillis() < until) { dispatcher.scheduler.advanceUntilIdle(); Thread.sleep(5) }
        dispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
    }
    /**
     * The scope of every AppState a test built (AppState's own coroutines): ended after it, so none of them resumes on Main
     * inside a later test (final lows).
     */
    private val built = mutableListOf<kotlinx.coroutines.Job>()
    private fun ownScope() = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob().also { built += it } + kotlinx.coroutines.Dispatchers.Main.immediate)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Before fun fresh() {
        Dispatchers.setMain(dispatcher)
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        File(context.filesDir, "LocalModels").deleteRecursively()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "held-sends.present").delete()
    }

    private fun AppState.land(model: ai.teemoon.providers.LocalModel) {
        val f = localStorage.file(model); f.parentFile!!.mkdirs(); f.writeBytes(ByteArray(8)); localStorage.landed(f)
    }

    /** Landed, not shown, deleted, downloaded again, shown: nothing is sent, and the waiting line is gone. */
    @Test fun deletingLandedWeightsEndsTheHold() {
        val state = AppState(context, scope = ownScope(), mayHoldSends = true)
        val model = state.localCatalog.first { it.id == LocalModelCatalog.all[0].id }
        val machine = state.heldSends
        machine.hold("m-1", "t", model.id)
        state.land(model)                 // the file landed; the chat was not shown, so nothing was released
        state.recheckHeldDownloads()
        assertNotNull("a landed file keeps its hold", machine.held("t"))

        state.deleteWeights(model)        // no job: the downloader's jobs do not change
        assertNull("the delete ends the hold", machine.held("t"))
        assertEquals(listOf("m-1"), machine.ended("t")?.messageIDs)

        state.land(model)                 // downloaded again
        state.recheckHeldDownloads()
        assertTrue(state.heldModelRunnable(model.id))
        assertNull("shown: nothing is released", machine.release("t", model.id, state::heldModelRunnable, exists = { true }))
        assertNull("the waiting line is gone", machine.line("t", null, model.id) { "gemma" })
    }

    /**
     * the review's parity round, 6 (the F3 prefs-reset gap): the prefs file is reset — or found corrupt and read as empty — while a
     * phone-only mark was in it. The marker file says a key was written: the key reads as unreadable (fail closed), never as
     * "nothing held". Delete all chats clears both.
     */
    @Test fun aResetPrefsFileReadsUnreadableNotEmpty() {
        val state = AppState(context, scope = ownScope(), mayHoldSends = true)
        state.heldSends.hold("m-1", "t", LocalModelCatalog.all[0].id)
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()   // the reset
        val relaunched = AppState(context, scope = ownScope(), mayHoldSends = true)
        assertTrue("fail closed", relaunched.heldSends.unreadable)
        relaunched.heldSends.forgetAll()
        assertFalse(relaunched.heldSends.unreadable)
        assertFalse(AppState(context, scope = ownScope(), mayHoldSends = true).heldSends.unreadable)
    }

    /**
     * The first-run redesign off, as the app ships (the maintainer's call, 2026-12-22): the app's own AppState holds nothing,
     * and a hold an earlier beta left on the key is not sent when its model lands — it ends, and reads as not sent.
     */
    @Test fun theShippedAppNeverSendsAnEarlierBetasHold() {
        val beta = AppState(context, scope = ownScope(), mayHoldSends = true)
        val model = beta.localCatalog.first { it.id == LocalModelCatalog.all[0].id }
        assertTrue(beta.heldSends.hold("m-1", "t", model.id))

        val shipped = AppState(context, scope = ownScope())
        assertFalse("nothing new waits", shipped.heldSends.hold("m-2", "t2", model.id))
        shipped.land(model)
        shipped.recheckHeldDownloads()
        assertTrue(shipped.heldModelRunnable(model.id))
        assertNull(shipped.heldSends.release("t", model.id, shipped::heldModelRunnable, exists = { true }))
        assertEquals("shown as not sent", listOf("m-1"), shipped.heldSends.ended("t")?.messageIDs)

        val later = AppState(context, scope = ownScope(), mayHoldSends = true)
        assertNull("nor by a later version that holds again", later.heldSends.release("t", model.id, later::heldModelRunnable, exists = { true }))
    }
}
