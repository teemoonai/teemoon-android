// ports: teemoonTests/ApprovedWording112Tests.swift (iOS v1.2.0; ApprovedWording112EnclaveTests.enclaveLines, and trustStrings' enclaveFailed;
//        the other trustStrings rows are KeyCustodyListedStatesTest, TrustScopeLineTest and TrustVerdictTest, 5419869b)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.1.2 final wording: approved by the maintainer 2026-11-26 ("All ok" and "Text ok", android session); iOS ships the same. */
class ApprovedWording112Test {
    @Test fun enclaveLines() {
        assertEquals("an enclave near.ai lists for this model failed verification.", ListedEnclaveReason.ENCLAVE_FAILED)
        assertEquals("this enclave isn't on near.ai's list for this model, so teemoon won't send to it.", ReadEnclaveReason.NOT_LISTED)
        assertEquals("near.ai didn't send this enclave's boot record, so teemoon can't check how it started. nothing is sent.",
            TrustScopeText.BOOT_RECORD_MISSING_BANNER)
    }

    /** iOS readScopeReason(TrustScope(binding: .bound, boot: …)); Android's read-scope line is [NearTrustScope.hardBreakReason]. */
    @Test fun aMissingBootRecordIsNotAMismatch() {
        fun scope(boot: BootLogReplay) = NearTrustScope(DeployLogBinding.Bound, boot, null, emptyList(), LauncherIndex.NotChecked)
        assertEquals(TrustScopeText.BOOT_RECORD_MISSING_BANNER, scope(BootLogReplay.Absent).hardBreakReason)
        assertEquals("a real mismatch keeps its own line", NearTrustScope.BOOT_LOG_BROKEN,
            scope(BootLogReplay.Mismatch(BootLogReplay.What.RTMR3)).hardBreakReason)
    }
}
