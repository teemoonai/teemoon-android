package ai.teemoon.nearai

import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.sigstore.CurrentTrustedRoot
import ai.teemoon.sigstore.TrustedRootKeeper
import ai.teemoon.sigstore.TrustedRootStore
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking

class SigstoreModuleTest {
    private val module = "kotlin/sigstore/"
    private val sources = module + "src/main/kotlin/ai/teemoon/sigstore/"
    private val sdk = "kotlin/sdk/src/main/kotlin/ai/teemoon/nearai/"

    @Test fun theJsonReaderIsTheSdks() {
        for (file in listOf("GoJson.kt", "RawJson.kt")) {
            val own = TestFiles.file(sdk + "json/" + file).readText().replaceFirst("package ai.teemoon.nearai.json\n", "package ai.teemoon.sigstore.shared\n")
            assertEquals(own, TestFiles.file(sources + "shared/" + file).readText(), file)
        }
    }

    @Test fun theExcerptsAreTheSdks() {
        val own = TestFiles.file(sdk + "crypto/Bytes.kt").readText()
        val pieces = ArrayList<ArrayList<String>>()
        for (line in TestFiles.file(sources + "shared/Excerpts.kt").readLines()) {
            if (line.startsWith("    ")) (pieces.lastOrNull() ?: ArrayList<String>().also { pieces.add(it) }).add(line) else pieces.add(ArrayList())
        }
        val functions = pieces.filter { it.isNotEmpty() }
        assertTrue(functions.size >= 9, "${functions.size}")
        for (piece in functions) assertTrue(piece.joinToString("\n", postfix = "\n") in own, piece[0])
    }

    @Test fun theModuleStandsAlone() {
        val files = TestFiles.file(sources).walk().filter { it.extension == "kt" }.toList()
        assertTrue(files.size >= 12)
        for (file in files) {
            val text = file.readText()
            assertTrue("ai.teemoon.nearai" !in text, file.name)
            for (line in text.lines().filter { it.startsWith("import ") }) assertTrue(Regex("import (ai\\.teemoon\\.sigstore|org\\.bouncycastle|java|kotlin|kotlinx\\.coroutines)\\..*").matches(line), "${file.name}: $line")
        }
        fun libraries(path: String) = Regex("(org\\.bouncycastle|org\\.jetbrains\\.kotlinx:kotlinx-coroutines-core):[^\"]+").findAll(TestFiles.file(path).readText()).map { it.value }.toSet()
        assertEquals(2, libraries(module + "build.gradle.kts").size)
        assertTrue(libraries("kotlin/sdk/build.gradle.kts").containsAll(libraries(module + "build.gradle.kts")))
        assertEquals(TestFiles.file("LICENSE").readText(), TestFiles.file(module + "LICENSE").readText())
        for (file in listOf("nearai-inference-sdk.LICENSE", "sigstore-root-signing.LICENSE", "sigstore-browser.LICENSE")) assertEquals(TestFiles.file("licenses/$file").readText(), TestFiles.file(module + "licenses/$file").readText())
    }

    @Test fun thePinnedRootsUsableEntriesAreRead() = assertEquals("SigstoreTrustedRoot(2 authorities, 2 logs)", SigstoreTrustedRoot.pinned.toString())
}

class SigstoreRootUpdatesTest {
    private val folder = "verifier-fixtures/sigstore-root-signing/"
    private val host = "https://tuf-repo-cdn.sigstore.dev/"
    private val target = TestFiles.file(folder + "targets").list()!!.single()
    private val names = listOf("17.root.json", "timestamp.json", "166.snapshot.json", "14.targets.json", "targets/$target")
    private val digest = "sha256:91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"
    private val policy = ImageProvenancePolicy("nearai/compose-manager", ".github/workflows/build.yml")
    private val bundle = TestFiles.file("test-fixtures/provenance/compose-manager-launcher.bundle.json").readBytes()
    private val now = Instant.ofEpochSecond(1_798_110_000)

    private class Store : SigstoreRootStore {
        override val name = UUID.randomUUID().toString()
        private var state: ByteArray? = null
        override suspend fun load(): ByteArray? = state
        override suspend fun save(state: ByteArray) {
            this.state = state
        }
    }

