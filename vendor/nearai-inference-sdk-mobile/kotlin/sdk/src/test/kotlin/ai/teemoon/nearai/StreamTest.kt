package ai.teemoon.nearai

import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class SseTest {
    private class Case(val name: String, val wire: String, val event: String?, val data: String)

    private val cases = TestFiles.json("test-fixtures/sse-records.json").jsonArray.map {
        val o = it.jsonObject
        Case(
            o.getValue("name").jsonPrimitive.content, o.getValue("wire").jsonPrimitive.content,
            o.getValue("event").takeUnless { e -> e is JsonNull }?.jsonPrimitive?.content, o.getValue("data").jsonPrimitive.content,
        )
    }

    private fun splitter() = SseDecryptCore(decrypt = { it }, finish = null, strictTail = false)

    @Test fun everyByteSplitPreservesSseRecordsAndUtf8() {
        assertEquals(6, cases.size)
        val records = cases.filter { it.name != "done" }
        val wire = records.joinToString("") { it.wire }.toByteArray()
        for (split in 0..wire.size) {
            val core = splitter()
            val out = core.feed(wire.copyOfRange(0, split)) + core.feed(wire.copyOfRange(split, wire.size)) + core.end()
            assertEquals(records.map { it.wire }, out.map { String(it) }, "split $split")
        }
        val core = splitter()
        val out = wire.flatMap { core.feed(byteArrayOf(it)) } + core.end()
        assertEquals(records.map { it.wire }, out.map { String(it) })
    }

    @Test fun afterDoneAV3StreamPassesTheRestThrough() {
        val wire = cases.joinToString("") { it.wire }.toByteArray()
        for (split in 0..wire.size) {
            val core = splitter()
            val out = core.feed(wire.copyOfRange(0, split)) + core.feed(wire.copyOfRange(split, wire.size)) + core.end()
            assertEquals(String(wire), out.joinToString("") { String(it) }, "split $split")
        }
    }

    @Test fun sseFields() {
        for (c in cases) {
            val f = Sse.fields(c.wire)
            assertEquals(c.data, f.data, c.name)
            assertEquals(c.event != null, f.hasEvent, c.name)
            if (c.event != null) assertEquals(c.event, f.event, c.name)
        }
        assertEquals(true, Sse.hasDataLine("id: 1\ndata\n\n"))
        assertEquals(false, Sse.hasDataLine(": data: x\n\n"))
        assertEquals(false, Sse.hasDataLine("dataset: x\n\n"))
    }

    @Test fun replaceDataKeepsControlsAndLineEndings() {
        assertEquals("id: 1\r\ndata: {}\r\n\r\n", Sse.replaceData("id: 1\r\ndata: a\r\ndata: b\r\n\r\n", "{}"))
        assertEquals("event: m\rdata: {}\n\n", Sse.replaceData("event: m\rdata\rdata: b\n\n", "{}"))
        assertEquals("data: {}", Sse.replaceData("data: tail", "{}"))
        assertEquals(": c\n\n", Sse.replaceData(": c\n\n", "{}"))
    }

    private object Reference {
        fun lines(record: String) = record.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        fun fields(record: String): Triple<String, String, Boolean> {
            val data = ArrayList<String>()
            var event = ""
            var hasEvent = false
            for (line in lines(record)) {
                when {
                    line == "data" -> data.add("")
                    line.startsWith("data:") -> data.add(line.substring(5).removePrefix(" "))
                    line == "event" -> { event = ""; hasEvent = true }
                    line.startsWith("event:") -> { event = line.substring(6).removePrefix(" "); hasEvent = true }
                }
            }
            return Triple(data.joinToString("\n"), event, hasEvent)
        }
        fun replaceData(record: String, encoded: String): String {
            val lines = ArrayList<Pair<String, String>>()
            var raw = record
            var last = -1
            while (raw.isNotEmpty()) {
                val idx = raw.indexOfFirst { it == '\r' || it == '\n' }
                if (idx < 0) {
                    lines.add(raw to "")
                    raw = ""
                } else {
                    var end = idx + 1
                    if (raw[idx] == '\r' && end < raw.length && raw[end] == '\n') end++
                    lines.add(raw.substring(0, idx) to raw.substring(idx, end))
                    raw = raw.substring(end)
                }
                val t = lines.last().first
                if (t == "data" || t.startsWith("data:")) last = lines.size - 1
            }
            val out = StringBuilder()
            lines.forEachIndexed { i, (text, ending) ->
                if (text == "data" || text.startsWith("data:")) {
                    if (i == last) out.append("data: ").append(encoded).append(ending)
                } else {
                    out.append(text).append(ending)
                }
            }
            return out.toString()
        }
    }

    @Test fun everyMixOfLinesAndEndingsReadsAsUpstreamReadsIt() {
        val pieces = listOf("data", "data:", "data: ", "data:  x", "data:x", "dat", "datas", "event", "event:", "event: e", "event:  f", ": c", "id: 1", "", " ", "\r", "\n", "\r\n", "\n", "\r")
        val random = java.util.Random(20261222)
        repeat(20_000) {
            val record = (0 until random.nextInt(9)).joinToString("") { pieces[random.nextInt(pieces.size)] }
            val f = Sse.fields(record)
            assertEquals(Reference.fields(record), Triple(f.data, f.event, f.hasEvent), record)
            assertEquals(Reference.lines(record).any { it == "data" || it.startsWith("data:") }, Sse.hasDataLine(record), record)
            assertEquals(Reference.replaceData(record, "{}"), Sse.replaceData(record, "{}"), record)
        }
    }

    @Test fun aRecordOfAMillionLinesCostsWhatItsBytesCost() {
        val record = "data: {\"choices\":[]}\n" + "a\n".repeat(1_000_000) + "\n"
        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val allocatedBefore = threads?.getThreadAllocatedBytes(Thread.currentThread().id) ?: -1
        val started = System.nanoTime()
        assertEquals("{\"choices\":[]}", Sse.fields(record).data)
        assertTrue(Sse.hasDataLine(record))
        val replaced = Sse.replaceData(record, "{}")
        val seconds = (System.nanoTime() - started) / 1e9
        assertEquals("data: {}\n" + "a\n".repeat(1_000_000) + "\n", replaced)
        assertTrue(seconds < 10, "took $seconds s")
        if (threads != null && allocatedBefore >= 0) {
            val allocated = threads.getThreadAllocatedBytes(Thread.currentThread().id) - allocatedBefore
            assertTrue(allocated < 10L * record.length, "allocated $allocated bytes for a record of ${record.length}")
        }
    }

    @Test fun anErrorIsNotKeptAsAStreamDefect() {
        for (atEnd in listOf(false, true)) {
            var calls = 0
            val core = SseDecryptCore(decrypt = { if (++calls == 2) throw StackOverflowError("deep") else it }, finish = null, strictTail = false)
            val input = "data: a\n\ndata: b" + if (atEnd) "" else "\n\n"
            val thrown = kotlin.runCatching {
                val first = core.feed(input.toByteArray())
                if (atEnd) { assertEquals(1, first.size); core.end() }
            }.exceptionOrNull()
            assertTrue(thrown is StackOverflowError, "atEnd=$atEnd: $thrown")
            assertTrue(kotlin.runCatching { core.feed("data: c\n\n".toByteArray()) }.exceptionOrNull() is IllegalStateException)
            assertTrue(kotlin.runCatching { core.end() }.exceptionOrNull() is IllegalStateException)
        }
        var calls = 0
        val core = SseDecryptCore(decrypt = { if (++calls == 2) throw IllegalArgumentException("bad") else it }, finish = null, strictTail = false)
        assertEquals(1, core.feed("data: a\n\ndata: b\n\n".toByteArray()).size)
        assertTrue(kotlin.runCatching { core.throwIfFailed() }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun aLoneCarriageReturnAtAChunkEndWaitsForTheNextByte() {
        val core = splitter()
        assertEquals(emptyList(), core.feed("data: a\r".toByteArray()))
        assertEquals(emptyList(), core.feed("\n".toByteArray()))
        assertEquals(listOf("data: a\r\n\r"), core.feed("\rdata: b".toByteArray()).map { String(it) })
        assertEquals(listOf("data: b"), core.end().map { String(it) })
        val trailing = splitter()
        assertEquals(emptyList(), trailing.feed("data: a\r\r".toByteArray()))
        assertEquals(listOf("data: a\r\r"), trailing.end().map { String(it) })
    }

    @Test fun recordsMustBeUtf8AndBounded() {
        assertCode(ErrorCode.API_INVALID_RESPONSE) { splitter().feed(byteArrayOf('d'.code.toByte(), 0xc3.toByte(), '\n'.code.toByte(), '\n'.code.toByte())) }
        val exact = SseDecryptCore(decrypt = { it }, finish = null, strictTail = false, maxRecordBytes = 9)
        assertEquals(listOf("data: a\n\n"), exact.feed("data: a\n\n".toByteArray()).map { String(it) })
        val over = SseDecryptCore(decrypt = { it }, finish = null, strictTail = false, maxRecordBytes = 8)
        assertCode(ErrorCode.API_BODY_TOO_LARGE) { over.feed("data: abc".toByteArray()) }
        assertCode(ErrorCode.API_BODY_TOO_LARGE) { over.feed("data: a\n\n".toByteArray()) }
        assertCode(ErrorCode.API_BODY_TOO_LARGE) { over.end() }
    }
}

class StreamTest {
    private fun JsonObject.str(name: String) = this[name]!!.jsonPrimitive.content
    private fun JsonObject.errorCode(): String? = this["error"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun body(endpoint: String, stream: Boolean): String = when (endpoint) {
        "responses" -> """{"model":"canonical/model","store":false,"stream":$stream,"input":"hello"}"""
        "messages" -> """{"model":"canonical/model","max_tokens":16,"stream":$stream,"messages":[{"role":"user","content":"hi"}]}"""
        else -> """{"model":"canonical/model","stream":$stream,"messages":[{"role":"user","content":"review"}]}"""
    }

    private val streamFixture get() = TestFiles.json("test-fixtures/stream-receipts.json").jsonObject
    private suspend fun readAll(client: InferenceClient, request: TransportRequest) = readAllEvents(client, request)

    @Test fun chatStreamsEndAsUpstreamsFixtureSays() = runBlocking<Unit> {
        val start = "data: {\"id\":\"chat-1\",\"choices\":[]}\n\n"
        for (tc in streamFixture["chat"]!!.jsonArray.map { it.jsonObject }) {
            val world = ClientWorld(TestCloud.Options(tee = true))
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(start + tc.str("ending"))))
            val client = world.client { maxRetries = 1 }
            val (visible, readError) = readAll(client, inferenceRequest("chat/completions", body("chat/completions", stream = true)))
            val code = tc.errorCode()
            assertTrue(!visible.contains("data: not-json") || code != null, "an event after the terminal marker: ${tc.str("name")}")
            assertEquals(1, world.cloud.requests("/chat/completions").size)
            if (code != null) {
                assertEquals(code, (readError as? NearAIException)?.code?.value, "${tc.str("name")}: $readError")
                expectCode(ErrorCode(code)) { client.verifyResponse("chat-1") }
                assertEquals(0, world.cloud.signatureCalls, "an invalid stream fetched a signature")
            } else {
                assertNull(readError, tc.str("name"))
                assertEquals("chat-1", client.verifyResponse("chat-1").id)
                assertEquals(1, world.cloud.signatureCalls)
            }
            expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("other") }
            client.closeAndJoin()
        }
    }

    @Test fun aStreamThatWasNotReadToItsEndHasNoReceipt() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(CHAT_EVENTS, chunk = 4)))
        val client = world.client()
        val response = client.stream(inferenceRequest())
        assertNotNull(response.body.first())
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        response.close()
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        assertTrue(client.engine.snapshot.responses.isEmpty() && world.cloud.signatureCalls == 0)
        until { client.engine.snapshot.streams == 0 }
        client.closeAndJoin()
    }

    @Test fun doneBeforeAnyIdFailsBeforeItIsHandedOn() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events("data: {\"choices\":[]}\n\ndata: [DONE]\n\n")))
        val client = world.client()
        val (visible, error) = readAll(client, inferenceRequest())
        assertTrue(!visible.contains("[DONE]") && (error as? NearAIException)?.code == ErrorCode.API_INVALID_RESPONSE)
        client.closeAndJoin()
    }

    @Test fun aCancelledReaderGetsCancellationNotAQuietEnd() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(CHAT_EVENTS, chunk = 9).copy(bodyGate = gate)))
        val client = world.client()
        val reader = (client.engine.roundTrip(inferenceRequest()).body as InferenceReply.Body.Events).reader
        val reading = async(Dispatchers.Default) {
            var n = 0
            while (reader.next() != null) n++
            n
        }
        until { world.cloud.requests("/chat/completions").size == 1 }
        reading.cancel()
        gate.open()
        assertFailsWith<CancellationException> { reading.await() }
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
    }
}
