// ports: teemoon/Confidential/ProvenanceService.swift (iOS v1.3.0; ModelLayerVerification and the nested
//        ImageRef / Failure / ManifestProvenance value types only, hoisted to top level; the service
//        that fetches GitHub attestations is ProvenanceService.kt)
package ai.teemoon.confidential

/** The compose-files repo the engine layer is built from (ProvenanceService.modelComposeRepo). */
const val MODEL_COMPOSE_REPO = "nearai/cvm-compose-files"

/**
 * Outcome of fetching + hash-checking the model-layer (inner) compose against
 * the action log's pinned `file_sha256`. The three cases are deliberately
 * distinct: a tamper ([HashMismatch]) must fail loud, a transient network
 * failure ([FetchFailed]) must not.
 */
sealed interface ModelLayerFetch {
    /** Hash matched — carries the verified YAML text. */
    data class Verified(val yaml: String) : ModelLayerFetch
    /** The fetched file's hash does NOT match the pinned value: an adversarial integrity break. */
    data class HashMismatch(val expected: String, val got: String) : ModelLayerFetch
    /** Could not fetch (network/HTTP error) — transient, not evidence of tamper. */
    data object FetchFailed : ModelLayerFetch
    /**
     * The file is over [ProvenanceService.COMPOSE_FILE_MAX_BYTES] and was not read (backlog #108 round 4, kit sendgate 0.9.11 `recipe:
     * tooLarge`; Android audit round 3, L6). The source was reached and the state is permanent, so it is not [FetchFailed] ("transient");
     * nothing was hashed, so it is never a mismatch. The policy of couldn't-check: it allows, and it never ends a known mismatch.
     */
    data object TooLarge : ModelLayerFetch
}

/**
 * The display-level verdict of the model-layer hash check, stored on the
 * session and read by the attestation summary (without the YAML payload).
 */
enum class ModelLayerVerification {
    /** Recipe hash matched the action-log pin, verified on this device. */
    VERIFIED,
    /** Recipe hash did NOT match — the running config is unverified. Fail-closed. */
    HASH_MISMATCH,
    /** Could not reach the source to check — transient, advisory only. */
    FETCH_FAILED,
    /** The recipe file is over 512 KB and was not read: can't be checked on this device. Advisory, like [FETCH_FAILED], but not transient (round 4). */
    TOO_LARGE,
}

/** One image reference and its digest, parsed from a compose manifest. */
data class ImageRef(
    /** e.g. "nearaidev/cloud-api" */
    val image: String,
    /** hex sha256, no prefix */
    val digest: String,
    /**
     * The GitHub repository the image's Sigstore certificate names as its
     * build source (e.g. "https://github.com/nearai/private-ml-sdk").
     * Populated by verification; null before/without it.
     */
    val sourceRepo: String? = null,
    /** The git ref the attested build ran on (e.g. "refs/tags/v0.5.1"). */
    val sourceRef: String? = null,
    /** The exact source commit the attested build resolved. */
    val sourceCommit: String? = null,
    /** Which attested machines run this image ("gateway" / "model"). */
    val hosts: List<String> = emptyList(),
    /**
     * Those of [hosts] ("" for a manifest without one) whose Compose file doesn't name it, only the manifest around it: a start script can start it. Nothing said of the
     * Compose file is said of it.
     */
    val scriptOnly: Set<String> = emptySet(),
    /** Its proof was checked with keys that were not Sigstore's newest ([ImageProvenance.Verified.usedOlderKeys]). */
    val usedOlderKeys: Boolean = false,
) {
    /** No Compose file names it. */
    val isScriptOnly: Boolean get() = scriptOnly.isNotEmpty() && scriptOnly.containsAll(hosts)
}

/** One image that failed provenance, with why. */
data class ProvenanceFailure(val ref: ImageRef, val reason: ImageProvenance) {
    /** The entry stands for a whole Compose file, not for an image: it has no digest ([ComposeFile]). */
    val isUnreadFile: Boolean get() = (reason as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.ComposeFileUnread
}

/**
 * The provenance outcome for a whole manifest.
 *
 * Only near.ai-built images (`nearaidev/…` / `nearai/…`) are held to the
 * provenance requirement — that is the check's claim. Third-party sidecars in
 * the compose (e.g. `datadog/agent`, `alpine`) have no near.ai attestation to
 * verify; they are digest-pinned by the attested manifest itself (which code
 * identity binds to MRCONFIGID), so they are reported distinctly rather than
 * counted as failures. near.ai's own verifier makes the same distinction.
 */
sealed interface ManifestProvenance {
    /** Every near.ai image digest verified against a pinned workflow. */
    data class AllVerified(val verified: List<ImageRef>, val thirdParty: List<ImageRef>) : ManifestProvenance
    /** At least one near.ai image is unverified (fail-closed). */
    data class Incomplete(val verified: List<ImageRef>, val failures: List<ProvenanceFailure>, val thirdParty: List<ImageRef>) : ManifestProvenance

    val isFullyVerified: Boolean get() = this is AllVerified

    /**
     * True when the only thing standing between this result and [AllVerified]
     * is transient fetch trouble (rate limits, network) — no image produced
     * actual negative evidence. Callers should treat such a result as
     * still-pending rather than degraded: fail-closed on evidence, in-flight
     * on no evidence.
     */
    val isInconclusive: Boolean
        get() {
            val failures = (this as? Incomplete)?.failures?.takeIf { it.isNotEmpty() } ?: return false
            return failures.all { (it.reason as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.FetchTransient }
        }

    /**
     * True when all that stands in the way is a Compose file teemoon doesn't read (with fetch trouble beside it or not): no image gave any
     * evidence against itself, so this is "couldn't check", never a failure. One image that did fail keeps it one.
     */
    val isOnlyUnread: Boolean
        get() = (this as? Incomplete)?.failures.orEmpty().let { all ->
            all.any { it.isUnreadFile } && all.all { it.isUnreadFile || (it.reason as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.FetchTransient } }

    /**
     * True when every failure is a definitive unpublished attestation (clean
     * GitHub 404). Not a bad signature, wrong identity, or digest mismatch —
     * and not an empty failure list. The send gate must not treat this as an
     * encryption failure; the chip must not say verified.
     */
    val isUnpublishedOnly: Boolean
        get() {
            val failures = (this as? Incomplete)?.failures?.takeIf { it.isNotEmpty() } ?: return false
            return failures.all { (it.reason as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.FetchFailed }
        }
}
