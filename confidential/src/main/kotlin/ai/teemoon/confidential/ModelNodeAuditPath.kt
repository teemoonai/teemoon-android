// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; ModelNodeAudit.onPath's wholeHost, 1.1.1 audit A5); (iOS v1.2.1; ModelNodeAudit.onPath)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; ModelNodeAudit.onPath's recipe-scoped image page and recipeCarries, iOS, kit exposurescope 0.1.0)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; backlog #7, kit exposurescope 0.3.0: recipeCarries' no-runner drop through Hop.named
//        (iOS, kit 0.2.0 cases 5-6); ModelNodeAudit.leaksQuote and pathScoped, the quoteRule)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; iOS, the 0.9.6 onPath lock fix, kit sendgate lockScope review-caveat/other and
//        image-page/other: onPath's filter drops a page of any class scoped off a resolved path; pathRuns; formal LockOnlyForOwnRouteStrict)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; round 3, audit of record M1: ModelNodeAudit.onPath(_:trace:): untraceable adds every
//        running revision's page, pending none; no code change here, the caller's sources now come from an unbound log too)
package ai.teemoon.confidential

/** The model node's audit pages, narrowed to the services this chat's requests pass through (audit 2026-11-06). */
object ModelNodeAuditPath {
    /**
     * The pages that judge this chat. On a resolved path, any class of page scoped off the path drops (a recipe page naming no hop, an
     * image page no hop runs); never drop on Ambiguous or null. A page without exposure counts.
     *
     * Only a traced path reaches the filter: the caller walks an untraceable record as Ambiguous (1.2.1 audit FIX 2, kit sendgate 0.9.7), so
     * every running revision's page counts there and nothing is off it; a pending path is null and drops nothing here, and adds no running
     * revision's page (iOS ModelNodeAudit.onPath(_:trace:) (iOS v1.2.1): `.traced(.ambiguous), .untraceable` add them, `.pending` none).
     * [runningSources] is NearTrustScope.runningSources, which an unbound log still fills (audit of record M1).
     */
    fun onPath(urls: List<String>, chatPath: ChatPath.Result?, runningSources: List<DeployLog.Source>, audit: AuditIndex, wholeHost: Boolean = false): List<String> {
        var out = urls.toMutableList()
        // [wholeHost] (a listed enclave, 1.1.1 audit A5): every running revision's page counts too, before the off-path filter below.
        if (wholeHost) for (source in runningSources) audit.manifestAuditURL(source.file, source.fileSha256)?.let { out += it }
        when (chatPath) {
            is ChatPath.Result.Path -> {
                for (source in chatPath.hops.map { it.source }.toSet()) audit.manifestAuditURL(source.file, source.fileSha256)?.let { out += it }
                for (image in chatPath.hops.mapNotNull { it.image }) audit.imageAuditURL(image.image, "sha256:${image.digest}")?.let { out += it }
                val path = chatPath.hops.map { it.service }.toSet()
                out = out.filter { url ->
                    val e = audit.exposure(url)
                    when {
                        e == null -> true
                        e.scopeKind == "recipe" && e.services != null -> e.services.any { it in path }
                        e.scopeKind != "image" -> true
                        e.scopedBy == "recipe" && audit.verdictClass(url) == AuditVerdictClass.LEAKS -> recipeCarries(url, chatPath.hops, audit)
                        else -> pathRuns(url, chatPath.hops, audit)
                    }
                }.toMutableList()
            }
            is ChatPath.Result.Ambiguous ->
                for (source in runningSources.toSet()) audit.manifestAuditURL(source.file, source.fileSha256)?.let { out += it }
            null -> Unit
        }
        return out.distinct()
    }

    /**
     * A recipe-scoped image page (index.json exposure scoped_by "recipe": the leak lives in one program of the image) judges the path
     * through a hop on that image whose creating revision (the hop's attributing up entry) has a gated LEAKS page naming the hop's
     * service, or no gated page at all (fail toward warning). A recipe page that is not LEAKS does not carry it. A resolved path none of whose
     * hops runs the image, and none of whose hops names a service that runs it, is off it (the maintainer 2026-12-09, kit exposurescope 0.2.0
     * cases 5 and 6); only reached for a Path, so an ambiguous or unknown path still counts the page.
     */
    internal fun recipeCarries(image: String, hops: List<ChatPath.Hop>, audit: AuditIndex): Boolean {
        val runners = hops.filter { runs(it, image, audit) }
        if (runners.isEmpty()) return pathRuns(image, hops, audit)
        return runners.any { hop ->
            val page = audit.manifestAuditURL(hop.source.file, hop.source.fileSha256) ?: return@any true
            audit.verdictClass(page) == AuditVerdictClass.LEAKS && audit.exposure(page)?.services?.contains(hop.service) == true
        }
    }

    /**
     * An image page is on a resolved path when a hop runs the image, or a service a hop names off its command line runs it or might (an
     * unreadable named image keeps the page). Never widen this to "the node runs it".
     */
    internal fun pathRuns(image: String, hops: List<ChatPath.Hop>, audit: AuditIndex): Boolean =
        hops.any { runs(it, image, audit) } || hops.flatMap { it.named }.any { ref -> ref == null || audit.imageAuditURL(ref.image, "sha256:${ref.digest}") == image }

    private fun runs(hop: ChatPath.Hop, image: String, audit: AuditIndex): Boolean =
        hop.image?.let { audit.imageAuditURL(it.image, "sha256:${it.digest}") } == image

    /**
     * The first leaking page's sentence. Off a resolved path, never a page whose reach depends on the path (it counts, but may be about a
     * sibling service): the first that doesn't, else [AmbiguousPathCopy] (kit exposurescope quoteRule).
     */
    fun leaksQuote(urls: List<String>, chatPath: ChatPath.Result?, audit: AuditIndex): String? {
        val leaking = urls.filter { audit.verdictClass(it) == AuditVerdictClass.LEAKS }
        if (chatPath is ChatPath.Result.Path) return leaking.firstOrNull()?.let(audit::exposureSummary)
        val firm = leaking.firstOrNull { !pathScoped(audit.exposure(it)) } ?: return AmbiguousPathCopy.FINDING
        return audit.exposureSummary(firm)
    }

    /** A page an unresolved path never quotes (kit exposurescope quoteRule): a recipe page with services, or a recipe-scoped image page. */
    fun pathScoped(e: AuditIndex.Exposure?): Boolean {
        if (e == null) return false
        return (e.scopeKind == "recipe" && e.services != null) || (e.scopeKind == "image" && e.scopedBy == "recipe")
    }
}
