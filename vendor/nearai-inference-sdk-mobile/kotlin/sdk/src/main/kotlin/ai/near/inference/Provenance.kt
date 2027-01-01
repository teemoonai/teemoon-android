// Ported from nearai/inference-sdk go/provenance.go and go/compose_manager_provenance.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.JsonValue
import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8
import ai.near.sigstore.BundleRefusal
import ai.near.sigstore.BundleRefusedException
import ai.near.sigstore.CurrentTrustedRoot
import ai.near.sigstore.SigstoreBundle
import ai.near.sigstore.TrustedRoot
import ai.near.sigstore.TrustedRootUpdateException
import ai.near.sigstore.TrustedRootUpdateFailure
import ai.near.sigstore.VerificationPolicy
import ai.near.sigstore.VerifiedBundle
import ai.near.sigstore.Verifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Where an image must have been built. */
public class ImageProvenancePolicy @JvmOverloads constructor(
    public val repository: String,
    public val workflow: String,
    public val ref: String? = null,
    public val commit: String? = null,
    /** Set this for a reusable workflow, which signs under its own identity. */
    public val signerIdentity: String? = null,
    public val issuer: String? = null,
) {
    override fun equals(other: Any?): Boolean = other is ImageProvenancePolicy && repository == other.repository && workflow == other.workflow &&
        ref == other.ref && commit == other.commit && signerIdentity == other.signerIdentity && issuer == other.issuer
    override fun hashCode(): Int = listOf(repository, workflow, ref, commit, signerIdentity, issuer).hashCode()
    override fun toString(): String = "ImageProvenancePolicy($repository, $workflow)"
}

/** What a verified attestation says about an image. */
public class VerifiedImageProvenance private constructor(
    public val digest: String,
    public val repository: String,
    public val workflow: String,
    public val ref: String,
    public val commit: String,
    public val certificateIdentity: String,
    public val issuer: String,
    public val predicateType: String,
    public val trustedRootSource: SigstoreRootSource,
    /** The root is known to be behind: its signatures ran out, or a newer one was withdrawn. */
    public val isTrustedRootStale: Boolean,
    /** The store fails, so the root is not kept up to date. */
    public val isTrustedRootStoreFailing: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is VerifiedImageProvenance && fields() == other.fields()
    override fun hashCode(): Int = fields().hashCode()
    override fun toString(): String = "VerifiedImageProvenance($digest, $repository, $workflow@$ref, $commit)"
    private fun fields() = listOf(digest, repository, workflow, ref, commit, certificateIdentity, issuer, predicateType, trustedRootSource, isTrustedRootStale, isTrustedRootStoreFailing)

    @JvmSynthetic
    internal fun under(source: SigstoreRootSource, isStale: Boolean, isStoreFailing: Boolean) =
        VerifiedImageProvenance(digest, repository, workflow, ref, commit, certificateIdentity, issuer, predicateType, source, isStale, isStoreFailing)

    internal companion object {
        @JvmSynthetic
        internal fun of(
            digest: String, repository: String, workflow: String, ref: String, commit: String, certificateIdentity: String, issuer: String, predicateType: String,
        ) = VerifiedImageProvenance(digest, repository, workflow, ref, commit, certificateIdentity, issuer, predicateType, SigstoreRootSource.BUILT_IN, false, false)
    }
}

/** The certificate authorities and logs a provenance check trusts. */
public class SigstoreTrustedRoot private constructor(@get:JvmSynthetic internal val data: TrustedRoot, json: ByteArray) {
    private val bytes = json.copyOf()

    public val json: ByteArray get() = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is SigstoreTrustedRoot && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
    override fun toString(): String = "Sigstore$data"

    public companion object {
        @JvmStatic
        public fun fromJson(json: ByteArray): SigstoreTrustedRoot =
            try {
                SigstoreTrustedRoot(TrustedRoot.fromJson(json), json)
            } catch (e: BundleRefusedException) {
                throw NearAIException(ErrorCode.INPUT_INVALID, mapOf("field" to "trusted_root"))
            }

        /** Goes stale. A key that Sigstore withdraws stays trusted here until the SDK is updated. */
        @JvmStatic
        public val pinned: SigstoreTrustedRoot by lazy { fromJson(TrustedRoot.builtInJson) }
    }
}

