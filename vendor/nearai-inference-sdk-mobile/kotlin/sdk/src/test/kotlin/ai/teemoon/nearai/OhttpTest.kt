package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.*
import java.io.ByteArrayOutputStream
import kotlin.test.*
import kotlin.time.Duration
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

internal class TestRelay(private val respond: TestRelay.(Seen) -> Reply) : HttpTransport {
    class Seen(
        val outer: TransportRequest, val method: String, val scheme: String, val authority: String, val path: String,
        val fields: List<Pair<String, String>>, val body: ByteArray, val chunkCount: Int, val wire: ByteArray,
    )

    class Reply(
        val status: Int = 200, val contentType: String? = "message/ohttp-chunked-res", val headers: List<Pair<String, String>> = emptyList(),
        val body: ByteArray = ByteArray(0), val peer: ByteArray? = null,
    )

    val secret: ByteArray = ByteArray(32) { (0x40 + it).toByte() }
    val public: ByteArray = X25519.publicKey(secret)
    val config: ByteArray = byteArrayOf(1, 0, 32) + public + byteArrayOf(0, 4, 0, 1, 0, 1)
    val requests = ArrayList<Seen>()
    var pieceSize = Int.MAX_VALUE
    var closed = 0
    var piecesDelivered = 0
    private lateinit var enc: ByteArray
    private lateinit var exporterSecret: ByteArray
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    private fun labeledExtract(suite: ByteArray, salt: ByteArray?, label: String, ikm: ByteArray) =
        Hkdf.extract(salt, ascii("HPKE-v1") + suite + ascii(label) + ikm)

    private fun labeledExpand(suite: ByteArray, prk: ByteArray, label: String, info: ByteArray, length: Int) =
        Hkdf.expand(prk, byteArrayOf(0, length.toByte()) + ascii("HPKE-v1") + suite + ascii(label) + info, length)

    companion object {
        fun int(n: Int): ByteArray = when {
            n < 64 -> byteArrayOf(n.toByte())
            n < 16384 -> byteArrayOf(((n shr 8) or 64).toByte(), n.toByte())
            else -> byteArrayOf(((n ushr 24) or 0x80).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        }
        fun vector(b: ByteArray) = int(b.size) + b
    }

    private class Cursor(val b: ByteArray) {
        var at = 0
        fun int(): Int {
            val first = b[at++].toInt() and 255
            var n = first and 63
            repeat((1 shl (first shr 6)) - 1) { n = (n shl 8) or (b[at++].toInt() and 255) }
            return n
        }
        fun bytes(n: Int) = b.copyOfRange(at, at + n).also { at += n }
        fun vector() = bytes(int())
        val left get() = b.size - at
    }

    private fun receive(outer: TransportRequest): Seen {
        val wire = outer.body!!
        val header = wire.copyOfRange(0, 7)
        enc = wire.copyOfRange(7, 39)
        val kem = ascii("KEM") + byteArrayOf(0, 0x20)
        val hpke = ascii("HPKE") + byteArrayOf(0, 0x20, 0, 1, 0, 1)
        val dh = X25519.agree(secret, enc)!!
        val shared = labeledExpand(kem, labeledExtract(kem, null, "eae_prk", dh), "shared_secret", enc + public, 32)
        val info = ascii("message/bhttp chunked request") + byteArrayOf(0) + header
        val context = byteArrayOf(0) + labeledExtract(hpke, null, "psk_id_hash", ByteArray(0)) + labeledExtract(hpke, null, "info_hash", info)
        val schedule = labeledExtract(hpke, shared, "secret", ByteArray(0))
        val key = labeledExpand(hpke, schedule, "key", context, 16)
        val baseNonce = labeledExpand(hpke, schedule, "base_nonce", context, 12)
        exporterSecret = labeledExpand(hpke, schedule, "exp", context, 32)
        val aead = AesGcm(key)
        val cursor = Cursor(wire.copyOfRange(39, wire.size))
        val plain = ByteArrayOutputStream()
        var sequence = 0
        while (true) {
            var size = cursor.int()
            val final = size == 0
            if (final) size = cursor.left
            val nonce = baseNonce.copyOf().also { it[11] = (it[11].toInt() xor sequence).toByte() }
            plain.write(aead.open(nonce, cursor.bytes(size), if (final) ascii("final") else null) ?: error("the request did not open"))
            sequence++
            if (final) break
            check(size == 16384 + 16) { "a non-final request chunk must be full" }
        }
        val bhttp = Cursor(plain.toByteArray())
        check(bhttp.b.size % 16384 == 0) { "the request is not padded to the chunk size" }
        check(bhttp.int() == 0) { "request framing" }
        val method = String(bhttp.vector())
        val scheme = String(bhttp.vector())
        val authority = String(bhttp.vector())
        val path = String(bhttp.vector())
        val fieldBytes = Cursor(bhttp.vector())
        val fields = ArrayList<Pair<String, String>>()
        while (fieldBytes.left > 0) fields += String(fieldBytes.vector()) to String(fieldBytes.vector())
        val body = bhttp.vector()
        check(bhttp.int() == 0) { "trailers" }
        check(bhttp.bytes(bhttp.left).all { it.toInt() == 0 }) { "padding" }
        return Seen(outer, method, scheme, authority, path, fields, body, sequence, wire)
    }

    fun responseAead(responseNonce: ByteArray): Pair<AesGcm, ByteArray> {
        val hpke = ascii("HPKE") + byteArrayOf(0, 0x20, 0, 1, 0, 1)
        val exported = labeledExpand(hpke, exporterSecret, "sec", ascii("message/bhttp chunked response"), 16)
        val prk = Hkdf.extract(enc + responseNonce, exported)
        return AesGcm(Hkdf.expand(prk, ascii("key"), 16)) to Hkdf.expand(prk, ascii("nonce"), 12)
    }

    fun seal(chunks: List<ByteArray>, omitFinal: Boolean = false, corruptFinal: Boolean = false): ByteArray {
        val responseNonce = ByteArray(16) { (0xa0 + it).toByte() }
        val (aead, nonce) = responseAead(responseNonce)
        val out = ByteArrayOutputStream()
        out.write(responseNonce)
        chunks.forEachIndexed { i, chunk ->
            val n = nonce.copyOf().also { it[11] = (it[11].toInt() xor i).toByte() }
            val final = i == chunks.size - 1
            if (final && omitFinal) return@forEachIndexed
            val sealed = aead.seal(n, chunk, if (final) ascii("final") else null)
            if (final && corruptFinal) sealed[0] = (sealed[0].toInt() xor 1).toByte()
            out.write(if (final) byteArrayOf(0) else int(sealed.size))
            out.write(sealed)
        }
        return out.toByteArray()
    }

    override suspend fun send(request: TransportRequest): TransportResponse = error("the OHTTP transport streams")

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val seen = receive(request)
        requests += seen
        val reply = respond(seen)
        val headers = HttpHeaders(listOfNotNull(reply.contentType?.let { "Content-Type" to it }) + reply.headers)
        val body = flow {
            var at = 0
            while (at < reply.body.size) {
                val end = minOf(reply.body.size.toLong(), at.toLong() + pieceSize).toInt()
                piecesDelivered++
                emit(reply.body.copyOfRange(at, end))
                at = end
            }
        }
        return TransportStreamingResponse(reply.status, headers, body, reply.peer, onClose = { closed++ })
    }
}

