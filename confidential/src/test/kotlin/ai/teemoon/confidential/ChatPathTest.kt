// ports: teemoonTests/ChatPathTests.swift (iOS v1.3.0)
//         (iOS on fix/121-ambiguous-path): the router-hop and nginx tests the iOS worker named
//        (serverNamesFollowNginxRules, aQuotedRegexNameKeepsItsBraces, theServerBlockIsChosenAsNginxDoes, aCommentOrAQuotedBraceOpensNoBlock,
//        anUnattributedIngressThatServesTheHostSaysSo, aRoutersEngineIsAHopOnItsOwnRevision, anEntrypointNamesEnginesLikeACommand,
//        namedServicesAreFollowedTransitively), first written from the Swift diff and the kit's walkRule; then ChatPathTests.swift (iOS v1.3.0; the review's
//        input/121-ios7 full/): every iOS case carried — each test below holds iOS's assertions, with Android's own checks beside them — plus
//        anotherLocationThatProxiesMakesThePathUnproven and aServiceNameIsMatchedAsAWholeToken.
//        android-only since 2026-12-23: the nginx cases ask NginxText (iOS port pending (1.2.2)), so iOS's asserts on the old helpers (blocks, tokens,
//        serverNames, decommented) are asked of the path they led to.
//
// expected.json chat_path (audit 2026-11-06; fixtures/nearai-trust expected.json 6e8f1e1e… since iOS (prose only; af313e2b… since 2026-11-08, sheet_rows; was 27a39e6f…3a18), the small-models log
// actions-5e513dbd72e1-2026-11-04T1933Z.json 4a427d46…641b, up-revision-services.json 55407e8f…01d7, byte-identical to
// iOS's conformance/nearai-trust): the small-models CVM's signed log and running revisions, per host. A Qwen3.8 chat is
// off FLUX's path, so FLUX's recipe LEAKS pages don't judge it; a FLUX request is on it. Anything unresolvable counts
// every LEAKS page.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class ChatPathTest {
    private fun text(name: String) = javaClass.getResource("/fixtures/nearai-trust/$name")!!.readText()
    private val chatPath = Json.parseToJsonElement(text("expected.json")).jsonObject.getValue("chat_path").jsonObject
    private val cases = chatPath.getValue("cases").jsonArray.map { it.jsonObject }
    private val actions = Json.parseToJsonElement(text(chatPath.getValue("log").jsonObject.getValue("file").jsonPrimitive.content)).jsonArray
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content

    companion object {
        private val revisions = Json.parseToJsonElement(ChatPathTest::class.java.getResource("/fixtures/nearai-trust/up-revision-services.json")!!.readText())
            .jsonObject.getValue("services").jsonObject.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } }

        /** A vendored body, as the app reads one: hash-checked against the log's pin. */
        fun body(s: DeployLog.Source): String? = ChatPathTest::class.java.getResource("/fixtures/nearai-trust/compose-files/${s.commit}/${s.file}")?.readBytes()
            ?.takeIf { b -> s.fileSha256.isEmpty() || MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } == s.fileSha256 }
            ?.let { String(it, Charsets.UTF_8) }

        /** Every up revision's names (up-revision-services.json), then the bodies: the walk's service names. */
        val vendored: (DeployLog.Source) -> List<String>? = { s -> revisions["${s.commit}/${s.file}"] ?: body(s)?.let(DeployLog::serviceNames) }

        fun running(actions: JsonArray) = DeployLog.runningServices(actions, vendored)
    }

    @Test fun eachHostGetsAuditsPath() {
        val running = running(actions)
        assertEquals(2, cases.size)
        for (c in cases) {
            val host = c.s("host")
            val want = c.getValue("path").jsonArray.map { it.jsonPrimitive.content }
            val r = ChatPath.resolve(host, running, ::body)
            val hops = (r as? ChatPath.Result.Path)?.hops ?: error("$host: $r")
            assertEquals(host, want, hops.map { it.service })
            for ((hop, key) in hops.zip(listOf("ingress", "proxy"))) {
                assertTrue("$host $key revision", hop.source.fileSha256.startsWith(c.getValue(key).jsonObject.s("revision")))
            }
            for ((hop, e) in hops.drop(2).zip(c.getValue("engines").jsonArray.map { it.jsonObject })) {
                assertTrue("$host engine revision", hop.source.fileSha256.startsWith(e.s("revision")))
            }
        }
    }

    @Test fun theEngineImageIsItsOwnOrItsBuildsBase() {
        val running = running(actions)
        val flux = (ChatPath.resolve("flux2-klein.completions.near.ai", running, ::body) as ChatPath.Result.Path).hops
        val qwen = (ChatPath.resolve("qwen3-8-27b.completions.near.ai", running, ::body) as ChatPath.Result.Path).hops
        assertEquals("FLUX's FROM base", "8ece90ad52faa8b56149f0117227d9009db34513213e35990da468aeb6fe0b75", flux.last().image?.digest)
        assertTrue(qwen.last().image?.digest?.startsWith("febfb971") == true)
        assertTrue("the proxy image", qwen[1].image?.digest?.startsWith("0be4ee8f") == true)
    }

    /** The rollup judges a chat by its own path: FLUX's recipe pages count for a FLUX request, not a Qwen chat. */
    @Test fun aSiblingsLeakDoesNotJudgeThisChat() {
        val running = running(actions)
        val flux = ChatPath.resolve("flux2-klein.completions.near.ai", running, ::body)
        val qwen = ChatPath.resolve("qwen3-8-27b.completions.near.ai", running, ::body)
        val pages = listOf("320afade84f1606bda2c473ec0d09d3b6cd745038133bf353252f2683cc24eba",
            "dfac289866183c8fdd21606a0c431f7a5e8b240f2aeeb939461b823aec9541ac",
            "68b80451c141f21eab9f80302e60f48857ddf2d6304b485327c23abe8c9423b2")
        val file = "prod/small-models.yaml"
        val key = "$MODEL_COMPOSE_REPO/$file"
        fun page(sha: String) = "manifests/nearai/cvm-compose-files/prod/small-models/sha256-$sha.md"
        val classes = pages.take(2).associate { page(it) to "leaks" } + (page(pages[2]) to "private")
        val exposure = pages.take(2).associate { page(it) to AuditIndex.Exposure("the FLUX service logs every prompt.", scopeKind = "recipe", services = listOf("model-sg-flux2-klein-4b-tp1")) }
        val audit = AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = mapOf(key to pages), measured = emptyList(),
            verdictClass = classes, exposure = exposure))
        val newest = audit.manifestAuditURL(file, pages[0])!!
        fun classesFor(path: ChatPath.Result) = ModelNodeAuditPath.onPath(listOf(newest), path, emptyList(), audit).map { audit.verdictClass(it) }
        assertFalse("a Qwen3.8 chat isn't judged by FLUX's leak", AuditVerdictClass.LEAKS in classesFor(qwen))
        assertTrue("its own engine's revision still judges it", AuditVerdictClass.PRIVATE_REVIEW in classesFor(qwen))
        assertEquals("320afade and dfac2898 both count for FLUX", 2, classesFor(flux).count { it == AuditVerdictClass.LEAKS })
        val unsure = ModelNodeAuditPath.onPath(emptyList(), ChatPath.Result.Ambiguous("no server_name"), running.mapNotNull(ChatPath::sourceOf), audit)
        assertEquals("ambiguous: every LEAKS page counts", 2, unsure.count { audit.verdictClass(it) == AuditVerdictClass.LEAKS })
    }

    @Test fun anUnknownHostOrAnOverriddenBackendIsAmbiguous() {
        val running = running(actions)
        assertTrue("an unknown host resolved", ChatPath.resolve("nobody.completions.near.ai", running, ::body) is ChatPath.Result.Ambiguous)
        assertTrue("unread files resolved", ChatPath.resolve("qwen3-8-27b.completions.near.ai", running) { null } is ChatPath.Result.Ambiguous)
        val override = """
            services:
              proxy:
                image: proxy
                environment:
                  - VLLM_BACKEND_URLS=${'$'}{VLLM_BACKEND_URLS}
        """.trimIndent()
        fun backends(text: String) = ChatPath.backends(ComposeFile.parse(text).service("proxy")!!)
        assertEquals("an override the log can't show", ChatPath.Backends.Unreadable, backends(override))
        val defaulted = override.replace("\${VLLM_BACKEND_URLS}", "\${VLLM_BACKEND_URLS:-http://e1:8000,http://e2:8000}")
        assertEquals(ChatPath.Backends.Urls(listOf("http://e1:8000", "http://e2:8000")), backends(defaulted))
    }

    /** A backend URL's host is the compose name, underscores kept, as a client asks Docker for it: in lower case, and Docker answers in any. */
    @Test fun aBackendNameKeepsItsUnderscoresAndNotItsCase() {
        assertEquals("model_sg_x", ChatPath.serviceName("http://model_sg_x:8000"))
        assertEquals("model.engine_2", ChatPath.serviceName("HTTP://Model.Engine_2.:9000"))
        assertNull(ChatPath.serviceName("ftp://x:1"))
        assertNull(ChatPath.serviceName("unix:///run/engine.sock"))
    }

    /**
     * protects: "a program teemoon names on a chat's path is where the chat goes". What stands behind the name was not read, so a damaged address
     * still named its first program, which could drop another's review. An address with a user before the host names the host, as a client reads it. iOS the same.
     */
    @Test fun aDamagedBackendAddressMakesThePathUnproven() {
        fun walk(address: String) = services(resolveOver(recipe("command:", " --model m").replace("VLLM_BACKEND_URLS=http://router:8000", "VLLM_BACKEND_URLS=$address"),
            "a.completions.near.ai", listOf("nginx", "proxy", "router")))
        val whole = listOf("nginx", "proxy", "router")
        for (address in listOf("http://router:8000", "http://router", "https://router:8000/v1", "\${URLS:-http://router:8000}", "http://router:8000/v1 # the router", "http://proxy:8000@router:8000", "http://a@router"))
            assertEquals(address, whole, walk(address))
        for (address in listOf("http://router:80x0", "http://router:8000x", "http://router:x", "http://router:8000:8000", "http://router:-1", "http://router:80 00",
            "http://router:8000 http://proxy:8000", "http://router:8000;http://proxy:8000", "http://router:8000\\v1", "http://router:8000\u00a0/v1",
            "http://router:\u0661", "http://router /v1", "http://rou ter:8000", "http:/router:8000", "http//router:8000", "http://:8000", "\"http://router:8000/v1\"", "\"http://router:8000\" x", "http://router:8000,http://router:80x0"))
            assertNull(address, walk(address))
    }

    @Test fun serverNamesMatchExactlyOrByRegex() {
        val conf = """
            server {
                listen 443 ssl http2;
                server_name a.completions.near.ai
                            ~^a-i\d+\.completions(-stg)?\.near\.ai$;
                location ^~ /metrics { return 404; }
                location / { set ${'$'}up http://proxy-a:8000; proxy_pass ${'$'}up; }
            }
        """.trimIndent()
        assertEquals("http://proxy-a:8000", target(conf, "a.completions.near.ai"))
        assertEquals("http://proxy-a:8000", target(conf, "a-i3.completions-stg.near.ai"))
        assertNull(target(conf, "b.completions.near.ai"))
    }

    // MARK: — a router's engines are hops; nginx's server_name as nginx reads it

    private val rev = DeployLog.Source("c0ffee", "prod/r.yaml", "ab".repeat(32))
    private fun resolveOver(compose: String, host: String, running: List<String>, others: Map<DeployLog.Source, Pair<String, List<String>>> = emptyMap()): ChatPath.Result {
        val rows = running.map { RunningService(it, rev.file, rev.fileSha256, rev.commit, null, null) } +
            others.flatMap { (src, v) -> v.second.map { RunningService(it, src.file, src.fileSha256, src.commit, null, null) } }
        return ChatPath.resolve(host, rows) { s -> if (s == rev) compose else others[s]?.first }
    }

    private fun recipe(routerKey: String, routerArgs: String, extra: String = "", serverName: String = "a.completions.near.ai"): String = """
services:
  nginx:
    image: docker.io/library/nginx@sha256:${"e".repeat(64)}
    ports:
      - "443:443"
    configs:
      - source: nginx_conf
        target: /etc/nginx/conf.d/default.conf
  proxy:
    image: docker.io/nearaidev/vllm-proxy-rs@sha256:${"d".repeat(64)}
    environment:
      - VLLM_BACKEND_URLS=http://router:8000
  router:
    image: docker.io/lmsysorg/sglang-router@sha256:${"c".repeat(64)}
    $routerKey$routerArgs
  engine-p:
    image: docker.io/vllm/vllm-openai@sha256:${"a".repeat(64)}
  engine-d:
    image: docker.io/vllm/vllm-openai@sha256:${"b".repeat(64)}
$extra
configs:
  nginx_conf:
    content: |
      server {
        listen 443 ssl;
        server_name $serverName;
        location / { proxy_pass http://proxy:8000; }
      }
""".trimStart('\n')

    private val all = listOf("nginx", "proxy", "router", "engine-p", "engine-d")
    private fun services(r: ChatPath.Result) = (r as? ChatPath.Result.Path)?.hops?.map { it.service }

    /** walkRule: past the proxy, a hop with no backend list follows what its command line names, in that order, each on its own revision. */
    @Test fun aRoutersEngineIsAHopOnItsOwnRevision() {
        val compose = recipe("command: ", "[\"--prefill\", \"http://engine-p:9100\", \"--decode\", \"http://engine-d:9110\"]")
        val r = resolveOver(compose, "a.completions.near.ai", all)
        assertEquals(listOf("nginx", "proxy", "router", "engine-p", "engine-d"), services(r))
        val hops = (r as ChatPath.Result.Path).hops
        assertEquals("the engine wears its own image", "a".repeat(64), hops[3].image?.digest)
        assertTrue("every hop on its attributing revision", hops.all { it.source == rev })
        // the order is the command line's, not the file's
        val swapped = recipe("command: ", "[\"--decode\", \"http://engine-d:9110\", \"--prefill\", \"http://engine-p:9100\"]")
        assertEquals(listOf("nginx", "proxy", "router", "engine-d", "engine-p"), services(resolveOver(swapped, "a.completions.near.ai", all)))
        // an engine the router's own file declares but the log never attributes might run anything: ambiguous, never skipped
        assertTrue(resolveOver(compose, "a.completions.near.ai", all - "engine-d") is ChatPath.Result.Ambiguous)
        assertTrue("nothing named is left off the path", hops.all { it.named.isEmpty() })
        // iOS's: the engine on ANOTHER revision than the router wears its own
        val engineRev = DeployLog.Source("e", "prod/r.yaml", "02".repeat(32))
        val one = recipe("command: ", "[\"--pd-disaggregation\", \"--prefill\", \"http://engine-p:9100\"]")
        val rows = listOf("nginx", "proxy", "router").map { RunningService(it, rev.file, rev.fileSha256, rev.commit, null, null) } +
            RunningService("engine-p", engineRev.file, engineRev.fileSha256, engineRev.commit, null, null)
        val own = (ChatPath.resolve("a.completions.near.ai", rows) { one } as ChatPath.Result.Path).hops
        assertEquals(listOf("nginx", "proxy", "router", "engine-p"), own.map { it.service })
        assertEquals(engineRev, own.last().source)
        assertEquals("docker.io/vllm/vllm-openai", own.last().image?.image)
    }

    /** `entrypoint:` with its continuation lines names engines as `command:` does; a name in the environment is not walked. */
    @Test fun anEntrypointNamesEnginesLikeACommand() {
        val compose = recipe("entrypoint:", "\n      - sglang-router\n      - --prefill\n      - http://engine-p:9100\n    environment:\n      - PEER=engine-d")
        assertEquals(listOf("nginx", "proxy", "router", "engine-p"), services(resolveOver(compose, "a.completions.near.ai", all)))
        val block = ComposeFile.parse(compose).service("router")!!
        assertTrue(ChatPath.names("engine-p", block.commandLine))
        assertFalse("the environment is not the command line", ChatPath.names("engine-d", block.commandLine))
    }

    /** Hop.named: running services off the path a hop names, and every service those name, with the image each runs. */
    @Test fun namedServicesAreFollowedTransitively() {
        val compose = recipe("command: ", "[\"--prefill\", \"http://engine-p:9100\"]",
            extra = "  worker:\n    image: docker.io/nearaidev/sglang@sha256:${"f".repeat(64)}\n  hint:\n    image: docker.io/nearaidev/hint@sha256:${"9".repeat(64)}\n    environment:\n      - WORKER=worker")
            .replace("  engine-p:\n", "  engine-p:\n    environment:\n      - HELPER=hint\n")
        val r = resolveOver(compose, "a.completions.near.ai", all + listOf("worker", "hint")) as ChatPath.Result.Path
        assertEquals(listOf("nginx", "proxy", "router", "engine-p"), r.hops.map { it.service })
        val engine = r.hops.last()
        assertEquals("the engine names hint, which names worker", setOf("9".repeat(64), "f".repeat(64)), engine.named.map { it?.digest }.toSet())
        assertTrue("nothing off the path is named by the ingress", r.hops.first().named.isEmpty())
        // iOS's: a hop names A, A names B, B runs the image
        val source = DeployLog.Source("c", "prod/x.yaml", "f")
        val x = """
            services:
              router:
                image: docker.io/lmsysorg/sglang-router@sha256:${"aa".repeat(32)}
                command: ["--prefill", "mid-router:9100"]
              mid-router:
                image: docker.io/lmsysorg/sglang-router@sha256:${"aa".repeat(32)}
                command: ["--prefill", "engine-b:9200"]
              engine-b:
                image: docker.io/nearaidev/sglang@sha256:${"bb".repeat(32)}
              unrelated:
                image: docker.io/nearaidev/other@sha256:${"cc".repeat(32)}
        """.trimIndent()
        val bySource = mapOf("router" to source, "mid-router" to source, "engine-b" to source, "unrelated" to source)
        val images = ChatPath.namedImages("router", setOf("router"), bySource) { x }
        assertEquals(listOf("docker.io/lmsysorg/sglang-router", "docker.io/nearaidev/sglang"), images.mapNotNull { it?.image }.sorted())
        assertFalse("a service nothing names", images.any { it?.image == "docker.io/nearaidev/other" })
    }

    /**
     * iOS's namedImages walks depth first (a stack, the start's names pushed in sorted order and popped last first), so `named` lists the images in
     * that order; an unreadable named block is a null and is not followed. The order is what iOS returns (no reader depends on it today).
     */
    @Test fun namedImagesWalkAsIOSDoes() {
        val source = DeployLog.Source("c", "prod/x.yaml", "f")
        fun img(d: String) = "docker.io/n/$d@sha256:${d.repeat(64)}"
        val x = """
            services:
              start:
                image: ${img("0")}
                environment:
                  - A=svc-a
                  - C=svc-c
                  - G=ghost
              svc-a:
                image: ${img("a")}
                environment:
                  - B=svc-b
              svc-b:
                image: ${img("b")}
              svc-c:
                image: ${img("c")}
        """.trimIndent()
        val bySource = mapOf("start" to source, "svc-a" to source, "svc-b" to source, "svc-c" to source, "ghost" to source)
        val images = ChatPath.namedImages("start", setOf("start"), bySource) { x }
        assertEquals("svc-c, svc-a, svc-a's svc-b, then ghost (no block: null)", listOf("c".repeat(64), "a".repeat(64), "b".repeat(64), null), images.map { it?.digest })
    }

    private fun target(conf: String, host: String) = (NginxText.read(conf, host) as? NginxText.Read.To)?.target

    /** server_name forms nginx knows: exact (caseless), `*.x`, `.x`, `x.*`, `~regex`. */
    @Test fun serverNamesFollowNginxRules() {
        val m = { name: String, host: String -> target("server { server_name $name; location / { proxy_pass http://p:8000; } }", host) != null }
        assertTrue(m("A.Completions.Near.AI", "a.completions.near.ai"))
        assertTrue(m("*.completions.near.ai", "a.completions.near.ai"))
        assertFalse("*.x is not x itself", m("*.completions.near.ai", "completions.near.ai"))
        assertTrue(".x is x", m(".completions.near.ai", "completions.near.ai"))
        assertTrue(".x is every name under x", m(".completions.near.ai", "a.b.completions.near.ai"))
        assertTrue(m("a.completions.*", "a.completions.near.ai"))
        assertFalse("x.* needs something after it", m("a.completions.*", "a.completions."))
        assertTrue(m("~^a\\d+\\.near\\.ai$", "A12.near.ai"))
        assertFalse(m("_", "a.completions.near.ai"))
        assertFalse(m("a.completions.near.ai", "b.completions.near.ai"))
        // iOS's
        assertTrue(m("*.example.org", "www.example.org"))
        assertTrue(m("*.example.org", "a.b.example.org"))
        assertFalse(m("*.example.org", "example.org"))
        assertTrue(m(".example.org", "example.org"))
        assertTrue(m(".example.org", "www.example.org"))
        assertFalse(m(".example.org", "badexample.org"))
        assertTrue(m("mail.*", "mail.example.com"))
        assertFalse(m("mail.*", "webmail.example.com"))
        assertTrue(m("GLM.Example.org", "glm.example.org"))
        assertFalse(m("_", "glm.example.org"))
        assertTrue(m("~^GLM-\\d+\\.example\\.org$", "glm-5.example.org"))
    }

    /** A quoted regex name is unquoted, and its `{12}` is part of the regex, never a block. */
    @Test fun aQuotedRegexNameKeepsItsBraces() {
        val conf = """
            server {
              listen 443 ssl;
              server_name glm.completions.near.ai "~^glm-b[0-9a-f]{12}\.completions(-stg)?\.near\.ai$";
              location / { proxy_pass http://proxy-glm:8000; }
            }
        """.trimIndent()
        assertEquals("the plain name beside it", "http://proxy-glm:8000", target(conf, "glm.completions.near.ai"))
        assertEquals("http://proxy-glm:8000", target(conf, "glm-b0123456789ab.completions.near.ai"))
        assertNull("{12} means twelve", target(conf, "glm-b0123.completions.near.ai"))
        // iOS's
        val ios = """
            server {
                listen 443 ssl http2;
                server_name glm-5-3-flash.completions.near.ai
                            "~^glm-5-3-flash-b[0-9a-f]{12}\.completions(-stg)?\.near\.ai${'$'}";
                location / { proxy_pass http://proxy-glm53:8000; }
            }
        """.trimIndent()
        assertEquals("http://proxy-glm53:8000", target(ios, "glm-5-3-flash-b0123456789ab.completions.near.ai"))
        assertNull("{12} is twelve", target(ios, "glm-5-3-flash-b0.completions.near.ai"))
    }

    /** Exact, then the longest leading wildcard, then the longest trailing one, then the first regex in file order; no default_server assumed. */
    @Test fun theServerBlockIsChosenAsNginxDoes() {
        fun server(name: String, target: String) = "server {\n  server_name $name;\n  location / { proxy_pass http://$target:8000; }\n}\n"
        val conf = server("~^a", "re1") + server("~^a\\.", "re2") + server("a.completions.*", "trail") + server("a.completions.near.*", "trail2") +
            server("*.near.ai", "lead") + server("*.completions.near.ai", "lead2") + server("a.completions.near.ai", "exact")
        fun target(host: String) = target(conf, host)
        assertEquals("http://exact:8000", target("a.completions.near.ai"))
        assertEquals("the longest leading wildcard", "http://lead2:8000", target("b.completions.near.ai"))
        assertEquals("a leading wildcard beats a trailing one", "http://lead:8000", target("a.x.near.ai"))
        assertEquals("the longest trailing wildcard", "http://trail2:8000", target("a.completions.near.io"))
        assertEquals("the first regex in file order", "http://re1:8000", target("a.zzz"))
        // iOS's
        fun block(name: String, up: String) = "server { server_name $name; location / { proxy_pass http://$up:8000; } }\n"
        val host = "glm.completions.near.ai"
        val regex = block("~^glm", "by-regex"); val trailing = block("glm.completions.*", "by-trailing")
        val shortLead = block("*.near.ai", "by-short-lead"); val longLead = block("*.completions.near.ai", "by-long-lead")
        val exact = block(host, "by-exact")
        assertEquals("http://by-exact:8000", target(regex + trailing + shortLead + longLead + exact, host))
        assertEquals("http://by-long-lead:8000", target(regex + trailing + shortLead + longLead, host))
        assertEquals("http://by-trailing:8000", target(regex + trailing, host))
        assertEquals("the first regex in file order", "http://by-regex:8000", target(regex + block("~glm", "second-regex"), host))
        assertNull("only a default_server would take it", target("server {\n  listen 443 default_server;\n  server_name _;\n  location / { proxy_pass http://p:8000; }\n}", "a.completions.near.ai"))
    }

    /** A brace in a comment or in quoted text is not syntax: it opens no block and closes none. */
    @Test fun aCommentOrAQuotedBraceOpensNoBlock() {
        val conf = """
            server {
              server_name a.completions.near.ai;
              # a { in a comment
              add_header X-Note "a } in quotes";
              location / { proxy_pass http://proxy-a:8000; }
            }
            # server { server_name b.completions.near.ai; location / { proxy_pass http://proxy-b:8000; } }
        """.trimIndent()
        assertEquals("http://proxy-a:8000", target(conf, "a.completions.near.ai"))
        assertEquals("a commented-out server serves nothing", NginxText.Read.NotServed, NginxText.read(conf, "b.completions.near.ai"))
        assertEquals("a quoted # is no comment", "http://proxy-a:8000", target(conf.replace("a } in quotes", "#"), "a.completions.near.ai"))
        // iOS's
        val ios = """
            server {
                # don't route a '{' from here
                server_name a.completions.near.ai;
                location = /v1/models { return 200 '{"object":"list"'; }
                location / { proxy_pass http://proxy-a:8000; }
            }
        """.trimIndent()
        assertEquals("http://proxy-a:8000", target(ios, "a.completions.near.ai"))
    }

    /**
     * Audit 1.2.0 (2026-12-09; iOS ChatPathTests.anotherLocationThatProxiesMakesThePathUnproven): chat may hit a more specific location than `/`.
     * One that passes requests on makes the `/` route unproven, so the path is ambiguous; a `return` or a static answer (all the live recipes have)
     * doesn't.
     */
    @Test fun anotherLocationThatProxiesMakesThePathUnproven() {
        val staticOnly = """
            server {
                server_name a.completions.near.ai;
                location ^~ /metrics { return 404; }
                location ^~ /v1/metrics { return 404; }
                location = /v1/models { default_type application/json; return 200 '{}'; }
                location / { proxy_pass http://proxy-a:8000; }
            }
        """.trimIndent()
        assertEquals("http://proxy-a:8000", target(staticOnly, "a.completions.near.ai"))
        val proxied = """
            server {
                server_name a.completions.near.ai;
                location ^~ /v1/chat { proxy_pass http://proxy-b:8000; }
                location / { proxy_pass http://proxy-a:8000; }
            }
        """.trimIndent()
        assertEquals(NginxText.Read.Unread("another location in the server block for a.completions.near.ai proxies"), NginxText.read(proxied, "a.completions.near.ai"))
        assertEquals("another host's block", NginxText.Read.NotServed, NginxText.read(proxied, "b.completions.near.ai"))
        // Android: the call site — resolve reads the walk as ambiguous, with iOS's reason
        val compose = recipe("command: ", "[\"--prefill\", \"http://engine-p:9100\"]")
            .replace("        location / { proxy_pass http://proxy:8000; }", "        location ^~ /v1/chat { grpc_pass grpc://proxy-b:9000; }\n        location / { proxy_pass http://proxy:8000; }")
        assertEquals(ChatPath.Result.Ambiguous("another location in the server block for a.completions.near.ai proxies"), resolveOver(compose, "a.completions.near.ai", all))
        val returns = compose.replace("grpc_pass grpc://proxy-b:9000;", "return 404;")
        assertTrue("a return is no proxy", resolveOver(returns, "a.completions.near.ai", all) is ChatPath.Result.Path)
    }

    /** iOS ChatPathTests.aServiceNameIsMatchedAsAWholeToken: a name, on a command line or off it, is matched as a whole token. */
    @Test fun aServiceNameIsMatchedAsAWholeToken() {
        val router = "command: [\"--prefill\", \"model-vllm-glm53-a-prefill0:9100\", \"--decode\", \"model-vllm-glm53-a-decode0:9110\"]"
        assertTrue(ChatPath.names("model-vllm-glm53-a-prefill0", router))
        assertFalse("a prefix of another name", ChatPath.names("model-vllm-glm53-a-prefill", router))
        assertFalse("a suffix of another name", ChatPath.names("glm53-a-prefill0", router))
    }

    /** nginx serves the host but the log attributes no revision to it: the reason says so; "no server_name matches" means nothing serves it. */
    @Test fun anUnattributedIngressThatServesTheHostSaysSo() {
        val compose = recipe("command: ", "[\"--prefill\", \"http://engine-p:9100\"]")
        assertEquals(ChatPath.Result.Ambiguous("nginx serves a.completions.near.ai but the log attributes no revision to it"),
            resolveOver(compose, "a.completions.near.ai", all - "nginx"))
        assertEquals(ChatPath.Result.Ambiguous("no server_name matches b.completions.near.ai"), resolveOver(compose, "b.completions.near.ai", all - "nginx"))
        assertEquals(ChatPath.Result.Ambiguous("no server_name matches b.completions.near.ai"), resolveOver(compose, "b.completions.near.ai", all))
    }
}
