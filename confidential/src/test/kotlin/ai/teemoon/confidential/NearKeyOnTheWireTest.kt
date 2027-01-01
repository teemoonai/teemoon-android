// protects: "the near.ai API key never goes to a near.ai server that this app hasn't verified yet" (rule), read off
// real TLS connections: what each server was sent, for a first check, a re-verify, a key save and the model list. The other server is what an
// interceptor has: a certificate the phone trusts for near.ai's names, and another key than near.ai's gateway attests. iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.near.inference.FixedIntelQuote
import ai.near.inference.HttpTransport
import ai.near.inference.SdkEnvironment
import ai.near.inference.okhttp.OkHttpTransport
import ai.near.inference.testing.TestCertificate
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.SaveKeyCheck
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.ModelCatalog
import ai.teemoon.providers.NearKeyWire
import ai.teemoon.providers.Provider
import ai.teemoon.providers.SaveKeyProbe
import ai.teemoon.providers.TeemoonHttp
import ai.teemoon.providers.liveStatusFetch
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.Dns
import okhttp3.Request
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.SocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class NearKeyOnTheWireTest {
    companion object {
        private const val KEY = "sk-the-persons-key"
        private const val NODE = "https://glm-5-3-flash.completions.near.ai/v1"
        private lateinit var dir: File; private lateinit var gateway: TestCertificate; private lateinit var another: TestCertificate
        @BeforeClass @JvmStatic fun keys() {
            val names = "dns:cloud-api.near.ai,dns:glm-5-3-flash.completions.near.ai"
            dir = Files.createTempDirectory("near-key").toFile(); gateway = TestCertificate.generate(dir, "gateway", names); another = TestCertificate.generate(dir, "another", names)
        }
        @AfterClass @JvmStatic fun gone() { dir.deleteRecursively() }
    }
    init { TestEngine.install() }

    private class Asked(val host: String, val line: String, val all: String) { val keyed get() = KEY in all }

    /** near.ai's names on loopback, under [certificate]. [wantsAKey]: the reports are refused without one, as near.ai may one day. */
    private class Server(certificate: TestCertificate, var wantsAKey: Boolean = false, var takes: String = KEY) : AutoCloseable {
        val asked = CopyOnWriteArrayList<Asked>()
        val keyed get() = asked.filter { it.keyed }.map { it.line }
        private val pool = Executors.newCachedThreadPool()
        private val https = HttpsServer.create(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 0).apply {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(certificate.keyStore, "test-only".toCharArray()) }
            httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) })
            executor = pool
            createContext("/") { x ->
                val uri = x.requestURI.toString(); val host = x.requestHeaders.getFirst("Host").orEmpty(); val body = x.requestBody.readBytes()
                asked += Asked(host, "${x.requestMethod} ${x.requestURI.path}", uri + x.requestHeaders.entries.joinToString { "${it.key}:${it.value}" } + String(body))
                val shown = (x.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ") ?: x.requestHeaders.getFirst("x-api-key"))
                val (status, answer) = when {
                    shown != null && shown != takes -> 401 to ByteArray(0)
                    uri.endsWith("/messages") -> 400 to ByteArray(0)
                    uri.endsWith("/models") -> 200 to """{"object":"list","data":[]}""".toByteArray()
                    host.endsWith("completions.near.ai") -> 404 to ByteArray(0)
                    "signing_algo=ml-dsa-65" in uri -> NearKit.NOT_OFFERED
                    "signing_algo=ed25519" in uri -> if (wantsAKey && shown == null) 401 to ByteArray(0) else 200 to NearKit.list.body
                    else -> 200 to NearKit.gateway.body
                }
                runCatching { x.sendResponseHeaders(status, if (answer.isEmpty()) -1 else answer.size.toLong()); if (answer.isNotEmpty()) x.responseBody.write(answer) }; x.close()
            }
            start()
        }
        val port get() = https.address.port
        override fun close() { https.stop(0); pool.shutdownNow() }
    }

    private val near = Server(gateway); private val interceptor = Server(another)
    /** Who answers for near.ai's names now. */
    @Volatile private var answering = near
    @After fun down() { NearKeyWire.planted = null; near.close(); interceptor.close() }

    private val client = TeemoonHttp.builder().dns(Dns { host -> listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1))) }).socketFactory(object : SocketFactory() {
        override fun createSocket() = object : Socket() { override fun connect(to: SocketAddress, timeout: Int) = super.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), answering.port), timeout) }
        override fun createSocket(host: String, port: Int) = error("not asked"); override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = error("not asked")
        override fun createSocket(host: InetAddress, port: Int) = error("not asked"); override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = error("not asked")
    }).build()
    private fun transport(): HttpTransport = OkHttpTransport(client, TestCertificate.trustRoots(gateway, another))

    private var clock = 0L
    /** The gateway's boot log is not its quote's: the SDK doesn't read it, teemoon does. */
    private var otherBootLog = false
    private var intel: suspend (String) -> FixedIntelQuote = NearKit::intel
    /** The SDK's own check of the recorded report. The key it attests is near.ai's, which no test holds: [gateway]'s certificate stands for it, any other stays what it is. */
    private val reports = NearReports({ SdkEnvironment(transport()) }, client = NearKit.asking(), bootClockMs = { clock }, wallClockMs = { clock }, verifier = { env ->
        val near = NearKit.Verifier(env, { intel(it) })
        object : ReportVerifier by near {
            override suspend fun gateway(report: AttestationReport, binding: ClientBinding) =
                near.gateway(report, if (binding.spkiFingerprint.equals(gateway.spkiSha256.toHex(), true)) ClientBinding(binding.nonce, NearKit.gateway.peerSPKI) else binding)
            override fun teemoonTakes(leg: JsonObject, peerSpki: String, sdk: ReportCheck?) =
                near.teemoonTakes(if (otherBootLog) NearKit.otherBootLog(leg) else leg, if (peerSpki.equals(gateway.spkiSha256.toHex(), true)) NearKit.gateway.peerSPKI else peerSpki, sdk)
        }
    })

    private suspend fun check() = AttestationService.fetch(NearKit.GATEWAY, KEY, NearKit.MODEL, "id", NODE, http = AttestationService.OkHttpAttestation { trusting() }, directBase = { NODE }, reports = reports, transport = { _, _ -> transport() })
    /** The direct node's own client, trusting the two servers. */
    private fun trusting() = TestCertificate.trustRoots(gateway, another).let { roots ->
        val trust = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
        client.newBuilder().sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory, trust.trustManagers.first() as javax.net.ssl.X509TrustManager).build()
    }

    @Test fun aFirstCheckAndAReverify() = runBlocking {
        for (wants in listOf(false, true)) {
            clock += 2 * 3_600_000L   // nothing verified within the hour
            near.asked.clear(); interceptor.asked.clear(); near.wantsAKey = wants; interceptor.wantsAKey = wants
            answering = interceptor
            runCatching { check() }
            assertTrue("it was asked", interceptor.asked.any { it.host.startsWith("cloud-api") } && interceptor.asked.any { it.host.startsWith("glm") })
            assertEquals("a first check, wants=$wants", emptyList<String>(), interceptor.keyed)
            answering = near
            val record = check()
            assertTrue("$wants", record.gatewayCheck!!.verified != null && !record.modelCandidatesListFailed)
            assertEquals("asked for only when near.ai wants it", if (wants) 1 else 0, near.keyed.size)
            // within the hour the list goes with the key, pinned: the other server gets the handshake and no request
            answering = interceptor; interceptor.asked.clear()
            runCatching { check() }
            assertEquals("a re-verify, wants=$wants", emptyList<String>(), interceptor.keyed)
            answering = near; near.asked.clear(); check()
            assertEquals("to the verified one", listOf("GET /v1/attestation/report"), if (wants) near.keyed else near.keyed.ifEmpty { listOf("GET /v1/attestation/report") })
            assertTrue("the direct model host never", near.asked.filter { it.host.startsWith("glm") }.let { d -> d.isNotEmpty() && d.none { it.keyed } })
        }
        assertEquals("the TLS probe has no header of its own", 0, TlsAttestationVerifier.makeProbeRequest("$NODE/attestation/report").headers.size)
    }

    private val chat = Provider.nearAI.copy(model = NearKit.MODEL)
    private val messages = Provider.nearAI.copy(id = "m", endpoint = "https://cloud-api.near.ai/v1/messages", model = "anthropic/claude-sonnet-4-6")
    private fun save(place: Provider, key: String = KEY) = runBlocking { SaveKeyProbe.check(place, key, AddEditProviderModel.liveCatalog()) }

    @Test fun aKeySave() {
        assertEquals("nothing planted: nothing asked", SaveKeyCheck.UNCHECKED, save(chat))
        NearKeyWire.planted = NearKeyCheck({ reports }, ::transport)
        for (place in listOf(chat, messages)) {
            clock += 2 * 3_600_000L; near.asked.clear(); interceptor.asked.clear()
            answering = interceptor
            assertEquals("another server", SaveKeyCheck.UNCHECKED, save(place))
            assertTrue(interceptor.asked.isNotEmpty()); assertEquals(emptyList<String>(), interceptor.keyed)
            answering = near
            val was = intel; intel = { throw NearKit.intelUnreachable() }
            assertEquals("Intel can't be reached", SaveKeyCheck.UNCHECKED, save(place)); assertEquals(emptyList<String>(), near.keyed)
            // protects: a key save asks teemoon's own checks too, not the SDK's alone (security review, 2026-12-23)
            intel = was; near.asked.clear(); otherBootLog = true
            assertEquals("teemoon's own check refuses the gateway", SaveKeyCheck.UNCHECKED, save(place)); assertTrue(near.asked.isNotEmpty()); assertEquals(emptyList<String>(), near.keyed)
            otherBootLog = false; near.asked.clear()
            assertEquals("verified first, then asked", SaveKeyCheck.ACCEPTED, save(place))
            assertEquals(listOf(false, true), near.asked.map { it.keyed }); near.asked.clear()
            assertEquals("within the hour: at once", SaveKeyCheck.ACCEPTED, save(place)); assertEquals(listOf(true), near.asked.map { it.keyed })
            near.takes = "sk-another"
            assertEquals("near.ai's no is about this key", SaveKeyCheck.REJECTED, save(place)); near.takes = KEY
            // the certificate changed within the hour: the pin refuses it, and it does not verify either
            answering = interceptor; interceptor.asked.clear()
            assertEquals(SaveKeyCheck.UNCHECKED, save(place)); assertEquals(emptyList<String>(), interceptor.keyed)
        }
        // a direct model host typed as the address attests no gateway: no key
        answering = near; near.asked.clear()
        assertEquals(SaveKeyCheck.UNCHECKED, save(chat.copy(id = "d", endpoint = "$NODE/chat/completions"))); assertEquals(emptyList<String>(), near.keyed)
    }

    // protects: a refusal of a request that carried no key says nothing about the person's key
    @Test fun aKeylessRefusalIsNeverTheKeys() = runBlocking {
        NearKeyWire.planted = NearKeyWire { _, _, _, _, _ -> error("the key isn't asked about") }
        val node = Server(gateway, takes = ""); node.use {
            answering = it; it.wantsAKey = true
            val record = check()
            assertTrue("the list wanted a key and refused this one: that one is the key's", record.keyRejected)
        }
        answering = near; near.wantsAKey = true
        assertFalse(AttestationService.fetch(NearKit.GATEWAY, "", NearKit.MODEL, "id", null, reports = reports, transport = { _, _ -> transport() }).keyRejected)
    }

    @Test fun theModelList() = runBlocking {
        ModelCatalog.liveCatalog(EndpointModelCatalog.Source.NEAR_AI, NearKit.GATEWAY, KEY, fetch = { url, headers, _ ->
            trusting().newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use { it.code to it.body.bytes() } })
        assertEquals(1, near.asked.size); assertEquals(emptyList<String>(), near.keyed)
    }

    /** The clients that can't check who answers refuse a key for near.ai before they connect (the names here would be refused by the test's network guard too, in other words). */
    @Test fun theOtherClientsRefuseAKeyForNear() = runBlocking {
        for (host in listOf("https://cloud-api.near.ai/v1/models", "$NODE/attestation/report")) for (name in listOf("Authorization", "x-api-key")) {
            val headers = mapOf(name to KEY)
            val asks = mapOf<String, suspend () -> Any>("status" to { liveStatusFetch(host, headers) }, "messages" to { ai.teemoon.providers.liveMessagesKeyCheck(host, headers) },
                "list" to { EndpointModelCatalog.liveFetch(host, headers, 1_000) }, "node" to { AttestationService.okHttp(host, headers) })
            for ((what, ask) in asks) {
                val e = runCatching { ask() }.exceptionOrNull()
                assertTrue("$what $name $host: $e", e?.message.orEmpty().startsWith("refused: a key"))
            }
        }
    }
}
