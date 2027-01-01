// Ported from nearai/inference-sdk go/types.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import java.time.Instant
import java.util.Collections

/** What `verify` authenticated and requests for the model use until the attestation TTL ends. */
public class AttestationVerificationResult private constructor(
    public val gateway: VerifiedAttestation,
    models: List<VerifiedAttestation>,
    public val verifiedAt: Instant,
) {
    public val models: List<VerifiedAttestation> = Collections.unmodifiableList(ArrayList(models))

    override fun toString(): String = "AttestationVerificationResult(models=${models.size}, verifiedAt=$verifiedAt)"

    internal companion object {
        @JvmSynthetic
        internal fun of(gateway: VerifiedAttestation, models: List<VerifiedAttestation>, verifiedAt: Instant) =
            AttestationVerificationResult(gateway, models, verifiedAt)
    }
}

/** A receipt checked against the exact wire bytes and the signer selected for the request. */
public class VerifiedCompletionResult private constructor(
    public val id: String,
    @get:JvmName("getSignatureKind") public val signatureKind: SignatureKind,
    public val signature: CompletionSignature,
    /** The report whose signer signed the receipt. */
    public val attestation: VerifiedAttestation,
    attestations: List<VerifiedAttestation>,
) {
    /** Every matching verified model deployment, for `provider_tee` receipts only. */
    public val attestations: List<VerifiedAttestation> = Collections.unmodifiableList(ArrayList(attestations))

    override fun toString(): String = "VerifiedCompletionResult(id=$id, signatureKind=$signatureKind)"

    internal companion object {
        @JvmSynthetic
        internal fun of(
            id: String, signatureKind: SignatureKind, signature: CompletionSignature, attestation: VerifiedAttestation,
            attestations: List<VerifiedAttestation>,
        ) = VerifiedCompletionResult(id, signatureKind, signature, attestation, attestations)
    }
}
