// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.2.0; ModelNodeAudit.onPath's wholeHost, 1.1.1 audit A5); (iOS v1.2.0; ModelNodeAudit.onPath)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.2.0; ModelNodeAudit.onPath's recipe-scoped image page and recipeCarries, iOS, kit exposurescope 0.1.0)
package ai.teemoon.confidential

/** The model node's audit pages, narrowed to the services this chat's requests pass through (audit 2026-11-06). */
object ModelNodeAuditPath {
    /**
     * The pages that judge this chat (chat_path): add the pages of every revision and image on the path, and drop a
     * recipe LEAKS page whose services the path never touches. Ambiguous: every running revision's page counts, so a leak
     * anywhere on the CVM counts. A page without `services` always counts.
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
                        audit.verdictClass(url) != AuditVerdictClass.LEAKS || e == null -> true
                        e.scopeKind == "recipe" && e.services != null -> e.services.any { it in path }
                        e.scopeKind == "image" && e.scopedBy == "recipe" -> recipeCarries(url, chatPath.hops, audit)
                        else -> true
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
     * service, or no gated page at all (fail toward warning). A recipe page that is not LEAKS does not carry it. Never drop the page when
     * no hop runs the image: it came in through the enclave's own image rows.
     */
    internal fun recipeCarries(image: String, hops: List<ChatPath.Hop>, audit: AuditIndex): Boolean {
        val runners = hops.filter { hop -> hop.image?.let { audit.imageAuditURL(it.image, "sha256:${it.digest}") } == image }
        if (runners.isEmpty()) return true
        return runners.any { hop ->
            val page = audit.manifestAuditURL(hop.source.file, hop.source.fileSha256) ?: return@any true
            audit.verdictClass(page) == AuditVerdictClass.LEAKS && audit.exposure(page)?.services?.contains(hop.service) == true
        }
    }
}
