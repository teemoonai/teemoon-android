// Ported from nearai/inference-sdk go/types.go and go/compose_manager.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import java.util.Collections

/** One attestation report as the service returned it. Nothing in it is verified. */
public class AttestationReport @JvmOverloads constructor(
    public val vmConfig: String = "",
    public val composeManagerAttestation: ComposeManagerAttestation? = null,
    public val nonce: String = "",
    public val signer: SigningIdentity? = null,
    /** The dstack envelope, hex. Empty when the report carries a bare TDX quote. */
    public val dstackAttestation: String = "",
    public val intelQuote: String = "",
    public val eventLog: EventLog? = null,
    public val appCompose: String = "",
    public val reportedQuoteData: String = "",
    public val signingPublicKey: String = "",
    /** The NVIDIA evidence, exactly as received. */
    public val nvidiaPayload: String? = null,
    public val spkiFingerprint: String = "",
    public val modelName: String = "",
    public val keyMode: String = "",
    public val instanceId: String = "",
    /** The X-Wing key of an ML-DSA model report. ML-DSA keys sign and cannot encrypt. */
    public val encryptionPublicKey: String = "",
) {
    private fun parts() = listOf(
        vmConfig, composeManagerAttestation, nonce, signer, dstackAttestation, intelQuote, eventLog, appCompose, reportedQuoteData,
        signingPublicKey, nvidiaPayload, spkiFingerprint, modelName, keyMode, instanceId, encryptionPublicKey,
    )

    override fun equals(other: Any?): Boolean = other is AttestationReport && parts() == other.parts()
    override fun hashCode(): Int = parts().hashCode()
    override fun toString(): String = "AttestationReport(modelName=$modelName, dstack=${dstackAttestation.isNotEmpty()}, composeManager=${composeManagerAttestation != null})"
}

/** The Compose Manager's own evidence inside a model report. */
public class ComposeManagerAttestation @JvmOverloads constructor(
    actions: List<ComposeManagerAction>? = null,
    public val actionsHash: String = "",
    public val nonce: String = "",
    public val intelQuote: String = "",
    public val eventLog: EventLog? = null,
    public val reportedQuoteData: String = "",
) {
    public val actions: List<ComposeManagerAction>? = actions?.let { Collections.unmodifiableList(ArrayList(it)) }

    private fun parts() = listOf(actions, actionsHash, nonce, intelQuote, eventLog, reportedQuoteData)

    override fun equals(other: Any?): Boolean = other is ComposeManagerAttestation && parts() == other.parts()
    override fun hashCode(): Int = parts().hashCode()
    override fun toString(): String = "ComposeManagerAttestation(nonce=$nonce, quote=${intelQuote.isNotEmpty()})"
}

/** The lookup inputs for a TDX quote's Intel collateral. */
public class IntelCollateralParams private constructor(
    public val fmspc: String,
    public val ca: String,
) {
    override fun equals(other: Any?): Boolean = other is IntelCollateralParams && fmspc == other.fmspc && ca == other.ca
    override fun hashCode(): Int = 31 * fmspc.hashCode() + ca.hashCode()
    override fun toString(): String = "IntelCollateralParams(fmspc=$fmspc, ca=$ca)"

    internal companion object {
        @JvmSynthetic
        internal fun of(fmspc: String, ca: String) = IntelCollateralParams(fmspc, ca)
    }
}

/** The AMD KDS paths of a report's collateral. */
public class AmdSnpCollateralParams private constructor(
    public val crlPath: String,
    public val vcekPath: String?,
    public val chainPath: String?,
) {
    override fun equals(other: Any?): Boolean = other is AmdSnpCollateralParams && crlPath == other.crlPath && vcekPath == other.vcekPath && chainPath == other.chainPath
    override fun hashCode(): Int = listOf(crlPath, vcekPath, chainPath).hashCode()
    override fun toString(): String = "AmdSnpCollateralParams(crlPath=$crlPath, vcekPath=$vcekPath, chainPath=$chainPath)"

    internal companion object {
        @JvmSynthetic
        internal fun of(crlPath: String, vcekPath: String?, chainPath: String?) = AmdSnpCollateralParams(crlPath, vcekPath, chainPath)
    }
}

public sealed class CpuCollateralParams {
    public class Intel private constructor(public val params: IntelCollateralParams) : CpuCollateralParams() {
        override fun equals(other: Any?): Boolean = other is Intel && params == other.params
        override fun hashCode(): Int = params.hashCode()
        override fun toString(): String = "CpuCollateralParams.Intel($params)"

        internal companion object {
            @JvmSynthetic
            internal fun of(params: IntelCollateralParams) = Intel(params)
        }
    }

    public class Amd private constructor(public val params: AmdSnpCollateralParams) : CpuCollateralParams() {
        override fun equals(other: Any?): Boolean = other is Amd && params == other.params
        override fun hashCode(): Int = params.hashCode()
        override fun toString(): String = "CpuCollateralParams.Amd($params)"

        internal companion object {
            @JvmSynthetic
            internal fun of(params: AmdSnpCollateralParams) = Amd(params)
        }
    }
}

/** The lookup inputs for a model report and its Compose Manager quote. */
public class ModelCollateralParams private constructor(
    public val cpu: CpuCollateralParams,
    public val composeManager: IntelCollateralParams?,
) {
    override fun equals(other: Any?): Boolean = other is ModelCollateralParams && cpu == other.cpu && composeManager == other.composeManager
    override fun hashCode(): Int = 31 * cpu.hashCode() + composeManager.hashCode()
    override fun toString(): String = "ModelCollateralParams(cpu=$cpu, composeManager=$composeManager)"

    internal companion object {
        @JvmSynthetic
        internal fun of(cpu: CpuCollateralParams, composeManager: IntelCollateralParams?) = ModelCollateralParams(cpu, composeManager)
    }
}
