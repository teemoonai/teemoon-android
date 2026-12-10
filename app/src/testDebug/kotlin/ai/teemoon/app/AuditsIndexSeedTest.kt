package ai.teemoon.app

// android-only: the committed audits index fixtures (androidTest assets `audits/`) that `seed_audits_index` serves to the
// device tests in place of the live index, read here through the same seeding call a launch makes.

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.IncidentWarning
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AuditsIndexSeedTest {
    private val before = AuditIndex.shared
    @After fun restore() { UiTestSeeding.seedIncidentIndex(false, 0); AuditIndex.shared = before }

    private fun fixture(name: String) = File("src/androidTest/assets/audits/$name").readText()

    @Test fun theCleanIndexIsFreshAndHasNoIncident() {
        UiTestSeeding.seedAuditsIndex(fixture("index_clean.json"))
        val index = AuditIndex.shared.index
        assertNotNull("the clean fixture did not decode", index)
        assertTrue(index!!.incidents!!.records.isEmpty())
        assertTrue("a seeded index reads as just fetched", AuditIndex.shared.isFreshForEveryday)
    }

    @Test fun theIncidentIndexWarnsOnTheEverydayScreenOnAnyDate() {
        UiTestSeeding.seedAuditsIndex(fixture("index_incident_open.json"))
        val records = AuditIndex.shared.index!!.incidents!!.records
        assertEquals(listOf("incidents/2026-11-06-nearai-sglang.md"), records.keys.toList())
        val incident = records.values.single()
        assertEquals(listOf(AuditIndex.Incident.Scope("provider", "nearai")), incident.scope)
        // open, so its sheet rises whatever day the suite runs (a closed record leaves the everyday screen 30 days after it ends)
        for (now in listOf(0L, System.currentTimeMillis(), System.currentTimeMillis() + 3_650L * 86_400_000L))
            assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.level(incident, now))
    }

    @Test fun aRefreshAfterTheTtlGetsTheFixtureAgainNotTheNetwork() = kotlinx.coroutines.runBlocking {
        UiTestSeeding.seedAuditsIndex(fixture("index_incident_open.json"))
        val seeded = AuditIndex.shared
        seeded.refresh()   // the fetch seam is the fixture: a live fetch here would fail offline and keep nothing new
        assertEquals(1, seeded.index!!.incidents!!.records.size)
    }

    @Test fun aLaunchWithoutItPutsTheAppsOwnIndexBack() {
        val own = AuditIndex(fixedIndex = null)
        AuditIndex.shared = own
        UiTestSeeding.seedAuditsIndex(fixture("index_clean.json"))
        UiTestSeeding.seedIncidentIndex(false, 0)   // the next seeded launch, without seed_incident or seed_audits_index
        assertSame(own, AuditIndex.shared)
        UiTestSeeding.seedAuditsIndex(null)
        assertSame("no extra: the app's own index stays", own, AuditIndex.shared)
    }

    @Test fun bytesThatAreNotAnIndexFailTheLaunch() {
        val own = AuditIndex.shared
        val e = runCatching { UiTestSeeding.seedAuditsIndex("{\"schema\": 1}") }.exceptionOrNull()
        assertTrue("a broken fixture was taken silently", e is IllegalStateException)
        assertSame(own, AuditIndex.shared)
    }
}
