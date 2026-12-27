// protects (round 2): near.ai's verifier failing on this phone (not loaded, its pin refused, out of time or memory, trapped, an
// unreadable reply) is its own outcome. It blocks, it is said as a fault here and never as failed hardware, it keeps Intel's
// collateral, a cancelled check frees the one verification worker, and a heap that runs out at load does not crash the app.
package ai.teemoon.confidential

import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.verifier.EngineUnavailableReason
import ai.teemoon.nearai.verifier.RejectionCode
import ai.teemoon.nearai.verifier.TeemoonTestEngines
import ai.teemoon.nearai.verifier.VerifierException
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class NearSdkLocalFaultTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val faults: List<VerifierException> = listOf(VerifierException.Unavailable("out of memory while parsing the module"), VerifierException.DeadlineExceeded(),
        VerifierException.MemoryLimitExceeded(), VerifierException.Trap("unreachable"), VerifierException.InvalidOutput("not json"),
        VerifierException.ModuleHashMismatch("dcap.wasm", "a", "b"))

    /** The real modules, but [operation] throws what [failure] gives. */
    private fun failingAt(operation: String, failure: () -> VerifierException?) = TeemoonTestEngines.around { op, call -> if (op == operation) failure()?.let { throw it }; call() }

    /** The kit's quote where the verifier fails with [failure] once Intel has answered: the outcome, and what Intel was asked in all, the re-verify after it included. */
    private suspend fun kitQuoteFailing(failure: VerifierException): Pair<DcapOutcome, Int> {
        var fails: VerifierException? = null
        val sdk = TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs, engine = failingAt("verify") { fails }.let { e -> { e } })
        assertTrue(DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex).isVerified)
        fails = failure
        val outcome = DcapVerifier(sdk.tdx).check(KitFixtures.quoteHex)
        fails = null
        assertTrue(DcapVerifier(sdk.tdx).verify(KitFixtures.quoteHex).isVerified)
        return outcome to sdk.answers.asked.size
    }

    @Test fun eachLocalFaultIsItsOwnOutcomeAndKeepsTheCollateral() = runTest {
        for (fault in faults) {
            assertTrue("$fault", NearSdkVerifiers.isLocalFault(fault))
            val (outcome, asked) = kitQuoteFailing(fault)
            assertTrue("$fault: $outcome", outcome is DcapOutcome.LocalFault)
            assertEquals("dcap.localFault", outcome.row)
            val v = outcome.verification as DcapVerification.Failed
            assertTrue("it blocks", v.isHardFailure && v.localFault)
            assertTrue(v.reason.startsWith(ConfidentialSession.DCAP_LOCAL_FAULT_REASON))
            assertEquals("Intel's documents are kept over a fault here", 4, asked)
        }
        // a refusal is evidence, as before (what the SDK does with the documents it was refused with is its own: S/CollateralLoader.kt, IntelCpuVerifierTest)
        val (refused, _) = kitQuoteFailing(VerifierException.Rejected("TCBInfo expired"))
        assertEquals(DcapOutcome.VerifyFailed("TCBInfo expired"), refused)
        assertFalse((refused.verification as DcapVerification.Failed).localFault)
        assertFalse(NearSdkVerifiers.isLocalFault(VerifierException.Check("policy.debug_enabled")))
        // a request over the phone's limit is not the node's evidence: the verifier could not be asked (security review of, 2026-12-19)
        assertTrue(NearSdkVerifiers.isLocalFault(VerifierException.InputTooLarge(1, 2)))
    }

    @Test fun aRecordWhoseOnlyHardFailuresAreLocalFaultsSaysSo() {
        val fault = DcapOutcome.LocalFault("deadline exceeded").verification
        assertTrue(RecordDcapVerification(gateway = fault).hardFailuresAreLocalFaults)
        assertTrue(RecordDcapVerification(gateway = fault).hasHardFailure)
        assertFalse(RecordDcapVerification(gateway = fault, model = DcapVerification.Failed("Signature is invalid")).hardFailuresAreLocalFaults)
        assertFalse(RecordDcapVerification(gateway = DcapVerification.Unchecked("collateral")).hardFailuresAreLocalFaults)
        // the SDK's words stay in the log and the outcome's detail, never in the reason (security review of, 2026-12-19)
        assertEquals("gateway quote — couldn't check this Intel hardware quote on this phone", RecordDcapVerification(gateway = fault).failureReason)
    }

    // MARK: - the session: blocks, under the fault's own line

    private class Store(var active: Provider? = null)

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
    }

    private fun session(scope: CoroutineScope, store: Store, verdict: RecordDcapVerification) = ConfidentialSession(scope, { store.active }, credentialFor = { "" },
        services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://x/v1" }, verifyDcap = { verdict }),
        warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()))

    @Test fun theSessionBlocksAndNamesAFaultOnThisPhoneNotTheHardware() = runTest {
        val preview = AttestationRecord.preview
        val store = Store(Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model))
        val s = session(this, store, RecordDcapVerification(gateway = DcapOutcome.LocalFault("deadline exceeded").verification))
        s.lastRequestUsedE2EE = true
        s.adopt(preview, store.active!!)
        advanceUntilIdle()
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(ConfidentialSession.DCAP_LOCAL_FAULT, s.e2eeDegradedReason)
        val failure = s.checkFailure()!!
        assertEquals(FailedCheck.CHECK_UNFINISHED, failure.check)
        assertEquals("couldn't check this Intel hardware quote on this phone.", failure.plain)
    }

    // MARK: - the engine cannot run on this phone (design §11, rows 15 and 16)

    /** Each reason the engine cannot run: the two about the phone are the engine's own kind and line; the rest stay Intel's local fault. All block. */
    @Test fun aPermanentUnavailableIsTheEnginesKindAndLine() = runTest {
        val phone = setOf(EngineUnavailableReason.NO_SANDBOX, EngineUnavailableReason.WASM_UNSUPPORTED)
        for ((reason, e) in EngineUnavailableReason.entries.map { it to VerifierException.EngineUnavailable("test", it) } +
                (null to VerifierException.Unavailable("test")) + (null to VerifierException.CalledOnMainThread())) {
            val permanent = reason in phone
            assertTrue("$reason", NearSdkVerifiers.isLocalFault(e))
            assertEquals("$reason", permanent, NearSdkVerifiers.engineUnavailable(e))
            val (outcome, asked) = kitQuoteFailing(e)
            assertEquals("$reason", DcapOutcome.LocalFault(e.message!!, permanent), outcome)
            assertEquals("Intel's documents are kept for the phone's engine", 4, asked)
            assertEquals("dcap.localFault", outcome.row)
            val v = outcome.verification as DcapVerification.Failed
            assertTrue("$reason blocks", v.isHardFailure && v.localFault && !v.isUnchecked)
            assertEquals("$reason", if (permanent) DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE else DcapVerification.CouldntCheck.INTEL_LOCAL_FAULT, v.couldntCheck)
            assertEquals("$reason", if (permanent) ListedEnclaveReason.ENGINE_UNAVAILABLE else ConfidentialSession.DCAP_LOCAL_FAULT,
                RecordDcapVerification(model = v).couldntCheckLine)
        }
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ListedEnclaveReason.ENGINE_UNAVAILABLE))
        assertEquals(CheckFailure(FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.ENGINE_UNAVAILABLE),
            NearTrustScope.couldntCheckFailure(DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE))
    }

    /** The real path: near.ai's dcap call on an engine that runs no WebAssembly is the engine's line, never evidence, never a pass. */
    @Test fun theRealDcapPathOnAnEngineWithoutWasmIsTheEnginesLine() = runTest {
        val previous = NearSdkVerifiers.replaceEngineForTest(TeemoonTestEngines.failing({
            VerifierException.EngineUnavailable("this engine cannot run WebAssembly: no_webassembly", EngineUnavailableReason.WASM_UNSUPPORTED) }))
        try {
            val outcome = DcapVerifier(kitQuotes()).check(KitFixtures.quoteHex)
            assertTrue("$outcome", outcome is DcapOutcome.LocalFault && outcome.engineUnavailable)
            assertEquals(DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE, (outcome.verification as DcapVerification.Failed).couldntCheck)
        } finally {
            NearSdkVerifiers.replaceEngineForTest(previous)
        }
    }

    /** Row 15, the model quote and the gateway quote: the session blocks, under the engine's line, CHECK_UNFINISHED. */
    @Test fun theSessionBlocksUnderTheEnginesLine() = runTest {
        val preview = AttestationRecord.preview
        val unavailable = DcapOutcome.LocalFault("no JavaScript sandbox", engineUnavailable = true).verification
        for (verdict in listOf(RecordDcapVerification(model = unavailable), RecordDcapVerification(gateway = unavailable),
                RecordDcapVerification(gateway = DcapOutcome.LocalFault("deadline exceeded").verification, model = unavailable))) {
            val store = Store(Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model))
            val s = session(this, store, verdict)
            s.lastRequestUsedE2EE = true
            s.adopt(preview, store.active!!)
            advanceUntilIdle()
            assertEquals("$verdict", TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals("$verdict", ListedEnclaveReason.ENGINE_UNAVAILABLE, s.e2eeDegradedReason)
            assertEquals("$verdict", CheckFailure(FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.ENGINE_UNAVAILABLE), s.checkFailure())
        }
    }

    /** Row 15, an SNP leg: the report and its deployment, each on an engine that cannot run here, are the engine's line. */
    @Test fun anSnpLegOnAnEngineThatCannotRunIsTheEnginesLine() {
        val auth = SnpAuth.Fault("WebView com.google.android.webview 100.0 is below 120", engineUnavailable = true)
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.ENGINE_UNAVAILABLE), ModelCandidates.checkSnp(entry, capture.key, capture.nonce, auth).first)
        val deploying = SnpAuth.Verified(object : SnpProof {
            override val attestationHex = evidence.attestationHex
            override fun deployment(attestationHex: String, appCompose: String): SnpDeployment =
                throw VerifierException.EngineUnavailable("no WebView package", EngineUnavailableReason.NO_SANDBOX)
        })
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.ENGINE_UNAVAILABLE), ModelCandidates.checkSnp(entry, capture.key, capture.nonce, deploying).first)
        assertEquals(ListedEnclaveReason.ENGINE_UNAVAILABLE, ReadEnclaveReason.snp(ModelCandidates.Why.ENGINE_UNAVAILABLE))
        assertEquals(CheckFailure(FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.ENGINE_UNAVAILABLE), ReadEnclaveReason.snpFailure(ModelCandidates.Why.ENGINE_UNAVAILABLE))
        val leg = SnpLeg(auth, ModelCandidates.Why.ENGINE_UNAVAILABLE, evidence.report.reportData, null)
        assertFalse(leg.clean)
        val v = leg.dcap.verification as DcapVerification.Failed
        assertTrue(v.isHardFailure && v.localFault)
        assertEquals(DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE, v.couldntCheck)
        assertEquals("snp.localFault", leg.dcap.row)
        assertEquals(ListedEnclaveReason.ENGINE_UNAVAILABLE, RecordDcapVerification(model = v).couldntCheckLine)
    }

    // MARK: - AMD SEV-SNP

    private val capture = LiveDsv41.snpAbliterated
    private val entry = capture.list[0]
    private val evidence = AmdFixtures.evidence(entry)

    @Test fun anSnpFaultBlocksUnderItsOwnLine() {
        val why = ModelCandidates.checkSnp(entry, capture.key, capture.nonce, SnpAuth.Fault("deadline exceeded")).first
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.LOCAL_FAULT), why)
        assertEquals(ListedEnclaveReason.AMD_LOCAL_FAULT, ReadEnclaveReason.snp(ModelCandidates.Why.LOCAL_FAULT))
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofListed(ModelCandidates.Why.LOCAL_FAULT, read = true))
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ListedEnclaveReason.AMD_LOCAL_FAULT))
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ConfidentialSession.DCAP_LOCAL_FAULT))
        val leg = SnpLeg(SnpAuth.Fault("deadline exceeded"), ModelCandidates.Why.LOCAL_FAULT, evidence.report.reportData, null)
        assertFalse(leg.clean)
        assertTrue((leg.dcap.verification as DcapVerification.Failed).localFault)
        assertEquals("snp.localFault", leg.dcap.row)
    }

    /** verify_deployment failing here is a fault, not a boot log that doesn't match; its refusal stays the launch failing. */
    @Test fun aDeploymentFaultIsNotABootLogMismatch() {
        fun with(e: Exception) = SnpAuth.Verified(object : SnpProof {
            override val attestationHex = evidence.attestationHex
            override fun deployment(attestationHex: String, appCompose: String): SnpDeployment = throw e
        })
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.LOCAL_FAULT),
            ModelCandidates.checkSnp(entry, capture.key, capture.nonce, with(VerifierException.DeadlineExceeded())).first)
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG),
            ModelCandidates.checkSnp(entry, capture.key, capture.nonce, with(VerifierException.Rejected("SNP HOST_DATA mismatch"))).first)
    }

    /** AMD's check: a fault in the verifier is SnpAuth.Fault, and a CRL kept from an earlier pass is not dropped for it. */
    @Test fun amdsCheckReportsAFaultAndKeepsWhatItKept() = runTest {
        var fault: VerifierException? = null
        val sdk = TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT, engine = failingAt("verify_snp_report") { fault }.let { e -> { e } })
        assertTrue(sdk.amd.check(evidence, AmdFixtures.CAPTURED_AT) is SnpAuth.Verified)
        assertEquals(3, sdk.answers.asked.size)
        for (f in faults) {
            fault = f
            sdk.launch()   // from the store, as after a restart: a refusal there would drop what is kept
            val outcome = sdk.amd.check(evidence, AmdFixtures.CAPTURED_AT)
            assertTrue("$f: $outcome", outcome is SnpAuth.Fault)
        }
        fault = null
        assertTrue("the kept collateral still verifies, nothing asked again", sdk.amd.check(evidence, AmdFixtures.CAPTURED_AT) is SnpAuth.Verified)
        assertEquals(3, sdk.answers.asked.size)
        fault = VerifierException.Rejected("invalid SNP report signature: signature error")
        assertTrue(sdk.amd.check(evidence, AmdFixtures.CAPTURED_AT) is SnpAuth.Failed)
    }

    // MARK: - bounds (M3, L1)

    @Test fun everyCallHasTheSdksMobileLimits() {
        assertEquals(ai.teemoon.nearai.verifier.VerifierLimits.MOBILE, NearSdkVerifiers.LIMITS)
        assertEquals(15.seconds, NearSdkVerifiers.LIMITS.deadline)
        // the SDK's other defaults stand
        assertEquals(4 shl 20, NearSdkVerifiers.LIMITS.maxInputBytes)
        assertEquals(512, NearSdkVerifiers.LIMITS.maxMemoryPages)
    }

    /** The SDK's own "cannot run here" and "cancelled" (a heap gone at load, a class that does not link, an interrupted call) are local faults. */
    @Test fun theSdksUnavailableAndCancelledAreLocalFaultsNeverAPass() {
        assertEquals(SdkFailure.LOCAL_FAULT, NearSdkVerifiers.classify(VerifierException.Unavailable("the engine cannot load here")))
        assertEquals(SdkFailure.LOCAL_FAULT, NearSdkVerifiers.classify(VerifierException.Cancelled()))
        // an interrupted caller: the real module answers Cancelled, at once, and the outcome is a local fault (a block), never a pass
        Thread.currentThread().interrupt()
        val e = runCatching { NearSdkVerifiers.snpTdx().prepare(evidence.attestationHex) }.exceptionOrNull()
        Thread.interrupted()   // clear it for the next test
        assertTrue("$e", e is VerifierException.Cancelled)
        assertTrue(NearSdkVerifiers.isLocalFault(e!!))
    }

    /**
     * All eight of the module's coded refusals of verify_snp_report, decided one by one, for certificates the phone fetched from AMD and for
     * certificates that came with the report. A list outside its window is revocation unchecked. Of the report itself (its signature, a VLEK
     * or masked report, a revoked chain): evidence. Any other refusal of fetched certificates is about what AMD served. All block. The codes
     * are read on that call alone (round 4, L4): the same words from another call are a plain refusal, evidence.
     */
    @Test fun everyRejectionCodeIsMappedAndReadOnTheSnpReportPathAlone() {
        val messages = mapOf(
            "AMD CRL outside validity period" to RejectionCode.CRL_OUTSIDE_VALIDITY,
            "SEV-VCEK outside validity period" to RejectionCode.CERTIFICATE_OUTSIDE_VALIDITY,
            "VCEK chip ID mismatch" to RejectionCode.VCEK_CHIP_MISMATCH,
            "VCEK TCB mismatch" to RejectionCode.VCEK_TCB_MISMATCH,
            "revoked AMD signing certificate" to RejectionCode.REVOKED,
            "expected an unmasked SNP VCEK report" to RejectionCode.VLEK_OR_MASKED_REPORT,
            "invalid SNP report signature: signature error" to RejectionCode.REPORT_SIGNATURE_INVALID,
            "invalid AMD signature: signature error: verification error" to RejectionCode.CERTIFICATE_SIGNATURE_INVALID)
        assertEquals("a code nobody decided", RejectionCode.entries.toSet(), messages.values.toSet())
        val reports = setOf(RejectionCode.REVOKED, RejectionCode.VLEK_OR_MASKED_REPORT, RejectionCode.REPORT_SIGNATURE_INVALID)
        fun failed(message: String) = NearAIException.fromVerifierCall(VerifierException.Rejected(message)) as NearAIException
        for ((message, code) in messages) {
            assertEquals(message, code, VerifierException.Rejected(message).code)
            assertEquals(message, code, failed(message).rejectionCode)
            for (attached in listOf(false, true)) {
                val want = when {
                    code == RejectionCode.CRL_OUTSIDE_VALIDITY -> SnpAuth.RevocationUnchecked(message)
                    attached || code in reports -> SnpAuth.Failed(message)
                    else -> SnpAuth.CollateralUnusable(message)
                }
                assertEquals("$message, attached $attached", want, NearSdkAmd.refused(failed(message), attached))
            }
            assertEquals("off that path, $message is a plain refusal", SdkFailure.EVIDENCE, NearSdkVerifiers.classify(VerifierException.Rejected(message)))
        }
        // a refusal without a code, and one that merely contains the words
        assertEquals(SnpAuth.CollateralUnusable("invalid PEM certificate"), NearSdkAmd.refused(failed("invalid PEM certificate"), attached = false))
        assertEquals(SnpAuth.Failed("invalid PEM certificate"), NearSdkAmd.refused(failed("invalid PEM certificate"), attached = true))
        assertFalse(NearSdkAmd.refused(failed("not the AMD CRL outside validity period"), attached = false) is SnpAuth.RevocationUnchecked)
        assertEquals(SdkFailure.EVIDENCE, NearSdkVerifiers.classify(VerifierException.Check("policy.debug_enabled")))
        // a dcap refusal with those words is no revocation outcome: a refusal, evidence
        assertEquals(DcapOutcome.VerifyFailed("AMD CRL outside validity period"), runBlocking { kitQuoteFailing(VerifierException.Rejected("AMD CRL outside validity period")) }.first)
    }

    /** A check nobody waits for any more stops: the one verification worker is free for the next chat at once, not at the deadline. */
    @Test fun aCancelledCheckFreesTheVerificationWorker() = runBlocking {
        val entered = CountDownLatch(1)
        val first = async(kotlinx.coroutines.Dispatchers.IO) { DcapVerifier(TestSdk(KitFixtures.StubHttp(), KitFixtures.nowSecs, engine = failingAt("verify") {
            entered.countDown(); Thread.sleep(60_000); null }.let { e -> { e } }).tdx).check(KitFixtures.quoteHex) }
        assertTrue("the first check reached the engine", entered.await(10, TimeUnit.SECONDS))
        first.cancel()
        val next = withTimeout(5_000) { DcapVerifier(kitQuotes()).check(KitFixtures.quoteHex) }
        assertTrue("$next", next is DcapOutcome.Verified)
    }
}
