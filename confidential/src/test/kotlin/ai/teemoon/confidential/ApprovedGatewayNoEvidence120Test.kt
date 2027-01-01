// ports: teemoon/Confidential/GatewayTLS.swift (GatewayNoEvidence) (iOS v1.3.2; iOS release/1.1.1; in 1.2.0 per iOS's 1.2.0 spec)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Rule 7's final wording, approved; iOS
 * 645fc032 carries the same three strings. The choices are the existing "send anyway" / "don't send".
 */
class ApprovedGatewayNoEvidence120Test {
    @Test fun ruleSevenLines() {
        assertEquals("teemoon couldn't check near.ai's gateway.", GatewayNoEvidence.REASON_LINE)
        assertEquals("couldn't check near.ai's gateway", GatewayNoEvidence.TITLE)
        assertEquals("your message would still be sealed to the model's enclave key, but teemoon couldn't get near.ai's gateway proof, so the connection carrying it isn't locked to near.ai's gateway.",
            GatewayNoEvidence.MESSAGE)
    }
}
