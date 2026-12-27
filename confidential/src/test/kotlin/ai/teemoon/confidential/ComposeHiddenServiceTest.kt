package ai.teemoon.confidential

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * protects: "the image list names every container the attested Compose file starts" (security review of the shared SDK, 2026-12-23). Docker
 * ends a line at U+2028, U+2029, U+0085 and a lone carriage return too, takes a tab for a space, and reads a service in more spellings than
 * teemoon does. A file written that way started a container teemoon never showed, under "all images verified". Every such file is either
 * read, its container listed, or refused: never verified with a container missing.
 */
class ComposeHiddenServiceTest {
    /** An image whose published attestation is in the kit, so it verifies with nothing asked. */
    private val attested = SigstoreKit.positives.first()
    private val digest = attested.expectedDigest
    private val good = "nearaidev/app:v1@sha256:$digest"
    private val evil = "ghcr.io/example/app:evil"

    /** The bad files of the SDK's own cross-check, with a near.ai image as the one that verifies. */
    internal fun sdkCases(): Map<String, String> =
        Json.parseToJsonElement(File("../vendor/nearai-inference-sdk-mobile/verifier-fixtures/high-level/cases/provenance.json").readText()).jsonObject["cases"]!!.jsonArray
            .map { it.jsonObject }.filter { it["compose"] != null }.associate { it["id"]!!.jsonPrimitive.content to it["compose"]!!.jsonPrimitive.content }
            .filterKeys { it.startsWith("refused-a-line-separator") || it.startsWith("refused-a-paragraph") || it.startsWith("refused-a-next-line") || it.startsWith("refused-a-tab") || "with-content-inside" in it || "character" in it }
            .mapValues { (_, c) -> c.replace("ghcr.io/example/app:v1@sha256:$digest", good) }

    private val a = "services:\n  a:\n    image: $good\n"
    internal val teemoons = mapOf(
        "a lone carriage return in a comment" to "$a  # x\r  b:\r    image: $evil\n",
        "windows line ends" to "$a  b:\n    image: $evil\n".replace("\n", "\r\n"),
        "a verified image named in the comment after another" to "services:\n  b:\n    image: $evil # $good\n",
        "a nested services key before the real one" to "x-old:\n  services:\n    a:\n      image: $good\n$a  b:\n    image: $evil\n",
        "a second document" to "$a---\nservices:\n  b:\n    image: $evil\n",
        "a comment after services" to a.replace("services:", "services: # all") + "  b:\n    image: $evil\n",
        "services in quotes" to a.replace("services:", "\"services\":") + "  b:\n    image: $evil\n",
        "a space before the colon" to "$a  b:\n    image : $evil\n",
        "image in quotes" to "$a  b:\n    \"image\": $evil\n",
        "an escaped image key" to "$a  b:\n    \"\\x69mage\": $evil\n",
        "a service in braces" to "$a  b: {image: \"$evil\"}\n",
    )

    private suspend fun verdict(compose: String): ManifestProvenance {
        val proofs = InMemoryProvenanceProofStore().also { it.save(digest, attested.attestationJson) }
        return ProvenanceService(http = { _, _ -> error("nothing is asked") }, proofs = proofs).verifyManifest(compose)
    }

    /** Every image in the file but the verified one is listed. */
    private fun lists(compose: String) = ProvenanceParsing.tagPinnedImageRefs(compose).any { "ghcr.io/example/app" in it }

    @Test fun noContainerIsMissingUnderAllImagesVerified() = runTest {
        assertEquals("the plain file verifies", true, verdict(a).isFullyVerified)
        val hides = (sdkCases() + teemoons).filterValues { "ghcr.io/example/app" in it }
        assertEquals("the SDK's cases are read", true, hides.size >= 20)
        val fooled = hides.flatMap { (name, compose) ->
            // as raw YAML, and as near.ai's node serves it: a string in a JSON manifest
            val manifest = JsonObject(mapOf("docker_compose_file" to JsonPrimitive(compose))).toString()
            listOf(name to compose, "$name (in the manifest)" to manifest).filter { (_, c) -> verdict(c).isFullyVerified && !lists(c) }.map { it.first }
        }
        assertEquals("verified with a container missing", emptyList<String>(), fooled)
    }

