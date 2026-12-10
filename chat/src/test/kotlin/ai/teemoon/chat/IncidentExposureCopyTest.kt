// ports: teemoonTests/IncidentExposureTests.swift, ApprovedWording112Tests.swift (iOS v1.2.0; the open-incident wording pinned and guarded; the entry points pick open vs dated)
// ports: teemoonTests/IncidentExposureTests.swift (iOS v1.2.0; IncidentExposureCopyTests: audit's condition 3, the string guard; the qualifier list, the
//        empty state's pin, rendered literals); before that
// ports: teemoonTests/ApprovedWording112Tests.swift (iOS v1.2.0; ApprovedWording112EnclaveTests.exposureCopy, datesComeFromTheIncidentWindow)
package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import ai.teemoon.confidential.AuditIndex
import org.junit.Test
import java.io.File

/**
 * Audit's condition (3), pinned on every string the filter, badge, divider, incident rows and empty state can show: no
 * string says or implies that an unmarked chat was not exposed. The wording is final (the maintainer 2026-11-26, "Text ok", android session);
 * no screen shows it yet.
 */
class IncidentExposureCopyTest {
    private val banned = listOf("not affected", "not exposed", "safe", "unaffected", "weren't affected", "were not affected")
    private val qualifiers = listOf("encrypted to near.ai", "sealed to near.ai", "encrypted near.ai messages")

    private fun violations(s: String): List<String> {
        val text = s.lowercase().replace('’', '\'')
        val found = banned.filter { text.contains(it) }.toMutableList()
        if (text.contains("no chats") && qualifiers.none { text.contains(it) }) found += "no chats"
        return found
    }

    @Test fun theGuardCatchesEachPhrase() {
        for (phrase in listOf("Not affected", "These chats were not exposed", "Your other chats are safe", "Unaffected", "Other chats weren’t affected", "No chats")) {
            assertFalse(phrase, violations(phrase).isEmpty())
        }
        assertTrue(violations("No chats have messages encrypted to near.ai in the window").isEmpty())
    }

    @Test fun noFilterStringSaysAChatWasNotExposed() { for (s in IncidentExposureCopy.all) assertEquals(s, emptyList<String>(), violations(s)) }

    @Test fun theUnreadableRecordNoteIsWritten() {
        assertTrue(IncidentExposureCopy.UNREADABLE_RECORD.isNotEmpty())
        assertTrue(IncidentExposureCopy.UNREADABLE_RECORD in IncidentExposureCopy.all)
    }

    @Test fun theEmptyStateCarriesTheSealedOnlyQualifier() {
        val d = IncidentExposureCopy.SAMPLE_DATES
        val text = IncidentExposureCopy.emptyState(d).lowercase()
        assertTrue(qualifiers.any { text.contains(it) })
        assertTrue("an empty filter never reads as all clear", text.contains("doesn't mean nothing else was seen"))
        assertTrue(qualifiers.any { IncidentExposureCopy.qualifier(d).lowercase().contains(it) })
    }

