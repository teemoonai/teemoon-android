// android leads (1.1.2 trust UI, 3A / Q1): iOS ports these tests with IncidentNotice.kt.
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class IncidentNoticeTest {
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()
    private fun index() = AuditIndex.decodeIndex(javaClass.getResource("/fixtures/audits_index_incidents_39eed56.json")!!.readBytes())!!
    private val page = "incidents/2026-11-06-nearai-sglang.md"
    private val summary = "Between 6 and 8 November 2026, an attacker ran code inside one near.ai server through a flaw in its SGLang engine and could see requests in progress there, encrypted ones included; near.ai says it is fixed."

    private fun incident(status: String, from: String, to: String?, summary: String? = "s") =
        AuditIndex.Incident(status, summary, listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window(from, to), null)
    private fun audit(vararg records: Pair<String, AuditIndex.Incident>) = AuditIndex(fixedIndex = index().copy(incidents = AuditIndex.Incidents(mapOf(*records))))
    /** Seen long ago (kit 0.4.0): the month is the window's own, as these tests were written; IncidentFirstSeenTest holds the device's month. */
    private val seenLongAgo: (AuditIndex.Incident) -> Long? = { 0L }
    private fun shown(a: AuditIndex, now: String) =
        IncidentNotice.shown(IncidentWarning.evaluate(a, Provider.nearAI, null, null, ms(now), seenLongAgo), ms(now), seenLongAgo)

    /** The live record: its summary verbatim, its own page in the audits repo (no new host), the approved dates. */
    @Test fun theLiveIncidentIsShownVerbatimWithItsPage() {
        val n = shown(AuditIndex(fixedIndex = index()), "2026-11-26T12:00:00Z").single()
        assertEquals(page, n.page)
        assertEquals(summary, n.summary)
        assertEquals("https://github.com/teemoonai/audits/blob/main/$page", n.url)
        assertTrue("the link stays on the audits host", n.url.startsWith(AuditIndex.WEB_BASE + "/"))
        assertEquals("6–8 november", n.dates)
        assertTrue(n.everyday)
        assertEquals("near.ai incident, 6–8 november", IncidentNoticeCopy.title(n))
        assertFalse(n.open)
    }

    /** Q1: the same record after window.to + 30 days is the expert view's row only. */
    @Test fun afterTheWarningItIsExpertOnly() {
        val n = shown(AuditIndex(fixedIndex = index()), "2026-12-10T00:00:00Z").single()
        assertFalse(n.everyday)
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, n.level)
    }

    /**
     * The maintainer's rule (2026-11-25): an OPEN incident (window.to null) warns on the everyday screen, through its window and while it stays
     * open. Audit's correction (2026-11-26) of 459e5e12's hold: only the unapproved date phrase was to be held, never the warning. So an
     * open record reaches every view: the card, the band and the expert row read [IncidentNotice.shown] / [IncidentNotice.all].
     */
    @Test fun anOpenIncidentShowsOnEveryView() {
        val a = audit("incidents/open.md" to incident("open", "2026-11-20", null))
        val now = "2026-11-26T12:00:00Z"
        val n = shown(a, now).single()
        assertTrue("the card, band and expert row", n.everyday)
        assertEquals(listOf("incidents/open.md"), IncidentNotice.all(a, ms(now), seenLongAgo).map { it.page })
        // the everyday slot is the card's now (one place for the incident); the pointer stays
        assertTrue(n.open)
        assertEquals("near.ai incident, since 20 november", IncidentNoticeCopy.title(n))
        // a record marked closed with no end is still open in shape: it warns the same way
        assertTrue(shown(audit("incidents/x.md" to incident("closed", "2026-11-20", null)), now).single().open)
        // still everyday long after it began: an open incident never ages into the expert view
        assertTrue(shown(a, "2027-06-01T00:00:00Z").single().everyday)
    }

    /** An open record may carry an end (index_page.py requires window.to only when closed): its phrase still names the first day only. */
    @Test fun anOpenRecordWithAnEndSaysSinceItsFirstDay() {
        val n = shown(audit("incidents/o.md" to incident("open", "2026-11-06", "2026-11-08")), "2026-11-26T12:00:00Z").single()
        assertTrue(n.open)
        assertEquals("6 november", n.dates)
        assertEquals("near.ai incident, since 6 november", IncidentNoticeCopy.title(n))
        assertTrue("open: everyday while it stays open", n.everyday)
    }

    /** An open record beside a closed one: both show, the open one first (it warns everyday). */
    @Test fun openAndClosedBothShow() {
        val a = audit("incidents/a-open.md" to incident("open", "2026-11-20", null), "incidents/b-closed.md" to incident("closed", "2026-10-01", "2026-10-02"))
        assertEquals(listOf("incidents/a-open.md", "incidents/b-closed.md"), shown(a, "2026-11-26T12:00:00Z").map { it.page })
    }

    @Test fun aRecordWithNoSummaryKeepsItsTitleAndLink() {
        val n = shown(audit("incidents/a.md" to incident("closed", "2026-11-10", "2026-11-11", summary = null)), "2026-11-26T12:00:00Z").single()
        assertNull(n.summary)
        assertEquals("https://github.com/teemoonai/audits/blob/main/incidents/a.md", n.url)
    }

    /** Each match names its own page, even when two pages carry equal records. */
    @Test fun eachMatchKeepsItsOwnPage() {
        val r = incident("closed", "2026-11-10", "2026-11-11")
        val a = audit("incidents/one.md" to r, "incidents/two.md" to r.copy())
        assertEquals(listOf("incidents/one.md", "incidents/two.md"), IncidentWarning.evaluate(a, Provider.nearAI, null, null, ms("2026-11-26T00:00:00Z")).matching.map { it.page })
    }

    @Test fun datesReadOneFormatter() {
        assertEquals("6–8 november", IncidentDates.format(AuditIndex.Incident.Window("2026-11-06", "2026-11-08")))
        assertEquals("30 november–2 december", IncidentDates.format(AuditIndex.Incident.Window("2026-11-30", "2026-12-02")))
        assertEquals("6 november", IncidentDates.format(AuditIndex.Incident.Window("2026-11-06", "2026-11-06")))
    }

    /** The one-time sheet's title (the maintainer 2026-11-27, incident-exposure-filter.md:44): the same formatter, three-letter months. */
    @Test fun theSheetDatesAreTheSameWindowShort() {
        assertEquals("6–8 nov", IncidentDates.format(AuditIndex.Incident.Window("2026-11-06", "2026-11-08"), short = true))
        assertEquals("30 nov–2 dec", IncidentDates.format(AuditIndex.Incident.Window("2026-11-30", "2026-12-02"), short = true))
        assertEquals("6 nov", IncidentDates.format(AuditIndex.Incident.Window("2026-11-06", null), short = true))
        val closed = shown(AuditIndex(fixedIndex = index()), "2026-11-26T12:00:00Z").single()
        assertEquals("6–8 nov", closed.shortDates)
        val open = shown(audit(page to incident("open", "2026-11-06", "2026-11-08")), "2026-11-26T12:00:00Z").single()
        assertEquals("an open record names its first day only", "6 nov", open.shortDates)
        assertEquals("near.ai has a security incident that began 6 nov", IncidentSheetCopy.title(open))
        assertEquals("near.ai had a security incident, 6–8 nov", IncidentSheetCopy.title(closed))
    }

    /** Audit condition 3 on the new wording: nothing says an unmarked chat wasn't exposed. */
    @Test fun theNewWordingPassesTheExposureGuard() {
        val banned = listOf("not affected", "not exposed", "safe", "unaffected", "weren't affected", "were not affected", "no chats")
        for (s in IncidentNoticeCopy.all + IncidentSheetCopy.all + EverydayPointerCopy.TITLE + EverydayPointerCopy.DETAIL)
            for (b in banned) assertFalse("$s says '$b'", s.lowercase().replace('’', '\'').contains(b))
    }
}
