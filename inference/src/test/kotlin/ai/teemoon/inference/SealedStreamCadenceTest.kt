// Android-only (no Swift source): backlog #51, "when using near on teemoon, the scrolling isn't smooth ... it doesn't seem to happen with
// other providers" (the maintainer). iOS draws on the main actor from the stream's own task and has no StateFlow to conflate, so the
// question this pins does not exist there.
//
// The sealed (near.ai E2EE v4) stream and the plain stream of the same answer, through the real OpenAiTransport, delivered in the
// same network reads. Each `onPartial` is one transcript state write (ChatViewModel.replaceStreamingText) and one reply-machine
// Token. The transport used to call it once per DELTA. On the plain path, a burst of deltas in one read was written back to back,
// microseconds apart, and the main thread's StateFlow collector conflated them into about one recomposition. On the sealed path
// every delta waits on its frame's open (hex, HKDF, XChaCha20-Poly1305, two JSON parses) before its write, so the same burst
// reached the main thread as one recomposition per delta. That is a cost only near.ai paid, and it grew as the phone fell behind
// the stream. The contract now: at most one text write per network read, whatever the decrypt costs, so the sealed path makes
// no more writes than the plain one. Text, order and the stream's end are unchanged.
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.E2EEEnvelope
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.E2EESuite
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.E2EEV4Session
import ai.teemoon.confidential.E2EEVersionMemory
import ai.teemoon.confidential.Ed25519ToX25519
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.XChaChaPoly
import ai.teemoon.confidential.hexToBytes
import ai.teemoon.confidential.toHex
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.NamedParameterSpec
import java.security.spec.XECPrivateKeySpec
import java.security.spec.XECPublicKeySpec
import java.time.Instant
import java.util.concurrent.Executors
import javax.crypto.KeyAgreement

class SealedStreamCadenceTest {
    /** Several paragraphs, about 1,400 characters: long enough for dozens of deltas. */
    private val answer: String = buildString {
        repeat(6) { p ->
            append("Paragraph ${p + 1}. The quote binds the code, the collateral binds the platform, and the signature binds the reply. ")
            append("Each is checked on its own, and each can fail on its own, so the app walks through them in order.\n\n")
        }
    }.trimEnd()

    /** near.ai's chunking: 24 characters per delta (StreamReveal.kt's header, measured on the Pixel). */
    private val deltas: List<String> = answer.chunked(24)

    private fun chunk(delta: Map<String, Any?>, finish: String? = null): JsonObject = OpenAiTransportE2EEV3Test.chunk(delta, finish)
    private val chunks: List<JsonObject> = deltas.mapIndexed { i, d -> chunk(mapOf("content" to d), if (i == deltas.lastIndex) "stop" else null) }

    // MARK: - The wire: SSE events handed over in fixed network reads

    /** The plain stream, one string per SSE event (the terminator is the last). */
    private fun plainEvents(): List<String> = chunks.map { "data: $it\n\n" } + "data: [DONE]\n\n"

    /** The sealed twin: one `encrypted_event` per chunk, then `encrypted_end` and `[DONE]`. */
    private fun sealedEvents(s: E2EEV4Session): List<String> {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        fun line(key: String, hex: String) = "data: " + JsonObject(mapOf(key to JsonPrimitive(hex))) + "\n\n"
        return chunks.mapIndexed { i, c -> line("encrypted_event", sealReply(c, s, salt, E2EEV4.FrameKind.STREAM_EVENT, i.toLong(), false)) } +
            line("encrypted_end", sealReply(JsonObject(mapOf("chunk_count" to JsonPrimitive(chunks.size))), s, salt, E2EEV4.FrameKind.STREAM_END, chunks.size.toLong(), true)) +
            "data: [DONE]\n\n"
    }

