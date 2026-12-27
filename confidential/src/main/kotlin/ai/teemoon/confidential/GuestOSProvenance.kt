// ports: teemoon/Confidential/GuestOSProvenance.swift (iOS v1.3.0)
package ai.teemoon.confidential

/**
 * Maps a model node's measured guest-OS hash (`os_image_hash`) to the exact
 * published release it was proven to come from: near.ai's `private-ml-sdk`, or dstack's own.
 *
 * Unlike container images — whose digest→commit provenance the app resolves
 * live via GitHub build attestations — the guest OS has no such attestation:
 * `os_image_hash` is a boot measurement, not an OCI digest. The only way to
 * tie it to source is the reproduce-and-match check: download a release, read
 * the `digest.txt` it ships (which IS the `os_image_hash`), and compare.
 *
 * So this is a **small, verified, fail-closed** table: an entry exists only
 * for a hash whose match to a published release was actually confirmed. An
 * unknown hash yields no source link (never a looks-like-proof link to an
 * unpinned repo). When near.ai ships a new guest image, the row shows the new
 * hash with no source link until someone re-runs the match and adds it here.
 */
object GuestOSProvenance {
    enum class Maker { NEAR_AI, DSTACK }

    /** A published release a measured `os_image_hash` maps to. */
    data class Source(
        /** Whose release it is: the row names it, so never near.ai for an image dstack published. */
        val maker: Maker,
        /** Release tag, e.g. `v0.5.5`. */
        val tag: String,
        /** Full git revision the release was built from (`metadata.json` `git_revision` / `reproduce.sh` checkout). */
        val commit: String,
        /** The release page — carries the prebuilt image (whose `digest.txt` equals this hash), `reproduce.sh`, and the commit reference. */
        val releaseURL: String,
    )

    /**
     * Verified `os_image_hash` (bare sha256 hex) → published release.
     *
     * Each entry was confirmed by downloading the release's prod image and
     * matching its `digest.txt` to this exact hash (2026-07-20). Add a row
     * only after actually running that match — never by assumption.
     */
    val bySHA: Map<String, Source> = mapOf(
        // GLM-5.1 fleet model node, live 2026-07-20.
        "9b69bb1698bacbb6985409a2c272bcb892e09cdcea63d5399c6768b67d3ff677" to
            Source(Maker.NEAR_AI, tag = "v0.5.5",
                commit = "25c25025c556ab2f797eeda3bab433f38a8ffb7a",
                releaseURL = "https://github.com/nearai/private-ml-sdk/releases/tag/v0.5.5"),
        // The four below, matched 2026-12-24 (the iPhone's table): release asset <name>.tar.gz, digest.txt and sha256(sha256sum.txt), and every file in it that
        // sha256sum.txt lists. dstack's own releases, not near.ai's; the commit is metadata.json's.
        // dstack-nvidia-0.5.15: GLM-5.3-Flash and most other Intel model nodes, live 2026-12-22.
        "3bb7d262416f47db06855d7b7cf7d380538747206014b3c0adcddfef9b7c4ef2" to
            Source(Maker.DSTACK, tag = "v0.5.15",
                commit = "ee82bd6a4fb5a33cb0cfe52df54b31d665f0488a",
                releaseURL = "https://github.com/Dstack-TEE/meta-dstack/releases/tag/v0.5.15"),
        // dstack-nvidia-0.5.12: some Intel model nodes, live 2026-12-22.
        "91fd5d69ccee3e5ea4f2aeb8c9b632c4358c4ecfc29ba1aa6fb1e402af209829" to
            Source(Maker.DSTACK, tag = "v0.5.12",
                commit = "7f7b2762d4353943eb2c004d89025977794d7d24",
                releaseURL = "https://github.com/Dstack-TEE/meta-dstack/releases/tag/v0.5.12"),
        // dstack-0.5.15: gateways, live 2026-12-22.
        "4597735f1a38ad8ec9f781356b88737fc052062deb7c9aaa4be89bf1b35643ca" to
            Source(Maker.DSTACK, tag = "v0.5.15",
                commit = "ee82bd6a4fb5a33cb0cfe52df54b31d665f0488a",
                releaseURL = "https://github.com/Dstack-TEE/meta-dstack/releases/tag/v0.5.15"),
        // dstack-0.5.12: gateways, live 2026-11-24.
        "8db40cb23008d6213668b5816702d100b37b859a8a5bfd18d938ae3a1b3715bd" to
            Source(Maker.DSTACK, tag = "v0.5.12",
                commit = "7f7b2762d4353943eb2c004d89025977794d7d24",
                releaseURL = "https://github.com/Dstack-TEE/meta-dstack/releases/tag/v0.5.12"),
        // DeepSeek-V4.1-Flash-1214's AMD SEV-SNP guests, live 2026-12-17. A dstack release, not a
        // private-ml-sdk one: Dstack-TEE/dstack tag os-v0.6.8, asset dstack-0.6.8.tar.gz. Matched 2026-12-17 by downloading it: its digest.txt is
        // this hash, which is sha256 of its sha256sum.txt, which lists the measurement.snp.cbor (5ad722b5…e0d4) the captured guests' launch
        // digest recomputes from (SnpLaunch). On SNP the hash is bound to the hardware only through that recomputation.
        "c85866a6d545383b7dfd3d8b87196b441a6db420074e7d63ba67bf1b8025785b" to
            Source(Maker.DSTACK, tag = "os-v0.6.8",
                commit = "5c93a28b3ee73f0da5c74686d4d80425afcf78bf",
                releaseURL = "https://github.com/Dstack-TEE/dstack/releases/tag/os-v0.6.8"),
    )

