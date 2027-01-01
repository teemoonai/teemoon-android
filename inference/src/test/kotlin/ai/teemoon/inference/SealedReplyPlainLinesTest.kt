// Plain lines between a sealed reply's end and [DONE] are nobody's word: a reply hash that does not fit then says nothing.
package ai.teemoon.inference

import ai.teemoon.confidential.ResponseVerification
import org.junit.Assert.assertEquals
import org.junit.Test

class SealedReplyPlainLinesTest {
    @Test fun aReplyHashThatPlainLinesCanExplainReadsAsNoSignature() {
        fun verdict(onlyResponse: Boolean) = ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("", onlyResponse))
        val unavailable = ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable)
        assertEquals(unavailable, SealedReplyReads.heard(verdict(onlyResponse = true), saidMore = true))
        assertEquals(verdict(onlyResponse = true), SealedReplyReads.heard(verdict(onlyResponse = true), saidMore = false))
        assertEquals("another request stays wrong", verdict(onlyResponse = false), SealedReplyReads.heard(verdict(onlyResponse = false), saidMore = true))
    }
}