    /**
     * A body whose every `read` hands over one network read: [perRead] events at a time, never more, as a socket gives OkHttp
     * what has arrived. The sealed stream has two more events (end, [DONE]) than chunks; they ride in the last read, as on the wire.
     */
    private class ReadsBody(events: List<String>, perRead: Int, contentEvents: Int) : ResponseBody() {
        private val reads: ArrayDeque<ByteArray> = ArrayDeque<ByteArray>().apply {
            val content = events.take(contentEvents).chunked(perRead).map { it.joinToString("") }.toMutableList()
            val tail = events.drop(contentEvents).joinToString("")
            content[content.lastIndex] = content.last() + tail
            content.forEach { add(it.toByteArray()) }
        }
        val readCount = reads.size
        private var pending: ByteArray? = null
        private val raw = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val next = pending ?: reads.removeFirstOrNull() ?: return -1
                val n = minOf(byteCount.toInt(), next.size)
                sink.write(next, 0, n)
                pending = if (n < next.size) next.copyOfRange(n, next.size) else null
                return n.toLong()
            }
            override fun timeout() = Timeout.NONE
            override fun close() {}
        }
        private val buffered = raw.buffer()
        override fun contentType(): MediaType = "text/event-stream".toMediaType()
        override fun contentLength() = -1L
        override fun source(): BufferedSource = buffered
    }

    private class Run(val partials: List<String>, val threads: Set<String>, val reads: Int, val content: String)

    /** Runs one turn from a single-threaded stand-in for the main dispatcher, recording every text write and the thread it came from. */
    private fun drive(transportFor: (Interceptor) -> OpenAiTransport, bodyFor: (okhttp3.Request, String) -> ReadsBody): Run {
        var body: ReadsBody? = null
        val stub = Interceptor { chain ->
            val text = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            val b = bodyFor(chain.request(), text).also { body = it }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .header("Content-Type", "text/event-stream").body(b).build()
        }
        val partials = ArrayList<String>()
        val threads = HashSet<String>()
        val main = Executors.newSingleThreadExecutor { Thread(it, "test-main") }
        try {
            val result = runBlocking(main.asCoroutineDispatcher()) {
                transportFor(stub).runTurn(listOf(mapOf("role" to "user", "content" to "explain the checks")), false, emptyList()) {
                    partials += it; threads += Thread.currentThread().name
                }
            }
            return Run(partials, threads, body!!.readCount, result.content)
        } finally { main.shutdownNow() }
    }

    private fun plainRun(perRead: Int): Run = drive(
        { stub -> OpenAiTransport("https://api.fireworks.ai/inference/v1/chat/completions", "m", "k", client = OkHttpClient.Builder().addInterceptor(stub).build()) },
        { _, _ -> ReadsBody(plainEvents(), perRead, chunks.size) })

    private fun sealedRun(perRead: Int): Run {
        val key = ModelKey()
        val peer = E2EEPeer(key.edPub)
        val model = "z-ai/glm-5.3-flash"
        val record = AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null,
            gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = key.edPub,
            quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p",
            attestedModelName = model)
        val base = "https://cloud-api.near.ai/v1"
        val ctx = TeeContext(base, model, "k", record, null, peer)
        return drive(
            { stub -> OpenAiTransport("$base/chat/completions", model, "k", client = OkHttpClient.Builder().addInterceptor(stub).build(), teeContext = ctx,
                e2eeVersions = E2EEVersionMemory()) },
            { req, body -> ReadsBody(sealedEvents(openSession(key, req, body)), perRead, chunks.size) })
    }

    // MARK: - The pins

    /** Bursts: 6 deltas per network read, as when frames queue in the socket while the phone opens the previous ones. */
    @Test fun aBurstIsOneTranscriptWrite_sealedNoMoreThanPlain() {
        val plain = plainRun(perRead = 6)
        val sealed = sealedRun(perRead = 6)
        val contentReads = (chunks.size + 5) / 6

        // Nothing about the answer changes: the same text, in the same order, only ever growing.
        for (r in listOf(plain, sealed)) {
            assertEquals(answer, r.content)
            assertEquals(answer, r.partials.last())
            r.partials.zipWithNext().forEach { (a, b) -> assertTrue("a write went backwards: '$a' -> '$b'", b.startsWith(a)) }
        }
        assertEquals("the sealed stream opens to the plain one's text", plain.partials.last(), sealed.partials.last())

        // No decrypt, and no text write, on the caller's (main) thread: the transport's loop runs on IO.
        assertTrue("written from the main thread: ${sealed.threads}", "test-main" !in sealed.threads)
        assertTrue("written from the main thread: ${plain.threads}", "test-main" !in plain.threads)

        // The cadence: one write per network read at most, so the sealed path does no more than the plain one.
        assertTrue("sealed made ${sealed.partials.size} writes, plain ${plain.partials.size}", sealed.partials.size <= plain.partials.size)
        assertTrue("plain: ${plain.partials.size} writes for $contentReads reads (${deltas.size} deltas)", plain.partials.size <= contentReads)
        assertTrue("sealed: ${sealed.partials.size} writes for $contentReads reads (${deltas.size} deltas)", sealed.partials.size <= contentReads)
    }

    /** near.ai's usual spread: one frame per read. Every read still draws (a slow stream must not wait), and no more than plain. */
    @Test fun oneFramePerRead_drawsEveryRead_andSealedMatchesPlain() {
        val plain = plainRun(perRead = 1)
        val sealed = sealedRun(perRead = 1)
        assertEquals(deltas.size, plain.partials.size)
        assertEquals(plain.partials, sealed.partials)
    }

    // MARK: - The model's side of the wire (as OpenAiTransportE2EEV4SendTest's rig)

    private class ModelKey {
        private val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val edPub: ByteArray = kp.public.encoded.takeLast(32).toByteArray()
        val x25519Priv: ByteArray = Ed25519ToX25519.privateKey(kp.private.encoded.takeLast(32).toByteArray())
    }

    private fun openSession(key: ModelKey, request: okhttp3.Request, body: String): E2EEV4Session {
        val outer = Json.parseToJsonElement(body).jsonObject
        val blob = outer["encrypted_request"]!!.jsonPrimitive.content.hexToBytes()
        val shared = ecdh(key.x25519Priv, blob.copyOfRange(0, 32))
        val replyKey = request.header("X-Client-Pub-Key")!!.hexToBytes()
        val stream = outer["stream"]?.jsonPrimitive?.content == "true"
        val aad = E2EEV4.requestAAD(E2EESuite.ED25519, replyKey, E2EEV4.CHAT_PATH, outer["model"]!!.jsonPrimitive.content, stream)
        val frame = XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), E2EEEnvelope.deriveKey(shared), aad)
        return E2EEV4Session(E2EESuite.ED25519, replyKey, shared, frame.copyOfRange(9, 25), E2EEV4.CHAT_PATH, stream)
    }

    private fun ecdh(priv: ByteArray, pub: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("XDH")
        val sk = kf.generatePrivate(XECPrivateKeySpec(NamedParameterSpec.X25519, priv))
        val pk = kf.generatePublic(XECPublicKeySpec(NamedParameterSpec.X25519, BigInteger(1, pub.reversedArray())))
        return KeyAgreement.getInstance("XDH").apply { init(sk); doPhase(pk, true) }.generateSecret()
    }

    private fun sealReply(obj: JsonObject, s: E2EEV4Session, salt: ByteArray, kind: E2EEV4.FrameKind, seq: Long, isFinal: Boolean): String {
        val json = obj.toString().toByteArray()
        var frame = byteArrayOf(0, 0, (json.size shr 8).toByte(), json.size.toByte()) + json
        frame += ByteArray(E2EEV4.paddedLength(frame.size, 64) - frame.size)
        val k = E2EEV4.responseKey(s.sharedSecret, salt, s.suite, s.replyKey, s.requestNonce)
        val aad = E2EEV4.responseAAD(s.suite, s.replyKey, s.requestNonce, salt, s.path, s.stream, kind, seq, isFinal)
        return (salt + XChaChaPoly.seal(frame, k, null, aad).combined).toHex()
    }
}
