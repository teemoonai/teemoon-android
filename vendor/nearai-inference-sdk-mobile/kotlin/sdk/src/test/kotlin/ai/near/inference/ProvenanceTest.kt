package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.testing.BlockingTransport
import ai.near.inference.testing.FixedClock
import ai.near.sigstore.*
import ai.near.sigstore.CurrentTrustedRoot
import ai.near.sigstore.TrustedRootKeeper
import ai.near.sigstore.TrustedRootStore
import java.io.IOException
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class ScriptedTransport(private val answer: (TransportRequest) -> TransportResponse) : HttpTransport {
    val requests = ArrayList<TransportRequest>()

    override suspend fun send(request: TransportRequest): TransportResponse {
        synchronized(requests) { requests.add(request) }
        val response = answer(request)
        if (response.body.size > request.maxResponseBytes) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE, mapOf("limit" to request.maxResponseBytes))
        return response
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("not used")
}

class ProvenanceTest {
    private val digest = "sha256:" + "ab".repeat(32)
    private val fixtureRoot = SigstoreTrustedRoot.fromJson(TestFiles.file("test-fixtures/provenance/trusted-root.json").readBytes())

    private fun verifier(transport: HttpTransport, apiUrl: String? = "http://github.test", token: String? = null, root: SigstoreTrustedRoot? = null) =
        ImageProvenanceVerifier(ProvenanceOptions(apiUrl, root, token), SdkEnvironment(transport = transport))

    private fun codeOf(call: suspend () -> Any?): NearAIException = runBlocking { assertFailsWith<NearAIException> { call() } }

    private fun query(url: String, name: String): String? =
        url.substringAfter('?', "").split("&").firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    @Test fun thePinnedRootIsUpstreamsFile() {
        val file = TestFiles.file("test-fixtures/provenance/trusted-root.json").readBytes()
        assertContentEquals(file, TrustedRoot.builtInJson)
        assertEquals(SigstoreTrustedRoot.pinned, fixtureRoot)
    }

    private class SignedFixture(val file: String, val digest: String, val policy: ImageProvenancePolicy)

    private val signedFixtures = TestFiles.json("test-fixtures/mobile/derived/provenance/upstream-fixtures.json").jsonObject.getValue("fixtures").jsonArray.map {
        val fixture = it.jsonObject
        val p = fixture.getValue("policy").jsonObject
        fun text(name: String) = p[name]?.jsonPrimitive?.content
        SignedFixture(
            fixture.getValue("file").jsonPrimitive.content, fixture.getValue("digest").jsonPrimitive.content,
            ImageProvenancePolicy(text("repository")!!, text("workflow")!!, text("ref"), text("commit"), text("signer_identity")),
        )
    }

    @Test fun signedProvenanceFixtures() = runBlocking<Unit> {
        val provenance = verifier(BlockingTransport(), root = fixtureRoot)
        for (fixture in signedFixtures) {
            val bundle = TestFiles.file("test-fixtures/provenance/${fixture.file}").readBytes()
            val verified = provenance.verifyImageProvenance(listOf(bundle), fixture.digest, fixture.policy)
            assertEquals(fixture.policy.repository, verified.repository, fixture.file)
            assertEquals(fixture.digest, verified.digest)
            assertEquals(ImageProvenanceVerifier.GITHUB_ACTIONS_ISSUER, verified.issuer)
            assertEquals("https://slsa.dev/provenance/v1", verified.predicateType)
            val p = fixture.policy
            val wrongSource = ImageProvenancePolicy("attacker/repo", p.workflow, p.ref, p.commit, p.signerIdentity)
            assertEquals(ErrorCode.PROVENANCE_VERIFICATION_FAILED, codeOf { provenance.verifyImageProvenance(listOf(bundle), fixture.digest, wrongSource) }.code, "wrong source accepted")
            val wrongCommit = ImageProvenancePolicy(p.repository, p.workflow, p.ref, "0".repeat(40), p.signerIdentity)
            assertEquals(ErrorCode.PROVENANCE_VERIFICATION_FAILED, codeOf { provenance.verifyImageProvenance(listOf(bundle), fixture.digest, wrongCommit) }.code, "wrong commit accepted")
            val wrongDigest = codeOf { provenance.verifyImageProvenance(listOf(bundle), "sha256:" + "0".repeat(64), p) }
            assertEquals(ErrorCode.PROVENANCE_VERIFICATION_FAILED, wrongDigest.code, "wrong digest accepted")
            assertEquals("subject_mismatch", wrongDigest.details["sigstore"])
        }
    }

