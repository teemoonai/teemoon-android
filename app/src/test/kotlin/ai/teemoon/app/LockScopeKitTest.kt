// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.3.0; everyLockVectorTakesItsColourOnlyFromItsOwnRoute, auditLock,
//        the lockScope structure checks; kit sendgate 0.9.6 lockScopeRule / lockNode / lockScope and 0.9.7's pair untraceable-path)
//        teemoonTests/SendGateRuleTests.swift (iOS v1.3.0; iOS's red tests: offPathPagesStillCountOnAnUntracedPath; theLockNodeWalksToThisChatsEngine is
//        theWalkOfTheLockNodeIsItsPath here; every lockScope row at the kit's colour, none held)
//
// conformance/vendor/sendgate.json lockScope, every row: a warning colour reaches the trust page's hero or the title lock only for a condition
// that names this chat's model or route. iOS reads TitleLockTint.of over TitleTrust.chipMode, chipState and TrustHero.severity; Android's are
// TrustSnapshot.chip.tone and heroTone through TitleLockTint.of (ChatScreen's titleLeading). kind session and incident go through trustSnapshot,
// kind audit through the production rollup (nodeAuditRollup, iOS ModelNodeAudit.rollup) over lockNode, the chat path ChatPath's own walk.
//
// One place Android draws another glyph (docs/ANDROID_NATIVE.md, trust-caption-sealed): a soft degrade's chip is ADVISORY, which is not this lock
// (TitleLockTint.of is null; the title draws the sealed lock in the warning orange, or the open lock). The kit's value for it is iOS's "label".
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ChatPath
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DcapVerifier
import ai.teemoon.confidential.DeployLog
import ai.teemoon.confidential.ImageProvenance
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.MODEL_COMPOSE_REPO
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.PathTrace
import ai.teemoon.confidential.ProvenanceFailure
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.RunningService
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LockScopeKitTest {
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
    private val node = kit.getValue("lockNode").jsonObject
    private val rows = kit.getValue("lockScope").jsonArray.map { it.jsonObject }
    private val palette = Themes.all.first().palette(true)

    private fun str(o: JsonObject, k: String) = o.getValue(k).jsonPrimitive.content
    private fun opt(o: JsonObject, k: String) = o[k]?.jsonPrimitive?.content

    // the model's tier known (TEE_OWN) and the list seen, offline, as TitleLockTintTest sets it: else the chip holds at verifying
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun online() { NearAIModelCatalog.tierListSeenOverride = null }

    /** lock, hero in the kit's words. */
    private data class Colours(val lock: String, val hero: String)

    private fun hero(t: TrustTone) = when (t) {
        TrustTone.OK -> "ok"; TrustTone.ADVISORY -> "advisory"; TrustTone.FAILED -> "failed"; TrustTone.NEUTRAL -> "neutral"; TrustTone.VERIFYING -> "verifying"
    }

    /** The kit's lock word for what the title draws: red | warningMark | label | grey | green. */
    private fun lock(chip: TrustTone, hero: TrustTone): String = when (val c = TitleLockTint.of(chip, hero, palette)) {
        // not this lock (android-only glyphs): a soft degrade, where iOS's lock is .label
        null -> { assertEquals("only a soft degrade's chip draws another glyph", TrustTone.ADVISORY, chip); "label" }
        palette.red -> "red"
        Palette.warningMark.of(palette.dark) -> "warningMark"
        palette.green -> "green"
        palette.secondaryLabel -> "grey"
        palette.label -> "label"
        else -> error("a lock colour the kit has no word for: $c")
    }
    private fun colours(t: TrustSnapshot) = Colours(lock(t.chip.tone, t.heroTone), hero(t.heroTone))

    // MARK: kind session

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
    private val record get() = AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now()).copy(nvidiaPayload = "{}")
    private fun provider(r: AttestationRecord) = Provider.nearAI.copy(id = r.providerID, model = r.model ?: Provider.nearAI.model)

    /** The sendgate baseline (SendGateFixtures.snapshot's, fully verified), filled in only where the session holds nothing. */
    private fun fillBaseline(s: ConfidentialSession, r: AttestationRecord) {
        if (s.attestation == null) s.attestation = r
        if (s.lastRequestUsedE2EE == null) s.lastRequestUsedE2EE = true
        if (s.imageProvenance == null && !s.provenanceUnchecked) s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        if (s.dcapVerification == null) s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        if (s.gpuAttestation == null) s.gpuAttestation = NrasVerification.Verified
        if (s.tlsAttestation == null) s.tlsAttestation = TlsAttestation.Verified
    }

    private fun sessionColours(v: JsonObject?, audit: AuditIndex? = null): Colours = colours(sessionSnapshot(v, audit))

    private fun sessionSnapshot(v: JsonObject?, audit: AuditIndex? = null): TrustSnapshot {
        val r = record; val p = provider(r)
        // no provenance seam: the reverified rows go through adopt(), which would otherwise start the real provenance pass on its HTTP client
        // (its failure surfaces in whichever coroutine test the JVM runs next). Not wired means pending, and the planted verdicts go back in.
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p },
            services = ConfidentialSession.Services(skipLiveAttestation = true, verifyManifests = null, fetchModelLayerManifest = null),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        fillBaseline(s, r)
        if (v != null) {
            for ((key, value) in v["change"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty()) when (key to value) {
                // as SendGateRuleTest builds the gate's vectors
                "dcap" to "failed" -> s.dcapVerification = s.dcapVerification!!.copy(model = DcapVerification.Failed("signature invalid"))
                "dcap" to "unchecked" -> s.dcapVerification = s.dcapVerification!!.copy(model = DcapVerifier.collateralUnavailable(java.io.IOException("pcs unreachable")))
                "image" to "failed" -> s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(
                    ImageRef("nearaidev/compose-manager-launcher", "a".repeat(64)), ImageProvenance.Unverified(ImageProvenance.Reason.MalformedBundle("signature invalid")))), emptyList())
                // the lookup never answered (TitleLockTintTest's "unchecked provenance")
                "image" to "inconclusive" -> { s.imageProvenance = null; s.provenanceUnchecked = true }
                else -> error("${str(v, "name")}: change $key=$value needs its builder here")
            }
            v["mismatches"]?.jsonPrimitive?.int?.let { s.mismatchedResponseCount = it }
            if (v["switched"]?.jsonPrimitive?.boolean == true) {
                // a switch to the next model, then that model's clean baseline record where the switch left nothing
                s.clearDerivedState(resetCounts = true)
                fillBaseline(s, r)
            }
            // kit 0.9.13 (backlog #120; iOS SendGateRuleTests, iOS port pending (1.2.2)): a same-model re-verify whose fetch succeeded adopts a
            // fresh record, through the session's own adopt(). iOS freezes its fixtures so adopt() keeps the planted verdicts; here they are
            // put back after it, every verdict of the baseline in again (UnsealedTurnReverifyTest.adoptFrozen). mismatchesAfter: replies that
            // failed after that adoption.
            if (v["reverified"]?.jsonPrimitive?.boolean == true) {
                val dcap = s.dcapVerification; val gpu = s.gpuAttestation; val tls = s.tlsAttestation; val image = s.imageProvenance
                s.adopt(s.attestation!!, p)
                s.dcapVerification = dcap; s.gpuAttestation = gpu; s.tlsAttestation = tls; s.imageProvenance = image
                v["mismatchesAfter"]?.jsonPrimitive?.int?.let { s.mismatchedResponseCount = it }
            }
        }
        return trustSnapshot(s, p, audit = audit)
    }

    // MARK: kind audit

    private val source = DeployLog.Source(str(node, "commit"), str(node, "file"), str(node, "fileSHA256"))
    private fun page(url: String) = AuditIndex.pagePath(url)!!
    private fun fresh(index: AuditIndex.Index) = AuditIndex(fixedIndex = index, fetch = { AuditIndex.Reply(304, ByteArray(0)) }, nowMs = { 1_000L }).also { runBlocking { it.refresh() } }

    /** chatPath path: ChatPath's walk of lockNode from its host. */
    private fun walk(): ChatPath.Result {
        val compose = str(node, "compose")
        val running = node.getValue("running").jsonArray.map { RunningService(it.jsonPrimitive.content, source.file, source.fileSha256, source.commit, null, null) }
        return ChatPath.resolve(str(node, "host"), running) { s -> if (s == source) compose else null }
    }

    /** A verified session's lock under the rollup of lockNode, the audits index holding only [page] (iOS SendGateRuleTests.auditLock). */
    private fun auditColours(page: JsonObject?, chatPath: String): Colours {
        // 0.9.7: untraceable is a record the walk never runs on (PathTrace.Untraceable), never pending
        val trace: PathTrace = when (chatPath) {
            "ambiguous" -> PathTrace.Traced(ChatPath.Result.Ambiguous("kit"))
            "untraceable" -> PathTrace.Untraceable
            "path" -> PathTrace.Traced(walk())
            else -> error("chatPath $chatPath")
        }
        var enclavePages = emptyList<String>()
        var index = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList())
        if (page != null) {
            val cls = str(page, "verdictClass")
            if (str(page, "kind") == "recipe") {
                index = index.copy(manifests = mapOf("$MODEL_COMPOSE_REPO/${source.file}" to listOf(source.fileSha256)))
                val url = AuditIndex(fixedIndex = index).manifestAuditURL(source.file, source.fileSha256)!!
                index = index.copy(verdictClass = mapOf(page(url) to cls),
                    exposure = mapOf(page(url) to AuditIndex.Exposure("r", scopeKind = "recipe", services = page.getValue("services").jsonArray.map { it.jsonPrimitive.content })))
            } else {
                val image = str(page, "image"); val digest = str(page, "digest")
                index = index.copy(images = mapOf(AuditIndex.normalizedRef(image) to listOf(digest)))
                val url = AuditIndex(fixedIndex = index).imageAuditURL(image, "sha256:$digest")!!
                index = index.copy(verdictClass = mapOf(page(url) to cls), exposure = mapOf(page(url) to AuditIndex.Exposure("s", scopeKind = "image", scopedBy = opt(page, "scoped_by"))))
                if (page["onNode"]?.jsonPrimitive?.boolean == true) enclavePages = listOf(url)
            }
        }
        val audit = fresh(index)
        assertTrue("precondition: fresh for the everyday claim", audit.isFreshForEveryday)
        val rollup = nodeAuditRollup(enclavePages, covered = true, trace = trace, runningSources = listOf(source), wholeHost = false, composeManager = null, audit = audit)
        val hero = heroTone(AttestationSummary.HeaderSeverity.OK, rollup.state)
        return Colours(lock(TrustTone.OK, hero), hero(hero))
    }

    // MARK: kind incident

    /** The sendgate baseline session over an audits index holding only one open incident scoped to [scope]; null: none. */
    private fun incidentColours(scope: JsonObject?): Colours {
        var index = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList())
        if (scope != null) index = index.copy(incidents = AuditIndex.Incidents(mapOf("incidents/kit.md" to AuditIndex.Incident(status = "open",
            scope = listOf(AuditIndex.Incident.Scope(str(scope, "kind"), str(scope, "id"))), window = AuditIndex.Incident.Window("2026-11-06", null)))))
        return sessionColours(null, audit = AuditIndex(fixedIndex = index))
    }

    private fun baseline(kind: String) = when (kind) {
        "session" -> sessionColours(null)
        "audit" -> auditColours(null, "path")
        "incident" -> incidentColours(null)
        else -> error("kind $kind")
    }

    private fun of(v: JsonObject) = when (str(v, "kind")) {
        "session" -> sessionColours(v)
        "audit" -> auditColours(v["page"]?.jsonObject, str(v, "chatPath"))
        "incident" -> incidentColours(v.getValue("incident").jsonObject)
        else -> error("kind ${str(v, "kind")}")
    }

    // MARK: the kit

    @Test fun theLockVectorsAreTheKits() {
        // 0.9.13: 0.9.12 (the and lines in one file, which leave the lock rows as 0.9.7 has them) plus the two reply-mismatch rows of
        // iOS's cut, `reverified` and `mismatchesAfter` (iOS port pending (1.2.2))
        assertEquals("0.9.15", str(kit, "kitVersion"))
        assertEquals(27, rows.size)
        assertEquals("the #120 rows are in the vendored kit", setOf("other/a-reply-failed-under-the-record-before-a-reverify", "own/a-reply-failed-after-the-reverify"),
            rows.filter { it["reverified"]?.jsonPrimitive?.boolean == true }.map { str(it, "name") }.toSet())
        for (pair in rows.map { str(it, "pair") }.toSet()) {
            val scopes = rows.filter { str(it, "pair") == pair }.map { str(it, "scope") }.toSet()
            assertTrue("$pair: $scopes", "own" in scopes && ("other" in scopes || "none" in scopes))
        }
        assertEquals(setOf("case 7", "case 8", "case 44"), rows.mapNotNull { opt(it, "historical") }.toSet())
        assertEquals("pending is no lockScope value", setOf("path", "ambiguous", "untraceable"), rows.mapNotNull { opt(it, "chatPath") }.toSet())
    }

    @Test fun theWalkOfTheLockNodeIsItsPath() =
        assertEquals(node.getValue("path").jsonArray.map { it.jsonPrimitive.content }, (walk() as? ChatPath.Result.Path)?.hops?.map { it.service })

    @Test fun theBaselinesAreGreen() {
        for (kind in listOf("session", "audit", "incident")) assertEquals(kind, Colours("green", "ok"), baseline(kind))
    }

    @Test fun everyLockVectorTakesItsColourOnlyFromItsOwnRoute() {
        val red = rows.mapNotNull { v ->
            val name = str(v, "name")
            val got = of(v)
            val base = baseline(str(v, "kind"))
            // own: the colour may change, to lock and hero when given; other and none: exactly as the kind's baseline reads
            val want = if (str(v, "scope") == "own") Colours(opt(v, "lock") ?: got.lock, opt(v, "hero") ?: got.hero) else base
            if (str(v, "scope") == "own") assertTrue("$name: an own vector says what it colours", "lock" in v || "hero" in v)
            if (got == want) null else "$name: got $got want $want"
        }
        assertEquals("red lock vectors", emptyList<String>(), red)
    }

    /**
     *, beside the kit's reverified row (Android adds; iOS port pending (1.2.2)): the lock is the new record's, and the reply
     * that failed under the record before it is still counted where the failure is kept. The shared report counts it for the session
     * (iOS VerificationRunView.reportText, sessionMismatchTotal); the expert chain's signed row claims nothing: this chat has no verified reply.
     */
    @Test fun aReverifiedRecordKeepsItsFailedReplyInTheReport() {
        val t = sessionSnapshot(rows.single { str(it, "name") == "other/a-reply-failed-under-the-record-before-a-reverify" })
        assertEquals(Colours("green", "ok"), colours(t))
        assertTrue(t.reportText, "Signature mismatches this session: 1" in t.reportText.lines())
        val signed = t.expertNodes.single { it.id == "signed" }
        assertEquals(ChainNode.Status.NOT_CHECKED, signed.status)
        // 1.2.2 parity (the maintainer's call, 2026-12-17): the expert row says nothing of the record before, as on iOS; the report's count above keeps it
        assertEquals(ai.teemoon.confidential.KeyCustodyCopy.noSignedReplies, signed.detail)
        assertTrue("the expert view speaks of an earlier record", t.expertNodes.none { "earlier record" in it.detail || "earlier record" in it.title })
    }

    /**
     * iOS SendGateRuleTests.offPathPagesStillCountOnAnUntracedPath: the 0.9.6 fix must not reach past a resolved path. The pages of the off-path
     * audit vectors still colour the lock when the path can't be traced (exposurescope decision 3: every service on the node is on it). Android
     * adds the untraceable trace (1.2.1 audit FIX 2, kit 0.9.7): it is judged as ambiguous, so nothing is off it either.
     */
    @Test fun offPathPagesStillCountOnAnUntracedPath() {
        val names = mapOf("review-leaks" to "other/leaks-recipe-page-names-flux-beside-it",
            "review-caveat" to "other/compromisable-recipe-page-names-flux-beside-it",
            "image-page" to "other/leaks-image-page-for-flux-engine-beside-it")
        for ((pair, name) in names) {
            val vector = rows.first { str(it, "name") == name }
            val own = rows.first { str(it, "pair") == pair && str(it, "scope") == "own" }
            val want = Colours(str(own, "lock"), str(own, "hero"))
            for (trace in listOf("ambiguous", "untraceable"))
                assertEquals("$name on an $trace path", want, auditColours(vector.getValue("page").jsonObject, trace))
        }
    }

    /** 0.9.7: both untraceable vectors colour as the ambiguous one does, and pending (not a kit value) still colours nothing. */
    @Test fun anUntraceablePathColoursAsAnAmbiguousOne() {
        val flux = rows.first { str(it, "name") == "own/flux-finding-on-a-path-this-record-cant-trace" }.getValue("page").jsonObject
        assertEquals(auditColours(flux, "ambiguous"), auditColours(flux, "untraceable"))
        assertEquals(Colours("warningMark", "advisory"), auditColours(flux, "untraceable"))
    }
}
