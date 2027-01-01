// ports: teemoonTests/ProviderWaitTests.swift (iOS v1.3.2)
//
// Fireworks held requests 2–69 s before headers and NVIDIA's free tier 4–5 min (2026-10-19), with "thinking..." on
// screen the whole time. The chip now says the request is waiting on the provider, and only that.
package ai.teemoon.inference

import java.net.ServerSocket
import java.time.Instant
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProviderWaitTest {
    private class Edges : StreamCallbacks {
        val edges = ArrayList<Pair<Int, Boolean>>()
        override fun onText(text: String) {}
        override fun onAwaitingResponse(turn: Int, sentAt: Instant?) { edges.add(turn to (sentAt != null)) }
    }

    private object NoopSearch : Tool {
        override val name = "web_search"
        override val description = "Search the web."
        override val parametersSchema = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
        override suspend fun execute(argumentsJson: String) = "nothing"
    }

    @Test fun theLabelClaimsNoQueue() {
        val label = ProviderWait.label("nvidia", 42)
        assertEquals("waiting for nvidia\u2026 42s", label); assertEquals("no number under a second", "waiting for nvidia\u2026", ProviderWait.label("nvidia", 0))
        assertFalse(label.contains("queue") || label.contains("busy"))
    }

    /** Each request of a search turn gets its own wait, cleared by its own headers. */
    @Test fun everyRequestOfAToolTurnWaitsAfresh() = runTest {
        val transport = object : GenerationTransport {
            var calls = 0
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                fail("the engine must call the headers-aware entry point"); return TurnResult(content = "")
            }
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onResponse: () -> Unit, onPartial: (String) -> Unit): TurnResult {
                calls += 1
                onResponse()
                if (calls == 1) return TurnResult(content = "", toolCalls = mapOf(0 to ToolCallState(id = "c1", name = "web_search", arguments = """{"query":"q"}""")))
                onPartial("Done."); return TurnResult(content = "Done.")
            }
        }
        val events = Edges()
        GenerationEngine(transport, listOf(NoopSearch), events).run(emptyList(), "hi")
        assertEquals("got ${events.edges}", listOf(1, 2), events.edges.filter { it.second }.map { it.first })
        for (turn in listOf(1, 2)) assertTrue(events.edges.indexOf(turn to true) < events.edges.indexOf(turn to false))
    }

    /** On-device has no network wait: the default entry point clears it at once. */
    @Test fun aTransportWithoutHeadersNeverWaits() = runTest {
        val events = Edges()
        var seen = -1
        val local = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                seen = events.edges.size; onPartial("Hi."); return TurnResult(content = "Hi.")
            }
        }
        GenerationEngine(local, emptyList(), events).run(emptyList(), "hi")
        assertEquals("opened and cleared before any work: ${events.edges}", 2, seen)
        assertEquals(listOf(1 to true, 1 to false), events.edges.take(2))
    }

    @Test fun httpReportsHeadersBeforeTheFirstText() = runBlocking {
        val server = ServerSocket(0)
        try {
            thread(isDaemon = true) {
                server.accept().use { s ->
                    val input = s.getInputStream().bufferedReader()
                    var length = 0
                    while (true) { val line = input.readLine() ?: return@use; if (line.isEmpty()) break; if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt() }
                    repeat(length) { input.read() }
                    s.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                        write("data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}\n\ndata: [DONE]\n\n".toByteArray()); flush()
                    }
                }
            }
            val order = ArrayList<String>()
            OpenAiTransport("http://127.0.0.1:${server.localPort}/v1/chat/completions", "m", apiKey = "k")
                .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList(), onResponse = { order += "headers" }) { if ("text" !in order) order += "text" }
            assertEquals(listOf("headers", "text"), order)
        } finally { server.close() }
    }

    /**
     * protects: "thinking…" only once the model has really started (2026-12-26). What the shipped transport reports as a request's start, on
     * both request formats and sealed: the first reasoning text, never the headers, an empty delta or a tool call. The answer's is onPartial's.
     */
    @Test fun aRequestsStartIsItsFirstReasoningText() = runBlocking {
        fun chat(vararg deltas: String) = deltas.map { "data: {\"choices\":[{\"delta\":$it}]}\n\n" } + "data: [DONE]\n\n"
        fun messages(vararg events: String) = events.map { "data: $it\n\n" }
        val block = """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}"""
        fun thinking(text: String) = """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"$text"}}"""
        val tool = """{"tool_calls":[{"index":0,"id":"c","function":{"name":"web_search","arguments":"{}"}}]}"""
        suspend fun starts(path: String, sealed: Boolean, body: (ai.teemoon.confidential.ModelEnclave.Opened?) -> List<String>): List<String> {
            val seen = ArrayList<String>(); val enclave = ai.teemoon.confidential.ModelEnclave()
            val client = okhttp3.OkHttpClient.Builder().addInterceptor(okhttp3.Interceptor { chain ->
                val opened = if (sealed) enclave.open(chain.request().header("X-Client-Pub-Key"), okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()) else null
                val type = with(okhttp3.MediaType.Companion) { "text/event-stream".toMediaType() }
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("ok").header("Content-Type", "text/event-stream")
                    .body(with(okhttp3.ResponseBody.Companion) { body(opened).joinToString("").toResponseBody(type) }).build()
            }).build()
            OpenAiTransport("https://api.example.com/v1/$path", "m", apiKey = "k", client = client, onReasoningStarted = { seen += "reasoning" },
                teeContext = if (sealed) ai.teemoon.confidential.TeeContext("https://api.example.com", "m", "k", ai.teemoon.confidential.AttestationRecord.preview, null, enclave.peer()) else null,
                nearWire = if (sealed) ai.teemoon.confidential.StubWire(client).wire else null, sleepMs = {})
                .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList(), onResponse = { seen += "headers" }) { if (it.isNotEmpty() && "text" !in seen) seen += "text" }
            return seen
        }
        val thinks = chat("""{"role":"assistant","content":""}""", """{"reasoning_content":"a "}""", """{"reasoning_content":"b"}""", """{"content":"Hi"}""")
        assertEquals("chat completions", listOf("headers", "reasoning", "text"), starts("chat/completions", false) { thinks })
        assertEquals("a tool call alone", listOf("headers"), starts("chat/completions", false) { chat(tool) })
        assertEquals("messages", listOf("headers", "reasoning"), starts("messages", false) { messages("""{"type":"message_start","message":{"usage":{}}}""", block, thinking(""), thinking("a "), thinking("b"), """{"type":"message_stop"}""") })
        assertEquals("messages, thinking left out", listOf("headers"), starts("messages", false) { messages("""{"type":"message_start","message":{"usage":{}}}""", block, thinking(""), """{"type":"message_stop"}""") })
        assertEquals("sealed", listOf("headers", "reasoning", "text"), starts("chat/completions", true) { o ->
            val m = ai.teemoon.confidential.ModelEnclave; m.events(listOf(m.chunk(mapOf("reasoning_content" to "a")), m.chunk(mapOf("content" to "Hi"), "stop")), o!!.session) })
    }
}
