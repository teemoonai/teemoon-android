// ports: teemoonTests/ImageProvenanceTests.swift (iOS v1.3.0; aCleanMissIsNotAskedAgainWithinTheHour) and (the fetch suite and the four-answer 404) — the "ProvenanceService parsing" (the fetch/cache
//        tests; the parser tests are ProvenanceParsingTest), "legacy cache upgrade" and "404 classification" suites.
//        The stub GitHub is the ProvenanceHttp seam; the fixture body is the kit's positive attestation.
package ai.teemoon.confidential

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.io.File
import java.net.URI

class ProvenanceServiceTest {
    private val fixture get() = SigstoreKit.positives.first()
    private val fixtureDigest get() = fixture.expectedDigest

    /** Serves a scripted sequence of (status, headers, body); the last step repeats. */
    private class Scripted(vararg steps: Triple<Int, Map<String, String>, ByteArray>) : ProvenanceHttp {
        private val script = steps.toList(); var requestCount = 0
        override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse {
            val step = script.getOrNull(requestCount) ?: script.last(); requestCount++
            return ProvenanceResponse(step.first, step.second, step.third)
        }
    }
    private fun step(status: Int, body: ByteArray = "{}".toByteArray(), vararg headers: Pair<String, String>) = Triple(status, headers.toMap(), body)
    private fun service(http: ProvenanceHttp, cache: ProvenanceCacheStore = InMemoryProvenanceCacheStore()) =
        ProvenanceService(http = http, cache = cache)

    @Test fun verifyManifest_thirdPartyOnly_failsClosed() = runTest {
        // A manifest with no near.ai images is nothing this check can vouch for.
        val r = service(Scripted(step(500))).verifyManifest("services:\n  a:\n    image: alpine@sha256:${"1".repeat(64)}")
        val inc = r as ManifestProvenance.Incomplete
        assertTrue(inc.verified.isEmpty() && inc.failures.isEmpty()); assertEquals(1, inc.thirdParty.size)
    }

    // MARK: - What is kept

    private val image get() = ImageRef(image = "nearaidev/cloud-api", digest = fixtureDigest)
    private fun proofs() = java.nio.file.Files.createTempDirectory("proofs").toFile()

    /** protects: a verified digest's proof is not asked for again, by a later check or the next launch, and GitHub refusing changes nothing. */
    @Test fun aVerifiedDigestIsNeverAskedForAgain() = runTest {
        val dir = proofs(); val http = Scripted(step(200, fixture.attestationJson), step(403))
        val s = ProvenanceService(http = http, proofs = FileProvenanceProofStore(dir))
        val first = s.verify(image); assertTrue("$first", first is ImageProvenance.Verified)
        repeat(3) { assertEquals(first, s.verify(image)) }
        assertEquals("the next launch, with GitHub refusing", first, ProvenanceService(http = Scripted(step(403)), proofs = FileProvenanceProofStore(dir)).verify(image))
        assertEquals("GitHub was asked once", 1, http.requestCount)
        dir.deleteRecursively()
    }

    /** protects: nothing on the phone's disk makes an image verified: a proof is verified again, for this digest, and an outcome kept by an earlier build is not read. */
    @Test fun aFileOnThePhoneCanNotForgeAVerdict() = runTest {
        val dir = proofs(); val other = "c".repeat(64)
        val outcome = listOf("https://github.com/nearai/cloud-api", "https://github.com/nearai/cloud-api/.github/workflows/build.yml@refs/heads/main", "refs/heads/main", "8".repeat(40), "true")
        for ((what, planted) in mapOf("another image's proof" to fixture.attestationJson, "a proof with a byte changed" to String(fixture.attestationJson).replaceFirst("\"payload\":\"ey", "\"payload\":\"eX").toByteArray(), "not a proof" to "true".toByteArray())) {
            val digest = if (what == "another image's proof") other else fixtureDigest
            File(dir, digest).writeBytes(planted)
            val cache = InMemoryProvenanceCacheStore(); cache.save(mapOf(digest to outcome, "d".repeat(64) to outcome.take(3)))
            val got = ProvenanceService(http = Scripted(step(403)), cache = cache, proofs = FileProvenanceProofStore(dir)).verify(image.copy(digest = digest))
            assertTrue("$what: $got", (got as ImageProvenance.Unverified).reason is ImageProvenance.Reason.FetchTransient)
            assertFalse("$what stays on disk", File(dir, digest).exists())
        }
        dir.deleteRecursively()
    }

    @Test fun theProofsOnDiskAreBounded() {
        val dir = proofs(); val store = FileProvenanceProofStore(dir)
        fun digest(i: Int) = "%064x".format(i)
        for (i in 0..FileProvenanceProofStore.MAX_FILES) { store.save(digest(i), byteArrayOf(1)); File(dir, digest(i)).setLastModified(1_000_000L + i * 1_000L) }
        store.save(digest(999), byteArrayOf(2))
        assertEquals(FileProvenanceProofStore.MAX_FILES, dir.listFiles()!!.size)
        assertNull("the oldest went", store.load(digest(0))); assertTrue("the one just kept stays", store.load(digest(999)) != null)
        store.save(digest(5000), ByteArray(FileProvenanceProofStore.MAX_BYTES + 1)); assertNull("too large to keep", store.load(digest(5000)))
        for (name in listOf("../x", "a/b", "A".repeat(64), "")) { store.save(name, byteArrayOf(1)); assertNull(name, store.load(name)) }
        dir.deleteRecursively()
    }