class OhttpTransportTest {
    private fun request(
        url: String, method: String = "POST", body: ByteArray? = "sensitive".toByteArray(), headers: HttpHeaders = HttpHeaders(),
        maxResponseBytes: Int = 16 shl 20, pin: ByteArray? = null,
    ) = TransportRequest(method, url, headers, body, maxResponseBytes = maxResponseBytes, pinnedSpkiSha256 = pin, purpose = RequestPurpose.INFERENCE)

    private fun transport(relay: TestRelay, forwarded: List<String> = emptyList(), entropy: Entropy = Entropy.system) =
        OhttpTransport.withEntropy(relay.config, "http://gateway.test/v1", relay, forwarded, entropy)

    private fun upstreamReply(
        relay: TestRelay, framing: Int, status: Int, reply: ByteArray, length: String?, informational: Int, variant: String,
    ): ByteArray {
        val fields = ByteArrayOutputStream()
        fields.write(TestRelay.vector("content-type".toByteArray()) + TestRelay.vector("text/event-stream".toByteArray()))
        if (length != null) fields.write(TestRelay.vector("content-length".toByteArray()) + TestRelay.vector(length.toByteArray()))
        if (variant == "wrong length") fields.write(TestRelay.vector("content-length".toByteArray()) + TestRelay.vector("999".toByteArray()))
        val plain = ByteArrayOutputStream()
        plain.write(framing)
        repeat(informational) { plain.write(TestRelay.int(103) + byteArrayOf(0)) }
        plain.write(TestRelay.int(status))
        if (framing == 1) plain.write(TestRelay.vector(fields.toByteArray())) else plain.write(fields.toByteArray() + byteArrayOf(0))
        plain.write(TestRelay.vector(reply))
        if (framing == 3 && reply.isNotEmpty()) plain.write(0)
        plain.write(0)
        if (variant == "bad padding") plain.write(1)
        var sealed = relay.seal(listOf(plain.toByteArray(), ByteArray(0)), omitFinal = variant == "omit final", corruptFinal = variant == "corrupt final")
        if (variant == "truncate") sealed = sealed.copyOf(sealed.size - 1)
        return sealed
    }

    private class Scenario(
        val name: String, val method: String, val status: Int, val path: String = "/v1/chat/completions", val fixture: String? = null,
        val length: String? = null, val empty: Boolean = false, val informational: Int = 0, val faults: List<String> = emptyList(),
    )

