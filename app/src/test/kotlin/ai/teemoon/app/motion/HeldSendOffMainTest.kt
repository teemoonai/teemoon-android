// Android-only (1.2.2): the held-send state is never read on the main thread, and "not loaded yet" is never "nothing held".
//
// Every device suite died in its default mode on HeldSendDisk's reads: the launch sweep and each draw of a chat read its
// files on the main thread, which the instrumented runner's guard fails the run for. Here the app's own launch, a chat, a
// send and a delete run under that guard on the JVM (MainThreadDiskRunner), and a storage whose first read is held back
// shows what each does before it lands.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.providers.DiskLane
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.SecretCipher
import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(MainThreadDiskRunner::class)
@Config(application = android.app.Application::class, shadows = [DiskAwareContextImpl::class])
class HeldSendOffMainTest {
    @get:Rule val mainThreadDisk = robolectricMainThreadDisk()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    /** Opened off the main thread, as AppState opens it: the first open of a name checks its directory. */
    private val prefs by lazy {
        var opened: android.content.SharedPreferences? = null
        Thread { opened = context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE) }.also { it.start(); it.join(10_000) }
        opened!!
    }
    private val present get() = File(context.filesDir, "held-sends.present")
    private val gemma = "gemma-4-e2b"
    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(blob: ByteArray) = blob.reversedArray()
    }
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val vms = ArrayList<ChatViewModel>()

    /** m-1 is phone-only in chat t and its row is stored; m-gone was too, and a kill took the process between its row's delete and its mark's. */
    @Before fun theLastLaunch() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        prefs.edit().clear().putString(HeldSendMachine.KEY, """{"held":[],"phoneOnly":{"t":{"m-1":"$gemma","m-gone":"$gemma"}},"wid":"w"}""").commit()
        present.createNewFile()
    }
    @After fun close() { vms.forEach { it.viewModelScope.cancel() }; scope.cancel(); idle() }

    /** Also between two steps of one test: StrictMode reports at most ten violations a looper turn, allowed ones included. */
    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idle()
    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) { assertTrue(what, System.currentTimeMillis() < end); idle(); Thread.sleep(5) }
    }
    private fun dao() = FakeChatDao().apply {
        threads += ThreadEntity("t", null, 0L)
        messages += MessageEntity("m-1", "t", "user", "a question for the phone", 1L)
    }
    private fun vm(dao: FakeChatDao, held: HeldSendMachine) = ChatViewModel(repo = ChatRepository(dao), threadId = "t",
        provider = { Provider.fireworks }, credential = { "sk" }, heldSends = held,
        makeTransport = { _, _, _, _ -> object : ai.teemoon.inference.GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<ai.teemoon.inference.Tool>, onPartial: (String) -> Unit): ai.teemoon.inference.TurnResult {
                sent += messages.toString(); onPartial("an answer"); return ai.teemoon.inference.TurnResult(content = "an answer") } } }).also { vms += it }
    private val sent = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** The app's own launch, its sweep, then the chat drawn, a send and a remove: no disk work on the main thread (the rule), each answer right. */
    @Test fun theLaunchTheChatASendAndADeleteReadNothingOnTheMainThread() {
        val dao = dao()
        val app = AppState(context, dao, keyCipher = PlainCipher, scope = scope, mayHoldSends = true)
        until("the launch sweep dropped the orphan") { app.heldSends.markedRows()["t"] == setOf("m-1") }
        val vm = vm(dao, app.heldSends)
        idle(); vm.restore(dao.messages.toList())
        assertNull("nothing waits, and nothing is unreadable", vm.heldLine(null, gemma))
        assertEquals(setOf("m-1"), vm.notSent())
        idle(); vm.send("a question for the cloud")
        until("the cloud turn ended") { sent.size == 1 && !vm.state.value.isStreaming }
        assertFalse("the phone's question left the phone", sent.single().contains("a question for the phone"))
        idle(); vm.removeQuestion("m-1")
        until("its mark went with its row") { app.heldSends.markedRows().isEmpty() }
    }

    /** A phone turn's context window, asked as it is sent (a held release too): which accelerator ran last is a file. */
    @Test fun aPhoneTurnsWindowIsAskedOffTheMainThread() {
        val app = AppState(context, keyCipher = PlainCipher, scope = scope)
        val model = app.localCatalog.first { it.id == LocalModelCatalog.all[0].id }
        app.localStorage.file(model).let { it.parentFile!!.mkdirs(); it.writeText("weights"); app.localStorage.landed(it) }
        idle(); assertTrue(app.localContextTokens(Provider.local(model))!! > 0)
    }

    /** A lane whose work waits for [gate]: the read has been asked for and has not landed. */
    private class Held(val gate: CountDownLatch, private val lane: DiskLane = DiskLane.ordered("test-held")) : DiskLane by lane {
        init { lane.run { gate.await(10, TimeUnit.SECONDS) } }
    }
    /** Runs [ask] while the read is held back, and lets it land only after [ask] has been waiting a while. */
    private fun <T> beforeTheReadLands(ask: (HeldSendMachine) -> T): T {
        val gate = CountDownLatch(1)
        var landed = false
        val machine = HeldSendMachine(HeldSendDisk(context.filesDir, prefs, Held(gate)) {})
        Thread { Thread.sleep(150); landed = true; gate.countDown() }.start()
        return ask(machine).also { assertTrue("answered before the state was known", landed) }
    }
    private fun relaunched() = HeldSendMachine(HeldSendDisk(context.filesDir, prefs, DiskLane.ordered("test-relaunched")) {})

    @Test fun aChatOpenedBeforeTheReadLandsShowsWhatIsHeld() {
        val dao = dao()
        assertEquals(setOf("m-1"), beforeTheReadLands { vm(dao, it).run { restore(dao.messages.toList()); notSent() } })
        assertNull("not loaded yet read as unreadable", beforeTheReadLands { vm(dao, it).heldLine(null, gemma) })
    }

    @Test fun aSendBeforeTheReadLandsLeavesThePhonesQuestionOut() {
        val dao = dao()
        beforeTheReadLands { vm(dao, it).run { restore(dao.messages.toList()); send("a question for the cloud") } }
        until("the cloud turn went out") { sent.size == 1 }
        assertTrue(sent.single().contains("a question for the cloud"))
        assertFalse("the phone's question left the phone", sent.single().contains("a question for the phone"))
    }

    /** A hold is a write of the whole state: made from "nothing held" it would have wiped the marks. */
    @Test fun aHoldBeforeTheReadLandsKeepsWhatWasThere() {
        assertTrue(beforeTheReadLands { it.hold("m-2", "t", gemma) })
        assertEquals(setOf("m-1", "m-gone", "m-2"), relaunched().phoneOnly("t"))
        assertEquals(listOf("m-2"), relaunched().held("t", gemma)?.messageIDs)
    }

    @Test fun aDeleteBeforeTheReadLandsTakesOnlyItsOwnMark() {
        assertTrue(beforeTheReadLands { it.forgetRows("t", setOf("m-gone")) })
        assertEquals(setOf("m-1"), relaunched().phoneOnly("t"))
    }

    /** The process goes before its read landed: the next launch finds everything as it was. */
    @Test fun aKillBeforeTheReadLandsLosesNothing() {
        HeldSendMachine(HeldSendDisk(context.filesDir, prefs, Held(CountDownLatch(1))) {})
        assertEquals(setOf("m-1", "m-gone"), relaunched().phoneOnly("t"))
        assertFalse(relaunched().unreadable)
    }

    /** Unreadable is a read that answered with no value the machine knows; it stays so for every look, and is never "nothing held". */
    @Test fun anUnreadableStateIsNotAStateStillLoading() {
        prefs.edit().putString(HeldSendMachine.KEY, "not json").commit()
        assertTrue(beforeTheReadLands { it.unreadable })
        assertEquals(HeldSendMachine.Copy.UNREADABLE, vm(dao(), relaunched()).heldLine(null, gemma))
    }

    private val latchFile get() = File(context.filesDir, "held-sends.write-failed")
    private fun onItsLane(name: String, lane: DiskLane = DiskLane.ordered(name)) = HeldSendDisk(context.filesDir, prefs, lane) {}

    /** Memory is what the disk has after a latch write too: the look behind an arm, a failure or a take-down never answers from before it. */
    @Test fun theLatchReadsWhatWasLastWritten() {
        val disk = onItsLane("test-latch")
        assertNull(disk.readLatch())
        disk.writeLatch(HeldSendMachine.LATCH_FAILED)
        assertEquals(HeldSendMachine.LATCH_FAILED, disk.readLatch())
        assertEquals(HeldSendMachine.LATCH_FAILED, onItsLane("test-latch-relaunched").readLatch())
        disk.writeLatch(null)
        assertNull(disk.readLatch())
        assertFalse(latchFile.exists())
    }

    /** A lane whose [failing]th read throws [fault], and that tells [queued] each read it has queued (on the thread that asked). */
    private class Faulty(private val failing: Int, private val fault: Throwable, private val lane: DiskLane = DiskLane.ordered("test-faulty")) : DiskLane by lane {
        var queued: (Int) -> Unit = {}
        private val starts = java.util.concurrent.atomic.AtomicInteger()
        override fun <T> start(work: () -> T): DiskLane.Loaded<T> {
            val n = starts.incrementAndGet()
            return lane.start { if (n == failing) throw fault; work() }.also { queued(n) }
        }
    }

    /** A read that threw is not kept, whatever it threw: that look gets it, and the next one reads the disk again. */
    @Test fun aReadThatThrewIsReadAgainAtTheNextLook() {
        latchFile.writeText(HeldSendMachine.LATCH_FAILED)
        for (fault in listOf(java.io.IOException("the disk did not answer"), OutOfMemoryError("no room to read it"))) {
            val latch = onItsLane("", Faulty(failing = 1, fault))   // built: the latch's read is the first queued, the key's the second
            assertTrue("the look was answered", runCatching { latch.readLatch() }.isFailure)
            assertEquals(HeldSendMachine.LATCH_FAILED, latch.readLatch())
            val key = onItsLane("", Faulty(failing = 2, fault))
            assertTrue("the look was answered", runCatching { key.read() }.isFailure)
            assertTrue(key.read()!!.contains("m-1"))
        }
        latchFile.delete()
    }

    /** A commit the disk refused is the write's own answer on its lane too, and what was there before is what is read after it. */
    @Test fun aRefusedCommitIsItsWritesAnswer() {
        // as a full disk does it: the map already changed
        val disk = onItsLane("test-refused").also { it.commit = { value -> prefs.edit().putString(HeldSendMachine.KEY, value).commit(); false } }
        val before = disk.read()
        assertFalse(disk.write("""{"held":[],"phoneOnly":{"t":{"m-9":"$gemma"}},"wid":"x"}"""))
        assertEquals("a refused value read back", before, disk.read())
        assertEquals(before, prefs.getString(HeldSendMachine.KEY, null))
    }

    /**
     * A look off the main thread whose read threw queues its retry; Main writes the latch before that look has kept it. The
     * retry was queued BEFORE the write, so kept after it it answered every later look from before the write: a failure
     * recorded on disk and read as no latch at all.
     */
    @Test fun aRetriedReadNeverReplacesTheReadBehindANewerWrite() {
        latchFile.delete()
        val retryQueued = CountDownLatch(1); val keep = CountDownLatch(1)
        val lane = Faulty(failing = 1, java.io.IOException("the disk did not answer"))
        val disk = onItsLane("", lane)
        lane.queued = { n -> if (n == 3) { retryQueued.countDown(); keep.await(10, TimeUnit.SECONDS) } }   // 3: the first read queued after the two of the launch
        val look = Thread { runCatching { disk.readLatch() } }.also { it.start() }
        assertTrue(retryQueued.await(10, TimeUnit.SECONDS))
        val write = Thread { disk.writeLatch(HeldSendMachine.LATCH_FAILED) }.also { it.start() }
        write.join(500)   // it has written by now, or it waits for the look
        keep.countDown(); look.join(10_000); write.join(10_000)
        assertEquals(HeldSendMachine.LATCH_FAILED, latchFile.readText())
        assertEquals("the look kept a read from before the write", HeldSendMachine.LATCH_FAILED, disk.readLatch())
        latchFile.delete()
    }

    /** A write is on the disk when its call returns, as before: the machine arms, writes and takes the arm down in that order. */
    @Test fun aHoldIsOnTheDiskWhenItReturns() {
        assertTrue(relaunched().hold("m-3", "t", gemma))
        assertTrue(prefs.getString(HeldSendMachine.KEY, null)!!.contains("m-3"))
        assertFalse("the arm came down", File(context.filesDir, "held-sends.write-failed").exists())
    }
}
