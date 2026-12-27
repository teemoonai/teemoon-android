// ports: teemoonTests/VerifyValuesTests.swift (iOS, not in its public tree; part 2: the values docs/REVERIFY.md marks newlyRecorded are kept in memory
//        per context, and the last passing run's compare fields go to nearai-last-passing.json)
//
// None of it reaches a gate: VerifyValuesGateGuardTest. Android adds the connection tap's own tests (an OkHttp EventListener,
// attached only inside a recorded attestation fetch; iOS's LegMetricsTap is a URLSession delegate).
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.time.Instant

/** Serves each leg its report like LiveGlm53Reports.fetch, with a status per leg. */
private fun statusRouter(r: LiveGlm53Reports, gatewayStatus: Int = 200): AttestationHttp = { url, _ ->
    val isModel = "signing_algo=ed25519" in url
    val isGateway = !isModel && url.startsWith(LiveGlm53Reports.GATEWAY)
    (if (isGateway) gatewayStatus else 200) to when { isModel -> NearKit.list.body; isGateway -> NearKit.gateway.body; else -> r.gpu.toString().toByteArray() }
}

private suspend fun fetchWith(http: AttestationHttp): AttestationRecord =
    AttestationService.fetch(LiveGlm53Reports.GATEWAY, "", LiveGlm53Reports.MODEL, "p", LiveGlm53Reports.NODE, http = http,
        directBase = { LiveGlm53Reports.NODE }, now = { Instant.ofEpochSecond(1_762_600_000) }, reports = NearKit.reports())

/** Fetch legs: server and status per leg (iOS FetchLegValuesTests). */
class FetchLegValuesTest {
    @Test fun aRecordedFetchKeepsEachLegsHostAndStatus() = runBlocking {
        val log = FetchLegLog()
        val record = withContext(log) { fetchWith(statusRouter(LiveGlm53Reports.load())) }
        val values = record.fetchValues
        assertNotNull(values)
        assertTrue("$values", values!!.legs(VerifyLeg.Gateway).any { it.host == "cloud-api.near.ai" && it.status == TransportStatus.Http(200) })
        assertTrue("$values", values.legs(VerifyLeg.GpuNode).any { it.host == "glm-5-3-flash.completions.near.ai" && it.status == TransportStatus.Http(200) })
        assertTrue("$values", values.legs(VerifyLeg.EnclaveList).any { it.host == "cloud-api.near.ai" && it.status == TransportStatus.Http(200) })
        assertTrue("a planted client has no connection to read", values.legs.all { it.remoteAddress == null })
        if (record.modelCandidates == null) assertNotNull(values.listFailure) else assertNull(values.listFailure)
        assertEquals(log.snapshot, values)
    }

    @Test fun aGatewayRefusalIsKeptAsItsStatus() = runBlocking {
        val record = withContext(FetchLegLog()) { fetchWith(statusRouter(LiveGlm53Reports.load(), gatewayStatus = 404)) }
        assertEquals(TransportStatus.Http(404), record.fetchValues?.legs(VerifyLeg.Gateway)?.last()?.status)
        assertNull("precondition: the gateway leg gave nothing, exactly as before", record.gatewayTLS)
    }

    /** Outside a recorded fetch nothing is wrapped or kept. */
    @Test fun anUnrecordedFetchKeepsNothing() = runBlocking {
        val http = statusRouter(LiveGlm53Reports.load())
        val record = fetchWith(http)
        assertNull(record.fetchValues)
        assertSame(http, LegRecordingHttp.wrap(http, VerifyLeg.Gateway))
    }

