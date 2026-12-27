// Ported from nearai/inference-sdk go/types.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.receipts.ResponseSignature
import ai.teemoon.nearai.verifier.RuntimeMeasurements
import ai.teemoon.nearai.verifier.TcbStatus
import ai.teemoon.nearai.verifier.TdxBootMeasurements
import java.util.Collections

/** What the client itself knows about a fetch. Reports are verified against it. */
public class ClientBinding @JvmOverloads constructor(
    public val nonce: String,
    /** SHA-256 of the SubjectPublicKeyInfo observed on the connection, hex. */
    public val spkiFingerprint: String? = null,
    public val modelName: String? = null,
    public val keyMode: E2eeKeyMode? = null,
    public val signingAlgorithm: SigningAlgorithm? = null,
) {
    private fun parts() = listOf(nonce, spkiFingerprint, modelName, keyMode, signingAlgorithm)

    override fun equals(other: Any?): Boolean = other is ClientBinding && parts() == other.parts()
    override fun hashCode(): Int = parts().hashCode()
    override fun toString(): String = "ClientBinding(nonce=$nonce, spkiFingerprint=$spkiFingerprint, modelName=$modelName, keyMode=$keyMode, signingAlgorithm=$signingAlgorithm)"
}

public class FetchedGatewayAttestation private constructor(
    public val attestation: AttestationReport,
    public val clientBinding: ClientBinding,
    public val ohttpAttestation: OhttpAttestation?,
) {
    override fun toString(): String = "FetchedGatewayAttestation($attestation, $clientBinding)"

    internal companion object {
        @JvmSynthetic
        internal fun of(attestation: AttestationReport, clientBinding: ClientBinding, ohttpAttestation: OhttpAttestation?) =
            FetchedGatewayAttestation(attestation, clientBinding, ohttpAttestation)
    }
}

public class FetchedModelAttestations private constructor(
    attestations: List<AttestationReport>,
    public val clientBinding: ClientBinding,
) {
    public val attestations: List<AttestationReport> = Collections.unmodifiableList(ArrayList(attestations))

    override fun toString(): String = "FetchedModelAttestations(${attestations.size} reports, $clientBinding)"

    internal companion object {
        @JvmSynthetic
        internal fun of(attestations: List<AttestationReport>, clientBinding: ClientBinding) = FetchedModelAttestations(attestations, clientBinding)
    }
}

public class ModelMetadata private constructor(
    public val modelId: String,
    public val providerType: String,
    public val attestationSupported: Boolean,
) {
    /** Whether NEAR model reports are expected for this entry. */
    public val supportsNearModelAttestation: Boolean get() = providerType == "vllm" && attestationSupported

    override fun equals(other: Any?): Boolean =
        other is ModelMetadata && modelId == other.modelId && providerType == other.providerType && attestationSupported == other.attestationSupported
    override fun hashCode(): Int = listOf(modelId, providerType, attestationSupported).hashCode()
    override fun toString(): String = "ModelMetadata(modelId=$modelId, providerType=$providerType, attestationSupported=$attestationSupported)"

    internal companion object {
        @JvmSynthetic
        internal fun of(modelId: String, providerType: String, attestationSupported: Boolean) = ModelMetadata(modelId, providerType, attestationSupported)
    }
}

@JvmInline
public value class DeploymentProvenance(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val NOT_CHECKED: DeploymentProvenance = DeploymentProvenance("not_checked")

        public val VERIFIED: DeploymentProvenance = DeploymentProvenance("verified")
    }
}

@JvmInline
public value class GpuEvidence(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val NOT_PROVIDED: GpuEvidence = GpuEvidence("not_provided")

        public val VERIFIED: GpuEvidence = GpuEvidence("verified")
    }
}

@JvmInline
public value class ComposeManagerEvidence(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val NOT_PROVIDED: ComposeManagerEvidence = ComposeManagerEvidence("not_provided")

        public val NOT_CHECKED: ComposeManagerEvidence = ComposeManagerEvidence("not_checked")

        public val VERIFIED: ComposeManagerEvidence = ComposeManagerEvidence("verified")
    }
}