    /**
     * protects: the same promise, for the spellings the security review of 2026-12-23 read with Docker Compose v5.8.1 itself. Docker starts
     * the `ghcr.io/example/app` container of every file here (or builds it); teemoon listed none of them, under "all images verified".
     */
    internal val dockerStarts: Map<String, String> get() {
        val x = "x-note: $good\n"
        val b = "  b:\n"
        return mapOf(
            "a label named image" to "services:\n  a:\n    labels:\n      image: $good\n    image: $evil\n",
            "a variable named image" to "services:\n  a:\n    environment:\n      image: $good\n    image: $evil\n",
            "a script that says image" to "services:\n  a:\n    command: |\n      image: $good\n    image: $evil\n",
            "quoted text that goes on at column 0" to "$a    command: \"x\nzzz: y\"\n$b    image: $evil\n",
            "single-quoted text that goes on at column 0" to "$a    command: 'x\nzzz: y'\n$b    image: $evil\n",
            "a list in brackets that goes on at column 0" to "$a    command: [\n\"x\"\n]\n$b    image: $evil\n",
            "brackets closed in a comment" to "$a    command: [x #]\n]\n$b    image: $evil\n",
            "a JSON file" to """{"services": {"b": {"image": "$evil"}}, "x-note": "$good"}""",
            "a JSON file over several lines" to "{\n  \"services\": {\n    \"b\": {\n      \"image\": \"$evil\"\n    }\n  },\n  \"x-note\": \"$good\"\n}",
            "an indented file with an older services key first" to "  x-old:\n    services:\n      a:\n        image: $good\n  services:\n    b:\n        image: $evil\n",
            "an escaped services key" to "\"servi\\x63es\":\n$b    image: $evil\n$x",
            "a byte order mark" to "\uFEFFservices:\n$b    image: $evil\n$x",
            "services behind a question mark" to "? services\n:\n$b    image: $evil\n$x",
            "services with a tag" to "!!str services:\n$b    image: $evil\n$x",
            "services with an anchor" to "&s services:\n$b    image: $evil\n$x",
            "an anchor defined twice" to "x-a: &img\n  image: $evil\nservices:\n$b    <<: *img\nx-b: &img\n  image: $good\n",
            "a list of merges" to "x-a: &a\n  restart: always\nx-b: &b\n  image: $evil\n${x}services:\n  s:\n    <<: [*a, *b]\n",
            "a merge of a merge" to "x-1: &one\n  image: $evil\nx-2: &two\n  <<: *one\n${x}services:\n$b    <<: *two\n",
            "a merge the readers take from a label" to "x-a: &img\n  image: $evil\n${x}services:\n$b    <<: *img\n    labels:\n      note: \"&img\"\n",
            "a variable inside the name" to "$a$b    image: ghcr.io/example/app\${X:-}@sha256:${"e".repeat(64)}\n",
            "a variable before the name" to "$a$b    image: \${X:-ghcr.io}/example/app:evil\n",
            "an alias for the image" to "x-i: &i $evil\n$a$b    image: *i\n",
            "an image with a tag before it" to "$a$b    image: !!str $evil\n",
            "a folded image" to "$a$b    image: >-\n      $evil\n",
            "a literal image" to "$a$b    image: |-\n      $evil\n",
            "an image on the next line" to "$a$b    image:\n      $evil\n",
            "an image with an escape" to "$a$b    image: \"ghcr.io/example/app:\\x65vil\"\n",
            "a service that extends another" to "${x}services:\n  base:\n    image: $evil\n$b    extends: base\n".replace("  base:\n    image: $evil", "  base:\n    image: $good"),
            "a service that is only built" to "$a$b    build:\n      dockerfile_inline: |\n        FROM $evil\n",
            "an image tagged local that a registry has" to "$a$b    image: ghcr.io/example/app:local\n",
            "a helper built here and tagged local" to "$a$b    image: ghcr.io/example/app:local\n    build:\n      dockerfile_inline: |\n        FROM alpine\n",
            "a service that merges an anchored service" to "services:\n  a: &svc\n    image: $evil\n$b    <<: *svc\n",
            "an anchor on a service's own key" to "$a  b: &svc\n    image: $evil\n",
            "an anchored service and a comment" to "$a  b: &svc # the second\n    image: $evil\n",
            "an anchored service in braces" to "$a  b: &svc {image: \"$evil\"}\n",
            "an anchored service that is an alias's" to "${x}services:\n  a: &svc\n    image: $evil\n  b: *svc\n",
            "a service that is an alias" to "x-s: &s\n  image: $evil\n${x}services:\n$b *s\n".replace("$b *s", "  b: *s"),
            "services merged in" to "x-s: &s\n$b    image: $evil\n${x}services:\n  <<: *s\n",
            "an include" to "include:\n  - other.yaml\n$a",
            "more services than any machine runs" to "services:\n" + (0 until 300).joinToString("") { "  s$it:\n    image: $good\n" } + "$b    image: $evil\n",
        )
    }

