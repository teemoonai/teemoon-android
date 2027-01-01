// android leads (docs/SDK_ADOPTION.md section 18). When Sigstore is asked and which root counts are the module's rules (TrustedRootKeeperTest); here is
// what the app makes of them: its file, its connection, whom it asks and what the reader is told. The repository is Sigstore's own as it was on 2026-12-24.
package ai.teemoon.confidential

import ai.near.inference.HttpTransport
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.okhttp.OkHttpTransport
import ai.near.sigstore.TrustedRoot
import ai.near.sigstore.TrustedRootUpdateException
import ai.near.sigstore.TrustedRootUpdateFailure
import ai.teemoon.providers.TeemoonHttp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Collections

class SigstoreKeysTest {
    @get:Rule val tmp = TemporaryFolder()
    private val sdk = File("../vendor/nearai-inference-sdk-mobile")
    private val cdn = "https://tuf-repo-cdn.sigstore.dev/"
    private val day = 24 * 3600L
    private var now = Instant.ofEpochSecond(1_798_110_000)
    private val kit = SigstoreKit.positives.first()
    private val compose = "services:\n  a:\n    image: nearaidev/cloud-api@sha256:${kit.expectedDigest}\n"
    private val sidecar = "services:\n  a:\n    image: alpine@sha256:${"1".repeat(64)}\n"

    /** Sigstore's server, or a network without it. */
    private inner class Sigstore(var answer: suspend (String) -> TransportResponse = ::recorded) : HttpTransport {
        val asked: MutableList<TransportRequest> = Collections.synchronizedList(ArrayList())
        override suspend fun stream(request: TransportRequest) = error("nothing here streams")
        override suspend fun send(request: TransportRequest): TransportResponse { asked += request; return answer(request.url) }
    }
    private fun recorded(url: String): TransportResponse = File(sdk, "test-fixtures/mobile/sigstore-root-signing/${url.removePrefix(cdn)}").let {
        if (url.startsWith(cdn) && it.isFile) TransportResponse(200, body = it.readBytes()) else TransportResponse(404) }

    private val file get() = File(tmp.root, CurrentSigstoreKeys.FILE)
    private fun keys(sigstore: HttpTransport) = CurrentSigstoreKeys(file, sigstore) { now }
    private fun service(keys: SigstoreKeys, status: Int = 200) =
        ProvenanceService(ProvenanceVerifier(keys = keys), http = { _, _ -> ProvenanceResponse(status, emptyMap(), kit.attestationJson) }, nowMs = { now.toEpochMilli() })

    /** protects: Sigstore is asked when a build proof of near.ai's is about to be checked, and by nothing before: no launch, no image of another's, no digest nobody published, no answer that is no proof. */
    @Test fun sigstoreIsAskedOnlyWhenAProofIsAboutToBeChecked() = runBlocking {
        val sigstore = Sigstore(); val keys = keys(sigstore)
        assertFalse("made at launch", file.exists())
        service(keys).verifyManifest(sidecar)
        service(keys, status = 404).verifyManifest(compose)
        service(keys, status = 403).verifyManifest(compose)
        ProvenanceService(ProvenanceVerifier(keys = keys), http = { _, _ -> ProvenanceResponse(200, emptyMap(), """{"attestations":[]}""".toByteArray()) }).verifyManifest(compose)
        assertTrue("asked for ${sigstore.asked.map { it.url }}", sigstore.asked.isEmpty() && !file.exists())
        assertTrue(service(keys).verifyManifest(compose).isFullyVerified)
        assertTrue("not asked for a proof", sigstore.asked.isNotEmpty())
        assertTrue(sigstore.asked.all { it.url.startsWith(cdn) && it.method == "GET" && it.body == null })
    }

