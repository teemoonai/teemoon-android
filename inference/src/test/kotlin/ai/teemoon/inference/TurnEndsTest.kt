// android leads (2026-12-27); iOS port pending (1.2.2). A sealed near.ai reply was whole on the screen and its turn never ended: only `[DONE]` ended a
// turn, and any byte, a comment line included, started the stream's 240 s of allowed silence again.
//
// conformance/vendor/turnends.json, every case on its own clock (faster, all at once): a real socket, the shipped transports over it, and a model's enclave
// that seals what it answers.
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.E2EEError
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.ModelEnclave.Companion.chunk
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SignedExchange
import ai.teemoon.confidential.SignedText
import ai.teemoon.confidential.TEEMessageSignature
import ai.teemoon.confidential.TEESignatureVerifier
import ai.teemoon.confidential.TeeContext
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnEndsTest {
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/turnends.json")!!.readBytes().decodeToString()).jsonObject
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.at(k: String) = getValue(k).jsonPrimitive.long * 1_000
    private val limits = kit["limits"]!!.jsonObject

    @Test fun theLimitsAreTheKits() = assertEquals(listOf(limits.at("beforeText"), limits.at("afterText"), limits.at("afterFinish")),
        listOf(StreamTimeouts.STREAM_IDLE_MS, StreamTimeouts.NO_PROGRESS_MS, StreamTimeouts.AFTER_FINISH_MS))

    private class Got(val status: String, val runsTool: Boolean, val overAtMs: Long, val endedAtMs: Long, val verified: Boolean)

    /** [case] at a [faster]th of its times. */
    private suspend fun play(case: JsonObject, faster: Long): Got? = ServerSocket(0).use { server ->
        val sealed = case.s("sealed") == "true"; val enclave = ModelEnclave(); val t0 = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
        fun clock() = (System.nanoTime() - t0.get()) / 1_000_000
        thread(isDaemon = true) { runCatching { server.accept().use { s ->
            val input = s.getInputStream()
            fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trim(); b.append(c.toChar()) } }
            var length = 0; var key: String? = null
            while (true) { val l = line(); if (l.isEmpty()) break
                if (l.startsWith("Content-Length:", true)) length = l.substringAfter(':').trim().toInt()
                if (l.startsWith("X-Client-Pub-Key:", true)) key = l.substringAfter(':').trim() }
            val body = String(input.readNBytes(length), Charsets.UTF_8)
            val session = if (sealed) enclave.open(key, body).session else null
            val salt = ModelEnclave.salt(); var seq = 0L; var called = false
            fun record(field: String, hex: String) = "data: " + JsonObject(mapOf(field to JsonPrimitive(hex))) + "\n\n"
            fun said(c: JsonObject) = if (session == null) "data: $c\n\n" else record("encrypted_event", ModelEnclave.sealReply(c, session, salt, E2EEV4.FrameKind.STREAM_EVENT, seq++, false))
            fun bytes(e: JsonObject): String = when (val kind = e.s("kind")) {
                "text" -> said(chunk(mapOf("content" to "word ")))
                "reasoning" -> said(chunk(mapOf("reasoning_content" to "hm ")))
                "call" -> said(chunk(mapOf("tool_calls" to listOf(if (called) mapOf("index" to 0, "function" to mapOf("arguments" to " "))
                    else mapOf("index" to 0, "id" to "c", "function" to mapOf("name" to "web_search", "arguments" to "{}")))))).also { called = true }
                "finish" -> said(chunk(emptyMap(), e.s("reason")))
                "empty" -> said(chunk(emptyMap()))
                "comment" -> ": keep-alive\n\n"
                "end" -> record("encrypted_end", ModelEnclave.sealReply(ModelEnclave.obj("chunk_count" to seq), session!!, salt, E2EEV4.FrameKind.STREAM_END, seq, true))
                "done" -> "data: [DONE]\n\n"
                "abort" -> record("encrypted_abort", ModelEnclave.sealReply(ModelEnclave.obj("chunk_count" to seq, "error" to mapOf("message" to "busy", "type" to "server_error", "code" to null)),
                    session!!, salt, E2EEV4.FrameKind.STREAM_ABORT, seq, true))
                "usage" -> said(ModelEnclave.obj("id" to "chatcmpl-v4t", "object" to "chat.completion.chunk", "choices" to emptyList<Any>(), "usage" to mapOf("completion_tokens" to 2)))
                "badChunk" -> record("encrypted_event", "00"); "badEnd" -> record("encrypted_end", "00")
                "forgedEnd" -> record("encrypted_end", ModelEnclave.sealReply(ModelEnclave.obj("chunk_count" to seq), session!!, salt, E2EEV4.FrameKind.STREAM_EVENT, seq, false))
                else -> error("$kind")
            }
            val out = s.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); t0.set(System.nanoTime())
            // what has one time goes out in one write, as one network read brings it
            for ((at, events) in case["events"]!!.jsonArray.map { it.jsonObject }.groupBy { it.at("at") / faster }) {
                (at - clock()).let { if (it > 0) Thread.sleep(it) }
                when (events.first().s("kind")) { "close" -> return@use; "broken" -> { s.setSoLinger(true, 0); return@use } }
                out.write(events.joinToString("") { bytes(it) }.toByteArray()); out.flush()
            }
            while (!server.isClosed) Thread.sleep(50)   // silent, and never closed
        } } }
        val base = "http://127.0.0.1:${server.localPort}/v1"
        val record = AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null,
            gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, sealedKey = NearSealedKey.today(enclave.edPub),
            quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p", attestedModelName = "m")
        var shown = ""; var over: Long? = null
        val transport = OpenAiTransport("$base/chat/completions", "m", "k", client = OkHttpClient.Builder().readTimeout(600, TimeUnit.SECONDS).build(),
            teeContext = if (sealed) TeeContext(base, "m", "k", record, null, enclave.peer()) else null, streamIdleMs = StreamTimeouts.STREAM_IDLE_MS / faster,
            newProgress = { StreamTimeouts.Progress(StreamTimeouts.NO_PROGRESS_MS / faster, StreamTimeouts.AFTER_FINISH_MS / faster) }, onReplyFinished = { over = clock() })
        withTimeoutOrNull(60_000) {
            val turn = try { transport.runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) { shown = it } } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return@withTimeoutOrNull Got(if ((e as? LlmError)?.underlyingError == E2EEError.DecryptionFailed) "undecryptable" else "failed", false, over ?: clock(), clock(), false) }
            assertEquals("${case.s("name")}: the words shown are the words kept", shown, turn.content)
            Got(if (turn.endedWithoutDone && turn.finishReason == null) "cutShort" else "finished", turn.toolCalls.isNotEmpty(), over ?: clock(), clock(), turn.report.verify != null)
        }
    }

    /** protects: a turn ends whatever the server goes on sending, in time, and says of its reply what is known of it. */
    @Test fun everyStreamEndsAsTheKitSays() = runBlocking {
        val cases = kit["cases"]!!.jsonArray.map { it.jsonObject }; assertTrue(cases.size >= 45)
        val wrong = cases.map { c -> async(Dispatchers.IO) {
            val want = c["expect"]!!.jsonObject; val faster = if (want.at("at") <= 170_000) 5L else 40L
            val ends = want.at("at") / faster; val over = want.at("over") / faster; val got = play(c, faster)
            val problem = when {
                got == null -> "the turn never ended"
                got.status != want.s("as") || got.runsTool != (want.s("runsTool") == "true") -> "${got.status}, runs a tool: ${got.runsTool}"
                got.verified != (c.s("sealed") == "true" && got.status == "finished") -> "verified: ${got.verified}"
                got.endedAtMs !in ends - 100..ends + LATE_MS -> "ended at ${got.endedAtMs}, not $ends"
                got.overAtMs !in over - 100..over + LATE_MS -> "over for the person at ${got.overAtMs}, not $over"
                else -> null
            }
            problem?.let { "${c.s("name")}: $it" }
        } }.awaitAll().filterNotNull()
        assertEquals("", wrong.joinToString("\n"))
    }

    /** protects: the connection is read on behind the turn for near.ai's own [DONE], and only then is its signature asked for: kit `signature`. */
    @Test fun theSignatureIsAskedWhenTheKitSays() = runBlocking {
        val part = kit["signature"]!!.jsonObject; val wait = part.at("doneWait"); val faster = 60L
        assertEquals(wait, SealedReplyReads.LAST_BYTES_MS)
        val wrong = part["cases"]!!.jsonArray.map { it.jsonObject }.map { c -> async(Dispatchers.IO) {
            val after = c["after"]!!.jsonArray.map { it.jsonObject }; val t0 = System.nanoTime(); fun clock() = (System.nanoTime() - t0) / 1_000_000
            val reads = finishing(wait / faster) {
                for (e in after) { (e.at("at") / faster - clock()).let { if (it > 0) kotlinx.coroutines.delay(it) }
                    when (e.s("kind")) { "done" -> emit("data: [DONE]\n\n".toByteArray()); "comment" -> emit(": hm\n\n".toByteArray()); "close" -> return@finishing } }
                kotlinx.coroutines.awaitCancellation()
            }
            after.firstOrNull { it.s("kind") == "ended" }?.let { kotlinx.coroutines.delay(it.at("at") / faster); reads.end() }
            val text = reads.signedText(); val at = clock(); val asked = c["askedAt"]!!.jsonPrimitive.contentOrNull?.let { it.toLong() * 1_000 / faster }
            if ((text == null) == (asked == null) && (asked == null || at in asked - 50..asked + LATE_MS) && (asked == null || reads.saidMore == (c.s("mismatchCounts") == "false"))) null else "${c.s("name")}: $text at $at"
        } }.awaitAll().filterNotNull()
        assertEquals("", wrong.joinToString("\n"))
    }

    private val end = "data: {\"encrypted_event\":\"1\"}\n\ndata: {\"encrypted_end\":\"2\"}\n\n"
    /** A reply taken to its end and left to finish; [rest] is what the server does then. */
    private suspend fun finishing(lastBytesMs: Long = 5_000, hungUp: () -> Unit = {}, rest: suspend kotlinx.coroutines.flow.FlowCollector<ByteArray>.() -> Unit): SealedReplyReads {
        val reads = SealedReplyReads(kotlinx.coroutines.flow.flow { emit(end.toByteArray()); rest() }, lastBytesMs, hungUp); val taken = StringBuilder()
        assertTrue(reads.untilEnd({}) { piece, _ -> taken.append(String(piece)) }); assertEquals(end, taken.toString())
        reads.finishQuietly(); reads.close(); return reads
    }

    /**
     * protects: near.ai's own timing (2026-12-27): its signature is over [DONE] too, which comes up to 4 s after the end, and is stored only then. The turn has
     * the reply at the end; the check reads what the server really said, once it has.
     */
    @Test fun theSignatureIsOverEverythingUpToDone() = runBlocking {
        val last = kotlinx.coroutines.CompletableDeferred<Unit>(); var hungUp = false
        val reads = finishing(hungUp = { hungUp = true }) { last.await(); emit(": late\n\ndata: [DO".toByteArray()); emit("NE]\n\nmore".toByteArray()) }
        val text = async(Dispatchers.IO) { reads.signedText() }
        kotlinx.coroutines.delay(200); assertTrue("the connection stays for it", !text.isCompleted && !hungUp)
        last.complete(Unit)
        assertEquals("$end: late\n\ndata: [DONE]\n\n", text.await()); assertTrue(hungUp)
    }

    /** protects: without [DONE] there is no signature to ask for: never a mismatch over bytes the server did not say. */
    @Test fun withoutDoneNoSignatureIsAsked() = runBlocking {
        assertEquals("a broken connection", null, finishing { throw java.io.IOException("reset") }.signedText())
        assertEquals("a closed one", null, finishing { }.signedText())
        assertEquals("one that stays silent", null, finishing(lastBytesMs = 200) { kotlinx.coroutines.awaitCancellation() }.signedText())
        var hungUp = false
        val reads = finishing(hungUp = { hungUp = true }) { kotlinx.coroutines.awaitCancellation() }
        OpenAiTransport.endQuietReads(); assertEquals("something else is wanted", null, reads.signedText()); assertTrue(hungUp)
    }

    /** protects: an edited, re-keyed or deleted setup ends what is still read or asked for with its old address and key. */
    @Test fun aChangedSetupEndsTheReadingAndTheCheck() = runBlocking {
        var stands = true; var hungUp = false
        val reads = SealedReplyReads(kotlinx.coroutines.flow.flow { emit(end.toByteArray()); kotlinx.coroutines.awaitCancellation() }) { hungUp = true }
        reads.untilEnd({}) { _, _ -> }; reads.finishQuietly { stands }
        val asking = async(Dispatchers.IO) { SealedReplyReads.whileStands<String>({ stands }) { kotlinx.coroutines.awaitCancellation() } == null }
        kotlinx.coroutines.delay(300); assertTrue(!hungUp && !asking.isCompleted)
        stands = false; val t0 = System.nanoTime()
        assertEquals(null, reads.signedText()); assertTrue(asking.await() && hungUp && System.nanoTime() - t0 < 2_000_000_000)
    }

    /** protects: a setup changed, or something else wanted, in the very instant the reading behind the turn begins still ends it: before its first step, in it, and after. */
    @Test fun aReadingEndedAsItBeginsEnds() = runBlocking {
        val inItsFirstStep: () -> Boolean = { OpenAiTransport.endQuietReads(); true }
        for ((n, stands) in listOf({ false }, inItsFirstStep, { true }).withIndex()) repeat(300) {
            val hungUp = kotlinx.coroutines.CompletableDeferred<Unit>()
            val reads = SealedReplyReads(kotlinx.coroutines.flow.flow { emit(end.toByteArray()); kotlinx.coroutines.awaitCancellation() }) { hungUp.complete(Unit) }
            reads.untilEnd({}) { _, _ -> }; reads.finishQuietly(stands); if (n == 2) OpenAiTransport.endQuietReads()
            assertEquals("still read on ($n, $it)", "ended", withTimeoutOrNull(2_000) { hungUp.await(); reads.signedText() ?: "ended" })
        }
    }

    /** protects: plain lines before [DONE] excuse the reply's hash alone, never a signature of another request or model: kit `signature.mismatch`. */
    @Test fun onlyTheReplysHashIsExcused() {
        val exchange = SignedExchange(listOf("{\"model\":\"m\"}".toByteArray()), "said"); val kind = TEEMessageSignature.Kind.PROVIDER_TEE
        val (model, request, response) = SignedText.expected(kind, exchange).single().split(':'); val other = "0".repeat(64)
        for (c in kit["signature"]!!.jsonObject["mismatch"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }) {
            val text = when (c.s("differs")) { "response" -> "$model:$request:$other"; "request" -> "$model:$other:$response"; "both" -> "$model:$other:$other"; "model" -> "x:$request:$other"; else -> error("$c") }
            val verdict = ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("", SignedText.onlyResponseDiffers(text, kind, exchange)))
            assertEquals("$c", c.s("counts") == "true", !(c.s("plainTail") == "true" && OpenAiTransport.saysNothing(verdict)))
        }
        assertTrue("another form", !SignedText.onlyResponseDiffers("$model:$request:none", kind, exchange))
    }

    /** protects: each request for the signature carries the key, so each asks first whether the setup is still the turn's: kit `signature.fetch`. */
    @Test fun aChangedSetupIsAskedForNoSignature() = runBlocking {
        val enclave = ModelEnclave(); val exchange = SignedExchange(listOf("{}".toByteArray()), "said")
        val record = AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null, gpuNodeComposeHash = null, modelFileHash = null,
            signingAddress = null, gpuSigningAddress = null, sealedKey = NearSealedKey.today(enclave.edPub), quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p")
        for (changesAfter in 0..2) {
            var asked = 0
            SealedReplyReads.whileStands({ true }) { TEESignatureVerifier.verify("id", record, exchange, { _, _ -> asked++; 404 to ByteArray(0) }, sleepMs = {}, setupStands = { asked < changesAfter }) }
            assertEquals("the first request, and each retry", changesAfter, asked)
        }
    }

    /** protects: whatever ends the lines, and wherever the network cuts them, every record reaches the opener by itself and ended for good. */
    @Test fun recordsAreCutTheSameWithAnyLineEnd() = runBlocking {
        for (nl in listOf("\n", "\r\n", "\r")) for (size in listOf(1, 2, 3, 7, 1_000)) {
            val said = listOf("data: {\"encrypted_event\":\"1\"}", ": \"encrypted_end\"", "data: {\"encrypted_event\":\"2\"}", "data: {\"encrypted_end\":\"3\"}").joinToString("") { it + nl + nl }
            val reads = SealedReplyReads(kotlinx.coroutines.flow.flow { said.toByteArray().toList().chunked(size).forEach { emit(it.toByteArray()) } }) {}
            val got = ArrayList<String>(); val open = StringBuilder()
            assertTrue(reads.untilEnd({}) { piece, says -> open.append(String(piece)); if (says != null) { assertTrue(open.endsWith("\n") ); got += "$says ${open.trim()}"; open.setLength(0) } })
            assertEquals("${nl.length} $size", listOf("OTHER data: {\"encrypted_event\":\"1\"}", "OTHER : \"encrypted_end\"", "OTHER data: {\"encrypted_event\":\"2\"}", "END data: {\"encrypted_end\":\"3\"}"), got)
            // a CRLF cut in two: its LF is the next read's, and is kept with what follows the end
            assertTrue("the signed bytes are the wire's own", reads.textSoFar().let { it == said || it == said.dropLast(1) && nl == "\r\n" }); reads.close()
        }
    }

    private companion object { const val LATE_MS = 1_500L }
}
