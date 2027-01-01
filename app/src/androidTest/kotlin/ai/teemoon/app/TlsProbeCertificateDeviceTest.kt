package ai.teemoon.app

import ai.teemoon.confidential.OkHttpTlsProbe
import ai.teemoon.confidential.TlsAttestationVerifier
import ai.teemoon.confidential.TlsProbeResult
import ai.near.inference.testing.LocalTestServer
import ai.near.inference.testing.TestCertificate
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * protects: the check of the model node's certificate reads the one its own connection showed, on the phone's own TLS (Conscrypt): the socket's session gives it
 * (TlsProbeTwoAtOnceTest proves it on the JVM's). With none every check would end "couldn't check". Servers on the phone's loopback, their keys made by the build
 * (`pinnedSendKeys`, valid two days). Offline, seconds.
 */
@RunWith(AndroidJUnit4::class)
class TlsProbeCertificateDeviceTest {
    private fun key(name: String) = TestCertificate.load(InstrumentationRegistry.getInstrumentation().context.assets.open("pinned-send/$name.p12").use { it.readBytes() }, name)
    private val a = key("a"); private val b = key("b")
    private val probe = OkHttpTlsProbe()
    private fun hex(c: TestCertificate) = c.spkiSha256.joinToString("") { "%02x".format(it) }
    private fun shown(r: TlsProbeResult) = r.leafCertificateDer?.let(TlsAttestationVerifier::spkiSha256)
    private fun ask(url: String) = runBlocking { probe.get(url) }

    @Test fun aFreshConnectionGivesItsCertificate() = LocalTestServer(a).use { s ->
        val r = ask(s.url("/ok")); assertEquals(200, r.status); assertEquals(hex(a), shown(r))
        assertEquals("and the next one, a connection of its own", hex(a), shown(ask(s.url("/ok")))); assertEquals(2, s.connections)
    }

    /** The first try is lost, by a machine that is gone; the one after it has the certificate of the machine that answered. */
    @Test fun aRetryGivesTheCertificateOfTheConnectionThatAnswered() {
        val gone = LocalTestServer(b).use { it.url("/ok") }
        assertTrue(runCatching { ask(gone) }.isFailure)
        LocalTestServer(a, b, keepSessionTicketsAcrossKeySwitch = true).use { s ->
            assertEquals("asked again after the failure", hex(a), shown(ask(s.url("/switch-key-and-close"))))
            assertEquals("the key changed: never the one before, and no resumed session without one", hex(b), shown(ask(s.url("/ok"))))
            // a name that may lead to an address where nobody listens first: another connection inside one request
            assertEquals(hex(b), shown(ask(s.url("/ok").replace("127.0.0.1", "localhost"))))
        }
    }

    @Test fun manyAtOnceEachGiveTheirOwn() = LocalTestServer(a).use { one -> LocalTestServer(b).use { two ->
        val answers = runBlocking { (0 until 12).map { i -> async(Dispatchers.IO) { probe.get((if (i % 2 == 0) one else two).url("/ok")) } }.awaitAll() }
        assertEquals((0 until 12).map { i -> hex(if (i % 2 == 0) a else b) }, answers.map(::shown))
    } }
}
