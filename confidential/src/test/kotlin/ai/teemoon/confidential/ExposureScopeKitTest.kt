// ports: teemoonTests/ConformanceExposureScopeVectors.swift (iOS v1.3.0; iOS, the 0.9.6 onPath lock fix: anUnscopedImagePageCountsOnlyWhereThePathRunsItsImage)
// ports: teemoonTests/ConformanceExposureScopeVectors.swift (iOS v1.3.0; kit exposurescope 0.3.1: itsKitVersion; ambiguousCopy is final, "may apply")
// ports: teemoonTests/ConformanceExposureScopeVectors.swift (iOS v1.3.0; iOS on release/1.1.2; kit exposurescope 0.1.0)
//        teemoonTests/AuditIndexTests.swift (iOS v1.3.0; exposure scoped_by decodes)
//        teemoonTests/ConformanceExposureScopeVectors.swift (iOS v1.3.0;, kit exposurescope 0.3.0; the review's input/121-ios7 full/): cases
//        1-8, walks 1-10 over the pack revision, quotes 1-3, ambiguousCopy, aNamedServiceWithAnUnreadableImageKeepsThePage. iOS's eachQuote goes
//        through ModelNodeAudit.rollup: Android's rollup is the app's, so that half is app QuoteRuleRollupTest; here the quote is leaksQuote over onPath.
//
// conformance/vendor/exposurescope.json (kit 0.3.1, byte for byte iOS's): audit's vectors through ModelNodeAuditPath.onPath, the walks through
// ChatPath.resolve, the quotes through ModelNodeAuditPath.leaksQuote, plus the edge choices iOS pins beyond the kit (audit confirmed them): a
// recipe page that is not LEAKS does not carry the image's leak, any one path service the recipe names carries it, an ambiguous path is unchanged,
// and a resolved path with no hop on the image keeps the page only through a named off-path service on it (an unreadable one keeps it).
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
    private val vectors = doc["vectors"]!!.jsonObject
    private val cases = vectors["cases"]!!.jsonArray.map { it.jsonObject }
    private val walks = vectors["walks"]!!.jsonArray.map { it.jsonObject }
    private val quotes = vectors["quotes"]!!.jsonArray.map { it.jsonObject }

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

    private fun source(revision: JsonObject) = DeployLog.Source(str(revision, "commit"), str(revision, "file"), str(revision, "fileSHA256"))

    private fun hop(service: String, image: JsonObject, revision: JsonObject, named: List<ImageRef?> = emptyList()) =
        ChatPath.Hop(service, source(revision), ImageRef(str(image, "image"), str(image, "digest")), named)

    /** The walk's revision when the vector names none (iOS: the pack revision, cases 1-4's): every service runs on it. */
    private val walkSource get() = source(cases.first()["revision"]!!.jsonObject)

    /** walkRule: from host over compose, every running service on [on] (the `running` list, else every service in the file). */
    private fun walk(v: JsonObject, on: DeployLog.Source = walkSource): ChatPath.Result {
        val compose = str(v, "compose")
        val names = v["running"]?.jsonArray?.map { it.jsonPrimitive.content } ?: ComposeFile.parse(compose).services.map { it.name }.sorted()
        val running = names.map { RunningService(it, on.file, on.fileSha256, on.commit, null, null) }
        return ChatPath.resolve(str(v, "host"), running) { s -> if (s == on) compose else null }
    }

    private fun counted(case: JsonObject): Boolean {
        val image = case["imagePage"]!!.jsonObject; val revision = case["revision"]!!.jsonObject
        val f = fixture(image, revision)
        if (case["compose"] != null) {
            val path = walk(case, source(revision))
            return f.image in ModelNodeAuditPath.onPath(listOf(f.image), path, listOf(source(revision)), f.audit)
        }
        // pathImage: what the hop runs when it is not the page's image; namedImage: an off-path service the hop names outside its command line
        val runs = case["pathImage"]?.jsonObject ?: image
        val named = case["namedImage"]?.jsonObject?.let { listOf(ImageRef(str(it, "image"), str(it, "digest"))) }.orEmpty()
        val h = ChatPath.Hop(str(case, "service"), source(revision), ImageRef(str(runs, "image"), str(runs, "digest")), named)
        // the image page is one of the enclave's own pages (it came in through the enclave's image rows)
        return f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Path(listOf(h)), listOf(h.source), f.audit)
    }

    @Test fun theKitIsExposurescope031() {
        assertEquals("exposurescope", str(doc, "fixtureClass"))
        assertEquals("0.3.1", str(doc, "kitVersion"))
        assertEquals("teemoon-ios", str(doc, "sourceOfTruth"))
        assertEquals((1..8).toList(), cases.map { it["number"]!!.jsonPrimitive.int })
        assertEquals((1..10).toList(), walks.map { it["number"]!!.jsonPrimitive.int })
        assertEquals((1..3).toList(), quotes.map { it["number"]!!.jsonPrimitive.int })
    }

    /** The kit pins the honest copy; AmbiguousPathCopy is its only source in the app. */
    @Test fun theAmbiguousCopyIsTheKits() = assertEquals(str(vectors, "ambiguousCopy"), AmbiguousPathCopy.FINDING)

    /** Final wording (the maintainer 2026-12-16), letter for letter. */
    @Test fun theAmbiguousCopyIsFinal() =
        assertEquals("couldn't trace which services handle this chat on this node; a finding elsewhere on it may apply", AmbiguousPathCopy.FINDING)

    @Test fun eachWalk() {
        val red = walks.mapNotNull { w ->
            val want = w["expected"]!!.jsonObject
            val r = walk(w)
            val ambiguous = want["ambiguous"]!!.jsonPrimitive.boolean
            val path = want["path"]?.jsonArray?.map { it.jsonPrimitive.content }
            val ok = if (ambiguous) r is ChatPath.Result.Ambiguous else (r as? ChatPath.Result.Path)?.hops?.map { it.service } == path
            if (ok) null else "walk ${w["number"]} ${w["name"]}: got $r want $want"
        }
        assertTrue("red walks:\n" + red.joinToString("\n"), red.isEmpty())
    }

    /** cases 7-8 carry a compose: expected.path is the walk's hops, read before the rollup. */
    @Test fun aRouterCaseWalksToItsEngine() {
        for (c in cases.filter { it["compose"] != null }) {
            val want = c["expected"]!!.jsonObject["path"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertEquals("case ${c["number"]}", want, (walk(c, source(c["revision"]!!.jsonObject)) as? ChatPath.Result.Path)?.hops?.map { it.service })
        }
    }

    /** quoteRule: the rollup's sentence over the case's index, the path one hop (service on revision, running the page's image) or ambiguous. */
    @Test fun eachQuote() {
        val red = quotes.mapNotNull { q ->
            val image = q["imagePage"]!!.jsonObject; val revision = q["revision"]!!.jsonObject
            val f = fixture(image, revision)
            val path = if (str(q, "chatPath") == "path") ChatPath.Result.Path(listOf(hop(str(q, "service"), image, revision))) else ChatPath.Result.Ambiguous("kit")
            val urls = ModelNodeAuditPath.onPath(listOf(f.image), path, listOf(source(revision)), f.audit)
            val got = ModelNodeAuditPath.leaksQuote(urls, path, f.audit)
            val want = when (str(q["expected"]!!.jsonObject, "quotes")) {
                "summary" -> f.audit.exposureSummary(f.image)
                "ambiguousCopy" -> str(vectors, "ambiguousCopy")
                else -> error("unknown quotes")
            }
            if (got == want) null else "quote ${q["number"]} ${q["name"]}: got $got want $want"
        }
        assertTrue("red quotes:\n" + red.joinToString("\n"), red.isEmpty())
    }

    /** "ambiguous or unknown": no path at all quotes as an ambiguous one does. */
    @Test fun anUnknownPathQuotesAsAnAmbiguousOne() {
        val q = quotes.first { it["number"]!!.jsonPrimitive.int == 1 }
        val f = fixture(q["imagePage"]!!.jsonObject, q["revision"]!!.jsonObject)
        assertEquals(AmbiguousPathCopy.FINDING, ModelNodeAuditPath.leaksQuote(listOf(f.image), null, f.audit))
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

    /**
     * iOS ConformanceExposureScopeTests.aNamedServiceWithAnUnreadableImageKeepsThePage (audit 1.2.0 mutant 12, recipeCarries' fail-safe): the router
     * names an off-path service whose image can't be read. It might run the leaking image, so the page stays.
     */
    @Test fun aNamedServiceWithAnUnreadableImageKeepsThePage() {
        val c = case(6)
        val image = c["imagePage"]!!.jsonObject; val revision = c["revision"]!!.jsonObject
        val f = fixture(image, revision)
        val router = c["pathImage"]!!.jsonObject
        fun kept(named: List<ImageRef?>): Boolean {
            val h = ChatPath.Hop(str(c, "service"), source(revision), ImageRef(str(router, "image"), str(router, "digest")), named)
            return f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Path(listOf(h)), listOf(h.source), f.audit)
        }
        assertTrue("an unreadable named image keeps the image page", kept(listOf(null)))
        assertFalse("with nothing named, the page is off the path", kept(emptyList()))
    }

    /**
     * iOS ConformanceExposureScopeTests.anUnscopedImagePageCountsOnlyWhereThePathRunsItsImage. Beyond the kit (sendgate lockScope image-page/other):
     * an unscoped image page leaks wherever its image runs, so on a resolved path it counts only when a hop runs that image or names a service
     * that does; ambiguous keeps it.
     */
    @Test fun anUnscopedImagePageCountsOnlyWhereThePathRunsItsImage() {
        val c = case(4)
        val image = c["imagePage"]!!.jsonObject; val revision = c["revision"]!!.jsonObject
        assertNull(opt(image, "scoped_by"))
        val f = fixture(image, revision)
        val src = source(revision)
        fun kept(named: List<ImageRef?>): Boolean {
            val h = ChatPath.Hop("model-vllm-glm53-pd", src, ImageRef("docker.io/vllm/vllm-openai", "ab".repeat(32)), named)
            return f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Path(listOf(h)), listOf(src), f.audit)
        }
        assertFalse("no hop runs the image: off the path", kept(emptyList()))
        assertTrue("a hop names an off-path service on the image: kept", kept(listOf(ImageRef(str(image, "image"), str(image, "digest")))))
        assertTrue("an unreadable named image: kept", kept(listOf(null)))
        assertTrue(f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Ambiguous("x"), listOf(src), f.audit))
    }

    /** An ambiguous path counts every running revision's page as before; the scope rule never drops a page there. */
    @Test fun anAmbiguousPathIsUnchanged() {
        val c = case(1)
        val f = fixture(c["imagePage"]!!.jsonObject, c["revision"]!!.jsonObject)
        assertEquals(listOf(f.image), ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Ambiguous("x"), emptyList(), f.audit))
    }

    /**
     * A resolved path on which no hop runs the image (kit case 5) drops the recipe-scoped image page; a named off-path service on it (case 6) keeps
     * it, and so does a named service whose image can't be read (iOS ConformanceExposureScopeTests.aNamedServiceWithAnUnreadableImageKeepsThePage).
     */
    @Test fun noHopOnTheImageKeepsThePageOnlyThroughANamedService() {
        val c = case(1)
        val image = c["imagePage"]!!.jsonObject; val revision = c["revision"]!!.jsonObject
        val f = fixture(image, revision)
        val other = ImageRef("docker.io/nearaidev/other", "0".repeat(64))
        fun kept(named: List<ImageRef?>): Boolean {
            val h = ChatPath.Hop(str(c, "service"), source(revision), other, named)
            return f.image in ModelNodeAuditPath.onPath(listOf(f.image), ChatPath.Result.Path(listOf(h)), listOf(h.source), f.audit)
        }
        assertFalse("nothing on the path runs or names the image", kept(emptyList()))
        assertFalse("a named service on another image", kept(listOf(other)))
        assertTrue("a named service on the image", kept(listOf(ImageRef(str(image, "image"), str(image, "digest")))))
        assertTrue("a named service whose image can't be read", kept(listOf(null)))
    }

}
