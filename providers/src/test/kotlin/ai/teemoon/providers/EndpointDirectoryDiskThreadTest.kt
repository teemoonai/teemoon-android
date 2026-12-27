// android-only (no Swift source): round 2, threading only. The directory's answers and the hosts it accepts are unchanged.
//
// protects: on a fresh start the session asks the directory from the main thread, and the saved copy was read there (on the app's
// lane, a wait for the launch's read; inline, the file itself). The read leaves the caller's thread.
package ai.teemoon.providers

import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotNull
import org.junit.Test

class EndpointDirectoryDiskThreadTest {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "directory-test-main").apply { isDaemon = true } }
    private val caller = executor.asCoroutineDispatcher()

    @After fun stop() { executor.shutdownNow(); EndpointDirectory.resetPersisted() }

    @Test fun theSavedDirectoryIsReadOffTheCallersThread() {
        var readOn: Thread? = null
        val saved = """{"endpoints":[{"domain":"glm-5-1.completions.near.ai","models":["zai-org/GLM-5.1-FP8"]}]}""".encodeToByteArray()
        val store = object : EndpointDirectory.BytesStore {
            override fun load(): ByteArray? { readOn = Thread.currentThread(); return saved }
            override fun save(data: ByteArray) {}
        }
        // near.ai unreachable: the saved copy answers
        val dir = EndpointDirectory(fetch = { null }, store = store)
        val callerThread = executor.submit<Thread> { Thread.currentThread() }.get()
        val base = runBlocking(caller) { dir.directBase("zai-org/GLM-5.1-FP8") }
        assertEquals("the saved copy did not answer", "https://glm-5-1.completions.near.ai/v1", base)
        assertNotNull("the saved copy was never read", readOn)
        assertNotSame("the saved directory was read on the caller's thread", callerThread, readOn)
    }
}