    @Test fun wireRoundTripAndFinalAuthentication() {
        val bodyFaults = listOf("corrupt final", "omit final", "truncate", "wrong length", "bad padding")
        val emptyFaults = listOf("corrupt final", "omit final", "truncate", "bad padding")
        val scenarios = listOf(
            Scenario("stream", "POST", 200, faults = bodyFaults),
            Scenario("responses", "POST", 200, path = "/v1/responses", fixture = "test-fixtures/responses/response.sse"),
            Scenario("messages", "POST", 200, path = "/v1/messages", fixture = "test-fixtures/messages/message.sse"),
            Scenario("fixed-length", "POST", 200, length = "48", faults = bodyFaults),
            Scenario("32 informational", "POST", 200, informational = 32),
            Scenario("33 informational", "POST", 200, informational = 33),
            Scenario("head", "HEAD", 200, length = "999", empty = true, faults = emptyFaults),
            Scenario("204", "GET", 204, empty = true, faults = listOf("corrupt final")),
            Scenario("205", "GET", 205, empty = true, faults = listOf("corrupt final")),
            Scenario("304", "GET", 304, length = "999", empty = true, faults = listOf("corrupt final")),
            Scenario("content-length-zero", "GET", 200, length = "0", empty = true, faults = emptyFaults),
            Scenario("empty-without-content-length", "GET", 200, empty = true, faults = emptyFaults),
        )
        var runs = 0
        for (framing in listOf(1, 3)) for (s in scenarios) for (variant in listOf("ok") + s.faults) for (pieceSize in listOf(Int.MAX_VALUE, 1)) {
            runs++
            val label = "$framing/${s.name}/$variant/$pieceSize"
            var reply = "data: {\"id\":\"test\",\"choices\":[]}\n\ndata: [DONE]\n\n".toByteArray()
            if (s.fixture != null) reply = TestFiles.file(s.fixture).readBytes()
            if (s.empty) reply = ByteArray(0)
            val relay = TestRelay { TestRelay.Reply(body = upstreamReply(this, framing, s.status, reply, s.length, s.informational, variant)) }
            relay.pieceSize = pieceSize
            val headers = HttpHeaders.of(
                "Host" to "other.example", "hOsT" to "another.example", "Authorization" to "Bearer relay",
                "X-Client-Pub-Key" to "private-header", "X-Key-Mode" to "ephemeral",
            )
            val result = runCatching {
                runBlocking { transport(relay, listOf("X-Client-Pub-Key", "X-Key-Mode")).send(request("http://gateway.test${s.path}", s.method, headers = headers)) }
            }
            val seen = relay.requests.single()
            assertEquals("http://gateway.test/ohttp", seen.outer.url, label)
            assertEquals("POST", seen.outer.method)
            assertEquals(RequestPurpose.OHTTP_RELAY, seen.outer.purpose)
            assertEquals("Bearer relay", seen.outer.headers["Authorization"])
            assertNull(seen.outer.headers["X-Client-Pub-Key"])
            assertNull(seen.outer.headers["X-Key-Mode"])
            assertNull(seen.outer.headers["Host"])
            assertEquals("message/ohttp-chunked-req", seen.outer.headers["Content-Type"])
            assertEquals("?1", seen.outer.headers["Incremental"])
            assertFalse(String(seen.wire, Charsets.ISO_8859_1).contains("sensitive"), "plaintext leaked")
            assertEquals(listOf(s.method, "http", "gateway.test", s.path), listOf(seen.method, seen.scheme, seen.authority, seen.path))
            assertFalse(seen.fields.any { it.first.equals("host", ignoreCase = true) }, "a Host field was encoded")
            assertTrue(("x-client-pub-key" to "private-header") in seen.fields && ("x-key-mode" to "ephemeral") in seen.fields)
            assertContentEquals("sensitive".toByteArray(), seen.body)
            assertEquals(1, relay.closed, "$label: the relay connection was not closed exactly once")
            if (variant != "ok" || s.informational > 32) {
                assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, (result.exceptionOrNull() as? NearAIException)?.code, label)
                continue
            }
            val response = result.getOrThrow()
            assertEquals(s.status, response.status, label)
            assertContentEquals(reply, response.body, label)
            assertEquals("text/event-stream", response.headers["content-type"])
        }
        assertEquals(2 * (12 + 5 + 5 + 4 + 1 + 1 + 1 + 4 + 4) * 2, runs)
    }

    private fun bhttp(
        framing: Int, fields: List<Pair<String, ByteArray>>, body: ByteArray, padding: ByteArray = ByteArray(0), afterBody: ByteArray? = null,
        status: Int = 200, informational: List<Pair<String, ByteArray>>? = null,
    ): ByteArray {
        fun section(fields: List<Pair<String, ByteArray>>): ByteArray {
            val out = ByteArrayOutputStream()
            for ((name, value) in fields) out.write(TestRelay.vector(name.toByteArray()) + TestRelay.vector(value))
            return if (framing == 1) TestRelay.vector(out.toByteArray()) else out.toByteArray() + byteArrayOf(0)
        }
        val plain = ByteArrayOutputStream()
        plain.write(framing)
        if (informational != null) plain.write(TestRelay.int(103) + section(informational))
        plain.write(TestRelay.int(status))
        plain.write(section(fields))
        plain.write(TestRelay.vector(body))
        if (framing == 3 && body.isNotEmpty()) plain.write(afterBody ?: byteArrayOf(0))
        plain.write(0)
        plain.write(padding)
        return plain.toByteArray()
    }

    private fun TestRelay.sealWhole(plain: ByteArray) = seal(plain.asList().chunked(16384).map { it.toByteArray() } + ByteArray(0))
    private fun codeOf(result: Result<*>) = (result.exceptionOrNull() as? NearAIException)?.code

    @Test fun paddingBeforeTheFinalChunkDoesNotEndTheBody() {
        for (framing in listOf(1, 3)) for (body in listOf("hello", "")) for (variant in listOf("ok", "omit final", "corrupt final", "final not zero")) {
            val relay = TestRelay {
                val message = bhttp(framing, emptyList(), body.toByteArray(), padding = ByteArray(8))
                val last = if (variant == "final not zero") byteArrayOf(0, 1) else ByteArray(2)
                TestRelay.Reply(body = seal(listOf(message, last), omitFinal = variant == "omit final", corruptFinal = variant == "corrupt final"))
            }
            val result = runCatching { runBlocking { transport(relay).send(request("http://gateway.test/v1/x")) } }
            val label = "$framing/'$body'/$variant"
            if (variant == "ok") {
                assertContentEquals(body.toByteArray(), result.getOrThrow().body, label)
            } else {
                assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(result), label)
            }
            assertEquals(1, relay.closed, label)
        }
    }

    @Test fun aPromisedLengthIsNeitherExceededNorFollowedByMore() {
        val five = listOf("content-length" to "5".toByteArray())
        val ok = TestRelay { TestRelay.Reply(body = sealWhole(bhttp(3, five, "hello".toByteArray()))) }
        assertContentEquals("hello".toByteArray(), runBlocking { transport(ok).send(request("http://gateway.test/v1/x")) }.body)
        val more = TestRelay { TestRelay.Reply(body = sealWhole(bhttp(3, five, "hello".toByteArray(), afterBody = byteArrayOf(2)))) }
        assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(runCatching { runBlocking { transport(more).send(request("http://gateway.test/v1/x")) } }))
        val three = TestRelay { TestRelay.Reply(body = sealWhole(bhttp(3, listOf("content-length" to "3".toByteArray()), "hello".toByteArray()))) }
        val received = ArrayList<ByteArray>()
        val failure = runCatching { runBlocking { transport(three).stream(request("http://gateway.test/v1/x")).body.collect { received += it } } }
        assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(failure))
        assertEquals(0, received.sumOf { it.size }, "bytes past the promised length were handed on")
    }

    @Test fun headerFieldsOfAnIndeterminateLengthResponseAreBoundedInTotal() {
        fun reply(count: Int) = TestRelay {
            TestRelay.Reply(body = sealWhole(bhttp(3, (0 until count).map { "x-f$it" to ByteArray(400_000) { 'a'.code.toByte() } }, "ok".toByteArray())))
        }
        assertContentEquals("ok".toByteArray(), runBlocking { transport(reply(2)).send(request("http://gateway.test/v1/x")) }.body)
        assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(runCatching { runBlocking { transport(reply(3)).send(request("http://gateway.test/v1/x")) } }))
    }

    @Test fun contentLengthFieldsMustAgreeAndFitTheStatus() {
        fun length(vararg values: String) = values.map { "content-length" to it.toByteArray() }
        fun send(plain: ByteArray): Result<ai.teemoon.nearai.TransportResponse> {
            val relay = TestRelay { TestRelay.Reply(body = sealWhole(plain)) }
            return runCatching { runBlocking { transport(relay).send(request("http://gateway.test/v1/x", method = "GET", body = null)) } }
        }
        for (framing in listOf(1, 3)) {
            val six = "sixsix".toByteArray()
            assertContentEquals(six, send(bhttp(framing, length("6", "6 , 6"), six)).getOrThrow().body)
            for (bad in listOf(length("5", "6"), length("6", "5"), length("6,7"), length("6", ""), length("+6"), length("6.0"), length("0x6"))) {
                assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(send(bhttp(framing, bad, six))), "$framing/${bad.map { String(it.second) }}")
            }
            assertEquals(204, send(bhttp(framing, emptyList(), ByteArray(0), status = 204)).getOrThrow().status)
            assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(send(bhttp(framing, length("0"), ByteArray(0), status = 204))))
            assertEquals(200, send(bhttp(framing, emptyList(), ByteArray(0), informational = emptyList())).getOrThrow().status)
            assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(send(bhttp(framing, emptyList(), ByteArray(0), informational = length("0")))))
            assertEquals(205, send(bhttp(framing, length("0"), ByteArray(0), status = 205)).getOrThrow().status)
            assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(send(bhttp(framing, length("5"), ByteArray(0), status = 205))))
        }
        assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(send(bhttp(1, listOf("" to "v".toByteArray()), "ok".toByteArray()))))
        assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, codeOf(send(bhttp(1, listOf("x-a" to "1".toByteArray(), "" to ByteArray(0)), "ok".toByteArray()))))
    }

    @Test fun aForwardedHeaderIsSentOnce() {
        val relay = TestRelay { TestRelay.Reply(body = sealWhole(bhttp(1, emptyList(), "ok".toByteArray()))) }
        val headers = HttpHeaders.of(
            "Incremental" to "?0", "incremental" to "?0", "Content-Type" to "text/plain", "Accept-Encoding" to "gzip, br", "X-Trace" to "a", "X-Trace" to "b",
        )
        runBlocking { transport(relay, listOf("incremental", "Content-Type", "x-trace", "X-TRACE", "Authorization", "accept-encoding")).send(request("http://gateway.test/v1/x", headers = headers)) }
        val outer = relay.requests.single().outer.headers
        assertEquals(listOf("?1"), outer.values("Incremental"))
        assertEquals(listOf("message/ohttp-chunked-req"), outer.values("Content-Type"))
        assertEquals(listOf("a", "b"), outer.values("X-Trace"))
        assertEquals(listOf("identity"), outer.values("Accept-Encoding"))
        assertEquals(5, outer.toList().size)
        assertEquals(listOf("gzip, br"), relay.requests.single().fields.filter { it.first == "accept-encoding" }.map { it.second })
    }

    @Test fun aLargeRequestIsNotCopiedSeveralTimes() {
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (bean == null || !bean.isThreadAllocatedMemorySupported) return
        val size = 24 shl 20
        val body = ByteArray(size) { it.toByte() }
        var allocated = -1L
        var sent = -1
        val thread = Thread.currentThread()
        val capture = object : HttpTransport {
            override suspend fun send(request: TransportRequest) = throw UnsupportedOperationException()
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
                assertEquals(thread, Thread.currentThread())
                allocated = bean.getThreadAllocatedBytes(thread.id)
                sent = request.body!!.size
                throw NearAIException(ErrorCode.API_INVALID_INPUT)
            }
        }
        val relay = TestRelay { TestRelay.Reply() }
        val transport = OhttpTransport.withEntropy(relay.config, "http://gateway.test/v1", capture, emptyList(), Entropy.system)
        val request = request("http://gateway.test/v1/x", body = body)
        val before = bean.getThreadAllocatedBytes(thread.id)
        assertEquals(ErrorCode.API_INVALID_INPUT, codeOf(runCatching { runBlocking { transport.send(request) } }))
        assertTrue(sent > size && sent < size + size / 512 + 40_000, "the sealed request is $sent bytes for $size")
        assertTrue(allocated - before < 5L * size, "encapsulating $size bytes allocated ${allocated - before}")
    }

    @Test fun forwardingNeverCarriesOutWhatMustStayInside() {
        val relay = TestRelay { TestRelay.Reply(body = sealWhole(bhttp(1, emptyList(), "ok".toByteArray()))) }
        val headers = HttpHeaders.of(
            "Host" to "other.example", "Content-Language" to "en", "Content-Type" to "application/json", "Connection" to "X-Hop, keep-alive",
            "X-Hop" to "1", "Keep-Alive" to "timeout=5", "TE" to "trailers", "Upgrade" to "h2c", "Proxy-Connection" to "keep-alive",
            "X-Signing-Algo" to "ed25519", "X-Client-Pub-Key" to "00", "X-Model-Pub-Key" to "00", "X-Encryption-Version" to "4",
            "X-Key-Mode" to "ephemeral", "X-Encrypt-All-Fields" to "true", "X-Trace" to "t-1", "Authorization" to "Bearer relay",
        )
        val everything = headers.map { it.first.uppercase() }
        runBlocking { transport(relay, everything).send(request("http://gateway.test/v1/x", headers = headers)) }
        val seen = relay.requests.single()
        assertEquals(
            mapOf(
                "authorization" to "Bearer relay", "x-trace" to "t-1", "content-type" to "message/ohttp-chunked-req", "incremental" to "?1",
                "accept-encoding" to "identity",
            ),
            seen.outer.headers.associate { it.first.lowercase() to it.second },
        )
        assertEquals(5, seen.outer.headers.size)
        assertEquals(
            setOf(
                "content-language", "content-type", "x-signing-algo", "x-client-pub-key", "x-model-pub-key", "x-encryption-version", "x-key-mode",
                "x-encrypt-all-fields", "x-trace", "authorization",
            ),
            seen.fields.map { it.first }.toSet(),
        )
    }

    @Test fun largeBodiesTravelInFullChunksAndAStreamedBodyIsNotReportedFinishedEarly() {
        val big = ByteArray(40_000) { (it * 7).toByte() }
        val replyBody = ByteArray(50_000) { (it * 13).toByte() }
        for (framing in listOf(1, 3)) {
            val relay = TestRelay { seen ->
                assertContentEquals(big, seen.body)
                assertEquals(3, seen.chunkCount)
                val plain = ByteArrayOutputStream()
                plain.write(framing)
                plain.write(TestRelay.int(200))
                if (framing == 1) plain.write(0) else plain.write(0)
                if (framing == 1) {
                    plain.write(TestRelay.vector(replyBody))
                } else {
                    plain.write(TestRelay.vector(replyBody.copyOfRange(0, 1)))
                    plain.write(TestRelay.vector(replyBody.copyOfRange(1, 20_000)))
                    plain.write(TestRelay.vector(replyBody.copyOfRange(20_000, 50_000)))
                    plain.write(0)
                }
                plain.write(0)
                val bytes = plain.toByteArray()
                val chunks = bytes.asList().chunked(16384).map { it.toByteArray() } + ByteArray(0)
                TestRelay.Reply(body = seal(chunks), peer = ByteArray(32) { 5 })
            }
            relay.pieceSize = 1000
            val ohttp = transport(relay)
            val response = runBlocking { ohttp.send(request("http://gateway.test/v1/embeddings?x=1&y=%20", body = big)) }
            assertContentEquals(replyBody, response.body)
            assertContentEquals(ByteArray(32) { 5 }, response.peerSpkiSha256)
            assertEquals("/v1/embeddings?x=1&y=%20", relay.requests.single().path)
            val streamed = runBlocking {
                val r = ohttp.stream(request("http://gateway.test/v1/embeddings", body = big))
                assertEquals(200, r.status)
                val delivered = relay.piecesDelivered
                val pieces = r.body.toList()
                assertTrue(relay.piecesDelivered > delivered, "the body was read before it was asked for")
                assertTrue(pieces.size > 1)
                pieces.fold(ByteArray(0)) { a, b -> a + b }
            }
            assertContentEquals(replyBody, streamed)
            val cut = TestRelay { seen ->
                val full = ByteArrayOutputStream()
                full.write(1); full.write(TestRelay.int(200)); full.write(0); full.write(TestRelay.vector(replyBody)); full.write(0)
                val sealed = seal(full.toByteArray().asList().chunked(16384).map { it.toByteArray() } + ByteArray(0))
                TestRelay.Reply(body = sealed.copyOf(sealed.size - 1))
            }
            val received = ArrayList<ByteArray>()
            val failure = assertFailsWith<NearAIException> {
                runBlocking { transport(cut).stream(request("http://gateway.test/v1/x", body = big)).body.collect { received += it } }
            }
            assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, failure.code)
            assertTrue(received.sumOf { it.size } < replyBody.size, "the whole body was handed on before its end authenticated")
        }
    }

    @Test fun onlyTheSameOriginIsAcceptedAndNothingIsSentOtherwise() {
        val relay = TestRelay { error("no request expected") }
        val ohttp = transport(relay)
        for (url in listOf("https://gateway.test/v1/x", "http://other.test/v1/x", "http://gateway.test:8080/v1/x", "http://GATEWAY.test/v1/x", "/v1/x", "")) {
            assertCode(ErrorCode.API_INVALID_INPUT) { runBlocking { ohttp.send(request(url)) } }
        }
        assertTrue(relay.requests.isEmpty())
    }

    @Test fun headersTheRelaySeesAndDoesNotSee() {
        val relay = TestRelay { TestRelay.Reply(status = 503) }
        val headers = HttpHeaders.of(
            "authorization" to "Bearer k", "Idempotency-Key" to "completion-key", "X-Not-Forwarded" to "inner-only",
            "Content-Type" to "application/json", "Content-Language" to "en", "Connection" to "Foo, Bar", "Foo" to "first-hop-secret",
            "Bar" to "second-hop-secret", "Keep-Alive" to "1", "TE" to "trailers", "X-Signing-Algo" to "ed25519",
            "X-Model-Pub-Key" to "k", "X-Encryption-Version" to "4", "X-Encrypt-All-Fields" to "true", "X-End-To-End" to "retained",
        )
        val all = listOf(
            "Idempotency-Key", "Content-Language", "Foo", "Keep-Alive", "Host", "X-Signing-Algo", "X-Model-Pub-Key", "X-Encryption-Version",
            "X-Encrypt-All-Fields", "X-Client-Pub-Key", "X-Key-Mode",
        )
        val failure = assertCode(ErrorCode.API_HTTP_STATUS) {
            runBlocking { transport(relay, all).send(request("http://gateway.test/v1/chat/completions", headers = headers)) }
        }
        assertEquals(mapOf("status" to 503), failure.details)
        assertTrue(failure.isRetryable)
        val seen = relay.requests.single()
        assertEquals(setOf("authorization", "idempotency-key", "content-type", "incremental", "accept-encoding"), seen.outer.headers.map { it.first.lowercase() }.toSet())
        assertEquals("message/ohttp-chunked-req", seen.outer.headers["Content-Type"])
        assertEquals("completion-key", seen.outer.headers["Idempotency-Key"])
        assertEquals(
            listOf("authorization", "idempotency-key", "x-not-forwarded", "content-type", "content-language", "x-signing-algo", "x-model-pub-key", "x-encryption-version", "x-encrypt-all-fields", "x-end-to-end"),
            seen.fields.map { it.first },
        )
        assertFalse(seen.fields.any { it.second.contains("hop-secret") })
        assertEquals(1, relay.requests.size)
        assertEquals(1, relay.closed)
        for ((status, retryable) in listOf(429 to true, 500 to true, 400 to false, 401 to false, 199 to false, 300 to false, 302 to false)) {
            val r = TestRelay { TestRelay.Reply(status = status) }
            val e = assertCode(ErrorCode.API_HTTP_STATUS) { runBlocking { transport(r).send(request("http://gateway.test/v1/x")) } }
            assertEquals(retryable, e.isRetryable, "$status")
        }
    }

    @Test fun responsesThatAreNotChunkedOhttpAreRefused() {
        fun plain(relay: TestRelay) = relay.seal(listOf(byteArrayOf(1) + TestRelay.int(200) + byteArrayOf(0, 2, 'o'.code.toByte(), 'k'.code.toByte(), 0), ByteArray(0)))
        val ok = TestRelay { TestRelay.Reply(body = plain(this), contentType = "Message/OHTTP-Chunked-Res ; q=1") }
        assertContentEquals("ok".toByteArray(), runBlocking { transport(ok).send(request("http://gateway.test/v1/x")) }.body)
        val replies: List<TestRelay.() -> TestRelay.Reply> = listOf(
            { TestRelay.Reply(body = plain(this), contentType = "application/json") },
            { TestRelay.Reply(body = plain(this), contentType = null) },
            { TestRelay.Reply(body = plain(this), contentType = "message/ohttp-res") },
            { TestRelay.Reply(body = "{\"choices\":[]}".toByteArray()) },
            { TestRelay.Reply(body = ByteArray(0)) },
            { TestRelay.Reply(body = ByteArray(15)) },
            { TestRelay.Reply(body = ByteArray(16)) },
            { TestRelay.Reply(body = plain(this), headers = listOf("Content-Encoding" to "gzip")) },
            { TestRelay.Reply(body = plain(this), headers = listOf("Content-Encoding" to "br")) },
            { TestRelay.Reply(body = plain(this).also { it[0] = (it[0].toInt() xor 1).toByte() }) },
            { TestRelay.Reply(body = ByteArray(16) + TestRelay.int(16384 + 17) + ByteArray(16384 + 17)) },
            { TestRelay.Reply(body = ByteArray(16) + TestRelay.int(16) + ByteArray(16)) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(0) + TestRelay.int(200) + byteArrayOf(0, 0, 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(2) + TestRelay.int(200) + byteArrayOf(0, 0, 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(99) + byteArrayOf(0, 0, 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(600) + byteArrayOf(0, 0, 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(200) + TestRelay.vector(TestRelay.vector("a b".toByteArray()) + TestRelay.vector("v".toByteArray())) + byteArrayOf(0, 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(200) + TestRelay.vector(TestRelay.vector("a".toByteArray()) + TestRelay.vector("v\r\nx: y".toByteArray())) + byteArrayOf(0, 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(200) + TestRelay.vector(TestRelay.vector("content-length".toByteArray()) + TestRelay.vector("2, 3".toByteArray())) + byteArrayOf(2, 'o'.code.toByte(), 'k'.code.toByte(), 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(200) + TestRelay.vector(TestRelay.vector("content-length".toByteArray()) + TestRelay.vector("+2".toByteArray())) + byteArrayOf(2, 'o'.code.toByte(), 'k'.code.toByte(), 0), ByteArray(0)))) },
            { TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(204) + byteArrayOf(0, 2, 'o'.code.toByte(), 'k'.code.toByte(), 0), ByteArray(0)))) },
            { TestRelay.Reply(body = plain(this) + plain(this).copyOfRange(16, plain(this).size)) },
        )
        replies.forEachIndexed { i, reply ->
            val relay = TestRelay { reply() }
            val e = runCatching { runBlocking { transport(relay).send(request("http://gateway.test/v1/x")) } }.exceptionOrNull()
            assertEquals(ErrorCode.OHTTP_DECRYPTION_FAILED, (e as? NearAIException)?.code, "reply $i")
            assertEquals(1, relay.closed, "reply $i")
        }
    }

    @Test fun theResponseSizeLimitIsEnforcedOnTheDecryptedBody() {
        val relay = TestRelay {
            TestRelay.Reply(body = seal(listOf(byteArrayOf(1) + TestRelay.int(200) + byteArrayOf(0) + TestRelay.vector(ByteArray(100)) + byteArrayOf(0), ByteArray(0))))
        }
        assertEquals(100, runBlocking { transport(relay).send(request("http://gateway.test/v1/x", maxResponseBytes = 100)) }.body.size)
        assertCode(ErrorCode.API_BODY_TOO_LARGE) { runBlocking { transport(relay).send(request("http://gateway.test/v1/x", maxResponseBytes = 99)) } }
    }

    @Test fun aKeyThatGivesNoSharedSecretIsRefusedBeforeAnythingIsSent() {
        val relay = TestRelay { error("no request expected") }
        val lowOrder = byteArrayOf(1, 0, 32) + ByteArray(32) + byteArrayOf(0, 4, 0, 1, 0, 1)
        val ohttp = OhttpTransport.withEntropy(lowOrder, "http://gateway.test", relay, emptyList(), Entropy.system)
        assertCode(ErrorCode.OHTTP_ENCRYPTION_FAILED) { runBlocking { ohttp.send(request("http://gateway.test/v1/x")) } }
        assertTrue(relay.requests.isEmpty())
    }

    @Test fun thePinAndTheTimeoutApplyToTheRelayRequest() {
        val relay = TestRelay { TestRelay.Reply(status = 500) }
        val pin = ByteArray(32) { 3 }
        assertCode(ErrorCode.API_HTTP_STATUS) { runBlocking { transport(relay).send(request("http://gateway.test/v1/x", pin = pin)) } }
        assertContentEquals(pin, relay.requests.single().outer.pinnedSpkiSha256)
    }

    @Test fun eachRequestUsesAFreshEncapsulatedKey() {
        val relay = TestRelay { TestRelay.Reply(status = 500) }
        val ohttp = transport(relay)
        repeat(2) { assertCode(ErrorCode.API_HTTP_STATUS) { runBlocking { ohttp.send(request("http://gateway.test/v1/x")) } } }
        val (a, b) = relay.requests.map { Hex.encode(it.wire.copyOfRange(7, 39)) }
        assertTrue(a != b)
    }

    @Test fun varintBoundariesAndConnectionFields() {
        val expected = mapOf(0L to "00", 63L to "3f", 64L to "4040", 16383L to "7fff", 16384L to "80004000", (1L shl 30) - 1 to "bfffffff", 1L shl 30 to "c000000040000000", 1L shl 40 to "c000010000000000")
        for ((n, hex) in expected) assertEquals(hex, Hex.encode(BinaryHttp.varint(n)), "$n")
        val headers = HttpHeaders.of("Connection" to "Foo", "connection" to "Bar", "Foo" to "first-hop-secret", "Bar" to "second-hop-secret", "X-End-To-End" to "retained")
        val encoded = String(BinaryHttp.encodeRequest("POST", "https", "example.com", "/chat/completions", headers, ByteArray(0)).toByteArray(), Charsets.ISO_8859_1)
        assertFalse(encoded.contains("hop-secret"))
        assertTrue(encoded.contains("retained"))
        assertEquals(16384, encoded.length)
    }
}

