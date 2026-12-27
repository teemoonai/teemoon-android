// protects: a start script in near.ai's measured manifest is said on the trust screen and in the copied report, and nothing beside it claims
// more than the images; a manifest without one, or with an empty or blank one, reads exactly as before (the maintainer's call, 2026-12-23).
// iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartScriptTest {
    private val compose = "services:\\n  a:\\n    image: nearaidev/a@sha256:${"a".repeat(64)}\\n"
    /** A dstack manifest with [fields] (raw JSON members) beside its Compose file. */
    private fun manifest(vararg fields: String) = (listOf("\"runner\":\"docker-compose\"", "\"docker_compose_file\":\"$compose\"", "\"allowed_envs\":[\"HF_TOKEN\"]") + fields).joinToString(",", "{", "}")

    @Test fun aManifestHasAScriptOnlyWhenItsTextIsNotBlank() {
        for (f in listOf("\"pre_launch_script\":\"echo hi\"", "\"init_script\":\"echo hi\"", "\"init_script\":[\"\",\"echo hi\"]", "\"pre_launch_script\":\"\",\"init_script\":\"echo hi\"",
            "\"pre\\u005flaunch_script\":\"echo hi\"", "\"pre_launch_script\":[\"echo hi\"]", "\"pre_launch_script\":{\"a\":1}"))
            assertTrue(f, StartScript.runsIn(manifest(f)))
        for (f in listOf("\"pre_launch_script\":\"\"", "\"pre_launch_script\":\" \\n\\t\\r\\n \"", "\"pre_launch_script\":null", "\"init_script\":[]", "\"init_script\":[\"\",\" \"]", "\"init_script\":null",
            "\"name\":\"pre_launch_script\""))
            assertFalse(f, StartScript.runsIn(manifest(f)))
        assertFalse("no such field", StartScript.runsIn(manifest()))
        assertFalse("a raw Compose file, a comment naming the field", StartScript.runsIn("# \"pre_launch_script\"\nservices:\n  a:\n    image: b\n"))
        assertFalse(StartScript.runsIn(null)); assertFalse(StartScript.runsIn(""))
        assertTrue("a manifest that doesn't parse isn't said to have none", StartScript.runsIn("{\"pre_launch_script\":\"echo hi\","))
    }

    /**
     * The last look of 2026-12-23: what near.ai could write so that the row stays away while a shell is still handed a text. dstack gives the
     * field to bash as it stands, so only ASCII's white space is nothing to run; and a manifest this reader can't follow is not one without a script.
     */
    @Test fun aScriptIsNotHiddenByItsSpelling() {
        for (f in listOf("\"pre_launch_script\":\"\\u00a0\"", "\"init_script\":[\"\\u2028\\u3000\"]", "\"pre_launch_script\":\"\\u001f\"", "\"pre_launch_script\":\"\\u000b\""))
            assertTrue(f, StartScript.runsIn(manifest(f)))
        // twice in one manifest: this reader keeps the last, and which one dstack runs is not teemoon's to guess; said either way
        assertTrue(StartScript.runsIn(manifest("\"pre_launch_script\":\"echo hi\",\"pre_launch_script\":\"\"")))
        assertTrue(StartScript.runsIn(manifest("\"pre_launch_script\":\"\",\"pre_launch_script\":\"echo hi\"")))
        assertTrue(StartScript.runsIn(manifest("\"init_script\":null,\"init_script\":[]").replace("[]", "[\"x\"]")))
        assertTrue("the first one's name in an escape", StartScript.runsIn(manifest("\"pre\\u005flaunch_script\":\"echo hi\",\"pre_launch_script\":\"\"")))
        // not JSON to this reader: an escaped name in a manifest cut short, a second value behind the first, a byte order mark before it
        assertTrue(StartScript.runsIn("{\"pre\\u005flaunch_script\":\"echo hi\","))
        assertTrue(StartScript.runsIn(manifest() + "{\"pre_launch_script\":\"echo hi\"}"))
        assertTrue(StartScript.runsIn("\uFEFF" + manifest("\"pre_launch_script\":\"echo hi\"")))
        assertFalse(StartScript.runsIn("\uFEFF" + manifest()))
        assertFalse("a manifest cut short that names no script", StartScript.runsIn(manifest("\"name\":\"\\u00e9\"").dropLast(1)))
        assertFalse("a name that is only a value, an escape elsewhere", StartScript.runsIn(manifest("\"name\":\"pre_launch_script\"", "\"note\":\"\\u00e9\\u003c\"")))
    }

    private fun quote(manifest: String, verified: Boolean = true) = TdxVerificationResult(
        TdxMeasurements.stub(ByteArray(64), ("01" + AttestationRecord.sha256Hex(manifest)).hexToBytes() + ByteArray(15)), verified, verified, null)
    private fun record(model: String, gateway: String = manifest(), quoteOf: String = model, verified: Boolean = true) = AttestationRecord.preview.copy(
        gpuNodeComposeManifest = model, composeManifest = gateway, gpuQuoteVerification = quote(quoteOf, verified), quoteVerification = quote(gateway))
    private val images = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/a", "a".repeat(64), hosts = listOf("gateway", "model"))), emptyList())
    private val inner = "services:\n  proxy:\n    image: nearaidev/vllm-proxy-rs@sha256:${"b".repeat(64)}\n    environment:\n      - OHTTP_ENABLED=true\n"
    private fun groups(r: AttestationRecord) = EnclaveGrouping(r, images, inner, ModelLayerVerification.VERIFIED, AuditIndex(fixedIndex = null)).groups()
    private fun summary(r: AttestationRecord) = AttestationSummary(attestation = r, state = AttestationState.OK, timedOut = false, provider = null, lastRequestUsedE2EE = true,
        lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0, gatewayTrustResponseCount = 0, attestationFetchFailed = false, imageProvenance = images)

    private val script = manifest("\"pre_launch_script\":\"echo hi\"")

    @Test fun theRowStandsOnTheMachineWhoseManifestHasTheScript() {
        fun rows(r: AttestationRecord) = groups(r).associate { it.primary to it.startScript }
        val row = "near.ai also runs a start script on this machine. its text is part of what was attested, but teemoon doesn't check what it does."
        assertEquals(mapOf(true to row, false to null), rows(record(script)))
        assertEquals(mapOf(true to null, false to row), rows(record(manifest(), gateway = script)))
        assertEquals(mapOf(true to null, false to null), rows(record(manifest("\"pre_launch_script\":\" \\n\""), gateway = manifest("\"pre_launch_script\":\"\""))))
    }

    @Test fun onlyAVerifiedQuoteOverThisManifestMakesItsTextAttested() {
        val bare = "near.ai also runs a start script on this machine. teemoon doesn't check what it does."
        assertEquals("the quote commits to another manifest", bare, record(script, quoteOf = manifest()).startScriptRow(model = true))
        assertEquals("the quote doesn't verify", bare, record(script, verified = false).startScriptRow(model = true))
        assertEquals("no quote", bare, record(script).copy(gpuQuoteVerification = null).startScriptRow(model = true))
    }

    @Test fun theSentencesAroundTheListClaimTheImagesOnly() {
        val with = groups(record(script)).first { it.primary }; val without = groups(record(manifest())).first { it.primary }
        assertTrue(without.binding, "which names the images below" in without.binding)
        assertTrue(with.binding, "and its start script" in with.binding)
        assertEquals("images without a tag only handle encrypted data or content-free telemetry, per the attested compose.", without.plaintextCaption)
        assertEquals(without.plaintextCaption + " this doesn't cover the start script.", with.plaintextCaption)
        assertEquals(without.measurementCaption + " this doesn't cover the start script.", with.measurementCaption)
        assertEquals("the images are still listed, and still verified", without.images, with.images)
        val unknown = EnclaveGrouping(record(script), images, null, null, AuditIndex(fixedIndex = null)).groups().first { it.primary }.plaintextCaption!!
        assertTrue("an analysis gap says it already", unknown.startsWith("nothing is tagged, which isn't an all-clear.") && "start script" !in unknown)
    }

    /**
     * protects: an image that only the start script names is listed and says so, and never stands for one the Compose file names, whatever its name (2026-12-24): not the proxy, not the
     * engine, not "published build".
     */
    @Test fun anImageOnlyTheScriptNamesIsNoneOfTheFiles() = kotlinx.coroutines.runBlocking {
        val digest = "5".repeat(64); val named = "nearaidev/vllm-proxy-rs@sha256:$digest"; val outer = manifest("\"pre_launch_script\":\"docker run $named\"")
        val refs = ProvenanceParsing.imageRefs(listOf("gateway" to manifest(), "model" to outer, "model" to inner))
        assertEquals(listOf(digest), refs.filter { it.isScriptOnly }.map { it.digest })
        val rows = EnclaveGrouping(record(outer), ManifestProvenance.AllVerified(refs, emptyList()), inner, ModelLayerVerification.VERIFIED, AuditIndex(fixedIndex = null)).groups()
            .first { it.primary }.images.filter { it.name.endsWith("vllm-proxy-rs") }
        val own = rows.single { it.digestFull != "sha256:$digest" }; val scripted = rows.single { it.digestFull == "sha256:$digest" }
        assertEquals(PlaintextExposure.Role.E2EE_TERMINATOR, own.plaintextRole); assertEquals(null, own.note)
        assertEquals(listOf(null, null, emptyList<Any>()), listOf(scripted.plaintextRole, scripted.capability, scripted.configLines)); assertEquals("named in the start script.", scripted.note)
        assertEquals(true to false, isRecipeImage(own.digestFull, isLocalEngine = false, isGuestOS = false, innerComposeYaml = inner) to isRecipeImage(scripted.digestFull, isLocalEngine = false, isGuestOS = false, innerComposeYaml = outer))
        // a Compose file's name for it goes before the script's
        assertEquals(emptySet<String>(), ProvenanceParsing.imageRefs(listOf("model" to outer, "model" to "services:\n  p:\n    image: $named\n")).first { it.digest == digest }.scriptOnly)
        // a file with no near.ai image isn't "published" by the script's
        val bare = "{\"docker_compose_file\":\"services:\\n  a:\\n    image: x/y@sha256:${"6".repeat(64)}\\n\",\"pre_launch_script\":\"docker run $named\"}"
        assertFalse(ProvenanceService(http = { _, _ -> throw java.io.IOException("not asked") }).verifyManifest(bare) is ManifestProvenance.AllVerified)
    }

    @Test fun theCopiedReportNamesTheScriptsMachines() {
        fun line(r: AttestationRecord) = summary(r).shareText(0, 0, 0).lines().singleOrNull { it.startsWith("Start script") }
        assertEquals("Start script (model): present, not checked by teemoon", line(record(script)))
        assertEquals("Start script (gateway): present, not checked by teemoon", line(record(manifest(), gateway = script)))
        assertEquals("Start script (model and gateway): present, not checked by teemoon", line(record(script, gateway = script)))
        assertNull(line(record(manifest())))
        fun rest(r: AttestationRecord) = summary(r).shareText(0, 0, 0).lines().filterNot { it.startsWith("Start script") || it.startsWith("Fetched") }
        val r = record(manifest())
        assertEquals("nothing else in it moves", rest(r), rest(r.copy(gpuNodeComposeManifest = script, gpuQuoteVerification = quote(script))))
    }

    @Test fun theCheckRunsReasonEndsAtTheHardware() {
        fun why(r: AttestationRecord) = summary(r).verificationRun.first { it.id == "model" }.why
        assertEquals("proves the AI model runs inside sealed hardware.", why(record(script)))
        for (r in listOf(record(manifest()), record(manifest(), gateway = script)))
            assertEquals("proves the AI model runs inside sealed hardware, and shows which code that machine reports.", why(r))
    }

    /** The everyday lines about the build and its review: the listed programs beside a script, unchanged without one; nothing else moves. */
    @Test fun theEverydayLinesSpeakOfTheListedProgramsOnly() {
        fun claims(startScript: Boolean, audit: EverydayAuditState = EverydayAuditState.REVIEWED) = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, modelName = "glm", e2eeKeyBound = true, provenanceState = StepState.DONE,
            hasSigningAddress = true, auditState = audit, startScript = startScript)).everydayClaims
        val with = claims(true); val without = claims(false)
        fun detail(c: List<TrustClaim>, id: String) = c.first { it.id == id }.detail
        assertEquals(RunningCodeDraftCopy.CLAIM_WITH_SCRIPT, detail(with, "identity"))
        assertEquals(RunningCodeDraftCopy.CLAIM, detail(without, "identity"))
        assertEquals("teemoon's AI-assisted fable miniaudit found none of the listed programs copying messages. this doesn't cover the start script.", detail(with, "audit"))
        assertEquals("teemoon's AI-assisted fable miniaudit found nothing copying messages here.", detail(without, "audit"))
        assertEquals("teemoon's AI-assisted fable miniaudit found none of the listed programs copying messages. near.ai operators could still change the setup. this doesn't cover the start script.", detail(claims(true, EverydayAuditState.REVIEWED_WITH_CAVEAT), "audit"))
        assertEquals("teemoon's AI-assisted fable miniaudit found nothing copying messages here. near.ai operators could still change the setup.", detail(claims(false, EverydayAuditState.REVIEWED_WITH_CAVEAT), "audit"))
        for (state in listOf(EverydayAuditState.REVIEWED, EverydayAuditState.REVIEWED_WITH_CAVEAT)) {
            val a = claims(true, state); val b = claims(false, state)
            fun title(c: List<TrustClaim>) = c.first { it.id == "audit" }.title
            assertEquals(if (state == EverydayAuditState.REVIEWED) "fable miniaudit of the listed programs done" to "fable miniaudit done"
                else "fable miniaudit of the listed programs done, with a catch" to "fable miniaudit done, with a catch", title(a) to title(b))
            assertEquals("no status, order or place to jump to moves", b.map { it.copy(detail = "", title = "") }, a.map { it.copy(detail = "", title = "") })
            assertEquals(b.filter { it.id !in setOf("identity", "audit") }, a.filter { it.id !in setOf("identity", "audit") })
        }
    }

    /** No colour, verdict or check count reads the script: the same record with and without one has the same summary. */
    @Test fun theVerdictDoesNotReadTheScript() {
        val a = summary(record(manifest())); val b = summary(record(script))
        assertFalse(a.hasStartScript); assertTrue(b.hasStartScript)
        fun verdict(s: AttestationSummary) = listOf(s.headerSeverity, s.headerIcon, s.provenanceState, s.codeIdentityValid, s.checksPassed, s.checksTotal, s.runResult, s.everyCheckPassed)
        assertEquals(verdict(a), verdict(b))
    }

    /** near.ai's recorded fleet (2026-12-22): the row where the manifest has a script, and everything but the listed sentences as without one. */
    @Test fun theRecordedFleetReadsAsBeforeButForTheRow() {
        fun compose(e: JsonObject) = ModelCandidates.tcbInfo(e["info"] as? JsonObject)?.get("app_compose")?.jsonPrimitive?.content
        val machines = Live20261222.lists.flatMap { it.list }.mapNotNull(::compose).distinct()
        val gateways = Live20261222.lists.mapNotNull { compose(it.gateway) }.distinct()
        assertTrue("machines $machines", machines.size >= 3 && gateways.isNotEmpty())
        assertTrue("every recorded model machine has a script", machines.all(StartScript::runsIn))
        assertTrue("no recorded gateway has one", gateways.none(StartScript::runsIn))
        for (m in machines) {
            val o = Json.parseToJsonElement(m).jsonObject
            assertTrue(o.getValue("pre_launch_script").jsonPrimitive.content.isNotBlank())
            assertTrue("no recorded manifest has an init script", (o["init_script"] ?: JsonNull) == JsonNull)
            val bare = JsonObject(o + ("pre_launch_script" to JsonPrimitive(""))).toString()
            assertFalse(StartScript.runsIn(bare))
            val a = groups(record(m, gateways[0])); val b = groups(record(bare, gateways[0]))
            assertEquals(StartScriptCopy.row(attested = true), a.first { it.primary }.startScript)
            assertEquals("the gateway's card", b.first { !it.primary }, a.first { !it.primary })
            fun kept(g: EnclaveGroup) = g.copy(startScript = null, binding = "", plaintextCaption = null, measurementCaption = null)
            assertEquals(kept(b.first { it.primary }), kept(a.first { it.primary }))
        }
    }
}
