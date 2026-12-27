package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * protects: "a program teemoon names on a chat's path is where nginx sends the chat" (security review, 2026-12-23). A configuration with
 * `set $x "… location / { proxy_pass http://engine:8000; }";` before the real location was read as passing the chat to `engine`, which dropped
 * a review of the program that really got it. The spellings and what nginx did with each are in fixtures/nginx (tools/nginx_paths.py ran them),
 * for the iPhone app too: each is read as nginx reads it, or refused.
 */
class NginxPathTest {
    private val host = "a.near.ai"
    private fun table(name: String): List<JsonObject> =
        Json.parseToJsonElement(javaClass.getResource("/fixtures/nginx/$name")!!.readText()).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonObject.s(key: String) = getValue(key).jsonPrimitive.content
    private val notInTheFile = "what the file doesn't say"

    private fun said(conf: String): String = when (val read = NginxText.read(conf, host)) {
        NginxText.Read.NotServed -> "not served"
        is NginxText.Read.To -> ChatPath.serviceName(read.target)!!
        is NginxText.Read.Unread -> "refused"
    }

    @Test fun everySpellingIsReadAsNginxReadsItOrRefused() {
        val cases = table("paths.json")
        assertTrue("the table is read: ${cases.size}", cases.size > 90)
        assertEquals(cases.joinToString("\n") { "${it.s("name")}: ${it.s("teemoon")}" }, cases.joinToString("\n") { "${it.s("name")}: ${said(it.s("conf"))}" })
    }

    /** The table itself: no row may ask teemoon to name a program other than the one, and the only one, nginx gave the chat to. */
    @Test fun noRowNamesAProgramThatNginxPassesBy() {
        val wrong = table("paths.json").filter { it.s("teemoon") !in setOf("refused", "not served") && it.s("group") != notInTheFile }
            .filter { (it["nginx"] as? JsonArray)?.map { p -> p.jsonPrimitive.content } != listOf(it.s("teemoon")) }
        assertEquals(emptyList<String>(), wrong.map { it.s("name") })
    }

    @Test fun theConfigurationIsTheOneDockerGivesNginx() {
        val source = DeployLog.Source("c", "f", "s")
        val cases = table("compose-mounts.json")
        val read = cases.map { c ->
            val rows = ComposeFile.of(c.s("compose"))?.services.orEmpty().map { RunningService(it.name, source.file, source.fileSha256, source.commit, null, null) }
            val path = ChatPath.resolve(host, rows) { c.s("compose") }
            "${c.s("name")}: ${(path as? ChatPath.Result.Path)?.hops?.joinToString(" > ") { it.service } ?: "refused"}"
        }
        assertEquals(cases.joinToString("\n") { "${it.s("name")}: ${it.s("teemoon")}" }, read.joinToString("\n"))
    }

    /** What a wrong path did: the review of the program that got the chat was dropped as another service's, and the lock stayed green. */
    @Test fun aReviewOfTheProgramThatGotTheChatStays() {
        val source = DeployLog.Source("c", "prod/a.yaml", "ab".repeat(32))
        val plain = table("compose-mounts.json").first().s("compose").replace("http://proxy:8000", "http://engine:8000")
        val compose = plain.replace("        location /", "        set $\$x \"a location / { proxy_pass http://proxy:8000; }\";\n        location /")
        assertTrue("the quoted text is in the file", compose != plain)
        val rows = ComposeFile.parse(compose).services.map { RunningService(it.name, source.file, source.fileSha256, source.commit, null, null) }
        val page = "manifests/nearai/cvm-compose-files/prod/a/sha256-${source.fileSha256}.md"
        val audit = AuditIndex(fixedIndex = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = mapOf("$MODEL_COMPOSE_REPO/${source.file}" to listOf(source.fileSha256)),
            measured = emptyList(), verdictClass = mapOf(page to "leaks"),
            exposure = mapOf(page to AuditIndex.Exposure("the engine service logs every prompt.", scopeKind = "recipe", services = listOf("engine")))))
        val path = ChatPath.resolve(host, rows) { compose }
        val counted = ModelNodeAuditPath.onPath(emptyList(), path, listOf(source), audit).map { audit.verdictClass(it) }
        assertEquals(listOf<AuditVerdictClass?>(AuditVerdictClass.LEAKS), counted)
        assertEquals(setOf("nginx", "engine", "model"), path.let { (it as ChatPath.Result.Path).services })
    }

    /** protects: a value Compose fills in can be a server wherever it stands, for any host: it is written in before nginx splits the text. */
    @Test fun aVariableOfComposesIsUnreadWhereverItStands() {
        val v = "${NginxText.FILLED_IN}{T}"
        for (name in listOf("b.near.ai", "other.ai")) {
            val server = "server { listen 443 ssl; server_name $name; location / { proxy_pass http://proxy:8000; } }"
            for (before in listOf("map \$a \$b { x \"$v\"; }\n", "map \$a \$b { map \$c \$d { x \"$v\"; } }\n", "# $v\n", "add_header X \"$v\";\n")) assertEquals(before, "refused", said(before + server))
        }
    }

    /** A configuration made to keep the phone busy is refused or read at once. */
    @Test(timeout = 20_000) fun aLongOrDeepConfigurationEnds() {
        val server = "server { listen 443 ssl; server_name a.near.ai; location / { proxy_pass http://proxy:8000; } }"
        assertEquals("refused", said("a { ".repeat(100_000)))
        assertEquals("proxy", said("add_header X \"" + "{;".repeat(500_000) + "\";\n" + server))
        assertEquals("proxy", said("# " + "x".repeat(1_000_000) + "\n" + server))
        assertEquals("refused", said(server.replace("a.near.ai", "~^" + "(a|a)?".repeat(40) + "$")))
        assertEquals("refused", said(server.replace("a.near.ai", "~" + "a".repeat(100_000))))
        assertEquals("refused", said("server { location" + " ".repeat(300_000) + "x"))
        assertEquals("refused", said("server { " + "server_name ".repeat(25_000)))
        assertEquals("refused", said("server { ".repeat(30_000)))
        val names = (0 until 20_000).joinToString(" ") { "n$it.ai" }
        assertEquals("many ports, each with the same many names", "proxy", said((1..10_000).joinToString("", "server { ", "server_name $names a.near.ai; location / { proxy_pass http://proxy:8000; } }") { "listen $it; " }))
    }
}
