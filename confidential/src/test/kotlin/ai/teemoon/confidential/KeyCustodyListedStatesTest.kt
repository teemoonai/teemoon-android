// ports: teemoonTests/KeyCustodyListedStatesTests.swift (iOS v1.3.0; : no read report at all is unfinished, never checked or failed)
// ports: teemoonTests/KeyCustodyListedStatesTests.swift (iOS v1.3.0; aListedCheckStillMissingAtTheDeadlineReadsUnfinished)
// ports: teemoonTests/KeyCustodyListedStatesTests.swift (iOS v1.3.0; design review: theSealedMarkFollowsTheListedEnclaves)
// ports: teemoonTests/KeyCustodyListedStatesTests.swift (iOS v1.3.0; 1.1.1 audit A4: the scopes argument); (iOS v1.3.0; 1.1.1 audit A7, read of 6acca8f3: theGPUVerdictIsAListedCheck, the gpu argument); before that
//
// Audit 1.1.1 A7: "teemoon checked every enclave near.ai listed" only when the list was read and every entry passed,
// DCAP included. Card key-custody-listed-states v2 (approved 2026-11-19): five states, everyday = expert, no "chips".
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyCustodyListedStatesTest {
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    private fun record(results: List<ModelCandidates.Result>?, listFailed: Boolean = false) =
        AttestationRecord.preview.copy(modelCandidates = results?.let(ModelCandidatesTest::listedFor), modelCandidatesListFailed = listFailed,
            // The read enclave is the first listed: the SDK's rule (readInstanceUnlisted)
            gpuNodeReport = results?.let { SendGateRuleTest().readReport("i0") })

    private fun dcap(listed: List<DcapVerification>) = RecordDcapVerification(model = upToDate, listed = listed)

    @Test fun everyStateFromWhatTeemoonKnows() {
        val clean = listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean)
        assertEquals(KeyCustodyCopy.Listed.CHECKED, KeyCustodyCopy.listed(record(clean), dcap(listOf(upToDate, upToDate)), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.LIST_FAILED, KeyCustodyCopy.listed(record(null, listFailed = true), dcap(emptyList()), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.CHECKING, KeyCustodyCopy.listed(record(clean), null, NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.CHECKING, KeyCustodyCopy.listed(record(null), dcap(emptyList()), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.CHECKING, KeyCustodyCopy.listed(record(clean), dcap(listOf(upToDate)), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(record(clean), dcap(listOf(upToDate, DcapVerification.Unchecked("pcs"))), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.FAILED, KeyCustodyCopy.listed(
            record(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG))), dcap(listOf(upToDate, upToDate)), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.FAILED, KeyCustodyCopy.listed(record(clean), dcap(listOf(upToDate, DcapVerification.Failed("x"))), NrasVerification.Verified, ListedNearScopeTest.clean(2)))
    }

    /**
     * 1.1.2 (iOS, aReadEnclaveNearAIDoesntListNeverReadsChecked; audit trust1d): every entry passing never reads "checked every enclave" when the
     * read enclave isn't one of them, or its report names none: that blocks the send (3fddf63a), so the key-custody line says a check failed. No report
     * at all is an outage (iOS): unfinished, never checked and never failed.
     */
    @Test fun aReadEnclaveNearAIDoesntListNeverReadsChecked() {
        val d = dcap(listOf(upToDate, upToDate))
        val unreached = record(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean)).copy(gpuNodeReport = null)
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(unreached, d, NrasVerification.Verified, ListedNearScopeTest.clean(2)))
        for (read in listOf(SendGateRuleTest().readReport("i9"), SendGateRuleTest().readReport(null), SendGateRuleTest().readReport(""))) {
            val r = record(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean)).copy(gpuNodeReport = read)
            assertEquals(KeyCustodyCopy.Listed.FAILED, KeyCustodyCopy.listed(r, d, NrasVerification.Verified, ListedNearScopeTest.clean(2)))
            assertEquals("a failure needs no other input", KeyCustodyCopy.Listed.FAILED, KeyCustodyCopy.listed(r, null, null, null))
        }
        val listed = record(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean)).copy(gpuNodeReport = SendGateRuleTest().readReport("i1"))
        assertEquals(KeyCustodyCopy.Listed.CHECKED, KeyCustodyCopy.listed(listed, d, NrasVerification.Verified, ListedNearScopeTest.clean(2)))
    }

    /** Audit read of 6acca8f3: the GPU verdict is one of the listed checks too (A3 covers every listed enclave). */
    @Test fun theGpuVerdictIsAListedCheck() {
        val r = record(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean)); val d = dcap(listOf(upToDate, upToDate))
        assertEquals(KeyCustodyCopy.Listed.FAILED, KeyCustodyCopy.listed(r, d, NrasVerification.Failed("NVIDIA rejected the evidence"), ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(r, d, NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT), ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(r, d, NrasVerification.Inconclusive("NRAS unreachable"), ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.CHECKING, KeyCustodyCopy.listed(r, d, null, ListedNearScopeTest.clean(2)))
        assertEquals(KeyCustodyCopy.Listed.CHECKED, KeyCustodyCopy.listed(r, d, NrasVerification.Verified, ListedNearScopeTest.clean(2)))
    }

    @Test fun aListThatDidNotLoadNeverReadsChecked() {
        val input = TrustVerdict.Input(attestationState = AttestationState.OK, e2eeKeyBound = true, listedEnclaves = KeyCustodyCopy.Listed.LIST_FAILED)
        val sealed = TrustVerdict.make(input).everydayClaims.first { it.id == "sealed" }
        assertTrue(sealed.part!!.detail, sealed.part.detail.endsWith("teemoon couldn't load near.ai's list of enclaves, so it couldn't check them."))
        assertFalse(sealed.part.detail, sealed.part.detail.contains("checked the hardware and key"))
        assertTrue(KeyCustodyCopy.keyHeldEveryday(KeyCustodyCopy.Listed.LIST_FAILED).endsWith("teemoon couldn't load near.ai's list, so it couldn't check them."))
        assertFalse(KeyCustodyCopy.whoGetsTheKeyExpert(KeyCustodyCopy.Listed.LIST_FAILED).detail.contains("checked the hardware and key"))
    }

    @Test fun theApprovedSentences() {
        // Approved by the maintainer 2026-12-26 ("Use this text"): the first four
        assertEquals("teemoon checked the hardware and key of each enclave near.ai listed.", KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.CHECKED))
        assertEquals("teemoon is checking the enclaves near.ai listed…", KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.CHECKING))
        assertEquals("teemoon couldn't finish checking the enclaves near.ai listed.", KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.UNFINISHED))
        assertEquals("an enclave near.ai listed failed teemoon's check.", KeyCustodyCopy.listedSentence(KeyCustodyCopy.Listed.FAILED))
        assertEquals("teemoon checked the hardware and key of each one near.ai listed.", KeyCustodyCopy.listedTail(KeyCustodyCopy.Listed.CHECKED))
        assertEquals("teemoon couldn't finish checking the ones near.ai listed.", KeyCustodyCopy.listedTail(KeyCustodyCopy.Listed.UNFINISHED))
        assertEquals("near.ai's secure enclaves hold the key", KeyCustodyCopy.keyHeldEverydayTitle)
    }

    @Test fun noKeyCustodyLineSaysChips() {
        for (s in KeyCustodyCopy.Listed.entries) {
            for (line in listOf(KeyCustodyCopy.sealedDetail("d", "m"), KeyCustodyCopy.whoGetsTheKey(s).detail, KeyCustodyCopy.whoGetsTheKeyExpert(s).detail,
                KeyCustodyCopy.keyHeldEveryday(s), KeyCustodyCopy.keyHeldEverydayTitle)) {
                assertFalse(line, line.contains("chip"))
            }
        }
    }

    /** 1.1.1 audit A9-6 (iOS): the expert tail is "doesn't have the private key" (2026-12-26), not "can't decrypt". */
    @Test fun expertTailSaysTheGatewayDoesntHoldTheKey() {
        for (s in KeyCustodyCopy.Listed.entries) {
            val line = KeyCustodyCopy.whoGetsTheKeyExpert(s).detail
            assertTrue(line, line.endsWith(" near.ai's gateway doesn't have the private key."))
            assertFalse(line, line.contains("can't decrypt"))
        }
    }

    /** iOS (design review 2026-11-20): a green mark sat beside "teemoon is checking / couldn't load / couldn't finish ...". The sealed row takes [TrustVerdict.sealedStatus]. */
    @Test fun theSealedMarkFollowsTheListedEnclaves() {
        val expected = listOf(KeyCustodyCopy.Listed.CHECKED to TrustClaim.Status.OK, KeyCustodyCopy.Listed.CHECKING to TrustClaim.Status.PENDING,
            KeyCustodyCopy.Listed.LIST_FAILED to TrustClaim.Status.ALERT, KeyCustodyCopy.Listed.UNFINISHED to TrustClaim.Status.ALERT,
            KeyCustodyCopy.Listed.FAILED to TrustClaim.Status.FAIL)
        for ((listed, status) in expected) {
            assertEquals("$listed", status, TrustVerdict.sealedStatus(hardwareChecksPending = false, listed = listed))
            val row = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, e2eeKeyBound = true, listedEnclaves = listed))
                .everydayClaims.first { it.id == "sealed" }
            assertEquals("sealed row, $listed", status, row.status)
        }
        assertEquals(TrustClaim.Status.PENDING, TrustVerdict.sealedStatus(hardwareChecksPending = true, listed = KeyCustodyCopy.Listed.CHECKED))
        assertEquals(TrustClaim.Status.FAIL, TrustVerdict.sealedStatus(hardwareChecksPending = true, listed = KeyCustodyCopy.Listed.FAILED))
    }

    /**
     * iOS (A7 read): once the verdict deadline passed the send ask says the checks didn't finish, so a listed check
     * still unanswered must not read "teemoon is checking..." beside it.
     */
    @Test fun aListedCheckStillMissingAtTheDeadlineReadsUnfinished() {
        val r = record(listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean)); val d = dcap(listOf(upToDate, upToDate))
        val clean2 = ListedNearScopeTest.clean(2)
        val missing = listOf(
            listOf(null, NrasVerification.Verified, clean2), listOf(dcap(listOf(upToDate)), NrasVerification.Verified, clean2),
            listOf(d, null, clean2), listOf(d, NrasVerification.Verified, null), listOf(d, NrasVerification.Verified, ListedNearScopeTest.clean(1)))
        for (m in missing) {
            @Suppress("UNCHECKED_CAST")
            val (dc, gpu, scopes) = Triple(m[0] as RecordDcapVerification?, m[1] as NrasVerification?, m[2] as List<NearTrustScope>?)
            assertEquals(KeyCustodyCopy.Listed.CHECKING, KeyCustodyCopy.listed(r, dc, gpu, scopes))
            assertEquals("$m", KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(r, dc, gpu, scopes, deadlinePassed = true))
        }
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(record(null), null, null, null, deadlinePassed = true))
        // What arrived still decides: the deadline never turns a pass or a failure into "couldn't finish".
        assertEquals(KeyCustodyCopy.Listed.CHECKED, KeyCustodyCopy.listed(r, d, NrasVerification.Verified, clean2, deadlinePassed = true))
        assertEquals(KeyCustodyCopy.Listed.FAILED, KeyCustodyCopy.listed(r, d, NrasVerification.Failed("x"), null, deadlinePassed = true))
        assertEquals(KeyCustodyCopy.Listed.LIST_FAILED, KeyCustodyCopy.listed(record(null, listFailed = true), null, null, null, deadlinePassed = true))

        fun summary(passed: Boolean) = AttestationSummary(attestation = r, state = AttestationState.OK, timedOut = false, provider = null, lastRequestUsedE2EE = true,
            lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0, attestationFetchFailed = false,
            dcapVerification = d, nrasVerification = null, listedTrustScopes = clean2, deadlinePassed = passed)
        fun sealed(s: AttestationSummary) = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, e2eeKeyBound = true, listedEnclaves = s.listedEnclaves))
            .everydayClaims.first { it.id == "sealed" }
        assertEquals(KeyCustodyCopy.Listed.CHECKING, summary(false).listedEnclaves)
        assertEquals(TrustClaim.Status.PENDING, sealed(summary(false)).status)
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, summary(true).listedEnclaves)
        val row = sealed(summary(true))
        assertEquals(TrustClaim.Status.ALERT, row.status)
        assertTrue(row.part!!.detail, row.part.detail.endsWith("teemoon couldn't finish checking the enclaves near.ai listed."))
        assertFalse(row.part.detail, row.part.detail.contains("is checking"))
    }
}
