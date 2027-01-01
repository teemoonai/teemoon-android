// Android-only, test-only (1.2.2): the stores the app calls from the main thread, under MainThreadDiskGuard.
//
// A device run in the guard's log mode named main-thread disk work in Keystore.load, ConfigStore.write, LocalModelStorage,
// AttachmentFiles.sweep and LiveCatalogStore's files. Each store now does its file work on a DiskLane the app hands it.
// Here each is built the way AppState builds it and called from the main thread (the test thread, under Robolectric)
// the way composition, a tap and the launch call it: MainThreadDiskRunner reports every file call the store makes on
// that thread and the rule fails the test on one. Each test also holds what the store promised before the move:
// memory answers at once, files land in the order asked, a reader never gets ahead of a load.
//
// TEEMOON_INLINE_LANES=1 runs the same tests with DiskLane.Inline, the stores as they were: every one fails on its site.
//
// Second round (1.2.2, the device run that died at start in 11 of 15 classes): the endpoint directory's save, the audits
// index's files, the session-affinity key, the downloader's room check and bundle, Roboto Flex's presence, and the
// journeys' arm marker and planted config.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import ai.teemoon.chat.AttachmentFiles
import ai.teemoon.providers.ConfigLoad
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.DiskLane
import ai.teemoon.providers.KeyPresence
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.Keystore
import ai.teemoon.providers.LiveCatalogStore
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.LocalModelDownloader
import ai.teemoon.providers.LocalModelStorage
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderAccounts
import ai.teemoon.providers.ProviderCredentials
import ai.teemoon.providers.SecretCipher
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(MainThreadDiskRunner::class)
@Config(application = android.app.Application::class, shadows = [DiskAwareContextImpl::class])
class MainThreadDiskSitesTest {
    @get:Rule(order = 0) val tmp = TemporaryFolder()
    @get:Rule(order = 1) val mainThreadDisk = robolectricMainThreadDisk()