    /**
     * protects: what one check learned is there for the next. Past 64 entries, which one model's compose files alone pass, an image that
     * verified used to drop every other image and every compose file, so each check asked GitHub for all of them again.
     */
    @Test fun anImageThatVerifiesDropsNoComposeFileAndNoOtherAnswer() = runTest {
        val cache = InMemoryProvenanceCacheStore(); var asked = 0
        val s = service({ url, _ -> asked++
            if ("api.github.com" !in url) ProvenanceResponse(200, emptyMap(), composeBody(url)) else if (fixtureDigest in url) ProvenanceResponse(200, emptyMap(), fixture.attestationJson) else ProvenanceResponse(404, emptyMap(), ByteArray(0)) }, cache)
        suspend fun check() { for (i in 0 until 70) s.fetchComposeFile(hex40("k$i"), "prod/a.yaml"); s.verify(image.copy(digest = "9".repeat(64))); s.verify(image) }
        check(); val once = asked; check()
        assertEquals("the second check asked GitHub again", once, asked)
    }

    /** Compose files and images are asked about at the same time: neither's save may lose the other's entry. */
    @Test fun savesAtTheSameTimeLoseNothing() = runTest {
        val slow = object : ProvenanceCacheStore { @Volatile var map = emptyMap<String, List<String>>(); override fun load() = map.also { Thread.sleep(1) }; override fun save(cache: Map<String, List<String>>) { map = cache } }
        val s = service({ url, _ -> ProvenanceResponse(200, emptyMap(), composeBody(url)) }, slow)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { kotlinx.coroutines.coroutineScope { for (i in 0 until 40) launch { s.fetchComposeFile(hex40("s$i"), "prod/a.yaml") } } }
        assertEquals(40, slow.map.size)
    }

    // MARK: - GitHub's limit

