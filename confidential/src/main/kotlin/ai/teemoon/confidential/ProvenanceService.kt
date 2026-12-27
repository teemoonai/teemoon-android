// ports: teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; the fetch service, verifyManifests,
//        fetchModelLayerManifest; the parsers are ProvenanceParsing.kt and
//        the value types ProvenanceTypes.kt)
//        teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; a clean miss is not asked again within the hour; what is kept of it, the proofs and the limit's wait are android-only, 2026-12-24)
// backlog #108 round 3 (kit sendgate 0.9.10 unboundCasesRule; the iOS repo, an earlier commit as handoff/108/108-android.md describes it, the Swift not read here): each compose-file body is
//        asked for with Range: bytes=0-524288 and one over 512 KB is couldn't-check; a kept outcome expires after 30 days, at most 2000 are kept. No port sha is claimed (ports.json note).
// backlog #108 round 4 (kit sendgate 0.9.11; the iOS repo, an earlier commit as handoff/108/108-android.md describes it, the Swift not read here): a 206 is the file only when Content-Range is
//        bytes 0-(n-1)/n for the n bytes received; Accept-Encoding: identity; at most cap+1 bytes are read; a recipe over the cap is ModelLayerFetch.TooLarge; the bodies held in memory are
//        bounded (32 MB). No port sha is claimed (ports.json note).
// ports: teemoon/Confidential/RunningPairCheck.swift (iOS v1.3.0; 1.1.1 audit cut review item 3: fetchComposeFile and fetchComposeBody draw on one FetchBudget per action log)
// ports: teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; fetchAndVerify asks the guessed repo, then the compose repo)
//        teemoon/Confidential/LauncherIndex.swift + ProvenanceService.swift (iOS v1.3.0; the launcher's child → index: prod,
//        latest, the newest 200 of one list; the index signed by its builder; a registry that doesn't answer is T2b);
//        teemoon/Confidential/LauncherIndex.swift (iOS v1.3.0; an in-org signer that isn't the build is worded apart),
//        teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; the registry's outage is worded as Docker Hub's)
//
// Fetches GitHub Artifact Attestations for the image digests named in an
// attested compose manifest and verifies each with ProvenanceVerifier.
// This is the network half of the "running code traces to near.ai's source"
// check; the crypto is in ProvenanceVerifier.kt.
//
// Fail-closed: any image whose attestation can't be fetched or verified
// leaves the overall result unverified.
package ai.teemoon.confidential

import ai.teemoon.providers.TeemoonHttp

import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** One GET's answer: status, response headers (lower-cased names), body. */
data class ProvenanceResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray)

/** The network seam. Throws on transport failure. */
fun interface ProvenanceHttp {
    suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse
    /**
     * [get], reading at most [maxBytes] of the body (backlog #108 round 4; Android audit round 3, L5): a compose file is asked for with
     * maxBytes one over its cap, so a body that comes back at maxBytes is over the cap and the rest is never read. A seam that holds its
     * whole answer already (a test's) may ignore it; the real client must not.
     */
    suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ProvenanceResponse = get(url, headers)
    /** A HEAD: Docker Hub's manifest digest without the bytes (HEADs do not count against its anonymous pull limit). */
    suspend fun head(url: String, headers: Map<String, String>): ProvenanceResponse = get(url, headers)
}

class OkHttpProvenanceHttp(private val client: OkHttpClient = TeemoonHttp.builder().callTimeout(30, TimeUnit.SECONDS).build()) : ProvenanceHttp {
    override suspend fun get(url: String, headers: Map<String, String>): ProvenanceResponse = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).get(); headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            ProvenanceResponse(r.code, r.headers.names().associate { it.lowercase() to (r.header(it) ?: "") }, r.body.bytes())
        }
    }
    /**
     * At most [maxBytes] are taken off the wire, then the call is closed: a 200 that ignores Range (or a host that lies about a 206) can't
     * make the app hold a body of any size. Until round 4 `r.body.bytes()` read it whole before the size was looked at.
     */
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): ProvenanceResponse = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).get(); headers.forEach { (k, v) -> b.header(k, v) }
        val call = client.newCall(b.build())
        call.execute().use { r ->
            val source = r.body.source()
            source.request(maxBytes.toLong())   // false when the body is shorter: what there is has been buffered
            val bytes = source.buffer.readByteArray(minOf(source.buffer.size, maxBytes.toLong()))
            // Cancelled before it is closed: closing an unread HTTP/1 body makes OkHttp read on for a while to reuse the connection (43 MB
            // of a 64 MB body over loopback, OkHttpProvenanceHttpTest). A body that filled maxBytes is over the cap: drop the connection.
            if (bytes.size >= maxBytes) call.cancel()
            ProvenanceResponse(r.code, r.headers.names().associate { it.lowercase() to (r.header(it) ?: "") }, bytes)
        }
    }
    override suspend fun head(url: String, headers: Map<String, String>): ProvenanceResponse = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).head(); headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r -> ProvenanceResponse(r.code, r.headers.names().associate { it.lowercase() to (r.header(it) ?: "") }, ByteArray(0)) }
    }
}

/**
 * What was learned and is no proof: compose files' digests, the launcher's index, "GitHub has none" and "no index". A verified image is
 * NOT here: only its proof is kept, and verified again ([ProvenanceProofStore]). The outcomes earlier builds kept under the bare digest
 * are not read, and go at the next save.
 */
interface ProvenanceCacheStore {
    fun load(): Map<String, List<String>>
    fun save(cache: Map<String, List<String>>)
}

class InMemoryProvenanceCacheStore : ProvenanceCacheStore {
    private var cache: Map<String, List<String>> = emptyMap()
    override fun load() = cache
    override fun save(cache: Map<String, List<String>>) { this.cache = cache }
}

