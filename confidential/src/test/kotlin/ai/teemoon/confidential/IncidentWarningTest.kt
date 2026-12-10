// ports: teemoonTests/IncidentWarningTests.swift (iOS v1.2.0; the incident warning beyond the kit; iOS release/1.1.2)
//        teemoon/Confidential/TrustScope.swift (iOS v1.2.0; runningImages)
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class IncidentWarningTest {
    private fun date(s: String) = Instant.parse(s).toEpochMilli()
    private fun index() = AuditIndex.decodeIndex(javaClass.getResource("/fixtures/audits_index_incidents_39eed56.json")!!.readBytes())!!

    /** Built from teemoonai/audits 39eed56 index.json (the fixture's own record: closed, provider nearai, window 2026-11-06..2026-11-08). */
    private fun liveAudit() = AuditIndex(fixedIndex = index())

    private fun incident(status: String, scope: List<Pair<String, String>>, from: String, to: String?) =
        AuditIndex.Incident(status, null, scope.map { AuditIndex.Incident.Scope(it.first, it.second) }, AuditIndex.Incident.Window(from, to), null)

    /** Seen long ago (kit 0.4.0): the window's own 30 days, as these tests were written; IncidentFirstSeenTest holds the device's month. */
    private val seenLongAgo: (AuditIndex.Incident) -> Long? = { 0L }

    private fun eval(audit: AuditIndex, provider: Provider?, path: ChatPath.Result?, known: IncidentWarning.KnownImages?, now: String) =
        IncidentWarning.evaluate(audit, provider, path, known, date(now), seenLongAgo)

    @Test fun theEverydayTailIsThirtyDays() = assertEquals(30L * 86400 * 1000, IncidentWarning.EVERYDAY_AFTER_CLOSE_MS)

    @Test fun onlyANearAIChatAnswersToNearai() {
        assertEquals("nearai", IncidentWarning.providerID(Provider.nearAI))
        assertNull(IncidentWarning.providerID(Provider.fireworks))
        assertNull(IncidentWarning.providerID(null))
        assertEquals(IncidentWarning.providerID(Provider.nearAI), IncidentWindow.PROVIDER_ID)
    }

    /** Today's live shape: the near.ai Nov 6-8 incident, provider-wide, closed: everyday until 2026-12-09T11:59:59Z (30 days after 2026-11-09T12:00Z), expertOnly from then. */
    @Test fun theLiveIndexWarnsEveryNearAIChatThenTheExpertViewOnly() {
        val audit = liveAudit()
        val record = audit.index!!.incidents!!.records.values.first()
        val today = eval(audit, Provider.nearAI, null, null, "2026-11-25T12:00:00Z")
        assertEquals(IncidentWarning.Level.EVERYDAY, today.level)
        assertEquals(listOf(record.summary), today.matching.map { it.incident.summary })
        assertEquals(IncidentWarning.Level.EVERYDAY, eval(audit, Provider.nearAI, null, null, "2026-12-08T00:00:00Z").level)
        assertEquals(IncidentWarning.Level.EVERYDAY, eval(audit, Provider.nearAI, null, null, "2026-12-09T11:59:59Z").level)
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, eval(audit, Provider.nearAI, null, null, "2026-12-09T12:00:00Z").level)
        val later = eval(audit, Provider.nearAI, ChatPath.Result.Ambiguous("x"), null, "2026-12-10T00:00:00Z")
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, later.level)
        assertEquals(1, later.matching.size)
        assertFalse("a provider-wide record needs no path", later.anyUnplaced)
        assertEquals(IncidentWarning.Result.NONE, eval(audit, Provider.fireworks, null, null, "2026-11-25T12:00:00Z"))
    }

    @Test fun noIndexIsNoWarning() =
        assertEquals(IncidentWarning.Result.NONE, IncidentWarning.evaluate(AuditIndex(fixedIndex = null), Provider.nearAI, null, null, 0L))

    /** The session reads the resolved path's hop images; an unresolved one falls to the known image set. */
    @Test fun theSessionInputIsThePathsHopImages() {
        val digest = "ab".repeat(32); val other = "ef".repeat(32)
        val rec = incident("open", listOf("provider" to "nearai", "image" to "docker.io/nearaidev/sglang@sha256:$digest"), "2026-11-20", null)
        val audit = AuditIndex(fixedIndex = index().copy(incidents = AuditIndex.Incidents(mapOf("incidents/x.md" to rec))))
        val source = DeployLog.Source("c", "prod/x.yaml", "f")
        val hops = listOf(ChatPath.Hop("nginx", source, ImageRef("nginx", other)), ChatPath.Hop("engine", source, ImageRef("docker.io/nearaidev/sglang", digest)))
        fun run(path: ChatPath.Result?, known: IncidentWarning.KnownImages? = null) = eval(audit, Provider.nearAI, path, known, "2026-11-25T12:00:00Z")
        assertEquals(IncidentWarning.Result(IncidentWarning.Level.EVERYDAY, listOf(IncidentWarning.Matched(rec, false, page = "incidents/x.md"))), run(ChatPath.Result.Path(hops)))   // 1.1.2 (android leads): each match names its page
        assertEquals(IncidentWarning.Result.NONE, run(ChatPath.Result.Path(hops.take(1))))
        assertTrue(run(ChatPath.Result.Ambiguous("x")).level == IncidentWarning.Level.EVERYDAY && run(ChatPath.Result.Ambiguous("x")).anyUnplaced)
        assertTrue("no path yet is unresolved too", run(null).anyUnplaced)
        assertEquals("known absent", IncidentWarning.Result.NONE, run(ChatPath.Result.Ambiguous("x"), IncidentWarning.KnownImages(listOf(other))))
        assertTrue(run(ChatPath.Result.Ambiguous("x"), IncidentWarning.KnownImages(listOf(digest.uppercase()))).anyUnplaced)
        val unread = listOf(hops[0], ChatPath.Hop("engine", source, null))
        assertNull("a hop whose image is unread leaves the path unplaced", IncidentWarning.pathImages(ChatPath.Result.Path(unread)))
        assertEquals(IncidentWarning.Result.NONE, run(ChatPath.Result.Path(unread), IncidentWarning.KnownImages(listOf(other))))
    }

    @Test fun aRepositoryIsComparedWithoutRegistryLibraryOrTag() {
        assertEquals("nearaidev/sglang", IncidentWarning.repo("docker.io/nearaidev/sglang:v0.5.23"))
        assertEquals("nearaidev/sglang", IncidentWarning.repo("nearaidev/sglang"))
        assertEquals("alpine", IncidentWarning.repo("docker.io/library/alpine:3.20"))
        assertEquals("org/x", IncidentWarning.repo("ghcr.io/org/x@sha256:00"))
        assertEquals("x", IncidentWarning.repo("localhost:5000/x:1"))
    }

    private val ref = ImageRef("nearaidev/sglang", "ab".repeat(32))
    private val mgr = ImageRef("nearaidev/compose-manager", "12".repeat(32))
    private val enclave = ModelCandidates.Enclave("i", "c", "a", null, null, ModelCandidates.Result.Clean)

    private fun scope(images: List<ImageRef>?) = NearTrustScope(DeployLogBinding.Unchecked, BootLogReplay.Absent, null, emptyList(), LauncherIndex.NotChecked, runningImages = images)

    private fun known(provenance: ManifestProvenance? = ManifestProvenance.AllVerified(listOf(mgr), emptyList()), named: Boolean = false,
                      layer: ModelLayerVerification? = null, manifest: String? = null, readRunning: List<ImageRef>? = null, listed: Int? = null,
                      listFailed: Boolean = false, scopes: List<NearTrustScope>? = null) =
        IncidentWarning.knownImages(provenance, named, layer, manifest, readRunning, listed?.let { n -> ModelCandidates.Listed(List(n) { enclave }) }, listFailed, scopes)

    @Test fun theKnownImageSetIsCantTellUntilEveryPartIsIn() {
        assertNull("provenance not in", known(provenance = null))
        assertNull("the list failed", known(listFailed = true))
        assertNull("the record names a model layer that didn't verify", known(named = true, layer = ModelLayerVerification.FETCH_FAILED))
        assertNull(known(named = true, layer = null))
        assertNull("a listed scope not in yet", known(listed = 2, scopes = listOf(scope(listOf(ref)))))
        assertNull(known(listed = 1, scopes = null))
        assertNull("a listed scope's images unread", known(listed = 2, scopes = listOf(scope(listOf(ref)), scope(null))))
    }

    @Test fun theKnownImageSetUnitesTheReadRowsAndEveryListedEnclave() {
        val failed = ProvenanceFailure(ref, ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("404")))
        val a = known(provenance = ManifestProvenance.Incomplete(listOf(mgr), listOf(failed), emptyList()))!!
        assertEquals("a failed row is still a row the enclave runs", setOf(mgr.digest, ref.digest), a.digests)
        val b = known(named = true, layer = ModelLayerVerification.VERIFIED, readRunning = listOf(ref), listed = 1, scopes = listOf(scope(listOf(ImageRef("x", "CD")))))!!
        assertEquals(setOf(mgr.digest, ref.digest, "cd"), b.digests)
        assertFalse(b.mayRun("nearaidev/other", "ff"))
        val tagged = known(manifest = "services:\n  engine:\n    image: docker.io/nearaidev/sglang:v0.5.23\n")!!
        assertTrue("a tag-pinned row of the repository can't rule a digest out", tagged.mayRun("nearaidev/sglang", "ff"))
    }

    /** Every running service's image comes from its revision's file: unread, tag-pinned or no services is can't-tell (null). */
    @Test fun runningImagesNeedEveryServicesFile() {
        val src = DeployLog.Source("c", "prod/x.yaml", "f")
        val d = "ab".repeat(32)
        val text = "services:\n  engine:\n    image: nearaidev/sglang@sha256:$d\n  other:\n    image: alpine:3\n"
        fun svc(name: String) = RunningService(name, src.file, src.fileSha256, src.commit, null, null)
        assertEquals(listOf(d), NearTrustScope.runningImages(listOf(svc("engine")), mapOf(src to text))?.map { it.digest })
        assertNull("file unread", NearTrustScope.runningImages(listOf(svc("engine")), emptyMap()))
        assertNull("a tag-pinned service", NearTrustScope.runningImages(listOf(svc("engine"), svc("other")), mapOf(src to text)))
        assertNull("no services read is not an empty set", NearTrustScope.runningImages(emptyList(), emptyMap()))
    }

    /** The state the trust screen will read, on the session: the active provider and the session's clock. */
    @Test fun theSessionExposesTheResult() = runTest {
        var provider: Provider = Provider.fireworks
        var now = Instant.parse("2026-11-25T12:00:00Z")
        val session = ConfidentialSession(backgroundScope, { provider }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { now }),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        val audit = liveAudit()
        assertEquals(IncidentWarning.Result.NONE, session.incidentWarning(audit, seenLongAgo))
        provider = Provider.nearAI
        assertEquals(IncidentWarning.Level.EVERYDAY, session.incidentWarning(audit, seenLongAgo).level)
        now = Instant.parse("2026-12-10T00:00:00Z")
        assertEquals(IncidentWarning.Level.EXPERT_ONLY, session.incidentWarning(audit, seenLongAgo).level)
        // first loaded on this device the day before: its month runs from then (the maintainer 2026-12-08)
        assertEquals(IncidentWarning.Level.EVERYDAY, session.incidentWarning(audit) { Instant.parse("2026-12-09T00:00:00Z").toEpochMilli() }.level)
    }

    /** Records the indexer refuses but the decode keeps: fail toward the warning. */
    @Test fun aClosedRecordWithoutAnEndStillWarns() {
        val now = date("2026-11-25T12:00:00Z")
        val noEnd = incident("closed", listOf("provider" to "nearai"), "2026-11-06", null)
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.evaluate(listOf(noEnd), "nearai", null, null, null, now).level)
        val unknown = incident("investigating", listOf("provider" to "nearai"), "2026-09-01", "2026-09-02")
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.evaluate(listOf(unknown), "nearai", null, null, null, now).level)
    }

    @Test fun aRecordWithNoScopeMatchesNothing() =
        assertEquals(IncidentWarning.Result.NONE, IncidentWarning.evaluate(listOf(incident("open", emptyList(), "2026-11-20", null)), "nearai", "m", null, null, 0L))

    @Test fun aDigestMatchesWhateverRepoTheHopNames() {
        val digest = "cd".repeat(32)
        val rec = incident("open", listOf("provider" to "nearai", "image" to "nearaidev/sglang@sha256:$digest"), "2026-11-20", null)
        val hop = ImageRef("docker.io/nearaidev/sglang", digest)
        assertEquals(IncidentWarning.Level.EVERYDAY, IncidentWarning.evaluate(listOf(rec), "nearai", null, listOf(hop), null, 0L).level)
    }
}