    /** A recorded fetch builds the same record as an unrecorded one, but for the values it keeps. */
    @Test fun recordingChangesNothingTheRecordProves() = runBlocking {
        val plain = fetchWith(statusRouter(LiveGlm53Reports.load()))
        val recorded = withContext(FetchLegLog()) { fetchWith(statusRouter(LiveGlm53Reports.load())) }
        // nonces are fresh per request; everything decided from the reports is the same
        assertEquals(plain.gatewayTLS, recorded.gatewayTLS)
        assertEquals(plain.modelEd25519PubKey?.toHex(), recorded.modelEd25519PubKey?.toHex())
        assertEquals(plain.intelQuote, recorded.intelQuote)
        assertEquals(plain.modelIntelQuote, recorded.modelIntelQuote)
        assertEquals(plain.gpuIntelQuote, recorded.gpuIntelQuote)
        assertEquals(plain.modelCandidatesListFailed, recorded.modelCandidatesListFailed)
        assertEquals(plain.gatewayBootLog, recorded.gatewayBootLog)
        assertEquals(plain.composeHash, recorded.composeHash)
        assertEquals(plain.attestedModelName, recorded.attestedModelName)
        assertEquals(plain.keyRejected, recorded.keyRejected)
    }

    @Test fun theListFailureIsReadOffItsLastAnswer() {
        fun settled(status: TransportStatus?, noted: ListFailure? = null): ListFailure? {
            val log = FetchLegLog()
            status?.let { log.note(VerifyLeg.EnclaveList, "cloud-api.near.ai", it) }
            noted?.let { log.note(it) }
            log.settleListFailure(listLoaded = false)
            return log.snapshot.listFailure
        }
        assertEquals(ListFailure.STATUS, settled(TransportStatus.Http(500)))
        assertEquals(ListFailure.STATUS, settled(TransportStatus.Http(403)))
        assertEquals(ListFailure.OVER4MB, settled(TransportStatus.Transport("tooLarge")))
        assertEquals(ListFailure.TIMEOUT, settled(TransportStatus.Transport("timedOut")))
        assertEquals(ListFailure.UNREACHABLE, settled(TransportStatus.Transport("offline")))
        assertEquals("no answer inside the 15 s cap", ListFailure.TIMEOUT, settled(null))
        assertEquals(ListFailure.OVER8, settled(TransportStatus.Http(200), noted = ListFailure.OVER8))
        assertEquals(ListFailure.EMPTY, settled(TransportStatus.Http(200)))
        val loaded = FetchLegLog()
        loaded.note(ListFailure.EMPTY)
        loaded.settleListFailure(listLoaded = true)
        assertNull(loaded.snapshot.listFailure)
    }

    /** The list's cap and an empty answer are noted where they are decided. */
    @Test fun anOversizeOrEmptyListIsNoted() = runBlocking {
        suspend fun failure(body: ByteArray): ListFailure? {
            val log = FetchLegLog()
            withContext(log) { NearKit.reports().list(NearKit.GATEWAY, "m", "", RecordingTransport(SeamTransport { _, _ -> Triple(200, body, null) }, VerifyLeg.EnclaveList, log)) { null } }
            log.settleListFailure(listLoaded = false); return log.snapshot.listFailure
        }
        assertEquals(ListFailure.OVER4MB, failure(ByteArray(AttestationService.MAX_LIST_BYTES + 1)))
        assertEquals(ListFailure.EMPTY, failure("""{"model_attestations":[]}""".toByteArray()))
        assertEquals(ListFailure.OVER8, failure(NearKit.listBody { l -> repeat(6) { l += l[0] } }))
    }

    @Test fun transportClassesNeverCarryABody() {
        assertEquals(TransportStatus.Transport("cannotFindHost"), TransportStatus.of(java.net.UnknownHostException("cloud-api.near.ai")))
        assertEquals(TransportStatus.Transport("timedOut"), TransportStatus.of(java.net.SocketTimeoutException("timeout")))
        assertEquals(TransportStatus.Transport("timedOut"), TransportStatus.of(java.io.InterruptedIOException("timeout")))
        assertEquals(TransportStatus.Transport("tooLarge"), TransportStatus.of(HttpBodyTooLarge()))
        assertEquals(TransportStatus.Http(429), TransportStatus.of(HttpStatusException(429, "HTTP 429 from NRAS")))
        assertEquals(TransportStatus.Http(404), TransportStatus.of(CollateralHttpException(404, "h", "/tcb")))
        assertEquals(TransportStatus.Transport("noResponse"), TransportStatus.of(CollateralHttpException(-1, "h", "/tcb")))
        assertEquals(TransportStatus.Transport("other"), TransportStatus.of(IOException("a body the server sent")))
        assertEquals("noPCKChain", PcsStatus.of(CollateralException.QuoteMissingPckChain, "aa").problem)
    }
}

