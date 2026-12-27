// protects: Brave Answers writes its sources and what the request cost into the text of its reply. No reader, no saved row, no title and no later
// model ever gets those blocks: they are the reply's sources, or nothing (the real-key run, 2026-12-27; the app never told the engine who answers).
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BraveAnswersReplyTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() = Dispatchers.setMain(dispatcher)
    @After fun down() = Dispatchers.resetMain()

    private fun citation(host: String) = """<citation>{"start_index": 6, "end_index": 6, "number": 1, "url": "https://$host/page", "favicon": "https://img.example.net/x", "snippet": "about $host"}</citation>"""
    private val cost = """<usage>{"X-Request-Tokens-In": 9970, "X-Request-Total-Cost": 0.0548}</usage>"""
    private val raw = "Paris.${citation("a.example.org")} It is large.${citation("b.example.org")}$cost"
    private val clean = "Paris. It is large."

    private var place = Provider.braveAnswers.copy(id = "brave", endpoint = "https://api.example.com/v1")
    private val sent = ArrayList<List<Map<String, Any>>>(); private val seen = ArrayList<String>()
    /** Streams a few letters at a time, as the wire may cut anywhere. */
    private fun transport(answer: () -> String) = object : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            sent += messages.toList(); val text = answer()
            for (n in 1..text.length) { onPartial(text.take(n)); vm.state.value.messages.lastOrNull()?.let { seen += it.text } }
            return TurnResult(content = text)
        }
    }
    private lateinit var vm: ChatViewModel
    private fun isClean(text: String) = listOf("<cit", "<us", "start_index", "favicon", "X-Request").none { it in text }

    @Test fun everyWayToAskGetsProseAndSources() = runTest(dispatcher) {
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, generatedTitlesEnabled = { false }, makeTransport = { _, _, _, _, _, _, _ -> transport { if (place.id == "brave") raw else "ok" } })
        fun check(how: String) { val reply = vm.state.value.messages.last()
            assertEquals(how, clean, reply.text); assertEquals(how, listOf("https://a.example.org/page", "https://b.example.org/page"), reply.sources.map { it.url })
            seen.firstOrNull { !isClean(it) }?.let { throw AssertionError("$how: seen while it streamed: $it") }
            val row = dao.messages.last { it.role == "assistant" }; assertEquals("$how: saved", clean, row.content); assertTrue("$how: its sources saved", row.sourcesJson.orEmpty().contains("b.example.org")) }
        vm.send("capital of france"); advanceUntilIdle(); check("a send")
        vm.retryLastTurn(); advanceUntilIdle(); check("a retry")
// its replies offer no Think Harder (it has no reasoning level); the effort itself goes down the same road
        vm.send("again", effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER); advanceUntilIdle(); assertEquals(3, sent.size); check("a harder send")
        // the next model in the chat reads the prose
        place = Provider.fireworks.copy(id = "next"); vm.send("and of spain"); advanceUntilIdle()
        assertTrue(clean in sent.last().toString()); assertTrue(sent.last().toString(), isClean(sent.last().toString()))
    }

    @Test fun aReplySavedWithTheBlocksIsShownAndSentOnWithoutThem() = runTest(dispatcher) {
        place = Provider.fireworks.copy(id = "next")
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = "a chat", timestamp = 0) }
        val rows = listOf(MessageEntity("q", "t", "user", "what is $cost", 1), MessageEntity("a", "t", "assistant", raw, 2)); dao.messages += rows
        vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, generatedTitlesEnabled = { false }, makeTransport = { _, _, _, _, _, _, _ -> transport { "ok" } })
        vm.restore(rows); assertEquals(listOf("what is $cost", clean), vm.state.value.messages.map { it.text })
        assertTrue("a copied block names made-up sources: none are shown", vm.state.value.messages.last().sources.isEmpty())
        vm.send("go on"); advanceUntilIdle()
        assertTrue(sent.last().any { it["role"] == "assistant" && it["content"] == clean }); assertEquals("the stored chat is as it was", raw, dao.messages.single { it.id == "a" }.content)
    }

    /** Stopped by the user while a tail is held back: it stays, on screen and saved, unless it is a block. */
    @Test fun aReplyStoppedWhileATailIsHeldKeepsItUnlessItIsABlock() = runTest(dispatcher) {
        for ((tail, kept) in listOf("<" to "<", "<usage>" to "<usage>", cost.take(20) to "", citation("a.example.org").dropLast(3) to "")) {
            val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = "a chat", timestamp = 0) }
            var streamed = ""
            val wire = object : GenerationTransport { override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                onPartial("The tag is"); onPartial("The tag is $tail"); streamed = vm.state.value.messages.last().text
                kotlinx.coroutines.awaitCancellation() } }
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, generatedTitlesEnabled = { false }, makeTransport = { _, _, _, _, _, _, _ -> wire })
            vm.send("how is it written"); advanceUntilIdle(); vm.stop(); advanceUntilIdle()
            val how = "stopped at $tail"
            assertEquals("$how: held back while it streams", "The tag is ", streamed)
            assertEquals(how, "The tag is $kept", dao.messages.last { it.role == "assistant" }.content); assertEquals("$how: on screen", "The tag is $kept", vm.state.value.messages.last { it.role == "assistant" }.text)
        }
    }

    @Test fun aTitleNeverSeesThem() = runTest(dispatcher) {
        val wire = object : GenerationTransport { override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit) = TurnResult(content = "Capital of France$cost", finishReason = "stop") }
        val out = ChatTitleRequest.run(wire, place, "t", sealed = false, firstUserText = "q", firstReply = "r")
        assertEquals("Capital of France", out.reply); assertFalse(out.dropped)
    }
}