class InferenceOverOhttpTest {
    private fun bhttp(body: ByteArray): ByteArray {
        val fields = TestRelay.vector("content-type".toByteArray()) + TestRelay.vector("application/json".toByteArray())
        val out = ByteArrayOutputStream()
        out.write(1)
        out.write(TestRelay.int(200))
        out.write(TestRelay.vector(fields))
        out.write(TestRelay.vector(body))
        out.write(0)
        return out.toByteArray()
    }

    private class Front(val cloud: TestCloud, val relay: TestRelay) : HttpTransport {
        private fun toRelay(request: TransportRequest) = java.net.URI(request.url).path == "/ohttp"
        override suspend fun send(request: TransportRequest) = if (toRelay(request)) relay.send(request) else cloud.send(request)
        override suspend fun stream(request: TransportRequest) = if (toRelay(request)) relay.stream(request) else cloud.stream(request)
    }

    private fun ohttpWorld(reply: ByteArray = """{"id":"chat-1","choices":[]}""".toByteArray(), status: Int = 200): Pair<ClientWorld, TestRelay> {
        var late: TestCloud? = null
        val relay = TestRelay { seen ->
            val cloud = late
            if (status != 200) {
                TestRelay.Reply(status = status, headers = listOf("Retry-After" to "0"), peer = cloud?.options?.spki)
            } else {
                cloud?.note("chat-1", seen.body, reply)
                val plain = bhttp(reply)
                TestRelay.Reply(body = seal(plain.asList().chunked(16384).map { it.toByteArray() } + ByteArray(0)), peer = cloud?.options?.spki)
            }
        }
        val world = ClientWorld(transport = { cloud -> Front(cloud, relay) })
        late = world.cloud
        val signer = world.cloud.options.signer
        world.cloud.options = world.cloud.options.copy(
            ohttp = OhttpAttestation(SigningAlgorithm.ED25519, signer.address, hex(relay.config), signer.sign(relay.config)),
        )
        return world to relay
    }

