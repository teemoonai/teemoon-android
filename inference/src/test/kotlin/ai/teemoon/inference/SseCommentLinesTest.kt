// ports: teemoon/Inference/HTTPTransport.swift (iOS v1.3.0; processLine: every non-empty line reaches SSEParser as its own event)
//        + teemoonTests/SSECommentLineTests.swift (iOS v1.3.0; release/1.1.2; the same cases, all green on iOS)
//
// SSE comment lines (a line starting with ':') are legal anywhere in a stream and real providers send them (OpenRouter's
// ": OPENROUTER PROCESSING" keep-alives). A comment line that sat directly above its `data:` line, with no blank line
// between, used to make the whole event start with ':' and the parser dropped the data with it: the turn ended
// "sent an empty answer" (review marketing locked-phone fixture, 2026-12-09). iOS never had it: its transport feeds each
// line to the parser as its own event. Long lines are not capped anywhere on this path; an 8 KB line must arrive whole.
package ai.teemoon.inference

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SseCommentLinesTest {
    private val words = listOf("Hello ", "comment ", "world")
    private val big = "x".repeat(8 * 1024)
    private fun content(text: String) = """{"choices":[{"index":0,"delta":{"content":${JsonPrimitive(text)}},"finish_reason":null}]}"""
    private fun dataEvent(text: String) = "data: ${content(text)}\n\n"
    private val stop = """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" + "\n\n" + "data: [DONE]\n\n"

    /** (a)/(b) A comment line directly above each data line, in the same event (the review fixture's shape). */
    private fun commentAbove(comment: String) = words.joinToString("") { ": $comment\n" + dataEvent(it) } + stop
    /** (b2) Marketing's exact shape: EVERY event, the finish and the [DONE] event included, opens with an 8 KB comment line. */
    private val everyEventCommented = (words.map { dataEvent(it) } + stop.split("\n\n").filter { it.isNotEmpty() }.map { it + "\n\n" })
        .joinToString("") { ": $big\n$it" }
    /** A comment as its own event (OpenRouter's documented keep-alive shape). */
    private fun commentAlone(comment: String) = words.joinToString("") { ": $comment\n\n" + dataEvent(it) } + stop
    /** (c) One data line carrying ~8 KB of content. */
    private val bigData = dataEvent("start ") + dataEvent(big) + dataEvent(" end") + stop

    private fun parse(wire: String): String {
        val p = SseStreamParser()
        // As the transport feeds it: one line at a time, each with its "\n".
        val events = wire.split("\n").dropLast(1).flatMap { p.consume(it + "\n") }
        assertTrue("[DONE] seen", p.sawDone)
        assertTrue("[DONE] is an event", events.contains(SseEvent.Done))
        return events.filterIsInstance<SseEvent.Content>().joinToString("") { it.text }
    }

    @Test fun parserKeepsDataBelowAShortComment() = assertEquals(words.joinToString(""), parse(commentAbove("keep-alive")))
    @Test fun parserKeepsDataBelowAn8kComment() = assertEquals(words.joinToString(""), parse(commentAbove(big)))
    @Test fun parserReadsMarketingsShape() = assertEquals(words.joinToString(""), parse(everyEventCommented))
    @Test fun parserSkipsAShortCommentEvent() = assertEquals(words.joinToString(""), parse(commentAlone("OPENROUTER PROCESSING")))
    @Test fun parserSkipsAn8kCommentEvent() = assertEquals(words.joinToString(""), parse(commentAlone(big)))
    @Test fun parserReadsAn8kDataLineWhole() = assertEquals("start $big end", parse(bigData))

    /** Whole chunks too, not only line by line: the parser must not depend on how the transport slices. */
    @Test fun parserKeepsDataBelowACommentInOneChunk() {
        val p = SseStreamParser()
        val text = p.consume(commentAbove(big)).filterIsInstance<SseEvent.Content>().joinToString("") { it.text }
        assertEquals(words.joinToString(""), text)
        assertTrue(p.sawDone)
    }

    // ---- through OpenAiTransport, an OkHttp interceptor playing the server ----

    private fun server(body: String) = Interceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
            .header("Content-Type", "text/event-stream").body(body.toResponseBody("text/event-stream".toMediaType())).build()
    }
    private fun turn(body: String): TurnResult = runBlocking {
        OpenAiTransport("https://api.example.com/v1/chat/completions", "stub-model", apiKey = "k",
            client = OkHttpClient.Builder().addInterceptor(server(body)).build(), providerName = "Stub")
            .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) {}
    }

    @Test fun transportKeepsDataBelowAShortComment() {
        val r = turn(commentAbove("keep-alive"))
        assertEquals(words.joinToString(""), r.content); assertEquals("stop", r.finishReason)
    }
    @Test fun transportKeepsDataBelowAn8kComment() {
        val r = turn(commentAbove(big))
        assertEquals(words.joinToString(""), r.content); assertEquals("stop", r.finishReason)
    }
    @Test fun transportReadsMarketingsShape() {
        val r = turn(everyEventCommented)
        assertEquals(words.joinToString(""), r.content); assertEquals("stop", r.finishReason)
    }
    @Test fun transportSkipsCommentEvents() = assertEquals(words.joinToString(""), turn(commentAlone("OPENROUTER PROCESSING")).content)
    @Test fun transportReadsAn8kDataLineWhole() {
        val r = turn(bigData)
        assertEquals("start $big end", r.content); assertEquals("stop", r.finishReason)
    }
    /** CRLF framing (allowed by the spec) with comments above the data. */
    @Test fun transportHandlesCrlfWithComments() =
        assertEquals(words.joinToString(""), turn(commentAbove("keep-alive").replace("\n", "\r\n")).content)
}