/** The per-leg address: an OkHttp EventListener the attestation client attaches ONLY inside a recorded fetch (Android). */
class LegConnectionTapTest {
    @Test fun outsideARecordedLegThereIsNoTapAndTheClientIsUntouched() = runBlocking {
        assertNull(LegConnectionTap.forCall())
        withContext(FetchLegLog()) { assertNull("a bound log with no leg on the wire taps nothing", LegConnectionTap.forCall()) }
        val client = OkHttpClient()
        assertSame(client, LegConnectionTap.client(client, null))
    }

    @Test fun insideARecordedLegTheAnsweringAddressIsNoted() = runBlocking {
        val log = FetchLegLog()
        val tap = withContext(log + FetchLegLog.Leg(VerifyLeg.Gateway)) { LegConnectionTap.forCall() }
        assertNotNull(tap)
        val call = OkHttpClient().newCall(Request.Builder().url("https://cloud-api.near.ai/v1/attestation/report").build())
        tap!!.connectEnd(call, InetSocketAddress(InetAddress.getByAddress(byteArrayOf(203.toByte(), 0, 113, 7)), 443), Proxy.NO_PROXY, Protocol.HTTP_1_1)
        assertEquals(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", remoteAddress = "203.0.113.7")), log.snapshot.legs)
        // the tapped client is the same client with a listener: its pool, dispatcher and trust are the base's
        val base = OkHttpClient()
        val tapped = LegConnectionTap.client(base, tap)
        assertSame(base.connectionPool, tapped.connectionPool)
        assertSame(base.dispatcher, tapped.dispatcher)
        assertSame(base.sslSocketFactory, tapped.sslSocketFactory)
    }

    /** End to end over loopback: the production client, inside a recorded fetch, notes both the status and the address. */
    @Test fun theProductionClientNotesTheAddressInsideARecordedFetchOnly() = runBlocking {
        ServerSocket(0).use { socket ->
            val server = Thread {
                runCatching {
                    repeat(2) {
                        socket.accept().use { s ->
                            val r = s.getInputStream().bufferedReader()
                            while (r.readLine().orEmpty().isNotEmpty()) { /* the request head */ }
                            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray()); flush() }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val url = "http://127.0.0.1:${socket.localPort}/v1/attestation/report"
            val http = AttestationService.OkHttpAttestation { OkHttpClient() }
            assertEquals(200, http(url, emptyMap()).first)   // unrecorded: no log, no tap
            val log = FetchLegLog()
            val recorded = withContext(log) { LegRecordingHttp.wrap(http, VerifyLeg.GpuNode)(url, emptyMap()) }
            assertEquals(200, recorded.first)
            assertEquals(listOf(LegRecord(VerifyLeg.GpuNode, "127.0.0.1", remoteAddress = "127.0.0.1", status = TransportStatus.Http(200))), log.snapshot.legs)
            server.join(5_000)
        }
    }
}

/** The session records each verifier's values beside its verdict (iOS SessionVerifyValuesTests). */
class SessionVerifyValuesTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val provider = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)

    private fun session(services: ConfidentialSession.Services, store: LastPassingStore? = null) =
        ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider }, services = services,
            sealedModels = SealedModels(InMemorySealedModelStore()), lastPassingStore = store)

    @Test fun aFailedFetchKeepsItsLegs() {
        val s = session(ConfidentialSession.Services(directBase = { LiveGlm53Reports.NODE }, fetchRecord = { _, _, _, _, _ ->
            FetchLegLog.current()?.note(VerifyLeg.Gateway, "cloud-api.near.ai", TransportStatus.Transport("offline"))
            throw java.net.UnknownHostException("cloud-api.near.ai")
        }))
        s.refreshAttestation()
        assertTrue("precondition: the fetch failed as before", s.attestationFetchFailed)
        assertEquals(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", status = TransportStatus.Transport("offline"))), s.verifyValues.fetch?.legs)
    }

    @Test fun aLandedFetchKeepsItsLegs() {
        val s = session(ConfidentialSession.Services(directBase = { LiveGlm53Reports.NODE }, fetchRecord = { _, _, _, _, _ ->
            FetchLegLog.current()?.note(VerifyLeg.Gateway, "cloud-api.near.ai", TransportStatus.Http(200))
            AttestationRecord.preview
        }))
        s.refreshAttestation()
        assertEquals(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", status = TransportStatus.Http(200))), s.verifyValues.fetch?.legs)
    }

    @Test fun dcapOutcomesLandWithTheVerdict() {
        val outcome = RecordDcapOutcome(gateway = DcapOutcome.DebugTD)
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true, checkDcap = { outcome }))
        s.verifyDcap(AttestationRecord.preview)
        assertEquals(DcapVerification.Failed("Debug mode is enabled"), s.dcapVerification?.gateway)
        assertEquals(DcapOutcome.DebugTD, s.verifyValues.dcap?.gateway)
        assertEquals(VerifyLeg.Gateway, s.verifyValues.dcapFailedLeg)
    }

    @Test fun theLegacySeamStillAnswersAndRecordsNothing() {
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { RecordDcapVerification(gateway = DcapVerification.Failed("Debug mode is enabled")) }))
        s.verifyDcap(AttestationRecord.preview)
        assertEquals(DcapVerification.Failed("Debug mode is enabled"), s.dcapVerification?.gateway)
        assertNull(s.verifyValues.dcap)
    }

    @Test fun aModelNodeWithNoGpuEvidenceIsRecordedAsRow47() {
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true))
        s.verifyGpu(AttestationRecord.preview.copy(modelIntelQuote = "aa", nvidiaPayload = null))
        assertEquals(NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT), s.gpuAttestation)
        assertEquals(mapOf<VerifyLeg, NrasOutcome>(VerifyLeg.Model to NrasOutcome.EvidenceAbsent), s.verifyValues.nras)
    }

    @Test fun nrasOutcomesLandWithTheVerdict() {
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true, checkNras = { _, _ -> NrasOutcome.Unreachable(TransportStatus.Transport("other")) }))
        s.verifyGpu(AttestationRecord.preview.copy(nvidiaPayload = NrasKit.nvidiaPayload, modelNonce = NrasKit.requestNonce))
        assertEquals(NrasVerification.Inconclusive("NVIDIA attestation service unreachable"), s.gpuAttestation)
        assertEquals(NrasOutcome.Unreachable(TransportStatus.Transport("other")), s.verifyValues.nras[VerifyLeg.Model])
    }

    @Test fun eachListedEnclaveKeepsItsOwnOutcome() {
        val listed = ModelCandidates.Listed(List(2) { i ->
            ModelCandidates.Enclave("i$i".toByteArray().toHex(), "c$i", "a", null, null, ModelCandidates.Result.Clean, nvidiaPayload = if (i == 0) "p0" else null) })
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true, checkNras = { _, _ -> NrasOutcome.Signature }))
        s.verifyGpu(AttestationRecord.preview.copy(nvidiaPayload = null, modelIntelQuote = null, modelCandidates = listed))
        assertEquals(mapOf(VerifyLeg.Listed(1) to NrasOutcome.Signature, VerifyLeg.Listed(2) to NrasOutcome.EvidenceAbsent), s.verifyValues.nras)
        assertEquals(NrasVerification.ListedFailed("NRAS token signature invalid"), s.gpuAttestation)
    }

    @Test fun tlsProbeValuesLandWithTheVerdict() {
        val probe = TlsProbeCheck(TlsProbeOutcome.LiveCertDiffers, fingerprint = "aa", liveSPKI = "bb", status = TransportStatus.Http(200), host = "x")
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true, checkTls = { probe }))
        s.verifyTls(provider, "https://x/v1")
        assertEquals(TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint"), s.tlsAttestation)
        assertEquals(probe, s.verifyValues.tlsProbe)
    }

    @Test fun aVerifierThatThrowsRecordsNoRow() {
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true, checkTls = { throw IllegalStateException("bug") },
            checkNras = { _, _ -> throw IllegalStateException("bug") }))
        s.verifyTls(provider, "https://x/v1")
        assertEquals(TlsAttestation.Inconclusive(ConfidentialSession.VERIFIER_ERROR), s.tlsAttestation)
        assertNull(s.verifyValues.tlsProbe)
        s.verifyGpu(AttestationRecord.preview.copy(nvidiaPayload = "p", modelNonce = "n"))
        assertEquals(NrasVerification.Inconclusive(ConfidentialSession.VERIFIER_ERROR), s.gpuAttestation)
        assertTrue(s.verifyValues.nras.isEmpty())
    }

    @Test fun aContextSwitchClearsTheValues() {
        val s = session(ConfidentialSession.Services(skipLiveAttestation = true))
        s.verifyValues = VerifyValues(tlsProbe = TlsProbeCheck(TlsProbeOutcome.LiveCertDiffers, fingerprint = "aa", liveSPKI = "bb"))
        s.clearDerivedState(resetCounts = true)
        assertEquals(VerifyValues(), s.verifyValues)
    }
}