/** A JSON file beside the app's other state; unreadable content is treated as empty (a cache, never evidence). */
class FileProvenanceCacheStore(private val file: File) : ProvenanceCacheStore {
    private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    /**
     * The file is read once per launch; every later load answers from memory. A cold verification asked ~47 times, and
     * each read and decoded the whole file — the typing lag of a cold start on a phone deep in swap (2026-11-06).
     */
    private var memory: Map<String, List<String>>? = null
    @Synchronized override fun load(): Map<String, List<String>> = memory ?: (
        if (!file.exists()) emptyMap() else runCatching { Json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyMap())
    ).also { memory = it }
    @Synchronized override fun save(cache: Map<String, List<String>>) {
        memory = cache
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp"); tmp.writeText(Json.encodeToString(serializer, cache))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

/**
 * The published attestations of the images that verified, as GitHub served them, by image digest. Untrusted: whoever reads one verifies it
 * again, against Sigstore's roots and that digest ([ProvenanceService.verify]), so a file changed on disk can only fail.
 */
interface ProvenanceProofStore {
    fun load(digest: String): ByteArray?
    fun save(digest: String, proof: ByteArray)
    fun remove(digest: String)
}

class InMemoryProvenanceProofStore : ProvenanceProofStore {
    private val kept = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    override fun load(digest: String): ByteArray? = kept[digest]
    override fun save(digest: String, proof: ByteArray) { kept[digest] = proof }
    override fun remove(digest: String) { kept.remove(digest) }
}

/** One file per digest in [directory], at most [MAX_FILES] of at most [MAX_BYTES] (8 MB in all), the oldest dropped first. Best effort: what can't be kept is asked for again. */
class FileProvenanceProofStore(private val directory: File) : ProvenanceProofStore {
    private fun file(digest: String): File? = digest.takeIf { d -> d.length == 64 && d.all { it in '0'..'9' || it in 'a'..'f' } }?.let { File(directory, it) }
    @Synchronized override fun load(digest: String): ByteArray? = file(digest)?.takeIf { it.isFile && it.length() <= MAX_BYTES }?.let { runCatching { it.readBytes() }.getOrNull() }
    @Synchronized override fun save(digest: String, proof: ByteArray) {
        val to = file(digest) ?: return
        if (proof.size > MAX_BYTES) return
        runCatching {
            directory.mkdirs()
            val tmp = File(directory, "$digest.tmp"); tmp.writeBytes(proof)
            if (!tmp.renameTo(to)) tmp.delete()
            directory.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(MAX_FILES).filter { it != to }.forEach { it.delete() }
        }
    }
    @Synchronized override fun remove(digest: String) { file(digest)?.delete() }

    companion object {
        const val DIRECTORY = "provenance-proofs"
        const val MAX_FILES = 64
        const val MAX_BYTES = 128 * 1024
    }
}

class ProvenanceService(
    val verifier: ProvenanceVerifier = ProvenanceVerifier(),
    private val http: ProvenanceHttp = OkHttpProvenanceHttp(),
    private val cache: ProvenanceCacheStore = InMemoryProvenanceCacheStore(),
    /** The proofs of the images that verified: on the phone, files out of backups (AppState). */
    private val proofs: ProvenanceProofStore = InMemoryProvenanceProofStore(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    /** Where the compose-file work runs: never the session's (main) thread — the cache, the hashes and the parse. */
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        /**
         * The whole recipe fetch, like one running-pair fetch: a slow or black-holed GitHub ends as a failed fetch (iOS
         * ProvenanceService.modelLayerDeadline, round 5 of backlog #108, L5; kit sendgate 0.9.13 "The recipe fetch has a deadline").
         */
        const val MODEL_LAYER_DEADLINE_MS = 5_000L
        /** A digest every candidate repo answered 404 for: asked again after an hour, and not by every pass of every launch meanwhile. */
        const val MISS_TTL_MS: Long = 3_600_000
        /** How long a proof that verified is not verified again in one process. */
        const val VERIFIED_TTL_MS: Long = 24 * 3_600_000L
        /** Cache key prefix for such a digest (digest → [epoch ms]). */
        const val MISS_KEY = "miss:"
        /**
         * How long nothing is asked of a host that refused for its limit and named no time: GitHub's own rule for its secondary limit. At
         * most [LIMIT_WAIT_MAX_MS], its limit's whole window, whatever it names or this phone's clock makes of it.
         */
        const val LIMIT_WAIT_MS: Long = 60_000
        const val LIMIT_WAIT_MAX_MS: Long = 3_600_000
        /** How many entries of one small kind the cache keeps, the newest: indexes, "no index", misses. */
        const val MAX_KEPT_OF_A_KIND = 64
        /** Cache key prefix for a child digest's resolved index (child → [index digest, the index's bytes in base64]): read only when those bytes list the child again. */
        const val INDEX_KEY = "index:"
        /** Cache key prefix for "no index found" (child → [epoch ms]), asked again after [NO_INDEX_TTL_MS]. */
        const val NO_INDEX_KEY = "noindex:"
        /** (c): "composefile:<commit>/<file>" → [sha256 of the body]. */
        const val COMPOSE_FILE_KEY = "composefile4:"   // 4: [kept at (epoch ms), digest, "read" or "unread", service names…]; 3 kept the names of a file that isn't read
        /** What earlier builds kept and nothing reads: compose files before they carried a time, and a verified image's outcome under its bare digest. */
        private val LEGACY_COMPOSE_FILE_KEYS = listOf("composefile:", "composefile2:", "composefile3:")
        private val LEGACY_OUTCOME = Regex("[0-9a-fA-F]{64}")
        private val KINDS = listOf(COMPOSE_FILE_KEY, INDEX_KEY, NO_INDEX_KEY, MISS_KEY)
        /** The year 9999, so a reset time in seconds is one in milliseconds too. */
        private const val MAX_EPOCH_SECONDS = 253_402_300_799L
        private const val READ = "read"
        /**
         * A compose file's size cap (backlog #108 round 3, pm 2026-12-16; iOS the same): the body is asked for as a range one byte longer
         * than this, and a body over it is not read. Since the running comparison runs under a log no hardware confirms, whoever serves that
         * log names the files; the largest live compose file is about 50 KB.
         */
        const val COMPOSE_FILE_MAX_BYTES = 524_288
        const val COMPOSE_FILE_RANGE = "bytes=0-$COMPOSE_FILE_MAX_BYTES"
        /**
         * What every compose-file request carries (round 4, kit sendgate 0.9.11). `Accept-Encoding: identity`: GitHub's Content-Range counts
         * COMPRESSED bytes when the body is gzip-encoded, so a range of an encoded body is not a range of the file. OkHttp adds its own
         * transparent `Accept-Encoding: gzip` only when a request carries neither Accept-Encoding nor Range (BridgeInterceptor), so with Range
         * set it sent none; saying identity here makes the request the same whatever the client library, a proxy or a later OkHttp does
         * (OkHttpProvenanceHttpTest asks a real server with the real client). An answer that is encoded all the same is never hashed.
         */
        val COMPOSE_FILE_HEADERS = mapOf("Range" to COMPOSE_FILE_RANGE, "Accept-Encoding" to "identity")
        /**
         * The bodies kept in memory for the chat path, in bytes (round 4; Android audit round 3, L5; iOS holds 32 MB of verified bodies).
         * Every fetched body was kept for the life of the process, for logs nothing confirms too: nine logs of 200 files of 512 KB is about
         * 920 MB. Over this the oldest go; a body that went is asked for again when the chat path needs it.
         */
        const val COMPOSE_BODIES_MAX_BYTES: Long = 32L * 1024 * 1024
        /** A kept compose-file outcome is asked for again after this, and at most [COMPOSE_FILE_MAX_KEPT] are kept, the oldest dropped first (round 3; iOS 30 days, 2000 entries). */
        const val COMPOSE_FILE_TTL_MS: Long = 30L * 24 * 3600 * 1000
        const val COMPOSE_FILE_MAX_KEPT = 2000
        const val NO_INDEX_TTL_MS: Long = 24 * 3_600_000L
        /** The tag scan's ceiling: the newest this many of one list (iOS LauncherIndex.scanCap). */
        const val MAX_TAGS = 200
        /**
         * The only repositories whose index is looked up on Docker Hub: the maintainer approved the two hosts for the launcher's
         * index alone (audit, 2026-10-31: pull scope repository:nearaidev/compose-manager-launcher, nothing else). Any
         * other image without its own attestation stays the ordinary provenance failure.
         */
        val INDEX_REPOS = setOf("nearaidev/compose-manager-launcher")
        /** Tags tried before any listing, in this order (the maintainer 2026-10-31: "prod/latest first"; iOS LauncherIndex.firstTags). */
        val FIRST_TAGS = listOf("prod", "latest")

        /** The one signer the index's attestation may carry (org-level trust is not enough here; iOS LauncherIndex (iOS v1.3.0)). */
        const val BUILDER_REPOSITORY = "https://github.com/nearai/compose-manager"
        const val BUILDER_REF = "refs/heads/master"
        const val BUILDER = "$BUILDER_REPOSITORY/.github/workflows/build.yml@$BUILDER_REF"

        /**
         * [outcome] is the index attestation's verdict; anything not signed by [BUILDER] is refused. An in-org signer is
         * worded apart from an out-of-org one: "outside near.ai's org" would be false for it (iOS).
         */
        fun signedByItsBuilder(outcome: ImageProvenance): ImageProvenance {
            if (outcome !is ImageProvenance.Verified) return outcome
            if (outcome.repositoryURL == BUILDER_REPOSITORY && outcome.workflowIdentity == BUILDER && outcome.sourceRef == BUILDER_REF) return outcome
            val inOrg = BuildIdentityPolicy.nearAI.any { it.repository(outcome.workflowIdentity) != null }
            return ImageProvenance.Unverified(if (inOrg) ImageProvenance.Reason.IdentityNotThisBuild(outcome.workflowIdentity)
                else ImageProvenance.Reason.IdentityNotTrusted(outcome.workflowIdentity))
        }

        /** The instance the session's service seams use; the app installs a file-backed cache at startup. */
        @Volatile var default: ProvenanceService = ProvenanceService()

        private fun sha256Hex(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).toHex()
    }

    /**
     * Fetches the model-layer compose YAML at the attested commit and path and
     * hash-checks it against the action log's pinned `file_sha256`. The three
     * outcomes are DISTINCT and must stay so: a hashMismatch is an adversarial
     * integrity break (the recipe on disk is not what the signed action log
     * pinned — fail loud), while a fetchFailed is transient (GitHub
     * unreachable / throttled — never accuse near.ai of tampering over a
     * network blip). Collapsing the two makes the loud tamper state
     * unreachable and the seam check fail open.
     */
    suspend fun fetchModelLayerManifest(path: String, commit: String, expectedSha256: String): ModelLayerFetch =
        // round 5 of backlog #108, L5: no answer in time is a failed fetch (couldn't-check), never a pass and never a mismatch
        kotlinx.coroutines.withTimeoutOrNull(MODEL_LAYER_DEADLINE_MS) { fetchModelLayerManifestNow(path, commit, expectedSha256) } ?: ModelLayerFetch.FetchFailed

    private suspend fun fetchModelLayerManifestNow(path: String, commit: String, expectedSha256: String): ModelLayerFetch {
        // 1.1.1 audit B15 (iOS): a commit or path that could point elsewhere is a failed fetch — never a mismatch
        if (!ComposeFiles.fetchable(commit, path)) return ModelLayerFetch.FetchFailed
        val url = ComposeFiles.url(commit, path)
        return try {
            // not the whole file: couldn't-check, a transient failure, never a mismatch (round 3). Over the cap: its own outcome, not read
            // and not transient (round 4, kit sendgate 0.9.11 `recipe: tooLarge`)
            // one of the running files: a walk that has read it this launch, or is asking for it, has it for this too
            val key = "$commit/$path"
            val held = composeBodies[key]?.takeIf { sha256Hex(it) == expectedSha256.lowercase() }?.let { ComposeFileBody.Whole(it) }
            val r = when (val got = held ?: composeFile(url)) {
                is ComposeFileBody.Whole -> got.also { composeBodies[key] = it.body }
                ComposeFileBody.TooLarge -> return ModelLayerFetch.TooLarge
                ComposeFileBody.NotFound, ComposeFileBody.Unread -> return ModelLayerFetch.FetchFailed
            }
            val digest = sha256Hex(r.body)
            if (digest != expectedSha256.lowercase()) {
                log("model-layer compose hash mismatch: attested $expectedSha256 got $digest")
                return ModelLayerFetch.HashMismatch(expectedSha256.lowercase(), digest)
            }
            ModelLayerFetch.Verified(String(r.body, Charsets.UTF_8))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { ModelLayerFetch.FetchFailed }
    }

    /**
     * (c) A running service's compose file at its pinned commit, as its body's digest (audit's option A, 2026-11-04). A
     * digest is kept in the provenance cache on disk with no expiry, as (d) keeps an index by digest: a commit's file
     * never changes, and a cold launch refetching up to ten files from a shared IP is where GitHub's rate limit bites
     * first (audit). A 404 or a failed fetch is asked again next time — a network blip must never stand as a verdict,
     * and a file may yet be published.
     */
    suspend fun fetchComposeFile(commit: String, file: String, budget: FetchBudget = FetchBudget()): ComposeFileFetch = withContext(io) {
        if (!ComposeFiles.fetchable(commit, file)) return@withContext ComposeFileFetch.Failed   // 1.1.1 audit B15: never in a URL
        val key = "$COMPOSE_FILE_KEY$commit/$file"
        // kept as [kept at, digest, service names…]: a whole-file entry's walk reads the names (audit's rule A, 2026-11-06). Past
        // [COMPOSE_FILE_TTL_MS] the entry is not read and the file is asked for again (round 3: it was kept for good).
        cache.load()[key]?.takeIf { it.size >= 3 }?.let { kept ->
            val at = kept[0].toLongOrNull()
            if (at != null && nowMs() - at <= COMPOSE_FILE_TTL_MS) return@withContext ComposeFileFetch.Digest(kept[1], kept.drop(3).takeIf { kept[2] == READ })
        }
        // read this launch for the model's recipe; one whose entry above has run out is asked for all the same
        val held = if (key in cache.load()) null else composeBodies["$commit/$file"]
        // One budget per action log (iOS): a fetch past it is couldn't-check, nothing is asked and nothing is kept.
        try {
            when (val r = held?.let { ComposeFileBody.Whole(it) } ?: composeFile(ComposeFiles.url(commit, file), budget)) {
                is ComposeFileBody.Whole -> {
                    composeBodies["$commit/$file"] = r.body   // the chat path reads it this launch: never asked twice
                    val digest = sha256Hex(r.body)
                    // the digest is the file's either way, and is compared; the services of one that isn't read are unknown, not none
                    val text = String(r.body, Charsets.UTF_8)
                    val names = if (ComposeFile.refusal(text) == null) DeployLog.serviceNames(text) else null
                    keep(key, listOf(nowMs().toString(), digest, if (names == null) "unread" else READ) + names.orEmpty())
                    ComposeFileFetch.Digest(digest, names)
                }
                ComposeFileBody.NotFound -> ComposeFileFetch.NotFound
                // an outage, a body over the size cap, a slice that isn't the whole file, an encoded body: couldn't-check, nothing kept
                ComposeFileBody.Unread, ComposeFileBody.TooLarge -> ComposeFileFetch.Failed
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { ComposeFileFetch.Failed }
    }

    /** What asking for a compose file at its commit gave. */
    private sealed interface ComposeFileBody {
        /** The whole file, at most [COMPOSE_FILE_MAX_BYTES], unencoded: the only answer whose bytes are hashed. */
        class Whole(val body: ByteArray) : ComposeFileBody
        data object NotFound : ComposeFileBody
        /** The file is over [COMPOSE_FILE_MAX_BYTES]: reached, not read. Couldn't-check for a running file; the recipe's own outcome. */
        data object TooLarge : ComposeFileBody
        data object Unread : ComposeFileBody
    }

    /** One file on its way, and how many wait for it. */
    private class Flight(val answer: Deferred<ComposeFileBody>, var waiting: Int = 0)
    private val flights = HashMap<String, Flight>()

    /**
     * [askForComposeFile], once for everyone who wants the file while it is on its way: near.ai's enclaves for one model run much the same files, and the model's
     * recipe is one of them. Who joins spends nothing of its log's [budget]; one that is spent asks nothing. One caller giving up leaves the others their
     * answer; a request nobody waits for any more is cancelled (iOS RunningPairCheck.fetch, 2026-12-24).
     */
    private suspend fun composeFile(url: String, budget: FetchBudget? = null): ComposeFileBody {
        val dispatcher = currentCoroutineContext()[ContinuationInterceptor] ?: Dispatchers.Default
        val flight = synchronized(flights) {
            (flights[url] ?: run {
                if (budget?.take() == false) return ComposeFileBody.Unread
                Flight(CoroutineScope(SupervisorJob() + dispatcher).async { askForComposeFile(url) }).also { flights[url] = it }
            }).also { it.waiting++ }
        }
        try {
            return flight.answer.await()
        } finally {
            synchronized(flights) {
                flight.waiting--
                if ((flight.waiting == 0 || flight.answer.isCompleted) && flights[url] === flight) flights.remove(url)
                if (flight.waiting == 0) flight.answer.cancel()
            }
        }
    }

    /**
     * One compose file (a running file, a chat-path body, the model recipe) from raw.githubusercontent.com, asked for with
     * `Range: bytes=0-524288` and `Accept-Encoding: identity` (backlog #108 rounds 3 and 4, pm 2026-12-16; iOS asks the same). One byte
     * more than the cap is asked for, and at most that many are read ([ProvenanceHttp.get] with maxBytes), so a file over the cap shows as
     * over it: it is not hashed and counts as couldn't-check — it allows, unless a mismatch is already known — never as a mismatch.
     *
     * Kit sendgate 0.9.11: a 206 is the file only when its Content-Range is `bytes 0-(n-1)/n` for the n bytes received. Round 3 compared
     * the total with the bytes received and never looked at the last byte. A shorter slice hashed as the file would accuse near.ai of
     * running something else, so a short 206, a 206 that doesn't say what it is a slice of, a 416 and any answer with a Content-Encoding
     * other than identity are couldn't-check. Throws on a transport failure, as [ProvenanceHttp.get] does.
     */
    private suspend fun askForComposeFile(url: String): ComposeFileBody {
        // refused for its limit a moment ago: not asked, couldn't-check, as the refusal itself was
        val r = asked(url) { http.get(url, COMPOSE_FILE_HEADERS, COMPOSE_FILE_MAX_BYTES + 1) } ?: return ComposeFileBody.Unread
        if (r.status == 404) return ComposeFileBody.NotFound
        // the bytes in hand are not the file's: its digest is no file's (GitHub's Content-Range counts these bytes, not the file's)
        val encoding = r.headers["content-encoding"]?.trim()?.lowercase().orEmpty()
        if (encoding.isNotEmpty() && encoding != "identity") return ComposeFileBody.Unread
        val n = r.body.size.toLong()
        return when (r.status) {
            // a 200 ignored the range: all of it up to cap+1 bytes is in hand, so more than the cap is a file over it
            200 -> if (n > COMPOSE_FILE_MAX_BYTES) ComposeFileBody.TooLarge else ComposeFileBody.Whole(r.body)
            206 -> {
                // "bytes 0-<last>/<total>"
                val range = Regex("""^bytes 0-([0-9]+)/([0-9]+)$""").matchEntire(r.headers["content-range"]?.trim().orEmpty())
                val last = range?.groupValues?.get(1)?.toLongOrNull()
                val total = range?.groupValues?.get(2)?.toLongOrNull()
                when {
                    // not a slice from 0 that says its size, or not the slice these bytes are: never hashed
                    last == null || total == null || n == 0L || last != n - 1 -> ComposeFileBody.Unread
                    // the whole file: bytes 0-(n-1)/n
                    total == n -> if (n > COMPOSE_FILE_MAX_BYTES) ComposeFileBody.TooLarge else ComposeFileBody.Whole(r.body)
                    // the whole range asked for, of a file that says it is longer than the cap
                    n == COMPOSE_FILE_MAX_BYTES + 1L && total > n -> ComposeFileBody.TooLarge
                    // a short 206: part of the file
                    else -> ComposeFileBody.Unread
                }
            }
            // a 416, an outage, anything else
            else -> ComposeFileBody.Unread
        }
    }

    /**
     * One entry into the cache, in one step: the compose files and the images are asked about at the same time, and two saves of what each
     * had read lost one another's entries. What earlier builds kept and nothing reads goes here, and each kind is held to its own number, the newest staying. Until
     * 2026-12-24 one number held for all: past 64 entries, which one model's compose files alone pass, every image that verified
     * dropped all the others and every compose file, and GitHub was asked for them again.
     */
    private fun keep(key: String, value: List<String>) = synchronized(cache) {
        val all = cache.load() + (key to value)
        fun newest(prefix: String, most: Int, at: (List<String>) -> Long) = all.entries.filter { it.key.startsWith(prefix) }
            .sortedByDescending { if (it.key == key) Long.MAX_VALUE else at(it.value) }.take(most).associate { it.key to it.value }
        fun time(v: List<String>) = v.firstOrNull()?.toLongOrNull() ?: 0L
        val bounded = newest(COMPOSE_FILE_KEY, COMPOSE_FILE_MAX_KEPT, ::time) + newest(INDEX_KEY, MAX_KEPT_OF_A_KIND) { 0L } +
            newest(NO_INDEX_KEY, MAX_KEPT_OF_A_KIND, ::time) + newest(MISS_KEY, MAX_KEPT_OF_A_KIND, ::time)
        cache.save(bounded + all.filterKeys { k -> KINDS.none { k.startsWith(it) } && LEGACY_COMPOSE_FILE_KEYS.none { k.startsWith(it) } && !LEGACY_OUTCOME.matches(k) })
    }

    /** Until when nothing is asked of a host that refused for its limit (epoch ms). In memory: a new launch asks once and learns it again. */
    private val limited = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * [ask], a request to [url]'s host, unless that host refused for its limit and its time isn't over: then null, and nothing is asked.
     * GitHub allows 60 unauthenticated requests an hour for an address, which phones behind one carrier share. A 403 or 429, or an answer
     * that says none are left, stops every request to that host until the time it names. Never evidence: the caller couldn't check.
     */
    private suspend fun asked(url: String, ask: suspend () -> ProvenanceResponse): ProvenanceResponse? {
        val host = java.net.URI(url).host
        if ((limited[host] ?: 0) > nowMs()) return null
        val r = ask()
        val none = r.headers["x-ratelimit-remaining"] == "0"
        if (r.status == 403 || r.status == 429 || none) {
            val named = r.headers["retry-after"]?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { it.coerceAtMost(LIMIT_WAIT_MAX_MS / 1000) * 1000 }
                ?: r.headers["x-ratelimit-reset"]?.trim()?.toLongOrNull()?.takeIf { none && it in 0..MAX_EPOCH_SECONDS }?.let { it * 1000 - nowMs() }
            limited[host] = nowMs() + maxOf(named ?: 0, LIMIT_WAIT_MS).coerceAtMost(LIMIT_WAIT_MAX_MS)
            log("[provenance] $host answered ${r.status}${if (none) ", none left" else ""}: not asked for ${(limited.getValue(host) - nowMs()) / 1000} s")
        }
        return r
    }

    /** Bodies fetched this launch, for the chat path. Memory only: a file at a commit never changes (iOS). */
    private val composeBodies = BoundedBodies(COMPOSE_BODIES_MAX_BYTES)
    /** Tests: how many bytes of compose bodies are held now. */
    internal val composeBodyBytesHeld: Long get() = composeBodies.bytes

    /** Bodies by "<commit>/<file>", at most [maxBytes] in all: over it the ones put first go, never the one just put. */
    internal class BoundedBodies(private val maxBytes: Long) {
        private val held = LinkedHashMap<String, ByteArray>()
        var bytes = 0L; private set
        @Synchronized operator fun get(key: String): ByteArray? = held[key]
        @Synchronized operator fun set(key: String, body: ByteArray) {
            held.remove(key)?.let { bytes -= it.size }
            held[key] = body; bytes += body.size
            val oldest = held.entries.iterator()
            while (bytes > maxBytes && oldest.hasNext()) { val e = oldest.next(); if (e.key != key) { bytes -= e.value.size; oldest.remove() } }
        }
    }

    /**
     * A running revision's file, as text, for the chat path and the answering proxy: the same commit-addressed URL as
     * [fetchComposeFile], and only a body that hashes to what the log pins for it. null: not fetched, or not that file.
     */
    suspend fun fetchComposeBody(source: DeployLog.Source, budget: FetchBudget = FetchBudget()): String? = withContext(io) {
        if (!ComposeFiles.fetchable(source.commit, source.file)) return@withContext null   // 1.1.1 audit B15: never in a URL
        val key = "${source.commit}/${source.file}"
        val bytes = composeBodies[key] ?: try {
            // the log's budget spent (iOS): no body, couldn't-check
            val r = composeFile(ComposeFiles.url(source.commit, source.file), budget) as? ComposeFileBody.Whole ?: return@withContext null
            r.body.also { composeBodies[key] = it }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return@withContext null }
        if (source.fileSha256.isNotEmpty() && !sha256Hex(bytes).equals(source.fileSha256, ignoreCase = true)) return@withContext null
        // a body that isn't read is one that wasn't had: the path through it is unknown ([ComposeFile])
        String(bytes, Charsets.UTF_8).takeIf { ComposeFile.refusal(it) == null }
    }

    /** Verifies provenance for every near.ai image in [manifest]. Fail-closed for near.ai images; third-party sidecars are classified, not verified. */
    suspend fun verifyManifest(manifest: String): ManifestProvenance = verifyManifests(listOf("" to manifest))

    /** Verifies provenance across several host-labeled attested manifests as one set, deduplicated by digest with host membership merged. */
    /** Main-safe: the manifest parse, the cache file and the signature checks run off the caller's thread. */
    suspend fun verifyManifests(manifests: List<Pair<String, String>>): ManifestProvenance = withContext(kotlinx.coroutines.Dispatchers.Default) { verifyManifestsHere(manifests) }

    private suspend fun verifyManifestsHere(manifests: List<Pair<String, String>>): ManifestProvenance {
        val refs = ProvenanceParsing.imageRefs(manifests)
        val nearAI = refs.filter { ProvenanceParsing.isNearAIImage(it.image) }
        val thirdParty = refs.filter { !ProvenanceParsing.isNearAIImage(it.image) }
        // A manifest whose Compose file names no near.ai image is not something this check can vouch for — fail-closed. One in a start script doesn't stand in for it.
        val verified = ArrayList<ImageRef>(); val failures = ArrayList<ProvenanceFailure>()
        // a file teemoon doesn't read as Docker does verifies nothing, whatever its images do: one may be missing from [refs]
        for ((host, manifest) in manifests) ComposeFile.refusal(manifest)?.let { why ->
            log("provenance: the $host compose file isn't read: $why")
            failures.add(ProvenanceFailure(ImageRef("compose file", "", hosts = listOf(host).filter { it.isNotEmpty() }), ImageProvenance.Unverified(ImageProvenance.Reason.ComposeFileUnread(why))))
        }
        if (nearAI.all { it.isScriptOnly }) return ManifestProvenance.Incomplete(emptyList(), failures, thirdParty)
        for (ref in nearAI) {
            when (val outcome = verify(ref)) {
                is ImageProvenance.Verified -> verified.add(ref.copy(sourceRepo = outcome.repositoryURL, sourceRef = outcome.sourceRef, sourceCommit = outcome.sourceCommit, usedOlderKeys = outcome.usedOlderKeys))
                is ImageProvenance.Unverified -> failures.add(ProvenanceFailure(ref.copy(usedOlderKeys = outcome.usedOlderKeys), outcome))
            }
        }
        return if (failures.isEmpty()) ManifestProvenance.AllVerified(verified, thirdParty) else ManifestProvenance.Incomplete(verified, failures, thirdParty)
    }

    /** Verified in this process, by digest, and when. An attestation is about the digest's bytes, but Sigstore's keys can change: it counts for [VERIFIED_TTL_MS], and not at all when the keys were old. */
    private val verified = java.util.concurrent.ConcurrentHashMap<String, Pair<ImageProvenance.Verified, Long>>()
    private fun remember(digest: String, outcome: ImageProvenance.Verified) { if (outcome.usedOlderKeys) verified.remove(digest) else verified[digest] = outcome to nowMs() }

    /**
     * One image's published attestation, verified. A digest names its bytes for good, so an attestation that verified for it is kept
     * ([proofs]) and GitHub isn't asked for it again, on this launch or the next. What is kept is the attestation and never the verdict: it is
     * verified again when it is read, as a fresh one is (the signature, Sigstore's roots, near.ai's workflow, this digest, the
     * transparency log), once a day in a process. A digest nobody published is asked about once in a pass and then not for an hour.
     */
    suspend fun verify(ref: ImageRef): ImageProvenance {
        val digest = ref.digest.lowercase()
        verified[digest]?.let { (outcome, at) -> if (nowMs() - at in 0 until VERIFIED_TTL_MS) return outcome }
        proofs.load(digest)?.let { kept ->
            when (val again = verifyKept(ref, digest, kept)) {
                is ImageProvenance.Verified -> { remember(digest, again); return again }
                else -> { log("provenance: the kept attestation of ${ref.image} ${digest.take(8)} doesn't verify: asked for again"); proofs.remove(digest) }
            }
        }
        if (recentlyMissed(digest)) {
            return ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404 (asked within the hour)"))
        }
        return fetchAndVerify(ref)
    }

    /** A kept attestation: the image's own, or its index's, which must list the image again by the index's own bytes. */
    private suspend fun verifyKept(ref: ImageRef, digest: String, kept: ByteArray): ImageProvenance? {
        val own = verifier.verify(kept, digest)
        if (own is ImageProvenance.Verified || dockerHubRepo(ref.image) !in INDEX_REPOS) return own
        return cachedIndex(digest)?.let { signedByItsBuilder(verifier.verify(kept, it)) }
    }

    /** [attestation] verified as [outcome] for [digest], now: known in this process, and its proof kept for the next. */
    private fun keepProof(digest: String, attestation: ByteArray, outcome: ImageProvenance.Verified) {
        remember(digest, outcome)
        proofs.save(digest, attestation)
    }

    fun recentlyMissed(digest: String): Boolean {
        val at = cache.load()["$MISS_KEY${digest.lowercase()}"]?.firstOrNull()?.toLongOrNull() ?: return false
        return nowMs() - at in 0 until MISS_TTL_MS
    }

    private sealed interface AttestationFetch {
        class Found(val data: ByteArray) : AttestationFetch
        data object NotFound : AttestationFetch
        data class Transient(val reason: String) : AttestationFetch
    }

    private suspend fun fetchAndVerify(ref: ImageRef): ImageProvenance {
        val repos = ProvenanceParsing.githubRepos(ref.image)
        if (repos.isEmpty()) return ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("no GitHub repo for image ${ref.image}"))
        for (repo in repos) {
            when (val fetched = fetchAttestation(repo, ref.digest)) {
                is AttestationFetch.Found -> {
                    val outcome = verifier.verify(fetched.data, ref.digest)
                    if (outcome is ImageProvenance.Verified) keepProof(ref.digest.lowercase(), fetched.data, outcome)
                    return outcome
                }
                is AttestationFetch.Transient -> return ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient(fetched.reason))
                AttestationFetch.NotFound -> continue
            }
        }
        // A measured CHILD whose attestation was made for its multi-platform index (the launcher, audit 2026-10-30):
        // find the index on Docker Hub and verify ITS attestation (iOS ProvenanceService (iOS v1.3.0)). Content addressing
        // makes the lookup safe; Docker Hub not answering is GitHub not answering — never unpublished.
        if (dockerHubRepo(ref.image) in INDEX_REPOS) when (val lookup = resolveIndex(ref)) {
            is IndexLookup.Found -> verifyThroughIndex(ref, lookup.indexDigest, repos)?.let { return it }
            // worded as Docker Hub's outage, still inconclusive (iOS)
            is IndexLookup.Inconclusive -> return ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient(lookup.why, ImageProvenance.TransientSource.DOCKER_HUB))
            IndexLookup.NotFound -> Unit
        }
        keep("$MISS_KEY${ref.digest.lowercase()}", listOf(nowMs().toString()))
        return ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404"))
    }

    // MARK: - Child → index (Docker Hub) — iOS LauncherIndex (iOS v1.3.0)

    /** What the launcher's child → index lookup found (iOS LauncherIndex.Result). */
    sealed interface IndexLookup {
        /** The index that lists the child for linux/amd64, verified by content hash. */
        data class Found(val indexDigest: String) : IndexLookup
        /** No index near.ai published lists it (within the cap); remembered for a day. */
        data object NotFound : IndexLookup
        /** Network trouble: no evidence either way (T2b) — never unpublished, and no miss is remembered. */
        data class Inconclusive(val why: String) : IndexLookup
    }

    /** The index a child digest was resolved to, when the bytes kept with it are that index and list the child: immutable, so is the answer. */
    fun cachedIndex(childDigest: String): String? {
        val (index, bytes) = cache.load()["$INDEX_KEY$childDigest"]?.takeIf { it.size == 2 } ?: return null
        val body = runCatching { java.util.Base64.getDecoder().decode(bytes) }.getOrNull() ?: return null
        return index.takeIf { ImageIndexResolution.check(body, it, childDigest) is BindingCheck.Verified }
    }

    /**
     * The verified multi-platform index listing [ref] as its linux/amd64 image, from Docker Hub (the maintainer approved
     * auth.docker.io and registry-1.docker.io for near.ai verification only, 2026-10-30), as iOS LauncherIndex.resolve:
     * an anonymous pull token; `prod`, then `latest` (the maintainer 2026-10-31: "prod/latest first"); then the newest tags
     * of ONE list, capped at [MAX_TAGS]. A HEAD per tag for its digest; each new candidate's bytes are fetched and checked
     * by [ImageIndexResolution] (their hash and media type decide, never the HEAD's content type). The first match is
     * kept by child digest; a clean miss is remembered for a day; any trouble on the way is [IndexLookup.Inconclusive].
     */
    private suspend fun resolveIndex(ref: ImageRef): IndexLookup {
        val child = ref.digest.lowercase()
        cachedIndex(child)?.let { return IndexLookup.Found(it) }
        cache.load()["$NO_INDEX_KEY$child"]?.firstOrNull()?.toLongOrNull()?.let { if (nowMs() - it < NO_INDEX_TTL_MS) return IndexLookup.NotFound }
        val repo = dockerHubRepo(ref.image)?.takeIf { it in INDEX_REPOS } ?: return IndexLookup.NotFound
        val token = runCatching {
            val r = http.get("https://auth.docker.io/token?service=registry.docker.io&scope=repository:$repo:pull", emptyMap())
            if (r.status != 200) null else (Json.parseToJsonElement(r.body.decodeToString()) as? JsonObject)?.get("token")?.jsonPrimitive?.contentOrNull
        }.getOrElse { if (it is CancellationException) throw it; null } ?: return IndexLookup.Inconclusive("couldn't get a registry token")
        val auth = mapOf("Authorization" to "Bearer $token", "Accept" to ImageIndexResolution.INDEX_MEDIA_TYPE)
        val tried = HashSet<String>()
        var trouble = false
        suspend fun check(tag: String): Pair<String, ByteArray>? {
            val head = try { http.head("https://registry-1.docker.io/v2/$repo/manifests/$tag", auth) } catch (e: CancellationException) { throw e } catch (e: Exception) { trouble = true; return null }
            if (head.status == 404) return null
            val digest = head.headers["docker-content-digest"]?.takeIf { head.status == 200 && it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
                ?: run { trouble = true; return null }
            if (!tried.add(digest)) return null
            val body = try { http.get("https://registry-1.docker.io/v2/$repo/manifests/sha256:$digest", auth) } catch (e: CancellationException) { throw e } catch (e: Exception) { trouble = true; return null }
            if (body.status != 200) { trouble = true; return null }
            return (digest to body.body).takeIf { ImageIndexResolution.check(body.body, digest, child) is BindingCheck.Verified }
        }
        fun found(at: Pair<String, ByteArray>): IndexLookup {
            val (index, bytes) = at
            keep("$INDEX_KEY$child", listOf(index, java.util.Base64.getEncoder().encodeToString(bytes)))
            log("provenance: ${ref.image} ${child.take(8)} → its linux/amd64 index ${index.take(8)}")
            return IndexLookup.Found(index)
        }
        for (tag in FIRST_TAGS) check(tag)?.let { return found(it) }
        // Neither prod nor latest resolved to an index listing the child: the newest tags of one list, capped.
        val tags = try {
            val r = http.get("https://registry-1.docker.io/v2/$repo/tags/list", auth)
            if (r.status != 200) null
            else ((Json.parseToJsonElement(r.body.decodeToString()) as? JsonObject)?.get("tags") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return IndexLookup.Inconclusive("couldn't list the launcher's tags")
        for (tag in tags.sortedDescending().filter { it !in FIRST_TAGS }.take(MAX_TAGS)) check(tag)?.let { return found(it) }
        if (trouble) return IndexLookup.Inconclusive("some tags couldn't be read")
        keep("$NO_INDEX_KEY$child", listOf(nowMs().toString()))
        return IndexLookup.NotFound
    }

    /**
     * The index's attestation, from the candidate repos, held to its builder ([signedByItsBuilder]). Null: no candidate
     * repo has it either. A verified answer's attestation is kept under the CHILD's digest.
     */
    private suspend fun verifyThroughIndex(ref: ImageRef, index: String, repos: List<String>): ImageProvenance? {
        for (repo in repos) {
            when (val fetched = fetchAttestation(repo, index)) {
                is AttestationFetch.Found -> {
                    val outcome = signedByItsBuilder(verifier.verify(fetched.data, index))
                    if (outcome is ImageProvenance.Verified) {
                        keepProof(ref.digest.lowercase(), fetched.data, outcome)
                        log("provenance: ${ref.image} ${ref.digest.take(8)} attested via its linux/amd64 index ${index.take(8)}")
                    }
                    return outcome
                }
                is AttestationFetch.Transient -> return ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient(fetched.reason))
                AttestationFetch.NotFound -> continue
            }
        }
        return null
    }

    /** `nearaidev/x` or `docker.io/nearaidev/x` → `nearaidev/x`; an image on another registry has no Docker Hub index. */
    private fun dockerHubRepo(image: String): String? {
        val parts = image.split('/')
        return when {
            parts.size == 2 && !parts[0].contains('.') -> image
            parts.size == 3 && (parts[0] == "docker.io" || parts[0] == "index.docker.io") -> "${parts[1]}/${parts[2]}"
            else -> null
        }
    }

    /**
     * [digest]'s attestation at [repo], asked for once. A clean 404 is GitHub's answer; one under its limit is not
     * (observed live 2026-07-19: a digest answered 404 on a device out of its 60 an hour and 200 elsewhere). Until 2026-12-24 a clean one was
     * asked again after 1.5 s, twice for each repo in every check, which spent the limit it was there to see past.
     */
    private suspend fun fetchAttestation(repo: String, digest: String): AttestationFetch {
        val url = "https://api.github.com/repos/$repo/attestations/sha256:$digest"
        val headers = mapOf("Accept" to "application/vnd.github+json", "X-GitHub-Api-Version" to "2022-11-28")
        return try {
            val r = asked(url) { http.get(url, headers) } ?: return AttestationFetch.Transient("GitHub attestations not asked: over its limit")
            when (r.status) {
                200 -> AttestationFetch.Found(r.body)
                404 -> if (r.headers["x-ratelimit-remaining"] == "0") AttestationFetch.Transient("GitHub attestations HTTP 404 under rate limit") else AttestationFetch.NotFound
                // Rate limits (403/429), server errors: no evidence either way.
                else -> AttestationFetch.Transient("GitHub attestations HTTP ${r.status}")
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { AttestationFetch.Transient(e.message ?: e.toString()) }
    }
}
