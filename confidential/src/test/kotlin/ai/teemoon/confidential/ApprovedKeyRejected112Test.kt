// ports: teemoon/Presentation/SendChoices.swift (KeyRejectedCopy) (iOS v1.3.2)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.1.2 final wording for a rejected near.ai key: approved; iOS ships the same. */
class ApprovedKeyRejected112Test {
    @Test fun keyRejectedLines() {
        assertEquals("near.ai rejected this key, so teemoon couldn't check its enclaves.", TrustScopeText.KeyRejected.REASON)
        assertEquals("near.ai rejected this key", TrustScopeText.KeyRejected.ASK_TITLE)
        assertEquals(
            "near.ai rejected your saved API key. teemoon couldn't check near.ai's secure enclaves, so nothing was sent. update the key to check again.",
            TrustScopeText.KeyRejected.ASK_MESSAGE)
        assertEquals("fix key", TrustScopeText.KeyRejected.FIX_KEY)
    }
}
