// ports: teemoonTests/E2EEV3TransportTests.swift (theSessionRemembersTheVersionOfTheLastSealedRequest) (iOS v1.3.2)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Final wording of the expert view's E2EE version row: "encryption · near.ai E2EE v3", in
 * 1.1.1's label · value style. iOS pins the same string. A change needs a new approval.
 */
class ApprovedE2EEVersionRow112Test {
    @Test fun theRowReadsExactlyTheApprovedWording() {
        assertEquals("encryption · near.ai E2EE v3", E2EEVersionCopy.expertLine("3"))
        assertNull(E2EEVersionCopy.expertLine(null))
    }
}
