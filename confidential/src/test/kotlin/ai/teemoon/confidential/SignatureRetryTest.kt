// A signature request that ends early gets one more try, on a new connection. The cases are conformance/vendor/signatureretry.json,
// kept in teemoon-ios (TLA+ SignatureRetry); then the same over a real server, where the connections are counted.
package ai.teemoon.confidential

import ai.teemoon.confidential.ResponseVerification.UnverifiedReason
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignatureRetryTest {
    init { TestEngine.install() }

    private val rows = Json.parseToJsonElement(javaClass.getResourceAsStream("/signatureretry.json")!!.reader().readText()).jsonObject
        .getValue("cases").jsonArray.map { it.jsonObject }
    private val secret = Ed25519PrivateKeyParameters(ByteArray(32) { 9 }, 0)
    private val public = secret.generatePublicKey().encoded
    private val body = """{"model":"m"}"""
    private val reply = "answer"
    private val record = SignatureVerdictTest.record(modelKey = public).copy(modelCheck = ReportCheck(
        verifiedReport(ai.near.inference.SigningIdentity(ai.near.inference.SigningAlgorithm.ED25519, public.toHex()), signingPublicKey = public.toHex()),
        null, DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", "")))
    private val exchange = SignedExchange(listOf(body.toByteArray()), reply)
    private val hashes = "${ContentBinding.sha256Hex(body.toByteArray())}:${ContentBinding.sha256Hex(reply.toByteArray())}"

    private fun signature(text: String, signature: String, algorithm: String, kind: String): Pair<Int, ByteArray> = 200 to JsonObject(mapOf(
        "text" to JsonPrimitive(text), "signature" to JsonPrimitive(signature), "signing_address" to JsonPrimitive(public.toHex()),
        "signing_algo" to JsonPrimitive(algorithm), "signature_kind" to JsonPrimitive(kind))).toString().toByteArray()

    private fun signed(): Pair<Int, ByteArray> {
        val text = "m:$hashes"
        val bytes = text.toByteArray()
        return signature(text, Ed25519Signer().apply { init(true, secret); update(bytes, 0, bytes.size) }.generateSignature().toHex(), "ed25519", "provider_tee")
    }

    private fun answer(what: String): Pair<Int, ByteArray> = when (what) {
        "signed" -> signed()
        "forged" -> signature("m:$hashes", "00".repeat(64), "ed25519", "provider_tee")
        "gateway" -> signature(hashes, "00", "ed25519", "gateway")
        "gateway ecdsa" -> signature(hashes, "00", "ecdsa", "gateway")
        // as the transport says each
        "ends early" -> throw IOException("unexpected end of stream on https://example.invalid/", EOFException("\\n not found"))
        "times out" -> throw SocketTimeoutException("timeout")
        "no network" -> throw UnknownHostException("example.invalid")
        "certificate refused" -> throw GatewayPinRefused()
        "not found" -> 404 to ByteArray(0)
        "server error" -> 500 to "oops".toByteArray()
        else -> error("an answer the file doesn't name: $what")
    }

    private fun outcome(v: ResponseVerification) = when (v) {
        is ResponseVerification.Verified -> "verified"
        is ResponseVerification.Unverified -> when (v.reason) {
            is UnverifiedReason.GatewayTrustOnly -> "gatewayTrustOnly"
            is UnverifiedReason.SignerUnattested -> "signerUnattested"
            is UnverifiedReason.SignatureMismatch, is UnverifiedReason.ContentMismatch -> "mismatch"
            UnverifiedReason.SignatureUnavailable, is UnverifiedReason.Unreadable -> "unavailable"
            is UnverifiedReason.FetchFailed -> "fetchFailed"
        }
    }

    @Test fun theSharedCases() = runBlocking {
        assertTrue(rows.size >= 15)
        for (row in rows) {
            val name = row.getValue("name").jsonPrimitive.content
            val answers = row.getValue("answers").jsonArray.map { it.jsonPrimitive.content }
            val allowed = row["allowed"]?.jsonPrimitive?.int ?: Int.MAX_VALUE
            var looks = 0
            val asked = ArrayList<Triple<String, String, Boolean>>()
            val said = try {
                outcome(TEESignatureVerifier.verify("c", record, exchange, fetchSignature = { id, algo ->
                    asked += Triple(id, algo, currentCoroutineContext()[NearWire.NewConnection] != null)
                    answer(answers[asked.size - 1])
                }, sleepMs = {}, setupStands = { ++looks <= allowed }))
            } catch (e: CancellationException) { "unavailable" }   // the setup went: the turn hears no verdict
            assertEquals(name, row.getValue("outcome").jsonPrimitive.content, said)
            assertEquals("$name: requests", row.getValue("asks").jsonPrimitive.int, asked.size)
            // the request after an early end is the same one, on a new connection, and no other is
            for (i in 1 until asked.size) {
                val again = answers[i - 1] == "ends early"
                assertEquals("$name: request $i", again, asked[i].third)
                if (again) assertEquals("$name: request $i", asked[i - 1].first to asked[i - 1].second, asked[i].first to asked[i].second)
            }
        }
    }

    // MARK: a real server

    /** What the server does with one request. */
    private enum class Does { ANSWER, CLOSE, CUT_SHORT, RESET, SAY_NOTHING }

    /** A plain HTTP server that counts the connections dialled and the requests read, and does [script] in order. */
    private class Server(private val script: List<Does>, private val answer: ByteArray) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/v1/signature/c"
        val connections = AtomicInteger()
        val requests = AtomicInteger()
        private val open = java.util.Collections.synchronizedList(ArrayList<Socket>())

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = try { socket.accept() } catch (e: IOException) { return@thread }
                    connections.incrementAndGet(); open += client
                    thread(isDaemon = true) { runCatching { serve(client) } }
                }
            }
        }

        private fun serve(client: Socket) {
            val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            while (true) {
                if (input.readLine() == null) return
                while (true) { if (input.readLine().isNullOrEmpty()) break }
                val out = client.getOutputStream()
                val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${answer.size}\r\n\r\n".toByteArray()
                when (script.getOrElse(requests.getAndIncrement()) { Does.ANSWER }) {
                    Does.ANSWER -> { out.write(head); out.write(answer); out.flush() }
                    Does.CLOSE -> { client.close(); return }
                    Does.CUT_SHORT -> { out.write(head); out.write(answer, 0, 5); out.flush(); client.close(); return }
                    Does.RESET -> { client.setSoLinger(true, 0); client.close(); return }
                    Does.SAY_NOTHING -> return
                }
            }
        }

        override fun close() { socket.close(); open.forEach { runCatching { it.close() } } }
    }

    private fun wire() = NearWire.over(OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build())

    private suspend fun ask(wire: NearWire, server: Server) =
        TEESignatureVerifier.verify("c", record, exchange, fetchSignature = { _, _ -> wire.get(server.url, emptyMap(), null) }, sleepMs = {})

    @Test fun aRequestThatEndsEarlyOnAUsedConnectionGoesOnANewOne() = runBlocking {
        for (early in listOf(Does.CLOSE, Does.CUT_SHORT, Does.RESET)) Server(listOf(Does.ANSWER, early), signed().second).use { server ->
            val wire = wire()
            // one request before it leaves a connection behind, as the message's own does
            assertEquals(200, wire.get(server.url, emptyMap(), null).first)
            assertEquals("$early", "verified", outcome(ask(wire, server)))
            assertEquals("$early: requests, the first one's included", 3, server.requests.get())
            assertEquals("$early: the second try dialled its own", 2, server.connections.get())
        }
    }

    @Test fun twoEarlyEndsAreTwoRequestsAndNoThird() = runBlocking {
        for (early in listOf(Does.CLOSE, Does.CUT_SHORT, Does.RESET)) Server(listOf(early, early, early), signed().second).use { server ->
            assertEquals("$early", "fetchFailed", outcome(ask(wire(), server)))
            assertEquals("$early: nothing under the transport sends one of its own", 2, server.requests.get())
            assertEquals("$early", 2, server.connections.get())
        }
    }

    @Test fun aTimeOutIsNotAskedAgain() = runBlocking {
        Server(listOf(Does.SAY_NOTHING), signed().second).use { server ->
            assertEquals("fetchFailed", outcome(ask(wire(), server)))
            assertEquals(1, server.requests.get())
        }
    }

    @Test fun whatCountsAsAnEarlyEnd() {
        assertTrue(NearWire.endsEarly(SocketException("Connection reset")))
        assertTrue(NearWire.endsEarly(IOException("x", EOFException())))
        for (never in listOf<Throwable>(SocketTimeoutException("timeout"), UnknownHostException("h"), GatewayPinRefused(), java.net.ConnectException("refused"),
            SSLHandshakeException("no").apply { initCause(EOFException()) }, IOException("something else")))
            assertFalse("$never", NearWire.endsEarly(never))
    }
}