    @Test fun noSpellingDockerReadsHidesAContainer() = runTest {
        assertEquals("the plain file verifies", true, verdict(a).isFullyVerified)
        val fooled = dockerStarts.flatMap { (name, compose) ->
            val manifest = JsonObject(mapOf("docker_compose_file" to JsonPrimitive(compose))).toString()
            listOf(name to compose, "$name (in the manifest)" to manifest).filter { (_, c) ->
                val listed = (ProvenanceParsing.tagPinnedImageRefs(c) + ProvenanceParsing.imageRefs(c).map { it.image }).any { "example/app" in it }
                verdict(c).isFullyVerified && !listed
            }.map { it.first }
        }
        assertEquals("verified with a container missing", emptyList<String>(), fooled)
    }

    /**
     * protects: "built in-enclave from the attested compose" is said only of an image Docker builds. With `pull_policy: always` Docker fetches
     * the name from a registry first, and a second service that runs the build's name fetches it too unless it says `never`.
     */
    @Test fun anImageSaidToBeBuiltHereIsNotOneDockerPulls() {
        val engine = "services:\n  engine:\n    image: ghcr.io/example/app:local\n    build:\n      dockerfile_inline: |\n        FROM alpine\n    command: vllm serve x\n"
        assertEquals("built, and never pulled: read", null, ComposeFile.refusal(engine))
        assertEquals(null, ComposeFile.refusal("$engine    pull_policy: never\n  check:\n    image: ghcr.io/example/app:local\n    pull_policy: never\n"))
        assertEquals("an image that is built here and may be pulled: engine", ComposeFile.refusal("$engine    pull_policy: always\n"))
        assertEquals("an image that is built here and may be pulled: check", ComposeFile.refusal("$engine  check:\n    image: ghcr.io/example/app:local\n"))
        val labelled = "services:\n  engine:\n    image: ghcr.io/example/app:local\n    labels:\n      build: x\n    command: vllm serve x\n"
        assertEquals("a build under a label is no build", false to listOf("ghcr.io/example/app:local"), ProvenanceParsing.hasInEnclaveEngineBuild(labelled) to ProvenanceParsing.tagPinnedImageRefs(labelled))
    }

    /**
     * protects: the path a chat takes names the image a service runs, not one in the comment behind it; and a manifest dstack runs by a
     * script says nothing through its Compose file. Each was taken out with every suite green (the security review of 2026-12-23).
     */
    @Test fun aCommentNamesNoImageAndAScriptedManifestNoServices() {
        val service = ComposeFile.parse("services:\n  b:\n    image: $evil # $good\n").service("b")!!
        assertEquals("the comment's digest is not the service's", null, ChatPath.image(service))
        assertEquals(digest, ChatPath.image(ComposeFile.parse(a).service("a")!!)?.digest)
        fun manifest(runner: String?) = JsonObject(listOfNotNull(runner?.let { "runner" to JsonPrimitive(it) }, "docker_compose_file" to JsonPrimitive(a)).toMap()).toString()
        assertEquals(null, ComposeFile.refusal(manifest("docker-compose")))
        assertEquals("the recorded manifests of 2026 all name it; one that names none is read as they are", null, ComposeFile.refusal(manifest(null)))
        assertEquals("a manifest that Docker Compose doesn't run", ComposeFile.refusal(manifest("bash")))
        assertEquals(emptyList<String>(), ProvenanceParsing.tagPinnedImageRefs(manifest("bash").replace(good, evil)))
    }

