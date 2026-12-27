// ports: teemoonTests/StreamStallTests.swift (iOS v1.3.0)
//
// NVIDIA's free endpoint held glm-5.3-flash 253–282 s before headers (2026-10-19, the review's curl runs), so a 240 s
// timeout failed requests that were only queued. The wait for headers is long; a stream that stops after headers
// still ends. A real socket, not an interceptor: the timeouts live in OkHttp's I/O, which an interceptor skips.
package ai.teemoon.inference

import java.io.InterruptedIOException
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamStallTest {
    private val server = ServerSocket(0)
    @After fun close() = server.close()

    /** One response: headers after [headerDelayMs], the first SSE event, then either the rest or a stall. */
    private fun serve(headerDelayMs: Long, stallAfterFirstLine: Boolean, first: String = "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n") = thread(isDaemon = true) {
        server.accept().use { s ->
            val input = s.getInputStream().bufferedReader()
            var length = 0
            while (true) { val line = input.readLine() ?: return@use; if (line.isEmpty()) break; if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt() }
            repeat(length) { input.read() }
            Thread.sleep(headerDelayMs)
            val out = s.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(first.toByteArray()); out.flush()
            if (stallAfterFirstLine) { runCatching { Thread.sleep(10_000) }; return@use }
            out.write("data: {\"choices\":[{\"delta\":{\"content\":\"lo\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()); out.flush()
        }
    }

    private fun transport(streamIdleMs: Long) = OpenAiTransport("http://127.0.0.1:${server.localPort}/v1/chat/completions", "m", apiKey = "k",
        client = OkHttpClient.Builder().readTimeout(StreamTimeouts.HEADER_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS).build(), streamIdleMs = streamIdleMs)

    @Test fun theWaitForHeadersOutlastsAQueuedFreeTierModel() = runBlocking {
        assertTrue(StreamTimeouts.HEADER_WAIT_MS >= 600_000)
        assertTrue(OpenAiTransport.chatClient().readTimeoutMillis >= 600_000)
        assertEquals("no total bound", 0, OpenAiTransport.chatClient().callTimeoutMillis)
        // headers later than the stream's idle bound: the bound must not apply before them
        serve(headerDelayMs = 1_000, stallAfterFirstLine = false)
        var partial = ""
        transport(streamIdleMs = 400).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) { partial = it }
        assertEquals("Hello", partial)
    }

    /**
     * An image turn's upload (the earlier images ride along) may pause on a phone's uplink: OkHttp's 10 s write default
     * failed the maintainer's fourth image message on every retry (2026-10-28). The upload's idle bound is the header wait, as
     * iOS's timeoutIntervalForRequest covers both.
     */
    @Test fun anUploadThatPausesIsNotCutAtOkHttpsTenSecondDefault() {
        assertEquals(StreamTimeouts.HEADER_WAIT_MS, OpenAiTransport.chatClient().writeTimeoutMillis.toLong())
    }

    /** protects: what was read stays: a reply that starts and then goes silent ends at the stream's idle bound as one cut short, with its text (2026-12-27). */
    @Test fun aReplyThatGoesSilentIsCutShortWithItsText() = runBlocking {
        serve(headerDelayMs = 0, stallAfterFirstLine = true)
        var partial = ""; val started = System.nanoTime()
        val turn = transport(streamIdleMs = 400).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) { partial = it }
        assertEquals("Hel", partial); assertEquals("Hel", turn.content); assertTrue("cut short, not complete", turn.endedWithoutDone && turn.finishReason == null)
        assertTrue("ended at the stream's idle bound, not the header wait", (System.nanoTime() - started) / 1e9 < 5)
    }

    /** With nothing to show there is nothing to keep: silence after the headers is a failure, as it was. */
    @Test fun aStreamThatSaysNothingAfterHeadersTimesOut() = runBlocking {
        serve(headerDelayMs = 0, stallAfterFirstLine = true, first = "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n")
        val thrown = runCatching { transport(streamIdleMs = 400).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) {} }.exceptionOrNull()
        assertTrue("timed out, not hung: $thrown", generateSequence(thrown) { it.cause }.any { it is InterruptedIOException })
    }
}
