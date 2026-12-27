// Ported from nearai/inference-sdk go/types.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex

public enum class SigningAlgorithm(public val wireName: String) {
    ED25519("ed25519"),
    ECDSA("ecdsa"),
    ;

    public companion object {
        @JvmStatic
        public fun fromWireName(wireName: String): SigningAlgorithm? = entries.firstOrNull { it.wireName == wireName }
    }
}

/** An algorithm with an Ed25519 public key or an Ethereum address, hex. */
public class SigningIdentity(public val signingAlgorithm: SigningAlgorithm, public val signingAddress: String) {
    override fun equals(other: Any?): Boolean =
        other is SigningIdentity && signingAlgorithm == other.signingAlgorithm && signingAddress == other.signingAddress
    override fun hashCode(): Int = 31 * signingAlgorithm.hashCode() + signingAddress.hashCode()
    override fun toString(): String = "SigningIdentity(${signingAlgorithm.wireName}, $signingAddress)"
}

@JvmInline
public value class SignatureKind(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val GATEWAY: SignatureKind = SignatureKind("gateway")

        public val PROVIDER_TEE: SignatureKind = SignatureKind("provider_tee")
    }
}

/** A receipt as the service returned it, unverified. */
public class CompletionSignature(
    @get:JvmName("getKind") public val kind: SignatureKind,
    public val signedText: String,
    /** Hex: 64 bytes for Ed25519, 65 for ECDSA. */
    public val signature: String,
    public val signer: SigningIdentity,
) {
    public fun modelAttestations(attestations: List<VerifiedAttestation>): List<VerifiedAttestation> {
        if (kind != SignatureKind.PROVIDER_TEE) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        val matches = attestations.filter { it.signer.signingAlgorithm == signer.signingAlgorithm && Hex.same(it.signer.signingAddress, signer.signingAddress) }
        if (matches.isEmpty()) throw NearAIException.detail(ErrorCode.API_MODEL_ATTESTATION_NOT_FOUND, "matches", 0)
        return matches
    }

    public companion object {
        @JvmStatic
        public fun of(kind: String, signedText: String, signature: String, signer: SigningIdentity): CompletionSignature =
            CompletionSignature(SignatureKind(kind), signedText, signature, signer)
    }
}

/** An OHTTP key configuration and the gateway's signature over it, unverified. */
public class OhttpAttestation(
    public val signingAlgorithm: SigningAlgorithm?,
    public val signingKey: String,
    public val keyConfig: String,
    public val signature: String,
)
