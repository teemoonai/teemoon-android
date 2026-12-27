package ai.teemoon.nearai

import ai.teemoon.nearai.testing.LocalTestServer
import ai.teemoon.nearai.testing.TestCertificate
import ai.teemoon.nearai.testing.TransportConformance
import java.net.CacheRequest
import java.net.CacheResponse
import java.net.CookieHandler
import java.net.CookieManager
import java.net.ResponseCache
import java.net.URI
import java.net.URLConnection
import java.nio.file.Files
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue

class HttpTransportTypesTest {
    @Test fun headersKeepOrderAndMatchNamesCaseInsensitively() {
        val h = HttpHeaders.of("Retry-After" to "1", "X-A" to "1", "x-a" to "2")
        assertEquals("1", h["retry-after"])
        assertEquals("1", h["X-A"])
        assertEquals(listOf("1", "2"), h.values("X-a"))
        assertNull(h["missing"])
        assertEquals(listOf("Retry-After" to "1", "X-A" to "3"), h.with("X-A", "3").toList())
        assertEquals(listOf("Retry-After" to "1"), h.without("x-A").toList())
        assertEquals(4, h.adding("X-A", "4").size)
        assertEquals(HttpHeaders.of("A" to "1"), HttpHeaders.of("A" to "1"))
    }

    @Test fun requestCopiesItsBytesAndValidatesThePin() {
        val body = byteArrayOf(1)
        val pin = ByteArray(32) { 7 }
        val r = TransportRequest("POST", "https://x", body = body, pinnedSpkiSha256 = pin, purpose = RequestPurpose.INFERENCE)
        body[0] = 9
        pin[0] = 9
        r.body!![0] = 8
        assertContentEquals(byteArrayOf(1), r.body)
        assertContentEquals(ByteArray(32) { 7 }, r.pinnedSpkiSha256)
        assertFailsWith<IllegalArgumentException> { TransportRequest("GET", "https://x", pinnedSpkiSha256 = ByteArray(31), purpose = RequestPurpose.ATTESTATION) }
        assertFailsWith<IllegalArgumentException> { TransportRequest("GET", "https://x", maxResponseBytes = -1, purpose = RequestPurpose.ATTESTATION) }
    }

    @Test fun requestDefaultsAndCopy() {
        val r = TransportRequest("GET", "https://x", purpose = RequestPurpose.AMD_KDS)
        assertEquals(30.seconds, r.timeout)
        assertEquals(16 shl 20, r.maxResponseBytes)
        assertNull(r.pinnedSpkiSha256)
        assertNull(r.body)
        val pinned = r.copy(pinnedSpkiSha256 = ByteArray(32))
        assertContentEquals(ByteArray(32), pinned.pinnedSpkiSha256)
        assertNull(pinned.copy(pinnedSpkiSha256 = null).pinnedSpkiSha256)
        assertEquals("https://y", r.copy(url = "https://y").url)
        assertEquals(RequestPurpose.AMD_KDS, r.copy().purpose)
    }

    @Test fun responseCopiesItsBytes() {
        val body = byteArrayOf(1, 2)
        val r = TransportResponse(200, HttpHeaders(), body, ByteArray(32) { 1 })
        body[0] = 0
        r.body[1] = 0
        assertContentEquals(byteArrayOf(1, 2), r.body)
        assertContentEquals(ByteArray(32) { 1 }, r.peerSpkiSha256)
    }

    @Test fun purposesHaveTheDesignsNames() {
        assertEquals(
            listOf("attestation", "signature", "inference", "ohttpRelay", "intelPCS", "amdKDS", "nvidiaNRAS", "goldenMeasurements", "provenance"),
            RequestPurpose.values().map { it.wireName },
        )
    }
}

class SdkEnvironmentTest {
    @Test fun defaultIsBuiltOnEachAccessFromTheDesignsParts() {
        val a = SdkEnvironment.default
        val b = SdkEnvironment.default
        assertNotSame(a, b)
        assertTrue(a.transport is UrlConnectionTransport)
        assertTrue(a.clock is SystemClock)
        assertSame(VerifiedCaches.shared, a.caches)
        assertEquals(ai.teemoon.nearai.verifier.VerifierLimits.MOBILE, a.verifierLimits)
        assertEquals(null, a.verifierEngine)
    }