/** Row 27: the recipe digests (iOS RecipeDigestTests). */
class RecipeDigestTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val record = AttestationRecord.preview
    private fun session(fetch: ModelLayerFetch) = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { Provider.nearAI },
        services = ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = { _, _, _ -> fetch },
            verifyManifests = { ManifestProvenance.AllVerified(emptyList(), emptyList()) }),
        sealedModels = SealedModels(InMemorySealedModelStore()))

    @Test fun aMismatchKeepsThePinnedAndTheFetchedDigest() {
        val s = session(ModelLayerFetch.HashMismatch("0".repeat(64), "1".repeat(64)))
        s.verifyImageProvenance(record)
        assertEquals("precondition: the verdict is today's", ModelLayerVerification.HASH_MISMATCH, s.modelLayerVerification)
        assertEquals(RecipeDigests("0".repeat(64), "1".repeat(64), record.modelComposeCommit!!, record.modelComposePath!!), s.verifyValues.recipe)
    }

    @Test fun aMatchKeepsTheDigestItMatched() {
        val s = session(ModelLayerFetch.Verified("services: {}\n"))
        s.verifyImageProvenance(record)
        assertEquals(record.modelFileHash, s.verifyValues.recipe?.fetched)
        assertEquals(record.modelFileHash, s.verifyValues.recipe?.pinned)
    }

    @Test fun aFetchFailureKeepsOnlyThePin() {
        val s = session(ModelLayerFetch.FetchFailed)
        s.verifyImageProvenance(record)
        assertEquals(RecipeDigests(record.modelFileHash!!, null, record.modelComposeCommit!!, record.modelComposePath!!), s.verifyValues.recipe)
    }
}

