// ports: teemoonTests/E2EEV3TransportTests.swift (theSessionRemembersTheVersionOfTheLastSealedRequest) (iOS v1.2.0)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Final wording of the expert view's E2EE version row: the maintainer in pm, 2026-11-29 (private notes), "encryption · near.ai E2EE v3", in
 * 1.1.1's label · value style. iOS pins the same string. A change is a new go.
 */
class ApprovedE2EEVersionRow112Test {
    @Test fun theRowReadsExactlyTheApprovedWording() {
        assertEquals("encryption · near.ai E2EE v3", E2EEVersionCopy.expertLine("3"))
        assertNull(E2EEVersionCopy.expertLine(null))
    }
}
