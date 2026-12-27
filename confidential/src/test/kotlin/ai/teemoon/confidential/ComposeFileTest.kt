// written beside iOS's teemoonTests/ComposeLibraryTests.swift (1.2.2)
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * protects: every reader of a Compose file asks one parsed file (2026-12-24). The wrong answers of the readers before it, found on
 * near.ai's recorded files, and the cases both apps hold their reader to (`fixtures/compose/cases.json`, byte for byte the iPhone's).
 */
class ComposeFileTest {
    /** Each case is read as Docker Compose reads it, or refused in the words both apps have. */
    @Test fun theSharedCasesAreReadAsWritten() {
        val cases = Json.parseToJsonElement(javaClass.getResource("/fixtures/compose/cases.json")!!.readText()).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
        assertEquals(126, cases.size)
        val wrong = cases.mapNotNull { one ->
            val want = one.getValue("teemoon").jsonObject
            val said = Json.parseToJsonElement(composeAnswer(one.getValue("compose").jsonPrimitive.content)).jsonObject
            // the two libraries don't stop at the same place
            val isRight = if (want["refused"] == JsonPrimitive("a file the library doesn't read")) "refused" in said else said == want
            if (isRight) null else "${one["name"]}: $said, not $want"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** What stands around the file: dstack's manifest is strict JSON or not read, by one rule on both apps. An image only a start script names is in the list. */
    @Test fun theSharedManifestsAreOpenedAlike() {
        val manifests = Json.parseToJsonElement(javaClass.getResource("/fixtures/compose/cases.json")!!.readText()).jsonObject.getValue("manifests").jsonArray.map { it.jsonObject }
        assertEquals(35, manifests.size)
        val wrong = manifests.mapNotNull { one ->
            val text = one.getValue("manifest").jsonPrimitive.content
            val said = JsonObject(mapOf("refused" to JsonPrimitive(ComposeFile.refusal(text)), "images" to JsonArray(ProvenanceParsing.imageRefs(text).map { JsonPrimitive(it.image) }),
                "scriptOnly" to JsonArray(ProvenanceParsing.imageRefs(text).filter { it.isScriptOnly }.map { JsonPrimitive(it.image) }), "startScript" to JsonPrimitive(StartScript.runsIn(text))))
            if (said == one.getValue("want")) null else "${one["name"]}: $said, not ${one["want"]}"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /**
     * What the app answers from a file: where a chat goes, who can see it, what an engine is set to. From the security review of 2026-12-24: a
     * value that isn't known, and a service that only looks like another, never turns an answer to the good side.
     */
    @Test fun theSharedQuestionsAreAnsweredAlike() {
        val questions = Json.parseToJsonElement(javaClass.getResource("/fixtures/compose/cases.json")!!.readText()).jsonObject.getValue("questions").jsonArray.map { it.jsonObject }
        assertEquals(194, questions.size)
        val source = DeployLog.Source("c", "prod/a.yaml", digest)
        fun list(all: List<String>) = JsonArray(all.map(::JsonPrimitive))
        fun answers(all: List<Pair<String, String?>>) = JsonObject(all.associate { it.first to JsonPrimitive(it.second) })
        val wrong = questions.mapNotNull { one ->
            val compose = one.getValue("compose").jsonPrimitive.content; val want = one.getValue("want").jsonObject
            val file = ComposeFile.of(compose) ?: return@mapNotNull "${one["name"]}: not read"
            val model = one["model"]?.jsonPrimitive?.content; val cut = PlaintextExposure.scoped(compose, model)
            val said = want.keys.associateWith { asked ->
                when (asked) {
                    "path" -> {
                        val rows = file.services.map { RunningService(it.name, source.file, source.fileSha256, source.commit, null, null) }
                        (ChatPath.resolve(one.getValue("host").jsonPrimitive.content, rows) { compose } as? ChatPath.Result.Path)?.hops?.map { it.service }?.let(::list) ?: JsonPrimitive("ambiguous")
                    }
                    "engine" -> answers(MeasuredConfig.engineConfig(cut, model)?.lines.orEmpty().map { it.id to if (it.state == MeasuredConfig.Line.State.HOLDS) "holds" else "attention" })
                    "cut" -> list(DeployLog.serviceNames(cut))
                    "capabilities" -> answers(PlaintextExposure.capabilities(file).map { it.key to it.value.rawValue })
                    "sees" -> answers(PlaintextExposure.analyze(compose).touchers.map { it.image to it.role.rawValue })
                    "sees all after the cut" -> JsonPrimitive(PlaintextExposure.analyze(cut, null, isCut = cut != compose).isWhole)
                    "sees all" -> JsonPrimitive(PlaintextExposure.analyze(compose).isWhole)
                    "base" -> answers(file.services.map { it.name to ProvenanceParsing.baseImage(it)?.image })
                    "runs" -> answers(file.services.map { it.name to ChatPath.image(it)?.image })
                    "proven" -> list(ProvenanceParsing.imageRefs(compose).map { it.image })
                    "tag-pinned" -> list(ProvenanceParsing.tagPinnedImageRefs(compose))
                    else -> JsonPrimitive("nobody asks $asked")
                }
            }
            if (JsonObject(said) == want) null else "${one["name"]}: $said, not $want"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    private val digest = "a".repeat(64)
    private val glm = "z-ai/glm-5.3-flash"
    private val repo = "graphistry/GLM-5.3-Flash-W4AFP8"

    /** The shared node named the weights by the revision of a download job further down the file: a hash of another repository. */
    @Test fun theWeightsRevisionIsTheEnginesOwnNotADownloadJobs() {
        val snapshot = "99f1fa70408c52b007d4fd69e02e5a522422e755"
        val file = """
            services:
              engine:
                image: docker.io/nearaidev/sglang@sha256:$digest
                command: sglang serve --model-path /root/.cache/huggingface/hub/models--graphistry--GLM-5.3-Flash-W4AFP8/snapshots/$snapshot --served-model-name $glm
              model-downloader:
                image: ghcr.io/astral-sh/uv@sha256:$digest
                command: uvx hf download zai-org/GLM-5.3-Flash --revision 84c6a6aa9497188e15a635ba793b0f95a79b1033
        """.trimIndent()
        val artifact = ModelArtifact.parse(file, glm)
        assertEquals(repo to snapshot, artifact?.modelPath to artifact?.revision)
    }

    /** A model server whose block has a comment or an empty line in it stayed in the file cut to another vendor's model. */
    @Test fun anotherVendorsEngineLeavesWithItsComments() {
        for (gap in listOf("", "    # decodes audio\n", "\n")) {
            val file = "services:\n  glm:\n    image: docker.io/nearaidev/sglang@sha256:$digest\n    command: sglang serve --model-path $repo --served-model-name $glm\n" +
                "  whisper:\n    image: vllm-with-audio\n$gap    build:\n      dockerfile_inline: |\n        FROM vllm/vllm-openai@sha256:${"b".repeat(64)}\n" +
                "    command: vllm serve openai/whisper-large-v3 --served-model-name openai/whisper-large-v3\n  proxy:\n    image: nearaidev/vllm-proxy-rs@sha256:${"c".repeat(64)}\n"
            val cut = PlaintextExposure.scoped(file, glm)
            assertEquals(listOf("glm", "proxy"), DeployLog.serviceNames(cut))
            assertEquals(listOf("docker.io/nearaidev/sglang", "nearaidev/vllm-proxy-rs"), ProvenanceParsing.imageRefs(cut).map { it.image })
            assertEquals(emptyList<String>(), ProvenanceParsing.tagPinnedImageRefs(cut))
        }
    }

    /**
     * The engine behind a proxy that names it in the mapping form of `environment:` had no "runs the model" tag, under a caption that says
     * untagged images only handle encrypted data.
     */
    @Test fun theEngineAProxyNamesInAMappingIsTagged() {
        for (environment in listOf("      OHTTP_ENABLED: \"true\"\n      VLLM_BASE_URL: http://router:8000\n", "      - OHTTP_ENABLED=true\n      - VLLM_BASE_URL=http://router:8000\n")) {
            val file = "services:\n  proxy:\n    image: nearaidev/vllm-proxy-rs@sha256:$digest\n    environment:\n$environment" +
                "  router:\n    image: docker.io/nearaidev/vllm@sha256:$digest\n    command: [$repo, --port, \"8000\"]\n"
            assertEquals(listOf(PlaintextExposure.Toucher("vllm-proxy-rs", PlaintextExposure.Role.E2EE_TERMINATOR), PlaintextExposure.Toucher("vllm", PlaintextExposure.Role.MODEL_SERVER)),
                PlaintextExposure.analyze(file).touchers)
        }
    }

    /** protects: a manifest's JSON is opened by one rule on both apps: strict, or not at all. */
    @Test fun aManifestIsStrictJsonOrNotRead() {
        val compose = "\"services:\\n  a:\\n    image: x/y:v1\\n\""
        fun refusal(before: String = "", after: String = "", text: String = compose) = ComposeFile.refusal("{$before\"docker_compose_file\": $text$after}")
        for (good in listOf("", "\"a\": 0, ", "\"\uFEFF\": 0, ", "\"a\": -0.5e+3, ", "\"a\": 0.0e-99999, ", "\"a\": \"b:c\\\"}\", ", "\"a\": 123456789012345678901234567890, ", "\"a\": \"\\ud83d\\ude00\", ", "\"a\": \"\\u0000\", ", " \t\r\n", "\"a\": [[], {}, null, true, false], "))
            assertEquals(good, null, refusal(good))
        for (bad in listOf("\"a\": NaN, ", "\"a\": Infinity, ", "\"a\": 01, ", "\"a\": +1, ", "\"a\": .5, ", "\"a\": 1., ", "\"a\": 1e99999, ", "\"a\": 1e-99999, ", "\"a\": -0.01e-99999, ", "\"a\": -1e99999, ", "\"a\": x, ", "\"a\": [{\"b\": 1, \"\\u0062\": 2}], ", "\"a\": [1,], ", "\"a\": \"\u0000\", ", "\"a\": True, ", "a: 1, ", "'a': 1, ", "\"a\": \"b\tc\", ",
            "\"a\": \"\\ud800\", ", "\"a\": \"\\ude00\", ", "\"a\": \"\\ud800x\", ", "\"a\": \"\uD800\", ", "\"a\": \"\\x41\", ", "/* a */ ", "\u00A0", "\"a\": ${"[".repeat(3000)}${"]".repeat(3000)}, "))
            assertTrue(bad.take(20), refusal(bad) != null)
        for (after in listOf(",", " x", "\u0000")) assertTrue(after, refusal(after = after) != null)
        assertTrue(ComposeFile.refusal("{\"docker_compose_file\": $compose} x") != null); assertTrue(ComposeFile.refusal("{\"docker_compose_file\": $compose") != null)
        assertEquals("a refused manifest names nothing", null, MeasuredConfig.allowedEnvs("{\"allowed_envs\": [\"A\"], \"docker_compose_file\": $compose,}"))
        assertEquals("a name with an escape", null, ComposeFile.refusal("{\"docker_compose_\\u0066ile\": $compose}"))
    }

    /** protects: a chat's path is the one Docker gives the proxy: a quote inside the value is part of the address there, and no program answers to that. */
    @Test fun aQuoteInsideAnAddressIsPartOfIt() {
        fun urls(line: String) = ChatPath.backends(ComposeFile.parse("services:\n  p:\n    image: x/y:1\n    environment:\n      - $line\n").services.single())
        assertEquals(ChatPath.Backends.Urls(listOf("http://e:1")), urls("\"VLLM_BASE_URL=http://e:1\""))
        assertEquals(ChatPath.Backends.Urls(listOf("\"http://e:1\"")), urls("VLLM_BASE_URL=\"http://e:1\""))
        assertEquals(null, ChatPath.serviceName("\"http://e:1\""))
    }

    /** A file cut to one model is written out from the tree, and reads as the services that were kept did: every text, every kind of value. */
    @Test fun aFileThatIsWrittenOutReadsTheSame() {
        val texts = Json.parseToJsonElement(javaClass.getResource("/fixtures/compose/cases.json")!!.readText()).jsonObject.getValue("cases").jsonArray
            .map { it.jsonObject.getValue("compose").jsonPrimitive.content } + ComposeHiddenServiceTest().dockerReads.values +
            File("src/test/resources/fixtures/nearai-trust/compose-files").walk().filter { it.extension == "yaml" }.map { it.readText() } +
            "services:\n  a:\n    image: a/b\n    labels: [\"a=\\\"\\\\ \\n\\r\\t\\x7f\\x85\\u2028\\ufeff\\U0001F600 # : &a *b\", b, \"c=\"]\n    environment: {A: null, B: 1, C: true, D: 0x10, \"e: \": \"\"}\n"
        val read = texts.filter { ComposeFile.refusal(it) == null }
        assertTrue("${read.size}", read.size > 60)
        for (text in read) assertEquals(composeAnswer(text), composeAnswer(ComposeFile.of(text)!!.text { true }))
    }

    /**
     * The trial, on purpose only: reads the lines of the file COMPOSE_TRIAL_IN names, as `corpus.py` writes them, and writes the reader's
     * answers to COMPOSE_TRIAL_OUT for `compare.py` (both in tools/compose-trial of teemoon-ios, with the judge and the rules).
     */
    @Test fun answersForTheTrial() {
        val from: String? = System.getenv("COMPOSE_TRIAL_IN"); val to: String? = System.getenv("COMPOSE_TRIAL_OUT")
        assumeTrue(from != null && to != null)
        if (from == null || to == null) return
        File(to).printWriter().use { out ->
            File(from).forEachLine { line ->
                val asked = Json.parseToJsonElement(line).jsonObject
                val bytes = Base64.getDecoder().decode(asked.getValue("b64").jsonPrimitive.content)
                val began = System.nanoTime()
                val text = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
                val answer = if (text == null) "{\"refused\":\"not UTF-8\"}" else composeAnswer(text)
                out.println("{\"id\":${asked["id"]},\"ms\":${(System.nanoTime() - began) / 1_000_000},\"r\":$answer}")
            }
        }
    }
}