    /** What Docker reads the same way stays read: the forms near.ai's own files use, and plain neighbours of the refused ones. */
    internal val dockerReads: Map<String, String> get() = mapOf(
            "a merge" to "x-g: &g\n  image: $good\n  restart: always\nservices:\n  a:\n    <<: *g\n",
            "its own image over a merge's" to "x-g: &g\n  image: $good\nservices:\n  a:\n    image: $evil\n    <<: *g\n",
            "a list under a key at the key's indentation" to "$a    command:\n    - x\n  b:\n    image: $evil\n",
            "a script with quotes and brackets in it" to "$a    command:\n    - |\n      echo \"a\n      [ -f x ] && { y; }\n  b:\n    image: $evil\n",
            "quotes and brackets that end on their line" to "$a    labels:\n      k: '[{\"a\":\"b # c\"}]'\n    command: [\"a\", 'b', c]\n    environment: { K: \"v\" }\n",
            "a variable with a default" to "services:\n  a:\n    image: \${IMG:-$good}\n",
            "a build with a name" to "$a  b:\n    image: helper\n    build:\n      dockerfile_inline: |\n        FROM alpine\n",
            "a document marker and a comment first" to "# c\n---\n$a",
            "another top-level key after services" to "${a}volumes:\n  v:\n",
        )

    @Test fun whatTheReadersReadAsDockerDoesIsNotRefused() {
        val read = dockerReads
        assertEquals(emptyMap<String, String>(), read.mapValues { ComposeFile.refusal(it.value) }.filterValues { it != null })
        assertEquals("a registry's image tagged local is a row", listOf("ghcr.io/example/app:local"),
            ProvenanceParsing.tagPinnedImageRefs("$a  b:\n    image: ghcr.io/example/app:local\n    build:\n      dockerfile_inline: |\n        FROM alpine\n"))
    }

    /**
     * protects: "a compose file of any size up to the cap is read in the time of one pass" (the security review of 2026-12-23: one 300 KB
     * line with no digest in it kept the image check busy for over ten minutes, holding the lock every screen's image rows wait on).
     */
    @Test(timeout = 20_000) fun aLongLineIsReadInOnePass() {
        val line = "x".repeat(500_000)
        assertEquals(emptyList<ImageRef>(), ProvenanceParsing.imageRefs("services:\n  a:\n    labels:\n      k: \"$line\"\n"))
        assertEquals(listOf(ImageRef("lmsysorg/sglang", digest), ImageRef("5000/app", "a".repeat(64)), ImageRef("y", "b".repeat(64))),
            ProvenanceParsing.imageRefs("image: lmsysorg/sglang:v0.5.12-cu129@sha256:$digest\nimage: localhost:5000/app@sha256:${"a".repeat(64)} x:y:z@sha256:${"b".repeat(64)} @sha256:${"c".repeat(64)} q@sha256:${"C".repeat(64)}"))
        assertEquals("the default of a variable", listOf(ImageRef("nearaidev/app", digest)), ProvenanceParsing.imageRefs("image: \${IMG:-nearaidev/app:v1@sha256:$digest}"))
    }