/** nearai-last-passing.json (iOS LastPassingStoreTests). */
class LastPassingStoreTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val now = 1_800_000_000.0
    private fun makeStore(at: Double = now): Pair<LastPassingStore, File> {
        val file = File.createTempFile("last-passing-", ".json").also { it.delete(); it.deleteOnExit() }
        return LastPassingStore(LastPassingFile.OnDisk(file), nowEpochSeconds = { at }, recording = true) to file
    }

    private fun entry(at: Double): LastPassing {
        val record = AttestationRecord.preview.copy(fetchValues = FetchValues(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", "203.0.113.7", TransportStatus.Http(200)))))
        val values = VerifyValues(fetch = record.fetchValues, tlsProbe = TlsProbeCheck(TlsProbeOutcome.Verified, fingerprint = "ab", liveSPKI = "ab", remoteAddress = "198.51.100.9"))
        return LastPassing.of(record, values, null, at)
    }

    @Test fun anEntryRoundTripsUnderItsKey() {
        val (store, file) = makeStore()
        val e = entry(now)
        store.record(e, "Cloud-API.near.ai", "Z-AI/GLM-5.3-Flash")
        assertEquals(e, store.entry("cloud-api.near.ai", "z-ai/glm-5.3-flash"))
        assertEquals("cloud-api.near.ai|z-ai/glm-5.3-flash", LastPassingStore.key("Cloud-API.near.ai", "Z-AI/GLM-5.3-Flash"))
        assertEquals("ab", e.modelNodeTLSKey)
        assertEquals(AttestationRecord.preview.gatewayTLS?.fingerprint, e.gatewayQuoteKey)
        assertTrue(e.recipe?.startsWith(AttestationRecord.preview.modelFileHash!!) == true)
        file.delete()
    }

    @Test fun itHoldsNoAddressAndNoNonce() {
        val (store, file) = makeStore()
        store.record(entry(now), "cloud-api.near.ai", "m")
        val text = file.readText()
        assertFalse(text.contains("203.0.113.7") || text.contains("198.51.100.9"))
        for (nonce in listOfNotNull(AttestationRecord.preview.gatewayNonce, AttestationRecord.preview.modelNonce, AttestationRecord.preview.gpuNonce).filter { it.isNotEmpty() })
            assertFalse(text.contains(nonce))
        file.delete()
    }

    @Test fun entriesOlderThan30DaysAreDroppedOnRead() {
        val (store, file) = makeStore()
        store.record(entry(now - 31 * 86_400), "h", "old")
        store.record(entry(now - 29 * 86_400), "h", "new")
        assertEquals(listOf("h|new"), store.entries().keys.sorted())
        file.delete()
    }

    @Test fun atMost64EntriesLeastRecentlyWrittenFirstOut() {
        val (store, file) = makeStore()
        for (i in 0 until 65) store.record(entry(now + (i - 100)), "h", "m$i")
        val all = store.entries()
        assertEquals(64, all.size)
        assertNull(all["h|m0"])
        assertNotNull(all["h|m64"])
        file.delete()
    }

    @Test fun removingAProviderDropsItsHostOnly() {
        val (store, file) = makeStore()
        store.record(entry(now), "cloud-api.near.ai", "a")
        store.record(entry(now), "other.example", "b")
        store.drop("cloud-api.near.ai")
        assertEquals(listOf("other.example|b"), store.entries().keys.sorted())
        store.drop("other.example")
        assertFalse("the last host's drop removes the file", file.exists())
    }

    @Test fun anUnreadableFileReadsAsEmpty() {
        val (store, file) = makeStore()
        file.writeText("not json")
        assertTrue(store.entries().isEmpty())
        file.delete()
    }

    @Test fun differencesNameTheCompareFields() {
        val a = entry(now)
        val b = a.copy(modelKey = "00", tcbStatus = "revoked")
        assertEquals(listOf("modelKey", "tcbStatus"), b.differences(a))
        assertTrue(a.differences(a).isEmpty())
    }

    /** Written only for an ok verdict with nothing pending, once per record; writing it changes nothing the gate reads. */
    @Test fun onlyAnOkVerdictWithNothingPendingIsWrittenOncePerRecord() {
        var writes = 0
        val file = File.createTempFile("last-passing-", ".json").also { it.delete(); it.deleteOnExit() }
        val counting = object : LastPassingFile {
            val inner = LastPassingFile.OnDisk(file)
            override fun read() = inner.read()
            override fun write(data: ByteArray) { writes++; inner.write(data) }
            override fun remove() = inner.remove()
        }
        val store = LastPassingStore(counting, recording = true)
        // near.ai's tier list seen, as iOS's seeTierListForTests: an unknown tier is a pending verdict
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val s = SendGateRuleTest().baselineSessionWithStore(store)
        val provider = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)
        val policy = s.sendPolicy
        s.rememberIfPassing(isOk = false, provider)
        waitForWrites { writes > 0 }
        assertEquals("not ok: nothing written", 0, writes)
        s.rememberIfPassing(isOk = true, provider)
        waitForWrites { writes > 0 }
        assertEquals(1, writes)
        s.rememberIfPassing(isOk = true, provider)
        waitForWrites { writes > 1 }
        assertEquals("once per record", 1, writes)
        val host = java.net.URI(provider.openAIBaseUrl!!).host
        assertEquals(AttestationRecord.preview.gatewayTLS?.peerSPKI, store.entry(host, provider.model)?.gatewayServedKey)
        assertEquals("writing it changed nothing the gate reads", policy, s.sendPolicy)
        file.delete()
    }

    @Test fun aPendingVerdictIsNeverWritten() {
        var writes = 0
        val counting = object : LastPassingFile {
            override fun read(): ByteArray? = null
            override fun write(data: ByteArray) { writes++ }
            override fun remove() {}
        }
        val provider = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)
        NearAIModelCatalog.recordTiers(mapOf(provider.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        // DCAP still checking: a seam that never answers keeps its job alive, as a live check does until Intel answers
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider },
            services = ConfidentialSession.Services(skipLiveAttestation = true, checkDcap = { kotlinx.coroutines.awaitCancellation() }),
            sealedModels = SealedModels(InMemorySealedModelStore()), lastPassingStore = LastPassingStore(counting))
        s.attestation = AttestationRecord.preview
        s.verifyDcap(AttestationRecord.preview)
        assertTrue("precondition: a verdict is pending", s.verdictsPending)
        s.rememberIfPassing(isOk = true, provider)
        waitForWrites { writes > 0 }
        assertEquals(0, writes)
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * Audit L4: the file names the near.ai host and model used and when, for 30 days, and nothing reads it yet. The app's
     * store (no [LastPassingStore.recording]) writes nothing for an ok verdict: the write is held until the card that uses it.
     */
    @Test fun theAppsStoreWritesNothingUntilACardReadsIt() {
        var writes = 0
        val counting = object : LastPassingFile {
            override fun read(): ByteArray? = null
            override fun write(data: ByteArray) { writes++ }
            override fun remove() {}
        }
        val store = LastPassingStore(counting)
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val s = SendGateRuleTest().baselineSessionWithStore(store)
        val provider = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)
        s.rememberIfPassing(isOk = true, provider)
        store.record(entry(now), "cloud-api.near.ai", "m")
        waitForWrites { writes > 0 }
        assertEquals("a held store wrote", 0, writes)
    }

    /** Audit L4: delete all chats clears the file, and a write queued before the clear never lands after it. */
    @Test fun aClearRemovesTheFileAndAWriteQueuedBeforeItNeverLands() {
        val (store, file) = makeStore()
        store.record(entry(now), "cloud-api.near.ai", "a")
        val queued = store.ticket()                 // the session queues its write under this ticket...
        store.clear()                               // ...delete all chats runs first
        assertFalse("the clear left the file", file.exists())
        store.record(entry(now), "cloud-api.near.ai", "b", queued)   // ...then the queued write runs
        assertFalse("a write queued before the clear landed after it", file.exists())
        assertTrue(store.entries().isEmpty())
        store.record(entry(now), "cloud-api.near.ai", "c", store.ticket())
        assertEquals("a write queued after the clear is written", listOf("cloud-api.near.ai|c"), store.entries().keys.sorted())
        file.delete()
    }

    /** Audit L4: the same for a provider's removal — a write queued before the drop does not put the host back. */
    @Test fun aWriteQueuedBeforeADropNeverLands() {
        val (store, file) = makeStore()
        store.record(entry(now), "cloud-api.near.ai", "a")
        val queued = store.ticket()
        store.drop("cloud-api.near.ai")
        store.record(entry(now), "cloud-api.near.ai", "a", queued)
        assertTrue(store.entries().isEmpty())
        file.delete()
    }

    /** Audit L3: removing one of two setups on the same near.ai host keeps the other's last passing record. */
    @Test fun removingOneOfTwoSetupsOnAHostKeepsTheOthersRecord() {
        val (store, file) = makeStore()
        store.record(entry(now), "cloud-api.near.ai", "kept-model")
        val removed = "https://cloud-api.near.ai/v1"
        val kept = listOf<String?>("https://Cloud-API.near.ai/v1", "https://other.example/v1")
        LastPassingStore.hostReleased(removed, kept)?.let(store::drop)
        assertEquals("the kept setup's record was dropped", listOf("cloud-api.near.ai|kept-model"), store.entries().keys.sorted())
        assertEquals("the host's last setup releases it", "cloud-api.near.ai", LastPassingStore.hostReleased(removed, listOf("https://other.example/v1", null)))
        assertNull("no base URL, nothing to drop", LastPassingStore.hostReleased(null, emptyList()))
        file.delete()
    }

    private fun waitForWrites(done: () -> Boolean) { repeat(50) { if (done()) return; Thread.sleep(10) } }
}