    /**
     * The row's recorded release. [measured] false (an AMD entry whose launch measurement AMD's root has not verified) names none: the hash is then only what the
     * report says about itself.
     */
    fun source(osImageHash: String, measured: Boolean): Source? = if (measured) source(osImageHash) else null

    /** The verified source for a measured guest-OS hash, or null (fail-closed). Accepts a bare hex or a `sha256:`-prefixed value, case-insensitively. */
    fun source(osImageHash: String): Source? =
        bySHA[osImageHash.replace("sha256:", "", ignoreCase = true).trim().lowercase()]
}

/** The guest-OS row's name and sentence. Its maker is named only where the hash matches that maker's release. */
object GuestOSCopy {
    const val NEAR_AI_NAME = "nearai/private-ml-sdk"

    fun name(source: GuestOSProvenance.Source?): String = when (source?.maker) {
        GuestOSProvenance.Maker.NEAR_AI -> NEAR_AI_NAME
        GuestOSProvenance.Maker.DSTACK -> GuestOSDraftCopy.DSTACK_NAME
        null -> GuestOSDraftCopy.UNMATCHED_NAME
    }

    /**
     * [recomputed]: AMD's chip measured the launch and it was recomputed for this image. Never for an Intel enclave: teemoon doesn't compare its boot registers
     * (MRTD, RTMR0-2) with a published build, so there the hash is the guest's own word.
     */
    fun note(source: GuestOSProvenance.Source?, recomputed: Boolean): String = when (source?.maker) {
        GuestOSProvenance.Maker.NEAR_AI -> if (recomputed) GuestOSDraftCopy.NEAR_AI_RECOMPUTED else GuestOSDraftCopy.NEAR_AI_NOTE
        GuestOSProvenance.Maker.DSTACK -> if (recomputed) GuestOSDraftCopy.DSTACK_RECOMPUTED else GuestOSDraftCopy.DSTACK_NOTE
        null -> if (recomputed) GuestOSDraftCopy.UNMATCHED_RECOMPUTED else GuestOSDraftCopy.UNMATCHED_NOTE
    }
}

