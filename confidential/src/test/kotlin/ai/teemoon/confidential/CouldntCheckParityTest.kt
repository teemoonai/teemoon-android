// protects (security review of, 2026-12-19; iOS is changing to match): a check that couldn't be done is never said as failed
// hardware, and it still blocks. AMD's revocation list or a certificate the phone fetched from AMD that can't be used, Intel's
// revocation list outside its window, and the verifier failing on this phone each read as couldn't-check: a flag, not a failure,
// in the run and the summary; the session's line names the check that couldn't be done, alone or mixed; no SDK text reaches a
// user-visible reason; every SDK exception is decided one by one; Intel and AMD say "on this phone" alike.
package ai.teemoon.confidential

import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CouldntCheckParityTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val capture = LiveDsv41.snpAbliterated

    // MARK: - 1. AMD's list or the phone's AMD certificates, bad for anything but the window

    /** The real module, on what AMD served: an unreadable list and a VCEK whose signature fails are AMD's, not the enclave's. */
    @Test fun aBadListOrAFetchedCertificateIsCollateralNotEvidence() = runTest {
        val evidence = AmdFixtures.evidence(capture.list[0])
        suspend fun check(kds: CollateralHttpClient) = TestSdk(kds, AmdFixtures.CAPTURED_AT).amd.check(evidence, AmdFixtures.CAPTURED_AT)
        // one zero byte for the list: the module's DER parser refuses it, uncoded (it read as the enclave failing until the review)
        val zeroList = check(KdsFixtures(crl = { byteArrayOf(0) }))
        assertTrue("$zeroList", zeroList is SnpAuth.CollateralUnusable)
        // the list's signature broken: "invalid AMD signature" (coded); the certificates were fetched, so it is the collateral's
        val signed = AmdFixtures.crl.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertTrue(check(KdsFixtures(crl = { signed })) is SnpAuth.CollateralUnusable)
        // a VCEK from AMD with a byte changed in its body: its signature fails
        val badVcek = KdsFixtures(vcek = { chip -> AmdFixtures.vcek(chip).copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() } })
        assertTrue(check(badVcek) is SnpAuth.CollateralUnusable)
        // and the same collateral, good, still verifies
        assertTrue(check(KdsFixtures()) is SnpAuth.Verified)
    }

    @Test fun unusableCollateralBlocksUnderItsOwnLineAndNeverBlamesTheEnclave() {
        val auth = SnpAuth.CollateralUnusable("unknown/unsupported ASN.1 DER tag: 0x00 at DER byte 1")
        val why = ModelCandidates.checkSnp(capture.list[0], capture.key, capture.nonce, auth).first
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.COLLATERAL_UNUSABLE), why)
        assertEquals(ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE, ReadEnclaveReason.snp(ModelCandidates.Why.COLLATERAL_UNUSABLE))
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofListed(ModelCandidates.Why.COLLATERAL_UNUSABLE, read = false))
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE))
        val leg = SnpLeg(auth, ModelCandidates.Why.COLLATERAL_UNUSABLE, null, null)
        assertEquals("snp.collateral.unusable", leg.dcap.row)
        val v = leg.dcap.verification as DcapVerification.Failed
        assertTrue("it blocks", v.isHardFailure)
        assertEquals(DcapVerification.CouldntCheck.AMD_COLLATERAL, v.couldntCheck)
        assertFalse("no SDK text in the reason", v.reason.contains("ASN.1"))
    }

    // MARK: - 2. Intel's revocation list outside its window

    @Test fun anExpiredIntelListIsRevocationUncheckedNotAFailedQuote() = runTest {
        // dcap.wasm's own words for it, at a time past the kit's documents (NearSdkDcapKitTest's first negative)
        val sdk = TestSdk(KitFixtures.StubHttp(), 1_846_886_400)
        val outcome = DcapVerifier(sdk.tdx).check(KitFixtures.quoteHex)
        val expired = outcome.logDetail!!
        assertTrue(expired, "CrlExpired {" in expired)
        assertEquals(DcapOutcome.RevocationUnchecked(expired), outcome)
        assertEquals("dcap.crl.stale", outcome.row)
        val v = outcome.verification as DcapVerification.Failed
        assertTrue("it blocks", v.isHardFailure)
        assertEquals(DcapVerification.CouldntCheck.INTEL_REVOCATION, v.couldntCheck)
        DcapVerifier(sdk.tdx).check(KitFixtures.quoteHex)
        assertEquals("the collateral is dropped so the next check fetches it again", 8, sdk.answers.asked.size)
        assertEquals(ConfidentialSession.INTEL_CRL_STALE, RecordDcapVerification(model = v).couldntCheckLine)
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ConfidentialSession.INTEL_CRL_STALE))
        // the bare form, at a time past the list (the module's other spelling), and nothing else
        assertTrue(NearSdkVerifiers.intelCrlExpired(VerifierException.Rejected("CrlExpired { time: UnixTime(1798761600), next_update: UnixTime(1775215317) }")))
        assertFalse(NearSdkVerifiers.intelCrlExpired(VerifierException.Rejected("TCBInfo expired")))
        assertFalse(NearSdkVerifiers.intelCrlExpired(VerifierException.Trap("CrlExpired {")))
    }

    // MARK: - 3. the run and the summary: couldn't-check is a flag

    @Test fun aCouldntCheckQuoteIsAFlagInTheRunNotAFailure() {
        for (failed in listOf(DcapOutcome.LocalFault("deadline exceeded").verification, DcapOutcome.RevocationUnchecked("CrlExpired {").verification)) {
            val s = summary(RecordDcapVerification(gateway = failed))
            val steps = s.verificationRun.flatMap { it.steps }.filter { it.label == "hardware quote" }
            assertTrue("$steps", steps.isNotEmpty() && steps.all { it.status == RunStepStatus.FLAG })
            assertEquals(StepState.UNCHECKED, s.dcapState)
        }
        // evidence stays a failure
        val s = summary(RecordDcapVerification(gateway = DcapVerification.Failed("Signature is invalid for tcb_info")))
        assertTrue(s.verificationRun.flatMap { it.steps }.filter { it.label == "hardware quote" }.all { it.status == RunStepStatus.FAIL })
        assertEquals(StepState.STUCK, s.dcapState)
    }

    private fun summary(dcap: RecordDcapVerification) = AttestationSummary(
        attestation = AttestationRecord.preview, state = AttestationState.DEGRADED, timedOut = false, provider = ai.teemoon.providers.Provider.nearAI,
        lastRequestUsedE2EE = null, lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0,
        attestationFetchFailed = false, imageProvenance = null, dcapVerification = dcap, nrasVerification = null, tlsAttestation = null,
        modelLayerVerification = null, degradeIsHardFailure = true)

    // MARK: - 4. the session's line for mixed cases

    @Test fun theLineNamesWhatCouldntBeCheckedAloneOrMixedAndEvidenceWins() {
        val intelFault = DcapOutcome.LocalFault("deadline exceeded").verification
        val amdFault = DcapOutcome.SnpLocalFault("trap").verification
        val amdStale = DcapOutcome.SnpRevocationUnchecked("AMD CRL outside validity period").verification
        val amdBad = DcapOutcome.SnpCollateralUnusable("invalid PEM certificate").verification
        val intelStale = DcapOutcome.RevocationUnchecked("CrlExpired {").verification
        val evidence = DcapVerification.Failed("Signature is invalid for qe_report in quote")
        // a listed AMD entry with a stale list: until the review it was not a local fault, so it read "an enclave failed"
        assertEquals(ListedEnclaveReason.AMD_CRL_STALE, RecordDcapVerification(listed = listOf(amdStale)).couldntCheckLine)
        assertEquals(ListedEnclaveReason.AMD_CRL_STALE, RecordDcapVerification(gateway = intelFault, listed = listOf(amdStale)).couldntCheckLine)
        assertEquals(ConfidentialSession.INTEL_CRL_STALE, RecordDcapVerification(gateway = intelStale, listed = listOf(amdStale, amdFault)).couldntCheckLine)
        assertEquals(ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE, RecordDcapVerification(gateway = intelFault, listed = listOf(amdBad)).couldntCheckLine)
        assertEquals(ListedEnclaveReason.AMD_LOCAL_FAULT, RecordDcapVerification(listed = listOf(amdFault, amdFault)).couldntCheckLine)
        assertEquals(ConfidentialSession.DCAP_LOCAL_FAULT, RecordDcapVerification(gateway = intelFault, listed = listOf(amdFault)).couldntCheckLine)
        // any evidence among them: no couldn't-check line, evidence's line speaks
        assertNull(RecordDcapVerification(gateway = intelFault, model = evidence, listed = listOf(amdStale)).couldntCheckLine)
        assertNull(RecordDcapVerification(gateway = intelFault).copy(listed = listOf(DcapOutcome.SnpRefused("invalid SNP report signature").verification)).couldntCheckLine)
        assertNull(RecordDcapVerification(gateway = DcapVerification.Unchecked("collateral: timeout")).couldntCheckLine)
        // every one blocks: a hard failure each
        for (v in listOf(intelFault, amdFault, amdStale, amdBad, intelStale)) assertTrue("$v", v.isHardFailure)
    }

    // MARK: - 5. no SDK text in a user-visible reason

    @Test fun theSdksWordsStayInTheLogAndTheDetail() {
        val detail = "unreachable: wasm trap at func_675"
        for (o in listOf(DcapOutcome.LocalFault(detail), DcapOutcome.SnpLocalFault(detail), DcapOutcome.SnpRevocationUnchecked(detail),
                DcapOutcome.SnpCollateralUnusable(detail), DcapOutcome.RevocationUnchecked(detail))) {
            val reason = (o.verification as DcapVerification.Failed).reason
            assertFalse("$o: $reason", reason.contains(detail) || reason.contains("func_675"))
            assertEquals(detail, o.logDetail)
            val record = RecordDcapVerification(gateway = o.verification)
            assertFalse(record.failureReason!!, record.failureReason!!.contains("func_675"))
        }
    }

    // MARK: - 6. every SDK exception decided

    @Test fun everySdkExceptionIsDecidedOneByOne() {
        val local = listOf(VerifierException.Unavailable("x"), VerifierException.CalledOnMainThread(),
            VerifierException.EngineUnavailable("x", ai.teemoon.nearai.verifier.EngineUnavailableReason.NO_SANDBOX), VerifierException.Cancelled(), VerifierException.DeadlineExceeded(),
            VerifierException.MemoryLimitExceeded(), VerifierException.Trap("x"), VerifierException.InvalidOutput("x"),
            VerifierException.ModuleHashMismatch("m", "a", "b"), VerifierException.UnexpectedImports(listOf("x")), VerifierException.OutputTooLarge(1),
            // refused before any module ran: the phone's limit, or the collateral teemoon assembled: not the node's evidence
            VerifierException.InputTooLarge(1, 2), VerifierException.InvalidInput("collateral is not one QuoteCollateralV3 JSON object"))
        for (e in local) assertEquals("$e", SdkFailure.LOCAL_FAULT, NearSdkVerifiers.classify(e))
        for (e in listOf(VerifierException.Rejected("invalid SNP report signature"), VerifierException.Check("policy.debug_enabled")))
            assertEquals("$e", SdkFailure.EVIDENCE, NearSdkVerifiers.classify(e))
        // teemoon's own glue refusing the SDK's answer is evidence
        assertEquals(SdkFailure.EVIDENCE, NearSdkVerifiers.classify(SnpException(NearSdkSnp.CLAIMS_DIFFER)))
        // every subclass the SDK has is among the cases above: a new one fails here (and the `when` refuses to compile)
        val decided = (local + listOf(VerifierException.Rejected("x"), VerifierException.Check("x"))).map { it.javaClass.name }.toSet()
        val all = VerifierException::class.java.declaredClasses.filter { VerifierException::class.java.isAssignableFrom(it) }.map { it.name }.toSet()
        assertEquals(all, decided)
    }

    // MARK: - 7. "on this phone", Intel and AMD alike

    @Test fun intelAndAmdSayOnThisPhoneAlike() {
        assertEquals("couldn't check this Intel hardware quote on this phone.", ConfidentialSession.DCAP_LOCAL_FAULT)
        assertEquals("teemoon couldn't check AMD's hardware report.", ListedEnclaveReason.AMD_LOCAL_FAULT)
        assertTrue(DcapOutcome.SNP_LOCAL_FAULT_REASON.endsWith("on this phone"))
        assertTrue(ConfidentialSession.DCAP_LOCAL_FAULT_REASON.endsWith("on this phone"))
    }

    // MARK: - the failed check's kind is typed where the line is chosen

    /** No main code reads a kind back off a reason line: FailedCheck.ofLine is the kit vectors' map, called from FailedCheck.kt's own docs only. */
    @Test fun noKindIsReadBackOffTheCopy() {
        val main = java.io.File("src/main/kotlin")
        assertTrue("run from the module dir", main.isDirectory)
        val callers = main.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
            .filter { f -> f.readLines().any { l -> l.contains("ofLine(") && !l.trimStart().startsWith("*") && !l.trimStart().startsWith("//") && !l.contains("fun ofLine(") } }
            .map { it.name }.toList()
        assertEquals(emptyList<String>(), callers)
    }

}