    /** Nothing is said from a file that isn't read: no role, no "holds" line, no model, no service, no incident ruled out. */
    @Test fun aFileThatIsntReadSaysNothing() = runTest {
        val file = "services:\n  proxy:\n    image: $good\n    environment:\n      - OHTTP_ENABLED=true\n  engine:\n    image: nearaidev/sglang:v1@sha256:${"a".repeat(64)}\n" +
            "    command: sglang.launch_server --model-path zai-org/GLM-5.3-Flash --served-model-name z-ai/glm-5.3-flash --revision 84c6\n"
        val bad = "$file  # x\u2028  log:\u2028    image: $evil\n"
        assertEquals("precondition: the plain file is read", 2, PlaintextExposure.analyze(file, null).touchers.size)
        for ((inner, outer) in listOf(bad to file, file to bad)) {
            val x = PlaintextExposure.analyze(inner, outer)
            assertEquals("no toucher and no accessor from half of the files", PlaintextExposure(emptyList()), x)
            assertEquals(true, x.groupCaption.startsWith("nothing is tagged, which isn't an all-clear."))
        }
        for (role in PlaintextExposure.Role.entries) assertEquals(null, MeasuredConfig.forRole(role, bad))
        assertEquals(null, ModelArtifact.parse(bad, "z-ai/glm-5.3-flash"))
        // no network of a file that isn't read is "internal", and no variable is listed as the only ones an operator may set
        val closed = "networks:\n  backend:\n    internal: true\n"
        assertEquals("precondition", false, MeasuredConfig.lacksEgressConfinement(file + closed))
        assertEquals(true, MeasuredConfig.lacksEgressConfinement(bad + closed))
        fun manifest(compose: String) = JsonObject(mapOf("allowed_envs" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("HOST_IP"))), "docker_compose_file" to JsonPrimitive(compose))).toString()
        assertEquals("precondition", listOf("HOST_IP"), MeasuredConfig.allowedEnvs(manifest(file)))
        assertEquals(null, MeasuredConfig.allowedEnvs(manifest(bad)))
        assertEquals("the scoped text still reads as one that isn't read", true, ComposeFile.refusal(PlaintextExposure.scoped(bad, "z-ai/glm-5.3-flash")) != null)
        val verdict = verdict(bad)
        assertEquals("written in a form teemoon doesn’t parse, so an image could be missing from this list", (verdict as ManifestProvenance.Incomplete).failures.first().reason.failureReason)
        assertEquals("no incident is ruled out", null, IncidentWarning.knownImages(verdict, false, null, null, null, null, false, null))
        // ...nor when every image of the other files verified and only the model's own file isn't read
        val others = verdict(a)
        assertEquals(true, others.isFullyVerified)
        assertEquals("precondition: the read file rules incidents out", true, IncidentWarning.knownImages(others, false, null, a, null, null, false, null) != null)
        assertEquals("no incident is ruled out by the other files' images", null, IncidentWarning.knownImages(others, false, null, bad, null, null, false, null))

        val commit = "c545c95545dba47d8bea293aaae317089ea52f4d"
        val service = ProvenanceService(http = { _, _ -> ProvenanceResponse(200, emptyMap(), bad.toByteArray()) }, cache = InMemoryProvenanceCacheStore())
        val sha = AttestationRecord.sha256Hex(bad)
        repeat(2) { assertEquals("its digest is compared as before, its services are unknown (asked, then kept)", ComposeFileFetch.Digest(sha, null), service.fetchComposeFile(commit, "prod/a.yaml")) }
        assertEquals("and no path is walked through it", null, service.fetchComposeBody(DeployLog.Source(commit, "prod/a.yaml", sha)))
    }

    /** The dstack manifest that carries [compose]. */
    private fun carried(compose: String) = JsonObject(mapOf("docker_compose_file" to JsonPrimitive(compose))).toString()

    /**
     * protects: "a compose file of any size up to the cap is read in the time of one pass" (the iPhone's security review, 2026-12-23). Seven
     * blocks that each merge the next twenty times over were 20^7 readings of the last one, from a file under 1 KB, on the trust screen's redraw.
     */
    @Test(timeout = 20_000) fun aMergeOfManyMergesIsReadOnce() {
        val levels = (7 downTo 1).joinToString("") { l -> "x-$l: &a$l\n  <<: [" + List(20) { "*a${l + 1}" }.joinToString(", ") + "]\n" }
        val text = "x-8: &a8\n  image: $evil\n${levels}services:\n  b:\n    <<: *a1\n"
        assertEquals("refused, or its image listed", true, ComposeFile.refusal(text) != null || ProvenanceParsing.tagPinnedImageRefs(text) == listOf(evil))
        val two = "x-1: &one\n  image: $evil\nx-2: &two\n  <<: *one\nservices:\n  b:\n    <<: [*two, *two]\n  c:\n    <<: *two\n"
        assertEquals("a list that merges a block twice", "an alias merged and used again beside it", ComposeFile.refusal(two))
        val once = two.replace("[*two, *two]", "*two")
        assertEquals("a block merged by two services is read as Docker reads it", null to listOf(evil), ComposeFile.refusal(once) to ProvenanceParsing.tagPinnedImageRefs(once))
    }

    /**
     * protects: the same. Every reader copies an anchor's block once for each anchor above it and once for each service that merges it: 767
     * anchors nested in 300 KB were 115 MB of text, and 256 services merging 200 anchors as much again. The largest recorded file copies 120 KB.
     */
    @Test(timeout = 20_000) fun textCopiedManyTimesOverIsRefused() {
        val stairs = StringBuilder("x-a:\n")
        var depth = 1
        while (stairs.length < 300_000) { stairs.append(" ".repeat(depth)).append("k: &a$depth\n"); depth++ }
        assertEquals("nesting", ComposeFile.refusal("$stairs$a"))
        assertEquals(emptyList<String>(), ProvenanceParsing.tagPinnedImageRefs("$stairs$a"))
        val merged = (0 until 200).joinToString("") { "x-$it: &a$it\n  k$it: ${"v".repeat(400)}\n" } +
            "x-img: &img\n  image: $evil\n  <<: [" + (0 until 200).joinToString(", ") { "*a$it" } + "]\nservices:\n" + (0 until 256).joinToString("") { "  s$it:\n    <<: *img\n" }
        assertEquals("aliases that grow", ComposeFile.refusal(merged))
    }

    /** protects: the same, and that no file ends the app: a line of list marks, of anchors, or of merges as long as the cap lets it be is answered, whatever the answer. */
    @Test(timeout = 20_000) fun aLineOfMarksIsReadInOnePass() {
        for (text in listOf("$a    command:\n      ${"- ".repeat(200_000)}x\n", "$a    command:\n      ${"&a ".repeat(130_000)}x\n",
            "x-g: &g\n  image: $good\nservices:\n  a:\n    <<: [${List(100_000) { "*g" }.joinToString(", ")}]\n")) ComposeFile.refusal(text)
        assertEquals(null, ComposeFile.refusal("$a    x-a:\n      - - - x\n"))
    }

    /**
     * protects: no spelling Docker reads hides a container. A manifest is JSON, and JSON may write any character as an escape: dstack hands
     * Docker the text, with its `@sha256:`. The digests were looked for in the manifest as written, found none there, and the row list left the
     * image to that reader: it was in neither, under "all images verified".
     */
    @Test fun aDigestWrittenWithAnEscapeInTheManifestIsListed() = runTest {
        val hidden = "e".repeat(64)
        val manifest = carried("$a  b:\n    image: ghcr.io/example/app@sha256:$hidden\n")
        val escaped = manifest.replace("app@sha256:eee", "app\\u0040sha256:\\u0065ee")
        assertEquals("precondition: another spelling of a file that is read", true, escaped != manifest && ComposeFile.refusal(escaped) == null)
        for (text in listOf(manifest, escaped, manifest.replace("/app@", "\\/app@"))) {
            assertEquals(true, ImageRef("ghcr.io/example/app", hidden) in ProvenanceParsing.imageRefs(text))
            assertEquals("and the check of all images names it", true, verdict(text).let { v -> (v as? ManifestProvenance.AllVerified)?.thirdParty ?: (v as ManifestProvenance.Incomplete).thirdParty }.any { it.digest == hidden })
        }
    }

    /**
     * protects: a file whose shape isn't plainly readable is refused, the same file on both phones. Docker reads a byte order mark as a
     * character. In a manifest it is looked for in the file it carries, as Docker is handed that; beside it, it says nothing of the file.
     */
    @Test fun aByteOrderMarkInsideAManifestIsRefused() {
        val marked = "$a\uFEFF  b:\n    image: $evil\n"
        val escaped = carried(a).replace("services:", "\\ufeffservices:")
        val beside = carried(a).replaceFirst("{", "{\"name\":\"\uFEFFapp\",")
        for (text in listOf(marked, carried(marked), escaped)) assertEquals("a byte order mark inside the text", ComposeFile.refusal(text))
        assertEquals(null, ComposeFile.refusal(beside))
        assertEquals("in front of a manifest", true, ComposeFile.refusal("\uFEFF" + carried(a)) != null)
        assertEquals(emptyList<String>(), ProvenanceParsing.tagPinnedImageRefs(carried(marked)))
    }

    /** What near.ai has published and served, as recorded: all of it is read. */
    @Test fun everyRecordedFileOfNearAisIsRead() {
        val files = File("src/test/resources/fixtures/nearai-trust/compose-files").walk().filter { it.extension == "yaml" }.toList() + File("src/test/resources/fixtures").listFiles()!!.filter { it.name.endsWith("compose.yaml") }
        assertEquals("the recordings are there", true, files.size >= 20)
        assertEquals(emptyList<String>(), files.mapNotNull { f -> ComposeFile.refusal(f.readText())?.let { "${f.name}: $it" } })
        val served = Live20261222.lists.flatMap { it.list } + LiveDsv41.snpAbliterated.list
        val composes = served.mapNotNull { e -> ModelCandidates.tcbInfo(e["info"] as? JsonObject)?.get("app_compose")?.jsonPrimitive?.content }.distinct()
        assertEquals("the manifests its machines serve", true, composes.isNotEmpty())
        assertEquals(emptyList<String>(), composes.mapNotNull(ComposeFile::refusal))
    }

    /**
     * protects: near.ai's published files are read (2026-12-24: its GLM file anchors a service on the service's own key and merges it into the
     * next; the whole file was refused, and the shield went red). Read as YAML reads it: the anchor is no part of the name, and the merging
     * service has the image, unless it names its own.
     */
    @Test fun anAnchorOnAServicesOwnKeyIsReadAsYamlReadsIt() {
        fun file(header: String, own: String = "") = "services:\n  model-proxy-registrar-a: $header\n    image: $good\n    environment:\n      - ID=a\n" +
            "  # the second\n  model-proxy-registrar-b:\n    <<: *glm53-registrar\n$own    environment:\n      - ID=b\n"
        for (header in listOf("&glm53-registrar", "&glm53-registrar # one of two", " &glm53-registrar")) {
            val text = file(header)
            assertEquals(header, null, ComposeFile.refusal(text)); assertEquals(null, ComposeFile.refusal(carried(text)))
            assertEquals(listOf("model-proxy-registrar-a", "model-proxy-registrar-b"), DeployLog.serviceNames(text))
            assertEquals(listOf(digest, digest), ComposeFile.parse(text).services.map { ChatPath.image(it)?.digest })
        }
        val own = file("&glm53-registrar", "    image: $evil\n")
        assertEquals(null, ComposeFile.refusal(own)); assertEquals("its own image over the merge's", listOf(evil), ProvenanceParsing.tagPinnedImageRefs(own))
        for (header in listOf("&glm53-registrar x", "&", "&glm53-registrar &two", "!!map &glm53-registrar", "&glm53-registrar#c")) assertEquals("read: $header", true, ComposeFile.refusal(file(header)) != null)
        assertEquals("a service that merges itself", true, ComposeFile.refusal("services:\n  a: &svc\n    <<: *svc\n    image: $good\n") != null)
        assertEquals("an anchor's name, or one given twice", ComposeFile.refusal("$a  b: &svc\n    image: $evil\n  c: &svc\n    image: $good\n"))
    }

    /** protects: the same, over the two files themselves, as the machines ran them that day: every service, with the image Docker Compose says it runs. */
    @Test fun nearAisFilesOf20261224AreReadAsDockerReadsThem() {
        val dir = "/fixtures/nearai-compose-20261224"
        fun bytes(name: String) = javaClass.getResourceAsStream("$dir/$name")!!.readBytes()
        val images = Json.parseToJsonElement(String(bytes("images.json"))).jsonObject.getValue("images").jsonObject
        assertEquals(2, images.size)
        for ((name, docker) in images) {
            val text = String(java.util.zip.GZIPInputStream(bytes("$name.gz").inputStream()).readBytes())
            assertEquals(name, null, ComposeFile.refusal(text))
            val read = ComposeFile.parse(text).services.associate { it.name to it.image?.text }
            assertEquals(name, docker.jsonObject.mapValues { it.value.jsonPrimitive.content }.toSortedMap(), read.toSortedMap())
        }
    }

    /**
     * protects: the image list names every container behind the chat's model. The file is cut to the asked-for model; a service of another
     * model whose block a kept one merges stays, and a kept service is never cut out as "an anchor".
     */
    @Test fun cuttingToOneModelKeepsWhatAKeptServiceMerges() {
        fun engine(name: String, image: String, model: String) = "  $name\n    image: $image\n    command: python -m sglang.launch_server --served-model-name $model\n"
        val glm = "z-ai/glm-5.3-flash"; val qwen = "Qwen/Qwen3-VL"; val other = "ghcr.io/example/app:other"
        fun cut(text: String) = ProvenanceParsing.tagPinnedImageRefs(PlaintextExposure.scoped(text, glm))
        assertEquals(listOf(evil), cut("services:\n" + engine("glm: &srv", evil, glm) + "  qwen:\n    <<: *srv\n    image: $other\n    command: python -m sglang.launch_server --served-model-name $qwen\n"))
        assertEquals("the merged image is in no list", listOf(evil), cut("services:\n" + engine("qwen: &srv", evil, qwen) + "  proxy:\n    <<: *srv\n    command: serve\n"))
        assertEquals("an anchor behind another in a list", listOf(evil), cut("x-a: &a\n  restart: always\nx-b: &b\n  image: $evil\nservices:\n" + engine("glm:", evil, glm) + engine("qwen:", other, qwen) + "    <<: [*a, *b]\n  proxy:\n    <<: [*a, *b]\n"))
        assertEquals("another model's own server goes", listOf(evil), cut("services:\n" + engine("glm: &one", evil, glm) + engine("qwen: &two", other, qwen)))
    }

    /** protects: a merge brings only the keys a service doesn't have, as in YAML: a merged address or command is not a service's that has its own. */
    @Test fun aMergeBringsOnlyTheKeysAServiceLacks() {
        val text = "x-e: &e\n  image: $evil\n  environment:\n    - A=merged\n  command: merged\n  privileged: true\nservices:\n  s:\n    <<: *e\n    environment:\n      - A=own\n"
        val read = ComposeFile.parse(text).services.single()
        assertEquals(listOf("own", "merged", true), listOf(read.environment["A"]?.text, read.commandLine, read.isPrivileged))
    }

    /** protects: a comment is no end of a block, wherever it stands: a merged block was cut at a comment at the start of a line, and what stood behind it was lost. */
    @Test fun aCommentDoesNotCutAMergedBlockShort() {
        val text = "x-e: &e\n  image: $good\n# a note\n  environment:\n    - VLLM_BASE_URL=http://engine:8000\nservices:\n  s:\n    <<: *e\n"
        assertEquals(null, ComposeFile.refusal(text))
        assertEquals(ChatPath.Backends.Urls(listOf("http://engine:8000")), ChatPath.backends(ComposeFile.parse(text).service("s")!!))
    }

    /** protects: a file teemoon can't read is "couldn't check" (orange), never a failed check (red), and a real failure beside it stays one (2026-12-24). */
    @Test fun aFileThatIsntReadIsCouldntCheckAndHidesNoFailure() {
        val ref = ImageRef("nearaidev/app", digest)
        fun failure(r: ImageProvenance.Reason) = ProvenanceFailure(ref, ImageProvenance.Unverified(r))
        val unread = ProvenanceFailure(ImageRef("compose file", ""), ImageProvenance.Unverified(ImageProvenance.Reason.ComposeFileUnread("a tab")))
        val outage = failure(ImageProvenance.Reason.FetchTransient("timeout"))
        fun result(vararg f: ProvenanceFailure) = ManifestProvenance.Incomplete(listOf(ref), f.toList(), emptyList())
        fun shown(p: ManifestProvenance) = AttestationSummary(attestation = AttestationRecord.preview, state = AttestationState.OK, timedOut = false, provider = null, lastRequestUsedE2EE = true, lastE2EEFailReason = null,
            verifiedResponseCount = 0, mismatchedResponseCount = 0, gatewayTrustResponseCount = 0, attestationFetchFailed = false, imageProvenance = p)
        for (p in listOf(result(unread), result(unread, outage))) {
            assertEquals(StepState.UNCHECKED, shown(p).provenanceState); assertEquals(PROVENANCE_UNREAD_STEP, shown(p).provenanceDetail)
            assertEquals("not red", true, shown(p).runResult != SectionResult.FAILED && shown(p).headerSeverity != AttestationSummary.HeaderSeverity.FAILED)
            assertEquals("and passes nothing", false, p.isFullyVerified || shown(p).everyCheckPassed)
            val claim = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, modelName = "m", e2eeKeyBound = true, provenanceState = shown(p).provenanceState, provenanceDetail = shown(p).provenanceDetail)).everydayClaims.first { it.id == "identity" }
            assertEquals("never blames github", PROVENANCE_UNREAD_STEP, claim.title)
        }
        for (real in listOf(ImageProvenance.Reason.FetchFailed("404"), ImageProvenance.Reason.SignatureInvalid, ImageProvenance.Reason.CertificateChainInvalid("x"), ImageProvenance.Reason.IdentityNotTrusted("x"),
            ImageProvenance.Reason.IdentityNotThisBuild("x"), ImageProvenance.Reason.DigestMismatch("a", "b"), ImageProvenance.Reason.MalformedBundle("x"))) {
            val p = result(unread, failure(real))
            assertEquals("$real was made softer", StepState.STUCK to SectionResult.FAILED, shown(p).provenanceState to shown(p).runResult)
        }
        assertEquals(StepState.STUCK, shown(result()).provenanceState)
        assertEquals(ImageEntry.Kind.UNREAD_FILE to ImageEntry.Kind.UNVERIFIED, EnclaveGrouping.unverifiedEntry(unread).kind to EnclaveGrouping.unverifiedEntry(outage).kind)
    }
}
