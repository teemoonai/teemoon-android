// ports: tools/test_self_verify_script.py (iOS v1.3.2; iOS) — the harness itself is in tools/, ahead of iOS since 2026-12-23 (iOS port pending (1.2.2)); this case
//        puts it in the JVM gate, so the script is RUN on every `./gradlew test`, not only read.
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The self-verify script, RUN — not read. Its string assertions (SelfVerifyScriptTest) had nothing to say when near.ai's
 * gateway began requiring authentication and every run cried wolf (iOS, 2026-08-22), nor when a keyless run printed
 * "everything checked out" over a gateway it never checked (c9498d5). The harness executes the rendered script against
 * fixture responses, offline, and asserts the tallies; and as a process of its own against a local server with near.ai's recorded answers. Needs a python3 on the PATH; skips — never fails — without one.
 */
class SelfVerifyScriptRunTest {
    @Test fun theRenderedScriptPassesTheBehaviourHarness() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "tools/test_self_verify_script.py").isFile }
        assumeTrue("tools/test_self_verify_script.py not found above ${File("").absolutePath}", root != null)
        val python = runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue("no python3 on the PATH", python)
        val proc = ProcessBuilder("python3", "tools/test_self_verify_script.py").directory(root).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        assumeTrue("the harness timed out", proc.waitFor(120, TimeUnit.SECONDS))
        assertEquals("the harness failed:\n$out", 0, proc.exitValue())
        assertFalse("a case was skipped:\n$out", "skipped=" in out)
    }

    /** The python a user's paste writes to disk, taken from the app's own text, answering [program] with [cases] on stdin. */
    private fun ask(cases: Map<String, String>, program: String, more: String = ""): JsonObject {
        assumeTrue("no python3 on the PATH", runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val paste = AttestationSummary(attestation = AttestationRecord.preview, state = AttestationState.OK, timedOut = false, provider = Provider.nearAI, lastRequestUsedE2EE = null,
            lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0, attestationFetchFailed = false).selfVerifyScript!!
        val dir = Files.createTempDirectory("selfverify").toFile()
        try {
            val script = File(dir, "teemoon_verify.py").apply { writeText(paste.substringAfter("<<'TEEMOON_VERIFY'\n").substringBeforeLast("\nTEEMOON_VERIFY\n")) }
            val input = File(dir, "cases.json").apply { writeText(JsonObject(cases.mapValues { JsonPrimitive(it.value) }).toString()) }
            val head = "import json, runpy, sys\nns = runpy.run_path(sys.argv[1], run_name='read')\n" +
                "def images(t):\n    try:\n        return sorted(ns['compose_images'](t))\n    except ValueError as e:\n        return str(e)\n"
            val proc = ProcessBuilder("python3", "-I", "-c", "$head$more\nprint(json.dumps({n: $program for n, t in json.load(open(sys.argv[2], encoding='utf-8')).items()}))",
                script.path, input.path).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            assertEquals(out, 0, proc.waitFor())
            return Json.parseToJsonElement(out).jsonObject
        } finally { dir.deleteRecursively() }
    }
    private fun inManifest(compose: String) = JsonObject(mapOf("runner" to JsonPrimitive("docker-compose"), "docker_compose_file" to JsonPrimitive(compose))).toString()

    /**
     * protects: the script's image list never misses a container without saying so. Every file that hid one from teemoon's own readers
     * ([ComposeHiddenServiceTest]) is refused by the script, or has that container's image in its list.
     */
    @Test fun noFileHidesAnImageFromTheScript() {
        val files = ComposeHiddenServiceTest()
        val alias = "x-k: &k image\nservices:\n  a:\n    image: nearaidev/app\n  b:\n"   // Docker Compose v5.8.1 starts these too (2026-12-23)
        val hides = (files.sdkCases() + files.teemoons + files.dockerStarts).filterValues { "ghcr.io/example/app" in it } + mapOf(
            "an alias for the image key" to "$alias    *k : ghcr.io/example/app:evil\n",
            "the same in braces" to alias.replace("  b:\n", "  b: {*k : \"ghcr.io/example/app:evil\"}\n"),
            "a variable without a default" to "$alias    image: \${X-ghcr.io/example/app:evil}\n",
            // a list of one mapping, which Docker merges into the service (the last look of 2026-12-23)
            "a merge written as a pair in brackets" to "$alias    <<: [image: ghcr.io/example/app:evil]\n",
            "the same, its key quoted" to "$alias    <<: [\"image\":ghcr.io/example/app:evil]\n")
        assertTrue("${hides.size}", hides.size >= 50)
        val all = hides + hides.map { (n, c) -> "$n (in the manifest)" to inManifest(c) }
        // built from a Dockerfile, with a name or without: the file's own FROM line is no list, so the row or the refusal must be there
        val missed = ask(all, "images(t)").filterValues { it is JsonArray && it.none { i -> "example/app" in i.jsonPrimitive.content } }
        assertEquals("read, with a container missing", emptySet<String>(), missed.keys)
        for (bad in listOf("[]", "{\"runner\":\"bash\",\"docker_compose_file\":\"services:\\n  a:\\n    image: b\"}", "{\"docker_compose_file\":1}", "{\"services\":{}}", "{", "", "services:\n"))
            assertTrue(bad, ask(mapOf("x" to bad), "images(t)")["x"] is JsonPrimitive)
    }

    /** ...and near.ai's recorded files, and what Docker reads the same way, are read: a refusal that fires every day would say nothing. */
    @Test fun theScriptReadsNearAisRecordedFiles() {
        val fixtures = File("src/test/resources/fixtures")
        val files = (File(fixtures, "nearai-trust/compose-files").walk().filter { it.extension == "yaml" } + fixtures.listFiles()!!.filter { it.name.endsWith("compose.yaml") }).associate { it.path to it.readText() }
        val served = (Live20261222.lists.flatMap { it.list + it.gateway } + LiveDsv41.snpAbliterated.list)
            .mapNotNull { ModelCandidates.tcbInfo(it["info"] as? JsonObject)?.get("app_compose")?.jsonPrimitive?.content }.distinct().associateBy { "manifest ${AttestationRecord.sha256Hex(it).take(8)}" }
        assertTrue("${files.size} ${served.size}", files.size >= 20 && served.size >= 5)
        val all = files + served + ComposeHiddenServiceTest().dockerReads
        val read = ask(all, "images(t)")
        assertEquals(emptyMap<String, Any>(), read.filterValues { it !is JsonArray })
        // every image the app lists is one the script lists
        for ((name, text) in all) {
            val images = read.getValue(name).jsonArray.map { it.jsonPrimitive.content }
            assertEquals(name, emptyList<ImageRef>(), ProvenanceParsing.imageRefs(text).filter { ref -> images.none { it.endsWith("@sha256:${ref.digest}") && it.substringBefore('@').let { i -> i == ref.image || i.startsWith("${ref.image}:") } } })
        }
        // and the script finds a start script where the app does
        val scripts = ask(served + ("two" to "{\"pre_launch_script\":\"a\",\"init_script\":[\"\",\"b\"]}") + ("blank" to "{\"pre_launch_script\":\" \\n\",\"init_script\":[]}"), "ns['start_scripts'](t)")
        assertEquals(served.mapValues { StartScript.runsIn(it.value) }, scripts.filterKeys { it in served }.mapValues { it.value.jsonArray.isNotEmpty() })
        assertTrue(served.values.any(StartScript::runsIn))
        val two = scripts.getValue("two").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.content } }
        assertEquals(listOf(listOf("pre_launch_script", AttestationRecord.sha256Hex("a")), listOf("init_script", AttestationRecord.sha256Hex("b"))), two)
        assertEquals(0, scripts.getValue("blank").jsonArray.size)
    }

    /** One run of the script's checks against a gateway whose measured manifest is c["manifest"], GitHub and Docker Hub answering from a table. */
    private val say = """
import base64, contextlib, email.message, hashlib, io, urllib.error, urllib.request
def say(t):
    c, asked = json.loads(t), []
    n = runpy.run_path(sys.argv[1], run_name='read')
    n['SESSION'].update({k: None for k in n['SESSION'] if k not in ('captured_at', 'model')}, gateway_base='https://gateway.example/v1')
    class Reply(io.BytesIO):
        status, headers = 200, {}
    def urlopen(req, timeout=None):
        url = req.full_url
        if url.startswith('https://gateway.example/'):
            m = c['manifest']
            return Reply(json.dumps({'nonce': url.split('nonce=')[1][:64], 'info': {'app_compose': m, 'compose_hash': hashlib.sha256(m.encode()).hexdigest()}}).encode())
        asked.append(req.get_method() + ' ' + url)
        status, headers, body = c['answers'].get(asked[-1], c['otherwise'])
        said = email.message.Message()
        for k, v in headers.items():
            said[k] = v
        if status != 200:
            raise urllib.error.HTTPError(url, status, 'no', said, None)
        r = Reply(base64.b64decode(body))
        r.headers = said
        return r
    urllib.request.urlopen, out = urlopen, io.StringIO()
    with contextlib.redirect_stdout(out):
        n['main']()
    return [out.getvalue(), sorted(set(asked))]
"""
    private class Answer(val status: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) {
        fun json() = JsonArray(listOf(JsonPrimitive(status), JsonObject(headers.mapValues { JsonPrimitive(it.value) }), JsonPrimitive(java.util.Base64.getEncoder().encodeToString(body))))
    }

    /**
     * protects: the script and the app say the same of an image. Each manifest near.ai's machines were recorded with on 2026-12-22, and the
     * day's two recorded recipes, go to both with the same answers from GitHub and Docker Hub: the same images, the same three outcomes, the
     * same addresses asked. GitHub's answers are the recorded ones for the launcher (its index's too) and the collector; GitHub's answers of that
     * day for the other images were not recorded, so for those the two are held to the same 404, or the same silence.
     */
    @Test fun theScriptSaysOfEveryRecordedImageWhatTheAppDoes() {
        fun res(n: String) = javaClass.getResource("/fixtures/$n")!!.readBytes()
        val child = "079a14b41deb11e0e27f9b69648e8b3d89bd6fb9ccf6071643b8f447fa415085"; val index = "91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"
        val github = "GET https://api.github.com/repos/nearai/compose-manager/attestations/sha256:"; val hub = "https://registry-1.docker.io/v2/nearaidev/compose-manager-launcher"
        val token = "GET https://auth.docker.io/token?service=registry.docker.io&scope=repository:nearaidev/compose-manager-launcher:pull"
        val answers = mapOf("$github$index" to Answer(200, res("nearai-trust/launcher-index-attestation-91fdff3c.json")),
            "${github}69055bd12da3d2f065768a8551e73750f095662212beb4190f3c16859cd7dd9b" to Answer(200, res("github_attestation_compose-manager-launcher.json")),
            "${github}ac9b349081fc86413c2e25b44558daa14e8b33669f9e50fc0fec92dc77ce768a" to Answer(200, res("github_attestation_compose-manager-otelcol.json")),
            token to Answer(200, "{\"token\":\"visitor\"}".toByteArray()), "GET $hub/tags/list" to Answer(200, "{\"tags\":[\"prod\",\"v1\",\"v2\"]}".toByteArray()),
            "HEAD $hub/manifests/v1" to Answer(200, headers = mapOf("docker-content-digest" to "sha256:$index")), "GET $hub/manifests/sha256:$index" to Answer(200, res("nearai-trust/launcher-index-91fdff3c.json")))
        val none = Answer(404)
        val worlds = mapOf("404 for the rest" to (answers to none), "silence for the rest" to (answers to Answer(503)), "no attestation for the index" to (answers - "$github$index" to none),
            "GitHub silent on the index" to (answers + ("$github$index" to Answer(429)) to none), "Docker Hub down" to (answers + (token to Answer(503)) to none),
            "no index lists it" to (answers - "HEAD $hub/manifests/v1" to none), "no requests left" to (emptyMap<String, Answer>() to Answer(404, headers = mapOf("x-ratelimit-remaining" to "0"))))
        val manifests = (Live20261222.lists.flatMap { it.list + it.gateway }.mapNotNull { ModelCandidates.tcbInfo(it["info"] as? JsonObject)?.get("app_compose")?.jsonPrimitive?.content } +
            listOf("e1a3d558", "e6cdbfaa").map { java.util.zip.GZIPInputStream(res("nearai-live-20261222/recipe-$it.yaml.gz").inputStream()).readBytes().decodeToString() }).distinct()
        assertTrue("${manifests.size}", manifests.size >= 7 && manifests.count { child in it } >= 2)
        val cases = worlds.flatMap { (w, a) -> manifests.map { "$w ${AttestationRecord.sha256Hex(it).take(8)}" to Triple(it, a.first, a.second) } }.toMap()
        val said = ask(cases.mapValues { (_, c) -> JsonObject(mapOf("manifest" to JsonPrimitive(c.first), "answers" to JsonObject(c.second.mapValues { it.value.json() }), "otherwise" to c.third.json())).toString() }, "say(t)", say)
        val line = Regex("""^ {2}\x1b\[\d+m([✓✗−])(?:\x1b\[0m)? ([A-Za-z0-9._-]+)@([0-9a-f]{12})…(.*)$""", RegexOption.MULTILINE)
        var launchers = 0
        for ((name, c) in cases) {
            val asked = java.util.TreeSet<String>()
            val http = object : ProvenanceHttp {
                fun answer(key: String) = (c.second[key] ?: c.third).let { asked += key; ProvenanceResponse(it.status, it.headers, it.body) }
                override suspend fun get(url: String, headers: Map<String, String>) = answer("GET $url")
                override suspend fun head(url: String, headers: Map<String, String>) = answer("HEAD $url")
            }
            val app = ProvenanceService(http = http, cache = InMemoryProvenanceCacheStore())
            val expected = java.util.TreeMap<String, String>()
            val got = kotlinx.coroutines.runBlocking { app.verifyManifest(c.first) }
            fun row(r: ImageRef) = "${r.image.substringAfterLast('/')}@${r.digest.take(12)}"
            val (verified, failures, thirdParty) = when (got) {
                is ManifestProvenance.AllVerified -> Triple(got.verified, emptyList(), got.thirdParty)
                is ManifestProvenance.Incomplete -> Triple(got.verified, got.failures, got.thirdParty)
            }
            for (r in verified) expected[row(r)] = "✓"
            for (f in failures) expected[row(f.ref)] = if ((f.reason as ImageProvenance.Unverified).reason is ImageProvenance.Reason.FetchTransient) "−" else "✗"
            for (r in thirdParty) expected[row(r)] = "third party"
            val (text, urls) = said.getValue(name).jsonArray
            val read = java.util.TreeMap<String, String>()
            for (m in line.findAll(text.jsonPrimitive.content)) {
                val row = "${m.groupValues[2]}@${m.groupValues[3]}"; val mark = if ("third-party base image" in m.groupValues[4]) "third party" else m.groupValues[1]
                assertEquals("$name: $row is said twice, differently", mark, read.getOrPut(row) { mark })
            }
            assertEquals(name, expected, read)
            // past GitHub's limit the app asks nothing more of it for a while; the script, run once by hand, asks about every image
            val script = urls.jsonArray.map { it.jsonPrimitive.content }
            if (name.startsWith("no requests left")) assertTrue("$name: the app asked what the script did not: $asked", asked.size == 1 && script.containsAll(asked))
            else assertEquals("$name: what was asked", asked.toList(), script)
            if (child in c.first && name.startsWith("404")) { launchers++; assertEquals(name, "✓", read["compose-manager-launcher@${child.take(12)}"]) }
        }
        assertTrue("$launchers", launchers >= 2)
    }
}