    @Test fun timeoutsAreTheDesignsTable() {
        val t = SdkTimeouts()
        assertEquals(30.seconds, t.attestation)
        assertEquals(60.seconds, t.session)
        assertEquals(15.seconds, t.amdKds)
        assertEquals(15.seconds, t.intelPcs)
        assertEquals(20.seconds, t.nvidia)
        assertEquals(20.seconds, t.goldenMeasurements)
    }

    @Test fun hostListIsTheDesignsAndTheReadmesList() {
        assertEquals(
            listOf("cloud-api.near.ai", "kdsintf.amd.com", "api.trustedservices.intel.com", "certificates.trustedservices.intel.com",
                "nras.attestation.nvidia.com", "github.com", "raw.githubusercontent.com", "api.github.com"),
            NearAIHosts.hostNames(),
        )
        val guide = TestFiles.file("kotlin/docs/verification-guide.md").readText()
        for (host in NearAIHosts.hostNames()) assertTrue(guide.contains("`$host`"), "the guide does not list $host")
    }

    @Test fun systemClockMonotonicNeverGoesBack() {
        val c = SystemClock()
        val a = c.monotonicNanos()
        val b = c.monotonicNanos()
        assertTrue(b >= a)
        assertTrue(kotlin.math.abs(c.now().toEpochMilli() - System.currentTimeMillis()) < 5000)
    }
}

object CountsSleep {
    @JvmStatic fun elapsedRealtimeNanos(): Long = Long.MAX_VALUE - 7
}

object CannotBeRead {
    @JvmStatic fun elapsedRealtimeNanos(): Long = throw IllegalStateException("Method elapsedRealtimeNanos in android.os.SystemClock not mocked")
}

@OptIn(SdkClockApi::class)
class SdkClockTest {
    @Test fun onAndroidTheMonotonicClockCountsSleep() {
        var asked: String? = null
        val source = MonotonicSource.choose("Android Runtime") { asked = it; CountsSleep::class.java }
        assertEquals("android.os.SystemClock", asked)
        assertEquals(Long.MAX_VALUE - 7, source())
        assertEquals(Long.MAX_VALUE - 7, SystemClock(source).monotonicNanos())
    }

    @Test fun elsewhereAndWhereAndroidsClockCannotBeReadItIsTheJvmsOwn() {
        fun isNanoTime(source: () -> Long): Boolean {
            val before = System.nanoTime()
            val read = source()
            return read >= before && read <= System.nanoTime()
        }
        assertTrue(isNanoTime(MonotonicSource.choose("OpenJDK Runtime Environment") { CountsSleep::class.java }))
        assertTrue(isNanoTime(MonotonicSource.choose(null) { CountsSleep::class.java }))
        assertTrue(isNanoTime(MonotonicSource.choose("Android Runtime") { throw ClassNotFoundException(it) }))
        assertTrue(isNanoTime(MonotonicSource.choose("Android Runtime") { CannotBeRead::class.java }))
        assertTrue(isNanoTime(MonotonicSource.choose("Android Runtime") { String::class.java }))
        assertTrue(isNanoTime(MonotonicSource.device))
        assertTrue(isNanoTime { SdkClock.system.monotonicNanos() })
    }
}

class UrlConnectionTransportTest {
    private val work = Files.createTempDirectory("conformance").toFile()

    private fun transportFor(roots: List<TestCertificate>) =
        if (roots.isEmpty()) UrlConnectionTransport() else UrlConnectionTransport(TestCertificate.trustRoots(*roots.toTypedArray()))

    @Test fun passesTransportConformance() {
        val results = TransportConformance.run(work) { transportFor(it) }
        results.forEach { println("conformance: $it") }
        assertEquals(TransportConformance.CASES, results.map { it.case })
        assertAllPassedOrSkippedByName(results)
    }

    private fun assertAllPassedOrSkippedByName(results: List<TransportConformance.Result>) {
        assertTrue(results.none { !it.passed && !it.skipped }, results.filter { !it.passed && !it.skipped }.joinToString("\n"))
        assumeTrue(results.none { it.skipped }, results.filter { it.skipped }.joinToString("\n"))
    }

