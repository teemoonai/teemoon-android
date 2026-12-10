// ports: teemoonTests/ConformanceExposureScopeVectors.swift (iOS v1.2.0; iOS on release/1.1.2; kit exposurescope 0.1.0)
//        teemoonTests/AuditIndexTests.swift (iOS v1.2.0; exposure scoped_by decodes)
//
// conformance/vendor/exposurescope.json (kit 0.1.0, byte for byte iOS's): audit's four vectors through ModelNodeAuditPath.onPath, plus the
// edge choices iOS pins beyond the kit (audit confirmed them): a recipe page that is not LEAKS does not carry the image's leak, any one
// path service the recipe names carries it, an ambiguous path is unchanged, no hop on the image never drops its page.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureScopeKitTest {
    private val doc = Json.parseToJsonElement(javaClass.getResourceAsStream("/exposurescope.json")!!.reader().readText()).jsonObject
    private val cases = doc["vectors"]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }

    private class Fixture(val audit: AuditIndex, val image: String)

    private fun str(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    private fun opt(o: JsonObject, k: String) = o[k]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    /** The harness text: the image page under images with its class and exposure, the recipe page under manifests when the revision has one. */
    private fun fixture(image: JsonObject, revision: JsonObject): Fixture {
        val img = str(image, "image"); val digest = str(image, "digest")
        val file = str(revision, "file"); val sha = str(revision, "fileSHA256")
        val page = revision["page"]?.takeIf { it !is JsonNull }?.jsonObject
        val bare = AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = mapOf(img to listOf(digest)),
            manifests = if (page == null) emptyMap() else mapOf("$MODEL_COMPOSE_REPO/$file" to listOf(sha)), measured = emptyList()))
        val imageURL = bare.imageAuditURL(img, digest)!!
        val classes = mutableMapOf(AuditIndex.pagePath(imageURL)!! to str(image, "verdictClass"))
        val exposure = mutableMapOf(AuditIndex.pagePath(imageURL)!! to AuditIndex.Exposure("s", scopeKind = str(image, "scope_kind"), scopedBy = opt(image, "scoped_by")))
        if (page != null) {
            val recipe = AuditIndex.pagePath(bare.manifestAuditURL(file, sha)!!)!!
            classes[recipe] = str(page, "verdictClass")
            exposure[recipe] = AuditIndex.Exposure("r", scopeKind = "recipe", services = page["services"]!!.jsonArray.map { it.jsonPrimitive.content })
        }
        val audit = AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = mapOf(img to listOf(digest)),
            manifests = if (page == null) emptyMap() else mapOf("$MODEL_COMPOSE_REPO/$file" to listOf(sha)), measured = emptyList(),
            verdictClass = classes, exposure = exposure))
        return Fixture(audit, imageURL)
    }

    private fun hop(service: String, image: JsonObject, revision: JsonObject) = ChatPath.Hop(service,
        DeployLog.Source(str(revision, "commit"), str(revision, "file"), str(revision, "fileSHA256")), ImageRef(str(image, "image"), str(image, "digest")))

    private fun counted(case: JsonObject): Boolean {
        val image = case["imagePage"]!!.jsonObject; val revision = case["revision"]!!.jsonObject
        val f = fixture(image, revision)
        val h = hop(str(case, "service"), image, revision)
        return f.image in ModelNodeAuditPath.onPath(emptyList(), ChatPath.Result.Path(listOf(h)), listOf(h.source), f.audit)
    }

    @Test fun theKitIsExposurescope010WithAuditsFourVectors() {
        assertEquals("exposurescope", str(doc, "fixtureClass"))
        assertEquals("0.1.0", str(doc, "kitVersion"))
        assertEquals("teemoon-ios", str(doc, "sourceOfTruth"))
        assertEquals(listOf(1, 2, 3, 4), cases.map { it["number"]!!.jsonPrimitive.int })
    }

    @Test fun everyVectorThroughTheRollup() {
        val red = cases.filter { counted(it) != it["expected"]!!.jsonObject["counted"]!!.jsonPrimitive.boolean }
            .map { "${it["number"]} ${it["name"]}: counted=${counted(it)} want ${it["expected"]}" }
        assertTrue("red vectors:\n" + red.joinToString("\n"), red.isEmpty())
    }

    @Test fun scopedByDecodesAndAbsentIsNull() {
        val index = AuditIndex.decodeIndex("""{"schema":1,"images":{},"manifests":{},"measured":[],"exposure":{
            "images/a/sha256-1.md":{"summary":"s","scope_kind":"image","scoped_by":"recipe"},
            "images/b/sha256-2.md":{"summary":"s","scope_kind":"image"}}}""".toByteArray())!!
        assertEquals("recipe", index.exposure!!["images/a/sha256-1.md"]!!.scopedBy)
        assertNull(index.exposure["images/b/sha256-2.md"]!!.scopedBy)
    }

    // MARK: beyond the kit (iOS ConformanceExposureScopeTests)

    private fun case(n: Int) = cases.first { it["number"]!!.jsonPrimitive.int == n }

    /** The recipe page must be LEAKS, not only list the service. */
    @Test fun aRecipePageThatIsNotLeaksDoesNotCarryTheImagesLeak() {
        val c = case(2)
        val image = c["imagePage"]!!.jsonObject
        val revision = JsonObject(c["revision"]!!.jsonObject.toMutableMap().also {
            it["page"] = JsonObject(mapOf("verdictClass" to kotlinx.serialization.json.JsonPrimitive("qualified-pass"), "services" to c["revision"]!!.jsonObject["page"]!!.jsonObject["services"]!!))
        })
        val f = fixture(image, revision)
        val h = hop(str(c, "service"), image, revision)
        assertFalse(f.image in ModelNodeAuditPath.onPath(emptyList(), ChatPath.Result.Path(listOf(h)), listOf(h.source), f.audit))
    }

    /** Two path services on the image, one the recipe names: it judges the chat. */
    @Test fun anyPathServiceTheRecipeNamesCarriesIt() {
        val c = case(1)
        val image = c["imagePage"]!!.jsonObject; val revision = c["revision"]!!.jsonObject
        val f = fixture(image, revision)
        val qwen = hop(str(c, "service"), image, revision)
        val flux = hop("model-sg-flux2-klein-4b-tp1", image, revision)
        assertTrue(f.image in ModelNodeAuditPath.onPath(emptyList(), ChatPath.Result.Path(listOf(qwen, flux)), listOf(qwen.source), f.audit))
        assertFalse(f.image in ModelNodeAuditPath.onPath(emptyList(), ChatPath.Result.Path(listOf(qwen)), listOf(qwen.source), f.audit))
    }

    /** An ambiguous path counts every running revision's page as before; the scope rule never drops a page there. */
    @Test fun anAmbiguousPathIsUnchanged() {
        val c = case(1)
        val f = fixture(c["imagePage"]!!.jsonObject, c["revision"]!!.jsonObject)
        assertEquals(listOf(f.image), ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Ambiguous("x"), emptyList(), f.audit))
    }

    /** Never drop a recipe-scoped image page when no hop runs the image: it came in through the enclave's own image rows. */
    @Test fun noHopOnTheImageNeverDropsItsPage() {
        val c = case(1)
        val image = c["imagePage"]!!.jsonObject; val revision = c["revision"]!!.jsonObject
        val f = fixture(image, revision)
        val other = ChatPath.Hop(str(c, "service"), DeployLog.Source(str(revision, "commit"), str(revision, "file"), str(revision, "fileSHA256")),
            ImageRef("docker.io/nearaidev/other", "0".repeat(64)))
        assertTrue(f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Path(listOf(other)), listOf(other.source), f.audit))
        assertTrue(f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Path(emptyList()), emptyList(), f.audit))
    }

}
