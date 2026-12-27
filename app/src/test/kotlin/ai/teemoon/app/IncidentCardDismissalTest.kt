// ports: teemoon/Views/Chat/IncidentCardDismissal.swift (iOS, not in its public tree; the iOS repo): the five
//        cases iOS pins at that commit, plus android's key format, FNV-1a-64 check values and the reader scan.
// : an X dismisses the near.ai incident card on the trust sheet. The dismissal is a prefs key per record revision; it hides
// that card only. The expert incidents list, the one-time sheet, levels, locks, tint, verdicts and the send gate never read it.
package ai.teemoon.app

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentNoticeCopy
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class IncidentCardDismissalTest {
    private val f = TrustUi112Fixtures
    private val D = IncidentCardDismissal

    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((ai.teemoon.confidential.AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null }

    private fun audit(vararg records: Pair<String, AuditIndex.Incident>) =
        AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = AuditIndex.Incidents(mapOf(*records))))

    private fun snap(audit: AuditIndex = f.audit()): TrustSnapshot {
        val (s, p) = f.settled(f.NOW)
        return trustSnapshot(s, p, audit = audit, firstSeen = f.firstSeen)
    }

    /** The card the trust sheet draws, as MainActivity hands it to TrustScreen. */
    private fun card(t: TrustSnapshot, d: IncidentCardDismissal) = D.card(t.incidents, d::isDismissed)

    // ── the five iOS cases

    @Test fun dismissingHidesTheCard() {
        val d = IncidentCardDismissal(InMemoryPrefs())
        val shown = card(snap(), d)
        assertEquals(TrustUi112Fixtures.PAGE, shown?.page)
        d.dismiss(shown!!)
        assertNull("the X hides the card", card(snap(), d))
        assertEquals(1, d.revision.value)
    }

    @Test fun theSameIncidentStaysDismissedOnAFreshStore() {
        val prefs = InMemoryPrefs()
        IncidentCardDismissal(prefs).dismiss(card(snap(), IncidentCardDismissal(prefs))!!)
        assertNull("a relaunch reads the same prefs key", card(snap(), IncidentCardDismissal(prefs)))
    }

    @Test fun anUpdateBringsItBack() {
        val prefs = InMemoryPrefs()
        IncidentCardDismissal(prefs).dismiss(card(snap(), IncidentCardDismissal(prefs))!!)
        val changed = listOf(
            "a changed summary" to f.incident.copy(summary = f.incident.summary + " near.ai has published a postmortem."),
            "a changed window end" to f.incident.copy(window = AuditIndex.Incident.Window("2026-11-06", "2026-11-09")),
            "a changed status (reopened, no end)" to f.incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-06", null)),
            "an updated stamp" to f.incident.copy(updated = "2026-11-20"),
        )
        for ((why, i) in changed) {
            assertEquals("$why shows the card again", TrustUi112Fixtures.PAGE, card(snap(audit(TrustUi112Fixtures.PAGE to i)), IncidentCardDismissal(prefs))?.page)
        }
        // and a changed `updated` after its own dismissal
        val d = IncidentCardDismissal(prefs)
        val v1 = audit(TrustUi112Fixtures.PAGE to f.incident.copy(updated = "2026-11-20"))
        d.dismiss(card(snap(v1), d)!!)
        assertNull(card(snap(v1), d))
        assertNotNull("a new `updated` is a new revision", card(snap(audit(TrustUi112Fixtures.PAGE to f.incident.copy(updated = "2026-11-21"))), d))
    }

    @Test fun aNewIncidentShows() {
        val d = IncidentCardDismissal(InMemoryPrefs())
        d.dismiss(card(snap(), d)!!)
        val other = "incidents/2026-11-25-nearai-gateway.md"
        val both = audit(TrustUi112Fixtures.PAGE to f.incident, other to f.incident.copy(window = AuditIndex.Incident.Window("2026-11-24", "2026-11-25")))
        assertEquals("a new page is a new card", other, card(snap(both), d)?.page)
    }

    @Test fun theTrustSheetStillListsTheIncidentAfterDismissal() {
        val d = IncidentCardDismissal(InMemoryPrefs())
        val before = snap()
        d.dismiss(card(before, d)!!)
        val after = snap()
        assertNull(card(after, d))
        assertEquals("the expert incidents list is unchanged", before.incidents.map { it.page }, after.incidents.map { it.page })
        assertEquals(TrustUi112Fixtures.PAGE, after.everydayIncident?.page)
        assertEquals("the one-time sheet doesn't read the dismissal", before.incidentSheet?.page, after.incidentSheet?.page)
        assertEquals("nor the tint", before.heroTone, after.heroTone)
        assertEquals("nor the verdict", before.verdict, after.verdict)
        assertEquals("nor the send policy", before.composerPolicy, after.composerPolicy)
        assertEquals(before.incidents.map { it.level }, after.incidents.map { it.level })
    }

    // ── the card: the strongest everyday notice that isn't dismissed

    @Test fun theCardIsTheStrongestUndismissedEverydayNotice() {
        val n = IncidentNotice.all(f.audit(), f.NOW.toEpochMilli(), f.firstSeen).single()
        val expertOnly = n.copy(page = "incidents/old.md", level = ai.teemoon.confidential.IncidentWarning.Level.EXPERT_ONLY)
        val second = n.copy(page = "incidents/second.md")
        assertEquals(n, D.card(listOf(n, second, expertOnly)) { false })
        assertEquals(second, D.card(listOf(n, second, expertOnly)) { it == n })
        assertNull("an expert-only notice never makes a card", D.card(listOf(expertOnly)) { false })
        assertNull(D.card(emptyList()) { false })
    }

    // ── the key format and the hash

    @Test fun fnv1a64CheckValues() {
        assertEquals("cbf29ce484222325", D.fnv1a64Hex(""))
        assertEquals("af63ee4c86020b22", D.fnv1a64Hex("s"))
        assertEquals(16, D.fnv1a64Hex("near.ai — 6–8 november").length)   // UTF-8, zero-padded, lowercase
    }

    @Test fun theKeyFormat() {
        val p = TrustUi112Fixtures.PAGE
        val closed = f.incident
        assertEquals("incidentCardDismissed.$p|closed|2026-11-08|${D.fnv1a64Hex(closed.summary!!)}", D.key(p, closed))
        assertEquals("incidentCardDismissed.$p|open|open|cbf29ce484222325",
            D.key(p, closed.copy(status = "open", summary = null, window = AuditIndex.Incident.Window("2026-11-06", null))))
        assertEquals("`updated` is the revision when present", "incidentCardDismissed.$p|2026-11-20", D.key(p, closed.copy(updated = "2026-11-20")))
        val prefs = InMemoryPrefs()
        val d = IncidentCardDismissal(prefs)
        val n = card(snap(), d)!!
        d.dismiss(n)
        assertEquals(mapOf<String, Any>(D.key(p, closed) to true), prefs.map)
        assertEquals(D.key(n), D.key(p, closed))
    }

    @Test fun updatedDecodesAndIsOptional() {
        val json = """{"schema":1,"images":{},"manifests":{},"measured":[],"incidents":{
            "incidents/a.md":{"status":"closed","summary":"x","scope":[{"kind":"provider","id":"nearai"}],"window":{"from":"2026-11-06","to":"2026-11-08"},"updated":"2026-11-20"},
            "incidents/b.md":{"status":"closed","scope":[{"kind":"provider","id":"nearai"}],"window":{"from":"2026-11-06","to":"2026-11-08"}}}}"""
        val records = AuditIndex.decodeIndex(json.toByteArray())!!.incidents!!.records
        assertEquals("2026-11-20", records["incidents/a.md"]!!.updated)
        assertNull(records["incidents/b.md"]!!.updated)
    }

    @Test fun theOnlyNewStringIsDismiss() = assertEquals("dismiss", IncidentNoticeCopy.DISMISS)

    // ── who reads it

    /**
     * Only the card's own file, the app state that builds it and the root that hands the card to the trust sheet name the dismissal.
     * No lock, verdict, tint, level, sheet or send-gate file may: those must answer the same whether the card was dismissed or not.
     */
    @Test fun noLockVerdictTintOrSendGateFileReadsTheDismissal() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val tokens = listOf("IncidentCardDismissal", "incidentCardDismissed", "incidentCards")
        val allowed = setOf("IncidentCardDismissal.kt", "AppState.kt", "MainActivity.kt")
        val named = listOf(
            "app/src/main/kotlin/ai/teemoon/app/TrustPresentation.kt",     // trustSnapshot, heroTone, the title lock's tone
            "app/src/main/kotlin/ai/teemoon/app/ChatScreen.kt",            // TitleLockTint
            "app/src/main/kotlin/ai/teemoon/app/SendChoices.kt",
            "app/src/main/kotlin/ai/teemoon/app/GatedSend.kt",
            "app/src/main/kotlin/ai/teemoon/app/ReverifyGate.kt",
            "app/src/main/kotlin/ai/teemoon/app/SendRefetchGate.kt",
            "app/src/main/kotlin/ai/teemoon/app/IncidentSheet.kt",
            "app/src/main/kotlin/ai/teemoon/app/ExpertViews.kt",
            "chat/src/main/kotlin/ai/teemoon/chat/SendPrep.kt",
            "chat/src/main/kotlin/ai/teemoon/chat/ExposureFilter.kt",
            "confidential/src/main/kotlin/ai/teemoon/confidential/TrustVerdict.kt",
            "confidential/src/main/kotlin/ai/teemoon/confidential/TrustSendPolicy.kt",
            "confidential/src/main/kotlin/ai/teemoon/confidential/ConfidentialSession.kt",
            "confidential/src/main/kotlin/ai/teemoon/confidential/ConfidentialSessionIncidentWarning.kt",
            "confidential/src/main/kotlin/ai/teemoon/confidential/IncidentWarning.kt",
            "confidential/src/main/kotlin/ai/teemoon/confidential/IncidentNotice.kt",
        )
        for (path in named) {
            val file = File(root, path)
            assertTrue("$path moved: update this scan", file.exists())
            val text = file.readText()
            for (t in tokens) assertFalse("$path reads the card's dismissal ($t)", text.contains(t))
        }
        val readers = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.path.contains("/src/main/") && !it.path.contains("/build/") }
            .filter { file -> file.readText().let { text -> tokens.any(text::contains) } }.map { it.name }.toSet()
        assertTrue("IncidentCardDismissal.kt exists", "IncidentCardDismissal.kt" in readers)
        assertEquals("only the card's own file, AppState and the root read the dismissal", emptySet<String>(), readers - allowed)
    }
}