/** Draft wording, not yet signed off by the maintainer (2026-12-24). The iPhone shows the same lines. */
object GuestOSDraftCopy {
    /** DRAFT. */
    const val DSTACK_NAME = "dstack guest os"
    /** DRAFT. */
    const val DSTACK_NOTE = "the guest image this enclave reports (kernel + rootfs) has the same hash as dstack's published release."
    /** DRAFT. No release matches: nobody is named as its maker. */
    const val UNMATCHED_NAME = "guest os"
    /** DRAFT. */
    const val UNMATCHED_NOTE = "the guest image (kernel + rootfs) this enclave reports it booted."
    /** DRAFT. The caution under a row no release matches. */
    const val UNMATCHED_CAUTION = "teemoon hasn’t matched this guest OS build to a published release — it may be newer than this app’s records, or a build outside the public releases. it can’t confirm this is a known-good image."
    /** DRAFT. */
    const val NEAR_AI_NOTE = "the guest image this enclave reports (kernel + rootfs) has the same hash as near.ai's private-ml-sdk release."
    /** DRAFT. */
    const val NEAR_AI_RECOMPUTED = "the guest image (kernel + rootfs) this enclave booted: near.ai’s private-ml-sdk release. AMD’s chip measured the launch, and the measurement was recomputed for this image."
    /** DRAFT. */
    const val DSTACK_RECOMPUTED = "the guest image (kernel + rootfs) this enclave booted: dstack’s published release. AMD’s chip measured the launch, and the measurement was recomputed for this image."
    /** DRAFT. */
    const val UNMATCHED_RECOMPUTED = "the guest image (kernel + rootfs) this enclave booted. AMD’s chip measured the launch, and the measurement was recomputed for this image."
    /** DRAFT. Beside a release that matches. */
    const val RECORDED_MATCH = "recorded match, not a live check: teemoon doesn't check this again each session. anyone can compare the hash with the release's digest.txt."
    /** DRAFT. Why the guest os sees a message. */
    const val SEES_MEMORY = "the kernel manages all container memory, so it can see your plaintext. that's why the enclave must report which image it runs."
}

/**
 * What the lock page says about the code an enclave runs. The hardware proof carries the compose file's fingerprint; on Intel hardware what runs from that file depends
 * on the guest system being the one it reports. DRAFT wording (2026-12-24); the iPhone shows the same lines.
 */
object RunningCodeDraftCopy {
    /** DRAFT. */
    const val BINDING = "the hardware proof includes `mr_config`, a fingerprint of this enclave's compose file, which names the images below. what really runs depends on the guest system being the one it reports."
    /** DRAFT. Beside a start script. */
    const val BINDING_WITH_SCRIPT = "the hardware proof includes `mr_config`, a fingerprint of this enclave's compose file and its start script. what really runs depends on the guest system being the one it reports."
    /** DRAFT. Only when AMD's root verified the report: the launch measurement was recomputed for the guest image, and the report commits to the file. */
    const val BINDING_AMD = "AMD's hardware report covers the guest system this enclave booted and a fingerprint of its compose file, which names the images below. the operator can't boot another guest system or another file without changing that report."
    /** DRAFT. */
    fun caption(model: String): String = "this enclave reports $model's pinned, published build."
    /** DRAFT. */
    fun claimTitle(model: String): String = "the enclave reports the published $model"
    /** DRAFT. */
    const val CLAIM = "its setup file names the pinned, published build, and the hardware proof carries that file's fingerprint. what runs from it depends on the guest system being the one it reports."
    /** DRAFT. */
    const val CLAIM_WITH_SCRIPT = "its setup file names pinned, published builds for the listed programs, and the hardware proof carries that file's fingerprint. what runs from it depends on the guest system being the one it reports."
    /** DRAFT. */
    fun checking(model: String): String = "checking for the published $model"
    /** DRAFT. */
    const val MODEL_PROOF = "proves the AI model runs inside sealed hardware, and shows which code that machine reports."
    /** DRAFT. The copied report. */
    const val MANIFEST_COMMITTED = "The hardware proof commits to exactly this manifest"
    /** DRAFT. */
    const val MANIFEST_DIFFERS = "Manifest does not match the hardware proof"
    /** DRAFT. */
    fun recipeTitle(model: String): String = "it names the pinned, published $model build"
    /** DRAFT. */
    const val RECIPE_DETAIL = "the version is pinned to an immutable release, and teemoon checked the file's hash."
}
