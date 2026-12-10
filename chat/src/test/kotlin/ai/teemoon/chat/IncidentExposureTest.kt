// ports: teemoonTests/IncidentExposureTests.swift (iOS v1.2.0; IncidentExposureRuleTests, IncidentExposureOrderTests; iOS feature/exposure-filter)
package ai.teemoon.chat

import ai.teemoon.confidential.AuditIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

class IncidentExposureTest {
    private fun date(s: String) = Instant.parse(s).toEpochMilli()
    private val now = date("2026-11-25T12:00:00Z")
    private fun w(from: String, to: String?) = AuditIndex.Incident.Window(from, to)
    private fun incident(vararg scope: Pair<String, String>, from: String = "2026-11-06", to: String? = "2026-11-08", status: String = "closed") =
        AuditIndex.Incident(status, null, scope.map { AuditIndex.Incident.Scope(it.first, it.second) }, w(from, to), null)
    private val sealedTurn = listOf(IncidentExposure.Turn("user", date("2026-11-07T10:00:00Z"), true), IncidentExposure.Turn("assistant", date("2026-11-07T10:00:20Z"), true))

    @Test fun theWidenedWindowOfNovember6To8() {
        val win = IncidentExposure.window(w("2026-11-06", "2026-11-08"), now)!!
        assertEquals(date("2026-11-05T10:00:00Z"), win.fromMs)
        assertTrue(date("2026-11-09T11:59:59Z") in win)
        assertFalse(date("2026-11-09T12:00:00Z") in win)
        assertFalse(date("2026-11-05T09:59:59Z") in win)
    }

    @Test fun anOpenWindowRunsToNowInclusive() {
        val win = IncidentExposure.window(w("2026-11-20", null), now)!!
        assertTrue(now in win)
        assertFalse(now + 1 in win)
    }

    @Test fun instantBoundsAreTakenExactly() {
        val win = IncidentExposure.window(w("2026-11-06T03:00:00Z", "2026-11-06T04:00:00Z"), now)!!
        assertTrue(date("2026-11-06T03:00:00Z") in win)
        assertTrue(date("2026-11-06T04:00:00Z") in win)
        assertFalse(date("2026-11-06T04:00:01Z") in win)
        assertFalse(date("2026-11-06T02:59:59Z") in win)
    }

    @Test fun anUnreadableWindowMatchesNothing() {
        assertNull(IncidentExposure.window(w("6 Nov", "2026-11-08"), now))
        assertNull(IncidentExposure.window(w("2026-11-06", "soon"), now))
    }

    @Test fun onlyAProviderNearAIScopeMatchesStoredHistory() {
        assertTrue(IncidentExposure.matchesStoredHistory(incident("provider" to "nearai")))
        assertTrue(IncidentExposure.matchesStoredHistory(incident("model" to "x", "provider" to "nearai")))
        assertFalse(IncidentExposure.matchesStoredHistory(incident("model" to "zai-org/GLM-5.3-Flash")))
        assertFalse(IncidentExposure.matchesStoredHistory(incident("image" to "lmsysorg/sglang")))
        assertFalse(IncidentExposure.matchesStoredHistory(incident("provider" to "fireworks")))
        assertFalse(IncidentExposure.matchesStoredHistory(incident()))
    }

    @Test fun anotherProvidersIncidentMarksNothing() =
        assertEquals(IncidentExposure.Result.UNMARKED, IncidentExposure.exposure(sealedTurn, listOf(incident("provider" to "fireworks")), now))

    @Test fun aMixedScopeStillMarksByProvider() =
        assertEquals(IncidentExposure.Result(true, listOf(0, 1)), IncidentExposure.exposure(sealedTurn, listOf(incident("model" to "x", "provider" to "nearai")), now))

    @Test fun statusDoesNotMatter() =
        assertTrue(IncidentExposure.exposure(sealedTurn, listOf(incident("provider" to "nearai", status = "open")), now).affected)

    /** Audit 2026-11-25: the reply is the first assistant row after the sealed user row, over non-turn rows, before any user row. */
    @Test fun theReplyPassesOverSystemRowsAndStopsAtAUserRow() {
        fun t(role: String, s: Int, sealed: Boolean = false) = IncidentExposure.Turn(role, date("2026-11-07T10:00:00Z") + s * 1000L, sealed)
        fun marked(turns: List<IncidentExposure.Turn>) = IncidentExposure.exposure(turns, listOf(incident("provider" to "nearai")), now).marked
        assertEquals(listOf(0, 1, 2, 3), marked(listOf(t("user", 0, true), t("system", 1), t("system", 2), t("assistant", 20), t("assistant", 30))))
        assertEquals(listOf(0), marked(listOf(t("user", 0, true), t("system", 1))))
        assertEquals(listOf(0), marked(listOf(t("user", 0, true), t("system", 1), t("user", 5), t("assistant", 20))))
        assertEquals(listOf(0), marked(listOf(t("user", 0, true), t("user", 5), t("assistant", 20))))
        assertEquals(listOf(0, 1), marked(listOf(t("user", 0), t("assistant", 20, true), t("system", 21), t("assistant", 30))))
    }

