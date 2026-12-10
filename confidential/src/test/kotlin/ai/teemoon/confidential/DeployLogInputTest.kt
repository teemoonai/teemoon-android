package ai.teemoon.confidential

// 1.1.1 audit B15: an action log's `commit` and `file` go into the compose-file URL
// (raw.githubusercontent.com/<repo>/<commit>/<file>), so they are checked before they get there — commit is 40 lowercase
// hex, file a relative path with no `..`, no leading `/`, no scheme, no `?`/`#`/`%`/backslash. A value that fails is never
// put in a URL: the fetch ends as a failed one does, and the pair reads Inconclusive — the "no verdict" the code already
// gives a log whose file it could not check. The real logs (every vendored fixture) still fetch and bind.

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeployLogInputTest {
    private fun resource(name: String) = Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$name")!!.readText()).jsonObject
    private val actions = resource("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        .getValue("compose_manager_attestation").jsonObject.getValue("actions").jsonArray

    private val goodCommit = "f".repeat(40)
    private val goodFile = "prod/GLM-5.3-Flash-SGL-TP2x4-W4AFP8.yaml"

    private val hostileCommits = listOf(
        "../../evil", "F".repeat(40), "f".repeat(39), "f".repeat(41), "main", "", "g".repeat(40), "f".repeat(39) + "/",
        "f".repeat(20) + "?" + "f".repeat(19),
    )
    private val hostileFiles = listOf(
        "../x.yaml", "prod/../../x.yaml", "prod/..", "/etc/passwd", "https://evil.example/x.yaml", "file:x.yaml",
        "prod/a.yaml?raw=1", "prod/a.yaml#frag", "%2e%2e/x.yaml", "prod\\a.yaml", "",
    )

    private fun up(commit: String, file: String, services: List<String>? = null) = JsonObject(buildMap {
        put("action", JsonPrimitive("compose_up")); put("commit", JsonPrimitive(commit)); put("file", JsonPrimitive(file))
        put("file_sha256", JsonPrimitive("e".repeat(64))); put("timestamp", JsonPrimitive("2099-01-01T00:00:00Z"))
        services?.let { put("services", JsonArray(it.map(::JsonPrimitive))) }
    })

    private fun hostile(): List<Pair<String, String>> = hostileCommits.map { it to goodFile } + hostileFiles.map { goodCommit to it }

    /** A hostile up in the live log: its pair is fetched through the service, never reaches a URL, and reads Inconclusive. */
    @Test fun aHostileCommitOrFileGetsNoVerdict() = runTest {
        for ((commit, file) in hostile()) {
            val log = JsonArray(actions + up(commit, file, listOf("evil-svc")))
            val rows = DeployLog.runningServices(log) { null }
            val asked = ArrayList<String>()
            val svc = ProvenanceService(http = { url, _ -> asked += url; ProvenanceResponse(200, emptyMap(), "x".toByteArray()) })
            val tag = "commit=$commit file=$file"
            assertTrue("$tag: not a pair to check", (commit to file) in ComposeFiles.toFetch(rows))
            val got = svc.fetchComposeFile(commit, file)
            assertEquals("$tag: put in a URL", emptyList<String>(), asked)
            val check = ComposeFiles.pairs(rows, mapOf((commit to file) to got)).single { it.key == commit to file }.check
            assertEquals(tag, ComposeFileCheck.Inconclusive, check)
        }
    }

    @Test fun aHostileCommitOrFileIsNeverPutInAUrl() = runTest {
        val asked = ArrayList<String>()
        val svc = ProvenanceService(http = { url, _ -> asked += url; ProvenanceResponse(200, emptyMap(), "services:\n  a:\n".toByteArray()) })
        for ((commit, file) in hostile()) {
            assertEquals("commit=$commit file=$file", ComposeFileFetch.Failed, svc.fetchComposeFile(commit, file))
            assertEquals("commit=$commit file=$file", null, svc.fetchComposeBody(DeployLog.Source(commit, file, "")))
        }
        assertEquals("nothing asked", emptyList<String>(), asked)
    }

    /** Every commit and file in every vendored log passes: each is fetched, at the URL it always was. */
    @Test fun everyRealLogEntryStillPasses() = runTest {
        val dir = java.io.File(javaClass.getResource("/fixtures/nearai-trust/expected.json")!!.toURI()).parentFile!!
        val text = dir.listFiles { f -> f.extension == "json" }!!.joinToString("\n") { it.readText() }
        val commits = Regex(""""commit"\s*:\s*"([^"]*)"""").findAll(text).map { it.groupValues[1] }.toSet()
        val files = Regex(""""file"\s*:\s*"([^"]*)"""").findAll(text).map { it.groupValues[1] }.toSet()
        assertTrue(commits.size > 100 && files.size > 10)
        val asked = ArrayList<String>()
        val svc = ProvenanceService(http = { url, _ -> asked += url; ProvenanceResponse(200, emptyMap(), "services:\n  a:\n".toByteArray()) })
        for ((commit, file) in commits.map { it to goodFile } + files.map { goodCommit to it }) {
            assertTrue("commit=$commit file=$file", svc.fetchComposeFile(commit, file) is ComposeFileFetch.Digest)
            assertEquals("https://raw.githubusercontent.com/nearai/cvm-compose-files/$commit/$file", asked.last())
        }
    }


    /** The model layer's manifest: the same commit and path rule before its raw URL; refused is a failed fetch, never a mismatch. */
    @Test fun theModelLayerFetchTakesOnlyAPlainCommitAndPath() = runTest {
        val asked = ArrayList<String>()
        val svc = ProvenanceService(http = { url, _ -> asked += url; ProvenanceResponse(200, emptyMap(), "x".toByteArray()) })
        for ((commit, file) in hostile()) assertEquals("commit=$commit file=$file", ModelLayerFetch.FetchFailed, svc.fetchModelLayerManifest(file, commit, "0".repeat(64)))
        assertEquals("nothing asked", emptyList<String>(), asked)
    }

    /** The enclave card's yaml link and the in-enclave engine's patch link (github.com/…/blob/<commit>/<path>): the same rule. */
    @Test fun theEnclaveLinksTakeOnlyAPlainCommitAndPath() {
        val real = AttestationRecord.preview.copy(gpuNodeComposeManifest = null)
        fun grouping(att: AttestationRecord) = EnclaveGrouping(att, null, engineManifest, ModelLayerVerification.VERIFIED,
            AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList(), os = emptyList())))
        val good = grouping(real)
        assertEquals("https://github.com/nearai/cvm-compose-files/blob/${real.modelComposeCommit}/${real.modelComposePath}", good.modelComposeYamlLink()?.url)
        assertTrue(good.localEngineEntry()!!.links.any { "/blob/" in it.url })
        for ((commit, file) in hostile()) {
            val g = grouping(real.copy(modelComposeCommit = commit, modelComposePath = file))
            assertEquals("commit=$commit file=$file", null, g.modelComposeYamlLink())
            val engine = g.localEngineEntry()
            assertTrue("commit=$commit file=$file: the engine row went", engine != null)
            assertTrue("commit=$commit file=$file", engine!!.links.none { "/blob/" in it.url })
        }
    }

    /** An in-enclave engine build, as near.ai's model layer writes one (EnclaveGroupingTest's shape, trimmed). */
    private val engineManifest = """
services:
  model-sg:
    image: glm51-sgl-awq-tp4-patched:local
    build:
      dockerfile_inline: |
        FROM lmsysorg/sglang@sha256:${"aa".repeat(32)}
        RUN echo patch
    command: python -m sglang.launch_server --model-path QuantTrio/GLM-5.1-AWQ --log-requests-level 0
""".trimIndent()
}
