// Ported from nearai/inference-sdk go/errors.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.RejectionCode
import ai.teemoon.nearai.verifier.VerifierException
import java.util.concurrent.CancellationException

/** A structured API or verification failure. `code` is the contract. */
public class NearAIException(
    @get:JvmName("getCode") public val code: ErrorCode,
    details: Map<String, Any?> = emptyMap(),
    public val isRetryable: Boolean = false,
    cause: Throwable? = null,
) : Exception("nearai: $code", cause) {
    public val details: Map<String, Any?> = java.util.Collections.unmodifiableMap(LinkedHashMap(details))

    public val family: Family get() = if (code.value.startsWith("api.")) Family.API else Family.VERIFICATION

    public enum class Family { API, VERIFICATION }

    /** Set when the verifier could not run. The evidence was then not judged. */
    public val verifierFailure: VerifierFailure? get() = (details[VERIFIER_DETAIL_KEY] as? String)?.let(VerifierFailure::fromCode)

    /** The verifier's name for a refusal, when it has one. */
    public val rejectionCode: RejectionCode? get() = (details[REJECTION_CODE_DETAIL_KEY] as? String)?.let { code -> RejectionCode.entries.firstOrNull { it.code == code } }

    public val engineUnavailableReason: EngineUnavailableReason? get() =
        if (code != ErrorCode.VERIFIER_ENGINE_UNAVAILABLE) null else (details["reason"] as? String)?.let { reason -> EngineUnavailableReason.entries.firstOrNull { it.code == reason } }

    override fun toString(): String = "NearAIException(code=$code, details=$details, isRetryable=$isRetryable)"

    public companion object {
        @JvmStatic
        @JvmName("detail")
        public fun detail(code: ErrorCode, key: String, value: Any?): NearAIException = NearAIException(code, mapOf(key to value))

        @JvmStatic
        @JvmOverloads
        public fun of(code: String, details: Map<String, Any?> = emptyMap(), isRetryable: Boolean = false, cause: Throwable? = null): NearAIException =
            NearAIException(ErrorCode(code), details, isRetryable, cause)

        @JvmStatic
        @JvmOverloads
        public fun engineUnavailable(reason: EngineUnavailableReason, cause: Throwable? = null): NearAIException =
            NearAIException(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, mapOf("reason" to reason.code), isRetryable = false, cause = cause)

        @JvmStatic
        public fun engineUnavailable(failure: VerifierException.EngineUnavailable): NearAIException {
            val details = LinkedHashMap<String, Any?>()
            details["reason"] = failure.reason.code
            failure.detailCode?.let { details["detail"] = it.code }
            failure.minWebViewMajor?.let { details["minWebViewMajor"] = it }
            failure.webViewMajor?.let { details["webViewMajor"] = it }
            return NearAIException(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, details, isRetryable = false, cause = failure)
        }

        @JvmStatic
        @JvmOverloads
        public fun verifierFailure(case: VerifierFailure, cause: Throwable? = null): NearAIException =
            NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, mapOf(VERIFIER_DETAIL_KEY to case.code), isRetryable = false, cause = cause)

        public const val VERIFIER_DETAIL_KEY: String = "verifier"

        public const val REJECTION_CODE_DETAIL_KEY: String = "rejectionCode"

        @JvmSynthetic
        internal fun verifier(failure: VerifierException): Throwable = when (failure) {
            is VerifierException.Cancelled -> CancellationException("verifier call cancelled").apply { initCause(failure) }
            is VerifierException.Check -> NearAIException(ErrorCode(failure.code), failure.details, cause = failure)
            is VerifierException.Rejected -> NearAIException(
                ErrorCode.QUOTE_VERIFICATION_FAILED,
                failure.code?.let { mapOf(REJECTION_CODE_DETAIL_KEY to it.code) } ?: emptyMap(),
                cause = failure,
            )
            is VerifierException.InvalidInput -> NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = failure)
            is VerifierException.EngineUnavailable -> engineUnavailable(failure)
            is VerifierException.DeadlineExceeded -> verifierFailure(VerifierFailure.DEADLINE_EXCEEDED, failure)
            is VerifierException.MemoryLimitExceeded -> verifierFailure(VerifierFailure.MEMORY_LIMIT_EXCEEDED, failure)
            is VerifierException.Trap -> verifierFailure(VerifierFailure.TRAP, failure)
            is VerifierException.InvalidOutput -> verifierFailure(VerifierFailure.INVALID_OUTPUT, failure)
            is VerifierException.ModuleHashMismatch -> verifierFailure(VerifierFailure.MODULE_HASH_MISMATCH, failure)
            is VerifierException.UnexpectedImports -> verifierFailure(VerifierFailure.UNAVAILABLE, failure)
            is VerifierException.Unavailable -> verifierFailure(VerifierFailure.UNAVAILABLE, failure)
            is VerifierException.InputTooLarge -> verifierFailure(VerifierFailure.INPUT_TOO_LARGE, failure)
            is VerifierException.OutputTooLarge -> verifierFailure(VerifierFailure.OUTPUT_TOO_LARGE, failure)
            is VerifierException.CalledOnMainThread -> verifierFailure(VerifierFailure.CALLED_ON_MAIN_THREAD, failure)
        }

        @JvmSynthetic
        internal fun isRefusal(failure: VerifierException): Boolean =
            failure is VerifierException.Rejected || failure is VerifierException.Check || failure is VerifierException.InvalidInput

        @JvmSynthetic
        internal fun fromVerifierCall(error: Throwable): Throwable = when (error) {
            is VerifierException -> verifier(error)
            is NearAIException, is CancellationException -> error
            is InterruptedException -> CancellationException("verifier call interrupted").apply { initCause(error) }
            else -> verifierFailure(VerifierFailure.UNAVAILABLE, error)
        }
    }
}

