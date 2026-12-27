// ports: teemoon/Confidential/IncidentWarning.swift (iOS v1.3.0; the month from this device's first load, kit 0.4.0; iOS feat/incident-month-per-device)
//        before it (iOS release/1.1.2; red-first d8cf0c01, a354747b, 7d073e88, 2bc95fd0, 87fd63be)
//        teemoon/Confidential/TrustScope.swift (iOS v1.3.0; runningImages: see NearTrustScope)
package ai.teemoon.confidential

import ai.teemoon.providers.Provider

/**
 * Whether a published provider incident (audits index.json `incidents`) warns on this chat, and where: the everyday screen or the
 * expert view only (the maintainer 2026-11-25). Vectors: conformance/vendor/incidentwarning.json (kit 0.3.0). STATE ONLY: nothing renders
 * this yet; the trust screen will switch on [Level] and show each incident's summary verbatim once the variants and the wording are his.
 */
object IncidentWarning {
    /** Ordered: the strongest of several incidents wins. */
    enum class Level { NONE, EXPERT_ONLY, EVERYDAY }

    data class Matched(
        val incident: AuditIndex.Incident,
        /** An image-scoped match that couldn't be placed on this chat's path (unresolved, and the image may run here). */
        val unplaced: Boolean,
        /**
         * The incident's page path in the audits repo (index.json `incidents` key), which the "what happened" link opens
         * ([IncidentNotice.url]); null only when matched over a bare list (the kit's vectors). Android leads (1.1.2 trust UI).
         */
        val page: String? = null,
    )

    data class Result(
        val level: Level,
        /** Every incident that matches this chat, in the order given; the expert view lists them, each with its own [Matched.unplaced]. Never collapse it to the result's. */
        val matching: List<Matched>,
    ) {
        val anyUnplaced: Boolean get() = matching.any { it.unplaced }
        companion object { val NONE = Result(Level.NONE, emptyList()) }
    }

    /**
     * Every image the chat could reach when its path is unresolved. A digest-less (tag-pinned) row can't rule out any digest of its
     * repository. null anywhere upstream means "can't tell", never "absent".
     */
    class KnownImages(digests: Collection<String> = emptySet(), undigestedRepos: Collection<String> = emptySet()) {
        val digests: Set<String> = digests.map { it.lowercase() }.toSet()
        val undigestedRepos: Set<String> = undigestedRepos.map(::repo).toSet()

        fun union(other: KnownImages) = KnownImages(digests + other.digests, undigestedRepos + other.undigestedRepos)
        fun mayRun(repo: String, digest: String) = digest.lowercase() in digests || repo(repo) in undigestedRepos
        override fun equals(other: Any?) = other is KnownImages && digests == other.digests && undigestedRepos == other.undigestedRepos
        override fun hashCode() = digests.hashCode() * 31 + undigestedRepos.hashCode()
        override fun toString() = "KnownImages(digests=$digests, undigestedRepos=$undigestedRepos)"
    }

    /**
     * A closed incident stays on the everyday screen this long after the LATER of its window's end (the widened end of window.to) and
     * this device's first load of it ([IncidentFirstSeen]; kit 0.4.0). The maintainer 2026-12-08: "The incident screen should stay for a month
     * after launch, not dismiss tomorrow." pm's definition of first seen (both apps): the first time the app evaluates the incident on
     * this device, i.e. the first launch of a build whose index contains it; not tied to the sheet or any surface.
     */
    const val EVERYDAY_AFTER_CLOSE_MS: Long = 30L * 24 * 3600 * 1000

    /** The incident provider id a chat's provider answers to; null for every provider no record can name. */
    fun providerID(provider: Provider?): String? = if (provider?.isNearAI == true) IncidentWindow.PROVIDER_ID else null

    private enum class Match { NO, PLACED, UNPLACED }

    /** `pathImages`: the resolved path's hop images; null when the path is unresolved or a hop's image is unread. */
    fun evaluate(incidents: List<AuditIndex.Incident>, provider: String?, model: String?, pathImages: List<ImageRef>?,
                 knownImages: KnownImages?, nowMs: Long, firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): Result {
        val matching = ArrayList<Matched>()
        var level = Level.NONE
        for (incident in incidents) {
            val m = match(incident, provider, model, pathImages, knownImages)
            if (m == Match.NO) continue
            matching += Matched(incident, unplaced = m == Match.UNPLACED)
            level = maxOf(level, level(incident, nowMs, firstSeen(incident)))
        }
        return Result(level, matching)
    }

    /**
     * The narrowest scope given decides: image, else model, else provider. A narrower miss is no match. An image on an unresolved path
     * matches unless the known image set rules its digest out (fail toward the warning, as the LEAKS rollup does on an ambiguous path:
     * audit's ruling on iOS).
     */
    private fun match(incident: AuditIndex.Incident, provider: String?, model: String?, pathImages: List<ImageRef>?, knownImages: KnownImages?): Match {
        fun ids(kind: String) = incident.scope.filter { it.kind == kind }.map { it.id }
        val providers = ids("provider"); val models = ids("model")
        val images = ids("image").mapNotNull { id ->
            val at = id.indexOf("@sha256:")
            if (at < 0) null else id.substring(0, at) to id.substring(at + "@sha256:".length).lowercase()
        }
        if (incident.scope.isEmpty() || !(providers.isEmpty() || (provider != null && provider in providers))) return Match.NO
        if (ids("image").isNotEmpty()) {
            if (pathImages != null) {
                val onPath = pathImages.map { it.digest.lowercase() }.toSet()
                return if (images.any { it.second in onPath }) Match.PLACED else Match.NO
            }
            if (knownImages != null && images.none { knownImages.mayRun(it.first, it.second) }) return Match.NO
            return Match.UNPLACED
        }
        if (models.isNotEmpty()) return if (model != null && model in models) Match.PLACED else Match.NO
        return if (providers.isEmpty()) Match.NO else Match.PLACED
    }

