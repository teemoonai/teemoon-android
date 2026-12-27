package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Exchange
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.test.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking

class PinnedTransportTest {
    private val keyA = ByteArray(32) { 0xa }
    private val keyB = ByteArray(32) { 0xb }
    private val url = "https://cloud-api.near.ai/v1/chat/completions"
    private fun request(u: String = url) = TransportRequest("POST", u, body = "{}".toByteArray(), purpose = RequestPurpose.INFERENCE)

    @Test fun setsThePinOnEveryRequest() = runBlocking<Unit> {
        val base = FixtureTransport(listOf(Exchange("POST", url, Reply.Response(200), Reply.Response(200))), keyA)
        val pinned = PinnedTransport(base, keyA)
        assertEquals(200, pinned.send(request()).status)
        assertEquals(200, pinned.stream(request()).status)
        assertTrue(base.requests.all { it.pinnedSpkiSha256!!.contentEquals(keyA) })
    }

    @Test fun aDifferentServerKeyIsRefusedBeforeAnyByteIsWritten() = runBlocking<Unit> {
        val base = FixtureTransport(listOf(Exchange("POST", url, Reply.Response(200))), keyB)
        val e = assertFailsWith<NearAIException> { PinnedTransport(base, keyA).send(request()) }
        assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, e.code)
        assertEquals(0, base.requests.size)
        assertEquals(1, base.refused.size)
    }

    @Test fun aBaseThatIgnoresThePinStillFailsClosed() = runBlocking<Unit> {
        for (peer in listOf(keyB, null)) {
            val lying = object : HttpTransport {
                override suspend fun send(request: TransportRequest) = TransportResponse(200, HttpHeaders(), ByteArray(0), peer)
                override suspend fun stream(request: TransportRequest) = TransportStreamingResponse(200, HttpHeaders(), emptyFlow(), peer)
            }
            assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, assertFailsWith<NearAIException> { PinnedTransport(lying, keyA).send(request()) }.code)
            assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, assertFailsWith<NearAIException> { PinnedTransport(lying, keyA).stream(request()) }.code)
        }
    }

    @Test fun plainHttpWithAPinIsInvalidInput() = runBlocking<Unit> {
        val base = FixtureTransport(emptyList(), keyA)
        val e = assertFailsWith<NearAIException> { PinnedTransport(base, keyA).send(request("http://cloud-api.near.ai/v1/x")) }
        assertEquals(ErrorCode.API_INVALID_INPUT, e.code)
        assertEquals(0, base.requests.size + base.unexpected.size)
    }

    @Test fun thePinIsAlsoTakenAsTheFingerprintVerificationReturns() = runBlocking<Unit> {
        val key = ByteArray(32) { (it * 7 + 3).toByte() }
        val hex = Hex.encode(key)
        for (fingerprint in listOf(hex, hex.uppercase(), "0x$hex")) {
            val base = FixtureTransport(listOf(Exchange("POST", url, Reply.Response(200))), key)
            assertEquals(200, PinnedTransport(base, fingerprint).send(request()).status)
            assertContentEquals(key, base.requests.single().pinnedSpkiSha256)
        }
        val other = FixtureTransport(listOf(Exchange("POST", url, Reply.Response(200))), keyB)
        val e = assertFailsWith<NearAIException> { PinnedTransport(other, hex).send(request()) }
        assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, e.code)
    }

    @Test fun aFingerprintThatIsNotOneThrowsAndNeverMeansNoPin() {
        val hex = "0a".repeat(32)
        for (bad in listOf("", " ", "0x", "none", hex.dropLast(1), hex.dropLast(2), hex + "0a", " $hex", hex + "\n", "0x0x$hex", "0g".repeat(32), "\uFF10a".repeat(32))) {
            val e = assertFailsWith<NearAIException>(bad) { PinnedTransport(FixtureTransport(emptyList()), bad) }
            assertEquals(ErrorCode.INPUT_INVALID, e.code, bad)
            assertEquals("spkiFingerprint", e.details["field"], bad)
        }
    }

    @Test fun pinMustBe32BytesAndIsCopied() {
        val short = assertFailsWith<NearAIException> { PinnedTransport(FixtureTransport(emptyList()), ByteArray(20)) }
        assertTrue(short.code == ErrorCode.API_INVALID_INPUT && short.details["field"] == "spkiSha256", "$short ${short.details}")
        val pin = keyA.copyOf()
        val base = FixtureTransport(listOf(Exchange("POST", url, Reply.Response(200))), keyA)
        val t = PinnedTransport(base, pin)
        pin[0] = 0
        runBlocking { t.send(request()) }
        assertContentEquals(keyA, base.requests.single().pinnedSpkiSha256)
    }
}

class SpkiTest {
    private fun certificate(path: String): X509Certificate =
        TestFiles.file(path).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }

    @Test fun ecCertificate() {
        val vcek = certificate("verifier-fixtures/rs/src/dstack/fixtures/turin-vcek.pem")
        assertEquals("3a7f200f8d2a3446973b244210a1e94c8cca79d419b7274424ea3730817f7748", Spki.hex(Spki.sha256(vcek.encoded)))
        assertContentEquals(vcek.publicKey.encoded, Spki.subjectPublicKeyInfo(vcek.encoded))
    }

    @Test fun rsaCertificate() {
        val ask = certificate("verifier-fixtures/rs/src/snp/turin-ask.der")
        assertEquals("0000ead352025f208bf55297c4192c34cd1b878002107366d8f2065a9ae7d3a9", Spki.hex(Spki.sha256(ask.encoded)))
        assertContentEquals(MessageDigest.getInstance("SHA-256").digest(ask.publicKey.encoded), Spki.sha256(ask.encoded))
    }

    @Test fun malformedDerIsRefused() {
        val der = certificate("verifier-fixtures/rs/src/dstack/fixtures/turin-vcek.pem").encoded
        for (bad in listOf(ByteArray(0), byteArrayOf(0x30), der.copyOf(der.size - 1), der + byteArrayOf(0), byteArrayOf(0x31, 0x00),
            byteArrayOf(0x30, 0x80.toByte(), 0, 0), byteArrayOf(0x30, 0x81.toByte(), 0x05, 0, 0, 0, 0, 0))) {
            assertFailsWith<IllegalArgumentException> { Spki.sha256(bad) }
        }
    }
}