    @Test fun passesTransportConformanceWithLoadedKeys() {
        val made = listOf("la" to "dns:localhost,ip:127.0.0.1", "lb" to "dns:localhost,ip:127.0.0.1", "lc" to "dns:example.invalid")
            .map { (name, san) -> TestCertificate.generate(work, name, san); TestCertificate.load(java.io.File(work, "$name.p12").readBytes(), name) }
        val results = TransportConformance.run(made[0], made[1], made[2]) { transportFor(it) }
        assertAllPassedOrSkippedByName(results)
    }

    @Test fun aHeaderFieldThatIsNoTokenNeverLeaves() = runBlocking<Unit> {
        LocalTestServer().use { s ->
            val bad = listOf("Authorization " to "Bearer s", "X-Api-Key\r\nFoo" to "v", "" to "v", "X-Ok" to "a\r\nInjected: b", "X-Ok" to "a\u0000b", "X:Y" to "v")
            for ((name, value) in bad) {
                val request = TransportRequest("GET", s.url("/ok"), HttpHeaders(listOf(name to value)), purpose = RequestPurpose.INFERENCE)
                for (streaming in listOf(false, true)) {
                    val error = kotlin.test.assertFailsWith<NearAIException>(name) { if (streaming) UrlConnectionTransport().stream(request) else UrlConnectionTransport().send(request) }
                    assertTrue(error.code == ErrorCode.API_INVALID_INPUT && error.details["field"] == "headers", "$name: $error ${error.details}")
                }
            }
            assertEquals(0, s.connections, "a request with such a field connected")
        }
    }