    @Test fun theFirstFixtureNamesItsSource() = runBlocking<Unit> {
        val fixture = signedFixtures[0]
        val bundle = TestFiles.file("test-fixtures/provenance/${fixture.file}").readBytes()
        val verified = verifier(BlockingTransport()).verifyImageProvenance(listOf("{}".toByteArray(), bundle), fixture.digest, fixture.policy)
        assertEquals(".github/workflows/build.yml", verified.workflow)
        assertTrue(verified.ref.startsWith("refs/"))
        assertEquals("https://github.com/nearai/compose-manager/.github/workflows/build.yml@${verified.ref}", verified.certificateIdentity)
        assertTrue(Regex("^[0-9a-f]{40}$").matches(verified.commit))
    }

    @Test fun anSlsaV02PredicateMustNameTheSourceTheWorkflowAndTheCommit() {
        val made = "test-fixtures/mobile/derived/provenance/"
        val root = SigstoreTrustedRoot.fromJson(TestFiles.file(made + "trusted-root.json").readBytes()).data
        val verified = Verifier(root).verifyDigest(
            SigstoreBundle.fromJson(TestFiles.file(made + "good-slsa-v02.bundle.json").readBytes()),
            Hex.decode("5f6d0f3b4c1e2a9d8b7c6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b")!!, VerificationPolicy.gitHubWorkflow("example/app", ".github/workflows/release.yml"),
        )
        val payload = (verified.content as VerifiedBundle.Content.Statement).json
        val provenance = verifier(BlockingTransport())
        fun check(statement: String) = provenance.checkImageStatement(statement, verified, digest, ImageProvenancePolicy("example/app", ".github/workflows/release.yml"))
        assertEquals("https://slsa.dev/provenance/v0.2", check(payload).predicateType)
        for ((from, to) in listOf(
            "\"entryPoint\":\".github/workflows/release.yml\"" to "\"entryPoint\":\".github/workflows/other.yml\"",
            "\"entryPoint\":\".github/workflows/release.yml\"," to "",
            "github.com/example/app@" to "github.com/example/other@",
            "@refs/tags/v1.2.3\"" to "@refs/tags/v1.2.4\"",
            "\"sha1\":\"0123" to "\"sha1\":\"1123",
        )) {
            val changed = payload.replace(from, to)
            check(changed != payload) { from }
            assertEquals(BundleRefusal.SOURCE_MISMATCH, assertFailsWith<BundleRefusedException>(to) { check(changed) }.refusal, "$from to $to")
        }
    }

    @Test fun aSignatureOverAFileIsNoAttestationOfAnImage() {
        val file = Bytes.sha256("a file somebody signed\n".toByteArray())
        for ((files, name) in listOf("sigstore/" to "good", "sigstore-timestamps/" to "file-good", "sigstore-timestamps/" to "file-good-v1")) {
            val bundle = TestFiles.file("test-fixtures/mobile/derived/$files$name.bundle.json").readText()
            val root = SigstoreTrustedRoot.fromJson(TestFiles.file("test-fixtures/mobile/derived/${files}trusted-root.json").readBytes())
            val signer = VerificationPolicy.gitHubWorkflow("example/app", ".github/workflows/release.yml")
            assertTrue(Verifier(root.data).verifyDigest(SigstoreBundle.fromJson(bundle.toByteArray()), file, signer).content === VerifiedBundle.Content.ArtifactSignature)
            for (text in listOf(bundle, bundle.replace("hashedrekord", "dsse"), bundle.replaceFirst("\"messageSignature\"", "\"dsseEnvelope\": {}, \"messageSignature\""), "{\"messageSignature\": null}")) {
                val error = codeOf {
                    verifier(BlockingTransport(), root = root).verifyImageProvenance(listOf(text.toByteArray()), "sha256:" + Hex.encode(file), ImageProvenancePolicy("example/app", ".github/workflows/release.yml"))
                }
                assertTrue(error.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && error.details["sigstore"] == "bundle_unsupported", "${error.details} for ${text.take(80)}")
            }
        }
    }

