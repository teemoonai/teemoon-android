package ai.teemoon.confidential

import ai.near.inference.AttestationReport
import ai.near.inference.DeploymentProvenance
import ai.near.inference.GpuEvidence
import ai.near.inference.MeasuredDeployment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.VerifiedAttestation
import ai.near.inference.testing.TestCertificate
import ai.near.inference.verifier.RuntimeMeasurements
import ai.near.inference.verifier.TcbStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class StandInNearAI(directory: File) : AutoCloseable {
    enum class Fault { TAMPERED_REPLY, PLAIN_REPLY, CUT_SHORT, SEALED_BY_ANOTHER_ENCLAVE, SIGNED_BY_ANOTHER_ENCLAVE, SIGNATURE_OF_ANOTHER_REPLY, BROKEN_SIGNATURE, ANOTHER_TLS_KEY }

    class Request(val path: String, val headers: Map<String, String>, val body: String)

    @Volatile var fault: Fault? = null
    @Volatile var hardwareRefused = false
    val enclave = ModelEnclave()
    private val impostor = ModelEnclave()
    private val real = TestCertificate.generate(directory, "gateway", "dns:$HOST")
    private val other = TestCertificate.generate(directory, "other", "dns:$HOST")

    val requests = CopyOnWriteArrayList<Request>()
    val turns = CopyOnWriteArrayList<JsonObject>()
    val titles = CopyOnWriteArrayList<JsonObject>()
    val signaturesAsked = AtomicInteger()
    val handshakesRefused = AtomicInteger()
    val chats: List<Request> get() = requests.filter { it.path == E2EEV4.CHAT_PATH }
    fun question(n: Int): String = turns[n - 1].getValue("messages").jsonArray.last().jsonObject.getValue("content").toString()

    @Volatile var answer: (Int) -> String = { "sealed answer $it" }
    @Volatile var title = "Sealed Title"

    private val signatures = ConcurrentHashMap<String, String>()
    private val ids = AtomicInteger()
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val connections = CopyOnWriteArrayList<Socket>()
    private val trust = File(directory, "trust.p12").apply {
        val store = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("gateway", real.certificate); setCertificateEntry("other", other.certificate) }
        outputStream().use { store.store(it, PASSWORD.toCharArray()) }
    }
    private val settings = mapOf("https.proxyHost" to "127.0.0.1", "https.proxyPort" to "${socket.localPort}",
        "javax.net.ssl.trustStore" to trust.path, "javax.net.ssl.trustStorePassword" to PASSWORD, "javax.net.ssl.trustStoreType" to "PKCS12")
    private val before = settings.keys.associateWith { System.getProperty(it) }

    init {
        settings.forEach { (k, v) -> System.setProperty(k, v) }
        thread(isDaemon = true, name = "stand-in-nearai") {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                connections += client
                thread(isDaemon = true) { runCatching { client.use(::proxied) } }
            }
        }
    }

    override fun close() {
        socket.close(); connections.forEach { runCatching { it.close() } }
        before.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
    }

    private fun proxied(client: Socket) {
        val connect = readHead(client.getInputStream()) ?: return
        if (connect.first() != "CONNECT $HOST:443 HTTP/1.1") { client.getOutputStream().write("HTTP/1.1 502 not near.ai\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
        client.getOutputStream().apply { write("HTTP/1.1 200 ok\r\n\r\n".toByteArray()); flush() }
        val certificate = if (fault == Fault.ANOTHER_TLS_KEY) other else real
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(certificate.keyStore, CERTIFICATE_PASSWORD.toCharArray()) }
        val tls = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }.socketFactory.createSocket(client, HOST, 443, true) as SSLSocket
        tls.useClientMode = false
        try { tls.startHandshake() } catch (e: java.io.IOException) { handshakesRefused.incrementAndGet(); return }
        val head = readHead(tls.inputStream) ?: return
        val headers = head.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        respond(tls, Request(head.first().split(' ')[1], headers, String(tls.inputStream.readNBytes(headers["content-length"]?.toInt() ?: 0))))
        tls.close()
    }

    private fun readHead(from: InputStream): List<String>? {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val b = from.read(); if (b < 0) return null; head.append(b.toChar()) }
        return head.trimEnd().split("\r\n")
    }

    private fun respond(to: Socket, request: Request) {
        requests += request
        val path = request.path.substringBefore('?')
        when {
            path == E2EEV4.CHAT_PATH -> chat(to, request)
            path.startsWith("/v1/signature/") -> { signaturesAsked.incrementAndGet(); signature(to, path.substringAfterLast('/'), URI(request.path).query.orEmpty()) }
            else -> plain(to, 404, "{}")
        }
    }

    private fun plain(to: Socket, status: Int, json: String) {
        val body = json.toByteArray()
        to.getOutputStream().apply { write("HTTP/1.1 $status x\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body); flush() }
    }

    private fun chat(to: Socket, request: Request) {
        val opened = runCatching { enclave.open(request.headers["x-client-pub-key"], request.body) }.getOrElse { return plain(to, 400, """{"error":{"message":"not sealed to this enclave"}}""") }
        val isTitle = opened.inner["max_tokens"] != null
        val text = if (isTitle) { titles += opened.inner; title } else { turns += opened.inner; answer(turns.size) }
        val id = "chatcmpl-standin-${ids.incrementAndGet()}"
        val chunks = text.split(Regex("(?<= )")).let { words -> words.mapIndexed { i, w -> ModelEnclave.chunk(mapOf("content" to w), if (i == words.lastIndex) "stop" else null, id) } }
        val fault = fault.takeUnless { isTitle }
        var stream = when (fault) {
            Fault.PLAIN_REPLY -> chunks.map { "data: $it\n\n" } + "data: [DONE]\n\n"
            Fault.SEALED_BY_ANOTHER_ENCLAVE -> ModelEnclave.events(chunks, E2EEV4Session(opened.session.suite, opened.session.replyKey, ByteArray(32) { 7 }, opened.session.requestNonce, opened.session.path, opened.session.stream))
            else -> ModelEnclave.events(chunks, opened.session)
        }
        if (fault == Fault.TAMPERED_REPLY) stream = stream.toMutableList().also { it[1] = flipLastHexDigit(it[1]) }
        if (fault == Fault.CUT_SHORT) stream = stream.take(1)
        val body = stream.joinToString("")
        val signer = if (fault == Fault.SIGNED_BY_ANOTHER_ENCLAVE) impostor else enclave
        val signedBody = if (fault == Fault.SIGNATURE_OF_ANOTHER_REPLY) "$body " else body
        val signed = "${opened.outer.getValue("model").jsonPrimitive.content}:${sha256(request.body)}:${sha256(signedBody)}"
        val signature = signer.sign(signed.toByteArray()).also { if (fault == Fault.BROKEN_SIGNATURE) it[0] = (it[0].toInt() xor 1).toByte() }
        signatures[id] = ModelEnclave.obj("text" to signed, "signature" to signature.toHex(), "signing_address" to signer.edPub.toHex(),
            "signing_algo" to "ed25519", "signature_kind" to "provider_tee").toString()
        to.getOutputStream().apply {
            write("HTTP/1.1 200 ok\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
            stream.forEach { write(it.toByteArray()); flush() }
        }
    }

    private fun signature(to: Socket, id: String, query: String) =
        signatures[id]?.takeIf { "signing_algo=ed25519" in query }?.let { plain(to, 200, it) } ?: plain(to, 404, "{}")

    private fun flipLastHexDigit(line: String): String { val at = line.lastIndexOf('"') - 1; return line.replaceRange(at, at + 1, if (line[at] == '0') "1" else "0") }
    private fun sha256(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHex()

    private fun record(model: String, providerID: String): AttestationRecord {
        val key = enclave.edPub.toHex()
        val identity = SigningIdentity(SigningAlgorithm.ED25519, key)
        val verified = VerifiedAttestation.verified(null, AttestationReport(), identity, TcbStatus.UP_TO_DATE, emptyList(),
            MeasuredDeployment.of(null, "", RuntimeMeasurements()), DeploymentProvenance.NOT_CHECKED, GpuEvidence.NOT_PROVIDED, key, null, "", "", false)
        return AttestationRecord.previewBoundTo(real.spkiSha256.toHex()).copy(model = model, attestedModelName = model, providerID = providerID, sealedKey = NearSealedKey.today(enclave.edPub),
            modelQuoteVerification = TdxVerificationResult(TdxMeasurements.stub(enclave.edPub + ByteArray(32)), signatureValid = true, certChainValid = true, certChainError = null),
            modelCheck = ReportCheck(verified, null, DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", "")), fetchedAt = Instant.now())
    }

    val services: ConfidentialSession.Services = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "").let { upToDate ->
        ConfidentialSession.Services(
            directBase = { "https://enclave.stand-in.invalid" },
            fetchRecord = { _, _, model, providerID, _ -> record(model, providerID) },
            fetchModelLayerManifest = null,
            verifyManifests = { ManifestProvenance.AllVerified(emptyList(), emptyList()) },
            verifyDcap = { RecordDcapVerification(gateway = upToDate, model = if (hardwareRefused) DcapVerification.Failed("the quote's signature is not valid") else upToDate) },
            verifyNras = { _, _ -> NrasVerification.Verified },
            verifyTls = { TlsAttestation.Verified },
        )
    }

    companion object {
        const val HOST = "cloud-api.near.ai"
        private const val PASSWORD = "stand-in"
        private const val CERTIFICATE_PASSWORD = "test-only"
    }
}
