package ai.teemoon.nearai

import ai.teemoon.nearai.verifier.EngineUnavailableDetail
import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.RejectionCode
import ai.teemoon.nearai.verifier.VerifierException
import java.util.concurrent.CancellationException
import kotlin.test.*

class NearAIExceptionTest {
    private val upstreamCodes = listOf(
        "api.body_too_large", "api.client_closed", "api.completion_not_found", "api.completion_signature_unavailable",
        "api.duplicate_completion_id", "api.http_status", "api.invalid_input", "api.invalid_json", "api.invalid_response",
        "api.model_attestation_not_found", "api.stale_model_key", "api.stream_aborted", "api.transport_failed",
        "binding.compose_manager_actions_mismatch", "binding.compose_manager_boot_mismatch", "binding.model_public_key_mismatch", "binding.nonce_mismatch",
        "binding.report_data_mismatch", "binding.spki_fingerprint_mismatch", "binding.spki_fingerprint_required",
        "e2ee.decryption_failed", "e2ee.model_public_key_invalid", "e2ee.model_public_key_required",
        "gpu.attestation_rejected", "gpu.jwt_verification_failed", "gpu.nras_request_failed", "gpu.nras_response_invalid",
        "input.invalid",
        "measurement.app_compose_mrconfigid_mismatch", "measurement.event_log_invalid", "measurement.rtmr3_mismatch",
        "ohttp.attestation_required", "ohttp.decryption_failed", "ohttp.encryption_failed", "ohttp.key_config_invalid",
        "ohttp.signature_invalid", "ohttp.signer_mismatch",
        "policy.debug_enabled", "policy.golden_measurements", "policy.gpu_evidence_required",
        "policy.model_attestation_required", "policy.tcb_status_not_allowed",
        "provenance.compose_file_hash_mismatch", "provenance.compose_file_request_failed",
        "provenance.compose_manager_deployment_invalid", "provenance.deployment_images_invalid",
        "provenance.image_request_failed", "provenance.verification_failed",
        "quote.collateral_unavailable", "quote.invalid_result", "quote.unsupported_report_type", "quote.verification_failed",
        "signature.format_invalid", "signature.invalid", "signature.kind_mismatch", "signature.payload_mismatch",
        "signature.signer_mismatch",
    )

    @Test fun carriesEveryUpstreamCodeUnchangedPlusTheMobileOne() {
        assertEquals((upstreamCodes + "verifier.engine_unavailable").sorted(), ErrorCode.ALL.map { it.value }.sorted())
        assertEquals(ErrorCode.ALL.size, ErrorCode.ALL.toSet().size, "duplicate code")
        assertEquals(58, ErrorCode.ALL.size)
    }