/** Omit the root to use the SDK's. The token goes only to api.github.com, never to a custom URL. */
public class ProvenanceOptions @JvmOverloads constructor(
    public val gitHubApiUrl: String? = null,
    public val trustedRoot: SigstoreTrustedRoot? = null,
    gitHubToken: String? = null,
) {
    @get:JvmSynthetic
    internal val token: String? = gitHubToken

    override fun toString(): String = "ProvenanceOptions(gitHubApiUrl=$gitHubApiUrl, token=${if (token.isNullOrEmpty()) "none" else "set"})"
}

internal class SigstoreRefusal(val reason: String) : Exception(reason) {
    override fun fillInStackTrace(): Throwable = this
}

public class ComposeManagerImagePolicy(public val imageRepository: String, public val build: ImageProvenancePolicy)

/** Verifies GitHub artifact attestations for the images of a deployment. */
public class ImageProvenanceVerifier @JvmOverloads constructor(
    private val options: ProvenanceOptions = ProvenanceOptions(),
    private val environment: SdkEnvironment = SdkEnvironment.default,
) {
    /** Fetches unverified bundles. A Link header supplies only the next cursor, never a host. */
    public suspend fun fetchImageProvenance(repository: String, digest: String): List<ByteArray> {
        if (!validRepository(repository) || !DIGEST.matches(digest)) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        val apiBase = apiBase()
        val base = "$apiBase/repos/$repository/attestations/${Hex.foldAscii(digest)}?per_page=100"
        var target = base
        val visited = HashSet<String>()
        var totalBytes = 0L
        val bundles = ArrayList<ByteArray>()
        while (true) {
            if (visited.size >= MAX_PAGES) throw NearAIException(ErrorCode.API_INVALID_RESPONSE, mapOf("reason" to "page_limit"))
            if (totalBytes >= MAX_TOTAL_BYTES) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE)
            if (!visited.add(target)) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
            val limit = minOf(MAX_PAGE_BYTES.toLong(), MAX_TOTAL_BYTES - totalBytes).toInt()
            val response = try {
                exchange(request(target, "application/vnd.github+json", limit))
            } catch (e: CancellationException) {
                throw e
            } catch (e: NearAIException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, isRetryable = true, cause = e)
            }
            val status = response.status
            if (status < 200 || status >= 300) {
                throw NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to status), isRetryable = status == 429 || status >= 500)
            }
            val body = response.body
            if (body.size > limit) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE)
            totalBytes += body.size
            bundles.addAll(pageBundles(body))
            val next = nextCursor(response.headers.values("Link")) ?: return bundles
            target = "$base&$next"
        }
    }

    /** Returns the first bundle that verifies under the policy. */
    public suspend fun verifyImageProvenance(bundles: List<ByteArray>, digest: String, policy: ImageProvenancePolicy): VerifiedImageProvenance {
        if (!DIGEST.matches(digest) || !validRepository(policy.repository) || policy.workflow.isEmpty() ||
            (!policy.commit.isNullOrEmpty() && !COMMIT.matches(policy.commit))
        ) {
            throw NearAIException(ErrorCode.INPUT_INVALID)
        }
        val issuer = policy.issuer.orEmpty().ifEmpty { GITHUB_ACTIONS_ISSUER }
        currentCoroutineContext().ensureActive()
        fun given(text: String?): String? = text?.ifEmpty { null }
        val asked = VerificationPolicy.gitHubWorkflow(policy.repository, policy.workflow, given(policy.ref), given(policy.commit), given(policy.signerIdentity), issuer)
        val wanted = Hex.decodePlain(digest.substring(7))!!
        val updates = if (options.trustedRoot == null) environment.sigstoreRootUpdates else null
        var used: CurrentTrustedRoot? = null
        var last: BundleRefusal? = null
        for (raw in bundles) {
            currentCoroutineContext().ensureActive()
            try {
                // A signature over a file is not an attestation of an image.
                if (GoJson.parseObject(raw)?.fields?.containsKey("messageSignature") == true) throw BundleRefusedException(BundleRefusal.BUNDLE_UNSUPPORTED)
                val bundle = SigstoreBundle.fromJson(raw)
                fun check(root: TrustedRoot): VerifiedImageProvenance {
                    val verified = Verifier(root).verifyDigest(bundle, wanted, asked)
                    val statement = verified.content as? VerifiedBundle.Content.Statement ?: throw BundleRefusedException(BundleRefusal.BUNDLE_UNSUPPORTED)
                    return checkImageStatement(statement.json, verified, Hex.foldAscii(digest), policy)
                }
                if (updates == null) {
                    val given = options.trustedRoot ?: return check(SigstoreTrustedRoot.pinned.data)
                    return check(given.data).under(SigstoreRootSource.GIVEN, isStale = false, isStoreFailing = false)
                }
                return updates.keeper.withRoot(environment.clock.now()) { root ->
                    used = root
                    val source = if (root.source == CurrentTrustedRoot.Source.UPDATED) SigstoreRootSource.UPDATED else SigstoreRootSource.BUILT_IN
                    check(root.trustedRoot).under(source, root.isStale, root.isStoreFailing)
                }
            } catch (e: BundleRefusedException) {
                last = e.refusal
            } catch (e: TrustedRootUpdateException) {
                throw if (e.reason == TrustedRootUpdateFailure.TRUSTED_ROOT_WITHDRAWN) couldNotCheck(e) else e
            }
        }
        val details = buildMap<String, Any> {
            last?.let { put("sigstore", it.code) }
            used?.let { put("trusted_root", if (it.isStale) "stale" else it.source.code) }
            if (used?.isStoreFailing == true) put("trusted_root_store", "failing")
        }
        throw NearAIException(ErrorCode.PROVENANCE_VERIFICATION_FAILED, details, cause = last?.let { SigstoreRefusal(it.code) })
    }

    @JvmSynthetic
    internal fun couldNotCheck(error: TrustedRootUpdateException) =
        NearAIException(ErrorCode.PROVENANCE_VERIFICATION_FAILED, mapOf("trusted_root" to "withdrawn"), isRetryable = true, cause = error)

    @JvmSynthetic
    internal fun checkImageStatement(json: String, verified: VerifiedBundle, digest: String, p: ImageProvenancePolicy): VerifiedImageProvenance {
        fun bad(): Nothing = throw BundleRefusedException(BundleRefusal.SOURCE_MISMATCH)
        val source = verified.source ?: bad()
        val repository = source.repository
        val ref = source.ref
        val commit = source.commit
        val statement = GoJson.parseObject(Utf8.encode(json)) ?: throw BundleRefusedException(BundleRefusal.STATEMENT_INVALID)
        val type = (statement["_type"] as? JsonValue.Str)?.value
        val predicate = statement["predicate"] as? JsonValue.Obj
        if ((type != "https://in-toto.io/Statement/v1" && type != "https://in-toto.io/Statement/v0.1") || predicate == null) bad()

        fun obj(v: JsonValue?) = v as? JsonValue.Obj
        fun text(v: JsonValue?) = (v as? JsonValue.Str)?.value
        fun sourceMatches(v: JsonValue?): Boolean {
            val parts = (text(v) ?: return false).removePrefix("git+").split("@", limit = 2)
            return parts.size == 2 && parts[0].removeSuffix(".git") == repository && parts[1] == ref
        }
        val predicateType = text(statement["predicateType"]).orEmpty()
        var sourceCommit = ""
        when (predicateType) {
            "https://slsa.dev/provenance/v1" -> {
                val definition = obj(predicate["buildDefinition"])
                val workflow = obj(obj(definition?.get("externalParameters"))?.get("workflow"))
                if (text(workflow?.get("repository")).orEmpty().removeSuffix(".git") != repository ||
                    text(workflow?.get("path")) != p.workflow || text(workflow?.get("ref")) != ref
                ) {
                    bad()
                }
                for (dep in (definition?.get("resolvedDependencies") as? JsonValue.Arr)?.items.orEmpty()) {
                    val fields = obj(dep) ?: continue
                    if (sourceMatches(fields["uri"])) {
                        sourceCommit = text(obj(fields["digest"])?.get("gitCommit")).orEmpty()
                        break
                    }
                }
            }
            "https://slsa.dev/provenance/v0.2" -> {
                val source = obj(obj(predicate["invocation"])?.get("configSource"))
                if (!sourceMatches(source?.get("uri")) || text(source?.get("entryPoint")) != p.workflow) bad()
                sourceCommit = text(obj(source?.get("digest"))?.get("sha1")).orEmpty()
            }
            else -> bad()
        }
        if (!COMMIT.matches(sourceCommit) || Hex.foldAscii(sourceCommit) != commit) bad()
        return VerifiedImageProvenance.of(digest, p.repository, p.workflow, ref, commit, verified.certificateIdentity, verified.issuer, predicateType)
    }

    /** All matching images must be pinned by digest, and every policy must match a service. No variable is expanded. */
    public suspend fun verifyDeploymentImageProvenance(appCompose: String, policies: Map<String, ImageProvenancePolicy>): List<VerifiedImageProvenance> {
        if (policies.isEmpty()) throw NearAIException(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID)
        var compose = ""
        val read = GoStruct.decode(GoJson.read(Utf8.encode(appCompose)), listOf("docker_compose_file")) { _, value -> GoStruct.string(value) { compose = it } }
        if (!read || compose.isEmpty()) throw NearAIException(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID)
        return verifyComposeImages(compose, policies, emptyList())
    }

    private suspend fun verifyComposeImages(content: String, policies: Map<String, ImageProvenancePolicy>, services: List<String>): List<VerifiedImageProvenance> {
        fun invalid(reason: String? = null, cause: Throwable? = null): Nothing =
            throw NearAIException(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, if (reason != null) mapOf("reason" to reason) else emptyMap(), cause = cause)
        if (policies.isEmpty()) invalid("empty_policy")
        val all = try {
            ComposeYaml.services(content)
        } catch (e: ComposeYaml.Invalid) {
            invalid(e.reason)
        } catch (e: ComposeYaml.Unsupported) {
            invalid("unsupported_yaml", e)
        }
        for (name in services) if (name !in all) invalid("service_missing")
        val images = java.util.TreeMap<String, String>(Utf8.byteOrder)
        for (name in all.keys.sortedWith(Utf8.byteOrder)) {
            if (services.isNotEmpty() && name !in services) continue
            when (val image = all.getValue(name)) {
                is ComposeYaml.ServiceImage.None -> {}
                is ComposeYaml.ServiceImage.Image -> images[name] = image.reference
                is ComposeYaml.ServiceImage.Invalid -> invalid("invalid_docker_compose")
                is ComposeYaml.ServiceImage.NotRead -> invalid("unsupported_yaml", ComposeYaml.Unsupported(image.what))
            }
        }
        if (images.values.any { it.contains('$') }) invalid()
        val selected = ArrayList<Pair<String, ImageProvenancePolicy>>()
        for (repository in policies.keys.sortedWith(Utf8.byteOrder)) {
            val repo = repository.removePrefix("docker.io/")
            if (repo.isEmpty()) invalid()
            var found = false
            for (reference in images.values) {
                val image = reference.removePrefix("docker.io/")
                if (image == repo || image.startsWith("$repo@") || image.startsWith("$repo:")) {
                    found = true
                    val match = PINNED_SUFFIX.matchEntire(image.removePrefix(repo)) ?: invalid()
                    selected.add(Hex.foldAscii(match.groupValues[1]) to policies.getValue(repository))
                }
            }
            if (!found) invalid()
        }
        return selected.map { (digest, policy) -> verifyRequiredImage(digest, policy) }
    }

    private suspend fun verifyRequiredImage(digest: String, policy: ImageProvenancePolicy): VerifiedImageProvenance {
        val bundles = try {
            fetchImageProvenance(policy.repository, digest)
        } catch (e: NearAIException) {
            throw NearAIException(ErrorCode.PROVENANCE_IMAGE_REQUEST_FAILED, cause = e)
        }
        return verifyImageProvenance(bundles, digest, policy)
    }

    /** Checks the images of the recorded Compose file and the manager's own image. */
    @JvmOverloads
    public suspend fun verifyComposeManagerDeploymentImageProvenance(
        deployment: MeasuredDeployment,
        policies: Map<String, ImageProvenancePolicy>,
        composeManagerImagePolicy: ComposeManagerImagePolicy,
        composeRepository: String? = null,
        composeFile: String? = null,
    ): List<VerifiedImageProvenance> {
        fun invalid(reason: String): Nothing = throw NearAIException(ErrorCode.PROVENANCE_COMPOSE_MANAGER_DEPLOYMENT_INVALID, mapOf("reason" to reason))
        if (policies.isEmpty()) throw NearAIException(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, mapOf("reason" to "empty_policy"))
        val manager = deployment.composeManager ?: invalid("attestation_missing")
        var action: ComposeManagerAction? = null
        var started: ComposeManagerAction? = null
        for (a in manager.actions.asReversed()) {
            if (action == null && a.action == "compose_up" && (composeFile.isNullOrEmpty() || a.file.orEmpty() == composeFile)) action = a
            if (started == null && a.action == "compose_manager_started") started = a
        }
        if (action == null) invalid("compose_up_missing")
        val image = started?.image ?: invalid("manager_image_missing")
        val repo = composeManagerImagePolicy.imageRepository.removePrefix("docker.io/")
        val normalized = image.removePrefix("docker.io/")
        if (repo.isEmpty() || (!normalized.startsWith("$repo@") && !normalized.startsWith("$repo:"))) invalid("manager_image_mismatch")
        val managerPin = PINNED_SUFFIX.matchEntire(normalized.removePrefix(repo)) ?: throw NearAIException(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID)
        val repository = composeRepository.orEmpty().ifEmpty { "nearai/cvm-compose-files" }
        val commit = action.commit.orEmpty()
        val file = action.file.orEmpty()
        val digest = action.fileSha256.orEmpty()
        if (!validRepository(repository) || !COMMIT.matches(commit) || !DIGEST.matches("sha256:$digest")) invalid("invalid_file_reference")
        val parts = file.split("/")
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) invalid("invalid_file_reference")
        val target = "${apiBase()}/repos/$repository/contents/${parts.joinToString("/") { AttestationClient.pathEscape(it) }}?ref=${AttestationClient.queryEscape(commit)}"
        val response = try {
            exchange(request(target, "application/vnd.github.raw+json", MAX_COMPOSE_FILE_BYTES))
        } catch (e: CancellationException) {
            throw e
        } catch (e: NearAIException) {
            if (e.code == ErrorCode.API_BODY_TOO_LARGE) invalid("compose_file_too_large")
            throw NearAIException(ErrorCode.PROVENANCE_COMPOSE_FILE_REQUEST_FAILED, isRetryable = true, cause = e)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw NearAIException(ErrorCode.PROVENANCE_COMPOSE_FILE_REQUEST_FAILED, isRetryable = true, cause = e)
        }
        val status = response.status
        if (status < 200 || status >= 300) {
            throw NearAIException(ErrorCode.PROVENANCE_COMPOSE_FILE_REQUEST_FAILED, mapOf("status" to status), isRetryable = status == 429 || status >= 500)
        }
        val body = response.body
        if (body.size > MAX_COMPOSE_FILE_BYTES) invalid("compose_file_too_large")
        if (Hex.foldAscii(Hex.encode(Bytes.sha256(body))) != Hex.foldAscii(digest)) throw NearAIException(ErrorCode.PROVENANCE_COMPOSE_FILE_HASH_MISMATCH)
        val text = Utf8.decode(body) ?: throw NearAIException(ErrorCode.PROVENANCE_DEPLOYMENT_IMAGES_INVALID, mapOf("reason" to "invalid_docker_compose"))
        val verified = verifyComposeImages(text, policies, action.services.orEmpty())
        return verified + verifyRequiredImage(Hex.foldAscii(managerPin.groupValues[1]), composeManagerImagePolicy.build)
    }

    private suspend fun exchange(request: TransportRequest): TransportResponse {
        val clock = environment.clock
        val deadline = clock.monotonicNanos() + environment.timeouts.provenance.inWholeNanoseconds
        return try {
            withBudget(clock, deadline, environment.caches.scope) { environment.transport.send(request) }
        } catch (e: BudgetExceeded) {
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "timeout"), isRetryable = true)
        }
    }

    private fun request(url: String, accept: String, maxBytes: Int): TransportRequest {
        var headers = HttpHeaders.of("Accept" to accept, "X-GitHub-Api-Version" to "2022-11-28")
        val token = options.token
        if (!token.isNullOrEmpty() && options.gitHubApiUrl.isNullOrEmpty()) headers = headers.with("Authorization", "Bearer $token")
        return TransportRequest("GET", url, headers, timeout = environment.timeouts.provenance, maxResponseBytes = maxBytes)
    }

    private fun apiBase(): String {
        val url = options.gitHubApiUrl
        if (url.isNullOrEmpty()) return GITHUB_API
        val parsed = UrlOrigin.parse(url)
        if (parsed == null || parsed.hasUserInfo || url.contains('?') || url.contains('#')) {
            throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("field" to "github_api_url"))
        }
        return url.trimEnd('/')
    }

    public companion object {
        public const val GITHUB_API: String = ServiceHosts.GITHUB_API
        public const val GITHUB_ACTIONS_ISSUER: String = "https://token.actions.githubusercontent.com"

        internal const val MAX_PAGE_BYTES: Int = 16 shl 20
        internal const val MAX_TOTAL_BYTES: Long = 64L shl 20
        internal const val MAX_PAGES: Int = 32
        internal const val MAX_PAGE_ENTRIES: Int = 100
        internal const val MAX_LINK_BYTES: Int = 8 shl 10
        internal const val MAX_CURSOR_BYTES: Int = 4 shl 10
        internal const val MAX_COMPOSE_FILE_BYTES: Int = 8 * 1024 * 1024

        private val DIGEST = Regex("^sha256:[0-9a-fA-F]{64}$")
        private val PINNED_SUFFIX = Regex("^(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?@(sha256:[0-9a-fA-F]{64})$")
        private val REPOSITORY = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
        private val COMMIT = Regex("^[0-9a-fA-F]{40}$")

        @JvmSynthetic
        internal fun validRepository(s: String): Boolean = REPOSITORY.matches(s) && s.split("/").none { it == "." || it == ".." }

        @JvmSynthetic
        internal fun pageBundles(body: ByteArray): List<ByteArray> {
            fun invalid(): Nothing = throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
            var last: List<RawJson?>? = null
            // Check every repeated member, but return only the last, as Go does.
            val read = GoStruct.decode(GoJson.read(body), listOf("attestations")) { _, value ->
                if (value.isNull) {
                    last = null
                    return@decode true
                }
                val entries = value.elements() ?: return@decode false
                if (entries.size > MAX_PAGE_ENTRIES) return@decode false
                val found = ArrayList<RawJson?>(entries.size)
                for (entry in entries) {
                    var bundle: RawJson? = null
                    if (!GoStruct.decode(entry, listOf("bundle")) { _, inner ->
                            bundle = inner
                            true
                        }
                    ) {
                        return@decode false
                    }
                    found.add(bundle)
                }
                last = found
                true
            }
            if (!read) invalid()
            val entries = last ?: invalid()
            val bundles = ArrayList<ByteArray>(entries.size)
            for (bundle in entries) {
                val raw = bundle?.bytes() ?: invalid()
                if (GoJson.parseObject(raw) == null) invalid()
                bundles.add(raw)
            }
            return bundles
        }

        @JvmSynthetic
        internal fun nextCursor(links: List<String>): String? {
            fun invalid(reason: String? = null): Nothing =
                throw NearAIException(ErrorCode.API_INVALID_RESPONSE, if (reason != null) mapOf("reason" to reason) else emptyMap())
            var linkBytes = 0
            for ((i, link) in links.withIndex()) {
                if (i > 0) linkBytes++
                val size = Utf8.encode(link).size
                if (size > MAX_LINK_BYTES - linkBytes) invalid("link_limit")
                linkBytes += size
            }
            var next: String? = null
            for (link in links.joinToString(",").split(",")) {
                val parts = link.split(";")
                var isNext = false
                for (p in parts.drop(1)) {
                    val trimmed = Utf8.trimGoSpace(p)
                    if (trimmed.startsWith("rel=")) {
                        if (goFields(trimmed.removePrefix("rel=").trim('"')).any { it == "next" }) isNext = true
                    }
                }
                if (!isNext) continue
                val url = Utf8.trimGoSpace(parts[0]).trim('<', '>')
                val query = linkQuery(url) ?: invalid()
                var cursor: String? = null
                var count = 0
                for (pair in query.split("&")) {
                    if (pair.isEmpty()) continue
                    if (pair.contains(';')) invalid()
                    val eq = pair.indexOf('=')
                    val name = queryUnescape(if (eq < 0) pair else pair.substring(0, eq)) ?: invalid()
                    val value = queryUnescape(if (eq < 0) "" else pair.substring(eq + 1)) ?: invalid()
                    if (name == "before" || name == "after") {
                        count++
                        if (value.isEmpty()) invalid()
                        cursor = AttestationClient.queryEscape(name) + "=" + AttestationClient.queryEscape(value)
                    }
                }
                if (count != 1 || next != null) invalid()
                if (cursor!!.length > MAX_CURSOR_BYTES) invalid("cursor_limit")
                next = cursor
            }
            return next
        }

        private fun goFields(text: String): List<String> {
            val out = ArrayList<String>()
            var word = StringBuilder()
            for (c in text) {
                if (Utf8.isGoSpace(c.code)) {
                    if (word.isNotEmpty()) out.add(word.toString())
                    word = StringBuilder()
                } else {
                    word.append(c)
                }
            }
            if (word.isNotEmpty()) out.add(word.toString())
            return out
        }

        private fun linkQuery(url: String): String? {
            if (url.any { it.code < 0x21 || it.code > 0x7e }) return null
            val scheme = url.indexOf("://")
            if (scheme < 1 || !url[0].isLetter() || !url.substring(0, scheme).all { it.isLetterOrDigit() || it in "+-." }) return null
            val rest = url.substring(scheme + 3).substringBefore('#')
            val host = rest.substringBefore('/').substringBefore('?')
            if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it in ".-:" }) return null
            if (rest.contains('%') && !validEscapes(rest.substringBefore('?'))) return null
            return if (rest.contains('?')) rest.substringAfter('?') else ""
        }

        private fun validEscapes(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                if (text[i] == '%') {
                    if (i + 2 >= text.length || hexDigit(text[i + 1]) < 0 || hexDigit(text[i + 2]) < 0) return false
                    i += 2
                }
                i++
            }
            return true
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        private fun queryUnescape(text: String): String? {
            val out = java.io.ByteArrayOutputStream(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when (c) {
                    '%' -> {
                        if (i + 2 >= text.length) return null
                        val hi = hexDigit(text[i + 1])
                        val lo = hexDigit(text[i + 2])
                        if (hi < 0 || lo < 0) return null
                        out.write((hi shl 4) or lo)
                        i += 2
                    }
                    '+' -> out.write(' '.code)
                    else -> out.write(c.code)
                }
                i++
            }
            return Utf8.decode(out.toByteArray())
        }
    }
}
