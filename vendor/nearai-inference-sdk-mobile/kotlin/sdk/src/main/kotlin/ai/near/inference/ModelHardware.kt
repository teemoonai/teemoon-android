// Ported from nearai/inference-sdk go/model_hardware.go and go/local_attestation.go
// (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.verifier.DcapVerifier
import ai.near.inference.verifier.HardwareClaims
import ai.near.inference.verifier.RuntimeMeasurements
import ai.near.inference.verifier.SnpReport
import ai.near.inference.verifier.SnpTdxVerifier
import ai.near.inference.verifier.TcbPolicy
import ai.near.inference.verifier.TcbStatus
import ai.near.inference.verifier.VerifierEngine
import ai.near.inference.verifier.VerifierException
import ai.near.inference.verifier.VerifierLimits

internal object ModelHardware {
    class MissingEmbeddedChain : Exception("missing embedded PCK certificate chain")

    class ExpectedTdx : Exception("expected TDX evidence")

    class Proof(val kind: String, val quote: String?, val snpReport: SnpReport?, val verifier: SnpTdxVerifier?)

    class Verified(val claims: HardwareClaims, val measurements: RuntimeMeasurements)

    fun engine(environment: SdkEnvironment): VerifierEngine =
        environment.verifierEngine ?: throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "verifierEngine")

    suspend fun prepare(model: AttestationReport, engine: VerifierEngine, limits: VerifierLimits): Proof {
        if (model.dstackAttestation.isEmpty()) return Proof("tdx", model.intelQuote, null, null)
        try {
            return VerifierCall.run {
                val verifier = SnpTdxVerifier(engine, limits)
                val prepared = verifier.prepare(model.dstackAttestation)
                Proof(prepared.kind, prepared.quote, prepared.snpReport, verifier)
            }
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
    }

    suspend fun intelParams(quoteHex: String, engine: VerifierEngine, limits: VerifierLimits): IntelCollateralParams {
        val raw = IntelCpuVerifier.unhex(quoteHex)
            ?: throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.InvalidInput("the quote is not hex"))
        val quote = try {
            VerifierCall.run { DcapVerifier(engine, limits).parseQuote(raw) }
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
        val fmspc = quote.fmspc
        val ca = quote.ca
        if (fmspc.isNullOrEmpty() || ca.isNullOrEmpty()) throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = MissingEmbeddedChain())
        return IntelCollateralParams.of(fmspc.lowercase(), ca)
    }

    suspend fun cpuParams(model: AttestationReport, engine: VerifierEngine, limits: VerifierLimits): CpuCollateralParams {
        val proof = prepare(model, engine, limits)
        if (proof.kind == "tdx") return CpuCollateralParams.Intel.of(intelParams(proof.quote ?: "", engine, limits))
        try {
            val report = proof.snpReport
            val verifier = proof.verifier
            if (report == null || verifier == null) throw VerifierException.InvalidOutput("prepare returned no SEV-SNP report")
            val paths = VerifierCall.run { verifier.snpCollateralPaths(report) }
            return CpuCollateralParams.Amd.of(AmdSnpCollateralParams.of(paths.crlPath, paths.vcekPath, paths.chainPath))
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
    }

    suspend fun params(model: AttestationReport, engine: VerifierEngine, limits: VerifierLimits): ModelCollateralParams {
        val cpu = cpuParams(model, engine, limits)
        val manager = model.composeManagerAttestation?.let { evidence -> intelParams(evidence.intelQuote, engine, limits) }
        return ModelCollateralParams.of(cpu, manager)
    }

    suspend fun intelQuote(model: AttestationReport, engine: VerifierEngine, limits: VerifierLimits): String {
        val proof = prepare(model, engine, limits)
        val quote = proof.quote
        if (proof.kind != "tdx" || quote == null) throw NearAIException(ErrorCode.INPUT_INVALID, cause = ExpectedTdx())
        return quote
    }

    suspend fun verify(
        model: AttestationReport, policy: TcbPolicy, tdx: suspend (String, TcbPolicy) -> HardwareClaims, snp: suspend (SnpReport, TcbPolicy) -> HardwareClaims,
        environment: SdkEnvironment,
    ): Verified {
        val engine = engine(environment)
        val limits = environment.verifierLimits
        val proof = prepare(model, engine, limits)
        val claims = if (proof.kind == "tdx") {
            tdx(proof.quote ?: "", policy)
        } else {
            val report = proof.snpReport
                ?: throw NearAIException.verifierFailure(VerifierFailure.INVALID_OUTPUT, VerifierException.InvalidOutput("prepare returned no SEV-SNP report"))
            if (TcbStatus.UP_TO_DATE !in policy.acceptedStatuses) {
                throw NearAIException.detail(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, "actual", TcbStatus.UP_TO_DATE.value)
            }
            snp(report, policy)
        }
        try {
            val measured = VerifierCall.run {
                val verifier = proof.verifier ?: SnpTdxVerifier(engine, limits)
                verifier.verifyDeployment(model.dstackAttestation, model.appCompose, claims)
            }
            return Verified(claims, measured)
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
    }
}