    @Test fun aDigestIs32BytesBeforeABundleIsRead() {
        val policy = ImageProvenancePolicy("example/app", ".github/workflows/release.yml")
        for (length in listOf(0, 62, 63, 65, 66)) {
            assertEquals(ErrorCode.INPUT_INVALID, codeOf { verifier(BlockingTransport()).verifyImageProvenance(listOf("not a bundle".toByteArray()), "sha256:" + "0".repeat(length), policy) }.code, "$length")
        }
    }

    @Test fun aTimePastWhatNanosecondsHoldIsRefused() {
        val good = TestFiles.file("test-fixtures/mobile/derived/provenance/good.bundle.json").readText()
        val root = SigstoreTrustedRoot.fromJson(TestFiles.file("test-fixtures/mobile/derived/provenance/trusted-root.json").readBytes())
        val policy = ImageProvenancePolicy("example/app", ".github/workflows/release.yml")
        for (time in listOf("9223372036", "9223372037", "10000000000", "999999999999999999")) {
            val bundle = good.replace("\"integratedTime\": \"1783918860\"", "\"integratedTime\": \"$time\"")
            check(bundle != good)
            val error = codeOf {
                verifier(BlockingTransport(), root = root)
                    .verifyImageProvenance(listOf(bundle.toByteArray()), "sha256:5f6d0f3b4c1e2a9d8b7c6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b", policy)
            }
            assertTrue(error.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && error.details["sigstore"] == "log_entry_invalid", "$time: $error ${error.details}")
        }
    }

    @Test fun aCertificateTimeThatIsNotDigitsIsARefusedBundleNotAThrow() {
        val good = TestFiles.file("test-fixtures/mobile/derived/provenance/good.bundle.json").readText()
        val root = SigstoreTrustedRoot.fromJson(TestFiles.file("test-fixtures/mobile/derived/provenance/trusted-root.json").readBytes())
        val policy = ImageProvenancePolicy("example/app", ".github/workflows/release.yml")
        val digest = "sha256:5f6d0f3b4c1e2a9d8b7c6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b"
        val encoded = Regex("\"rawBytes\": \"([^\"]+)\"").find(good)!!.groupValues[1]
        val der = java.util.Base64.getDecoder().decode(encoded)
        val at = (0 until der.size - 1).first { der[it] == 0x17.toByte() && der[it + 1] == 0x0d.toByte() }
        for (text in listOf("ZZ0101000000Z", "26071305000ZZ", "2607130500000", "+60713050000Z", "26 713050000Z")) {
            val patched = der.copyOf()
            text.toByteArray().copyInto(patched, at + 2)
            val bundle = good.replace(encoded, java.util.Base64.getEncoder().encodeToString(patched))
            check(bundle != good)
            val error = codeOf { verifier(BlockingTransport(), root = root).verifyImageProvenance(listOf(bundle.toByteArray()), digest, policy) }
            assertTrue(error.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && error.details["sigstore"] != null, "$text: $error ${error.details}")
            val verified = kotlinx.coroutines.runBlocking {
                verifier(BlockingTransport(), root = root).verifyImageProvenance(listOf(bundle.toByteArray(), good.toByteArray()), digest, policy)
            }
            assertEquals(digest, verified.digest, text)
        }
    }