/** When a verdict may be remembered as passing (iOS TrustVerdict.isOk; Android reads it off the verdict and the summary). */
class LastPassingRuleTest {
    private val healthy = TrustVerdict.Input(attestationState = AttestationState.OK, modelName = "glm", providerDisplayName = "near.ai",
        e2eeKeyBound = true, listedEnclaves = KeyCustodyCopy.Listed.CHECKED, provenanceState = StepState.DONE, hasSigningAddress = true)

    @Test fun aGreenAllowedVerdictWithEveryCheckPassedIsOk() {
        val v = TrustVerdict.make(healthy)
        assertEquals("precondition: green", TrustChipMode.VERIFIED, v.chipMode)
        assertTrue("${v.everydayClaims.map { it.id to it.status }}", LastPassingRule.isOk(v, chainHalted = false, everyCheckPassed = true))
    }

    @Test fun anythingShortOfThatIsNot() {
        val v = TrustVerdict.make(healthy)
        assertFalse("a halted chain", LastPassingRule.isOk(v, chainHalted = true, everyCheckPassed = true))
        assertFalse("a check short of passed (the summary)", LastPassingRule.isOk(v, chainHalted = false, everyCheckPassed = false))
        assertFalse("still verifying", LastPassingRule.isOk(TrustVerdict.make(healthy.copy(attestationState = AttestationState.VERIFYING)), false, true))
        assertFalse("an ask", LastPassingRule.isOk(TrustVerdict.make(healthy.copy(requiresConfirmation = true)), false, true))
        assertFalse("a hard block", LastPassingRule.isOk(TrustVerdict.make(healthy.copy(requiresConfirmation = true, degradeIsHardFailure = true)), false, true))
        assertFalse("listed enclaves still checking: the seal step is pending", LastPassingRule.isOk(TrustVerdict.make(healthy.copy(listedEnclaves = KeyCustodyCopy.Listed.CHECKING)), false, true))
        assertFalse("a reply that didn't check out", LastPassingRule.isOk(TrustVerdict.make(healthy.copy(mismatchedResponseCount = 1)), false, true))
    }
}
