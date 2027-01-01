// android-only (no Swift source): threading only. iOS's URLSession never runs a request, or closes its connections, on the
// calling thread, so the bug has no iOS counterpart; the checks, what they verify and the hosts they ask are untouched.
//
// protects: after a dev-backup restore (no near.ai endpoint list kept, so the app starts like a fresh install) a near.ai
// model read "can't verify" on a real phone while every check in the log passed: each refresh logged "Attestation fetch failed:
// android.os.NetworkOnMainThreadException" on the main thread. The record fetcher closed the fetch's own connection pool
// (AttestationService.openFetchHttp) in its caller's context, the session's main scope: evicting the pool closes the
// TLS sockets the legs left idle, a close_notify write that Android counts as network, and OkHttp's closeQuietly rethrows the
// platform's RuntimeException. The record every leg had verified was thrown away for it.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AttestMainThreadTest {
    /** Shaped as AppState's: SupervisorJob + Dispatchers.Main.immediate. */
    private val scope = CoroutineScope(SupervisorJob() + MainThreadNetwork.main.immediate)
    private val model = "zai-org/GLM-5.1-FP8"
    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = model)
    private val lines = CopyOnWriteArrayList<String>()

    @Before fun strict() {
        MainThreadNetwork.install()
        AttestationService.reports = NearKit.reports()
        // a fresh install: no tier list seen, no endpoint list in memory or on disk
        NearAIModelCatalog.resetTierCache()
        EndpointDirectory.resetPersisted()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { 200 to DIRECTORY.encodeToByteArray() })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    @After fun lift() {
        AttestationService.evictPool = { it.evictAll() }; AttestationService.cancelCall = { it.cancel() }
        scope.cancel()
        AttestationService.reports = NearSdkHardware.inMemory.reports
        NearAIModelCatalog.resetTierCache(); EndpointDirectory.resetPersisted()
        MainThreadNetwork.check()
    }

    // MARK: the fetcher

    /** protects: a stored text that is not one key goes to nobody: near.ai's checks end as with a key it rejects, and nothing is asked. */
    @Test fun aStoredTextThatIsNotOneKeyIsARejectedKeyWithNothingAsked() = kotlinx.coroutines.runBlocking {
        val fetch = AttestationService.recordFetcher(openHttp = { error("a client was opened") })
        val e = runCatching { fetch("https://cloud-api.near.ai/v1", "sk-one xai-two", "m", "p", "") }.exceptionOrNull()
        org.junit.Assert.assertEquals("$e", AttestationFetchFailure.KEY_REJECTED, AttestationFetchFailure.of(e!!))
    }

    /**
     * The fetch's own pool is evicted where the fetch ran, never on the caller's thread (once, the eviction ran on the
     * main thread and its exception replaced a record every leg had answered).
     */
    @Test fun theRecordFetcherClosesItsConnectionsOffTheMainThread() {
        val fetch = AttestationService.recordFetcher(log = { lines += it }, openHttp = { guardedTransport(passingHttp) })
        val result = onMainThread { runCatching { fetch(GATEWAY, "sk", model, provider.id, "") } }
        assertNull("the fetch failed: $lines ${result.exceptionOrNull()}", result.exceptionOrNull())
        assertEquals(KEY_HEX, result.getOrThrow().modelEd25519PubKey?.toHex())
    }

    /** A fetch whose legs all fail still throws its own failure, and still closes its pool, off the main thread. */
    @Test fun aFailingFetchClosesItsConnectionsOffTheMainThreadAndStillFails() {
        var closed = false
        val fetch = AttestationService.recordFetcher(log = { lines += it }, openHttp = { guardedTransport({ _, _ -> 404 to "{}".encodeToByteArray() }) { closed = true } })
        val result = onMainThread { runCatching { fetch(GATEWAY, "sk", model, provider.id, "") } }
        assertTrue("the pool was not closed", closed)
        val e = result.exceptionOrNull()
        assertNotNull("a fetch with no evidence returned a record", e)
        assertFalse("the failure was the main thread's, not the fetch's: $e", e is MainThreadNetwork.OnMainThread)
    }

    /**
     * Round 2: once the fetch returned a record, a close that throws is logged and the record stands (it threw out of `use`, and the
     * refresh read "can't verify" for a record every leg had verified).
     */
    @Test fun aCloseThatThrowsAfterAVerifiedFetchKeepsTheRecord() {
        val logged = CopyOnWriteArrayList<String>()
        val fetch = AttestationService.recordFetcher(log = { logged += it }, openHttp = { AttestationService.FetchHttp(passingHttp, verifiedGateway(passingHttp)) { throw IOException("close failed") } })
        val result = onMainThread { runCatching { fetch(GATEWAY, "sk", model, provider.id, "") } }
        assertNull("a close that threw replaced the record: ${result.exceptionOrNull()}", result.exceptionOrNull())
        assertEquals(KEY_HEX, result.getOrThrow().modelEd25519PubKey?.toHex())
        assertTrue("the close's failure left no line: $logged", logged.any { "close failed" in it })
    }

    /** A fetch that fails still fails with its own failure when the close throws too: the close's exception never replaces it. */
    @Test fun aFailingFetchWhoseCloseThrowsStillFailsWithItsOwnFailure() {
        val fetch = AttestationService.recordFetcher(log = { lines += it }, openHttp = { AttestationService.FetchHttp({ _, _ -> 404 to "{}".encodeToByteArray() }) { throw IOException("close failed") } })
        val e = onMainThread { runCatching { fetch(GATEWAY, "sk", model, provider.id, "") } }.exceptionOrNull()
        assertNotNull("a fetch with no evidence returned a record", e)
        assertFalse("the close's exception stood in for the fetch's: $e", "close failed" in e.toString())
    }

    /** A model switch cancels the fetch from the main thread; OkHttp's cancel (which can close a socket) runs off it, and still runs. */
    @Test fun cancellingALegFromTheMainThreadCancelsTheCallOffIt() {
        val cancelled = CompletableFuture<Unit>()
        AttestationService.cancelCall = { call -> runCatching { MainThreadNetwork.socketIo("cancel the leg's call") }; call.cancel(); cancelled.complete(Unit) }
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val accepted = CompletableFuture<java.net.Socket>()
            Thread { runCatching { accepted.complete(server.accept()) } }.apply { isDaemon = true }.start()
            val leg = AttestationService.OkHttpAttestation { ai.teemoon.providers.TeemoonHttp.client() }
            val job = onMainThread { scope.launch { runCatching { leg("http://127.0.0.1:${server.localPort}/", emptyMap()) } } }
            val socket = accepted.get(5, java.util.concurrent.TimeUnit.SECONDS)   // the request is out and will never be answered
            onMainThread { job.cancel() }
            cancelled.get(5, java.util.concurrent.TimeUnit.SECONDS)
            socket.soTimeout = 5_000
            // the connection was closed by the cancel: the server reads the request, then end of stream
            assertEquals("the cancel did not close the leg's connection", -1, socket.getInputStream().let { input -> while (true) { if (input.read() < 0) break }; -1 })
            socket.close()
        }
        assertEquals("the leg's call was cancelled on the main thread", emptyList<String>(), MainThreadNetwork.seenOnMain)
    }

    // MARK: the session, end to end over fake transports

    /** A fresh state (no endpoint list, no tier list) reaches verified, the fetch's transport closed off the main thread. */
    @Test fun aFreshStateReachesVerified() {
        val s = session(fetchHttp = passingHttp)
        settle(s)
        assertFalse("a refresh failed: $lines", lines.any { it.startsWith("Attestation fetch failed") })
        assertEquals("the fresh state did not reach verified: ${onMainThread { s.checkFailure() }}", AttestationState.OK, onMainThread { s.attestationState })
        assertEquals(TrustSendPolicy.ALLOW, onMainThread { s.sendPolicy })
    }

    /**
     * Fail-closed: a fetch that fails leaves no record, reads "can't verify" with nothing sent unverified, and a re-verify is offered.
     * Once the transport answers, the re-verify reaches verified.
     */
    @Test fun aFailingFetchStaysFailClosedUntilAReverifyPasses() {
        var http: AttestationHttp = { _, _ -> 404 to "{}".encodeToByteArray() }
        val s = session(fetchHttp = { url, h -> http(url, h) })
        settle(s)
        onMainThread {
            assertNull("a failed fetch left a record to seal to", s.attestation)
            assertTrue(s.attestationFetchFailed)
            assertEquals(AttestationState.DEGRADED, s.attestationState)
            assertNotEquals("a failed fetch let a send go out unverified", TrustSendPolicy.ALLOW, s.sendPolicy)
            assertNotNull("no reason to show beside the retry", s.checkFailure())
        }
        http = passingHttp
        onMainThread { s.reverify() }
        settle(s)
        assertEquals("the retry did not verify: ${onMainThread { s.checkFailure() }}", AttestationState.OK, onMainThread { s.attestationState })
    }

    /** AppState's live seams on the main scope: whatever they ask the network for leaves the main thread (refused off it). */
    @Test fun theLiveSeamsMakeNoRequestOnTheMainThread() {
        NearAIModelCatalog.endpointDirectory = EndpointDirectory()
        ProvenanceService.default = ProvenanceService()
        val tls = TlsAttestationVerifier()
        val near = NearSdkHardware.inMemory
        val s = onMainThread {
            ConfidentialSession(scope, { provider }, credentialFor = { "key" }, warn = { lines += it },
                sealedModels = SealedModels(InMemorySealedModelStore()),
                services = ConfidentialSession.Services(fetchRecord = AttestationService.recordFetcher(),
                    reloadDirectory = { NearAIModelCatalog.endpointDirectory.reload() },
                    checkNras = { p, n -> near.nvidia.check(p, n) }, checkTls = { url -> tls.check(url) }, offMainWork = kotlinx.coroutines.Dispatchers.Default))
        }
        settle(s, verdicts = false); onMainThread { s.reverify() }; settle(s, verdicts = false)
        assertFalse("a refresh failed on the main thread: $lines", lines.any { "main thread" in it })
        assertTrue("the guard saw no request at all: the test proves nothing", MainThreadNetwork.refusedOffMain.isNotEmpty())
    }

    // MARK: fixtures

    private fun closedPort(): Int = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { it.localPort }

    /** The fetch's transport: [http] for the legs, and a close that is socket I/O on Android (ConnectionPool.evictAll). */
    private fun guardedTransport(http: AttestationHttp, onClose: () -> Unit = {}) =
        AttestationService.FetchHttp(http, verifiedGateway(http)) { MainThreadNetwork.socketIo("evict the fetch's connection pool"); onClose() }

    private fun verifiedGateway(http: AttestationHttp): (VerifyLeg, FetchLegLog?) -> ai.near.inference.HttpTransport = { _, _ -> SeamTransport { url, headers ->
        val up = http("$GATEWAY/attestation/report?signing_algo=ed25519", headers).first == 200
        if (up) NearKit.behindTheGateway(url.substringBefore("/attestation/report"), http)(url, headers) else http(url, headers).let { Triple(it.first, it.second, null) }
    } }

    /** near.ai's own list gives the model's key (a record, as fetch builds one); the gateway and the node answer nothing. */
    private val passingHttp: AttestationHttp = { url, _ ->
        if (url.contains("signing_algo=ed25519")) 200 to LIST else if (url.contains("signing_algo=ml-dsa-65")) NearKit.NOT_OFFERED else 404 to "{}".encodeToByteArray()
    }

    /**
     * The session over [fetchHttp] through the real record fetcher, and fake verifiers that pass. The record the fetch built is
     * checked for its key, then the verified preview record stands in for it: the gates' inputs are the preview's, as
     * UnknownTierStateTest's are, and what this test owns is the path to them.
     */
    private fun session(fetchHttp: AttestationHttp): ConfidentialSession {
        val fetcher = AttestationService.recordFetcher(log = { lines += it }, openHttp = { guardedTransport(fetchHttp) })
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        return onMainThread {
            ConfidentialSession(scope, { provider }, credentialFor = { "sk" }, warn = { lines += it },
                sealedModels = SealedModels(InMemorySealedModelStore()),
                services = ConfidentialSession.Services(
                    fetchRecord = { base, key, m, id, gpu ->
                        val fetched = fetcher(base, key, m, id, gpu)
                        check(fetched.modelEd25519PubKey?.toHex() == KEY_HEX)
                        AttestationRecord.preview.copy(providerID = id, model = m, fetchedAt = java.time.Instant.now())
                    },
                    reloadDirectory = { NearAIModelCatalog.endpointDirectory.reload() },
                    // the keyless tier list, as AppState's: a fresh install has never seen it
                    fetchTiers = { NearAIModelCatalog.recordTiers(mapOf(model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN)); true },
                    fetchModelLayerManifest = null,
                    verifyManifests = { ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList()) },
                    verifyDcap = { RecordDcapVerification(gateway = ok, model = ok) },
                    verifyNras = { _, _ -> NrasVerification.Verified }, verifyTls = { TlsAttestation.Verified },
                    offMainWork = kotlinx.coroutines.Dispatchers.Default)).also {
                it.nearScopeOverride = NearTrustScope(DeployLogBinding.Bound, BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)
            }
        }
    }

    /** Runs [block] on the session's main thread and waits for it. */
    private fun <T> onMainThread(block: suspend () -> T): T {
        val done = CompletableFuture<T>()
        scope.launch { try { done.complete(block()) } catch (t: Throwable) { done.completeExceptionally(t) } }
        return try { done.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    }

    /** Until no fetch is in flight and, with [verdicts], the verifiers have answered (or 20 s). */
    private fun settle(s: ConfidentialSession, verdicts: Boolean = true) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            Thread.sleep(50)
            if (onMainThread { !s.attestationFetchInFlight && !(verdicts && s.verdictsPending) }) { Thread.sleep(100); return }
        }
        throw AssertionError("the refresh never settled: $lines")
    }

    private companion object {
        const val GATEWAY = "https://cloud-api.near.ai/v1"
        const val DIRECTORY = """{"endpoints":[{"domain":"glm-5-1.completions.near.ai","models":["zai-org/GLM-5.1-FP8"]}]}"""
        val KEY_HEX: String by lazy { NearKit.list.key.toHex() }
        /** near.ai's recorded list, under this model's name: at this fetch's nonces nothing in it verifies, and the session stands the preview's record in. */
        val LIST: ByteArray by lazy { NearKit.listBody { l -> l.replaceAll { e -> kotlinx.serialization.json.JsonObject(e + ("model_name" to kotlinx.serialization.json.JsonPrimitive("zai-org/GLM-5.1-FP8"))) } } }
    }
}
