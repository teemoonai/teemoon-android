// ports: teemoonTests/ConformanceExposureScopeVectors.swift (iOS v1.2.1; kit exposurescope 0.3.1: eachQuote passes .traced(path); ambiguousCopy final)
//        before: (iOS v1.2.1; ConformanceExposureScopeTests.eachQuote, backlog #7)
//
// Kit exposurescope 0.3.1 quoteRule through the production rollup: iOS runs each quote through ModelNodeAudit.rollup; Android's rollup is
// modelNodeAuditOver here in :app. The image page comes in through the enclave's own image row (a plaintext toucher); the path is one hop
// (service on revision, running the page's image) or ambiguous. The colour never changes: LEAKS either way; only the sentence does.
package ai.teemoon.app

import ai.teemoon.confidential.AmbiguousPathCopy
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ChatPath
import ai.teemoon.confidential.DeployLog
import ai.teemoon.confidential.EnclaveGroup
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.ImageEntry
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.MODEL_COMPOSE_REPO
import ai.teemoon.confidential.PlaintextExposure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteRuleRollupTest {
    private val vectors = Json.parseToJsonElement(javaClass.getResourceAsStream("/exposurescope.json")!!.reader().readText()).jsonObject["vectors"]!!.jsonObject
    private val quotes = vectors["quotes"]!!.jsonArray.map { it.jsonObject }

    private fun str(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    private fun page(url: String) = AuditIndex.pagePath(url)!!

    /** iOS ConformanceExposureScopeVectors.index: the image page with summary "s", the recipe page with "r"; fresh for the everyday claim. */
    private fun index(image: JsonObject, revision: JsonObject): Pair<AuditIndex, String> {
        val img = str(image, "image"); val digest = str(image, "digest")
        val file = str(revision, "file"); val sha = str(revision, "fileSHA256")
        val recipe = revision["page"]?.takeIf { it !is JsonNull }?.jsonObject
        val base = AuditIndex.Index(schema = 1, images = mapOf(img to listOf(digest)),
            manifests = if (recipe == null) emptyMap() else mapOf("$MODEL_COMPOSE_REPO/$file" to listOf(sha)), measured = emptyList())
        val bare = AuditIndex(fixedIndex = base)
        val imageURL = bare.imageAuditURL(img, digest)!!
        val classes = mutableMapOf(page(imageURL) to str(image, "verdictClass"))
        val exposure = mutableMapOf(page(imageURL) to AuditIndex.Exposure("s", scopeKind = str(image, "scope_kind"), scopedBy = image["scoped_by"]?.jsonPrimitive?.content))
        if (recipe != null) {
            val r = page(bare.manifestAuditURL(file, sha)!!)
            classes[r] = str(recipe, "verdictClass")
            exposure[r] = AuditIndex.Exposure("r", scopeKind = "recipe", services = recipe["services"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
        val audit = AuditIndex(fixedIndex = base.copy(verdictClass = classes, exposure = exposure), fetch = { AuditIndex.Reply(304, ByteArray(0)) }, nowMs = { 1_000L })
            .also { runBlocking { it.refresh() } }
        return audit to imageURL
    }

    @Test fun eachQuote() {
        assertEquals(listOf(1, 2, 3), quotes.map { it["number"]!!.jsonPrimitive.content.toInt() })
        for (q in quotes) {
            val image = q["imagePage"]!!.jsonObject; val revision = q["revision"]!!.jsonObject
            val (audit, imageURL) = index(image, revision)
            assertTrue("precondition: fresh", audit.isFreshForEveryday)
            val source = DeployLog.Source(str(revision, "commit"), str(revision, "file"), str(revision, "fileSHA256"))
            val path = if (str(q, "chatPath") == "ambiguous") ChatPath.Result.Ambiguous("kit")
                else ChatPath.Result.Path(listOf(ChatPath.Hop(str(q, "service"), source, ImageRef(str(image, "image"), str(image, "digest")))))
            val row = ImageEntry(id = "engine", name = str(image, "image"), kind = ImageEntry.Kind.REGISTRY, plaintextRole = PlaintextExposure.Role.MODEL_SERVER, auditURL = imageURL)
            val group = EnclaveGroup(id = "model", role = "model enclave", primary = true, binding = "", mrConfig = null, quoteVerified = true, images = listOf(row))
            val rollup = modelNodeAuditOver(group, hasAttestation = true, trace = ai.teemoon.confidential.PathTrace.Traced(path), runningSources = listOf(source), composeManager = null, host = null, walking = false, audit = audit)
            val name = str(q, "name")
            assertEquals("$name: the colour never changes", EverydayAuditState.LEAKS, rollup.state)
            val want = if (str(q["expected"]!!.jsonObject, "quotes") == "summary") audit.exposureSummary(imageURL) else AmbiguousPathCopy.FINDING
            assertEquals(name, want, rollup.leaksExposure)
        }
    }
}
