// ports: teemoon/Providers/LiveCatalogStore.swift (iOS v1.3.0)
package ai.teemoon.providers

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.time.Instant

/**
 * The last list each server answered with, kept on disk.
 *
 * teemoon ships no model catalogue. A provider's models are whatever its
 * `/models` says today; this store is the copy of that answer, so a count, a
 * picker row and a model's name survive a relaunch and an aeroplane.
 *
 * ONE STORE. Counts, browser rows and "what is this model called" all read it,
 * so they cannot disagree — a second cache of the same numbers is a second answer.
 */
class LiveCatalogStore(
    private val directory: File?,
    /** Test seam; production lists through `ModelCatalog.liveCatalog`. */
    var list: suspend (EndpointModelCatalog.Source, String, String, String?) -> EndpointModelCatalog.ProbeResult =
        { source, base, key, header -> ModelCatalog.liveCatalog(source, base, key, header) },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    /**
     * Where this store's files are read and written (1.2.2, DiskLane). The app's lane keeps all of it off the main thread:
     * the salt, the one-time sweep and the directory scan start at construction, in that order, and a caller that needs
     * one of them before it has landed waits for it; a recorded list is in memory at once and its file follows, in order,
     * as does a forgotten list's delete. The default does each on the caller's thread when first asked, as before.
     */
    private val disk: DiskLane = DiskLane.Inline,
) {
    /**
     * A per-install random salt for keyed scopes, kept beside the lists. The scope was an unsalted hash of the key, which
     * a copied file could be checked against and which outlived the key (the local audit, an INFO since 3910,
     * 2026-10-13). Without a directory (tests, previews) it lives for the process.
     */
    private val saltLoad = disk.start {
        val file = directory?.let { File(it, "scope-salt") }
        file?.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.length >= 32 } ?: run {
            val fresh = java.security.SecureRandom().let { r -> ByteArray(16).also(r::nextBytes) }.joinToString("") { "%02x".format(it) }
            runCatching { directory?.mkdirs(); file?.writeText(fresh) }
            fresh
        }
    }
    private val salt: String get() = saltLoad.get()

    // Lists saved under the old key-derived scope ("key-…") are swept once, on the first open after the upgrade.
    init { disk.run { sweepKeyDerivedScopes() } }

    /** Every saved list in the directory, read once: behind the sweep on the lane, so a swept file is never read back. */
    private val scan = disk.start {
        (directory?.listFiles() ?: emptyArray()).mapNotNull { f ->
            if (f.extension != "json") return@mapNotNull null
            val e = decode(runCatching { f.readText() }.getOrNull() ?: return@mapNotNull null) ?: return@mapNotNull null
            Key(e.endpoint, e.scope) to e
        }
    }

    private fun sweepKeyDerivedScopes() {
        val files = directory?.listFiles() ?: return
        for (f in files) {
            if (f.extension != "json") continue
            val e = decode(runCatching { f.readText() }.getOrNull() ?: continue) ?: continue
            if (e.scope.startsWith("key-")) f.delete()
        }
    }

    /**
     * One server's last answer. [tiers] is near.ai's `owned_by` map, saved
     * beside the rows: without it a cold launch would label every row from the
     * id guess, which answers "own fleet" for ids it has never seen.
     */
    @Serializable
    data class Entry(
        val version: Int = CURRENT_VERSION,
        val endpoint: String,
        val scope: String,
        val fetchedAtMs: Long,
        val models: List<StoredModel>,
        val tiers: Map<String, NearAIModelCatalog.Confidentiality> = emptyMap(),
    )

    /**
     * A row as it is stored. NOT [KnownModel] itself: that type carries fields
     * derived at fetch time — the New badge, the direct host — and storing them
     * would freeze a judgement that has to be remade when the copy is read back.
     */
    @Serializable
    data class StoredModel(
        val id: String,
        val displayName: String,
        val vendor: String,
        val price: String,
        val contextWindow: String = "",
        val createdEpochSeconds: Long? = null,
        val directBaseURL: String? = null,
        val confidentialityNote: String? = null,
        val isFree: Boolean = false,
        // The rest of the row, as iOS stores the whole model (c3fb76d). Until 2026-10-02 these were dropped on save, so
        // a list read back from disk lost its capabilities, open weights (the open-weights filter and the
        // strongest-open-weight default), aliases and extra costs until the live list landed again. All defaulted:
        // a file written before them decodes unchanged.
        val capabilities: Set<ModelCapability>? = null,
        val openWeights: Boolean? = null,
        val aliasOf: String? = null,
        val extraCosts: List<KnownModel.ExtraCost> = emptyList(),
        val knowledgeCutoff: String? = null,
        val reasoningEfforts: List<String> = emptyList(),
        val summary: String? = null,
        val features: List<String> = emptyList(),
        val samplingParameters: List<String> = emptyList(),
        val maxOutputTokens: Int? = null,
        val inputModalities: List<String> = emptyList(),
        val huggingFaceURL: String? = null,
        val githubURL: String? = null,
        val modelPageURL: String? = null,
        val deprecationEpochSeconds: Long? = null,
        val quantization: String? = null,
        val parameterSize: String? = null,
    ) {
        companion object {
            fun of(m: KnownModel) = StoredModel(
                id = m.id, displayName = m.displayName, vendor = m.vendor, price = m.price,
                contextWindow = m.contextWindow, createdEpochSeconds = m.created?.epochSecond,
                directBaseURL = m.directBaseURL, confidentialityNote = m.confidentialityNote,
                isFree = m.isFree, capabilities = m.capabilities, openWeights = m.openWeights, aliasOf = m.aliasOf,
                extraCosts = m.extraCosts, knowledgeCutoff = m.knowledgeCutoff, reasoningEfforts = m.reasoningEfforts,
                summary = m.summary, features = m.features, samplingParameters = m.samplingParameters,
                maxOutputTokens = m.maxOutputTokens, inputModalities = m.inputModalities, huggingFaceURL = m.huggingFaceURL,
                githubURL = m.githubURL, modelPageURL = m.modelPageURL, deprecationEpochSeconds = m.deprecationDate?.epochSecond,
                quantization = m.quantization, parameterSize = m.parameterSize)
        }
    }

    /**
     * A server, plus WHOSE list it is. A keyed catalogue can differ per account
     * (Fireworks lists what the key is entitled to), so those entries are scoped
     * by a hash of the key — never the key itself.
     */
    data class Key(val endpoint: String, val scope: String)

    private val entries = LinkedHashMap<Key, Entry>()
    private val loaded = HashSet<Key>()
    /** The directory has been read in full (loadAll). */
    private var scanned = false
    private val inFlight = HashMap<Key, CompletableDeferred<List<KnownModel>?>>()

    /**
     * Bumped by [forget], per endpoint. A refresh started before a forget saves nothing: its list answers for the key or
     * endpoint just removed, and a save would put it back on disk under the old scope — or, through [pruneOtherScopes],
     * delete the new key's list. The list takes seconds, the forget is a tap (the local audit of 5af7d25, 2026-10-14).
     */
    private val generation = HashMap<String, Long>()

    /**
     * Bumped on every write. iOS gets redraws from `@Observable`; a composable
     * that shows a count or a saved row reads this so it redraws when a fetch
     * lands behind it.
     */
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision

    // MARK: - Reading

    /** The saved rows for this server, or [] when it has never answered. */
    fun models(forProvider: Provider, apiKey: String): List<KnownModel> {
        val key = key(forProvider, apiKey) ?: return emptyList()
        return asServed(synchronized(this) { entry(key)?.let { e -> e.models.map { it.toKnownModel(e) } } } ?: emptyList(), forProvider)
    }

    /** null, never 0: a row prints nothing rather than a number reading as "this server has no models". */
    fun count(forProvider: Provider, apiKey: String): Int? {
        val key = key(forProvider, apiKey) ?: return null
        val e = synchronized(this) { entry(key) } ?: return null
        return e.models.size.takeIf { it > 0 }
    }

    fun model(id: String, forProvider: Provider, apiKey: String): KnownModel? =
        models(forProvider, apiKey).firstOrNull { it.id.equals(id, ignoreCase = true) }

    /**
     * Every saved row for an endpoint, whichever key fetched it. For naming a
     * setup, where the question is "is this word one of its models".
     */
    fun allModels(forEndpoint: String): List<KnownModel> {
        val target = Provider.presetMatchKey(forEndpoint)
        return synchronized(this) {
            loadAll()
            entries.filterKeys { it.endpoint == target }.values
                .flatMap { e -> e.models.map { it.toKnownModel(e) } }
        }
    }

    // MARK: - Writing

    /** Called with every list recorded (iOS). The app points it at AppState.adoptCapabilities. */
    @Volatile var onRecorded: ((Provider, List<KnownModel>) -> Unit)? = null

    /** Records an answer teemoon already has, so every door updates the same copy. */
    fun record(models: List<KnownModel>, forProvider: Provider, apiKey: String) {
        recordIf(models, forProvider, apiKey, startedAt = null)
    }

    /** [record], unless [forget] dropped the endpoint after [startedAt] (its generation then). Returns whether it saved. */
    private fun recordIf(models: List<KnownModel>, forProvider: Provider, apiKey: String, startedAt: Long?): Boolean {
        if (models.isEmpty()) return false
        val key = key(forProvider, apiKey) ?: return false
        val tiers = if (isNearAI(forProvider)) NearAIModelCatalog.knownTiers(models.map { it.id }) else emptyMap()
        val entry = Entry(
            endpoint = key.endpoint, scope = key.scope, fetchedAtMs = clockMs(),
            models = models.map { StoredModel.of(it) }, tiers = tiers)
        synchronized(this) {
            if (startedAt != null && generation[key.endpoint] ?: 0L != startedAt) return false
            entries[key] = entry
            loaded.add(key)
            pruneOtherScopes(key)
            write(entry, key)
        }
        _revision.value += 1
        onRecorded?.invoke(forProvider, models)
        return true
    }

    /**
     * Lists the server when the saved copy is older than [maxAgeMs], and saves
     * what comes back. A failure keeps the copy; the caller shows it either way.
     * Concurrent callers share one fetch.
     */
    suspend fun refresh(provider: Provider, apiKey: String, maxAgeMs: Long): List<KnownModel>? =
        fetchedOrSaved(provider, apiKey, maxAgeMs)?.let { asServed(it, provider) }

    private suspend fun fetchedOrSaved(provider: Provider, apiKey: String, maxAgeMs: Long): List<KnownModel>? {
        val key = key(provider, apiKey) ?: return null
        val source = WhereProviderPresentation.liveCatalogSource(provider) ?: return null
        val base = provider.openAIBaseUrl ?: return null
        val (job, owner, startedAt) = synchronized(this) {
            entry(key)?.let { e -> if (clockMs() - e.fetchedAtMs < maxAgeMs) return e.models.map { it.toKnownModel(e) } }
            val gen = generation[key.endpoint] ?: 0L
            inFlight[key]?.let { return@synchronized Triple(it, false, gen) }
            Triple(CompletableDeferred<List<KnownModel>?>().also { inFlight[key] = it }, true, gen)
        }
        if (!owner) return job.await()
        val models = try {
            // A public list is read without a key: counting OpenRouter's catalogue
            // must not hand it a credential it did not ask for.
            val sent = if (listIsPublic(source)) "" else apiKey
            // a list for an endpoint forgotten while it was being listed is neither saved nor shown
            // a custom server on the Messages wire lists as its sends ask: x-api-key and anthropic-version, never Bearer
            val asked = if (source == EndpointModelCatalog.Source.GENERIC && provider.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES) EndpointModelCatalog.Source.ANTHROPIC else source
            (list(asked, base, sent, provider.authHeaderName) as? EndpointModelCatalog.ProbeResult.Connected)
                ?.models?.takeIf { it.isNotEmpty() }
                ?.takeIf { recordIf(it, provider, apiKey, startedAt) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            synchronized(this) { inFlight.remove(key) }
            job.complete(null)
            throw e
        } catch (e: Exception) {
            // Any other throw ends the fetch like a failure: left in flight, every later refresh of this server awaited
            // a fetch that would never finish (pm sweep 2026-11-06).
            null
        }
        synchronized(this) { inFlight.remove(key) }
        job.complete(models)
        return models
    }

    /**
     * Brings every configured server's list up to date, at most one fetch each.
     * Only servers the user has set up: opening a sheet is not consent to
     * contact a vendor they never chose.
     */
    suspend fun refreshAll(providers: List<Provider>, maxAgeMs: Long, credential: (Provider) -> String) {
        val seen = HashSet<Key>()
        val jobs = providers.mapNotNull { provider ->
            val apiKey = credential(provider)
            val storeKey = key(provider, apiKey) ?: return@mapNotNull null
            val source = WhereProviderPresentation.liveCatalogSource(provider) ?: return@mapNotNull null
            if (!seen.add(storeKey)) return@mapNotNull null
            // A custom endpoint has no catalogue to keep fresh: a browse tap is
            // the only consent to send its key to `/models`.
            if (source == EndpointModelCatalog.Source.GENERIC) return@mapNotNull null
            // A keyed list 401s without one, so there is nothing to ask for yet.
            if (!listIsPublic(source) && apiKey.isEmpty()) return@mapNotNull null
            provider to apiKey
        }
        coroutineScope { jobs.map { (p, k) -> async { refresh(p, k, maxAgeMs) } }.awaitAll() }
    }

    /** Drops a server's saved lists — EVERY scope, so removing a key cannot leave the old account's models on screen. */
    fun forget(endpoint: String) {
        val target = Provider.presetMatchKey(endpoint)
        synchronized(this) {
            generation[target] = (generation[target] ?: 0L) + 1
            loadAll()
            for (k in entries.keys.filter { it.endpoint == target }.toList()) {
                entries.remove(k)
                fileFor(k)?.let { f -> disk.run { f.delete() } }
            }
        }
        _revision.value += 1
    }

    /**
     * near.ai tiers from the saved lists, so a cold launch labels rows from what
     * near.ai SAID rather than from the id guess.
     */
    fun seedNearAITiers() {
        val all = synchronized(this) { loadAll(); entries.values.toList() }
        for (e in all) if (e.tiers.isNotEmpty()) NearAIModelCatalog.recordTiers(e.tiers)
    }

    // MARK: - Keys and storage

    /** What a keyed list is filed under — a salted hash of the key, never the key — so a row can find its list unopened. */
    @JvmInline value class KeyScope(val value: String)

    fun scopeOf(apiKey: String): KeyScope = KeyScope(scopeHash(apiKey, salt))

    fun key(forProvider: Provider, scope: KeyScope): Key? {
        val source = WhereProviderPresentation.liveCatalogSource(forProvider) ?: return null
        return Key(forProvider.presetMatchKey, if (listIsPublic(source)) "public" else scope.value)
    }

    /** [models] by the key's scope (ProviderCredentials.KeyFacts): drawing finds a list without opening the key. */
    fun models(forProvider: Provider, scope: KeyScope): List<KnownModel> {
        val key = key(forProvider, scope) ?: return emptyList()
        return asServed(synchronized(this) { entry(key)?.let { e -> e.models.map { it.toKnownModel(e) } } } ?: emptyList(), forProvider)
    }

    /** [count] by the key's scope. */
    fun count(forProvider: Provider, scope: KeyScope): Int? {
        val key = key(forProvider, scope) ?: return null
        val e = synchronized(this) { entry(key) } ?: return null
        return e.models.size.takeIf { it > 0 }
    }


    /** null when there is no server list to ask for (on-device, Brave). */
    fun key(forProvider: Provider, apiKey: String): Key? {
        val source = WhereProviderPresentation.liveCatalogSource(forProvider) ?: return null
        val scope = if (listIsPublic(source)) "public" else scopeHash(apiKey, salt)
        return Key(forProvider.presetMatchKey, scope)
    }

    private fun entry(key: Key): Entry? {
        // On the app's lane the whole directory is already read (or being read: loadAll waits), and what this store wrote
        // since is in [entries]: a key with no entry has no file, so no caller opens one from composition.
        if (disk.background) loadAll() else if (loaded.add(key)) read(key)?.let { entries[key] = it }
        return entries[key]
    }

    /**
     * Every saved list, read from the directory ONCE per store. Before 2026-11-11 this listed the directory and read
     * and decoded every file on every call, keeping nothing — and allModels, which calls it, runs from the chat's
     * composition (AppState.canSeeImages): the maintainer's Pixel took ~600 ms a tap (new in 1.1, with the images'
     * "can this model see?"). What this store records later goes into [entries] as it is written, so memory stays current.
     */
    private fun loadAll() {
        if (scanned) return
        scanned = true
        // what this store recorded or read before the scan landed is newer than the file: `loaded` keeps it
        for ((key, e) in scan.get()) if (loaded.add(key)) entries[key] = e
    }

    private fun decode(text: String): Entry? {
        val entry = runCatching { json.decodeFromString(Entry.serializer(), text) }.getOrNull() ?: return null
        if (!serves(entry)) return null
        return entry
    }

    private fun read(key: Key): Entry? =
        fileFor(key)?.takeIf { it.isFile }?.let { decode(runCatching { it.readText() }.getOrNull() ?: return null) }

    private fun write(entry: Entry, key: Key) {
        val dir = directory ?: return
        val file = fileFor(key) ?: return
        // Atomic, as iOS writes `.atomic`: a torn file decodes as nothing, and
        // the server's list would silently vanish until the next fetch. The
        // directory is `noBackupFilesDir` in the app — iOS excludes it from backup.
        // the entry is already in [entries]; its file follows on the lane, behind any write or delete asked for before it
        disk.run {
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, file.name + ".tmp")
                tmp.writeText(json.encodeToString(Entry.serializer(), entry))
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }.onFailure { DiskLane.log("[catalog] could not save ${key.endpoint}: $it") }
        }
    }

    /** One account's list replaces another's; two keys' entitlements must not stack up as one catalogue. */
    private fun pruneOtherScopes(key: Key) {
        loadAll()
        for (other in entries.keys.filter { it.endpoint == key.endpoint && it.scope != key.scope }.toList()) {
            entries.remove(other)
            fileFor(other)?.let { f -> disk.run { f.delete() } }
        }
    }

    private fun fileFor(key: Key): File? =
        directory?.let { File(it, hex(key.endpoint + "|" + key.scope) + ".json") }

    /**
     * A row as it is READ BACK, with the two derived fields remade.
     *
     * Badges age even while the copy sits on disk, and a near.ai row's direct
     * host belongs to the directory rather than to a month-old list — so both
     * are recomputed here instead of being trusted from the file.
     */
    private fun StoredModel.toKnownModel(entry: Entry): KnownModel {
        val created = createdEpochSeconds?.let { Instant.ofEpochSecond(it) }
        // EVERY own-fleet row, not only those that had a host: a list built while
        // the directory was cold has none, and must not stay that way once the
        // directory is on disk.
        //
        // Own fleet by THIS ENTRY's saved tiers (what near.ai said), not the
        // process-wide guess: the guess answers "own fleet" for any id it has not
        // seen, so an OpenRouter row named like a near.ai model would be handed
        // near.ai's confidential host. Only a near.ai entry carries tiers.
        val ownFleet = entry.tiers[id.lowercase()] == NearAIModelCatalog.Confidentiality.TEE_OWN
        val host = if (directBaseURL != null || ownFleet) EndpointDirectory.persistedBase(id) else null
        return KnownModel(
            id = id, displayName = displayName, vendor = vendor, price = price,
            contextWindow = contextWindow, isNew = ModelCatalog.isNew(created),
            created = created, isFree = isFree,
            directBaseURL = host ?: directBaseURL,
            confidentialityNote = confidentialityNote,
            capabilities = capabilities, openWeights = openWeights, aliasOf = aliasOf, extraCosts = extraCosts,
            knowledgeCutoff = knowledgeCutoff, reasoningEfforts = reasoningEfforts, summary = summary, features = features,
            samplingParameters = samplingParameters, maxOutputTokens = maxOutputTokens, inputModalities = inputModalities,
            huggingFaceURL = huggingFaceURL, githubURL = githubURL, modelPageURL = modelPageURL,
            deprecationDate = deprecationEpochSeconds?.let { Instant.ofEpochSecond(it) },
            quantization = quantization, parameterSize = parameterSize)
    }

    companion object {
        // 2 (2026-10-28, iOS): Fireworks' object deprecationDate had sent its list down the generic probe, whose
        // rows carry no capabilities, and that copy was SAVED — so the decode fix alone left "can't see images" for up to
        // the 24 h launch refresh (the maintainer's Pixel, glm-5p3-flash). See [serves].
        const val CURRENT_VERSION = 2

        /**
         * A version-1 list is kept except Fireworks'. NEVER drop near.ai's: without its saved tiers a cold launch labels
         * rows from the id guess, which reads an unseen third-party id in an own-fleet namespace as own fleet — an
         * encryption claim the evidence does not support, until the fresh list lands.
         */
        internal fun serves(entry: Entry): Boolean = entry.version == CURRENT_VERSION ||
            (entry.version == 1 && !FireworksAdapter.handles(Provider.parsedHost(entry.endpoint)))
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * Lists that answer without a credential. Everything else is ONE
         * account's view and is stored under that account only.
         */
        fun listIsPublic(source: EndpointModelCatalog.Source): Boolean = when (source) {
            EndpointModelCatalog.Source.NEAR_AI,
            EndpointModelCatalog.Source.OPEN_ROUTER,
            EndpointModelCatalog.Source.NVIDIA -> true
            EndpointModelCatalog.Source.XAI,
            EndpointModelCatalog.Source.FIREWORKS,
            EndpointModelCatalog.Source.ANTHROPIC,
            EndpointModelCatalog.Source.GENERIC -> false
        }

        /**
         * The Messages wire seals nothing, so a near.ai row's tier note ("end-to-end encrypted") is not true over it: those rows say
         * nothing. Every read of a saved list passes through here (iOS LiveCatalogStore.asServed, iOS port pending (1.2.2)).
         */
        fun asServed(models: List<KnownModel>, provider: Provider): List<KnownModel> =
            if (provider.wireFormat != Provider.WireFormat.ANTHROPIC_MESSAGES) models else models.map { it.copy(confidentialityNote = null) }

        /**
         * A KEY NEVER LANDS ON DISK — not in a filename, not in a file's contents, and not as a hash that can be
         * checked against it: the per-install [salt] goes in first.
         */
        fun scopeHash(apiKey: String, salt: String): String {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) return "keyless"
            return "scope-" + hex("$salt|$trimmed").take(16)
        }

        fun hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                .joinToString("") { "%02x".format(it) }

        private fun isNearAI(p: Provider): Boolean =
            WhereProviderPresentation.liveCatalogSource(p) == EndpointModelCatalog.Source.NEAR_AI
    }
}
