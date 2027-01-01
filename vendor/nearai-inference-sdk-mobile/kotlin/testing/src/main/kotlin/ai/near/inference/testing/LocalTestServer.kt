package ai.near.inference.testing

import ai.near.inference.ErrorCode
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.Spki
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import kotlinx.coroutines.flow.flowOf

public class TestCertificate private constructor(public val keyStore: KeyStore, public val certificate: X509Certificate) {
    public val spkiSha256: ByteArray get() = Spki.sha256(certificate.encoded)

    public companion object {
        private const val PASSWORD = "test-only"

        @JvmStatic
        @JvmOverloads
        public fun generate(directory: File, name: String, subjectAltNames: String = "dns:localhost,ip:127.0.0.1"): TestCertificate {
            val file = File(directory, "$name.p12")
            file.delete()
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=localhost", "-ext", "san=$subjectAltNames", "-validity", "2",
                "-keystore", file.path, "-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD,
            ).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().decodeToString()
            check(process.waitFor() == 0) { "keytool failed: $output" }
            val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }
            return TestCertificate(store, store.getCertificate(name) as X509Certificate)
        }

        @JvmStatic
        public fun load(pkcs12: ByteArray, name: String): TestCertificate {
            val store = KeyStore.getInstance("PKCS12").apply { pkcs12.inputStream().use { load(it, PASSWORD.toCharArray()) } }
            return TestCertificate(store, store.getCertificate(name) as X509Certificate)
        }

        @JvmStatic
        public fun trustRoots(vararg roots: TestCertificate): KeyStore {
            val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            roots.forEachIndexed { i, root -> trust.setCertificateEntry("root$i", root.certificate) }
            return trust
        }

        @JvmStatic
        public fun trusting(vararg roots: TestCertificate): SSLSocketFactory {
            val trust = trustRoots(*roots)
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
            return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }.socketFactory
        }

        internal fun serverContext(certificate: TestCertificate): SSLContext =
            SSLContext.getInstance("TLS").apply { init(arrayOf(certificate.keyManager()), null, null) }

        internal fun switchingServerContext(current: () -> TestCertificate, onKeyChosen: (java.net.Socket?) -> Unit = {}): SSLContext {
            val manager = object : X509ExtendedKeyManager() {
                private fun alias() = current().alias
                private fun cert(alias: String?) = current().takeIf { it.alias == alias }
                override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: java.net.Socket?) = alias().also { onKeyChosen(socket) }
                override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias()
                override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias())
                override fun getCertificateChain(alias: String?): Array<X509Certificate>? = cert(alias)?.let { arrayOf(it.certificate) }
                override fun getPrivateKey(alias: String?): PrivateKey? =
                    cert(alias)?.let { it.keyStore.getKey(it.alias, PASSWORD.toCharArray()) as PrivateKey }
                override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
                override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: java.net.Socket?): String? = null
            }
            return SSLContext.getInstance("TLS").apply { init(arrayOf(manager), null, null) }
        }
    }

    internal val alias: String get() = keyStore.aliases().toList().single()

    private fun keyManager(): X509ExtendedKeyManager {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, PASSWORD.toCharArray())
        return kmf.keyManagers.filterIsInstance<X509ExtendedKeyManager>().single()
    }
}

internal const val HEAD_THEN_HANG =
    "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nX-Content-Type-Options: nosniff\r\nContent-Length: 1000000\r\n\r\n"

internal val HEAD_THEN_HANG_FIRST_CHUNK = ":" + " ".repeat(510) + "\n"

public object ConformanceBodies {
    @JvmStatic
    public val gzipOk: ByteArray get() = GZIP_OK.copyOf()

