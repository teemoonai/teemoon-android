// protects (docs/SDK_ADOPTION.md section 6.1): every error near.ai's SDK can throw has one meaning at teemoon's gate, chosen here and not
// by accident: a code nobody decided, one added upstream included, never lets a send through and never becomes "send anyway". An outage
// is the only thing that asks. iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.confidential.NearSdk.Leg
import ai.teemoon.confidential.NearSdk.Outcome
import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.CollateralUnavailableReason
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.VerifierFailure
import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.RejectionCode
import ai.teemoon.nearai.verifier.VerifierException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearSdkOutcomeTest {
    /** Every constant on the SDK's ErrorCode, read by reflection: one added by a re-vendoring is here before anybody decided it. */
    private val codes: List<ErrorCode> = ErrorCode.Companion::class.java.methods
        .filter { it.name.startsWith("get") && it.parameterCount == 0 && it.returnType == String::class.java }
        .map { ErrorCode(it.invoke(ErrorCode) as String) }.sortedBy { it.value }

    /**
     * The table, a code with no details: gateway, listed, one quote or report by itself, NVIDIA, a message on its way. `..` is the row of
     * everything not named ([NearSdk.unknown]), and every code that is that on every leg is in [undecided].
     */
    private val table = """
        api.http_status                          FETCH FETCH ..    ..    ..
        api.transport_failed                     FETCH FETCH ..    SOFT  ..
        api.invalid_json                         FETCH FETCH ..    SOFT  ..
        api.body_too_large                       FETCH FETCH ..    SOFT  ..
        api.invalid_response                     CANT  CANT  CANT  HARD  ..
        api.invalid_input                        CANT  CANT  CANT  CANT  ..
        input.invalid                            CANT  CANT  CANT  CANT  ..
        binding.nonce_mismatch                   HARD  HARD  HARD  ..    ..
        binding.report_data_mismatch             HARD  HARD  HARD  ..    ..
        binding.model_public_key_mismatch        HARD  HARD  HARD  ..    ..
        binding.compose_manager_actions_mismatch HARD  HARD  HARD  ..    ..
        binding.compose_manager_boot_mismatch HARD HARD HARD       ..    ..
        binding.spki_fingerprint_mismatch        HARD  HARD  HARD  ..    PIN
        binding.spki_fingerprint_required        CANT  CANT  CANT  ..    ..
        quote.collateral_unavailable             CANT  CANT  CANT  ..    ..
        quote.verification_failed                HARD  HARD  HARD  ..    ..
        quote.invalid_result                     HARD  HARD  HARD  ..    ..
        quote.unsupported_report_type            HARD  HARD  HARD  ..    ..
        policy.debug_enabled                     HARD  HARD  HARD  ..    ..
        policy.tcb_status_not_allowed            HARD  HARD  HARD  ..    ..
        measurement.app_compose_mrconfigid_mismatch HARD HARD HARD  ..    ..
        measurement.event_log_invalid            HARD  HARD  HARD  ..    ..
        measurement.rtmr3_mismatch               HARD  HARD  HARD  ..    ..
        gpu.nras_request_failed                  ..    ..    ..    SOFT  ..
        gpu.nras_response_invalid                ..    ..    ..    HARD  ..
        gpu.jwt_verification_failed              ..    ..    ..    HARD  ..
        gpu.attestation_rejected                 ..    ..    ..    HARD  ..
        e2ee.model_public_key_invalid            ..    HARD  ..    ..    ..
        e2ee.model_public_key_required           ..    HARD  ..    ..    ..
        verifier.engine_unavailable              CANT  CANT  CANT  ..    ..
    """.trimIndent().lines().associate { line -> line.split(Regex(" +")).let { it[0] to it.drop(1) } }

    /** Decided to be nothing special on any leg: refused. `signature.*` is a reply's own mismatch, which never gates ([SignatureVerdictTest]). */
    private val undecided = setOf("e2ee.decryption_failed", "api.stream_aborted", "api.client_closed", "api.completion_not_found", "api.completion_signature_unavailable", "api.duplicate_completion_id",
        "api.stale_model_key", "api.model_attestation_not_found", "policy.gpu_evidence_required", "policy.model_attestation_required", "policy.golden_measurements",
        "signature.format_invalid", "signature.invalid", "signature.kind_mismatch", "signature.payload_mismatch", "signature.signer_mismatch",
        "ohttp.attestation_required", "ohttp.key_config_invalid", "ohttp.signature_invalid", "ohttp.signer_mismatch", "ohttp.encryption_failed", "ohttp.decryption_failed",
        "provenance.compose_file_hash_mismatch", "provenance.compose_file_request_failed", "provenance.compose_manager_deployment_invalid",
        "provenance.deployment_images_invalid", "provenance.image_request_failed", "provenance.verification_failed")

    private fun named(cell: String, leg: Leg) = when (cell) {
        ".." -> NearSdk.unknown(leg); "PIN" -> Outcome.PIN_REFUSED
        else -> Outcome.valueOf(cell)
    }

    @Test fun everyCodeOfTheSdkHasItsRowOnEveryLeg() {
        assertTrue("the reflection reads the constants: $codes", codes.size > 50)
        assertEquals("the SDK's own list is the same", ErrorCode.ALL.map { it.value }.sorted(), codes.map { it.value })
        assertEquals("a code with no row, or a row with no code: decide it", (table.keys + undecided).sorted(), codes.map { it.value })
        for (code in codes) for ((i, leg) in Leg.entries.withIndex())
            assertEquals("$code on $leg", named(table[code.value]?.get(i) ?: "..", leg), NearSdk.outcome(NearAIException(code), leg))
    }

    /** compose manager's own boot against the model's, and a boot log that doesn't replay whatever the reason given (or none, or a new one): refused, never "couldn't check". */
    @Test fun aBootThatDoesNotMatchIsRefused() {
        for (leg in listOf(Leg.GATEWAY, Leg.LISTED, Leg.HARDWARE)) {
            val manager = NearAIException(ErrorCode.BINDING_COMPOSE_MANAGER_BOOT_MISMATCH)
            assertEquals(Outcome.HARD, NearSdk.outcome(manager, leg))
            assertEquals(ModelCandidates.Why.MR_CONFIG, NearReports.failed(manager, AttestationReport(), leg).why)
            for (reason in listOf(null, "no_events", "missing_system_ready", "replay_mismatch", "a_new_one")) for (retry in listOf(false, true))
                assertEquals("$reason $leg", Outcome.HARD, NearSdk.outcome(NearAIException(ErrorCode.MEASUREMENT_RTMR3_MISMATCH, mapOf("reason" to reason), isRetryable = retry), leg))
        }
    }

    /** Whatever the code and its details: only an outage at Intel or NVIDIA, or near.ai not answering, is anything but a refusal. */
    @Test fun aCodeNobodyKnowsNeverSends() {
        val soft = setOf(Outcome.SOFT, Outcome.FETCH)
        for (leg in Leg.entries) {
            assertFalse(NearSdk.unknown(leg) in soft)
            for (made in listOf("policy.something_new", "quote.", "", "gpu.new", "QUOTE.COLLATERAL_UNAVAILABLE"))
                assertEquals("$made on $leg", NearSdk.unknown(leg), NearSdk.outcome(NearAIException(ErrorCode(made), mapOf("reason" to "unreachable", "service" to "intel_pcs"), isRetryable = true), leg))
        }
        val mayAsk = codes.filter { c -> Leg.entries.any { NearSdk.outcome(NearAIException(c), it) in soft } }.map { it.value }.toSet()
        assertEquals(setOf("api.http_status", "api.transport_failed", "api.invalid_json", "api.body_too_large", "gpu.nras_request_failed"), mayAsk)
    }

    private fun collateral(service: String, reason: CollateralUnavailableReason, piece: String?, status: Int? = null) = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE,
        buildMap { put("service", service); put("reason", reason.code); piece?.let { put("collateral", it) }; status?.let { put("status", it) } }, isRetryable = true)

    /** Intel not answering asks for the direct node's quote, and blocks for the gateway's and a listed report's (Q1's build); what the quote's own fields caused is evidence; AMD always blocks. */
    @Test fun collateralThatCouldNotBeHad() {
        for (leg in listOf(Leg.GATEWAY, Leg.HARDWARE, Leg.LISTED)) {
            val outage = if (leg == Leg.HARDWARE) Outcome.SOFT else Outcome.CANT
            for (reason in listOf(CollateralUnavailableReason.BUSY, CollateralUnavailableReason.UNREACHABLE, CollateralUnavailableReason.TIMEOUT))
                assertEquals("$reason $leg", outage, NearSdk.outcome(collateral("intel_pcs", reason, "tcb_info"), leg))
            for (piece in listOf("tcb_info", "pck_crl", "qe_identity", "root_ca_crl")) for (status in listOf(400, 401, 403, 404, 408, 422, 500, 503)) {
                val quotes = piece in listOf("tcb_info", "pck_crl") && status in listOf(400, 404, 422)
                assertEquals("$piece $status $leg", if (quotes) Outcome.HARD else outage, NearSdk.outcome(collateral("intel_pcs", CollateralUnavailableReason.HTTP_STATUS, piece, status), leg))
            }
            assertEquals("an unreadable answer", outage, NearSdk.outcome(collateral("intel_pcs", CollateralUnavailableReason.INVALID, "tcb_info"), leg))
            assertEquals("the quote names no request", Outcome.HARD, NearSdk.outcome(collateral("intel_pcs", CollateralUnavailableReason.INVALID, null), leg))
            assertEquals("an answer too long to use", Outcome.CANT, NearSdk.outcome(collateral("intel_pcs", CollateralUnavailableReason.BODY_TOO_LARGE, "tcb_info"), leg))
            for (reason in CollateralUnavailableReason.entries) for (status in listOf(null, 404, 503))
                assertEquals("amd $reason", Outcome.CANT, NearSdk.outcome(collateral("amd_kds", reason, "vcek", status), leg))
        }
    }

    /** The verifier failing here, an engine that can't run, a request that was never one, and a stale revocation list say nothing against the enclave; a refusal does. */
    @Test fun aFailedVerificationIsEvidenceOnlyWhenSomethingWasRefused() {
        fun failed(details: Map<String, Any?> = emptyMap(), cause: Throwable? = null) = NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, details, cause = cause)
        for (leg in listOf(Leg.GATEWAY, Leg.HARDWARE, Leg.LISTED)) {
            for (f in VerifierFailure.entries) assertEquals("$f", Outcome.CANT, NearSdk.outcome(NearAIException.verifierFailure(f), leg))
            for (r in EngineUnavailableReason.entries) assertEquals("$r", Outcome.CANT, NearSdk.outcome(NearAIException.engineUnavailable(r), leg))
            assertEquals(Outcome.CANT, NearSdk.outcome(failed(cause = VerifierException.InvalidInput("not one object")), leg))
            assertEquals(Outcome.CANT, NearSdk.outcome(failed(cause = VerifierException.Rejected("Failed to verify certificate chain: CrlExpired { time: 1 }")), leg))
            assertEquals(Outcome.HARD, NearSdk.outcome(failed(cause = VerifierException.Rejected("Signature is invalid")), leg))
            for (c in RejectionCode.entries)
                assertEquals("$c", if (c == RejectionCode.CRL_OUTSIDE_VALIDITY) Outcome.CANT else Outcome.HARD, NearSdk.outcome(failed(mapOf("rejectionCode" to c.code)), leg))
        }
        val phone = setOf(EngineUnavailableReason.NO_SANDBOX, EngineUnavailableReason.WASM_UNSUPPORTED)
        for (r in EngineUnavailableReason.entries) assertEquals("$r", r in phone, NearSdk.engineUnavailable(NearAIException.engineUnavailable(r)))
        assertFalse(NearSdk.engineUnavailable(NearAIException.verifierFailure(VerifierFailure.UNAVAILABLE)))
    }

    @Test fun aRejectedKeyAndNvidiasClock() {
        for (status in listOf(401, 403)) {
            val e = NearAIException.detail(ErrorCode.API_HTTP_STATUS, "status", status)
            assertEquals(Outcome.KEY, NearSdk.outcome(e, Leg.LISTED))
            assertEquals("the gateway report is asked for without a key", Outcome.FETCH, NearSdk.outcome(e, Leg.GATEWAY))
        }
        // K5: the token's times against this phone's clock block, and are not NVIDIA rejecting the hardware
        for (reason in listOf("not_yet_valid", "expired"))
            assertEquals(Outcome.CANT, NearSdk.outcome(NearAIException.detail(ErrorCode.GPU_JWT_VERIFICATION_FAILED, "reason", reason), Leg.NVIDIA))
        // the SDK's other reasons, the words it used until 2026-12-24 (now unknown ones), and any word nobody decided
        for (reason in listOf("invalid_signature", "invalid_claims", "nonce_mismatch", "unsupported_algorithm", "signature", "shape", "issued_in_future", "anything else"))
            assertEquals(reason, Outcome.HARD, NearSdk.outcome(NearAIException.detail(ErrorCode.GPU_JWT_VERIFICATION_FAILED, "reason", reason), Leg.NVIDIA))
        assertEquals("every reason of the SDK is decided here", setOf("not_yet_valid", "expired", "invalid_signature", "invalid_claims", "nonce_mismatch", "key_not_found", "unsupported_algorithm"),
            ai.teemoon.nearai.NvidiaVerdictFailure.entries.map { it.code }.toSet())
        // a key NVIDIA is changing asks; a token that names no key has the same reason and is evidence. The detail `kid` alone tells them apart, never the cause's words
        fun kid(kid: String?, words: String?) = NearSdk.outcome(NearAIException(ErrorCode.GPU_JWT_VERIFICATION_FAILED, mapOf("reason" to "key_not_found") + (kid?.let { mapOf("kid" to it) } ?: emptyMap()), cause = words?.let(::Exception)), Leg.NVIDIA)
        for (words in listOf("no key for the kid", "no kid", null)) {
            assertEquals("$words", Outcome.SOFT, kid("unknown", words))
            for (other in listOf("absent", "something new", null)) assertEquals("$other, $words", Outcome.HARD, kid(other, words))
        }
    }

    /** teemoon's TCB list, narrower than the SDK's default: what the gate accepts and what every SDK call is told are the same two. */
    @Test fun theTcbListIsTeemoons() {
        assertEquals(listOf("UpToDate", "OutOfDate"), NearSdk.APP_TCB.acceptedStatuses.map { it.value })
    }
}
