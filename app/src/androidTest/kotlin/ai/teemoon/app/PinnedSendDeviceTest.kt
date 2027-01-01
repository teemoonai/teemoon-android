package ai.teemoon.app

import ai.teemoon.confidential.GatewayPinRefused
import ai.teemoon.confidential.NearWire
import ai.teemoon.confidential.SealRevoked
import ai.near.inference.okhttp.OkHttpTransport
import ai.near.inference.testing.LocalTestServer
import ai.near.inference.testing.TestCertificate
import ai.near.inference.testing.TransportConformance
import ai.teemoon.providers.TeemoonHttp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.seconds

/**
 * protects: "nothing was sent" when near.ai's gateway shows another key (docs/SDK_ADOPTION.md, step 8), on the phone's own TLS (Conscrypt):
 * NearWireTest proves it on the JVM's. A server on the phone's loopback with two keys, made by the build (`pinnedSendKeys`, valid two days: a
 * failed handshake everywhere means the test APK is older than that). Offline, seconds.
 */
@RunWith(AndroidJUnit4::class)
class PinnedSendDeviceTest {
    private fun key(name: String) = TestCertificate.load(InstrumentationRegistry.getInstrumentation().context.assets.open("pinned-send/$name.p12").use { it.readBytes() }, name)
    private val a = key("a"); private val b = key("b")
    private val pinA = a.spkiSha256.joinToString("") { "%02x".format(it) }
    private val wire = NearWire.over(TeemoonHttp.builder().build(), TestCertificate.trustRoots(a, b))
    private var n = 0
    private fun post(url: String, lastWord: () -> Unit = {}): Pair<Int, String> = runBlocking {
        val r = wire.post(url, mapOf("X-Client-Pub-Key" to "k${n++}", "Authorization" to "Bearer secret"), "sealed".toByteArray(), pinA, 10.seconds, lastWord)
        r.status to r.body.toList().joinToString("") { String(it) }
    }

    @Test fun aMessageGoesToThePinnedKeyAndNoByteToAnother() {
        LocalTestServer(a).use { s -> assertEquals(200 to "ok", post(s.url("/ok"))); assertEquals(1, s.requests.size) }
        LocalTestServer(b).use { s ->
            assertTrue(runCatching { post(s.url("/ok")) }.exceptionOrNull() is GatewayPinRefused)
            assertEquals(0L, s.applicationBytes)
        }
    }

    /** near.ai renews its certificate between two messages, its session tickets kept: the next connection is checked again, not resumed. */
    @Test fun aRenewedKeyIsRefusedOnTheNextConnection() = LocalTestServer(a, b, keepSessionTicketsAcrossKeySwitch = true).use { s ->
        assertEquals(200, post(s.url("/switch-key-and-close")).first)
        val before = s.applicationBytes
        assertTrue(runCatching { post(s.url("/ok")) }.exceptionOrNull() is GatewayPinRefused)
        assertEquals(before, s.applicationBytes)
    }

    @Test fun aStopOnTheConnectionSendsNoByteAndNoRedirectIsFollowed() = LocalTestServer(a).use { s ->
        val stop = SealRevoked("stopped", afterARequest = false)
        assertSame(stop, runCatching { post(s.url("/ok")) { throw stop } }.exceptionOrNull())
        assertEquals(0L, s.applicationBytes)
        for (code in listOf(301, 302, 303, 307, 308)) assertEquals(code, post(s.url("/redirect/$code")).first)
        assertEquals("no follow-up", 5, s.requests.size)
    }

    /** The SDK's own contract for the transport, every case, as its JVM suite runs it. */
    @Test fun theTransportKeepsItsContractOnThisPhone() {
        val results = TransportConformance.run(a, b, key("c")) { roots -> if (roots.isEmpty()) OkHttpTransport() else OkHttpTransport(OkHttpClient(), TestCertificate.trustRoots(*roots.toTypedArray())) }
        results.forEach { println("conformance (okhttp): $it") }
        assertEquals(TransportConformance.CASES, results.map { it.case })
        assertTrue(results.filter { !it.passed && !it.skipped }.joinToString("\n"), results.none { !it.passed && !it.skipped })
    }
}