    @Test fun aPageThatNeverEndsIsEndedByItsBudget() = kotlinx.coroutines.runBlocking<Unit> {
        val neverAnswers = object : HttpTransport {
            override suspend fun send(request: TransportRequest): TransportResponse = kotlinx.coroutines.awaitCancellation()
            override suspend fun stream(request: TransportRequest): TransportStreamingResponse = kotlinx.coroutines.awaitCancellation()
        }
        val clock = ai.near.inference.testing.FixedClock()
        val environment = SdkEnvironment(transport = neverAnswers, clock = clock, caches = VerifiedCaches(clock))
        val provenance = ImageProvenanceVerifier(ProvenanceOptions("http://github.test", null, null), environment)
        val fetching = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
            assertFailsWith<NearAIException> { provenance.fetchImageProvenance("nearai/compose-manager", "sha256:" + "ab".repeat(32)) }
        }
        kotlinx.coroutines.withTimeout(60_000) { while (clock.pendingWaits != 1) kotlinx.coroutines.delay(1) }
        clock.advance(environment.timeouts.provenance - kotlin.time.Duration.parse("1ms"))
        assertEquals(1, clock.pendingWaits, "the budget ended early")
        clock.advance(kotlin.time.Duration.parse("1ms"))
        val error = kotlinx.coroutines.withTimeout(60_000) { fetching.await() }
        assertTrue(error.code == ErrorCode.API_TRANSPORT_FAILED && error.details["reason"] == "timeout" && error.isRetryable, "$error ${error.details}")
    }

    @Test fun malformedInputIsRefusedBeforeAnything() {
        val provenance = verifier(BlockingTransport())
        val policy = ImageProvenancePolicy("nearai/compose-manager", ".github/workflows/build.yml")
        assertEquals(ErrorCode.INPUT_INVALID, codeOf { provenance.verifyImageProvenance(emptyList(), "sha256:abc", policy) }.code)
        assertEquals(ErrorCode.INPUT_INVALID, codeOf { provenance.verifyImageProvenance(emptyList(), digest, ImageProvenancePolicy("../x", "w")) }.code)
        assertEquals(ErrorCode.INPUT_INVALID, codeOf { provenance.verifyImageProvenance(emptyList(), digest, ImageProvenancePolicy("a/b", "")) }.code)
        assertEquals(ErrorCode.INPUT_INVALID, codeOf { provenance.verifyImageProvenance(emptyList(), digest, ImageProvenancePolicy("a/b", "w", commit = "abc")) }.code)
        val none = codeOf { provenance.verifyImageProvenance(emptyList(), digest, policy) }
        assertEquals(ErrorCode.PROVENANCE_VERIFICATION_FAILED, none.code)
        assertNull(none.details["sigstore"])
        assertEquals(ErrorCode.INPUT_INVALID, codeOf { SigstoreTrustedRoot.fromJson("{}".toByteArray()) }.code)
    }

    @Test fun apiUrlRejectsEmptyQuery() {
        val transport = BlockingTransport()
        for (url in listOf("http://github.test/github?", "http://github.test/x?a=b", "http://user@github.test", "http://github.test/#f", "ftp://github.test", "github.test")) {
            val error = codeOf { verifier(transport, apiUrl = url).fetchImageProvenance("nearai/compose-manager", digest) }
            assertEquals(ErrorCode.API_INVALID_INPUT, error.code, url)
            assertEquals("github_api_url", error.details["field"])
        }
        assertEquals(ErrorCode.API_INVALID_INPUT, codeOf { verifier(transport).fetchImageProvenance("nearai", digest) }.code)
        assertEquals(ErrorCode.API_INVALID_INPUT, codeOf { verifier(transport).fetchImageProvenance("nearai/..", digest) }.code)
        assertEquals(ErrorCode.API_INVALID_INPUT, codeOf { verifier(transport).fetchImageProvenance("nearai/x", "sha256:12") }.code)
        assertTrue(transport.attempts.isEmpty(), "an invalid proxy URL reached the network")
    }

    @Test fun deploymentSelectionRejectsBeforeFetching() {
        val transport = BlockingTransport()
        val policies = mapOf("example/image" to ImageProvenancePolicy("example/repo", ".github/workflows/build.yml"))
        for (compose in listOf("services: {}", "services:\n  app:\n    image: example/image:latest", "services:\n  app:\n    image: \${IMAGE}", "", "services:", "- a")) {
            val app = "{\"docker_compose_file\":${JsonNode.of(compose)}}"
            assertEquals(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, codeOf { verifier(transport).verifyDeploymentImageProvenance(app, policies) }.code, compose)
        }
        assertEquals(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, codeOf { verifier(transport).verifyDeploymentImageProvenance("{}", policies) }.code)
        assertEquals(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, codeOf { verifier(transport).verifyDeploymentImageProvenance("not json", policies) }.code)
        assertEquals(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, codeOf { verifier(transport).verifyDeploymentImageProvenance("{\"docker_compose_file\":\"services: {}\"}", emptyMap()) }.code)
        assertTrue(transport.attempts.isEmpty())
    }

    private class PageCase(val name: String, val pages: Int, val pageBytes: Int, val calls: Int, val code: ErrorCode?)

    @Test fun paginationLimits() = runBlocking<Unit> {
        val cases = listOf(
            PageCase("exact page count", 32, 128, 32, null),
            PageCase("too many unique cursors", 33, 128, 32, ErrorCode.API_INVALID_RESPONSE),
            PageCase("exact total bytes", 4, 16 shl 20, 4, null),
            PageCase("cumulative overflow", 5, 13 shl 20, 5, ErrorCode.API_BODY_TOO_LARGE),
        )
        for (case in cases) {
            val transport = ScriptedTransport { request ->
                val page = query(request.url, "after")?.toInt() ?: 1
                val headers = if (page < case.pages) HttpHeaders.of("Link" to "<http://elsewhere.test/x?after=${page + 1}>; rel=\"next\"") else HttpHeaders()
                val body = "{\"attestations\":[{\"bundle\":{\"ok\":true}}]}".toByteArray()
                TransportResponse(200, headers, body + ByteArray(case.pageBytes - body.size) { ' '.code.toByte() })
            }
            val result = runCatching { verifier(transport).fetchImageProvenance("nearai/compose-manager", digest) }
            if (case.code != null) {
                assertEquals(case.code, (result.exceptionOrNull() as NearAIException).code, case.name)
            } else {
                assertEquals(case.pages, result.getOrThrow().size, case.name)
            }
            assertEquals(case.calls, transport.requests.size, case.name)
            assertTrue(transport.requests.all { it.url.startsWith("http://github.test/repos/nearai/compose-manager/attestations/$digest?per_page=100") }, case.name)
        }
    }

    @Test fun paginationLinkLimits() = runBlocking<Unit> {
        fun link(query: String) = "<https://example.test/?$query>; rel=\"next\""
        val next = link("after=next")
        fun padding(size: Int) = "x".repeat(size)
        val cases = listOf(
            Triple("exact Link bytes", listOf(next + "; title=\"" + padding(8192 - next.length - 10) + "\""), true),
            Triple("oversized Link", listOf(next + "; title=\"" + padding(8193 - next.length - 10) + "\""), false),
            Triple("exact combined Link bytes", listOf(next, padding(8192 - next.length - 1)), true),
            Triple("oversized combined Link bytes", listOf(next, padding(8193 - next.length - 1)), false),
            Triple("exact encoded cursor", listOf(link("after=" + "x".repeat(4096 - 6))), true),
            Triple("oversized encoded cursor", listOf(link("after=" + "x".repeat(4097 - 6))), false),
            Triple("exact reencoded cursor", listOf(link("after=" + "!".repeat(1363) + "x")), true),
            Triple("oversized reencoded cursor", listOf(link("after=" + "!".repeat(1364))), false),
        )
        for ((name, links, valid) in cases) {
            var calls = 0
            val transport = ScriptedTransport {
                calls++
                TransportResponse(200, if (calls == 1) HttpHeaders(links.map { "Link" to it }) else HttpHeaders(), "{\"attestations\":[{\"bundle\":{\"ok\":true}}]}".toByteArray())
            }
            val result = runCatching { verifier(transport).fetchImageProvenance("nearai/compose-manager", digest) }
            if (valid) {
                assertEquals(2, result.getOrThrow().size, name)
                assertEquals(2, calls, name)
            } else {
                assertEquals(ErrorCode.API_INVALID_RESPONSE, (result.exceptionOrNull() as NearAIException).code, name)
                assertEquals(1, calls, name)
            }
        }
    }

    @Test fun attestationCount() = runBlocking<Unit> {
        for (count in listOf(100, 101)) {
            val body = "{\"attestations\":[" + "{\"bundle\":{}},".repeat(count - 1) + "{\"bundle\":{}}]}"
            val transport = ScriptedTransport { TransportResponse(200, HttpHeaders(), body.toByteArray()) }
            val result = runCatching { verifier(transport).fetchImageProvenance("nearai/compose-manager", digest) }
            if (count == 100) assertEquals(100, result.getOrThrow().size) else assertEquals(ErrorCode.API_INVALID_RESPONSE, (result.exceptionOrNull() as NearAIException).code)
        }
    }

    @Test fun aPageThatIsNotAListOfBundlesIsRefused() {
        for (body in listOf(
            "{}", "null", "[]", "{\"attestations\":null}", "{\"attestations\":{}}", "{\"attestations\":[1]}", "{\"attestations\":[{}]}",
            "{\"attestations\":[{\"bundle\":null}]}", "{\"attestations\":[{\"bundle\":[]}]}", "{\"attestations\":[null]}", "not json",
        )) {
            val transport = ScriptedTransport { TransportResponse(200, HttpHeaders(), body.toByteArray()) }
            assertEquals(ErrorCode.API_INVALID_RESPONSE, codeOf { verifier(transport).fetchImageProvenance("a/b", digest) }.code, body)
        }
        val empty = ScriptedTransport { TransportResponse(200, HttpHeaders(), "{\"Attestations\":[]}".toByteArray()) }
        assertTrue(runBlocking { verifier(empty).fetchImageProvenance("a/b", digest) }.isEmpty())
    }

    @Test fun aPageThatNeverEndsStops() {
        val same = ScriptedTransport { TransportResponse(200, HttpHeaders.of("Link" to "<https://x.test/?after=1>; rel=\"next\""), "{\"attestations\":[]}".toByteArray()) }
        assertEquals(ErrorCode.API_INVALID_RESPONSE, codeOf { verifier(same).fetchImageProvenance("a/b", digest) }.code)
        assertEquals(2, same.requests.size)
        var n = 0
        val fresh = ScriptedTransport { TransportResponse(200, HttpHeaders.of("Link" to "<https://x.test/?after=${++n}>; rel=\"next\""), "{\"attestations\":[]}".toByteArray()) }
        val error = codeOf { verifier(fresh).fetchImageProvenance("a/b", digest) }
        assertEquals(ErrorCode.API_INVALID_RESPONSE, error.code)
        assertEquals("page_limit", error.details["reason"])
        assertEquals(32, fresh.requests.size)
    }

    @Test fun aBodyOverTheLimitIsRefused() {
        val big = ScriptedTransport { TransportResponse(200, HttpHeaders(), ByteArray((16 shl 20) + 1) { ' '.code.toByte() }) }
        assertEquals(ErrorCode.API_BODY_TOO_LARGE, codeOf { verifier(big).fetchImageProvenance("a/b", digest) }.code)
        assertEquals(16 shl 20, big.requests.single().maxResponseBytes)
    }

    @Test fun linksThatAreNotOneCursorAreRefused() {
        for (link in listOf(
            "<https://x.test/?after=1&before=2>; rel=\"next\"", "<https://x.test/?after=>; rel=\"next\"", "<https://x.test/?page=2>; rel=\"next\"",
            "</relative?after=1>; rel=\"next\"", "<https://x.test/?after=1>; rel=\"next\", <https://x.test/?after=2>; rel=\"next\"",
            "<https://x.test/?after=%zz>; rel=\"next\"", "<https://x.test/?a=1;b=2&after=1>; rel=\"next\" ; x", "<https://x.test/?after=1&after=2>; rel=\"prev next\"",
        )) {
            val transport = ScriptedTransport { TransportResponse(200, HttpHeaders.of("Link" to link), "{\"attestations\":[]}".toByteArray()) }
            assertEquals(ErrorCode.API_INVALID_RESPONSE, codeOf { verifier(transport).fetchImageProvenance("a/b", digest) }.code, link)
            assertEquals(1, transport.requests.size, link)
        }
        val last = ScriptedTransport { TransportResponse(200, HttpHeaders.of("Link" to "<https://x.test/?after=1>; rel=\"prev\""), "{\"attestations\":[]}".toByteArray()) }
        assertTrue(runBlocking { verifier(last).fetchImageProvenance("a/b", digest) }.isEmpty())
    }

    @Test fun theGitHubTokenIsOnlySentToGitHubsApi() = runBlocking<Unit> {
        var page = 0
        val github = ScriptedTransport {
            page++
            if (page == 1) {
                TransportResponse(200, HttpHeaders.of("Link" to "<https://attacker.test/steal?after=2>; rel=\"next\""), "{\"attestations\":[]}".toByteArray())
            } else {
                TransportResponse(200, HttpHeaders(), "{\"attestations\":[]}".toByteArray())
            }
        }
        verifier(github, apiUrl = null, token = "ghp_secret").fetchImageProvenance("a/b", digest)
        assertEquals(2, github.requests.size)
        for (request in github.requests) {
            assertTrue(request.url.startsWith("https://api.github.com/repos/a/b/attestations/"), request.url)
            assertEquals("Bearer ghp_secret", request.headers["Authorization"])
            assertEquals("application/vnd.github+json", request.headers["Accept"])
            assertEquals("2022-11-28", request.headers["X-GitHub-Api-Version"])
        }
        assertEquals("https://api.github.com/repos/a/b/attestations/$digest?per_page=100&after=2", github.requests[1].url)
        val proxy = ScriptedTransport { TransportResponse(200, HttpHeaders(), "{\"attestations\":[]}".toByteArray()) }
        for (url in listOf("https://backend.test/github", "https://api.github.com", "https://api.github.com.attacker.test")) {
            verifier(proxy, apiUrl = url, token = "ghp_secret").fetchImageProvenance("a/b", digest)
        }
        assertEquals(3, proxy.requests.size)
        assertTrue(proxy.requests.all { it.headers["Authorization"] == null }, "the token left for a base URL the caller named")
        val redirect = ScriptedTransport { TransportResponse(302, HttpHeaders.of("Location" to "https://attacker.test/"), ByteArray(0)) }
        val error = codeOf { verifier(redirect, apiUrl = null, token = "ghp_secret").fetchImageProvenance("a/b", digest) }
        assertEquals(ErrorCode.API_HTTP_STATUS, error.code)
        assertEquals(302, error.details["status"])
        assertEquals(1, redirect.requests.size)
        assertTrue(!ProvenanceOptions(gitHubToken = "ghp_secret").toString().contains("ghp_secret"))
    }

    @Test fun statusesAndTransportFailuresHaveUpstreamsCodes() {
        for ((status, retryable) in listOf(404 to false, 429 to true, 500 to true, 301 to false)) {
            val transport = ScriptedTransport { TransportResponse(status, HttpHeaders(), "{}".toByteArray()) }
            val error = codeOf { verifier(transport).fetchImageProvenance("a/b", digest) }
            assertEquals(ErrorCode.API_HTTP_STATUS, error.code)
            assertEquals(retryable, error.isRetryable, "$status")
        }
        val broken = ScriptedTransport { throw java.io.IOException("down") }
        val error = codeOf { verifier(broken).fetchImageProvenance("a/b", digest) }
        assertEquals(ErrorCode.API_TRANSPORT_FAILED, error.code)
        assertTrue(error.isRetryable)
        val policies = mapOf("example/image" to ImageProvenancePolicy("example/repo", ".github/workflows/build.yml"))
        val app = "{\"docker_compose_file\":${JsonNode.of("services:\n  app:\n    image: docker.io/example/image:v1@sha256:${"AB".repeat(32)}\n")}}"
        val wrapped = codeOf { verifier(broken).verifyDeploymentImageProvenance(app, policies) }
        assertEquals(ErrorCode.PROVENANCE_IMAGE_REQUEST_FAILED, wrapped.code)
        assertEquals(ErrorCode.API_TRANSPORT_FAILED, (wrapped.cause as NearAIException).code)
        assertTrue(broken.requests.last().url.endsWith("/repos/example/repo/attestations/sha256:${"ab".repeat(32)}?per_page=100"))
    }
}