    private val GZIP_OK = "1f8b08000000000002ffcbcf060047dddc7902000000".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

/** The conformance server on the JVM. */
public class LocalTestServer @JvmOverloads constructor(
    certificate: TestCertificate? = null,
    private val nextCertificate: TestCertificate? = null,
    keepSessionTicketsAcrossKeySwitch: Boolean = false,
) : AutoCloseable {
    public class Request(public val connection: Int, public val method: String, public val path: String, public val headers: List<Pair<String, String>>, public val body: ByteArray) {
        public fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }

    public class Connection(public val index: Int, public val spkiSha256: ByteArray?, public val applicationBytes: Long, public val resumed: Boolean? = null)

    private class Record(val index: Int, val spkiSha256: ByteArray?) {
        val bytes = AtomicLong(0)
        @Volatile var resumed: Boolean? = null
    }

    private val socket: ServerSocket = ServerSocket(0, 50, LOOPBACK)
    private val scheme = if (certificate == null) "http" else "https"
    private val current = AtomicReference(certificate)
    private val keyChosen = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())
    private val sharedContext: SSLContext? =
        if (keepSessionTicketsAcrossKeySwitch && certificate != null) {
            TestCertificate.switchingServerContext({ current.get()!! }, { socket -> socket?.let { keyChosen += it } })
        } else null
    private val accepted = AtomicInteger(0)
    private val records = CopyOnWriteArrayList<Record>()
    private val received = CopyOnWriteArrayList<Request>()
    private val clientClosed = CountDownLatch(1)
    private val clients = CopyOnWriteArrayList<Socket>()
    private val acceptor = Thread({ acceptLoop() }, "local-test-server").apply { isDaemon = true; start() }

    init {
        require(nextCertificate == null || certificate != null) { "a key switch needs TLS" }
    }

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }

    public val port: Int get() = socket.localPort

    public val address: InetAddress get() = socket.inetAddress

    public fun url(path: String): String = "$scheme://127.0.0.1:$port$path"

    public val connections: Int get() = accepted.get()

    public val connectionRecords: List<Connection> get() = records.map { Connection(it.index, it.spkiSha256?.copyOf(), it.bytes.get(), it.resumed) }

    public val applicationBytes: Long get() = records.sumOf { it.bytes.get() }

    public val requests: List<Request> get() = received.toList()

    public fun awaitHangClosed(seconds: Long): Boolean = clientClosed.await(seconds, TimeUnit.SECONDS)

    override fun close() {
        socket.close()
        clients.forEach { runCatching { it.close() } }
    }

    private fun acceptLoop() {
        while (!socket.isClosed) {
            val raw = try { socket.accept() } catch (e: SocketException) { return }
            val index = accepted.incrementAndGet()
            val key = current.get()
            val record = Record(index, key?.spkiSha256)
            records += record
            val client = if (key == null) raw else {
                ((sharedContext ?: TestCertificate.serverContext(key)).socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket)
                    .apply { useClientMode = false }
            }
            clients += client
            Thread({ serve(client, record) }, "local-test-server-$index").apply { isDaemon = true; start() }
        }
    }

    private fun serve(client: Socket, record: Record) {
        val connection = record.index
        client.use {
            try {
                if (client is SSLSocket) {
                    client.startHandshake()
                    record.resumed = sharedContext != null && client !in keyChosen
                }
                val input = BufferedInputStream(CountingInputStream(client.getInputStream(), record.bytes))
                val output = client.getOutputStream()
                var onConnection = 0
                while (true) {
                    val request = readRequest(input, connection) ?: return
                    onConnection++
                    received += request
                    val path = request.path.substringBefore('?')
                    val query = request.path.substringAfter('?', "")
                    fun respond(status: Int, reason: String, body: ByteArray = ByteArray(0), headers: List<String> = emptyList()) {
                        val head = buildString {
                            append("HTTP/1.1 $status $reason\r\n")
                            headers.forEach { append(it).append("\r\n") }
                            append("Content-Length: ${body.size}\r\n\r\n")
                        }
                        output.write(head.toByteArray(Charsets.US_ASCII))
                        output.write(body)
                        output.flush()
                    }
                    fun hang() {
                        while (input.read() >= 0) Unit
                        clientClosed.countDown()
                    }
                    when (path) {
                        "/ok", "/target" -> respond(200, "OK", "ok".toByteArray())
                        "/redirect" -> respond(302, "Found", headers = listOf("Location: ${url("/target")}"))
                        "/redirect/301", "/redirect/302", "/redirect/303", "/redirect/307", "/redirect/308" ->
                            respond(path.substringAfterLast('/').toInt(), "Redirect", headers = listOf("Location: ${url("/target")}"))
                        "/refused-login" -> respond(401, "Unauthorized", "refused".toByteArray(), listOf("WWW-Authenticate: Bearer"))
                        "/refused-by-proxy" -> respond(407, "Proxy Authentication Required", "refused".toByteArray(), listOf("Proxy-Authenticate: Basic realm=\"x\""))
                        "/gzip" -> respond(200, "OK", ConformanceBodies.gzipOk, listOf("Content-Encoding: gzip"))
                        "/big" -> respond(200, "OK", ByteArray(query.substringAfter("n=").toIntOrNull() ?: 0) { 'x'.code.toByte() })
                        "/cookie" -> respond(200, "OK", "ok".toByteArray(), listOf("Set-Cookie: session=secret; Path=/"))
                        "/echo-headers" -> respond(200, "OK", request.headers.joinToString("\n") { "${it.first}: ${it.second}" }.toByteArray())
                        "/hang" -> { hang(); return }
                        "/head-then-hang" -> {
                            output.write((HEAD_THEN_HANG + HEAD_THEN_HANG_FIRST_CHUNK).toByteArray(Charsets.US_ASCII))
                            output.flush()
                            hang()
                            return
                        }
                        "/die-on-reuse" -> if (onConnection == 1) respond(200, "OK", "ok".toByteArray()) else return
                        "/switch-key" -> {
                            nextCertificate?.let { current.set(it) }
                            respond(200, "OK", "ok".toByteArray())
                        }
                        "/close" -> {
                            respond(200, "OK", "ok".toByteArray(), listOf("Connection: close"))
                            return
                        }
                        "/switch-key-and-close" -> {
                            nextCertificate?.let { current.set(it) }
                            respond(200, "OK", "ok".toByteArray(), listOf("Connection: close"))
                            return
                        }
                        else -> respond(404, "Not Found")
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    private class CountingInputStream(private val input: InputStream, private val count: AtomicLong) : InputStream() {
        override fun read(): Int = input.read().also { if (it >= 0) count.incrementAndGet() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) count.addAndGet(it.toLong()) }
        override fun available(): Int = input.available()
        override fun close() = input.close()
    }

    private fun readRequest(input: InputStream, connection: Int): Request? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0d0a0d0a) break
            if (head.size() > 64 * 1024) return null
        }
        val lines = head.toString(Charsets.US_ASCII).split("\r\n").filter { it.isNotEmpty() }
        val (method, path) = lines.first().split(' ').let { it[0] to it[1] }
        val headers = lines.drop(1).map { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
        val length = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second?.toIntOrNull() ?: 0
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return null
            read += n
        }
        return Request(connection, method, path, headers, body)
    }
}

