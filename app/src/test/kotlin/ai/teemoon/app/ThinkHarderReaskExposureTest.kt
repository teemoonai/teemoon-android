// ports: teemoonTests/IncidentExposureTests.swift (iOS v1.2.0; IncidentExposureReaskTests.aSealedQuestionReaskedAfterTheWindowIsStillMarked;
//        the fix, iOS ChatViewModel.restampIfReasked (iOS v1.2.0), merged into release/1.1.2 at 6ede87df)
//
// Audit 1.2.0 LOW (2026-12-09): Think Harder restamped the question to the re-ask, so a question sent sealed inside an incident window
// left the window, and the chat went unmarked if the re-ask came after it or went plain.
package ai.teemoon.app

import ai.teemoon.chat.IncidentExposure
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.inference.ReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ThinkHarderReaskExposureTest {
    private fun date(s: String) = Instant.parse(s).toEpochMilli()
    private val incident = AuditIndex.Incident("closed", "summary", listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window("2026-11-06", "2026-11-08"))
    private val afterWindow = date("2026-11-20T10:00:00Z")
    private val now = date("2026-12-01T00:00:00Z")

    @Test fun aSealedQuestionReaskedAfterTheWindowIsStillMarked() {
        for (reaskSealed in listOf(true, false)) {
            val question = ChatMessage("user", "q", id = "m-1", createdAtMs = date("2026-11-07T10:00:00Z"), isE2EE = true)
            val restamped = question.copy(createdAtMs = restampIfReasked(question, ReasoningEffort.THINK_HARDER, afterWindow))
            val reply = ChatMessage("assistant", "a", id = "a-1", createdAtMs = afterWindow + 20_000, isE2EE = reaskSealed)
            assertTrue("$reaskSealed: the re-ask keeps the original send's sealed flag", restamped.isE2EE)
            assertEquals("$reaskSealed: the re-ask keeps the original send's time", date("2026-11-07T10:00:00Z"), restamped.createdAtMs)
            val result = IncidentExposure.exposure(listOf(restamped, reply).map { IncidentExposure.Turn(it.role, it.createdAtMs, it.isE2EE) }, listOf(incident), now)
            assertTrue("$reaskSealed", result.affected)
            assertEquals("$reaskSealed", listOf(0, 1), result.marked)
        }
    }

    /** A plain question is restamped as before: Think Harder asks again now (iOS, the maintainer 2026-10-19). */
    @Test fun aPlainQuestionIsRestamped() {
        val question = ChatMessage("user", "q", id = "m-1", createdAtMs = date("2026-11-07T10:00:00Z"))
        assertEquals(afterWindow, restampIfReasked(question, ReasoningEffort.THINK_HARDER, afterWindow))
        assertEquals("a plain retry keeps its time", question.createdAtMs, restampIfReasked(question, ReasoningEffort.CHAT_DEFAULT, afterWindow))
    }
}
