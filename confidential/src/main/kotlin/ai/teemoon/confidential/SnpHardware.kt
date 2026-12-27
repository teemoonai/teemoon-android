// android leads (1.2.2, the maintainer's calls 2026-12-17): AMD's key server, and one answer per SNP report. iOS port pending (1.2.2).
//
// SWITCHED ON (the maintainer's call, 2026-12-17): the app may contact AMD's Key Distribution Service, kdsintf.amd.com, for a chip's
// certificate (VCEK), AMD's signing chain and the revocation list. The host is in ports.json behaviorLedger.networkDestinations.allowed.
// It plays the part Intel's PCS plays for a TDX quote. The requests carry no key and nothing of the user's: a chip id and firmware
// levels read from the report (`/vcek/v1/Turin/<chip>?…SPL=`), and two fixed paths (`/vcek/v1/Turin/cert_chain`, `/vcek/v1/Turin/crl`).
// AMD learns that this address asked about that chip. A model served from Intel TDX guests never causes a request to AMD.
//
// No answer from AMD and nothing valid kept: the report is not authenticated and the send is blocked. Never "send anyway".
//
// Reference, read and cross-checked, not a dependency: near.ai inference-sdk v0.5.0 rs/src/snp_collateral.rs.
//
// The report's signature, AMD's chain and the CRL are checked by near.ai's own verifier, `snp-tdx-verifier.wasm`, which pins ARK-Turin
// inside the module (#137, 2026-12-19). Since 2026-12-22 (docs/SDK_ADOPTION.md step 4) the download, the 429 rule and what is kept are
// near.ai's shared SDK's too ([NearSdkAmd] in NearSdk.kt); teemoon's own client for AMD is gone. This file is the answer and the seam.
package ai.teemoon.confidential

/** What teemoon could establish about one SNP report's signature. Only [Verified] authenticates the report's fields. */
sealed interface SnpAuth {
    /**
     * AMD's pinned root vouches for the chip key that signed the report: near.ai's verifier said so ([NearSdkAmd]), and its claims
     * are the report's own fields. [proof] carries those claims, bound to the attestation they came from, to verify_deployment.
     */
    data class Verified(val proof: SnpProof) : SnpAuth
    /** Evidence: the report, a certificate or the CRL failed a check. */
    data class Failed(val reason: String) : SnpAuth
    /**
     * AMD's key server didn't give the certificates or the CRL. Not evidence against the enclave, and not a pass: unlike a TDX
     * quote, an SNP report carries no certificate, so without AMD's answer NOTHING in it is authenticated. It blocks.
     */
    data class Unreachable(val reason: String) : SnpAuth
    /**
     * AMD's key server answered, but with HTTP 429 (it rate-limits the per-chip VCEK path) after one quiet retry that honoured its
     * Retry-After, or that path is on hold after it (#155; seen live on DeepSeek-V4.1-Flash-1214-abliterated, one of its two
     * Turin chips 429 while the other answered 200). Not "couldn't reach": AMD was reached and said "busy". Not evidence, not a pass:
     * nothing in the report was authenticated, so it blocks under its own line ([ListedEnclaveReason.AMD_BUSY]), never "send anyway".
     */
    data class Busy(val reason: String) : SnpAuth
    /**
     * near.ai's verifier could not run on this phone (#137 round 2): it could not load or did not link, its pin was refused, the call
     * was cancelled, ran out of time or memory, trapped, or broke the calling convention. Not evidence against the enclave, and not a
     * pass: nothing in the report was checked, so it blocks, said as a fault here. A stale AMD revocation list is not this
     * ([RevocationUnchecked]).
     */
    data class Fault(val reason: String, val engineUnavailable: Boolean = false) : SnpAuth
    /**
     * AMD's revocation list was outside its window even after it was fetched again (round 4, L5): revocation could not be checked. The
     * phone's clock may be wrong, or AMD may be serving a stale list; nothing says the enclave is bad, and nothing is a pass. It blocks,
     * under its own line ([ListedEnclaveReason.AMD_CRL_STALE]).
     */
    data class RevocationUnchecked(val reason: String) : SnpAuth
    /**
     * AMD's revocation list, or a VCEK or chain this phone fetched from AMD, could not be used: it did not parse, it failed a check
     * of its own (security review of #137, 2026-12-19; [NearSdkAmd.refused]), or AMD's answer was over
     * the SDK's 1 MiB (round 4 of the security review of #155). What AMD served, not the enclave: nothing
     * in the report was checked, so it blocks, under its own line ([ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE]). Nothing is kept.
     */
    data class CollateralUnusable(val reason: String) : SnpAuth
}

/** Asks about one SNP report. The seam the fetch and the tests share. `nowSecs` is for a test's stand-in: near.ai's SDK verifies at the phone's clock. */
fun interface SnpHardwareCheck {
    suspend fun check(evidence: SnpEvidence, nowSecs: Long): SnpAuth
}
