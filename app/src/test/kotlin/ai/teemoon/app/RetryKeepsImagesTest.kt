// android-only (issue #70; the data-model audit, docs/data-model/android-audit.md on docs/data-model-audit (iOS, not in its public tree)):
// a retry deletes the question and saves it again (ChatRepository.replaceQuestion: the old rows by id, then the question), and the question's
// attachment rows cascade with it and their files are swept. retry() re-sent `from.text` alone, so a question asked with
// photos came back as text only — the photos gone from the transcript, the store and the disk, and not sent either.
//
// Every path that asks a stored question again is here: the error card's retry, search off & retry, a Brave key through
// the offer card, "send anyway" (the same retryLastTurn), and Think Harder (which keeps the question's row, restamped).
package ai.teemoon.app

import ai.teemoon.chat.AttachmentFiles
import ai.teemoon.chat.ChatRepository
import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class RetryKeepsImagesTest {
    private val dispatcher = StandardTestDispatcher()
    @get:Rule val tmp = TemporaryFolder()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain() }

    /** Every request's messages; the first turn can be made to fail so the error card's retry is what a person would tap. */
    private class Wire(var failFirst: Boolean = false, val offerFirst: Boolean = false) : GenerationTransport {
        val requests = ArrayList<List<Map<String, Any>>>()
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            requests += messages
            if (failFirst && requests.size == 1) throw java.io.IOException("connection reset")
            // keyless, the first turn asks for the web: the offer card the key is entered on (audit L2: no card, no re-ask)
            if (offerFirst && requests.size == 1) tools.first().execute("""{"query":"what is in these photos"}""")
            onPartial("answer ${requests.size}"); return TurnResult(content = "answer ${requests.size}")
        }
    }

    // Two photos with different bytes, so a swap or a duplicate shows.
    private val first = ImageDecodeFrame.Decoded("image/jpeg", 64, 48, byteArrayOf(1, 1, 1, 1), byteArrayOf(11))
    private val second = ImageDecodeFrame.Decoded("image/png", 32, 32, byteArrayOf(2, 2, 2, 2, 2), byteArrayOf(22))

    private var clock = 1_770_000_000_000L
    private lateinit var dao: FakeChatDao
    private lateinit var repo: ChatRepository
    private lateinit var files: AttachmentFiles
    private val thread = "t1"
    private var braveKey: String? = null

    /** The view model as MainActivity wires it: the real repository, its files on disk, images read and saved through it. */
    private fun vm(wire: Wire, sees: () -> Boolean = { true }): ChatViewModel {
        dao = FakeChatDao(); files = AttachmentFiles(tmp.newFolder()); repo = ChatRepository(dao, files = files)
        kotlinx.coroutines.runBlocking { repo.createThread(thread, clock) }
        return ChatViewModel(repo = repo, threadId = thread, provider = { Provider.fireworks }, credential = { "sk-test" }, now = { clock },
            groundingKey = { braveKey }, canSeeImages = { sees() }, generatedTitlesEnabled = { false },
            makeTransport = { _, _, _, _, _, _, _ -> wire },
            imageBytes = { repo.attachmentBytes(it.path) })
    }

    /** The data: URLs of the request's question (its last message), in order. */
    private fun sentImages(request: List<Map<String, Any>>): List<String> =
        (request.last()["content"] as? List<*>).orEmpty().mapNotNull { ((it as? Map<*, *>)?.get("image_url") as? Map<*, *>)?.get("url") as? String }

    private fun dataUrl(d: ImageDecodeFrame.Decoded) = "data:${d.mime};base64," + java.util.Base64.getEncoder().encodeToString(d.image)

    /** The question in the transcript and the store: both photos, in order, with their bytes in files that are on disk. */
    private fun assertTheQuestionKeepsItsPhotos(vm: ChatViewModel, wire: Wire, what: String) {
        val question = vm.state.value.messages.last { it.role == "user" }
        assertEquals("$what: the question's text", "look at these", question.text)
        assertEquals("$what: the photo files on disk", 2, files.dir.walkTopDown().count { it.isFile && it.parentFile == files.dir })
        val rows = dao.attachments.filter { it.messageId == question.id }.sortedBy { it.idx }
        assertEquals("$what: the stored question has both photo rows", listOf("image/jpeg", "image/png"), rows.map { it.mime })
        assertEquals("$what: the transcript's question shows both photos", listOf("image/jpeg", "image/png"), question.images.map { it.mime })
        assertEquals("$what: the transcript names the stored rows", rows.map { it.path }, question.images.map { it.path })
        rows.zip(listOf(first, second)).forEach { (row, photo) ->
            val file = files.resolve(row.path)
            assertNotNull(file)
            assertTrue("$what: ${row.path} is not on disk", file!!.isFile)
            assertTrue("$what: ${row.path} holds other bytes", file.readBytes().contentEquals(photo.image))
            assertTrue("$what: the thumbnail changed", row.thumbnail.contentEquals(photo.thumbnail))
        }
        assertEquals("$what: no stray rows or files", 2, dao.attachments.size)
        assertEquals("$what: no stray files", 2, files.dir.walkTopDown().count { it.isFile })
        assertEquals("$what: the re-sent request carried the photos, in order", listOf(dataUrl(first), dataUrl(second)), sentImages(wire.requests.last()))
    }

    @Test fun theErrorCardsRetryResendsTheQuestionWithBothPhotos() = runTest(dispatcher) {
        val wire = Wire(failFirst = true); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        assertEquals("the first send carried both", listOf(dataUrl(first), dataUrl(second)), sentImages(wire.requests.single()))
        clock += 60_000
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(2, wire.requests.size)
        assertTheQuestionKeepsItsPhotos(vm, wire, "retry")
    }

    /** A retry of a turn that answered (the same delete-and-save), then a second retry of the re-saved question. */
    @Test fun aRetryOfARetryStillHasThem() = runTest(dispatcher) {
        val wire = Wire(); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        clock += 60_000; vm.retryLastTurn(); advanceUntilIdle()
        assertTheQuestionKeepsItsPhotos(vm, wire, "first retry")
        clock += 60_000; vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(3, wire.requests.size)
        assertTheQuestionKeepsItsPhotos(vm, wire, "second retry")
    }

    /** "send anyway" on the soft alert comes back as retryLastTurn(acceptedDegrade = true): the same path. */
    @Test fun sendAnywayResendsThePhotos() = runTest(dispatcher) {
        val wire = Wire(failFirst = true); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        clock += 60_000; vm.retryLastTurn(acceptedDegrade = true); advanceUntilIdle()
        assertTheQuestionKeepsItsPhotos(vm, wire, "send anyway")
    }

    @Test fun searchOffAndRetryResendsThePhotos() = runTest(dispatcher) {
        val wire = Wire(failFirst = true); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        clock += 60_000; vm.disableWebSearchAndRetry(); advanceUntilIdle()
        assertTheQuestionKeepsItsPhotos(vm, wire, "search off & retry")
    }

    @Test fun aBraveKeyThroughTheOfferCardResendsThePhotos() = runTest(dispatcher) {
        val wire = Wire(offerFirst = true); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        assertEquals("the keyless turn raised no offer", 1, vm.state.value.offers.size)
        clock += 60_000; braveKey = "brave-key"; vm.acceptSearchKey("brave-key"); advanceUntilIdle()
        assertEquals(2, wire.requests.size)
        assertTheQuestionKeepsItsPhotos(vm, wire, "brave key")
    }

    /**
     * A question of photos alone: re-sent as "" with no images, send()'s blank guard returned after retry() had already
     * dropped the question from the transcript — the question vanished and nothing was sent.
     */
    @Test fun aPhotosOnlyQuestionIsRetriedWithItsPhotos() = runTest(dispatcher) {
        val wire = Wire(failFirst = true); val vm = vm(wire)
        vm.send("", images = listOf(first, second)); advanceUntilIdle()
        clock += 60_000; vm.retryLastTurn(); advanceUntilIdle()
        assertEquals("the retry was sent", 2, wire.requests.size)
        val question = vm.state.value.messages.single { it.role == "user" }
        assertEquals(2, dao.attachments.count { it.messageId == question.id })
        assertEquals(listOf(dataUrl(first), dataUrl(second)), sentImages(wire.requests.last()))
    }

    /** Think Harder keeps the question's row (ReplySupersession, restamped): its photos stay and go with it again. */
    @Test fun thinkHarderResendsThePhotosAndKeepsThem() = runTest(dispatcher) {
        val wire = Wire(); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        clock += 60_000; vm.thinkHarder(vm.state.value.messages.last().id); advanceUntilIdle()
        assertEquals(2, wire.requests.size)
        assertEquals("in place of the reply", listOf("user" to "look at these", "assistant" to "answer 2"), vm.state.value.messages.map { it.role to it.text })
        assertTheQuestionKeepsItsPhotos(vm, wire, "think harder")
    }

    /** Think Harder's gated path (retryLastTurn at THINK_HARDER, after the send gate's ask). */
    @Test fun thinkHarderThroughTheGateResendsThePhotos() = runTest(dispatcher) {
        val wire = Wire(); val vm = vm(wire)
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        clock += 60_000; vm.retryLastTurn(effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER); advanceUntilIdle()
        assertTheQuestionKeepsItsPhotos(vm, wire, "think harder, gated")
    }

    /**
     * A retry with photos to a place that can't see them is refused like a send (IMAGES.md §4): nothing goes out, and the
     * question stays as it was — not dropped from the transcript, not re-saved without its photos.
     */
    @Test fun aRetryToAPlaceThatCannotSeeImagesIsRefusedAndKeepsTheQuestion() = runTest(dispatcher) {
        var sees = true
        val wire = Wire(failFirst = true)
        val vm = vm(wire, sees = { sees })
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        val before = vm.state.value.messages
        sees = false; clock += 60_000
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals("nothing was sent", 1, wire.requests.size)
        assertEquals(ai.teemoon.app.imaging.CantSeeRoute.REFUSED, vm.state.value.imageRefusal)
        assertEquals("the question stayed", before.map { it.id to it.text }, vm.state.value.messages.map { it.id to it.text })
        val question = vm.state.value.messages.first { it.role == "user" }
        assertEquals("the stored photos stayed", 2, dao.attachments.count { it.messageId == question.id })
        assertTrue(dao.attachments.all { files.resolve(it.path)!!.isFile })
    }

    /**
     * iOS found it on its side (a retry to a model that can't see images deleted the old reply before refusing): a refused
     * retry leaves the old reply exactly where it was — in the transcript, as its own row and text, and in the store — and
     * the chat is not left streaming. A finished reply, so there is something worth losing.
     */
    @Test fun aRefusedRetryLeavesTheOldReplyInPlace() = runTest(dispatcher) {
        var sees = true
        val wire = Wire()
        val vm = vm(wire, sees = { sees })
        vm.send("look at these", images = listOf(first, second)); advanceUntilIdle()
        val reply = vm.state.value.messages.last()
        assertEquals("the first turn answered", "assistant" to "answer 1", reply.role to reply.text)
        val shownBefore = vm.state.value.messages.map { Triple(it.id, it.role, it.text) }
        val storedBefore = dao.messages.map { Triple(it.id, it.role, it.content) }
        sees = false; clock += 60_000
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals("nothing was sent", 1, wire.requests.size)
        assertEquals(ai.teemoon.app.imaging.CantSeeRoute.REFUSED, vm.state.value.imageRefusal)
        assertEquals("the transcript kept the question and its reply", shownBefore, vm.state.value.messages.map { Triple(it.id, it.role, it.text) })
        assertEquals("the store kept the question and its reply", storedBefore, dao.messages.map { Triple(it.id, it.role, it.content) })
        assertTrue("the old reply's row is still stored", dao.messages.any { it.id == reply.id && it.content == "answer 1" })
        assertTrue("not left streaming", !vm.state.value.isStreaming)
        assertEquals("the stored photos stayed", 2, dao.attachments.size)
    }
}
