// ports: teemoon/Presentation/SendChoices.swift (KeyRejectedCopy) (iOS v1.2.0)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.1.2 final wording for a rejected near.ai key: approved by the maintainer 2026-11-26 ("Go", typed in the android session); iOS ships the same. */
class ApprovedKeyRejected112Test {
    @Test fun keyRejectedLines() {
        assertEquals("near.ai rejected this key, so teemoon couldn't check its enclaves.", TrustScopeText.KeyRejected.REASON)
        assertEquals("near.ai rejected this key", TrustScopeText.KeyRejected.ASK_TITLE)
        assertEquals(
            "near.ai didn't accept the api key saved for this setup, so teemoon couldn't check its enclaves and nothing is sent. fix the key and teemoon checks again.",
            TrustScopeText.KeyRejected.ASK_MESSAGE)
        assertEquals("fix key", TrustScopeText.KeyRejected.FIX_KEY)
    }
}
