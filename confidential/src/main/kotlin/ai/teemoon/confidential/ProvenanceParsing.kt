// ports: teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; the pure manifest parsers only: imageRefs,
//        tagPinnedImageRefs, fullImageRef, dockerfileBaseImage, hasInEnclaveEngineBuild, githubRepo,
//        isNearAIImage. The GitHub-attestation fetch, verifyManifests and the caches are NOT here.)
// ports: teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; fallbackRepos, githubRepos(forImage:))
//        + a5a3f6d3 (1.1.1 audit C5: repoAliases gains compose-manager-otelcol; internal so the alias tests pin it)
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The parts of ProvenanceService that read an attested compose manifest
 * without a network: which digests it declares, which tags, which in-enclave
 * build base, and which GitHub repo publishes an image's attestations.
 * iOS memoizes these per document (the sheet re-derives them per mutation);
 * Android's callers are expected to hold results in state instead.
 */
object ProvenanceParsing {

    /**
     * Match "<image>[:<tag>]@sha256:<64 hex>" where <image> is the token before
     * '@' (or before an OPTIONAL `:tag`). The tag is discarded: a fully-pinned
     * ref like `lmsysorg/sglang:v0.5.12-cu129@sha256:…` names the image
     * `lmsysorg/sglang`, not the tag — without skipping the tag the `:` (absent
     * from the image class) would truncate the capture to just `v0.5.12-cu129`,
     * mislabeling the image (Qwen 3.6's tagged sglang did exactly this).
     *
     * Read from each `@sha256:` backwards, in one pass. It was the regex
     * `([A-Za-z0-9._/\-]+)(?::[A-Za-z0-9._\-]+)?@sha256:([0-9a-f]{64})`, which tries every start in a long run of name characters:
     * one 300 KB line with no digest in it kept the check, and whoever waited on this memo, busy for over ten minutes (the security
     * review of 2026-12-23; a compose file may be 512 KB). iOS port pending (1.2.2).
     */
    private const val DIGEST_MARK = "@sha256:"
    private fun isTagChar(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-'
    private fun isNameChar(c: Char) = isTagChar(c) || c == '/'

    /** (image, digest) for every `<image>[:<tag>]@sha256:<64 hex>` in [text], in order. */
    private fun digestRefs(text: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var at = text.indexOf(DIGEST_MARK)
        while (at >= 0) {
            val hex = at + DIGEST_MARK.length
            if (hex + 64 <= text.length && (hex until hex + 64).all { text[it] in '0'..'9' || text[it] in 'a'..'f' }) {
                val digest = text.substring(hex, hex + 64)
                var tag = at
                while (tag > 0 && isTagChar(text[tag - 1])) tag--
                // "<name>:<tag>@": the name is the run before the colon
                var end = if (tag in 1 until at && text[tag - 1] == ':') tag - 1 else at
                var name = end
                while (name > 0 && isNameChar(text[name - 1])) name--
                // nothing before the colon, or no colon: the run before '@' is the name
                if (name == end) { end = at; name = at; while (name > 0 && isNameChar(text[name - 1])) name-- }
                if (name < end) out.add(text.substring(name, end) to digest)
            }
            at = text.indexOf(DIGEST_MARK, at + 1)
        }
        return out
    }

    /** By manifest ([TextMemo]): the trust ladder classifies every image row against the same file on each recomposition. */
    private val imageRefsMemo = TextMemo<String, List<ImageRef>>()

    /** Every image with a digest that [manifest]'s services name, by digest: what they run, what they are built from, and what a command, a variable or a config of theirs says. */
    fun imageRefs(manifest: String): List<ImageRef> = imageRefsMemo.get(manifest) { parseImageRefs(manifest) }

    private fun parseImageRefs(manifest: String): List<ImageRef> {
        val file = ComposeFile.of(manifest)
        // a file that isn't read verifies nothing; what its text names is listed all the same
        val texts = file?.texts ?: listOf(manifest)
        // Beside the Compose text, a manifest's other fields: its start script can name an image too. As JSON reads them: an "@" may be written as an escape.
        val carrier = ComposeFile.carrier(manifest)
        val beside = carrier?.filterKeys { file == null || it != "docker_compose_file" }?.toSortedMap()?.values.orEmpty().flatMap(::strings)
        // compose's shell-default syntax leaks a "-" into the name, `${VAR:-nearaidev/img@sha256:…}`: an image's name can't start with one
        fun refs(texts: List<String>, scriptOnly: Set<String>) = texts.flatMap(::digestRefs).map { (name, digest) -> ImageRef(name.trimStart('-'), digest, scriptOnly = scriptOnly) }
        return (refs(texts, emptySet()) + refs(beside, if (file == null) emptySet() else setOf(""))).distinctBy { it.digest }
    }

    private fun strings(value: JsonElement): List<String> = when (value) {
        is JsonPrimitive -> listOf(value.content)
        is JsonArray -> value.flatMap(::strings)
        is JsonObject -> value.toSortedMap().values.flatMap(::strings)
    }

    /**
     * Image refs across several host-labeled manifests, deduplicated by digest
     * — an image in both the gateway's and the model node's manifest yields one
     * ref carrying both hosts.
     */
    fun imageRefs(manifests: List<Pair<String, String>>): List<ImageRef> {
        val order = ArrayList<String>()
        val byDigest = LinkedHashMap<String, ImageRef>()
        for ((host, manifest) in manifests) {
            for (ref in imageRefs(manifest)) {
                val existing = byDigest[ref.digest]
                if (existing != null) {
                    val isNew = host.isNotEmpty() && host !in existing.hosts
                    val hosts = if (isNew) existing.hosts + host else existing.hosts
                    byDigest[ref.digest] = when {
                        // a Compose file's name for it goes before a script's
                        ref.scriptOnly.isEmpty() -> existing.copy(image = if (existing.isScriptOnly) ref.image else existing.image, hosts = hosts, scriptOnly = existing.scriptOnly - host)
                        isNew -> existing.copy(hosts = hosts, scriptOnly = existing.scriptOnly + host)
                        else -> existing
                    }
                } else {
                    byDigest[ref.digest] = if (host.isNotEmpty()) ref.copy(hosts = listOf(host), scriptOnly = if (ref.scriptOnly.isEmpty()) emptySet() else setOf(host)) else ref
                    order.add(ref.digest)
                }
            }
        }
        return order.mapNotNull { byDigest[it] }
    }

    /**
     * TAG-pinned (digestless) image references declared by a compose manifest's
     * services — e.g. `nvcr.io/nvidia/k8s/dcgm-exporter:4.5.2-…` with no
     * `@sha256`. These are REAL action-log-declared containers that [imageRefs]
     * (digest-only by design) can never surface; without this, a near-root
     * sidecar renders nowhere at all.
     *
     * Parsed per-service via the same anchor-aware block parsing the plaintext
     * analysis uses — never a doc-wide regex, which would match image-shaped
     * strings inside label VALUES and comments. Flood guards: `:local`
     * in-enclave builds are excluded (already the local-engine row), and
     * replicas dedupe by full image ref. Call ONLY with the hash-verified inner
     * compose — a tag-pinned row's facts must come from the document the action
     * log actually pinned.
     */
    fun tagPinnedImageRefs(manifest: String): List<String> {
        // in-enclave build → local-engine row: the model servers this file builds, by the name each gives its build
        val builtHere = enginesBuiltHere(manifest).mapNotNull { it.image?.text }.toSet()
        val services = ComposeFile.of(manifest)?.services.orEmpty()
        val built = services.filter { it.isBuilt }.mapNotNull { it.image?.text }.toSet()
        return services.mapNotNull { it.image?.text }
            // digest-pinned → imageRefs. Only a digest that reader takes: `@sha256:` with anything else behind it was in neither list.
            // A digest beside a `build:` is of nothing that runs.
            // A service that runs the engine's build is under its row; any other image tagged `local` is a row like the rest.
            .filter { (imageRef(it) == null || it in built) && !(it.endsWith(":local") && it in builtHere) }.distinct()
    }
    /**
     * The base image of an in-enclave build: the last `FROM <ref>[:tag]@sha256:…` of
     * a compose `dockerfile_inline`. The engine that runs is `<name>:local` (no
     * registry digest), so its provenance and its audit live on this base.
     *
     * Fail-closed on ambiguity: only services that are BOTH an in-enclave
     * `build:` AND a model server count (production `small-models.yaml` carries
     * three in-enclave builds), and with several of them the answer is null; the
     * caller shows no base rather than confidently the wrong one.
     */
    fun dockerfileBaseImage(manifest: String): ImageRef? = enginesBuiltHere(manifest).mapNotNull(::baseImage).singleOrNull()

    /**
     * What a build that is written in the file ends on: its last FROM, when that has a digest. Nothing when the lines may be others to Docker: a
     * directive above them, an empty line in a continued one, or a text a RUN or a COPY is given (`<<'PY'`, where python's `from … import`
     * stands) that is begun in another way or never ends.
     */
    internal fun baseImage(service: ComposeFile.Service): ImageRef? {
        var last: String? = null
        var instruction: String? = null
        var goesOn = false
        val ends = ArrayDeque<String>()
        for (line in service.dockerfile?.text.orEmpty().split('\n')) {
            if (ends.isNotEmpty()) { if (line == ends.first()) ends.removeFirst(); continue }
            val text = line.trim(' ', '\t')
            if (text.startsWith("#")) { if (instruction == null && directive.containsMatchIn(text)) return null; continue }
            if (text.isEmpty()) { if (goesOn) return null; continue }
            val words = text.split(' ').filter { it.isNotEmpty() }
            if (!goesOn) {
                instruction = words[0].uppercase()
                if (instruction == "FROM") last = words.drop(1).firstOrNull { !it.startsWith("--") }
            }
            goesOn = text.endsWith("\\")
            for (word in words) if ("<<" in word) {
                val end = hereText.matchEntire(word)?.takeIf { !goesOn && instruction in setOf("RUN", "COPY", "ADD") } ?: return null
                ends += end.groupValues[2]
            }
        }
        return if (ends.isEmpty()) last?.let(::imageRef) else null
    }
    private val directive = Regex("^# *[A-Za-z][A-Za-z0-9-]* *=")
    private val hereText = Regex("<<([\"']?)([A-Za-z0-9_]+)\\1")

    /** `<name>[:<tag>]@sha256:<digest>`, the whole of [text]; null for any other. */
    internal fun imageRef(text: String): ImageRef? {
        val name = text.substringBefore('@')
        val digest = text.removePrefix(name)
        if (!digest.startsWith(DIGEST_MARK) || digest.length != DIGEST_MARK.length + 64 || !digest.drop(DIGEST_MARK.length).all { it in '0'..'9' || it in 'a'..'f' }) return null
        // a colon before a slash is a registry's port
        val last = name.substringAfterLast('/').substringBefore(':').ifEmpty { return null }
        return ImageRef(name.substringBeforeLast('/', "").let { if ('/' in name) "$it/" else it } + last, digest.drop(DIGEST_MARK.length))
    }

    /**
     * Whether this compose builds its inference engine in-enclave at all.
     * [dockerfileBaseImage] returns null both when there is no such build and
     * when there are several; a compose whose engine is a plain digest-pinned
     * registry image (most of the fleet) must not get a row claiming something
     * was "built in-enclave".
     */
    fun hasInEnclaveEngineBuild(manifest: String): Boolean = enginesBuiltHere(manifest).isNotEmpty()

    private fun enginesBuiltHere(manifest: String): List<ComposeFile.Service> =
        ComposeFile.of(manifest)?.services.orEmpty().filter { it.isBuilt && it.isModelServer }

    /**
     * Images whose attestations are published by a different repo than the image
     * name suggests (verified empirically against GitHub's attestation API). Only
     * affects where we LOOK — the certificate's SAN identity still determines
     * the trusted source.
     */
    internal val repoAliases = mapOf("compose-manager-launcher" to "compose-manager", "compose-manager-otelcol" to "compose-manager", "vllm-proxy-rs" to "inference-proxy")

    /**
     * Maps a Docker image name to the GitHub repo that publishes its attestations.
     * near.ai builds under `nearai/<name>` and publishes to Docker Hub as
     * `nearaidev/<name>`, so the trailing path component maps across.
     */
    fun githubRepo(image: String): String? {
        val name = image.split('/').lastOrNull { it.isNotEmpty() } ?: return null
        return "nearai/${repoAliases[name] ?: name}"
    }

    /**
     * Where to look after the guessed repo answers a clean 404. near.ai publishes
     * attestations for engine images it builds from the compose repo's own
     * workflows (GLM-5.3 flash's `nearaidev/sglang`, 2026-09-12: `nearai/sglang`
     * does not exist; the bundle's workflow is
     * `nearai/cvm-compose-files/.github/workflows/publish-glm53-….yaml`). The
     * identity policy is org-level ([BuildIdentityPolicy]), so a hit here verifies as-is.
     *
     * The cost of not asking, measured on a Pixel 10 Pro on 2026-09-22: every
     * glm-5.3-flash session read "encrypted — image unpublished" on Android while
     * the attestation sat one repo over.
     */
    val fallbackRepos: List<String> = listOf(MODEL_COMPOSE_REPO)

    /** The repos to ask for an image's attestation, the guessed one first. */
    fun githubRepos(image: String): List<String> {
        val guessed = githubRepo(image) ?: return emptyList()
        return listOf(guessed) + fallbackRepos.filter { it != guessed }
    }

    /**
     * Whether an image reference names a near.ai-published image (and must
     * therefore carry verifiable provenance). Strips a registry host prefix (a
     * first path component containing "." or ":") before checking the namespace.
     */
    fun isNearAIImage(image: String): Boolean {
        var components = image.split('/').filter { it.isNotEmpty() }
        if (components.firstOrNull()?.let { it.contains('.') || it.contains(':') } == true) components = components.drop(1)
        if (components.size < 2) return false   // bare images like "alpine"
        return components[0].lowercase() in setOf("nearai", "nearaidev")
    }
}