    private lateinit var dir: File
    private val inline = System.getenv("TEEMOON_INLINE_LANES") == "1"
    private fun lane(name: String): DiskLane = if (inline) DiskLane.Inline else DiskLane.ordered("test-$name")
    /** What the Android Keystore does to a blob, without one: the JVM has none. */
    private object PlainCipher : SecretCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(blob: ByteArray) = blob.reversedArray()
    }

    @Before fun folder() { dir = tmp.newFolder() }

    // ---- ConfigStore.write ---------------------------------------------------------------------------------------------------

    @Test fun aConfigSaveIsInMemoryAtOnceAndItsFileFollowsInOrder() {
        val file = File(dir, "providers.json")
        val disk = lane("config")
        val store = ConfigStore(file, disk = disk)
        val places = listOf(Provider.nearAI, Provider.grok, Provider.fireworks)
        // three saves in a row from the main thread, as adding places does: each is what the store answers with at once
        for (n in 1..3) {
            store.save(places.take(n), places[n - 1].id)
            assertEquals(n, store.snapshot.providers.size)
            assertEquals(places[n - 1].id, store.snapshot.selectedProviderId)
        }
        store.flush()
        // the last save asked for is the one on disk: read back by a fresh store, off the main thread as the launch's is not
        var reread: ConfigLoad? = null
        Thread { reread = ConfigStore(file).load() }.also { it.start(); it.join(10_000) }
        val ok = reread as ConfigLoad.Ok
        assertEquals(places.map { it.id }, ok.snapshot.providers.map { it.id })
        assertEquals(places[2].id, ok.snapshot.selectedProviderId)
    }

    // ---- LiveCatalogStore ----------------------------------------------------------------------------------------------------

    private fun rows(vararg ids: String) = ids.map { KnownModel(it, it, "xAI", "") }

    @Test fun aRecordedListIsReadableAtOnceItsFileFollowsAndTheNextLaunchFindsItFromMemory() {
        val disk = lane("lists")
        val store = LiveCatalogStore(dir, disk = disk)
        // the where sheet asks for a key's scope and a row's list from composition
        val scope = store.scopeOf("k")
        assertTrue(store.models(Provider.grok, scope).isEmpty())
        store.record(rows("grok-4.6", "grok-4.5"), Provider.grok, "k")
        assertEquals(listOf("grok-4.6", "grok-4.5"), store.models(Provider.grok, scope).map { it.id })
        // a newer answer replaces it: the second file write must not be overtaken by the first
        store.record(rows("grok-5"), Provider.grok, "k")
        assertEquals(listOf("grok-5"), store.models(Provider.grok, scope).map { it.id })
        disk.flush()
        // the next launch: a new store over the same directory answers the same from the main thread, with the same salt
        val next = LiveCatalogStore(dir, disk = lane("lists-next"))
        assertEquals(scope, next.scopeOf("k"))
        assertEquals(listOf("grok-5"), next.models(Provider.grok, next.scopeOf("k")).map { it.id })
        assertEquals(listOf("grok-5"), next.allModels(Provider.grok.endpoint).map { it.id })
    }

    @Test fun aForgottenListStaysForgottenOnDisk() {
        val disk = lane("lists")
        val store = LiveCatalogStore(dir, disk = disk)
        store.record(rows("grok-4.6"), Provider.grok, "k")
        store.forget(Provider.grok.endpoint)   // its delete is queued behind the write it removes
        assertTrue(store.allModels(Provider.grok.endpoint).isEmpty())
        disk.flush()
        assertTrue("the forgotten list's file came back", LiveCatalogStore(dir, disk = lane("lists-next")).allModels(Provider.grok.endpoint).isEmpty())
    }

    // ---- LocalModelStorage ---------------------------------------------------------------------------------------------------

    @Test fun whetherAModelIsDownloadedIsAnsweredFromMemoryAndFollowsADeleteAtOnce() {
        val model = LocalModelCatalog.all.first()
        val planted = File(File(File(dir, "litert"), model.id), model.generalFileName).apply { parentFile!!.mkdirs(); writeText("weights") }
        val disk = lane("models")
        val storage = LocalModelStorage(dir, disk = disk)
        // asked per row as the where sheet draws, and by the chip
        assertTrue(storage.isInstalled(model))
        assertEquals(planted.path, storage.ref(model.id)?.bundleFile)
        assertFalse(storage.npuUnusable(model.id))
        assertEquals(7L, storage.installedBytes(model.id))
        storage.markNpuUnusable(model.id, "refused")
        assertTrue(storage.npuUnusable(model.id))
        // a delete from its row: gone from every answer in the same frame, the gigabytes removed behind it
        storage.delete(model)
        assertFalse(storage.isInstalled(model))
        assertNull(storage.ref(model.id))
        assertFalse(storage.npuUnusable(model.id))
        disk.flush()
        assertFalse("the bundle is still on disk", planted.exists())
        // a delete asked for and a download started straight after: the download's first write waits for the delete (settle),
        // so the queued delete cannot take the new file with it
        planted.apply { parentFile!!.mkdirs(); writeText("old") }; storage.landed(planted)
        storage.delete(model)
        val downloader = Thread { storage.settle(); planted.apply { parentFile!!.mkdirs(); writeText("weights") } }
        downloader.start(); downloader.join(10_000); disk.flush()
        assertTrue("a queued delete removed the file a later download wrote", planted.exists())
        assertFalse(storage.isInstalled(model))
        // a download landing is seen without another look at the disk
        storage.landed(planted)
        assertTrue(storage.isInstalled(model))
    }

    // ---- Keystore.load -------------------------------------------------------------------------------------------------------

    @Test fun aKeyIsLoadedOffTheMainThreadAndNeverBeforeTheWriteAheadOfIt() {
        val disk = lane("keys")
        val keystore = Keystore(File(dir, "keys"), PlainCipher, disk = disk)
        val place = Provider.grok
        val credentials = ProviderCredentials(keystore, { listOf(place) }, disk = disk)
        // nothing stored: a send's read and the composer's gate both say so
        assertEquals("", credentials.credential(place))
        assertFalse(credentials.hasCredential(place))
        // a save from the edit form, then every reader behind it, all from the main thread: each waits for its own read,
        // which the key thread runs after the save, so none can answer "no key" for a key that was just stored
        credentials.setCredential("sk-one", place.id)
        assertEquals("sk-one", credentials.credential(place))
        assertTrue(credentials.hasCredential(place))
        assertTrue(credentials.facts(place).forBrowsing)
        assertEquals("sk-one", keystore.load(ProviderAccounts.keyAccount(place)!!))
        credentials.setCredential("sk-two", place.id)
        assertEquals("sk-two", credentials.credential(place))
        credentials.setCredential("", place.id)
        assertEquals("", credentials.credential(place))
        assertFalse(credentials.hasCredential(place))
        // the web chip's yes/no, asked on every recomposition
        val brave = KeyPresence(keystore, "brave", disk = disk)
        assertFalse(brave.has())
        brave.save("bsk"); assertTrue(brave.has())
        assertTrue(KeyPresence(keystore, "brave", disk = disk).has())
    }

    @Test fun aFailedKeyWriteStillThrowsToItsCaller() {
        val refusing = object : SecretCipher {
            override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
            override fun decrypt(blob: ByteArray) = blob
        }
        val keystore = Keystore(File(dir, "keys"), refusing, disk = lane("keys"))
        val thrown = runCatching { keystore.save("sk", "endpoint:x") }.exceptionOrNull()
        assertTrue("a failed save must reach the screen that asked for it, not vanish on another thread: $thrown", thrown is ai.teemoon.providers.KeystoreException.SaveFailed)
    }

    // ---- AttachmentFiles.sweep -----------------------------------------------------------------------------------------------

    @Test fun aSweepAwaitedFromTheMainThreadWalksTheDirectoryElsewhere() {
        val files = AttachmentFiles(File(dir, "attachments"), io = if (inline) null else kotlinx.coroutines.Dispatchers.IO)
        val kept = File(files.dir, "a/kept.jpg").apply { parentFile!!.mkdirs(); writeText("k") }
        val orphan = File(files.dir, "a/orphan.jpg").apply { writeText("o") }
        val left = File(files.dir, "pending/left.jpg").apply { parentFile!!.mkdirs(); writeText("p") }
        // a seeded launch's fresh store, and a delete awaited from a screen, both wait for the sweep on the main thread
        val removed = runBlocking { files.sweep(includePending = true) { listOf("a/kept.jpg") } }
        assertEquals(2, removed)
        assertTrue(kept.exists()); assertFalse(orphan.exists()); assertFalse(left.exists())
    }

    /** A sent or held question's photos, written as its row is (ChatViewModel's store writes run on the main thread's scope). */
    @Test fun aQuestionsPhotosAreWrittenOffTheMainThread() {
        val files = AttachmentFiles(File(dir, "attachments"), io = if (inline) null else kotlinx.coroutines.Dispatchers.IO)
        val repo = ai.teemoon.chat.ChatRepository(FakeChatDao().apply { messages += ai.teemoon.chat.MessageEntity("m-1", "t", "user", "with photos", 1L) }, files = files)
        val rows = runBlocking { repo.addAttachments("m-1", listOf("one", "two").map { ai.teemoon.chat.ChatRepository.NewAttachment("image/png", 1, 1, it.toByteArray(), ByteArray(1)) }) }
        assertEquals(listOf("one", "two"), rows.map { repo.attachmentBytes(it.path)?.decodeToString() })
    }

    /** A question's photos, read again as it is retried or rides a history (ChatViewModel.retry and send, from a tap). */
    @Test fun aRetriedQuestionsPhotoIsReadOffTheMainThread() {
        val files = AttachmentFiles(File(dir, "attachments"), io = if (inline) null else kotlinx.coroutines.Dispatchers.IO)
        File(files.dir, "a.jpg").apply { parentFile!!.mkdirs(); writeText("pixels") }
        val repo = ai.teemoon.chat.ChatRepository(FakeChatDao(), files = files)
        assertEquals("pixels", repo.attachmentBytes("a.jpg")?.decodeToString())
        assertNull(repo.attachmentBytes("gone.jpg"))
        assertNull("never a file outside the folder", repo.attachmentBytes("../a.jpg"))
    }

    // ---- EndpointDirectory.FileStore.save ------------------------------------------------------------------------------------

    @Test fun aSavedDirectoryAnswersAtOnceAndItsFileFollows() {
        val file = File(dir, "endpoint-directory.json")
        val disk = lane("launch")
        val store = ai.teemoon.providers.EndpointDirectory.FileStore(file, disk = disk)
        assertNull(store.load())
        // the fetch resumes on the main scope and saves there
        store.save("one".toByteArray())
        assertEquals("one", store.load()!!.decodeToString())
        store.save("two".toByteArray())
        assertEquals("two", store.load()!!.decodeToString())
        disk.flush()
        assertEquals("two", ai.teemoon.providers.EndpointDirectory.FileStore(file, disk = lane("launch-next")).load()!!.decodeToString())
    }

    // ---- FileAuditIndexStore (AuditIndex.loadIfNeeded from the chat's composition) -------------------------------------------

    @Test fun theAuditsIndexIsReadOnceElsewhereAndItsWritesFollowInOrder() {
        val folder = File(dir, "audit-index")
        val disk = lane("launch")
        val store = FileAuditIndexStore(folder, disk = disk)
        assertNull(store.loadIndex()); assertNull(store.loadFetchedAtMs()); assertNull(store.loadETag())
        store.save("{\"v\":1}".toByteArray(), 10L)
        store.saveETag("e1")
        store.touch(20L)
        assertEquals("{\"v\":1}", store.loadIndex()!!.decodeToString())
        assertEquals(20L, store.loadFetchedAtMs()); assertEquals("e1", store.loadETag())
        disk.flush()
        val next = FileAuditIndexStore(folder, disk = lane("launch-next"))
        assertEquals("{\"v\":1}", next.loadIndex()!!.decodeToString())
        assertEquals(20L, next.loadFetchedAtMs()); assertEquals("e1", next.loadETag())
        next.clear()
        assertNull(next.loadIndex()); assertNull(next.loadETag())
    }

    // ---- androidKeystoreHmac (SessionAffinity, the send path) ----------------------------------------------------------------

    @Test fun theAffinityKeyIsWorkedOnItsOwnLaneAndItsAnswerReturned() {
        val main = Thread.currentThread()
        var ranOn: Thread? = null
        val mac = ai.teemoon.providers.offTheCallersThread(lane("affinity")) { m -> ranOn = Thread.currentThread(); m.reversedArray() }
        assertEquals("cba", mac("abc".toByteArray())!!.decodeToString())
        if (!inline) assertTrue("the Keystore work ran on the caller's (main) thread", ranOn != null && ranOn !== main)
        // a failure is still null, never a throw on the send path
        assertNull(ai.teemoon.providers.offTheCallersThread(lane("affinity")) { throw IllegalStateException("no keystore") }("x".toByteArray()))
    }

    // ---- LocalModelDownloader: the room check, the bundle's folder, checksum and rename -------------------------------------

    @Test fun aDownloadStartedFromATapMeasuresAndLandsOffTheMainThread() {
        val model = LocalModelCatalog.all.first()
        val bytes = "weights".toByteArray()
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val storage = LocalModelStorage(dir, disk = lane("models"))
        val io = if (inline) kotlin.coroutines.EmptyCoroutineContext else kotlinx.coroutines.Dispatchers.IO
        val downloader = ai.teemoon.providers.LocalModelDownloader(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), storage,
            fetch = { _, into, _ -> java.io.FileOutputStream(into).use { it.write(bytes) }; 200 },
            freeBytes = { LocalModelDownloader.usableBytes(it); Long.MAX_VALUE }, io = io)
        LocalModelDownloader.shaOverride = mapOf(model.id to sha)
        try {
            assertNull(downloader.spaceShortfall(model))
            assertTrue(downloader.start(model))
            val until = System.currentTimeMillis() + 10_000
            while (downloader.isDownloading(model.id) && System.currentTimeMillis() < until) Thread.sleep(10)
            assertNull(downloader.failure(model.id))
            assertTrue(storage.isInstalled(model))
            assertTrue(storage.file(model).isFile)
        } finally { LocalModelDownloader.shaOverride = emptyMap() }
    }

    // ---- FlexCuts (composition; what drawing with a cut reads is motion/FontCutTest) ------------------------------------------

    @Test fun aWidthCutAsksForRobotoFlexOffTheMainThread() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        var face: File? = null
        Thread { face = TestFaces.robotoFlexFile() }.also { it.start(); it.join(10_000) }   // checks its sha: the test's own read
        assertTrue(FlexCuts(face!!, lane("cuts")).of(context, AppFontWidth.CONDENSED)!!.await() != null)
        assertNull(FlexCuts(File(dir, "absent.ttf"), lane("cuts-absent")).of(context, AppFontWidth.CONDENSED)!!.await())
    }

    // ---- UiTestSeeding: the arm marker and the planted config (MainActivity.onCreate) ---------------------------------------

    @Test fun theArmMarkerIsReadAndSpentOffTheMainThread() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        context.applicationInfo.flags = context.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
        val token = "0123456789abcdef0123"
        val marker = File(context.filesDir, UiTestSeeding.ARM_FILE)
        // the app's classes read Robolectric's clock, not the wall's: the marker is stamped with it
        val now = org.robolectric.shadows.ShadowSystem.currentTimeMillis()
        Thread { marker.writeText(token); marker.setLastModified(now) }.also { it.start(); it.join(10_000) }
        val intent = android.content.Intent().putExtra(UiTestSeeding.EXTRA_ARM, token)
        assertTrue(UiTestSeeding.consumeArm(context, intent))
        // spent: the same launch intent arms nothing twice
        assertFalse(UiTestSeeding.consumeArm(context, intent))
        val planted = File(dir, "providers.json")
        assertTrue(UiTestSeeding.plantConfig("corrupt", planted))
        assertFalse(UiTestSeeding.plantConfig("nope", planted))
    }
}