    @Test fun messageIsUpstreamsAndCauseIsKept() {
        val cause = IllegalStateException("x")
        val e = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, isRetryable = true, cause = cause)
        assertEquals("nearai: quote.collateral_unavailable", e.message)
        assertTrue(e.isRetryable)
        assertSame(cause, e.cause)
        assertEquals(emptyMap(), e.details)
    }

    @Test fun defaultsAreNotRetryableAndNoDetails() {
        val e = NearAIException(ErrorCode.INPUT_INVALID)
        assertFalse(e.isRetryable)
        assertTrue(e.details.isEmpty())
        assertEquals(null, e.cause)
    }

    @Test fun detailsAreACopyAndReadOnly() {
        val source = mutableMapOf<String, Any?>("status" to 503)
        val e = NearAIException(ErrorCode.API_HTTP_STATUS, source)
        source["status"] = 200
        assertEquals(503, e.details["status"])
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (e.details as MutableMap<String, Any?>)["x"] = 1 }
    }

    @Test fun detailHelperIsUpstreamsDetail() {
        val e = NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "MaxRetries")
        assertEquals(mapOf("field" to "MaxRetries"), e.details)
        assertFalse(e.isRetryable)
    }

    @Test fun familyFollowsPythonsSplit() {
        for (code in ErrorCode.ALL) {
            val expected = if (code.value.startsWith("api.")) NearAIException.Family.API else NearAIException.Family.VERIFICATION
            assertEquals(expected, NearAIException(code).family, code.value)
        }
        assertEquals(NearAIException.Family.VERIFICATION, NearAIException(ErrorCode("future.code")).family)
    }

    @Test fun unknownCodesAreCarriedNotRejected() {
        assertEquals(ErrorCode("future.code"), NearAIException(ErrorCode("future.code")).code)
        val made = NearAIException.of("future.code", mapOf("k" to 1), isRetryable = true)
        assertTrue(made.code.value == "future.code" && made.details == mapOf("k" to 1) && made.isRetryable && made.message == "nearai: future.code")
    }

    @Test fun engineUnavailableIsItsOwnCodeWithAReasonAndNeverRetryable() {
        assertEquals(listOf("no_sandbox", "wasm_unsupported", "self_test_failed", "asset_hash_mismatch"), EngineUnavailableReason.entries.map { it.code })
        for (reason in EngineUnavailableReason.entries) {
            val e = NearAIException.engineUnavailable(reason)
            assertEquals(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, e.code)
            assertEquals(reason, e.engineUnavailableReason)
            assertEquals(mapOf("reason" to reason.code), e.details)
            assertFalse(e.isRetryable)
        }
        val core = VerifierException.EngineUnavailable("no WebView package", EngineUnavailableReason.NO_SANDBOX)
        val mapped = NearAIException.engineUnavailable(core)
        assertEquals("verifier.engine_unavailable", mapped.code.value)
        assertEquals(mapOf("reason" to "no_sandbox"), mapped.details)
        assertFalse(mapped.isRetryable)
        assertTrue(mapped.cause === core)
    }

    @Test fun codesAndReasonsAreUsableInAWhen() {
        fun describe(e: NearAIException): String = when (e.code) {
            ErrorCode.API_HTTP_STATUS -> "status"
            ErrorCode.QUOTE_VERIFICATION_FAILED -> when (e.verifierFailure) {
                VerifierFailure.DEADLINE_EXCEEDED -> "too slow"
                null -> "refused" + (e.rejectionCode?.let { ": ${it.code}" } ?: "")
                else -> "could not run"
            }
            ErrorCode.VERIFIER_ENGINE_UNAVAILABLE -> "no engine: ${e.engineUnavailableReason}"
            else -> "other"
        }
        assertEquals("status", describe(NearAIException(ErrorCode.API_HTTP_STATUS)))
        assertEquals("status", describe(NearAIException.of("api.http_status")))
        assertEquals("too slow", describe(NearAIException.verifierFailure(VerifierFailure.DEADLINE_EXCEEDED)))
        assertEquals("could not run", describe(NearAIException.verifierFailure(VerifierFailure.TRAP)))
        assertEquals("refused", describe(NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED)))
        val rejection = RejectionCode.entries.first()
        assertEquals("refused: ${rejection.code}", describe(NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, mapOf(NearAIException.REJECTION_CODE_DETAIL_KEY to rejection.code))))
        assertEquals("no engine: NO_SANDBOX", describe(NearAIException.engineUnavailable(EngineUnavailableReason.NO_SANDBOX)))
        assertEquals("other", describe(NearAIException(ErrorCode("future.code"))))
        val unknown = NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, mapOf(NearAIException.VERIFIER_DETAIL_KEY to "something_new"))
        assertTrue(unknown.verifierFailure == null && unknown.couldNotCheck)
        assertNull(NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("reason" to "no_sandbox")).engineUnavailableReason)
        for (failure in VerifierFailure.entries) assertEquals(failure, VerifierFailure.fromCode(failure.code))
        assertTrue(ErrorCode("a.b") == ErrorCode("a.b") && ErrorCode("a.b").toString() == "a.b" && ErrorCode.ALL.size == ErrorCode.ALL.toSet().size)
    }

    @Test fun couldNotRunIsVerificationFailedWithTheVerifierCase() {
        assertEquals(
            listOf("deadline_exceeded", "memory_limit_exceeded", "trap", "invalid_output", "unavailable",
                "module_hash_mismatch", "input_too_large", "output_too_large", "called_on_main_thread"),
            VerifierFailure.entries.map { it.code },
        )
        val e = NearAIException.verifierFailure(VerifierFailure.UNAVAILABLE)
        assertEquals("quote.verification_failed", e.code.value)
        assertEquals(mapOf("verifier" to "unavailable"), e.details)
        assertFalse(e.isRetryable)
        val engine = NearAIException.engineUnavailable(EngineUnavailableReason.NO_SANDBOX)
        assertTrue(e.code != engine.code)
    }
}

