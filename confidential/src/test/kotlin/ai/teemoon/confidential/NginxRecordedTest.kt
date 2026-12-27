package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * protects: "the recorded near.ai configurations read as before" (security review, 2026-12-23). recorded.txt was written by the reader before
 * [NginxText], from every nginx configuration in the recorded Compose files and reports: which program each host of each configuration is
 * passed to. A text with a value Compose fills in is refused for every host since 2026-12-24 (near.ai's relay has a token there). Any other stricter reader that refuses one of them turns a model's lock orange for no fault of near.ai's.
 */
class NginxRecordedTest {
    private val fixtures = File("src/test/resources/fixtures")

    private fun strings(e: JsonElement): List<String> = when (e) {
        is JsonObject -> e.values.flatMap(::strings)
        is JsonArray -> e.flatMap(::strings)
        is JsonPrimitive -> if (!e.isString || "server_name" !in e.content) emptyList() else
            listOf(e.content) + (runCatching { Json.parseToJsonElement(e.content) }.getOrNull()?.takeIf { it !is JsonPrimitive }?.let(::strings).orEmpty())
    }

    private fun composes(): List<String> = fixtures.walk().filter { it.isFile && it.parentFile?.name !in setOf("nginx", "compose") }.sortedBy { it.path }.flatMap { f ->
        val text = f.readText()
        when {
            "server_name" !in text -> emptyList()
            f.extension == "json" -> strings(Json.parseToJsonElement(text))
            else -> listOf(text)
        }
    }.filter { "services:" in it }.toList()

    /** The names a configuration's servers have, a regular expression as a name it matches. */
    private fun hosts(conf: String): List<String> = Regex("server_name\\s+([^;]+);").findAll(conf.lines().filterNot { it.trim().startsWith("#") }.joinToString("\n"))
        .flatMap { it.groupValues[1].split(Regex("\\s+")) }.map { it.trim('"') }.map { n ->
            if (!n.startsWith("~")) n else n.removePrefix("~^").removeSuffix("$").replace("\\d+", "3").replace("[0-9a-f]{12}", "0123456789ab").replace("(-stg)?", "-stg").replace("\\.", ".")
        }.filter { it != "_" }.toList() + "nobody.completions.near.ai"

    /** The texts nginx gets, as [ChatPath] hands them to [NginxText]. */
    private fun configs(file: ComposeFile) = file.configs.values.map { ChatPath.filledIn(it.raw) }.filter { "server_name" in it }

    private fun told(read: NginxText.Read) = when (read) { NginxText.Read.NotServed -> "-"; is NginxText.Read.To -> read.target; is NginxText.Read.Unread -> "refused" }

    @Test fun everyRecordedConfigurationReadsAsBefore() {
        val read = composes().flatMap { c -> ComposeFile.of(c)?.let(::configs).orEmpty() }.distinct().flatMap { conf ->
            val sha = MessageDigest.getInstance("SHA-256").digest(conf.replace(NginxText.FILLED_IN.toString(), "").toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
            hosts(conf).distinct().map { "$sha $it ${told(NginxText.read(conf, it))}" }
        }.sorted()
        val kept = File(fixtures, "nginx/recorded.txt")
        if (System.getenv("TEEMOON_RECORD_NGINX") == "1") kept.writeText(read.joinToString("\n", postfix = "\n"))
        assertTrue("the recorded files are read: ${read.size}", read.size > 100)
        assertEquals(kept.readLines().joinToString("\n"), read.joinToString("\n"))
    }

    /** The whole walk over each recorded file, every service of it running: near.ai's hosts keep their programs, in order. */
    @Test fun everyRecordedFileKeepsItsPaths() {
        val source = DeployLog.Source("c", "f", "s")
        val read = composes().distinct().flatMap { text ->
            val compose = ComposeFile.of(text) ?: return@flatMap emptyList()
            val rows = compose.services.map { RunningService(it.name, source.file, source.fileSha256, source.commit, null, null) }
            val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
            configs(compose).flatMap(::hosts).distinct().map { host ->
                "$sha $host ${(ChatPath.resolve(host, rows) { text } as? ChatPath.Result.Path)?.hops?.joinToString(" > ") { it.service } ?: "-"}"
            }
        }.sorted()
        val kept = File(fixtures, "nginx/recorded-paths.txt")
        if (System.getenv("TEEMOON_RECORD_NGINX") == "1") kept.writeText(read.joinToString("\n", postfix = "\n"))
        assertTrue("paths are found: ${read.size}", read.count { " > " in it } > 50)
        assertEquals(kept.readLines().joinToString("\n"), read.joinToString("\n"))
    }
}
