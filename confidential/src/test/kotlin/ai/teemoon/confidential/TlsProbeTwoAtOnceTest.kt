// protects: "each check reads the certificate of its own connection", also while another check is still running (the emulator run of 2026-12-24): the one
// OkHttpTlsProbe the app shares kept the last handshake's certificate in a field, whichever check's handshake that was.
package ai.teemoon.confidential

import ai.teemoon.nearai.testing.LocalTestServer
import ai.teemoon.nearai.testing.TestCertificate
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class TlsProbeTwoAtOnceTest {
    companion object {
        private val dir = Files.createTempDirectory("two-probes").toFile()
        private val one = TestCertificate.generate(dir, "one", "ip:127.0.0.1")
        private val two = TestCertificate.generate(dir, "two", "ip:127.0.0.1")
        @AfterClass @JvmStatic fun clean() { dir.deleteRecursively() }
    }

    /** Presents [certificate] and answers [body]; with [until], only once that is over, its handshake long done. */
    private class Server(certificate: TestCertificate, body: String = "{}", until: CountDownLatch? = null) : AutoCloseable {
        val asked = CountDownLatch(1)
        private val http = HttpsServer.create(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 0).apply {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(certificate.keyStore, "test-only".toCharArray()) }
            httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) })
            executor = Executors.newCachedThreadPool()
            createContext("/") { x -> asked.countDown(); until?.await(20, TimeUnit.SECONDS); val b = body.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b); x.close() }
            start()
        }
        val url = "https://127.0.0.1:${http.address.port}/v1"
        override fun close() = http.stop(0)
    }

    private val shared = OkHttpTlsProbe()
    private fun key(r: TlsProbeResult) = r.leafCertificateDer?.let(TlsAttestationVerifier::spkiSha256)

    /** [slow]'s answer while [quick] is asked and answered on the same probe, between [slow]'s handshake and its answer. */
    private fun <T> during(slow: Server, quick: Server, over: CountDownLatch, ask: suspend (String) -> T): Pair<T, T> = runBlocking {
        val first = async(Dispatchers.IO) { ask(slow.url) }
        withContext(Dispatchers.IO) { slow.asked.await(20, TimeUnit.SECONDS) }
        val second = ask(quick.url); over.countDown()
        first.await() to second
    }

    @Test fun twoChecksAtOnceEachReadTheirOwnCertificate() {
        val over = CountDownLatch(1)
        Server(one, until = over).use { slow -> Server(two).use { quick ->
            val (first, second) = during(slow, quick, over) { shared.get(it) }
            assertEquals("the slow one's own", one.spkiSha256.toHex(), key(first)); assertEquals("and the quick one's", two.spkiSha256.toHex(), key(second))
        } }
    }

    /** The other way round: a machine whose report names another's certificate is refused, also while a check of that other one runs. */
    @Test fun aWrongCertificateIsRefusedWhileAGoodOneIsInFlight() {
        fun report(of: TestCertificate) = """{"intel_quote":"00","signing_address":"0x${"11".repeat(20)}","signing_algo":"ecdsa","tls_cert_fingerprint":"${of.spkiSha256.toHex()}"}"""
        val over = CountDownLatch(1)
        // `one` answers with a report that names `two`'s certificate
        Server(one, report(two), over).use { wrong -> Server(two, report(two)).use { good ->
            val verifier = TlsAttestationVerifier(shared, quotes = TdxQuoteCheck { _, _ -> error("not asked: the certificate decides") }, snp = { null })
            val (refused, other) = during(wrong, good, over) { verifier.check(it) }
            assertEquals(TlsProbeOutcome.LiveCertDiffers, refused.outcome); assertEquals(one.spkiSha256.toHex(), refused.liveSPKI)
            assertEquals("the good one's certificate is its report's: its quote is what comes next", TlsProbeOutcome.QuoteUnparseable, other.outcome)
        } }
    }

    /** A machine that changes its key between two checks, whether or not it closes the connection: each answer has the certificate it came under. */
    @Test fun theNextCheckReadsTheNextCertificate() {
        for (path in listOf("/switch-key", "/switch-key-and-close")) LocalTestServer(one, two, keepSessionTicketsAcrossKeySwitch = true).use { s ->
            val before = runBlocking { shared.get(s.url(path)) }; val after = runBlocking { shared.get(s.url("/ok")) }
            assertArrayEquals("$path, $path", one.spkiSha256, key(before)!!.hexToBytes()); assertArrayEquals(path, two.spkiSha256, key(after)!!.hexToBytes())
            assertEquals("a connection of its own each", 2, s.connections)
        }
    }

    /** A check that is stopped, by a switch of the model, ends its own request at once. */
    @Test fun aStoppedCheckEndsItsRequest() = LocalTestServer(one).use { s ->
        runBlocking {
            val check = launch(Dispatchers.IO) { shared.get(s.url("/hang")) }
            while (s.requests.isEmpty()) delay(5)
            check.cancel(); check.join()
        }
        assertEquals(true, s.awaitHangClosed(5))
    }

    /** No certificate is never a pass. */
    @Test fun anAnswerWithNoCertificateIsNotVerified() {
        assertEquals(TlsProbeOutcome.NoCertCaptured, TlsAttestationVerifier.readResponse("{}".toByteArray(), null, "00").outcome)
        assertEquals(true, TlsProbeOutcome.NoCertCaptured.verification.isUnverified)
        LocalTestServer().use { s -> assertEquals("plain http", null, runBlocking { runCatching { shared.get(s.url("/ok")) }.getOrNull()?.leafCertificateDer }) }
    }
}