    // protects: between two of Sigstore's key rotations there may be no keys to check with: that says nothing against an image, is asked again, and ends no check
    @Test fun withNoKeysToUseAProofCouldntBeChecked() = runBlocking {
        var none = true
        val between = object : SigstoreKeys {
            override suspend fun <T> withKeys(check: (TrustedRoot, Boolean) -> T): T =
                if (none) throw TrustedRootUpdateException(TrustedRootUpdateFailure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json") else SigstoreKeys.BuiltIn.withKeys(check)
        }
        val proofs = InMemoryProvenanceProofStore().also { it.save(kit.expectedDigest, kit.attestationJson) }
        for (service in listOf(service(between), ProvenanceService(ProvenanceVerifier(keys = between), http = { _, _ -> error("the proof is kept") }, proofs = proofs))) {
            none = true
            val unchecked = service.verifyManifest(compose)
            assertTrue("$unchecked", unchecked.isInconclusive)
            none = false
            assertTrue("checked again", service.verifyManifest(compose).isFullyVerified)
        }
        none = true
        val launcher = ProvenanceService(ProvenanceVerifier(keys = between), http = { _, _ -> error("the proof is kept") }, proofs = proofs)
            .verify(ImageRef("nearaidev/compose-manager-launcher", kit.expectedDigest)) as ImageProvenance.Unverified
        assertEquals(ImageProvenance.TransientSource.SIGSTORE, (launcher.reason as ImageProvenance.Reason.FetchTransient).from)
        assertTrue("the proof is kept for when there are keys again", proofs.load(kit.expectedDigest).contentEquals(kit.attestationJson))
    }

    /** protects: once a week, the next launch included, and once for the app's check and the SDK's: they share the file by its name. */
    @Test fun oneAnswerServesAWeekOfChecksAndTheNextLaunch() = runBlocking {
        val sigstore = Sigstore()
        assertTrue(service(keys(sigstore)).verifyManifest(compose).isFullyVerified)
        // the update goes on by itself when the machine is slow
        kotlinx.coroutines.withTimeout(60_000) { while (sigstore.asked.size < 5) kotlinx.coroutines.delay(5) }
        kotlinx.coroutines.delay(50)
        val once = sigstore.asked.size
        now = now.plusSeconds(6 * day)
        val nobody = Sigstore { throw IOException("asked again") }
        val r = service(keys(nobody)).verifyManifest(compose) as ManifestProvenance.AllVerified
        assertEquals(0 to once, nobody.asked.size to sigstore.asked.size)
        assertFalse(r.verified.single().usedOlderKeys)
        assertEquals(file.absolutePath, SigstoreKeysFile(file).name)
        NearSdk.clearKept(tmp.root)
        assertFalse("kept after the last near.ai setup went", file.exists())
    }

    /** protects: out of reach for more than a week, the proof still counts and the reader is told so, on the image's row; nothing else on the screen changes. The word goes as soon as Sigstore answers. */
    @Test fun olderKeysAreSaidAndChangeNoVerdict() = runBlocking {
        val sigstore = Sigstore(); val service = service(keys(sigstore))
        suspend fun checked(older: Boolean): ManifestProvenance.AllVerified {
            repeat(60) { (service.verifyManifests(listOf("model" to compose)) as ManifestProvenance.AllVerified).let { if (it.verified.single().usedOlderKeys == older) return it }; now = now.plusSeconds(day) }
            throw AssertionError("older keys never read $older")
        }
        val fresh = service.verifyManifests(listOf("model" to compose)) as ManifestProvenance.AllVerified
        assertFalse(fresh.verified.single().usedOlderKeys)
        kotlinx.coroutines.withTimeout(60_000) { while (sigstore.asked.size < 5) kotlinx.coroutines.delay(5) }
        kotlinx.coroutines.delay(50)
        sigstore.answer = { throw IOException("offline") }
        now = now.plusSeconds(8 * day)
        val stale = checked(older = true)
        assertEquals("only the word differs", fresh, stale.copy(verified = stale.verified.map { it.copy(usedOlderKeys = false) }))
        fun groups(p: ManifestProvenance) = EnclaveGrouping(AttestationRecord.preview, p, null, null, AuditIndex(fixedIndex = null)).groups()
        val rows = groups(stale).flatMap { it.images }
        assertEquals(listOf("nearaidev/cloud-api"), rows.filter { it.usedOlderKeys }.map { it.name })
        assertEquals("the rows are the same but for the word", groups(fresh).flatMap { it.images }, rows.map { it.copy(usedOlderKeys = false) })
        fun summary(p: ManifestProvenance) = AttestationSummary(attestation = AttestationRecord.preview, state = AttestationState.OK, timedOut = false, provider = ai.teemoon.providers.Provider.nearAI,
            lastRequestUsedE2EE = null, lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0, attestationFetchFailed = false, imageProvenance = p).run { listOf(provenanceState, provenanceDetail, headerSeverity, everyCheckPassed) }
        assertEquals(summary(fresh), summary(stale))
        // a proof refused under old keys says it too: it may be the keys that are missing
        val refused = service(keys(sigstore)).verify(ImageRef("nearaidev/cloud-api", "c".repeat(64))) as ImageProvenance.Unverified
        assertTrue("$refused", refused.usedOlderKeys && refused.reason is ImageProvenance.Reason.DigestMismatch)
        sigstore.answer = ::recorded
        // the recorded repository's own signatures have run out by the test's clock: what a success changes is the module's to test. An answer on the day itself:
        now = Instant.ofEpochSecond(1_798_110_000)
        assertFalse((service(keys(sigstore)).verifyManifest(compose) as ManifestProvenance.AllVerified).verified.single().usedOlderKeys)
    }

    /** protects: in one process a proof is not verified at every check, but keys change: again after a day, and at every check while the keys were old, so that the word goes when newer ones are in. */
    @Test fun aProofIsLookedAtAgainAfterADayAndWhileTheKeysWereOld() = runBlocking {
        var older = true; var looks = 0
        val changing = object : SigstoreKeys {
            override suspend fun <T> withKeys(check: (ai.near.sigstore.TrustedRoot, Boolean) -> T): T { looks++; return SigstoreKeys.BuiltIn.withKeys { root, _ -> check(root, older) } }
        }
        val service = service(changing); val image = ImageRef("nearaidev/cloud-api", kit.expectedDigest)
        suspend fun look() = (service.verify(image) as ImageProvenance.Verified).usedOlderKeys to looks
        assertEquals(listOf(true to 1, true to 2), listOf(look(), look()))
        older = false
        assertEquals(listOf(false to 3, false to 3), listOf(look(), look()))
        now = now.plusSeconds(day - 1); assertEquals(false to 3, look())
        now = now.plusSeconds(1); assertEquals(false to 4, look())
    }

    /** protects: with nobody there from the first launch, the keys the app carries check the proof, and that is not called old. */
    @Test fun withoutSigstoreTheKeysInTheAppCheckTheProof() = runBlocking {
        val r = service(keys(Sigstore { throw IOException("offline") })).verifyManifest(compose) as ManifestProvenance.AllVerified
        assertFalse(r.verified.single().usedOlderKeys)
        assertNull(r.verified.single().let { ImageProvenance.Verified(it.sourceRepo!!, "", null, null).failureReason })
    }

    /** protects: what Sigstore's server sees on the app's own connection: four fixed headers, no cookie, no key, nothing of the app; and a redirect is not followed. */
    @Test fun theRequestSaysNothingOfThePhone() = runBlocking {
        val sent: MutableList<Request> = Collections.synchronizedList(ArrayList())
        fun over(status: Int, vararg headers: Pair<String, String>) = OkHttpTransport(TeemoonHttp.builder().addInterceptor { chain ->
            sent += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("").apply { headers.forEach { (k, v) -> header(k, v) } }.body(ByteArray(0).toResponseBody()).build()
        }.build())
        service(keys(over(302, "Location" to "https://elsewhere.invalid/", "Set-Cookie" to "a=b"))).verifyManifest(compose)
        assertEquals(listOf("tuf-repo-cdn.sigstore.dev"), sent.map { it.url.host }.distinct())
        for (r in sent) assertEquals(mapOf("user-agent" to "tuf", "accept" to "*/*", "accept-language" to "*", "accept-encoding" to "identity"), r.headers.names().associate { it.lowercase() to r.header(it) })
    }

    /** protects: a file that can't be kept means nothing is asked, never asked at every check. The local log says so once; the proof's verdict and everything the screen reads are as ever. */
    @Test fun whatCannotBeKeptIsNotAsked() = runBlocking {
        val sigstore = Sigstore(); file.mkdirs(); File(file, "x").writeText("in the way")
        val lines = Collections.synchronizedList(ArrayList<String>())
        val broken = CurrentSigstoreKeys(file, sigstore, { lines += it }) { now }
        val image = ImageRef("nearaidev/cloud-api", kit.expectedDigest)
        val working = ProvenanceVerifier().verify(kit.attestationJson, kit.expectedDigest)
        repeat(3) { assertEquals("a check read the failing file", working, service(broken).verify(image)) }
        assertEquals("a refusal read it", ProvenanceVerifier().verify(kit.attestationJson, "c".repeat(64)), ProvenanceVerifier(keys = broken).verify(kit.attestationJson, "c".repeat(64)))
        assertTrue(sigstore.asked.isEmpty())
        assertEquals(listOf("[provenance] the file for sigstore's keys can't be read, written or kept: they aren't updated"), lines.toList())
        file.deleteRecursively(); file.writeText("not the module's")
        assertTrue(service(keys(sigstore)).verifyManifest(compose).isFullyVerified)
    }

    /** protects: a server that takes the request and says nothing holds a proof for eight seconds at most, once, whatever the number of images; the next check is not held at all. */
    @Test fun aSilentServerHoldsAProofOnceAndNotForLong() = runBlocking {
        val sigstore = Sigstore { awaitCancellation() }; val keys = keys(sigstore)
        val began = System.nanoTime()
        assertTrue(service(keys).verifyManifest(compose).isFullyVerified)
        val first = (System.nanoTime() - began) / 1_000_000_000.0
        assertTrue(service(keys).verifyManifest(compose).isFullyVerified)
        val both = (System.nanoTime() - began) / 1_000_000_000.0
        assertEquals(1, sigstore.asked.size)
        assertTrue("the first took $first s", first in 6.5..20.0)
        assertTrue("the second took ${both - first} s", both - first < 5)
    }
}