/** What a verified report says is running. */
public class MeasuredDeployment private constructor(
    public val composeManager: VerifiedComposeManagerAttestation?,
    @get:JvmName("getComposeManagerEvidence") public val composeManagerEvidence: ComposeManagerEvidence,
    /** The app-compose document that the hardware evidence measures. */
    public val appCompose: String,
    public val runtimeMeasurements: RuntimeMeasurements,
) {
    override fun equals(other: Any?): Boolean =
        other is MeasuredDeployment && composeManager == other.composeManager && composeManagerEvidence == other.composeManagerEvidence &&
            appCompose == other.appCompose && runtimeMeasurements == other.runtimeMeasurements
    override fun hashCode(): Int = listOf(composeManager, composeManagerEvidence, appCompose, runtimeMeasurements).hashCode()
    override fun toString(): String = "MeasuredDeployment(composeManager=$composeManagerEvidence, runtimeMeasurements=$runtimeMeasurements)"

    internal companion object {
        @JvmSynthetic
        internal fun of(
            composeManager: VerifiedComposeManagerAttestation?, composeManagerEvidence: ComposeManagerEvidence, appCompose: String, runtimeMeasurements: RuntimeMeasurements,
        ) = MeasuredDeployment(composeManager, composeManagerEvidence, appCompose, runtimeMeasurements)
    }
}

/** A report that passed every check. Only `AttestationVerifier` makes one. */
public class VerifiedAttestation private constructor(
    public val bootMeasurements: TdxBootMeasurements?,
    /** The original report, for reading only. */
    public val report: AttestationReport,
    public val signer: SigningIdentity,
    @get:JvmName("getTcbStatus") public val tcbStatus: TcbStatus,
    advisoryIds: List<String>,
    public val deployment: MeasuredDeployment,
    @get:JvmName("getDeploymentProvenance") public val deploymentProvenance: DeploymentProvenance,
    @get:JvmName("getGpuEvidence") public val gpuEvidence: GpuEvidence?,
    /** The attested key that E2EE encrypts to. */
    public val signingPublicKey: String?,
    /** The TLS key a gateway report binds, also seen on the connection. */
    public val spkiFingerprint: String?,
    public val modelName: String,
    public val instanceId: String,
    @get:JvmSynthetic internal val isGateway: Boolean,
) {
    public val advisoryIds: List<String> = Collections.unmodifiableList(ArrayList(advisoryIds))

    /** Checks a `provider_tee` receipt against the wire bytes and this attestation's signer. */
    public fun verifyModelResponse(request: ByteArray, response: ByteArray, signature: CompletionSignature) {
        ResponseSignature.verifyModelResponse(request, response, signature, this)
    }

    /** Checks a `gateway` receipt against the wire bytes and this attestation's signer. */
    public fun verifyGatewayResponse(request: ByteArray, response: ByteArray, signature: CompletionSignature) {
        ResponseSignature.verifyGatewayResponse(request, response, signature, this)
    }

    public fun verifyModelResponseDigests(model: String, requestSha256: ByteArray, responseSha256: ByteArray, signature: CompletionSignature) {
        ResponseSignature.verifyModelResponseDigests(model, requestSha256, responseSha256, signature, this)
    }

    public fun verifyGatewayResponseDigests(requestSha256: ByteArray, responseSha256: ByteArray, signature: CompletionSignature) {
        ResponseSignature.verifyGatewayResponseDigests(requestSha256, responseSha256, signature, this)
    }

    /** Returns the OHTTP key configuration once the attested signer's signature is checked. */
    public fun verifyOhttpKeyConfig(attestation: OhttpAttestation): VerifiedOhttpKeyConfig =
        VerifiedOhttpKeyConfig.of(OhttpKeyConfig.verify(attestation, signer))

    public fun e2eeModelKey(): E2eeModelKey {
        val key = signingPublicKey
        if (key.isNullOrEmpty()) throw NearAIException(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED)
        return E2eeModelKey.of(signer.signingAlgorithm, key)
    }

    override fun toString(): String = "VerifiedAttestation(signer=$signer, modelName=$modelName, tcbStatus=$tcbStatus)"

    internal companion object {
        @JvmSynthetic
        internal fun verified(
            bootMeasurements: TdxBootMeasurements?, report: AttestationReport, signer: SigningIdentity, tcbStatus: TcbStatus, advisoryIds: List<String>,
            deployment: MeasuredDeployment, deploymentProvenance: DeploymentProvenance, gpuEvidence: GpuEvidence?, signingPublicKey: String?,
            spkiFingerprint: String?, modelName: String, instanceId: String, isGateway: Boolean,
        ) = VerifiedAttestation(
            bootMeasurements, report, signer, tcbStatus, advisoryIds, deployment, deploymentProvenance, gpuEvidence, signingPublicKey,
            spkiFingerprint, modelName, instanceId, isGateway,
        )
    }
}

/** An OHTTP key configuration signed by a verified gateway. */
public class VerifiedOhttpKeyConfig private constructor(bytes: ByteArray) {
    private val config = bytes.copyOf()

    public val bytes: ByteArray get() = config.copyOf()

    override fun toString(): String = "VerifiedOhttpKeyConfig(${config.size} bytes)"

    internal companion object {
        @JvmSynthetic
        internal fun of(bytes: ByteArray) = VerifiedOhttpKeyConfig(bytes)
    }
}