/** Resumes TLS sessions on purpose, to show that the suite catches it. */
public class ResumingTransport @JvmOverloads constructor(
    roots: List<TestCertificate>,
    private val contextPerConnection: Boolean = false,
) : HttpTransport {
    private val trust = TestCertificate.trustRoots(*roots.toTypedArray())
    private val shared = context()

    private fun context(): SSLContext {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val r = send(request)
        return TransportStreamingResponse(r.status, r.headers, flowOf(r.body), r.peerSpkiSha256)
    }

    override suspend fun send(request: TransportRequest): TransportResponse {
        val uri = URI(request.url)
        val factory = (if (contextPerConnection) context() else shared).socketFactory
        (factory.createSocket(uri.host, uri.port) as SSLSocket).use { socket ->
            val params = socket.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            socket.sslParameters = params
            socket.startHandshake()
            val leaf = socket.session.peerCertificates.first() as X509Certificate
            val peer = Spki.sha256(leaf.encoded)
            val pin = request.pinnedSpkiSha256
            if (pin != null && !MessageDigest.isEqual(pin, peer)) throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
            val path = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
            socket.outputStream.write("GET $path HTTP/1.1\r\nHost: ${uri.host}:${uri.port}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
            socket.outputStream.flush()
            val input = BufferedInputStream(socket.inputStream)
            val lines = readHead(input).split("\r\n").filter { it.isNotEmpty() }
            val status = lines.first().split(' ')[1].toInt()
            val headers = lines.drop(1).map { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
            val length = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second?.toInt() ?: 0
            return TransportResponse(status, HttpHeaders(headers), readExactly(input, length), peer)
        }
    }

    private fun readHead(input: InputStream): String {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (last4 != 0x0d0a0d0a) {
            val b = input.read()
            check(b >= 0) { "the connection closed before the response head" }
            head.write(b)
            last4 = (last4 shl 8) or b
        }
        return head.toString("US-ASCII")
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            check(n >= 0) { "the connection closed after $read of $length body bytes" }
            read += n
        }
        return body
    }
}
