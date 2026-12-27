// Android-only, test-only (1.2.2): the long-thread fixture is in the store whole, or not at all.
//
// UserJourneysTest.aLongThreadOpensOnItsNewestMessage timed out in two full-class device runs of the 1.2.2 line and
// passed alone. On the JVM the same journey, run after any other journey in the same process, opened on "reply 31" of
// 60 and stayed there: the view model held 32 messages, the store 60. The fixture wrote the thread a row at a time on
// IO while the app was already drawing. A launch reads the list of chats once and opens the newest (MainActivity); in a
// warm process the fixture's thread row is there by then, so the launch opens the long thread while its messages are
// still being written, and ChatViewModel.restore keeps the first list it is handed (afterwards the view model is the
// thread's only writer). The newest message never arrives on screen, and the journey waits for it until it times out.
// In a cold process the launch's read comes first, finds no chat and opens an empty one: the journey passes alone.
//
// Nothing in the app writes a chat a row at a time under an open screen (a turn writes through its own view model; an
// import inserts each chat in one transaction), so this is the fixture's race, and the fixture is what changes.
package ai.teemoon.app

import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class LongThreadSeedTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var dir: File
    private lateinit var db: ChatDatabase
    private lateinit var repo: ChatRepository

    @Before fun open() {
        dir = File(context.cacheDir, "long-thread-seed").also { it.deleteRecursively(); it.mkdirs() }
        db = ChatDatabase.builder(context, File(dir, "chat.db").path).build()
        repo = ChatRepository(db.chatDao())
    }

    @After fun close() { db.close(); dir.deleteRecursively() }

    /** What a launch can find: at every moment the store holds the long thread, it holds all of it. */
    @Test fun aReaderNeverFindsTheLongThreadInPart() {
        val turns = 60
        val seeded = AtomicBoolean(false)
        val seen = sortedSetOf<Int>()
        val seeding = Thread { runBlocking { UiTestSeeding.seedLongThread(repo, turns) }; seeded.set(true) }
        seeding.start()
        // the launch's read, as often as the store will answer while the fixture writes, and once more after it is done
        runBlocking(Dispatchers.IO) {
            while (!seeded.get()) seen += repo.messages("uitest-long").first().size
            seen += repo.messages("uitest-long").first().size
        }
        seeding.join(30_000)
        assertEquals("the long thread was readable part-written (message counts a reader found: $seen)", sortedSetOf(0, turns), (seen + 0).toSortedSet())
    }

    /** The fixture still leaves what the journeys and the follow suites open: both chats, the long one's turns in order, its title. */
    @Test fun theFixtureIsWhatItWas() = runBlocking {
        withContext(Dispatchers.IO) {
            assertEquals("long thread seeded: 60 turns", UiTestSeeding.seedLongThread(repo, 60))
            val long = repo.messages("uitest-long").first()
            assertEquals(60, long.size)
            assertEquals((0 until 60).map { seedMessageId("long", it) }, long.map { it.id })
            assertTrue(long.first().content.startsWith("question 0:")); assertEquals("user", long.first().role)
            assertTrue(long.last().content.startsWith("reply 59:")); assertEquals("assistant", long.last().role)
            assertEquals(listOf("scratch", "scratch reply"), repo.messages("uitest-scratch").first().map { it.content })
            val threads = repo.threads().first().associateBy { it.id }
            assertEquals("long thread (60 turns)", threads["uitest-long"]?.title)
            assertEquals("scratch", threads["uitest-scratch"]?.title)
            assertTrue("the scratch chat must stay older than the long thread", threads["uitest-scratch"]!!.timestamp < threads["uitest-long"]!!.timestamp)
            // a second launch finds the thread and leaves it
            assertEquals("long thread present", UiTestSeeding.seedLongThread(repo, 60))
            assertEquals(60, repo.messages("uitest-long").first().size)
        }
    }
}