class VerifierExceptionMappingTest {
    @Test fun couldNotCheckIsToldApartFromRefused() {
        val couldNot: List<Pair<VerifierException, String>> = listOf(
            VerifierException.DeadlineExceeded() to "deadline_exceeded",
            VerifierException.MemoryLimitExceeded() to "memory_limit_exceeded",
            VerifierException.Trap("x") to "trap",
            VerifierException.InvalidOutput("x") to "invalid_output",
            VerifierException.ModuleHashMismatch("m", "a", "b") to "module_hash_mismatch",
            VerifierException.InputTooLarge(1, 2) to "input_too_large",
            VerifierException.OutputTooLarge(1) to "output_too_large",
            VerifierException.UnexpectedImports(listOf("x")) to "unavailable",
            VerifierException.Unavailable("the sandbox process died") to "unavailable",
            VerifierException.CalledOnMainThread() to "called_on_main_thread",
        )
        assertEquals("called_on_main_thread", VerifierFailure.CALLED_ON_MAIN_THREAD.code)
        for ((failure, name) in couldNot) {
            val error = assertIs<NearAIException>(NearAIException.verifier(failure))
            assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, error.code, name)
            assertEquals(mapOf("verifier" to name), error.details)
            assertTrue(error.couldNotCheck && !error.isRetryable, name)
            assertSame(failure, error.cause)
        }
        assertTrue(VerifierFailure.entries.map { it.code }.containsAll(couldNot.map { it.second }))
        assertEquals("verifier", NearAIException.VERIFIER_DETAIL_KEY)
        assertEquals("rejectionCode", NearAIException.REJECTION_CODE_DETAIL_KEY)
        val refused = assertIs<NearAIException>(NearAIException.verifier(VerifierException.Rejected("AMD CRL outside validity period")))
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, refused.code)
        assertEquals(mapOf("rejectionCode" to "amd.crl_outside_validity"), refused.details)
        assertFalse(refused.couldNotCheck)
        val unnamed = assertIs<NearAIException>(NearAIException.verifier(VerifierException.Rejected("something else")))
        assertTrue(unnamed.code == ErrorCode.QUOTE_VERIFICATION_FAILED && unnamed.details.isEmpty() && !unnamed.couldNotCheck)
        val input = assertIs<NearAIException>(NearAIException.verifier(VerifierException.InvalidInput("x")))
        assertTrue(input.code == ErrorCode.QUOTE_VERIFICATION_FAILED && input.details.isEmpty() && !input.couldNotCheck)
        val check = assertIs<NearAIException>(
            NearAIException.verifier(VerifierException.Check("policy.tcb_status_not_allowed", details = mapOf("actual" to "OutOfDate"))),
        )
        assertEquals(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, check.code)
        assertEquals(mapOf("actual" to "OutOfDate"), check.details)
        assertFalse(check.couldNotCheck)
        val engine = assertIs<NearAIException>(
            NearAIException.verifier(VerifierException.EngineUnavailable("d", EngineUnavailableReason.SELF_TEST_FAILED)),
        )
        assertEquals(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, engine.code)
        assertEquals(mapOf("reason" to "self_test_failed"), engine.details)
        assertTrue(engine.couldNotCheck, "an engine that cannot run decided nothing about the evidence")
        assertIs<CancellationException>(NearAIException.verifier(VerifierException.Cancelled()))
        assertTrue((NearAIException.fromVerifierCall(IllegalStateException("other")) as NearAIException).couldNotCheck)
        assertIs<CancellationException>(NearAIException.fromVerifierCall(CancellationException()))
        assertIs<CancellationException>(NearAIException.fromVerifierCall(InterruptedException()))
        val own = NearAIException(ErrorCode.INPUT_INVALID)
        assertSame(own, NearAIException.fromVerifierCall(own))
    }

    @Test fun onlyAVerdictIsARefusal() {
        val refusals = listOf(VerifierException.Rejected("x"), VerifierException.Check("quote.invalid_result"), VerifierException.InvalidInput("x"))
        val others = listOf(
            VerifierException.DeadlineExceeded(), VerifierException.MemoryLimitExceeded(), VerifierException.Trap("x"),
            VerifierException.InvalidOutput("x"), VerifierException.Unavailable("x"), VerifierException.ModuleHashMismatch("m", "a", "b"),
            VerifierException.UnexpectedImports(listOf("x")), VerifierException.InputTooLarge(1, 2), VerifierException.OutputTooLarge(1),
            VerifierException.EngineUnavailable("d", EngineUnavailableReason.NO_SANDBOX), VerifierException.CalledOnMainThread(),
            VerifierException.Cancelled(),
        )
        assertTrue(refusals.all { NearAIException.isRefusal(it) })
        assertTrue(others.none { NearAIException.isRefusal(it) })
        for (failure in others) {
            val mapped = NearAIException.verifier(failure) as? NearAIException ?: continue
            assertTrue(mapped.couldNotCheck, "$failure")
        }
        for (failure in refusals) assertFalse((NearAIException.verifier(failure) as NearAIException).couldNotCheck)
    }

    @Test fun everyErrorThatDecidedNothingSaysSo() {
        assertTrue(NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("reason" to "busy"), isRetryable = true).couldNotCheck)
        assertTrue(NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE).couldNotCheck)
        assertTrue(NearAIException.engineUnavailable(EngineUnavailableReason.NO_SANDBOX).couldNotCheck)
        assertTrue(NearAIException.verifierFailure(VerifierFailure.DEADLINE_EXCEEDED).couldNotCheck)
        for (code in listOf(ErrorCode.QUOTE_VERIFICATION_FAILED, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, ErrorCode.INPUT_INVALID, ErrorCode.API_INVALID_INPUT)) {
            assertFalse(NearAIException(code).couldNotCheck, code.value)
        }
    }

    @Test fun anUnavailableEngineSaysWhichMissItWas() {
        val old = VerifierException.EngineUnavailable(
            "WebView 100 is older than 110", EngineUnavailableReason.NO_SANDBOX, EngineUnavailableDetail.WEBVIEW_OLD, minWebViewMajor = 110, webViewMajor = 100,
        )
        val error = assertIs<NearAIException>(NearAIException.verifier(old))
        assertEquals(ErrorCode.VERIFIER_ENGINE_UNAVAILABLE, error.code)
        assertEquals(mapOf("reason" to "no_sandbox", "detail" to "webview_old", "minWebViewMajor" to 110, "webViewMajor" to 100), error.details)
        assertTrue(!error.isRetryable && error.couldNotCheck)
        assertSame(old, error.cause)
        val unread = NearAIException.engineUnavailable(
            VerifierException.EngineUnavailable("no WebView", EngineUnavailableReason.NO_SANDBOX, EngineUnavailableDetail.WEBVIEW_MISSING, minWebViewMajor = 110),
        )
        assertEquals(mapOf("reason" to "no_sandbox", "detail" to "webview_missing", "minWebViewMajor" to 110), unread.details)
        assertEquals(
            listOf("webview_missing", "sandbox_missing", "webview_old", "sandbox_features_missing", "sandbox_bind_refused"),
            EngineUnavailableDetail.entries.map { it.code },
        )
    }
}