    /** Every literal in the copy file is in `all`, so a string added there can't skip the guard. */
    @Test fun everyLiteralInTheCopyFileIsGuarded() {
        val file = File("src/main/kotlin/ai/teemoon/chat/IncidentExposureCopy.kt")
        assertTrue("run from the module dir: ${File(".").absolutePath}", file.isFile)
        val code = file.readLines().filter { val t = it.trim(); !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*") }.joinToString("\n")
        val literals = Regex(""""((?:[^"\\]|\\.)*)"""").findAll(code).map { it.groupValues[1] }.toList()
        assertTrue(literals.isNotEmpty())
        for (literal in literals) {
            assertEquals(literal, emptyList<String>(), violations(literal))
            // A sentence (not a format piece or a month): rendered with the sample dates, it must be guarded.
            val rendered = literal.replace("\$dates", IncidentExposureCopy.SAMPLE_DATES).replace("\\u2013", "\u2013")
            if (rendered.contains("$") || rendered.count { it == ' ' } < 2) continue
            assertTrue("$rendered is not in IncidentExposureCopy.all", rendered in IncidentExposureCopy.all)
        }
    }

    /**
     * The exposure copy is shown by the 1.1.2 trust UI only (the maintainer's picks 4A / D1 / Q1, 2026-11-26): the list's chips, badge and
     * qualifier, the transcript's divider, the incident card and band's "what happened". A new reader is a decision, not a drift.
     */
    @Test fun onlyThePickedSurfacesReadTheExposureCopy() {
        val readers = File("..").walkTopDown().onEnter { it.name != "build" && it.name != ".git" && it.name != ".gradle" }
            .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.path && it.name != "IncidentExposureCopy.kt" && "IncidentExposureCopy" in it.readText() }
            .map { it.name }.toSortedSet()
        // IncidentSheet.kt: the one-time sheet's "what happened" (the maintainer's pick "B + lock tweak", 2026-11-27, incident-exposure-filter.md:43)
        assertEquals(sortedSetOf("ExposureFilter.kt", "ExpertViews.kt", "IncidentSheet.kt", "TrustScreen.kt"), readers)
    }

    /** The new placeholder wording around the filter passes the same guard. */
    @Test fun theFiltersNewWordingPassesTheGuard() { for (s in ExposureFilterCopy.all) assertEquals(s, emptyList<String>(), violations(s)) }

    /** iOS ApprovedWording112EnclaveTests.exposureCopy, with 578acaed's divider (the maintainer's pick). */
    @Test fun exposureCopy() {
        val d = "6\u20138 november"
        assertEquals("may have been exposed", IncidentExposureCopy.FILTER_LABEL)
        assertEquals("may have been exposed", IncidentExposureCopy.BADGE)
        assertEquals("encrypted near.ai messages sent during the 6\u20138 november incident. teemoon can't tell which unencrypted near.ai messages were sent then, so other chats may also have been seen.",
            IncidentExposureCopy.qualifier(d))
        assertEquals("messages above may have been seen during the 6\u20138 november near.ai incident", IncidentExposureCopy.divider(d))
        assertEquals("what happened", IncidentExposureCopy.DIVIDER_LINK)
        assertEquals("teemoon found no encrypted near.ai messages from 6\u20138 nov. that doesn't mean nothing else was seen.", IncidentExposureCopy.emptyState("6\u20138 nov"))
        assertEquals("this incident affected one near.ai model. teemoon doesn't record which model each message used, so it can't mark chats.",
            IncidentExposureCopy.MODEL_SCOPE_ONLY)
        assertEquals("teemoon couldn't read this incident's details. see near.ai's incident page.", IncidentExposureCopy.UNREADABLE_RECORD)
    }

    @Test fun datesComeFromTheIncidentWindow() {
        fun w(from: String, to: String?) = AuditIndex.Incident.Window(from, to)
        assertEquals("6\u20138 november", IncidentExposureCopy.dates(w("2026-11-06", "2026-11-08")))
        assertEquals("6 november", IncidentExposureCopy.dates(w("2026-11-06", "2026-11-06")))
        assertEquals("30 november\u20132 december", IncidentExposureCopy.dates(w("2026-11-30", "2026-12-02")))
        assertEquals("6\u20138 november", IncidentExposureCopy.dates(w("2026-11-06T03:00:00Z", "2026-11-08T21:00:00Z")))
    }

    /** Android's own edges of the same formatter: UTC, not the device zone; no year, as iOS; an open window reads its first day only. */
    @Test fun datesEdges() {
        fun w(from: String, to: String?) = AuditIndex.Incident.Window(from, to)
        assertEquals("an instant read in UTC", "7 november", IncidentExposureCopy.dates(w("2026-11-08T01:00:00+09:00", "2026-11-07T23:00:00Z")))
        assertEquals("no year across a new year", "31 december\u20132 january", IncidentExposureCopy.dates(w("2026-12-31", "2027-01-02")))
        assertEquals("open: its first day only (no approved phrase)", "6 november", IncidentExposureCopy.dates(w("2026-11-06", null)))
        assertEquals("unreadable start", "", IncidentExposureCopy.dates(w("soon", "2026-11-08")))
    }

    /** iOS (the maintainer's version 2, typed in ios 2026-11-26): the open-incident wording, word for word, under the condition-3 guard. */
    @Test fun openIncidentWording() {
        val f = IncidentExposureCopy.SAMPLE_FROM
        assertEquals("encrypted near.ai messages sent since the incident began on 6 november. it isn't over, so new near.ai messages may be seen too. teemoon can't tell which unencrypted near.ai messages were sent, so other chats may also have been seen.",
            IncidentExposureCopy.openQualifier(f))
        assertEquals("messages above may have been seen during the near.ai incident that began 6 november and isn't over", IncidentExposureCopy.openDivider(f))
        assertEquals("no encrypted near.ai messages since 6 november, when the incident began. that doesn't mean nothing else was seen.", IncidentExposureCopy.openEmptyState(f))
        for (t in listOf(IncidentExposureCopy.openQualifier(f), IncidentExposureCopy.openDivider(f), IncidentExposureCopy.openEmptyState(f))) {
            assertEquals(t, emptyList<String>(), violations(t))
            assertTrue(t in IncidentExposureCopy.all)
        }
        assertTrue(IncidentExposureCopy.openQualifier(f).contains("other chats may also have been seen"))
        assertTrue(IncidentExposureCopy.openEmptyState(f).contains("doesn't mean nothing else was seen"))
    }

    /** The entry points pick through the record: open (no `to`, or not closed even with a `to`) → open wording from window.from's day; closed with a `to` → dated. */
    @Test fun theEntryPointsPickTheWording() {
        fun inc(status: String, to: String?) = AuditIndex.Incident(status, null, listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window("2026-11-06", to), null)
        val closed = inc("closed", "2026-11-08")
        assertEquals("closed control: the dated wording", IncidentExposureCopy.qualifier("6\u20138 november"), IncidentExposureCopy.qualifier(closed))
        assertEquals(IncidentExposureCopy.divider("6\u20138 november"), IncidentExposureCopy.divider(closed))
        assertEquals(IncidentExposureCopy.emptyState("6\u20138 nov"), IncidentExposureCopy.emptyState(closed))
        for (open in listOf(inc("open", null), inc("closed", null), inc("open", "2026-11-08"))) {
            assertEquals(IncidentExposureCopy.openQualifier("6 november"), IncidentExposureCopy.qualifier(open))
            assertEquals(IncidentExposureCopy.openDivider("6 november"), IncidentExposureCopy.divider(open))
            assertEquals(IncidentExposureCopy.openEmptyState("6 november"), IncidentExposureCopy.emptyState(open))
        }
    }
}