    @Test fun pinIsCheckedOnAReusedKeepAliveConnection() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "ra")
        val b = TestCertificate.generate(work, "rb")
        LocalTestServer(a).use { s ->
            val t = transportFor(listOf(a, b))
            fun get(pin: ByteArray?) = TransportRequest("GET", s.url("/ok"), pinnedSpkiSha256 = pin, purpose = RequestPurpose.INFERENCE)
            t.send(get(a.spkiSha256))
            assertTrue(t.send(get(a.spkiSha256)).peerSpkiSha256!!.contentEquals(a.spkiSha256))
            assertEquals(1, s.connections, "the second request did not reuse the connection, so this test proves nothing")
            val bytes = s.applicationBytes
            assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, assertFailsWith<NearAIException> { t.send(get(b.spkiSha256)) }.code)
            Thread.sleep(150)
            assertEquals(2, s.requests.size, "the refused request reached the server")
            assertEquals(bytes, s.applicationBytes, "the refused request wrote bytes")
            assertEquals(200, t.send(get(a.spkiSha256)).status)
            assertEquals(3, s.requests.size)
        }
    }

    @Test fun keepAliveConnectionsAreNotSharedAcrossPins() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "ka")
        LocalTestServer(a).use { s ->
            val t = transportFor(listOf(a))
            fun get(pin: ByteArray?) = TransportRequest("GET", s.url("/ok"), pinnedSpkiSha256 = pin, purpose = RequestPurpose.INFERENCE)
            t.send(get(null))
            t.send(get(null))
            assertEquals(1, s.connections)
            t.send(get(a.spkiSha256))
            assertEquals(2, s.connections, "a pinned request reused a connection made without its pin")
        }
    }

    @Test fun pinnedGetIsNotResentToAnotherKeyWhenTheKeepAliveConnectionDies() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "da")
        val b = TestCertificate.generate(work, "db")
        LocalTestServer(a, nextCertificate = b).use { s ->
            val t = transportFor(listOf(a, b))
            fun get(path: String) = TransportRequest("GET", s.url(path), HttpHeaders.of("Authorization" to "Bearer test-only"),
                pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE)
            t.send(get("/switch-key"))
            val e = assertFailsWith<NearAIException> { t.send(get("/die-on-reuse")) }
            assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, e.code)
            Thread.sleep(150)
            assertTrue(s.connections >= 2, "the JDK did not reconnect, so this test proves nothing")
            val toB = s.connectionRecords.filter { it.spkiSha256!!.contentEquals(b.spkiSha256) }
            assertTrue(toB.isNotEmpty() && toB.all { it.applicationBytes == 0L }, "key B received bytes")
            assertTrue(s.requests.none { it.connection in toB.map { c -> c.index } })
        }
    }

    @Test fun pinIsCheckedWhenTheServerOffersToResumeASessionMadeUnderAnotherKey() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "ta")
        val b = TestCertificate.generate(work, "tb")
        LocalTestServer(a, nextCertificate = b, keepSessionTicketsAcrossKeySwitch = true).use { s ->
            val t = transportFor(listOf(a, b))
            fun get(path: String) = TransportRequest("GET", s.url(path), HttpHeaders.of("Authorization" to "Bearer test-only"),
                pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE)
            t.send(get("/switch-key"))
            val e = assertFailsWith<NearAIException> { t.send(get("/die-on-reuse")) }
            assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, e.code)
            Thread.sleep(150)
            assertTrue(s.connections >= 2, "the JDK did not reconnect, so this test proves nothing")
            val toB = s.connectionRecords.filter { it.spkiSha256!!.contentEquals(b.spkiSha256) }
            assertTrue(toB.isNotEmpty() && toB.all { it.applicationBytes == 0L }, "a connection after the key switch received bytes")
        }
    }

    @Test fun reportedPeerIsTheConnectionThatCarriedTheRequest() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "pa")
        val b = TestCertificate.generate(work, "pb")
        LocalTestServer(a, nextCertificate = b).use { s ->
            val t = transportFor(listOf(a, b))
            fun get(path: String) = TransportRequest("GET", s.url(path), purpose = RequestPurpose.INFERENCE)
            assertTrue(t.send(get("/switch-key")).peerSpkiSha256!!.contentEquals(a.spkiSha256))
            val response = t.send(get("/die-on-reuse"))
            assertEquals(2, s.connections, "the JDK did not reconnect, so this test proves nothing")
            assertTrue(response.peerSpkiSha256!!.contentEquals(b.spkiSha256), "the peer of the dead connection was reported")
        }
    }

    @Test fun refusesToRunWithAProcessWideResponseCache() = runBlocking<Unit> {
        val previous = ResponseCache.getDefault()
        ResponseCache.setDefault(object : ResponseCache() {
            override fun get(uri: URI?, rqstMethod: String?, rqstHeaders: MutableMap<String, MutableList<String>>?): CacheResponse? = null
            override fun put(uri: URI?, conn: URLConnection?): CacheRequest? = null
        })
        try {
            val e = assertFailsWith<NearAIException> {
                UrlConnectionTransport().send(TransportRequest("GET", "https://127.0.0.1:1/", purpose = RequestPurpose.ATTESTATION))
            }
            assertEquals(ErrorCode.API_TRANSPORT_FAILED, e.code)
            assertEquals("response_cache_installed", e.details["reason"])
        } finally {
            ResponseCache.setDefault(previous)
        }
    }

    @Test fun processWideTlsDefaultsDoNotLeakIn() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "wa")
        val previousFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        val previousVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        HttpsURLConnection.setDefaultSSLSocketFactory(TestCertificate.trusting(a))
        HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> true }
        try {
            LocalTestServer(a).use { s ->
                assertFailsWith<Exception> { UrlConnectionTransport().send(TransportRequest("GET", s.url("/ok"), purpose = RequestPurpose.ATTESTATION)) }
            }
            val wrongName = TestCertificate.generate(work, "wn", "dns:example.invalid")
            LocalTestServer(wrongName).use { s ->
                assertFailsWith<Exception> {
                    transportFor(listOf(wrongName)).send(TransportRequest("GET", s.url("/ok"), purpose = RequestPurpose.ATTESTATION))
                }
                Thread.sleep(150)
                assertEquals(0L, s.applicationBytes)
            }
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previousFactory)
            HttpsURLConnection.setDefaultHostnameVerifier(previousVerifier)
        }
    }

    @Test fun aTrustFailureIsTransportFailedWithReasonTls() = runBlocking<Unit> {
        val untrusted = TestCertificate.generate(work, "ua")
        val other = TestCertificate.generate(work, "ub")
        LocalTestServer(untrusted).use { s ->
            val e = assertFailsWith<NearAIException> {
                transportFor(listOf(other)).send(TransportRequest("GET", s.url("/ok"), purpose = RequestPurpose.ATTESTATION))
            }
            assertEquals(ErrorCode.API_TRANSPORT_FAILED, e.code)
            assertEquals("tls", e.details["reason"])
        }
        val wrongName = TestCertificate.generate(work, "uw", "dns:example.invalid")
        LocalTestServer(wrongName).use { s ->
            val e = assertFailsWith<NearAIException> {
                transportFor(listOf(wrongName)).send(TransportRequest("GET", s.url("/ok"), purpose = RequestPurpose.ATTESTATION))
            }
            assertEquals(ErrorCode.API_TRANSPORT_FAILED, e.code)
            assertEquals("tls", e.details["reason"])
        }
    }

    @Test fun streamsABoundedBody() = runBlocking<Unit> {
        val cert = TestCertificate.generate(work, "s")
        LocalTestServer(cert).use { s ->
            val t = transportFor(listOf(cert))
            val response = t.stream(TransportRequest("GET", s.url("/big?n=40000"), purpose = RequestPurpose.INFERENCE))
            assertEquals(200, response.status)
            assertEquals(40000, response.body.fold(0) { n, chunk -> n + chunk.size })
            val small = t.stream(TransportRequest("GET", s.url("/big?n=40000"), maxResponseBytes = 1000, purpose = RequestPurpose.INFERENCE))
            assertEquals(ErrorCode.API_BODY_TOO_LARGE, assertFailsWith<NearAIException> { small.body.fold(0) { n, c -> n + c.size } }.code)
            assertTrue(response.peerSpkiSha256!!.contentEquals(cert.spkiSha256))
        }
    }

    @Test fun closingAnUnreadStreamClosesTheConnection() = runBlocking<Unit> {
        val cert = TestCertificate.generate(work, "c")
        LocalTestServer(cert).use { s ->
            val response = transportFor(listOf(cert)).stream(TransportRequest("GET", s.url("/head-then-hang"), purpose = RequestPurpose.INFERENCE))
            assertEquals(200, response.status)
            response.close()
            response.close()
            assertTrue(s.awaitHangClosed(5), "the connection stayed open after close()")
        }
    }

    @Test fun refusesToRunWithAProcessWideCookieHandler() = runBlocking<Unit> {
        val previous = CookieHandler.getDefault()
        CookieHandler.setDefault(CookieManager())
        try {
            val e = assertFailsWith<NearAIException> {
                UrlConnectionTransport().send(TransportRequest("GET", "https://127.0.0.1:1/", purpose = RequestPurpose.ATTESTATION))
            }
            assertEquals(ErrorCode.API_TRANSPORT_FAILED, e.code)
            assertEquals("cookie_handler_installed", e.details["reason"])
        } finally {
            CookieHandler.setDefault(previous)
        }
    }

    @Test fun refusesOtherSchemes() = runBlocking<Unit> {
        for (url in listOf("ftp://example.com/x", "file:///etc/passwd", "not a url")) {
            val e = assertFailsWith<NearAIException> { UrlConnectionTransport().send(TransportRequest("GET", url, purpose = RequestPurpose.ATTESTATION)) }
            assertEquals(ErrorCode.API_INVALID_INPUT, e.code)
        }
    }

    @Test fun aHandshakeThatNeverEndsRunsOutTheConnectLimitNotTheRequestsTimeout() = runBlocking<Unit> {
        assertEquals(15.seconds, UrlConnectionTransport().connectLimit, "the shipped limit")
        for (drip in listOf(false, true)) StalledTlsServer(drip).use { s ->
            val t = UrlConnectionTransport().apply { connectLimit = 700.milliseconds }
            for (streaming in listOf(false, true)) {
                val request = TransportRequest("POST", s.url, HttpHeaders.of("Authorization" to "Bearer sk-secret"), "the prompt".toByteArray(),
                    timeout = 60.seconds, purpose = RequestPurpose.INFERENCE)
                val started = System.nanoTime()
                val e = assertFailsWith<NearAIException>("drip $drip") { if (streaming) t.stream(request) else t.send(request) }
                val millis = (System.nanoTime() - started) / 1_000_000
                assertTrue(millis in 600..20_000, "drip $drip: ended after $millis ms")
                assertEquals(ErrorCode.API_TRANSPORT_FAILED, e.code)
                assertEquals("connect_timeout", e.details["reason"])
                assertTrue(e.isRetryable)
                assertTrue(generateSequence<Throwable>(e) { it.cause }.none { "sk-secret" in it.toString() || "the prompt" in it.toString() })
            }
            assertTrue(s.awaitClientLeft(), "the connection stayed open")
            assertTrue(s.recordTypes().let { it.isNotEmpty() && 23 !in it }, "${s.recordTypes()}")
        }
    }

    @Test fun aShorterTimeoutBoundsTheConnectionToo() = runBlocking<Unit> {
        StalledTlsServer(drip = true).use { s ->
            val e = assertFailsWith<NearAIException> { UrlConnectionTransport().send(TransportRequest("GET", s.url, timeout = 500.milliseconds, purpose = RequestPurpose.ATTESTATION)) }
            assertEquals("connect_timeout", e.details["reason"])
        }
    }

    @Test fun anAnswerMayTakeLongerThanTheConnectLimit() = runBlocking<Unit> {
        val a = TestCertificate.generate(work, "slow")
        LocalTestServer(a).use { s ->
            val t = transportFor(listOf(a)).apply { connectLimit = 900.milliseconds }
            t.send(TransportRequest("GET", s.url("/ok"), pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE))
            val slow = TransportRequest("GET", s.url("/hang"), timeout = 2500.milliseconds, pinnedSpkiSha256 = a.spkiSha256, purpose = RequestPurpose.INFERENCE)
            val e = assertFailsWith<Exception> { t.send(slow) }
            assertTrue(e !is NearAIException, "the wait for an answer was ended by the connect limit: $e")
            assertEquals(2, s.requests.size)
        }
    }

    @Test fun cancellingDuringTheHandshakeClosesTheConnection() = runBlocking<Unit> {
        StalledTlsServer(drip = false).use { s ->
            val call = launch(Dispatchers.Default) { UrlConnectionTransport().send(TransportRequest("GET", s.url, timeout = 60.seconds, purpose = RequestPurpose.ATTESTATION)) }
            val deadline = System.nanoTime() + 10_000_000_000
            while (s.recordTypes().isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            val started = System.nanoTime()
            call.cancelAndJoin()
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "the cancelled call went on")
            assertTrue(s.awaitClientLeft(), "the connection stayed open")
        }
    }
}