    /**
     * Anything but a readable closed window warns on the everyday screen (fail toward the warning).
     *
     * [firstSeenMs]: when this device first loaded the record ([IncidentFirstSeen]); null, none recorded yet, reads as now.
     */
    fun level(incident: AuditIndex.Incident, nowMs: Long, firstSeenMs: Long? = IncidentFirstSeen.ms(incident)): Level {
        if (incident.status != "closed" || incident.window.to == null) return Level.EVERYDAY
        val end = IncidentWindow.window(incident.window, nowMs)?.untilMs ?: return Level.EVERYDAY
        // the window's own 30 days are never shortened; a device that first loads the record later gets its month from then.
        // No record yet (nothing recorded, or nowhere to record) reads as now: fail toward the warning, as everything above does.
        return if (nowMs < maxOf(end, firstSeenMs ?: nowMs) + EVERYDAY_AFTER_CLOSE_MS) Level.EVERYDAY else Level.EXPERT_ONLY
    }

    /** "docker.io/library/x:tag" and "x" name one repository: registry host, `library/` and tag dropped. */
    fun repo(ref: String): String {
        val parts = ref.lowercase().split("/").filter { it.isNotEmpty() }.toMutableList()
        if (parts.size > 1 && (parts[0].contains(".") || parts[0].contains(":") || parts[0] == "localhost")) parts.removeAt(0)
        if (parts.size > 1 && parts[0] == "library") parts.removeAt(0)
        if (parts.isNotEmpty()) {
            var last = parts.removeAt(parts.size - 1)
            last.indexOf('@').takeIf { it >= 0 }?.let { last = last.substring(0, it) }
            last.indexOf(':').takeIf { it >= 0 }?.let { last = last.substring(0, it) }
            parts += last
        }
        return parts.joinToString("/")
    }

    /** The resolved path's hop images; null when unresolved or when any hop's image couldn't be read. */
    fun pathImages(chatPath: ChatPath.Result?): List<ImageRef>? {
        val hops = (chatPath as? ChatPath.Result.Path)?.hops ?: return null
        val images = hops.mapNotNull { it.image }
        return if (images.size == hops.size) images else null
    }

    /**
     * The images a chat with an unresolved path could reach: the read enclave's image rows (every provenance row, with the model
     * layer's tag-pinned images, only once the layer verified when the record names one), plus every listed enclave's running images
     * (each scope's (c) in), plus the read node's running images when known. null = can't tell: provenance not in, the layer unverified,
     * the list failed, or a listed scope's images unread.
     */
    fun knownImages(provenance: ManifestProvenance?, recordNamesModelLayer: Boolean, modelLayer: ModelLayerVerification?,
                    modelLayerManifest: String?, readRunning: List<ImageRef>?, listed: ModelCandidates.Listed?, listFailed: Boolean,
                    listedScopes: List<NearTrustScope>?): KnownImages? {
        if (provenance == null || listFailed) return null
        if (recordNamesModelLayer && modelLayer != ModelLayerVerification.VERIFIED) return null
        // a Compose file that isn't read may start any image ([ComposeFile])
        if (modelLayerManifest?.let(ComposeFile::refusal) != null || (provenance as? ManifestProvenance.Incomplete)?.failures?.any { it.isUnreadFile } == true) return null
        val rows = when (provenance) {
            is ManifestProvenance.AllVerified -> provenance.verified + provenance.thirdParty
            is ManifestProvenance.Incomplete -> provenance.verified + provenance.failures.map { it.ref } + provenance.thirdParty
        }
        var known = KnownImages(rows.map { it.digest }, modelLayerManifest?.let(ProvenanceParsing::tagPinnedImageRefs) ?: emptyList())
        if (readRunning != null) known = known.union(KnownImages(readRunning.map { it.digest }))
        if (listed != null) {
            if (listedScopes == null || listedScopes.size != listed.enclaves.size) return null
            for (scope in listedScopes) known = known.union(KnownImages(scope.runningImages?.map { it.digest } ?: return null))
        }
        return known
    }

    /** The session's input: the loaded index's records by page, this chat's provider and model, its path's images, and the known image set for an unresolved path. */
    fun evaluate(audit: AuditIndex, provider: Provider?, chatPath: ChatPath.Result?, knownImages: KnownImages?, nowMs: Long,
                 firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): Result {
        val records = (audit.index?.incidents?.records ?: emptyMap()).toSortedMap()
        val result = evaluate(records.values.toList(), providerID(provider), provider?.model, pathImages(chatPath), knownImages, nowMs, firstSeen)
        // each match names its own page, by identity: two pages can carry equal records, and each keeps its own link
        return result.copy(matching = result.matching.map { m -> m.copy(page = records.entries.firstOrNull { it.value === m.incident }?.key) })
    }
}