    private var isOnline = true

    private val sigstore = ScriptedTransport { request ->
        val file = TestFiles.root.resolve(folder + request.url.removePrefix(host))
        if (file.isFile) TransportResponse(200, body = file.readBytes()) else TransportResponse(404)
    }

    private val switched = object : HttpTransport by sigstore {
        override suspend fun send(request: TransportRequest): TransportResponse = if (isOnline) sigstore.send(request) else throw IOException("offline")
    }

    private val nobody = ScriptedTransport { throw IOException("nobody is asked") }
    private fun refusal(call: suspend () -> Any?): NearAIException = runBlocking { assertFailsWith<NearAIException> { call() } }

    private suspend fun <T> eventually(clock: FixedClock, wanted: (T) -> Boolean, check: suspend () -> T): T {
        repeat(60) {
            check().let { if (wanted(it)) return it }
            clock.advance(60.seconds)
        }
        return check()
    }

    @Test fun nothingIsAskedWithoutTheSetting() = runBlocking<Unit> {
        assertNull(SdkEnvironment.default.sigstoreRootUpdates)
        assertFalse(SigstoreRootDownload.HOST in NearAIHosts.hostNames())
        val verified = ImageProvenanceVerifier(environment = SdkEnvironment(nobody)).verifyImageProvenance(listOf(bundle), digest, policy)
        assertEquals(SigstoreRootSource.BUILT_IN to false, verified.trustedRootSource to verified.isTrustedRootStale)
        assertTrue(nobody.requests.isEmpty())
    }

    @OptIn(SdkClockApi::class)
    @Test fun aProofIsCheckedUnderTheUpdatedRoot() = runBlocking<Unit> {
        val clock = FixedClock(now)
        val environment = SdkEnvironment(nobody, clock, sigstoreRootUpdates = SigstoreRootUpdates(Store(), switched))
        val verifier = ImageProvenanceVerifier(environment = environment)
        assertEquals(mapOf<String, Any>("sigstore" to "bundle_invalid"), refusal { verifier.verifyImageProvenance(listOf("{}".toByteArray()), digest, policy) }.details)
        assertTrue(sigstore.requests.isEmpty())
        var verified = eventually(clock, { it.trustedRootSource == SigstoreRootSource.UPDATED }) { verifier.verifyImageProvenance(listOf(bundle), digest, policy) }
        assertEquals(SigstoreRootSource.UPDATED to false, verified.trustedRootSource to verified.isTrustedRootStale)
        assertEquals(names.map { host + it }, sigstore.requests.map { it.url })
        for (request in sigstore.requests) {
            assertTrue(request.method == "GET" && request.body == null && request.purpose == RequestPurpose.PROVENANCE)
            assertEquals(HttpHeaders.of("User-Agent" to "tuf", "Accept" to "*/*", "Accept-Language" to "*", "Accept-Encoding" to "identity"), request.headers)
        }
        val other = ImageProvenancePolicy("nearai/another", policy.workflow)
        assertEquals(mapOf<String, Any>("sigstore" to "identity_mismatch", "trusted_root" to "updated"), refusal { verifier.verifyImageProvenance(listOf(bundle), digest, other) }.details)
        isOnline = false
        clock.advance(8.days)
        verified = eventually(clock, { it.isTrustedRootStale }) { verifier.verifyImageProvenance(listOf(bundle), digest, policy) }
        assertEquals(SigstoreRootSource.UPDATED to true, verified.trustedRootSource to verified.isTrustedRootStale)
        assertEquals("stale", refusal { verifier.verifyImageProvenance(listOf(bundle), digest, other) }.details["trusted_root"])
        val given = ImageProvenanceVerifier(ProvenanceOptions(trustedRoot = SigstoreTrustedRoot.pinned), environment)
        verified = given.verifyImageProvenance(listOf(bundle), digest, policy)
        assertEquals(SigstoreRootSource.GIVEN to false, verified.trustedRootSource to verified.isTrustedRootStale)
        assertTrue(sigstore.requests.size == 5 && nobody.requests.isEmpty())
    }