internal class StalledTlsServer(private val drip: Boolean) : AutoCloseable {
    private val listener = java.net.ServerSocket(0, 50, java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val received = java.io.ByteArrayOutputStream()
    private val clientLeft = java.util.concurrent.CountDownLatch(1)
    val url: String get() = "https://127.0.0.1:${listener.localPort}/ok"

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { listener.accept() } catch (e: java.io.IOException) { break }
                if (drip) thread(isDaemon = true) {
                    try {
                        client.getOutputStream().apply { write(byteArrayOf(0x16, 3, 3, 0x40, 0)); flush() }
                        while (true) { Thread.sleep(50); client.getOutputStream().apply { write(2); flush() } }
                    } catch (e: java.io.IOException) { }
                }
                thread(isDaemon = true) {
                    try {
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = client.getInputStream().read(buffer)
                            if (n < 0) break
                            synchronized(received) { received.write(buffer, 0, n) }
                        }
                    } catch (e: java.io.IOException) { }
                    clientLeft.countDown()
                }
            }
        }
    }

    fun awaitClientLeft(): Boolean = clientLeft.await(10, java.util.concurrent.TimeUnit.SECONDS)

    fun recordTypes(): List<Int> {
        val bytes = synchronized(received) { received.toByteArray() }
        val types = mutableListOf<Int>()
        var at = 0
        while (at + 5 <= bytes.size) {
            types += bytes[at].toInt()
            at += 5 + ((bytes[at + 3].toInt() and 255) shl 8) + (bytes[at + 4].toInt() and 255)
        }
        return types
    }

    override fun close() = listener.close()
}
