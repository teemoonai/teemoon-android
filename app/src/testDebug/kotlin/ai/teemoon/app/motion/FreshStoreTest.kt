// Android-only, test-only (1.2.2): a seeded launch's fresh store starts the held-send state fresh too. The process's one
// AppState outlives a journey, so one journey's fault or marks used to be the next one's.
package ai.teemoon.app.motion

import ai.teemoon.app.*

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.providers.SecretCipher
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class FreshStoreTest {
    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(blob: ByteArray) = blob.reversedArray()
    }

    @Test fun aFreshStoreLeavesNothingOfTheLastJourneysHeldState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val app = AppState(context, keyCipher = PlainCipher, scope = scope, mayHoldSends = true)
        val dao = FakeChatDao().apply { threads += ThreadEntity("t", null, 0L); messages += MessageEntity("m-1", "t", "user", "held", 1L) }
        val repo = ChatRepository(dao)
        // the last journey: a held question, its chat still open, then a fault
        assertTrue(app.heldSends.hold("m-1", "t", "gemma-4-e2b"))
        // a chat that could send: a question asked into it after the wipe shows unless the chat was told it is gone
        val open = ChatViewModel(repo = repo, threadId = "t", provider = { ai.teemoon.providers.Provider.fireworks }, credential = { "sk" }, heldSends = app.heldSends)
        app.openChats["t"] = open
        app.heldSends.storeFault()
        assertTrue(open.heldUnreadable)

        LaunchSeeding.freshStore(app, repo)

        assertFalse("the next journey reads the last one's fault", app.heldSends.unreadable)
        assertEquals("its marks went with its chats", emptyMap<String, Set<String>>(), app.heldSends.markedRows())
        assertTrue(dao.threads.isEmpty())
        open.send("into a chat that is gone")
        assertTrue("the open chat was told", open.state.value.messages.isEmpty())
        assertTrue("a journey can hold again", app.heldSends.hold("m-2", "t2", "gemma-4-e2b"))
        scope.cancel()
    }
}