    @OptIn(SdkClockApi::class)
    @Test fun aStoreThatFailsIsToldAndIsNoError() = runBlocking<Unit> {
        val full = object : SigstoreRootStore {
            override val name = UUID.randomUUID().toString()
            override suspend fun load(): ByteArray? = null
            override suspend fun save(state: ByteArray) = throw IOException("full")
        }
        val clock = FixedClock(now)
        val verifier = ImageProvenanceVerifier(environment = SdkEnvironment(sigstore, clock, sigstoreRootUpdates = SigstoreRootUpdates(full, sigstore)))
        val verified = eventually(clock, { it.isTrustedRootStoreFailing }) { verifier.verifyImageProvenance(listOf(bundle), digest, policy) }
        assertTrue(verified.trustedRootSource == SigstoreRootSource.BUILT_IN && !verified.isTrustedRootStale && verified.isTrustedRootStoreFailing)
        val other = ImageProvenancePolicy("nearai/another", policy.workflow)
        val details = refusal { verifier.verifyImageProvenance(listOf(bundle), digest, other) }.details
        assertEquals(mapOf<String, Any>("sigstore" to "identity_mismatch", "trusted_root" to "built_in", "trusted_root_store" to "failing"), details)
        assertTrue(sigstore.requests.isEmpty())
    }

    @OptIn(SdkClockApi::class)
    @Test fun theAppsKeeperAndTheSdksAskAsOne() = runBlocking<Unit> {
        val store = Store()
        val clock = FixedClock(now)
        val shared = object : TrustedRootStore {
            override val name = store.name
            override suspend fun load() = store.load()
            override suspend fun save(state: ByteArray) = store.save(state)
        }
        val keeper = TrustedRootKeeper(SigstoreRootDownload(sigstore)::contents, shared)
        assertEquals(CurrentTrustedRoot.Source.UPDATED, eventually(clock, { it == CurrentTrustedRoot.Source.UPDATED }) { keeper.withRoot(clock.now()) { it.source } })
        val environment = SdkEnvironment(sigstore, clock, sigstoreRootUpdates = SigstoreRootUpdates(store, sigstore))
        val verified = ImageProvenanceVerifier(environment = environment).verifyImageProvenance(listOf(bundle), digest, policy)
        assertEquals(SigstoreRootSource.UPDATED, verified.trustedRootSource)
        assertEquals(5, sigstore.requests.size)
    }

    @Test fun onlySigstoresHostIsAskedAndNoRedirectFollowed() = runBlocking<Unit> {
        val transport = ScriptedTransport { request ->
            when (request.url.substringAfterLast('/')) {
                "gone" -> TransportResponse(404)
                "elsewhere" -> TransportResponse(302, HttpHeaders.of("Location" to "https://elsewhere.example.test/"))
                "busy" -> TransportResponse(503)
                else -> TransportResponse(200, body = "12345678".toByteArray())
            }
        }
        val download = SigstoreRootDownload(transport)
        for (url in listOf(
            "http://tuf-repo-cdn.sigstore.dev/a", "https://tuf-repo-cdn.sigstore.dev.example.test/a", "https://elsewhere.example.test/a", "https://tuf-repo-cdn.sigstore.dev:8443/a",
            "https://user@tuf-repo-cdn.sigstore.dev/a", "https://tuf-repo-cdn.sigstore.dev@elsewhere.example.test/a", "https://tuf-repo-cdn.sigstore.dev/a?b", "https://tuf-repo-cdn.sigstore.dev/a#b",
        )) assertEquals(ErrorCode.API_INVALID_INPUT, refusal { download.contents(url, 10) }.code, url)
        assertTrue(transport.requests.isEmpty())
        assertEquals("12345678", String(download.contents(host + "a", 8)!!))
        assertNull(download.contents(host + "gone", 8))
        assertEquals(302, refusal { download.contents(host + "elsewhere", 8) }.details["status"])
        assertTrue(refusal { download.contents(host + "busy", 8) }.isRetryable)
        assertEquals(ErrorCode.API_BODY_TOO_LARGE, refusal { download.contents(host + "a", 7) }.code)
        assertTrue(transport.requests.size == 5 && transport.requests.all { it.maxResponseBytes <= 8 })
    }
}