    @Test fun theFilterCountsAffectedChats() {
        val hit = IncidentExposure.Result(true, listOf(0))
        assertEquals(IncidentExposure.Filter.Affected(2), IncidentExposure.filter(listOf(hit, IncidentExposure.Result.UNMARKED, hit)))
        assertEquals(IncidentExposure.Filter.QualifiedEmpty, IncidentExposure.filter(listOf(IncidentExposure.Result.UNMARKED)))
        assertEquals(IncidentExposure.Filter.QualifiedEmpty, IncidentExposure.filter(emptyList()))
        assertTrue(IncidentExposure.filter(emptyList()).qualifiedEmpty)
        assertEquals(0, IncidentExposure.filter(emptyList()).count)
    }

    // MARK: conversation order — the Android counterpart of iOS's v5-UUID check

    /** ChatImportWriter's keys: thread "<source>:<chat sourceId>", message "<source>:<chat sourceId>:<message sourceId>". */
    @Test fun importKeyIdsReadAsImportedAndTheRowsTeemoonWritesDoNot() {
        assertTrue(IncidentExposure.wasImported("near:chat:1"))
        assertTrue(IncidentExposure.wasImported("near:chat"))
        assertTrue(IncidentExposure.wasImported("near:c9f2:msg:with:colons"))
        // What teemoon writes: a question "m-<ms>", a reply "a-<ms>" (ChatViewModel), a UUID (ChatRepository), the UI seeds.
        for (id in listOf("m-1793923200000", "a-1793923200001", UUID.randomUUID().toString(), "uitest-fixture-1-0")) assertFalse(id, IncidentExposure.wasImported(id))
        assertFalse(IncidentExposure.wasImported(""))
        assertFalse(IncidentExposure.wasImported(":x"))
        assertFalse(IncidentExposure.wasImported("near:"))
    }

    /** The store sorts by timestamp; an imported row timed after a teemoon row still went first in the request. */
    @Test fun importedRowsGoFirstWhateverTheirTimes() {
        data class R(val id: String, val at: Long, val name: String)
        val rows = listOf(R("m-1", date("2026-11-07T10:00:00Z"), "t1"), R("near:c:2", date("2026-11-20T10:00:01Z"), "i2"),
            R("a-2", date("2026-11-07T10:00:20Z"), "t2"), R("near:c:1", date("2026-11-20T10:00:00Z"), "i1"))
        assertEquals(listOf("i1", "i2", "t1", "t2"), IncidentExposure.conversationOrder(rows, { it.id }, { it.at }).map { it.name })
    }

    @Test fun equalTimesKeepTheStoredOrder() {
        data class R(val id: String, val at: Long, val name: String)
        val rows = listOf(R("m-1", 5, "a"), R("m-2", 5, "b"), R("m-3", 5, "c"))
        assertEquals(listOf("a", "b", "c"), IncidentExposure.conversationOrder(rows, { it.id }, { it.at }).map { it.name })
    }

    @Test fun messagesBecomeTurnsInConversationOrder() {
        val imported = MessageEntity(id = "near:c:1", threadId = "near:c", role = "user", content = "imported", timestamp = date("2026-11-20T10:00:00Z"))
        val sealed = MessageEntity(id = "m-1", threadId = "t", role = "user", content = "sealed", timestamp = date("2026-11-07T10:00:00Z"), isE2EE = true)
        val reply = MessageEntity(id = "a-2", threadId = "t", role = "assistant", content = "reply", timestamp = date("2026-11-07T10:00:20Z"), isE2EE = true)
        assertEquals(
            listOf(IncidentExposure.Turn("user", date("2026-11-20T10:00:00Z"), false), IncidentExposure.Turn("user", date("2026-11-07T10:00:00Z"), true),
                IncidentExposure.Turn("assistant", date("2026-11-07T10:00:20Z"), true)),
            IncidentExposure.turns(listOf(sealed, reply, imported)),
        )
    }
}