    /** protects: a 403 or 429 stops every later lookup of that host until its time is over, and is never evidence. */
    @Test fun aRefusalForTheLimitStopsTheLookupsUntilItsReset() = runTest {
        var now = 1_700_000_000_000L; val asked = ArrayList<String>()
        val manifest = "services:\n" + (1..4).joinToString("\n") { "  s$it:\n    image: nearaidev/cloud-api@sha256:${"$it".repeat(64)}" }
        suspend fun held(status: Int, headers: Map<String, String>): Long {
            asked.clear(); val from = now
            val s = ProvenanceService(http = { url, _ -> asked += url; ProvenanceResponse(status, headers, ByteArray(0)) }, nowMs = { now })
            assertTrue("$status $headers", s.verifyManifest(manifest).isInconclusive)
            assertEquals("$status $headers: asked again after the refusal", 1, asked.size)
            // the raw files are another host, with a limit of its own
            s.fetchComposeFile(hex40("h"), "prod/a.yaml"); assertEquals(2, asked.size)
            while (true) { now += 30_000; assertTrue("$status $headers: not inconclusive", s.verifyManifest(manifest).isInconclusive); if (asked.size > 2) return now - from }
        }
        val at = now / 1000
        assertEquals("the reset it names", 1_200_000, held(403, mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${at + 1200}")))
        assertEquals("the wait it names", 90_000, held(429, mapOf("retry-after" to "90")))
        assertEquals("a dry 404 is a refusal too", 600_000, held(404, mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${now / 1000 + 600}")))
        assertEquals("no time named", ProvenanceService.LIMIT_WAIT_MS, held(403, emptyMap()))
        assertEquals("a reset behind this phone's clock", ProvenanceService.LIMIT_WAIT_MS, held(403, mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "12")))
        assertEquals("never more than its window", ProvenanceService.LIMIT_WAIT_MAX_MS, held(403, mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "99999999999")))
        assertEquals("a number no time is", ProvenanceService.LIMIT_WAIT_MS, held(403, mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "9223372036854775807")))
    }

    /** The last answer of the hour is used, and the next is not asked for: it could only be refused. */
    @Test fun theLastAnswerOfTheHourCountsAndIsTheLast() = runTest {
        val http = Scripted(step(200, fixture.attestationJson, "x-ratelimit-remaining" to "0"))
        val s = service(http)
        assertTrue(s.verify(image) is ImageProvenance.Verified)
        assertTrue(((s.verify(image.copy(digest = "7".repeat(64))) as ImageProvenance.Unverified).reason is ImageProvenance.Reason.FetchTransient))
        assertEquals(1, http.requestCount)
    }

    @Test fun fileCacheStore_persistsAndTreatsGarbageAsEmpty() {
        val f = File.createTempFile("prov", ".json"); f.delete()
        val store = FileProvenanceCacheStore(f)
        assertTrue(store.load().isEmpty())
        store.save(mapOf("d" to listOf("r", "i", "", "", "true"))); assertEquals(listOf("r", "i", "", "", "true"), FileProvenanceCacheStore(f).load()["d"])
        f.writeText("not json"); assertTrue(FileProvenanceCacheStore(f).load().isEmpty()); f.delete()
    }

    /** Rate limits (403) are transient — inconclusive, never evidence of compromise. A 404 (no attestation exists) stays a definitive, fail-closed failure. */
    @Test fun rateLimit_isInconclusive_missingAttestation_isNot() = runTest {
        val manifest = "services:\n  a:\n    image: nearaidev/cloud-api@sha256:${"d".repeat(64)}"
        val rateLimited = service(Scripted(step(403))).verifyManifest(manifest)
        assertTrue(rateLimited.isInconclusive); assertFalse(rateLimited.isFullyVerified)
        val missing = service(Scripted(step(404, "{}".toByteArray(), "x-ratelimit-remaining" to "5"))).verifyManifest(manifest)
        assertFalse(missing.isInconclusive); assertTrue(missing.isUnpublishedOnly)
    }

    @Test fun modelLayerManifest_triStateDistinguishesMatchMismatchAndFetchFailure() = runTest {
        val yaml = "services:\n  proxy:\n    image: nearaidev/vllm-proxy-rs@sha256:${"a".repeat(64)}\n"
        val sha = MessageDigest.getInstance("SHA-256").digest(yaml.toByteArray()).toHex()
        val ok = service(Scripted(step(200, yaml.toByteArray()))).fetchModelLayerManifest("prod/x.yaml", "c545c95545dba47d8bea293aaae317089ea52f4d", sha)
        assertEquals(ModelLayerFetch.Verified(yaml), ok)
        // hash mismatch → HashMismatch (adversarial), NEVER unverified content; distinct from a fetch failure so the UI can fail LOUD on tamper.
        val mismatch = service(Scripted(step(200, yaml.toByteArray()))).fetchModelLayerManifest("prod/x.yaml", "c545c95545dba47d8bea293aaae317089ea52f4d", "0".repeat(64))
        assertTrue(mismatch.toString(), mismatch is ModelLayerFetch.HashMismatch)
        // non-200 (throttled/unreachable) → FetchFailed — transient, NOT tamper.
        assertEquals(ModelLayerFetch.FetchFailed, service(Scripted(step(403))).fetchModelLayerManifest("prod/x.yaml", "c545c95545dba47d8bea293aaae317089ea52f4d", sha))
    }

    // MARK: - 404 classification under rate pressure (live regression 2026-07-19)

    /**
     * Round 5 L5 (kit sendgate 0.9.13 unboundCasesRule: "The recipe fetch has a deadline"; iOS ProvenanceService.modelLayerDeadline, 5 s):
     * a slow or black-holed GitHub ends as a failed fetch, never a pass and never a mismatch. Until round 5 only the HTTP client's own
     * 30 s call timeout bounded it.
     */
    @Test fun theRecipeFetchGivesUpAfterItsDeadline() = runTest {
        val never = ProvenanceHttp { _, _ -> kotlinx.coroutines.awaitCancellation() }
        val service = ProvenanceService(http = never, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val got = service.fetchModelLayerManifest("prod/x.yaml", "c545c95545dba47d8bea293aaae317089ea52f4d", "0".repeat(64))
        assertEquals(ModelLayerFetch.FetchFailed, got)
        assertEquals("the deadline, on the test's clock", ProvenanceService.MODEL_LAYER_DEADLINE_MS, testScheduler.currentTime)
    }

    @Test fun rateLimited404IsTransientNotDefinitive() = runTest {
        val http = Scripted(step(404, "{}".toByteArray(), "x-ratelimit-remaining" to "0"))
        val r = service(http).verify(ImageRef(image = "nearaidev/compose-manager-launcher", digest = "1".repeat(64)))
        val why = ((r as ImageProvenance.Unverified).reason as ImageProvenance.Reason.FetchTransient).detail
        assertTrue(why.contains("rate limit")); assertEquals(1, http.requestCount)   // no pointless retry against a dry quota
    }

    /** A clean 404 is asked for once at each candidate repo (the guessed one, then the compose repo), and fails closed. */
    @Test fun aClean404IsAskedForOnceAtEachRepoAndFailsClosed() = runTest {
        val http = Scripted(step(404, "{}".toByteArray(), "x-ratelimit-remaining" to "37"))
        // not the launcher: no Docker Hub lookup follows (LauncherIndexRulesTest covers the launcher's)
        val r = service(http).verify(ImageRef(image = "nearaidev/cloud-api", digest = "2".repeat(64)))
        assertTrue("$r", (r as ImageProvenance.Unverified).reason is ImageProvenance.Reason.FetchFailed)
        assertEquals(2, http.requestCount)
    }

    // MARK: - fetch: the guessed repo is not the only place near.ai publishes

    @Test fun repoCandidatesStartWithTheGuessAndEndWithTheComposeRepo() {
        assertEquals(listOf("nearai/sglang", "nearai/cvm-compose-files"), ProvenanceParsing.githubRepos("docker.io/nearaidev/sglang"))
        // The compose repo itself is asked once, not twice.
        assertEquals(listOf("nearai/cvm-compose-files"), ProvenanceParsing.githubRepos("nearaidev/cvm-compose-files"))
    }

    /**
     * GLM-5.3 flash: `nearai/sglang` does not exist, and the image's SLSA attestations live under the compose repo's
     * workflow. The guessed repo's clean 404 used to be the final answer — "image unpublished" for an image that is
     * published. On a Pixel 10 Pro, 2026-09-22, that was every glm-5.3-flash session.
     */
    @Test fun aCleanMissAtTheGuessedRepoFallsThroughToTheComposeRepo() = runTest {
        val asked = ArrayList<String>()
        val http = ProvenanceHttp { url, _ ->
            asked.add(URI(url).path)
            if (url.contains("/repos/nearai/cvm-compose-files/")) ProvenanceResponse(200, mapOf("x-ratelimit-remaining" to "40"), fixture.attestationJson)
            else ProvenanceResponse(404, mapOf("x-ratelimit-remaining" to "40"), "{\"message\":\"Not Found\"}".toByteArray())
        }
        val r = service(http).verify(ImageRef(image = "docker.io/nearaidev/sglang", digest = fixtureDigest))
        assertTrue("expected Verified via the fallback repo, got $r", r is ImageProvenance.Verified)
        assertEquals("https://github.com/nearai/cloud-api", (r as ImageProvenance.Verified).repositoryURL)   // whatever the bundle says
        assertEquals("the guess, then the compose repo", listOf(
            "/repos/nearai/sglang/attestations/sha256:$fixtureDigest",
            "/repos/nearai/cvm-compose-files/attestations/sha256:$fixtureDigest"), asked)
    }

    /** A clean 404 from every candidate repo is remembered for an hour: an unpublished image no longer spends the anonymous GitHub quota on every refresh. */
    @Test fun aCleanMissIsNotAskedAgainWithinTheHour() = runTest {
        val http = Scripted(step(404, "{}".toByteArray(), "x-ratelimit-remaining" to "37"))
        var now = 1_000_000L
        val cache = InMemoryProvenanceCacheStore()
        fun launch() = ProvenanceService(http = http, cache = cache, nowMs = { now })
        val service = launch()
        val ref = ImageRef(image = "nearaidev/cloud-api", digest = "9".repeat(64))
        val first = service.verify(ref)
        assertTrue("expected a definitive miss, got $first", (first as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.FetchFailed)
        assertEquals(2, http.requestCount)   // both repos

        val second = service.verify(ref)
        assertTrue("expected the remembered miss, got $second", (second as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.FetchFailed)
        launch().verify(ref)   // the next launch knows it too
        assertEquals("no request for a digest missed within the hour", 2, http.requestCount)

        // Android-only: after the hour it is asked again.
        now += ProvenanceService.MISS_TTL_MS
        service.verify(ref)
        assertEquals(4, http.requestCount)
    }

    /** Android-only: the whole manifest verifies against the kit's real attestation. */
    @Test fun verifyManifests_realAttestation_allVerified() = runTest {
        val r = service(Scripted(step(200, fixture.attestationJson))).verifyManifests(listOf("gateway" to "services:\n  a:\n    image: nearaidev/cloud-api@sha256:$fixtureDigest\n  b:\n    image: alpine@sha256:${"1".repeat(64)}"))
        val all = r as ManifestProvenance.AllVerified
        assertEquals("https://github.com/nearai/cloud-api", all.verified.single().sourceRepo); assertEquals(listOf("gateway"), all.verified.single().hosts); assertEquals(1, all.thirdParty.size)
    }

    /**
     * The launcher (audit 2026-10-30): GitHub has no attestation for the measured child 079a14b4…, only for its
     * multi-platform index 91fdff3c…. Docker Hub (approved for near.ai verification only) gives the index: an anonymous
     * token, tags newest first, a HEAD per tag, the bytes of each new candidate checked, the first match kept — and
     * cached, so the next pass asks Docker Hub nothing. GitHub is then asked about the INDEX digest.
     */
    @Test fun aChildWithoutItsOwnAttestationResolvesToItsIndexOnDockerHub() = runTest {
        val child = "079a14b41deb11e0e27f9b69648e8b3d89bd6fb9ccf6071643b8f447fa415085"
        val index = "91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"
        val other = "ab".repeat(32)
        val indexBytes = javaClass.getResource("/fixtures/nearai-trust/launcher-index-91fdff3c.json")!!.readBytes()
        val asked = ArrayList<String>()
        val http = object : ProvenanceHttp {
            override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse {
                asked.add("GET $url"); assertFalse("credentials sent to $url", url.contains("api.github.com") && headers.containsKey("Authorization"))
                return when {
                    url.startsWith("https://api.github.com/") -> ProvenanceResponse(404, mapOf("x-ratelimit-remaining" to "40"), "{}".toByteArray())
                    url.startsWith("https://auth.docker.io/token") -> ProvenanceResponse(200, emptyMap(), "{\"token\":\"anon\"}".toByteArray())
                    url.endsWith("/tags/list") -> ProvenanceResponse(200, emptyMap(), "{\"tags\":[\"latest\",\"staging-20261001-a\",\"staging-20261029-b\"]}".toByteArray())
                    url.endsWith("/manifests/sha256:$index") -> ProvenanceResponse(200, emptyMap(), indexBytes)
                    url.endsWith("/manifests/sha256:$other") -> ProvenanceResponse(200, emptyMap(), "{\"mediaType\":\"application/vnd.oci.image.index.v1+json\",\"manifests\":[]}".toByteArray())
                    else -> ProvenanceResponse(404, emptyMap(), ByteArray(0))
                }
            }
            override suspend fun head(url: String, headers: Map<String, String>): ProvenanceResponse {
                asked.add("HEAD $url"); assertEquals("Bearer anon", headers["Authorization"])
                val d = if (url.endsWith("staging-20261029-b")) other else index
                return ProvenanceResponse(200, mapOf("docker-content-digest" to "sha256:$d", "content-type" to ImageIndexResolution.INDEX_MEDIA_TYPE), ByteArray(0))
            }
        }
        val cache = InMemoryProvenanceCacheStore()
        val service = ProvenanceService(http = http, cache = cache)
        service.verify(ImageRef(image = "nearaidev/compose-manager-launcher", digest = child))
        val hub = asked.filter { "docker.io" in it }
        // prod first (iOS LauncherIndex): it names the index, so no tag list is read
        assertEquals(listOf(
            "GET https://auth.docker.io/token?service=registry.docker.io&scope=repository:nearaidev/compose-manager-launcher:pull",
            "HEAD https://registry-1.docker.io/v2/nearaidev/compose-manager-launcher/manifests/prod",
            "GET https://registry-1.docker.io/v2/nearaidev/compose-manager-launcher/manifests/sha256:$index"), hub)
        assertEquals(index, service.cachedIndex(child))
        assertTrue("GitHub was asked about the index", asked.any { it.contains("api.github.com") && it.endsWith("sha256:$index") })
        asked.clear()
        ProvenanceService(http = http, cache = cache)
            .verify(ImageRef(image = "nearaidev/compose-manager-launcher", digest = child))
        assertTrue("a cached index asks Docker Hub nothing: $asked", asked.none { "docker.io" in it })
    }

    /**
     * Docker Hub is approved for the launcher's index only (the maintainer 2026-10-30), and nothing but what the lookup
     * needs goes there: the token request carries no header at all, and every registry request exactly the bearer and
     * the index Accept (audit mutation pass on 05c07fa: an extra header on either survived every test). Walked through
     * the tag list too — prod and latest miss — so the list GET is held to the same rule.
     */
    @Test fun dockerHubRequestsCarryOnlyTheBearerAndTheIndexAccept() = runTest {
        val child = "079a14b41deb11e0e27f9b69648e8b3d89bd6fb9ccf6071643b8f447fa415085"
        val index = "91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"
        val indexBytes = javaClass.getResource("/fixtures/nearai-trust/launcher-index-91fdff3c.json")!!.readBytes()
        val sent = ArrayList<Pair<String, Set<String>>>()
        val http = object : ProvenanceHttp {
            override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse {
                sent += "GET $url" to headers.keys
                return when {
                    url.startsWith("https://api.github.com/") -> ProvenanceResponse(404, mapOf("x-ratelimit-remaining" to "40"), "{}".toByteArray())
                    url.startsWith("https://auth.docker.io/token") -> ProvenanceResponse(200, emptyMap(), "{\"token\":\"anon\"}".toByteArray())
                    url.endsWith("/tags/list") -> ProvenanceResponse(200, emptyMap(), "{\"tags\":[\"staging-20261029-b\"]}".toByteArray())
                    url.endsWith("/manifests/sha256:$index") -> ProvenanceResponse(200, emptyMap(), indexBytes)
                    else -> ProvenanceResponse(404, emptyMap(), ByteArray(0))
                }
            }
            override suspend fun head(url: String, headers: Map<String, String>): ProvenanceResponse {
                sent += "HEAD $url" to headers.keys
                if (url.endsWith("/prod") || url.endsWith("/latest")) return ProvenanceResponse(404, emptyMap(), ByteArray(0))
                return ProvenanceResponse(200, mapOf("docker-content-digest" to "sha256:$index"), ByteArray(0))
            }
        }
        ProvenanceService(http = http, cache = InMemoryProvenanceCacheStore())
            .verify(ImageRef(image = "nearaidev/compose-manager-launcher", digest = child))
        val token = sent.filter { "auth.docker.io" in it.first }
        val registry = sent.filter { "registry-1.docker.io" in it.first }
        assertEquals(1, token.size)
        assertEquals("the token request carries no header", emptySet<String>(), token.single().second)
        assertTrue("the tag list was walked: $registry", registry.any { it.first.endsWith("/tags/list") })
        for ((req, keys) in registry) assertEquals("headers on $req", setOf("Authorization", "Accept"), keys)
    }

    /** One repository's index is looked up, no other (audit mutation pass on 05c07fa: a second entry survived every test). */
    @Test fun onlyTheLauncherRepositoryIsEverLookedUpOnDockerHub() = runTest {
        assertEquals(setOf("nearaidev/compose-manager-launcher"), ProvenanceService.INDEX_REPOS)
        val asked = ArrayList<String>()
        val http = object : ProvenanceHttp {
            override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse {
                asked += url
                return if (url.startsWith("https://api.github.com/")) ProvenanceResponse(404, mapOf("x-ratelimit-remaining" to "40"), "{}".toByteArray())
                else ProvenanceResponse(404, emptyMap(), ByteArray(0))
            }
            override suspend fun head(url: String, headers: Map<String, String>): ProvenanceResponse { asked += url; return ProvenanceResponse(404, emptyMap(), ByteArray(0)) }
        }
        val service = ProvenanceService(http = http, cache = InMemoryProvenanceCacheStore())
        for (image in listOf("nearaidev/dstack-vpc", "nearaidev/cloud-api", "nearai/compose-manager-launcher"))
            service.verify(ImageRef(image = image, digest = "cd".repeat(32)))
        assertTrue("another repository went to Docker Hub: $asked", asked.none { "docker.io" in it })
    }

    /** A fake Docker Hub: [pages] of tags (each but the last carries Link rel="next"); every tag's HEAD answers [digestFor]. */
    private class FakeHub(val pages: List<List<String>>, val digestFor: (String) -> String, val bodies: Map<String, ByteArray> = emptyMap()) : ProvenanceHttp {
        val asked = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse {
            asked.add("GET $url")
            return when {
                url.startsWith("https://api.github.com/") -> ProvenanceResponse(404, mapOf("x-ratelimit-remaining" to "40"), "{}".toByteArray())
                url.startsWith("https://auth.docker.io/token") -> ProvenanceResponse(200, emptyMap(), "{\"token\":\"anon\"}".toByteArray())
                "/tags/list" in url -> {
                    val n = url.substringAfter("page=", "0").toInt()
                    val link = if (n + 1 < pages.size) mapOf("link" to "</v2/nearaidev/compose-manager-launcher/tags/list?page=${n + 1}>; rel=\"next\"") else emptyMap()
                    ProvenanceResponse(200, link, ("{\"tags\":[" + pages[n].joinToString(",") { "\"$it\"" } + "]}").toByteArray())
                }
                else -> bodies[url.substringAfterLast("sha256:")]?.let { ProvenanceResponse(200, emptyMap(), it) } ?: ProvenanceResponse(404, emptyMap(), ByteArray(0))
            }
        }
        override suspend fun head(url: String, headers: Map<String, String>): ProvenanceResponse {
            asked.add("HEAD $url")
            return ProvenanceResponse(200, mapOf("docker-content-digest" to "sha256:${digestFor(url.substringAfterLast('/'))}", "content-type" to ImageIndexResolution.INDEX_MEDIA_TYPE), ByteArray(0))
        }
    }
    private val launcherChild = "079a14b41deb11e0e27f9b69648e8b3d89bd6fb9ccf6071643b8f447fa415085"
    private val launcherIndex = "91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"


    @Test fun noIndexIsRememberedForADayAndAskedAgainAfter() = runTest {
        // every tag names an index that answers and doesn't list the child: a clean miss (a 404 for its bytes is trouble, never remembered)
        val hub = FakeHub(listOf(listOf("only")), { "cd".repeat(32) }, mapOf("cd".repeat(32) to "{\"mediaType\":\"application/vnd.oci.image.index.v1+json\",\"manifests\":[]}".toByteArray()))
        var now = 1_000_000L
        val cache = InMemoryProvenanceCacheStore()
        fun service() = ProvenanceService(http = hub, cache = cache, nowMs = { now })
        val ref = ImageRef(image = "nearaidev/compose-manager-launcher", digest = launcherChild)
        service().verify(ref)
        assertTrue(hub.asked.any { "auth.docker.io" in it }); hub.asked.clear()
        now += 23 * 3_600_000L; service().verify(ref)
        assertTrue("within the day Docker Hub is not asked: ${hub.asked}", hub.asked.none { "docker.io" in it })
        now += 2 * 3_600_000L; service().verify(ref)
        assertTrue("after the day it is asked again", hub.asked.any { "auth.docker.io" in it })
    }


    /** Audit 2026-10-31: the Docker Hub hosts are approved for the launcher's index only. */
    @Test fun noOtherImageIsLookedUpOnDockerHub() = runTest {
        val asked = ArrayList<String>()
        val http = object : ProvenanceHttp {
            override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse { asked += url; return ProvenanceResponse(404, emptyMap(), ByteArray(0)) }
        }
        service(http).verify(ImageRef(image = "nearaidev/vllm-proxy-rs", digest = "5".repeat(64)))
        assertTrue(asked.isNotEmpty())
        assertEquals(emptyList<String>(), asked.filter { "docker.io" in it })
    }

    // --- 1.1.1 audit cut review item 3 (iOS RunningPairBudgetTests, 9d21baba): one GitHub budget per action log ---

    /** A plain 40-hex commit for a short test tag: 1.1.1 audit B15 fetches only a plain commit and path (ComposeFiles.fetchable). */
    private fun hex40(tag: String) = java.security.MessageDigest.getInstance("SHA-1").digest(tag.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun composePath(commit: String, file: String) = "/${MODEL_COMPOSE_REPO}/$commit/$file"
    private fun composeBody(path: String) = "# $path\nservices:\n  svc:\n    image: nearaidev/x@sha256:abc\n".toByteArray()
    private fun sha256Of(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Past the budget a file is couldn't-check: nothing is asked, nothing is kept, and a later fetch with a budget still reads it. */
    @Test fun aSpentBudgetFetchesNothingAndKeepsNothing() = runTest {
        val asked = ArrayList<String>()
        val cache = InMemoryProvenanceCacheStore()
        val svc = service({ url, _ -> asked += URI(url).path; ProvenanceResponse(200, emptyMap(), composeBody(URI(url).path)) }, cache)
        val budget = FetchBudget(1)
        assertTrue(svc.fetchComposeFile(hex40("c0"), "prod/f0.yaml", budget) is ComposeFileFetch.Digest)
        assertEquals(ComposeFileFetch.Failed, svc.fetchComposeFile(hex40("c1"), "prod/f1.yaml", budget))
        assertNull(svc.fetchComposeBody(DeployLog.Source(hex40("c2"), "prod/f2.yaml", ""), budget))
        assertEquals("only the first fetch went to the network", 1, asked.size)
        assertEquals("an over-budget answer was kept", listOf(ProvenanceService.COMPOSE_FILE_KEY + hex40("c0") + "/prod/f0.yaml"), cache.load().keys.toList())
        assertTrue("an over-budget answer was cached", svc.fetchComposeFile(hex40("c1"), "prod/f1.yaml") is ComposeFileFetch.Digest)
    }

    /** The chat path's body fetches draw on the same budget as the pairs: 10 pairs + 1000 bodies = the budget, no more. */
    @Test fun aRunawayBodyListStopsAtTheBudget() = runTest {
        val asked = ArrayList<String>()
        val svc = service({ url, _ -> asked += URI(url).path; ProvenanceResponse(200, emptyMap(), composeBody(URI(url).path)) })
        val budget = FetchBudget()
        for (i in 0 until 10) svc.fetchComposeFile(hex40("p$i"), "prod/p$i.yaml", budget)
        val sources = (0 until ComposeFiles.FETCH_BUDGET * 5).map { i ->
            DeployLog.Source(hex40("b$i"), "prod/f$i.yaml", sha256Of(composeBody(composePath(hex40("b$i"), "prod/f$i.yaml"))))
        }
        val bodies = sources.mapNotNull { svc.fetchComposeBody(it, budget) }
        assertEquals("pairs + bodies made ${asked.size} GitHub fetches", ComposeFiles.FETCH_BUDGET, asked.size)
        assertEquals(ComposeFiles.FETCH_BUDGET - 10, bodies.size)
        assertTrue("every body was read past the budget", bodies.size < sources.size)
    }

    // --- round 3 (2026-12-16, kit sendgate 0.9.10 unboundCasesRule): the compose files' size cap and the cache's bounds ---

    /**
     * protects: one unbound-log rule on both platforms (the ), round 3 item 4: each compose-file body is asked for with
     * `Range: bytes=0-524288`, and a body over 512 KB is not read: couldn't-check (it allows, and never accuses), never a digest, never kept.
     * A partial answer that is not the whole file is couldn't-check too: its hash is no file's. Whoever serves an unbound log names the files.
     */
    @Test fun aComposeFileIsAskedForWithItsRangeAndABodyOverTheCapIsNotRead() = runTest {
        val headers = ArrayList<Map<String, String>>()
        val cap = 524_288
        val small = composeBody("small")
        var answer = ProvenanceResponse(206, mapOf("content-range" to "bytes 0-${small.size - 1}/${small.size}"), small)
        val cache = InMemoryProvenanceCacheStore()
        val svc = service({ _, h -> headers += h; answer }, cache)
        // the whole file, served as a range: read, hashed, kept
        assertEquals(ComposeFileFetch.Digest(sha256Of(small), listOf("svc")), svc.fetchComposeFile(hex40("r0"), "prod/a.yaml"))
        // one byte past the cap, as a 206 of the range asked for and as a 200 that ignored it: not read
        val over = ByteArray(cap + 1) { 'a'.code.toByte() }
        answer = ProvenanceResponse(206, mapOf("content-range" to "bytes 0-$cap/${cap * 4}"), over)
        assertEquals(ComposeFileFetch.Failed, svc.fetchComposeFile(hex40("r1"), "prod/big.yaml"))
        answer = ProvenanceResponse(200, emptyMap(), over)
        assertEquals(ComposeFileFetch.Failed, svc.fetchComposeFile(hex40("r2"), "prod/big.yaml"))
        assertNull(svc.fetchComposeBody(DeployLog.Source(hex40("r3"), "prod/big.yaml", sha256Of(over))))
        // round 4 (kit sendgate 0.9.11 `recipe: tooLarge`): the recipe over the cap is its own outcome, not a failed fetch; never a mismatch
        assertEquals(ModelLayerFetch.TooLarge, svc.fetchModelLayerManifest("prod/big.yaml", hex40("r4"), sha256Of(over)))
        assertEquals(ModelLayerFetch.TooLarge, svc.fetchModelLayerManifest("prod/big.yaml", hex40("r4"), "0".repeat(64)))
        answer = ProvenanceResponse(206, mapOf("content-range" to "bytes 0-$cap/${cap * 4}"), over)
        assertEquals("a full range of a longer file", ModelLayerFetch.TooLarge, svc.fetchModelLayerManifest("prod/big.yaml", hex40("r4"), sha256Of(over)))
        // exactly the cap is read
        val atCap = ByteArray(cap) { 'a'.code.toByte() }
        answer = ProvenanceResponse(200, emptyMap(), atCap)
        assertEquals(sha256Of(atCap), (svc.fetchComposeFile(hex40("r5"), "prod/cap.yaml") as ComposeFileFetch.Digest).sha256)
        // a slice that is not the whole file, or a 206 that doesn't say what it is a slice of: never hashed as the file
        answer = ProvenanceResponse(206, mapOf("content-range" to "bytes 0-${small.size - 1}/${small.size + 10}"), small)
        assertEquals(ComposeFileFetch.Failed, svc.fetchComposeFile(hex40("r6"), "prod/slice.yaml"))
        answer = ProvenanceResponse(206, emptyMap(), small)
        assertEquals(ComposeFileFetch.Failed, svc.fetchComposeFile(hex40("r7"), "prod/slice.yaml"))
        assertEquals(ModelLayerFetch.FetchFailed, svc.fetchModelLayerManifest("prod/slice.yaml", hex40("r8"), sha256Of(small)))
        assertTrue("every compose-file request carries the range: $headers", headers.isNotEmpty() && headers.all { it["Range"] == "bytes=0-524288" })
        assertEquals("only the two files read whole are kept", 2, cache.load().size)
    }

    /**
     * protects: one unbound-log rule on both platforms (the ), round 4 (kit sendgate 0.9.11 unboundCasesRule: "A 206 is the
     * file only when Content-Range is 'bytes 0-(n-1)/n' for the n bytes received; ... 416 and a short 206 are couldn't-check"). Round 3
     * compared only the total with the bytes received, so `bytes 0-3/n` beside n bytes read as the file. And the bytes hashed are the file's
     * own: the request says `Accept-Encoding: identity` (GitHub's Content-Range counts compressed bytes under gzip), and an answer that is
     * encoded all the same is couldn't-check, never hashed — its digest is no file's, and a mismatch from it would accuse near.ai.
     */
    @Test fun aPartialAnswerIsTheFileOnlyWhenItsContentRangeCoversTheBytesReceivedUnencoded() = runTest {
        val headers = ArrayList<Map<String, String>>()
        val body = composeBody("whole"); val n = body.size
        var answer = ProvenanceResponse(206, mapOf("content-range" to "bytes 0-${n - 1}/$n"), body)
        val svc = service({ _, h -> headers += h; answer })
        assertEquals("bytes 0-(n-1)/n for n bytes is the file", ComposeFileFetch.Digest(sha256Of(body), listOf("svc")), svc.fetchComposeFile(hex40("p0"), "prod/a.yaml"))
        val notTheFile = mapOf(
            "the last byte is not n-1" to ProvenanceResponse(206, mapOf("content-range" to "bytes 0-${n - 2}/$n"), body),
            "the range runs past the bytes received" to ProvenanceResponse(206, mapOf("content-range" to "bytes 0-$n/$n"), body),
            "the slice doesn't start at 0" to ProvenanceResponse(206, mapOf("content-range" to "bytes 1-$n/$n"), body),
            "the total is not stated" to ProvenanceResponse(206, mapOf("content-range" to "bytes 0-${n - 1}/*"), body),
            "a 416" to ProvenanceResponse(416, mapOf("content-range" to "bytes */0"), ByteArray(0)),
            "a gzip-encoded 206" to ProvenanceResponse(206, mapOf("content-range" to "bytes 0-${n - 1}/$n", "content-encoding" to "gzip"), body),
            "a gzip-encoded 200" to ProvenanceResponse(200, mapOf("content-encoding" to "gzip"), body),
        )
        var i = 0
        for ((what, r) in notTheFile) {
            answer = r; i += 1
            assertEquals(what, ComposeFileFetch.Failed, svc.fetchComposeFile(hex40("q$i"), "prod/b.yaml"))
            assertNull(what, svc.fetchComposeBody(DeployLog.Source(hex40("s$i"), "prod/b.yaml", sha256Of(body))))
            // never a mismatch: the recipe's pin is the body's own digest here, so anything but couldn't-check would be a wrong verdict either way
            assertTrue("$what: the recipe is couldn't-check", svc.fetchModelLayerManifest("prod/b.yaml", hex40("t$i"), "0".repeat(64)) !is ModelLayerFetch.HashMismatch)
            assertTrue("$what: the recipe is not verified", svc.fetchModelLayerManifest("prod/b.yaml", hex40("u$i"), sha256Of(body)) !is ModelLayerFetch.Verified)
        }
        // an identity encoding named out loud is the file
        answer = ProvenanceResponse(200, mapOf("content-encoding" to "identity"), body)
        assertEquals(ComposeFileFetch.Digest(sha256Of(body), listOf("svc")), svc.fetchComposeFile(hex40("p1"), "prod/a.yaml"))
        assertTrue("every compose-file request asks for the bytes unencoded: $headers", headers.isNotEmpty() && headers.all { it["Accept-Encoding"] == "identity" && it["Range"] == "bytes=0-524288" })
    }

    /**
     * Android audit round 3, L7 item 2: "old entries are dropped and never read" had no test. An outcome kept under the keys of before the
     * entries carried a time (`composefile:`, `composefile2:`) is never read — the file is asked for again — and is gone at the next save.
     */
    @Test fun aComposeFileOutcomeKeptUnderAnOldKeyIsNeverReadAndIsDroppedAtTheNextSave() = runTest {
        val commit = hex40("old"); val file = "prod/a.yaml"; val body = composeBody("now")
        val cache = InMemoryProvenanceCacheStore()
        // what the two older formats would hold for this file: a digest that is not the file's
        cache.save(mapOf("composefile:$commit/$file" to listOf("f".repeat(64)), "composefile2:$commit/$file" to listOf("e".repeat(64), "stale"), "composefile3:$commit/$file" to listOf("9999999999999", "d".repeat(64), "stale"), "unrelated" to listOf("kept")))
        var asked = 0
        val svc = service({ _, _ -> asked += 1; ProvenanceResponse(200, emptyMap(), body) }, cache)
        assertEquals("the file is asked for, and the digest is the fetched body's", ComposeFileFetch.Digest(sha256Of(body), listOf("svc")), svc.fetchComposeFile(commit, file))
        assertEquals(1, asked)
        assertEquals("the old entries are gone, the rest stays", setOf("${ProvenanceService.COMPOSE_FILE_KEY}$commit/$file", "unrelated"), cache.load().keys)
    }

    /**
     * Android audit round 3, L5: every fetched body was kept in memory for the life of the process (about 920 MB in one pass at the worst).
     * They are bounded now: over the limit the ones put first go, never the one just put.
     */
    @Test fun theComposeBodiesHeldInMemoryAreBounded() {
        val held = ProvenanceService.BoundedBodies(maxBytes = 1000)
        held["a"] = ByteArray(400); held["b"] = ByteArray(400)
        assertEquals(800L, held.bytes)
        held["c"] = ByteArray(400)
        assertNull("the oldest went", held["a"]); assertTrue(held["b"] != null && held["c"] != null)
        assertEquals(800L, held.bytes)
        held["b"] = ByteArray(100)   // the same key again replaces, it is not counted twice
        assertEquals(500L, held.bytes)
        held["big"] = ByteArray(5000)   // over the limit on its own: it is the one just put, so it stays and the others go
        assertTrue(held["big"] != null && held["b"] == null && held["c"] == null)
        assertEquals(32L * 1024 * 1024, ProvenanceService.COMPOSE_BODIES_MAX_BYTES)
    }

    /**
     * protects: one unbound-log rule on both platforms (the ), round 3 item 4: a kept compose-file outcome expires after 30
     * days (it is asked for again), and at most 2000 are kept, the oldest dropped first. Until then they were kept for good, unbounded.
     */
    @Test fun aKeptComposeFileOutcomeExpiresAfterThirtyDaysAndTheCacheIsCapped() = runTest {
        var now = 1_000_000_000_000L
        val asked = ArrayList<String>()
        val cache = InMemoryProvenanceCacheStore()
        val svc = ProvenanceService(http = { url, _ -> asked += URI(url).path; ProvenanceResponse(200, emptyMap(), composeBody(URI(url).path)) }, cache = cache, nowMs = { now })
        cache.save(mapOf("sha256:" + "a".repeat(64) to listOf("another kind of entry")))
        val first = svc.fetchComposeFile(hex40("e0"), "prod/a.yaml")
        now += 30L * 24 * 3600 * 1000
        assertEquals(first, svc.fetchComposeFile(hex40("e0"), "prod/a.yaml"))
        assertEquals("thirty days old is still kept", 1, asked.size)
        now += 1
        assertEquals(first, svc.fetchComposeFile(hex40("e0"), "prod/a.yaml"))
        assertEquals("past thirty days it is asked for again", 2, asked.size)
        // 2000 more, each a millisecond newer: the first is the oldest and goes
        for (i in 1..2000) { now += 1; svc.fetchComposeFile(hex40("e$i"), "prod/a.yaml") }
        val kept = cache.load().keys.filter { hex40("e") !in it && "prod/a.yaml" in it }
        assertEquals("at most 2000 outcomes are kept", 2000, kept.size)
        assertTrue("the oldest was dropped", kept.none { hex40("e0") in it } && kept.any { hex40("e2000") in it })
        // an entry of another kind (a verified image digest) is not this bound's to drop
        assertTrue("the image digest's entry was dropped", "sha256:" + "a".repeat(64) in cache.load())
    }
}
