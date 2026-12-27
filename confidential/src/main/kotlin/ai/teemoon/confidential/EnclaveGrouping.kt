// ports: teemoon/Confidential/EnclaveGrouping.swift (iOS v1.3.0)
// ports: teemoon/Confidential/EnclaveGrouping.swift (iOS v1.3.0; unverifiedEntry: one attestation-api link per repo asked)
package ai.teemoon.confidential

/**
 * Running images grouped by the enclave whose quote measures them. The view
 * draws the groups; this decides membership, order, and which audit links
 * are in scope. See EnclaveGroupingTest.
 */
class EnclaveGrouping(
    val attestation: AttestationRecord?,
    val imageProvenance: ManifestProvenance?,
    val modelLayerManifest: String?,
    val modelLayerVerification: ModelLayerVerification?,
    val audit: AuditIndex = AuditIndex.shared,
    /** (a) has bound the action log to the hardware: only then may its captions call it signed (near-trust-scope). */
    val actionLogBound: Boolean = true,
    /** Intel's DCAP verdict is still out: a locally checked quote's seal waits in the pending style (trust-pending-state). */
    val hardwarePending: Boolean = false,
    /** The recipe card's mismatch row, worded by the session's one framing value (backlog #108 round 4). */
    val recipeRow: RecipeRow = RecipeRow(),
    /** [modelLayerManifest] is a longer file cut to the requested model ([PlaintextExposure.scoped]). */
    val modelLayerIsCut: Boolean = false,
) {
    val exposure: PlaintextExposure
        get() = PlaintextExposure.analyze(modelLayerManifest, attestation?.gpuNodeComposeManifest, modelLayerIsCut)

    /**
     * Model enclave first (primary — key bound + plaintext), then gateway. Empty when there's no provenance data yet.
     *
     * Kept for the inputs it was built from (android-only, the send glide 2026-12-07): the trust snapshot builds it twice on every
     * change of the session (the node audit and the expert sections), on the main thread. Every input is immutable and matched by
     * identity — the record, the provenance verdict, the model layer's text, its verification, the flags — and the audit index by
     * its object and revision, so a loaded index re-groups. The groups are read, never written, by their callers.
     */
    fun groups(): List<EnclaveGroup> =
        groupsMemo.get(GroupsKey(attestation, imageProvenance, modelLayerManifest, modelLayerVerification, audit, audit.revision.value, actionLogBound, hardwarePending, recipeRow, modelLayerIsCut)) { computeGroups() }

    /**
     * The parses [groups] reads, run ahead: the session runs this off the main thread as a record or a model layer lands
     * (ConfidentialSession, the send glide 2026-12-07), so the snapshot's grouping on the main thread finds every text parse kept
     * ([TextMemo]). The same calls with the same arguments as [group] makes.
     */
    fun warmParses() {
        val inner = modelLayerManifest
        val x = exposure
        if (inner != null) {
            ProvenanceParsing.hasInEnclaveEngineBuild(inner); ProvenanceParsing.dockerfileBaseImage(inner); ProvenanceParsing.tagPinnedImageRefs(inner)
            for (t in x.touchers) MeasuredConfig.forRole(t.role, inner, attestation?.model, if (t.role == PlaintextExposure.Role.MODEL_SERVER) modelComposeYamlLink() else null)
        }
        attestation?.gpuNodeComposeManifest?.let { MeasuredConfig.allowedEnvsCaption(it) }
        attestation?.run { modelStartScript; gatewayStartScript }
    }

    internal class GroupsKey(val att: AttestationRecord?, val prov: ManifestProvenance?, val layer: String?, val layerVerification: ModelLayerVerification?,
                            val audit: AuditIndex, val revision: Int, val bound: Boolean, val pending: Boolean, val recipeRow: RecipeRow = RecipeRow(), val isCut: Boolean = false) {
        override fun equals(other: Any?) = other is GroupsKey && att === other.att && prov === other.prov && layer === other.layer &&
            layerVerification == other.layerVerification && audit === other.audit && revision == other.revision && bound == other.bound && pending == other.pending && recipeRow == other.recipeRow && isCut == other.isCut
        override fun hashCode() = System.identityHashCode(att)
    }

    private fun computeGroups(): List<EnclaveGroup> {
        val (verified, thirdParty) = provenanceLists
        val failures = provenanceFailures
        if (verified.isEmpty() && failures.isEmpty() && attestation?.gpuNodeComposeHash == null) return emptyList()
        return listOfNotNull(
            group(host = "model", role = "model enclave", primary = true,
                mrConfig = attestation?.gpuNodeComposeHash, quoteVerified = attestation?.modelQuoteVerification?.isVerified,
                verified = verified, thirdParty = thirdParty, failures = failures, includeLocalEngine = true, exposure = exposure),
            group(host = "gateway", role = "gateway enclave", primary = false,
                mrConfig = attestation?.composeHash, quoteVerified = attestation?.quoteVerification?.isVerified,
                verified = verified, thirdParty = thirdParty, failures = failures, includeLocalEngine = false, exposure = null),
        ).map { if (hardwarePending && it.quoteVerified == true) it.copy(quotePending = true) else it }
    }

    val provenanceLists: Pair<List<ImageRef>, List<ImageRef>>
        get() = when (val p = imageProvenance) {
            is ManifestProvenance.AllVerified -> p.verified to p.thirdParty
            is ManifestProvenance.Incomplete -> p.verified to p.thirdParty
            null -> emptyList<ImageRef>() to emptyList()
        }

    val provenanceFailures: List<ProvenanceFailure>
        get() = (imageProvenance as? ManifestProvenance.Incomplete)?.failures ?: emptyList()

    fun group(
        host: String, role: String, primary: Boolean,
        mrConfig: String?, quoteVerified: Boolean?,
        verified: List<ImageRef>, thirdParty: List<ImageRef>, failures: List<ProvenanceFailure>,
        includeLocalEngine: Boolean, exposure: PlaintextExposure?,
    ): EnclaveGroup? {
        fun belongs(r: ImageRef) = belongs(r, host, primary)
        var entries = ArrayList<ImageEntry>()
        entries.addAll(failures.filter { belongs(it.ref) }.map(::unverifiedEntry))
        if (includeLocalEngine) localEngineEntry()?.let { entries.add(it) }
        entries.addAll(verified.filter(::belongs).map(::registryEntry))
        entries.addAll(thirdParty.filter(::belongs).map(::thirdPartyEntry))
        // The words above the list and the tags below speak of the Compose file: an image that only the start script names has none of them, whatever its name.
        val scripted = (verified + thirdParty + failures.map { it.ref }).filter { belongs(it) && (host in it.scriptOnly || (it.hosts.isEmpty() && it.isScriptOnly)) }.map { "sha256:${it.digest}" }.toSet()
        fun isScripted(e: ImageEntry) = e.digestFull?.let { it in scripted } == true
        for (e in entries) if (isScripted(e)) e.note = listOfNotNull(StartScriptCopy.NAMED, e.note).joinToString(" ")
        // In-enclave build (`:local`) is `FROM <base>@sha256:…`; drop the standalone
        // base row so its audit stays on the engine row.
        if (includeLocalEngine && entries.any { it.kind == ImageEntry.Kind.LOCAL }) {
            modelLayerManifest?.let { ProvenanceParsing.dockerfileBaseImage(it) }?.let { base ->
                entries.removeAll { it.kind != ImageEntry.Kind.LOCAL && it.digestFull == "sha256:${base.digest}" }
            }
        }
        // Tag-pinned images come only from the hash-verified inner compose.
        if (exposure != null && modelLayerManifest != null) {
            entries.addAll(ProvenanceParsing.tagPinnedImageRefs(modelLayerManifest).map(::tagPinnedEntry))
        }
        // Image audits are model-enclave only: the same digest on the gateway is a
        // different deployment the review does not cover.
        for (e in entries) {
            if (e.kind == ImageEntry.Kind.LOCAL) continue
            e.auditURL = audit.scopedImageAuditURL(inScope = exposure != null, image = e.name, digestFull = e.digestFull)
            // no tag-page link: a tag page reviews whatever the tag named then, not the bytes running (trust-audit-tag-pages,
            // the maintainer 2026-11-06)
            if (exposure != null) {
                e.digestFull?.let { df -> audit.imageSourceLink(e.name, df)?.let { src -> e.links = e.links + RunLink(src.title, src.url) } }
                if (e.kind == ImageEntry.Kind.THIRD_PARTY || e.kind == ImageEntry.Kind.TAG_PINNED) {
                    audit.projectPointer(e.name)?.let { p -> e.projectPointer = ProjectLink(p.name, p.repo, p.status, p.url) }
                }
            }
        }
        if (exposure != null) {
            for (e in entries) if (!isScripted(e)) e.plaintextRole = exposure.role(e.name)
            if (exposure.touchers.any { it.role == PlaintextExposure.Role.MODEL_SERVER } &&
                entries.none { it.plaintextRole == PlaintextExposure.Role.MODEL_SERVER }) {
                entries.firstOrNull { it.kind == ImageEntry.Kind.LOCAL }?.plaintextRole = PlaintextExposure.Role.MODEL_SERVER
            }
            for (e in entries) if (e.plaintextRole == null && !isScripted(e)) e.capability = exposure.capability(e.name)
            entries = ArrayList(entries.sortedBy { band(it) })
            modelLayerManifest?.let { inner ->
                for (e in entries) {
                    val touchRole = e.plaintextRole ?: continue
                    val link = if (touchRole == PlaintextExposure.Role.MODEL_SERVER) modelComposeYamlLink() else null
                    e.configLines = MeasuredConfig.forRole(touchRole, inner, attestation?.model, link)?.lines ?: emptyList()
                }
            }
        }
        if (host == "model") attestation?.modelOSImageHash?.takeIf { it.isNotEmpty() }?.let { entries.add(0, guestOSEntry(it)) }
        for (e in entries) {
            val tiered = e.plaintextRole != null || e.capability != null || e.kind == ImageEntry.Kind.GUEST_OS
            val url = e.auditURL
            if (!tiered && url != null) {
                val cls = audit.verdictClass(url)
                e.links = e.links + RunLink(cls?.let { "audit · ${it.label}" } ?: "audit", url)
            }
        }
        if (entries.isEmpty() && mrConfig == null) return null
        val measurementCaption = if (exposure != null) attestation?.gpuNodeComposeManifest?.let { MeasuredConfig.allowedEnvsCaption(it) } else null
        // the measurement's review only over a quote that verified (trust-audit-links-gated, the maintainer 2026-11-06)
        val configAuditURL = mrConfig?.takeIf { quoteVerified == true }?.let { audit.measuredAuditURL(it) }
        val recipeCard: EnclaveGroup.RecipeCard?
        if (exposure != null) {
            val inner = modelLayerManifest
            for (e in entries) {
                e.isRecipe = isRecipeImage(
                    digestFull = e.digestFull,
                    tagRef = if (e.kind == ImageEntry.Kind.TAG_PINNED) (e.tag?.let { "${e.name}:$it" } ?: e.name) else null,
                    isLocalEngine = e.kind == ImageEntry.Kind.LOCAL,
                    isGuestOS = e.kind == ImageEntry.Kind.GUEST_OS,
                    innerComposeYaml = inner)
            }
            recipeCard = EnclaveGroup.RecipeCard(
                fileSHA = attestation?.modelFileHash,
                yamlLink = modelComposeYamlLink(),
                verification = modelLayerVerification,
                row = recipeRow,
                // "this exact file" only for a recipe that hashed to it (trust-audit-links-gated, the maintainer 2026-11-06)
                auditURL = if (modelLayerVerification != ModelLayerVerification.VERIFIED) null
                    else attestation?.modelComposePath?.let { p -> attestation.modelFileHash?.let { audit.manifestAuditURL(p, it) } })
        } else recipeCard = null
        val egress = ArrayList<NodeFinding>()
        if (exposure != null) {
            val pages = ArrayList<Pair<String, String>>()
            for (e in entries) {
                val u = e.auditURL ?: continue
                if (e.kind == ImageEntry.Kind.GUEST_OS) { pages.add(u to "guest OS"); continue }
                val short = e.name.split('/').lastOrNull { it.isNotEmpty() } ?: e.name
                val suffix = e.digestFull?.let { " @${AuditIndex.bareDigest(it).take(8)}" } ?: ""
                pages.add(u to short + suffix)
            }
            recipeCard?.auditURL?.let { pages.add(it to "recipe") }
            configAuditURL?.let { pages.add(it to "deployment config") }
            val seen = HashSet<String>()
            for ((url, source) in pages) {
                val path = AuditIndex.pagePath(url) ?: continue
                if (!seen.add(path)) continue
                for (f in audit.findings(url)) {
                    egress.add(NodeFinding(id = "$path#${f.anchor}", severity = f.severity, deployed = f.deployed,
                        qualifier = f.qualifier, title = f.title, source = source, url = "$url#${f.anchor}"))
                }
            }
        }
        // a script the manifest runs beside the Compose file: said once under the images, and taken out of what the sentences around them claim
        val startScript = attestation?.startScriptRow(model = primary)
        return EnclaveGroup(
            id = role, role = role, primary = primary,
            binding = binding(startScript = startScript != null, amd = primary && attestation?.modelLaunchRecomputed == true),
            deployment = if (primary) attestation?.deploymentCaption(signed = actionLogBound) else null,
            mrConfig = mrConfig, quoteVerified = quoteVerified, images = entries,
            plaintextCaption = exposure?.let { if (startScript != null && it.touchers.isNotEmpty()) "${it.groupCaption} ${StartScriptCopy.NOT_COVERED}" else it.groupCaption },
            seesAll = exposure?.isWhole != false,
            measurementCaption = measurementCaption,
            configAuditURL = configAuditURL,
            recipe = recipeCard,
            egressFindings = egress,
            startScript = startScript)
    }

    fun modelComposeYamlLink(): RunLink? {
        val path = attestation?.modelComposePath ?: return null
        val commit = attestation.modelComposeCommit ?: return null
        val url = ComposeFiles.blobUrl(commit, path) ?: return null   // 1.1.1 audit B15: only a plain commit and path become a link
        return RunLink("yaml @ ${commit.take(7)}", url)
    }

    fun localEngineEntry(): ImageEntry? {
        val path = attestation?.modelComposePath ?: return null
        val commit = attestation.modelComposeCommit ?: return null
        val inner = modelLayerManifest ?: return null
        if (!ProvenanceParsing.hasInEnclaveEngineBuild(inner)) return null
        val base = ProvenanceParsing.dockerfileBaseImage(inner)
        val name = base?.image ?: (path.split('/').lastOrNull { it.isNotEmpty() } ?: path)
        val composeURL = ComposeFiles.blobUrl(commit, path)   // 1.1.1 audit B15: null — the row stays, unlinked
        val versionLabel = attestation.modelComposeTag?.let { "$it → ${commit.take(7)}" } ?: commit.take(7)
        val links = ArrayList<RunLink>()
        base?.let { b -> audit.imageSourceLink(b.image, b.digest)?.let { links.add(RunLink(it.title, it.url)) } }
        composeURL?.let { links.add(RunLink("$versionLabel · patch", it)) }
        val auditURL = base?.let { audit.imageAuditURL(it.image, it.digest) }
        val note = if (base != null)
            "the running engine — this base image built in-enclave with the compose's visible patch (the yaml above). No registry digest of its own; its source is the base at the pinned commit plus that patch."
        else "built in-enclave from the attested compose (pinned base + visible patch) — no registry digest."
        return ImageEntry(id = "local·$name", name = name, kind = ImageEntry.Kind.LOCAL, digest = null, note = note, links = links, auditURL = auditURL)
    }

    fun guestOSEntry(osHash: String): ImageEntry {
        val measured = attestation?.osImageIsMeasured(osHash) ?: true
        val source = GuestOSProvenance.source(osHash, measured)
        return ImageEntry(
            id = "os·${osHash.take(8)}", name = GuestOSCopy.name(source), kind = ImageEntry.Kind.GUEST_OS,
            digest = "os_image sha256:${osHash.take(12)}…", digestFull = "sha256:$osHash",
            note = GuestOSCopy.note(source, recomputed = attestation?.launchRecomputed(osHash) == true), auditURL = audit.osAuditURL(osHash), osMeasured = measured)
    }

    companion object {
        internal fun binding(startScript: Boolean, amd: Boolean): String =
            if (startScript) RunningCodeDraftCopy.BINDING_WITH_SCRIPT else if (amd) RunningCodeDraftCopy.BINDING_AMD else RunningCodeDraftCopy.BINDING

        /** The last few groupings by their inputs ([groups]): the node audit and the expert sections ask with different flags. */
        private val groupsMemo = TextMemo<GroupsKey, List<EnclaveGroup>>(4)
        /** How many groupings were built (misses): the send-glide tests read it. */
        val groupings: Int get() = groupsMemo.computed

        /** Empty-host images fall to the model group so they're shown once, not dropped. */
        fun belongs(r: ImageRef, host: String, primary: Boolean): Boolean = host in r.hosts || (r.hosts.isEmpty() && primary)

        /** Unverified first, then plaintext touchers, then capability tiers. Stable within a band. */
        fun band(e: ImageEntry): Int {
            if (e.kind == ImageEntry.Kind.UNVERIFIED || e.kind == ImageEntry.Kind.UNREAD_FILE) return 0
            when (e.plaintextRole) {
                PlaintextExposure.Role.E2EE_TERMINATOR -> return 1
                PlaintextExposure.Role.MODEL_SERVER -> return 2
                null -> Unit
            }
            return when (e.capability) {
                PlaintextExposure.Capability.PROCESS_ACCESS -> 3
                PlaintextExposure.Capability.PROOF_ACCESS -> 4
                PlaintextExposure.Capability.DEVICE_PRIVILEGE -> 5
                PlaintextExposure.Capability.LOG_ACCESS -> 6
                null -> 7
            }
        }

        fun registryEntry(r: ImageRef): ImageEntry {
            val links = ArrayList<RunLink>()
            val repo = r.sourceRepo; val commit = r.sourceCommit
            if (repo != null && commit != null) {
                val tag = r.sourceRef?.replace("refs/tags/", "")?.replace("refs/heads/", "")
                links.add(RunLink(tag?.let { "$it → ${commit.take(7)}" } ?: commit.take(7), "$repo/tree/$commit"))
            }
            links.add(RunLink("sigstore", "https://search.sigstore.dev/?hash=${r.digest}"))
            return ImageEntry(id = "reg·${r.image}·${r.digest.take(8)}", name = r.image, kind = ImageEntry.Kind.REGISTRY,
                digest = "sha256:${r.digest.take(12)}…", digestFull = "sha256:${r.digest}", note = null, links = links, usedOlderKeys = r.usedOlderKeys)
        }

        fun unverifiedEntry(f: ProvenanceFailure): ImageEntry {
            val why = f.reason.failureReason ?: "could not be traced to a published near.ai build"
            // the file itself: nothing to look up, and no digest
            if (f.isUnreadFile) return ImageEntry(id = "unv·file·${f.ref.hosts.joinToString()}", name = f.ref.image, kind = ImageEntry.Kind.UNREAD_FILE,
                digest = null, digestFull = null, note = "couldn’t check: $why.", links = emptyList())
            val links = arrayListOf(RunLink("sigstore", "https://search.sigstore.dev/?hash=${f.ref.digest}"))
            // One link per repo the app asked, so the reader can see the same
            // answers it saw.
            ProvenanceParsing.githubRepos(f.ref.image).forEachIndexed { i, repo ->
                links.add(i, RunLink("attestation api · $repo", "https://api.github.com/repos/$repo/attestations/sha256:${f.ref.digest}"))
            }
            return ImageEntry(id = "unv·${f.ref.image}·${f.ref.digest.take(8)}", name = f.ref.image, kind = ImageEntry.Kind.UNVERIFIED,
                digest = "sha256:${f.ref.digest.take(12)}…", digestFull = "sha256:${f.ref.digest}", note = "couldn’t verify: $why.", links = links, usedOlderKeys = f.ref.usedOlderKeys)
        }

        fun thirdPartyEntry(r: ImageRef) = ImageEntry(
            id = "3p·${r.image}·${r.digest.take(8)}", name = r.image, kind = ImageEntry.Kind.THIRD_PARTY,
            digest = "sha256:${r.digest.take(12)}…", digestFull = "sha256:${r.digest}",
            note = "digest-pinned by the attested manifest — no first-party build attestation.")

        fun tagPinnedEntry(ref: String): ImageEntry {
            var name = ref; var tag: String? = null
            val colon = ref.lastIndexOf(':')
            if (colon >= 0 && !ref.substring(colon + 1).contains('/')) { name = ref.substring(0, colon); tag = ref.substring(colon + 1) }
            return ImageEntry(id = "tag·$ref", name = name, kind = ImageEntry.Kind.TAG_PINNED, tag = tag,
                note = "the action log pins this image’s tag, not its contents — the registry can serve different bytes under the same tag, so what’s actually running can drift with no trace in this attestation chain. not verifiable on this device.")
        }
    }
}