/** Why the verifier reached no verdict. */
public enum class VerifierFailure(
    public val code: String,
) {
    DEADLINE_EXCEEDED("deadline_exceeded"),
    MEMORY_LIMIT_EXCEEDED("memory_limit_exceeded"),
    TRAP("trap"),
    INVALID_OUTPUT("invalid_output"),

    UNAVAILABLE("unavailable"),
    MODULE_HASH_MISMATCH("module_hash_mismatch"),
    INPUT_TOO_LARGE("input_too_large"),
    OUTPUT_TOO_LARGE("output_too_large"),

    CALLED_ON_MAIN_THREAD("called_on_main_thread"),
    ;

    public companion object {
        @JvmStatic
        public fun fromCode(code: String): VerifierFailure? = entries.firstOrNull { it.code == code }
    }
}

@JvmInline
public value class ErrorCode(public val value: String) {
    override fun toString(): String = value

    public companion object {
        public val API_BODY_TOO_LARGE: ErrorCode = ErrorCode("api.body_too_large")
        public val API_CLIENT_CLOSED: ErrorCode = ErrorCode("api.client_closed")
        public val API_COMPLETION_NOT_FOUND: ErrorCode = ErrorCode("api.completion_not_found")
        public val API_COMPLETION_SIGNATURE_UNAVAILABLE: ErrorCode = ErrorCode("api.completion_signature_unavailable")
        public val API_DUPLICATE_COMPLETION_ID: ErrorCode = ErrorCode("api.duplicate_completion_id")
        public val API_HTTP_STATUS: ErrorCode = ErrorCode("api.http_status")
        public val API_INVALID_INPUT: ErrorCode = ErrorCode("api.invalid_input")
        public val API_INVALID_JSON: ErrorCode = ErrorCode("api.invalid_json")
        public val API_INVALID_RESPONSE: ErrorCode = ErrorCode("api.invalid_response")
        public val API_MODEL_ATTESTATION_NOT_FOUND: ErrorCode = ErrorCode("api.model_attestation_not_found")
        public val API_STALE_MODEL_KEY: ErrorCode = ErrorCode("api.stale_model_key")
        public val API_STREAM_ABORTED: ErrorCode = ErrorCode("api.stream_aborted")
        public val API_TRANSPORT_FAILED: ErrorCode = ErrorCode("api.transport_failed")

        public val INPUT_INVALID: ErrorCode = ErrorCode("input.invalid")

        public val BINDING_NONCE_MISMATCH: ErrorCode = ErrorCode("binding.nonce_mismatch")
        public val BINDING_REPORT_DATA_MISMATCH: ErrorCode = ErrorCode("binding.report_data_mismatch")
        public val BINDING_SPKI_FINGERPRINT_MISMATCH: ErrorCode = ErrorCode("binding.spki_fingerprint_mismatch")
        public val BINDING_SPKI_FINGERPRINT_REQUIRED: ErrorCode = ErrorCode("binding.spki_fingerprint_required")
        public val BINDING_MODEL_PUBLIC_KEY_MISMATCH: ErrorCode = ErrorCode("binding.model_public_key_mismatch")
        public val BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH: ErrorCode = ErrorCode("binding.compose_manager_actions_mismatch")
        public val BINDING_COMPOSE_MANAGER_BOOT_MISMATCH: ErrorCode = ErrorCode("binding.compose_manager_boot_mismatch")

        public val QUOTE_COLLATERAL_UNAVAILABLE: ErrorCode = ErrorCode("quote.collateral_unavailable")
        public val QUOTE_VERIFICATION_FAILED: ErrorCode = ErrorCode("quote.verification_failed")
        public val QUOTE_INVALID_RESULT: ErrorCode = ErrorCode("quote.invalid_result")
        public val QUOTE_UNSUPPORTED_REPORT_TYPE: ErrorCode = ErrorCode("quote.unsupported_report_type")

        public val POLICY_DEBUG_ENABLED: ErrorCode = ErrorCode("policy.debug_enabled")
        public val POLICY_TCB_STATUS_NOT_ALLOWED: ErrorCode = ErrorCode("policy.tcb_status_not_allowed")
        public val POLICY_GPU_EVIDENCE_REQUIRED: ErrorCode = ErrorCode("policy.gpu_evidence_required")
        public val POLICY_MODEL_ATTESTATION_REQUIRED: ErrorCode = ErrorCode("policy.model_attestation_required")
        public val POLICY_GOLDEN_MEASUREMENTS: ErrorCode = ErrorCode("policy.golden_measurements")

        public val MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH: ErrorCode = ErrorCode("measurement.app_compose_mrconfigid_mismatch")
        public val MEASUREMENT_EVENT_LOG_INVALID: ErrorCode = ErrorCode("measurement.event_log_invalid")
        public val MEASUREMENT_RTMR3_MISMATCH: ErrorCode = ErrorCode("measurement.rtmr3_mismatch")

        public val GPU_NRAS_REQUEST_FAILED: ErrorCode = ErrorCode("gpu.nras_request_failed")
        public val GPU_NRAS_RESPONSE_INVALID: ErrorCode = ErrorCode("gpu.nras_response_invalid")
        public val GPU_JWT_VERIFICATION_FAILED: ErrorCode = ErrorCode("gpu.jwt_verification_failed")
        public val GPU_ATTESTATION_REJECTED: ErrorCode = ErrorCode("gpu.attestation_rejected")

        public val SIGNATURE_FORMAT_INVALID: ErrorCode = ErrorCode("signature.format_invalid")
        public val SIGNATURE_INVALID: ErrorCode = ErrorCode("signature.invalid")
        public val SIGNATURE_KIND_MISMATCH: ErrorCode = ErrorCode("signature.kind_mismatch")
        public val SIGNATURE_PAYLOAD_MISMATCH: ErrorCode = ErrorCode("signature.payload_mismatch")
        public val SIGNATURE_SIGNER_MISMATCH: ErrorCode = ErrorCode("signature.signer_mismatch")

        public val E2EE_DECRYPTION_FAILED: ErrorCode = ErrorCode("e2ee.decryption_failed")
        public val E2EE_MODEL_PUBLIC_KEY_INVALID: ErrorCode = ErrorCode("e2ee.model_public_key_invalid")
        public val E2EE_MODEL_PUBLIC_KEY_REQUIRED: ErrorCode = ErrorCode("e2ee.model_public_key_required")

        public val OHTTP_ATTESTATION_REQUIRED: ErrorCode = ErrorCode("ohttp.attestation_required")
        public val OHTTP_KEY_CONFIG_INVALID: ErrorCode = ErrorCode("ohttp.key_config_invalid")
        public val OHTTP_SIGNATURE_INVALID: ErrorCode = ErrorCode("ohttp.signature_invalid")
        public val OHTTP_SIGNER_MISMATCH: ErrorCode = ErrorCode("ohttp.signer_mismatch")
        public val OHTTP_ENCRYPTION_FAILED: ErrorCode = ErrorCode("ohttp.encryption_failed")
        public val OHTTP_DECRYPTION_FAILED: ErrorCode = ErrorCode("ohttp.decryption_failed")

        public val PROVENANCE_COMPOSE_FILE_HASH_MISMATCH: ErrorCode = ErrorCode("provenance.compose_file_hash_mismatch")
        public val PROVENANCE_COMPOSE_FILE_REQUEST_FAILED: ErrorCode = ErrorCode("provenance.compose_file_request_failed")
        public val PROVENANCE_COMPOSE_MANAGER_DEPLOYMENT_INVALID: ErrorCode = ErrorCode("provenance.compose_manager_deployment_invalid")
        public val PROVENANCE_DEPLOYMENT_IMAGES_INVALID: ErrorCode = ErrorCode("provenance.deployment_images_invalid")
        public val PROVENANCE_IMAGE_REQUEST_FAILED: ErrorCode = ErrorCode("provenance.image_request_failed")
        public val PROVENANCE_VERIFICATION_FAILED: ErrorCode = ErrorCode("provenance.verification_failed")

        public val VERIFIER_ENGINE_UNAVAILABLE: ErrorCode = ErrorCode("verifier.engine_unavailable")

        public val ALL: List<ErrorCode> = listOf(
            API_BODY_TOO_LARGE, API_CLIENT_CLOSED, API_COMPLETION_NOT_FOUND, API_COMPLETION_SIGNATURE_UNAVAILABLE,
            API_DUPLICATE_COMPLETION_ID, API_HTTP_STATUS, API_INVALID_INPUT, API_INVALID_JSON, API_INVALID_RESPONSE,
            API_MODEL_ATTESTATION_NOT_FOUND, API_STALE_MODEL_KEY, API_STREAM_ABORTED, API_TRANSPORT_FAILED,
            INPUT_INVALID,
            BINDING_NONCE_MISMATCH, BINDING_REPORT_DATA_MISMATCH, BINDING_SPKI_FINGERPRINT_MISMATCH,
            BINDING_SPKI_FINGERPRINT_REQUIRED, BINDING_MODEL_PUBLIC_KEY_MISMATCH, BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH, BINDING_COMPOSE_MANAGER_BOOT_MISMATCH,
            QUOTE_COLLATERAL_UNAVAILABLE, QUOTE_VERIFICATION_FAILED, QUOTE_INVALID_RESULT, QUOTE_UNSUPPORTED_REPORT_TYPE,
            POLICY_DEBUG_ENABLED, POLICY_TCB_STATUS_NOT_ALLOWED, POLICY_GPU_EVIDENCE_REQUIRED,
            POLICY_MODEL_ATTESTATION_REQUIRED, POLICY_GOLDEN_MEASUREMENTS,
            MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, MEASUREMENT_EVENT_LOG_INVALID, MEASUREMENT_RTMR3_MISMATCH,
            GPU_NRAS_REQUEST_FAILED, GPU_NRAS_RESPONSE_INVALID, GPU_JWT_VERIFICATION_FAILED, GPU_ATTESTATION_REJECTED,
            SIGNATURE_FORMAT_INVALID, SIGNATURE_INVALID, SIGNATURE_KIND_MISMATCH, SIGNATURE_PAYLOAD_MISMATCH,
            SIGNATURE_SIGNER_MISMATCH,
            E2EE_DECRYPTION_FAILED, E2EE_MODEL_PUBLIC_KEY_INVALID, E2EE_MODEL_PUBLIC_KEY_REQUIRED,
            OHTTP_ATTESTATION_REQUIRED, OHTTP_KEY_CONFIG_INVALID, OHTTP_SIGNATURE_INVALID, OHTTP_SIGNER_MISMATCH,
            OHTTP_ENCRYPTION_FAILED, OHTTP_DECRYPTION_FAILED,
            PROVENANCE_COMPOSE_FILE_HASH_MISMATCH, PROVENANCE_COMPOSE_FILE_REQUEST_FAILED,
            PROVENANCE_COMPOSE_MANAGER_DEPLOYMENT_INVALID, PROVENANCE_DEPLOYMENT_IMAGES_INVALID,
            PROVENANCE_IMAGE_REQUEST_FAILED, PROVENANCE_VERIFICATION_FAILED,
            VERIFIER_ENGINE_UNAVAILABLE,
        )
    }
}