    @Test fun withOHTTPTheRequestGoesThroughTheRelayUnderTheVerifiedKeyConfigurationAndThePin() = runBlocking<Unit> {
        val (world, relay) = ohttpWorld()
        val client = world.client { ohttp = true }
        val reply = client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        assertTrue(reply.status == 200 && reply.text == """{"id":"chat-1","choices":[]}""")
        assertTrue(world.cloud.requests("/chat/completions").isEmpty() && relay.requests.size == 1)
        assertContentEquals(world.cloud.options.spki, relay.requests[0].outer.pinnedSpkiSha256)
        assertTrue(relay.requests[0].outer.purpose == RequestPurpose.OHTTP_RELAY && relay.requests[0].path == "/v1/chat/completions")
        assertEquals(PLAIN_REQUEST, String(relay.requests[0].body))
        assertEquals("Bearer test", relay.requests[0].outer.headers["Authorization"])
        assertEquals(SignatureKind.GATEWAY, client.verifyResponse("chat-1").signatureKind)
        client.closeAndJoin()
    }

    @Test fun withOHTTPAskedForAndNoneAttestedNothingIsSent() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json("""{"id":"chat-1"}""")))
        val client = world.client { ohttp = true }
        expectCode(ErrorCode.OHTTP_ATTESTATION_REQUIRED) { client.send(inferenceRequest()) }
        assertEquals(listOf("/v1/attestation/report"), world.cloud.requests.map { it.path })
        client.closeAndJoin()
        val (bad, relay) = ohttpWorld()
        val stranger = TestCloud.Signer(ByteArray(32) { 8 })
        bad.cloud.options = bad.cloud.options.copy(
            ohttp = OhttpAttestation(SigningAlgorithm.ED25519, bad.cloud.options.signer.address, hex(relay.config), stranger.sign(relay.config)),
        )
        val second = bad.client { ohttp = true }
        expectCode(ErrorCode.OHTTP_SIGNATURE_INVALID) { second.send(inferenceRequest()) }
        assertTrue(relay.requests.isEmpty() && bad.cloud.requests.map { it.path } == listOf("/v1/attestation/report"))
        second.closeAndJoin()
    }

    @Test fun aRelaysRefusalIsRetriedByUpstreamsRule() = runBlocking<Unit> {
        val (world, relay) = ohttpWorld(status = 503)
        val client = world.client {
            ohttp = true
            maxRetries = 2
        }
        val error = expectCode(ErrorCode.API_HTTP_STATUS) { client.send(inferenceRequest()) }
        assertTrue(error.details["status"] == 503 && relay.requests.size == 3)
        assertEquals(listOf(Duration.ZERO, Duration.ZERO), world.clock.delays)
        client.closeAndJoin()
    }
}
