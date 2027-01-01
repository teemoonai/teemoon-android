// Ported from nearai/inference-sdk go/verification.go, go/model_hardware.go and
// go/compose_manager.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.Secp256k1
import ai.near.inference.json.Utf8
import ai.near.inference.receipts.ResponseSignature
import ai.near.inference.verifier.HardwareClaims
import ai.near.inference.verifier.RuntimeMeasurements
import ai.near.inference.verifier.SnpReport
import ai.near.inference.verifier.SnpTdxVerifier
import ai.near.inference.verifier.TcbPolicy
import ai.near.inference.verifier.TcbStatus
import ai.near.inference.verifier.TdxBootMeasurements
import ai.near.inference.verifier.VerifierException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Collections
import kotlin.time.Duration

/** Inspects read-only evidence and throws to reject it. */
public fun interface DeploymentVerifier {
    public suspend fun verify(deployment: MeasuredDeployment)
}

internal class AuthenticatedQuote private constructor(
    val tcbStatus: String,
    val advisoryIds: List<String>,
    val reportData: ByteArray,
    val mrConfigId: ByteArray,
    val rtmr3: ByteArray,
    val bootMeasurements: TdxBootMeasurements?,
) {
    companion object {
        @JvmSynthetic
        // Hidden from Java too: only the verifier may make one.
        fun of(
            tcbStatus: String, advisoryIds: List<String>, reportData: ByteArray, mrConfigId: ByteArray, rtmr3: ByteArray, bootMeasurements: TdxBootMeasurements?,
        ) = AuthenticatedQuote(tcbStatus, advisoryIds, reportData, mrConfigId, rtmr3, bootMeasurements)

        @JvmSynthetic
        fun of(claims: HardwareClaims): AuthenticatedQuote {
            fun invalid() = NearAIException(ErrorCode.QUOTE_INVALID_RESULT)
            val reportData = Hex.decode(claims.reportData)?.takeIf { it.size == 64 } ?: throw invalid()
            var mrConfigId = ByteArray(0)
            var rtmr3 = ByteArray(0)
            if (claims.kind == "tdx") {
                mrConfigId = claims.mrConfigId?.let(Hex::decode)?.takeIf { it.size == 48 } ?: throw invalid()
                rtmr3 = claims.rtmr3?.let(Hex::decode)?.takeIf { it.size == 48 } ?: throw invalid()
            }
            return AuthenticatedQuote(claims.tcbStatus.value, claims.advisoryIds, reportData, mrConfigId, rtmr3, claims.bootMeasurements)
        }
    }
}

internal class FixedIntelQuote private constructor(
    private val tcbStatus: String,
    private val advisoryIds: List<String>,
    private val debugEnabled: Boolean,
    private val reportData: ByteArray,
    private val mrConfigId: ByteArray,
    private val rtmr3: ByteArray,
) {
    @get:JvmSynthetic @set:JvmSynthetic
    var bootMeasurements: TdxBootMeasurements? = null

    @JvmSynthetic
    fun accepted(policy: TcbPolicy): AuthenticatedQuote {
        if (reportData.size != 64 || mrConfigId.size != 48 || rtmr3.size != 48) throw NearAIException(ErrorCode.QUOTE_INVALID_RESULT)
        if (TcbStatus(tcbStatus) !in TcbPolicy.KNOWN_STATUSES) throw NearAIException(ErrorCode.QUOTE_INVALID_RESULT)
        if (debugEnabled) throw NearAIException(ErrorCode.POLICY_DEBUG_ENABLED)
        if (TcbStatus(tcbStatus) !in policy.acceptedStatuses) throw NearAIException.detail(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, "actual", tcbStatus)
        return AuthenticatedQuote.of(tcbStatus, advisoryIds, reportData, mrConfigId, rtmr3, bootMeasurements)
    }

    companion object {
        @JvmSynthetic
        // Hidden from Java too: only the verifier may make one.
        fun of(tcbStatus: String, advisoryIds: List<String>, debugEnabled: Boolean, reportData: ByteArray, mrConfigId: ByteArray, rtmr3: ByteArray) =
            FixedIntelQuote(tcbStatus, advisoryIds, debugEnabled, reportData, mrConfigId, rtmr3)
    }
}