class ComposeYamlTest {
    private fun services(text: String): JsonElement {
        val services = try {
            ComposeYaml.services(text)
        } catch (e: ComposeYaml.Unsupported) {
            return JsonNull
        } catch (e: ComposeYaml.Invalid) {
            return JsonNull
        }
        return JsonObject(
            services.mapValues { (_, image) ->
                when (image) {
                    is ComposeYaml.ServiceImage.None -> JsonNull
                    is ComposeYaml.ServiceImage.Image -> JsonPrimitive(image.reference)
                    is ComposeYaml.ServiceImage.Invalid -> JsonPrimitive(false)
                    is ComposeYaml.ServiceImage.NotRead -> return JsonNull
                }
            },
        )
    }

    private fun crossCheck(name: String) {
        val cases = CrossCheck.cases(name)
        assertTrue(cases.size > 40)
        val results = cases.map { case ->
            buildJsonObject {
                put("id", case.getValue("id").jsonPrimitive.content)
                put("services", services(case.getValue("compose").jsonPrimitive.content))
            }
        }
        CrossCheck.compare(cases, results)
    }

    @Test fun crossCheckCasesGiveTheExpectedResults() {
        crossCheck("compose")
    }

    @Test fun hostileFilesEndSoonOnASmallStack() {
        val start = "services:\n  a:\n    image: x\n"
        val grow = "a: &a [x,x,x,x,x,x,x,x,x]\n" + ('b'..'j').joinToString("") { "$it: &$it [" + List(9) { _ -> "*${it - 1}" }.joinToString(",") + "]\n" }
        val files = listOf(
            start + "# " + "x".repeat(7 shl 20) + "\n" to false,
            start + "# " + "x".repeat(60_000) + "\n" to true,
            start + "\n".repeat(1 shl 20) to true,
            start + "    x: " + "[".repeat(100_000) to false,
            start + "    x: " + "[".repeat(200) + "]".repeat(200) + "\n" to false,
            grow + start to false,
            grow + "*j : 1\n" + start to false,
            grow + "? *j\n: 1\n" + start to false,
            grow + "[*j, *j]: 1\n" + start to false,
            start + "# " + "x\n# ".repeat(3 shl 20) to false,
            start + "    x:\n" + (1..60_000).joinToString("") { "      k$it: 1\n" } to false,
            start + "# \uD800\n" to false,
            start + "# \uDC00\n" to false,
        )
        for ((index, file) in files.withIndex()) {
            val got = AtomicReference<Result<Boolean>?>()
            val thread = Thread(null, { got.set(runCatching { services(file.first) != JsonNull }) }, "compose", 512 * 1024)
            thread.isDaemon = true
            thread.start()
            thread.join(20_000)
            assertEquals(file.second, got.get()?.getOrThrow(), "file $index")
        }
    }
}

class SigstoreModuleTest {
    @Test fun thePinnedRootsUsableEntriesAreRead() = assertEquals("SigstoreTrustedRoot(2 authorities, 2 logs)", SigstoreTrustedRoot.pinned.toString())
}

class SigstoreRootUpdatesTest {
    private val folder = "test-fixtures/mobile/sigstore-root-signing/"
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

    @Test fun aWithdrawnRootMeansNothingWasDecided() {
        val withdrawn = ai.near.sigstore.TrustedRootUpdateException(ai.near.sigstore.TrustedRootUpdateFailure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json")
        val error = ImageProvenanceVerifier(environment = SdkEnvironment(nobody)).couldNotCheck(withdrawn)
        assertTrue(error.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && error.isRetryable)
        assertEquals(mapOf<String, Any>("trusted_root" to "withdrawn"), error.details)
    }

    @Test fun nothingIsAskedWithoutTheSetting() = runBlocking<Unit> {
        assertNull(SdkEnvironment.default.sigstoreRootUpdates)
        assertFalse(SigstoreRootDownload.HOST in ServiceHosts.hostNames())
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
            assertTrue(request.method == "GET" && request.body == null)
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