internal class VerifiedEnvelope private constructor(val quote: AuthenticatedQuote, val measurements: RuntimeMeasurements) {
    companion object {
        @JvmSynthetic
        // Hidden from Java too: only the verifier may make one.
        fun of(quote: AuthenticatedQuote, measurements: RuntimeMeasurements) = VerifiedEnvelope(quote, measurements)
    }
}

/** Verifies attestation reports against what the client observed. */
public class AttestationVerifier private constructor(
    private val environment: SdkEnvironment,
    pccsUrl: String?,
    kdsUrl: String?,
    nrasUrl: String?,
    jwksUrl: String?,
    nvidiaClockLeeway: Duration,
    private val fixedIntel: (suspend (String) -> FixedIntelQuote)?,
    private val fixedEnvelope: (suspend (AttestationReport, TcbPolicy) -> VerifiedEnvelope)?,
) {
    @JvmOverloads
    public constructor(
        environment: SdkEnvironment = SdkEnvironment.default,
        nvidiaClockLeeway: Duration = Duration.ZERO,
    ) : this(environment, null, null, null, null, nvidiaClockLeeway, null, null)

    private val intel = IntelCpuVerifier.default(pccsUrl, environment)
    private val amd = AmdCpuVerifier.default(kdsUrl, environment)
    private val nvidia = NvidiaGpuVerifier.default(nrasUrl, jwksUrl, environment, nvidiaClockLeeway)

    private fun requireEngine() {
        if (fixedIntel == null && fixedEnvelope == null) ModelHardware.engine(environment)
    }

    /** Verifies the quote, nonce, deployment measurements and, when advertised, the observed TLS key. */
    @JvmOverloads
    public suspend fun verifyGatewayAttestation(
        attestation: AttestationReport,
        binding: ClientBinding,
        acceptedTcbStatuses: List<TcbStatus> = DEFAULT_ACCEPTED_TCB_STATUSES,
        collateral: IntelTdxCollateral? = null,
        cpu: CpuVerifiers = CpuVerifiers(),
        deploymentVerifier: DeploymentVerifier? = null,
    ): VerifiedAttestation {
        requireEngine()
        if (binding.keyMode != null || attestation.keyMode.isNotEmpty()) throw NearAIException(ErrorCode.INPUT_INVALID)
        val policy = TcbPolicy(acceptedTcbStatuses)
        val sources = if (collateral == null) {
            verifierSources(gateway = true, cpu, GpuVerifiers())
        } else {
            Sources(
                tdx = { quote, tcb -> LocalCollateral.tdx(quote, collateral, tcb, environment, ModelHardware.engine(environment)) },
                snp = { _, _ -> throw LocalCollateral.invalid("expected Intel TDX collateral") },
                gpu = { _, _ -> throw LocalCollateral.invalid("missing GPU collateral") },
                managerTdx = null, managerNeedsReport = false, conflict = !cpu.isEmpty,
            )
        }
        val signing = attestation.signer?.signingAlgorithm
        if (signing?.isPostQuantum == true) {
            if (binding.signingAlgorithm != null && binding.signingAlgorithm != signing) throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
            if (attestation.reportedQuoteData.isEmpty()) throw NearAIException(ErrorCode.BINDING_REPORT_DATA_MISMATCH)
        }
        val verified = verify(attestation, binding, gateway = true, ephemeralModel = null, policy, requireGpuEvidence = false, sources, deploymentVerifier)
        // An ML-DSA quote covers whether there is a TLS key, so a key seen on the connection has to be in the report.
        val unreported = signing?.isPostQuantum == true && !binding.spkiFingerprint.isNullOrEmpty()
        if ((attestation.spkiFingerprint.isNotEmpty() || unreported) && !Hex.same(attestation.spkiFingerprint, binding.spkiFingerprint ?: "")) {
            throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
        }
        return verified
    }

    public suspend fun verifyGatewayAttestation(
        attestation: AttestationReport,
        binding: ClientBinding,
        acceptedTcbStatuses: List<TcbStatus>,
        collateral: IntelTdxCollateral?,
        deploymentVerifier: DeploymentVerifier?,
    ): VerifiedAttestation = verifyGatewayAttestation(attestation, binding, acceptedTcbStatuses, collateral, CpuVerifiers(), deploymentVerifier)

    /** Verifies one model report's CPU and GPU evidence, nonce, signer, deployment and Compose Manager. */
    @JvmOverloads
    public suspend fun verifyModelAttestation(
        attestation: AttestationReport,
        binding: ClientBinding,
        acceptedTcbStatuses: List<TcbStatus> = DEFAULT_ACCEPTED_TCB_STATUSES,
        requireGpuEvidence: Boolean = false,
        collateral: ModelCollateral? = null,
        cpu: CpuVerifiers = CpuVerifiers(),
        gpu: GpuVerifiers = GpuVerifiers(),
        deploymentVerifier: DeploymentVerifier? = null,
    ): VerifiedAttestation = verifyModel(attestation, binding, acceptedTcbStatuses, requireGpuEvidence, collateral, cpu, gpu, deploymentVerifier)

    public suspend fun verifyModelAttestation(
        attestation: AttestationReport,
        binding: ClientBinding,
        acceptedTcbStatuses: List<TcbStatus>,
        requireGpuEvidence: Boolean,
        collateral: ModelCollateral?,
        deploymentVerifier: DeploymentVerifier?,
    ): VerifiedAttestation = verifyModelAttestation(attestation, binding, acceptedTcbStatuses, requireGpuEvidence, collateral, CpuVerifiers(), GpuVerifiers(), deploymentVerifier)

    private suspend fun verifyModel(
        attestation: AttestationReport, binding: ClientBinding, acceptedTcbStatuses: List<TcbStatus>, requireGpuEvidence: Boolean,
        collateral: ModelCollateral?, cpu: CpuVerifiers, gpu: GpuVerifiers, deploymentVerifier: DeploymentVerifier?,
    ): VerifiedAttestation {
        requireEngine()
        if (attestation.spkiFingerprint.isNotEmpty()) throw NearAIException(ErrorCode.INPUT_INVALID)
        val policy = TcbPolicy(acceptedTcbStatuses)
        val sources = modelSources(collateral, cpu, gpu)
        var ephemeralModel: String? = null
        if (binding.keyMode == E2eeKeyMode.EPHEMERAL) {
            val algorithm = binding.signingAlgorithm ?: SigningAlgorithm.ED25519
            val model = binding.modelName ?: ""
            if (attestation.keyMode != E2eeKeyMode.EPHEMERAL.wireName || attestation.modelName != model || model.isEmpty() ||
                attestation.signer?.signingAlgorithm != algorithm || attestation.signingPublicKey.isEmpty()
            ) {
                throw NearAIException(ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH)
            }
            ephemeralModel = model
        } else if (attestation.keyMode.isNotEmpty() || binding.signingAlgorithm?.isPostQuantum == true ||
            attestation.signer?.signingAlgorithm?.isPostQuantum == true
        ) {
            throw NearAIException(ErrorCode.INPUT_INVALID)
        }
        return verify(attestation, binding, gateway = false, ephemeralModel, policy, requireGpuEvidence, sources, deploymentVerifier)
    }

    private fun modelSources(collateral: ModelCollateral?, cpu: CpuVerifiers, gpu: GpuVerifiers): Sources {
        if (collateral == null) return verifierSources(gateway = false, cpu, gpu)
        val manager = collateral.composeManager
        return Sources(
            tdx = { quote, tcb ->
                val intel = (collateral.cpu as? CpuCollateral.Intel)?.collateral ?: throw LocalCollateral.invalid("expected Intel TDX collateral")
                LocalCollateral.tdx(quote, intel, tcb, environment, ModelHardware.engine(environment))
            },
            snp = { report, tcb ->
                val amd = (collateral.cpu as? CpuCollateral.Amd)?.collateral ?: throw LocalCollateral.invalid("invalid AMD SNP collateral")
                LocalCollateral.snp(report, amd, tcb, environment, ModelHardware.engine(environment))
            },
            gpu = { payload, nonce -> LocalCollateral.gpu(payload, nonce, collateral.gpu, environment) },
            managerTdx = manager?.let { given -> { quote, tcb -> LocalCollateral.tdx(quote, given, tcb, environment, ModelHardware.engine(environment)) } },
            managerNeedsReport = manager != null,
            conflict = !cpu.isEmpty || gpu.nvidia != null,
        )
    }

    public suspend fun intelCollateralParams(quoteHex: String): IntelCollateralParams =
        ModelHardware.intelParams(quoteHex, ModelHardware.engine(environment), environment.verifierLimits)

    public suspend fun modelCpuCollateralParams(model: AttestationReport): CpuCollateralParams =
        ModelHardware.cpuParams(model, ModelHardware.engine(environment), environment.verifierLimits)

    public suspend fun modelCollateralParams(model: AttestationReport): ModelCollateralParams =
        ModelHardware.params(model, ModelHardware.engine(environment), environment.verifierLimits)

    public suspend fun modelIntelQuote(model: AttestationReport): String =
        ModelHardware.intelQuote(model, ModelHardware.engine(environment), environment.verifierLimits)

    private class Sources(
        val tdx: suspend (String, TcbPolicy) -> HardwareClaims,
        val snp: suspend (SnpReport, TcbPolicy) -> HardwareClaims,
        // Hold the verdict to the client's nonce, never to one read from the payload.
        val gpu: suspend (payload: String, nonce: String) -> Unit,
        val managerTdx: (suspend (String, TcbPolicy) -> HardwareClaims)?,
        val managerNeedsReport: Boolean,
        val conflict: Boolean = false,
        // A caller's callback runs only after every earlier check has passed.
        val gpuIsTheCallers: Boolean = false,
    )

    private fun verifierSources(gateway: Boolean, cpu: CpuVerifiers, gpu: GpuVerifiers): Sources {
        val intel = cpu.intel ?: this.intel
        val amd = cpu.amd ?: this.amd
        val nvidia = gpu.nvidia ?: this.nvidia
        val tdx: suspend (String, TcbPolicy) -> HardwareClaims = { quote, policy -> attestedTdx(quote, policy, intel) }
        return Sources(
            tdx = tdx, snp = { report, policy -> attestedSnp(report, policy, amd) }, gpu = { payload, nonce -> VerifierCallback.gpu(nvidia, payload, nonce) },
            managerTdx = if (gateway) null else tdx, managerNeedsReport = false, gpuIsTheCallers = nvidia.own == null,
        )
    }

    @JvmSynthetic
    internal suspend fun attestedTdx(quoteHex: String, policy: TcbPolicy, verifier: IntelCpuVerifier = intel): HardwareClaims =
        VerifierCallback.intel(verifier, quoteHex).accepted(policy)

    @JvmSynthetic
    internal suspend fun attestedSnp(report: SnpReport, policy: TcbPolicy, verifier: AmdCpuVerifier = amd): HardwareClaims =
        VerifierCallback.amd(verifier, report).accepted(policy)

    private suspend fun verifyQuote(quoteHex: String, policy: TcbPolicy, tdx: suspend (String, TcbPolicy) -> HardwareClaims): AuthenticatedQuote {
        val seam = fixedIntel ?: return AuthenticatedQuote.of(tdx(quoteHex, policy))
        val fixed = try {
            seam(quoteHex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NearAIException) {
            throw e
        } catch (e: Exception) {
            throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = e)
        }
        return fixed.accepted(policy)
    }

    private suspend fun verifyEnvelope(model: AttestationReport, policy: TcbPolicy, sources: Sources): VerifiedEnvelope {
        fixedEnvelope?.let { return it(model, policy) }
        val verified = ModelHardware.verify(
            model, policy, tdx = sources.tdx, snp = sources.snp, environment)
        return VerifiedEnvelope.of(AuthenticatedQuote.of(verified.claims), verified.measurements)
    }

    private suspend fun verifyComposeManager(
        evidence: ComposeManagerAttestation, appCompose: String, modelBoot: TdxBootMeasurements?, modelEvents: RuntimeMeasurements, nonce: String, verifiedQuote: suspend () -> AuthenticatedQuote,
    ): VerifiedComposeManagerAttestation {
        if (!Hex.same(evidence.nonce, nonce)) throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)
        val quote = verifiedQuote()
        val nonceBytes = AttestationDecoding.hexSize(nonce, 32)
        if (nonceBytes == null || !quote.reportData.copyOfRange(32, 64).contentEquals(nonceBytes)) throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)
        checkReportDataClaim(evidence.reportedQuoteData, quote.reportData)
        val actions = evidence.actions ?: emptyList()
        fun mismatch() = NearAIException(ErrorCode.BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH)
        val digest = Bytes.sha256(ComposeManagerAction.canonical(actions) ?: throw mismatch())
        val advertised = AttestationDecoding.hexSize(evidence.actionsHash, 32)
        if (advertised == null || !advertised.contentEquals(digest) || !quote.reportData.copyOfRange(0, 32).contentEquals(digest)) throw mismatch()
        val events = verifyDstackDeployment(appCompose, evidence.eventLog, quote)
        if (modelEvents.snpLaunchMeasurement.isNullOrEmpty() && !(sameBootRegisters(modelBoot, quote.bootMeasurements) && sameBootEvents(modelEvents, events))) {
            throw NearAIException(ErrorCode.BINDING_COMPOSE_MANAGER_BOOT_MISMATCH)
        }
        return VerifiedComposeManagerAttestation.of(actions, TcbStatus(quote.tcbStatus), quote.advisoryIds, events.absentAsNull())
    }

    private suspend fun verify(
        a: AttestationReport, b: ClientBinding, gateway: Boolean, ephemeralModel: String?, policy: TcbPolicy, requireGpuEvidence: Boolean, sources: Sources,
        deploymentVerifier: DeploymentVerifier?,
    ): VerifiedAttestation {
        val nonce = AttestationDecoding.hexSize(b.nonce, 32) ?: throw NearAIException(ErrorCode.INPUT_INVALID)
        if (!Hex.same(a.nonce, b.nonce)) throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)
        val identity = a.signer ?: throw NearAIException(ErrorCode.INPUT_INVALID)
        val signing = AttestationDecoding.signingBytes(identity.signingAlgorithm.wireName, identity.signingAddress) ?: throw NearAIException(ErrorCode.INPUT_INVALID)
        val algorithm = signing.algorithm
        val signer = signing.address
        if (sources.conflict) throw LocalCollateral.invalid("collateral conflicts with custom CPU or GPU verification")
        if (sources.managerNeedsReport && a.composeManagerAttestation == null) throw LocalCollateral.invalid("missing Compose Manager report")
        return coroutineScope { verifyStarted(a, b, gateway, ephemeralModel, policy, requireGpuEvidence, sources, deploymentVerifier, nonce, identity, algorithm, signer) }
    }

    private fun <T> CoroutineScope.lookup(work: suspend () -> T): Deferred<Result<T>> = async {
        try {
            Result.success(work())
        } catch (e: Throwable) {
            // Kept, not thrown: a failure is judged at its step.
            Result.failure(e)
        }
    }

    private suspend fun CoroutineScope.verifyStarted(
        a: AttestationReport, b: ClientBinding, gateway: Boolean, ephemeralModel: String?, policy: TcbPolicy, requireGpuEvidence: Boolean, sources: Sources,
        deploymentVerifier: DeploymentVerifier?, nonce: ByteArray, identity: SigningIdentity, algorithm: SigningAlgorithm, signer: ByteArray,
    ): VerifiedAttestation {
        // Independent lookups start together. Their results are judged in order below.
        val managerTdx = sources.managerTdx
        val evidence = a.composeManagerAttestation
        val managerQuote: Deferred<Result<AuthenticatedQuote>>? =
            if (managerTdx != null && evidence != null && Hex.same(evidence.nonce, b.nonce)) lookup { verifyQuote(evidence.intelQuote, policy, managerTdx) } else null
        val gpuPayload = if (gateway) null else a.nvidiaPayload
        val gpuNonce = gpuPayload?.let { NvidiaGpuVerifier.nonce(it.toByteArray(Charsets.UTF_8)) }
        val gpuVerdict: Deferred<Result<Unit>>? =
            if (!sources.gpuIsTheCallers && gpuPayload != null && gpuNonce != null && Hex.same(gpuNonce, b.nonce)) {
                lookup { sources.gpu(gpuPayload, b.nonce) }
            } else {
                null
            }
        try {
            return verifyJudged(a, b, gateway, ephemeralModel, policy, requireGpuEvidence, sources, deploymentVerifier, nonce, identity, algorithm, signer, managerQuote, gpuNonce, gpuVerdict)
        } finally {
            managerQuote?.cancel()
            gpuVerdict?.cancel()
        }
    }

    private suspend fun verifyJudged(
        a: AttestationReport, b: ClientBinding, gateway: Boolean, ephemeralModel: String?, policy: TcbPolicy, requireGpuEvidence: Boolean, sources: Sources,
        deploymentVerifier: DeploymentVerifier?, nonce: ByteArray, identity: SigningIdentity, algorithm: SigningAlgorithm, signer: ByteArray,
        managerQuote: Deferred<Result<AuthenticatedQuote>>?, gpuNonce: String?, gpuVerdict: Deferred<Result<Unit>>?,
    ): VerifiedAttestation {
        val envelope = !gateway && a.dstackAttestation.isNotEmpty()
        val quote: AuthenticatedQuote
        var measured: RuntimeMeasurements? = null
        if (envelope) {
            val verified = verifyEnvelope(a, policy, sources)
            quote = verified.quote
            measured = verified.measurements
            if (quote.reportData.size != 64) throw NearAIException(ErrorCode.QUOTE_INVALID_RESULT)
        } else {
            quote = verifyQuote(a.intelQuote, policy, sources.tdx)
        }
        val postQuantum = algorithm.isPostQuantum
        if (!postQuantum && !quote.reportData.copyOfRange(32, 64).contentEquals(nonce)) throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)
        checkReportDataClaim(a.reportedQuoteData, quote.reportData)

        var bound = signer.copyOf(32)
        var publicKey: ByteArray? = null
        var modelKeyId: String? = null
        if (postQuantum) {
            if (gateway) {
                publicKey = postQuantumGatewayKey(a, algorithm, signer, nonce, quote.reportData)
            } else {
                publicKey = attestedPublicKey(a, algorithm, signer)
                modelKeyId = postQuantumModelKeyId(a, algorithm, publicKey, ephemeralModel, nonce, quote.reportData)
            }
        } else if (ephemeralModel != null) {
            val key = attestedPublicKey(a, algorithm, signer)
            publicKey = key
            bound = EphemeralModelKey.binding(key, ephemeralModel, algorithm)
        } else if (a.spkiFingerprint.isNotEmpty()) {
            val fingerprint = AttestationDecoding.hexSize(a.spkiFingerprint, 32) ?: throw NearAIException(ErrorCode.INPUT_INVALID)
            bound = Bytes.sha256(signer, fingerprint)
        }
        if (!postQuantum && !quote.reportData.copyOfRange(0, 32).contentEquals(bound)) throw NearAIException(ErrorCode.BINDING_REPORT_DATA_MISMATCH)

        val events = measured ?: verifyDstackDeployment(a.appCompose, a.eventLog, quote)

        var manager: VerifiedComposeManagerAttestation? = null
        val evidence = a.composeManagerAttestation
        if (sources.managerTdx != null && evidence != null) {
            manager = verifyComposeManager(evidence, a.appCompose, quote.bootMeasurements, events, b.nonce) {
                (managerQuote ?: throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)).await().getOrThrow()
            }
        }
        val deployment = MeasuredDeployment.of(manager, a.appCompose, events.absentAsNull())

        var provenance = DeploymentProvenance.NOT_CHECKED
        if (deploymentVerifier != null) {
            try {
                deploymentVerifier.verify(deployment)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw NearAIException(ErrorCode.PROVENANCE_VERIFICATION_FAILED, cause = e)
            }
            provenance = DeploymentProvenance.VERIFIED
        }

        var gpuEvidence: GpuEvidence? = null
        if (!gateway) {
            if (a.nvidiaPayload != null) {
                if (gpuNonce == null || !Hex.same(gpuNonce, b.nonce)) throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)
                if (sources.gpuIsTheCallers) {
                    sources.gpu(a.nvidiaPayload, b.nonce)
                } else {
                    // Report earlier failures first, whichever lookup ended first.
                    (gpuVerdict ?: throw NearAIException(ErrorCode.BINDING_NONCE_MISMATCH)).await().getOrThrow()
                }
                gpuEvidence = GpuEvidence.VERIFIED
            } else if (requireGpuEvidence) {
                throw NearAIException(ErrorCode.POLICY_GPU_EVIDENCE_REQUIRED)
            } else {
                gpuEvidence = GpuEvidence.NOT_PROVIDED
            }
            if (a.signingPublicKey.isNotEmpty() && publicKey == null) publicKey = attestedPublicKey(a, algorithm, signer)
        }
        currentCoroutineContext().ensureActive()
        return VerifiedAttestation.verified(
            bootMeasurements = quote.bootMeasurements, report = a, signer = identity, tcbStatus = TcbStatus(quote.tcbStatus),
            advisoryIds = quote.advisoryIds, deployment = deployment, deploymentProvenance = provenance, gpuEvidence = gpuEvidence,
            signingPublicKey = publicKey?.let(Hex::encode), spkiFingerprint = a.spkiFingerprint.ifEmpty { null }, modelName = a.modelName,
            instanceId = a.instanceId, isGateway = gateway, modelKeyId = modelKeyId,
        )
    }

    override fun toString(): String = "AttestationVerifier"

    public companion object {
        @JvmField
        public val DEFAULT_ACCEPTED_TCB_STATUSES: List<TcbStatus> =
            Collections.unmodifiableList(listOf(TcbStatus.UP_TO_DATE, TcbStatus.OUT_OF_DATE, TcbStatus.TD_RELAUNCH_ADVISED))

        @JvmSynthetic
        // Hidden from Java too: an app must not replace the hardware verifiers.
        internal fun withFixed(
            environment: SdkEnvironment,
            pccsUrl: String? = null,
            kdsUrl: String? = null,
            nrasUrl: String? = null,
            jwksUrl: String? = null,
            fixedIntel: (suspend (String) -> FixedIntelQuote)? = null,
            fixedEnvelope: (suspend (AttestationReport, TcbPolicy) -> VerifiedEnvelope)? = null,
        ) = AttestationVerifier(environment, pccsUrl, kdsUrl, nrasUrl, jwksUrl, Duration.ZERO, fixedIntel, fixedEnvelope)

        private fun checkReportDataClaim(claimed: String, authenticated: ByteArray) {
            if (claimed.isEmpty()) return
            val bytes = AttestationDecoding.hexSize(claimed, 64)
            if (bytes == null || !bytes.contentEquals(authenticated)) throw NearAIException(ErrorCode.BINDING_REPORT_DATA_MISMATCH)
        }

        private fun verifyDstackDeployment(appCompose: String, log: EventLog?, quote: AuthenticatedQuote): RuntimeMeasurements {
            if (!measuresCompose(quote.mrConfigId, appCompose)) throw NearAIException(ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH)
            return EventLog.replay(log, quote.rtmr3, Bytes.sha256(Utf8.encode(appCompose)))
        }

        @JvmSynthetic
        internal fun sameBootRegisters(model: TdxBootMeasurements?, manager: TdxBootMeasurements?): Boolean {
            fun registers(b: TdxBootMeasurements?) = if (b == null) List(4) { "" } else listOf(b.mrTd, b.rtmr0, b.rtmr1, b.rtmr2)
            val left = registers(model)
            val right = registers(manager)
            if (left.all { it.isEmpty() } && right.all { it.isEmpty() }) return true
            return left.zip(right).all { (l, r) -> Hex.decode(l)?.size == 48 && Hex.same(l, r) }
        }

        @JvmSynthetic
        internal fun sameBootEvents(model: RuntimeMeasurements, manager: RuntimeMeasurements): Boolean =
            sameBootValue(model.osImageHash, manager.osImageHash) && sameBootValue(model.appId, manager.appId) && sameBootValue(model.mrKms, manager.mrKms)

        private fun sameBootValue(a: String?, b: String?): Boolean {
            if (a == null || b == null) return a == b
            return Hex.foldAscii(Hex.withoutPrefix(a)) == Hex.foldAscii(Hex.withoutPrefix(b))
        }

        private fun measuresCompose(mrConfigId: ByteArray, appCompose: String): Boolean =
            mrConfigId.size >= 33 && mrConfigId[0].toInt() == 1 && mrConfigId.copyOfRange(1, 33).contentEquals(Bytes.sha256(Utf8.encode(appCompose)))

        private fun postQuantumGatewayKey(
            a: AttestationReport, algorithm: SigningAlgorithm, signer: ByteArray, nonce: ByteArray, reportData: ByteArray,
        ): ByteArray {
            fun mismatch() = NearAIException(ErrorCode.BINDING_REPORT_DATA_MISMATCH)
            val spki = if (a.spkiFingerprint.isEmpty()) null else AttestationDecoding.hexSize(a.spkiFingerprint, 32) ?: throw NearAIException(ErrorCode.INPUT_INVALID)
            val key = Hex.decode(a.signingPublicKey) ?: throw mismatch()
            if (key.size != algorithm.mlDsa?.publicKeySize || !Bytes.sha512(key).contentEquals(signer)) throw mismatch()
            if (!PostQuantumBinding.gatewayReportData(algorithm, key, spki, nonce).contentEquals(reportData)) throw mismatch()
            return key
        }

        private fun postQuantumModelKeyId(
            a: AttestationReport, algorithm: SigningAlgorithm, signing: ByteArray, model: String?, nonce: ByteArray, reportData: ByteArray,
        ): String {
            val encryption = Hex.decode(a.encryptionPublicKey)
            val pin = if (model == null || encryption == null) null else PostQuantumBinding.modelPin(algorithm, model, encryption, signing, nonce, reportData)
            return Hex.encode(pin ?: throw NearAIException(ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH))
        }

        private fun attestedPublicKey(attestation: AttestationReport, algorithm: SigningAlgorithm, signer: ByteArray): ByteArray {
            fun mismatch() = NearAIException(ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH)
            var key = Hex.decode(attestation.signingPublicKey) ?: throw mismatch()
            when (algorithm) {
                SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 ->
                    if (key.size != algorithm.mlDsa?.publicKeySize || !Bytes.sha512(key).contentEquals(signer)) throw mismatch()
                SigningAlgorithm.ED25519 -> if (!key.contentEquals(signer)) throw mismatch()
                SigningAlgorithm.ECDSA -> {
                    if (key.size == 64) key = byteArrayOf(4) + key
                    val parsed = Secp256k1.parsePublicKey(key)
                    if (parsed == null || key.size != 65 || !ResponseSignature.ethereumAddress(parsed).contentEquals(signer)) throw mismatch()
                    key = key.copyOfRange(1, 65)
                }
            }
            return key
        }
    }
}
