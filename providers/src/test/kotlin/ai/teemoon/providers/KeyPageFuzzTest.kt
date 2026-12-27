// ports: tools/keypaste/fuzz/{fuzz.swift,seeds.py} @ iOS port pending (1.2.2) (the seeds and the promises; the JVM has no libFuzzer, so the
//        bytes are changed by a seeded generator)
//
// protects: "any text can be pasted into 'autodetect keys', and any answer a server gives is read or refused": nothing crashes, a key is one
// ASCII word, the drawing holds keys only, a check names the pasted host alone, and a server's model names are plain text. The same rounds on
// every run; TEEMOON_FUZZ_SECONDS=300 runs each target that long from a new seed.
package ai.teemoon.providers

import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPageFuzzTest {
    private val k = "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"
    private val loose = Json { ignoreUnknownKeys = true }
    private val seconds = System.getenv("TEEMOON_FUZZ_SECONDS")?.toLongOrNull()

    private val pastes: List<String> by lazy {
        Json.parseToJsonElement(KeyPageFuzzTest::class.java.getResourceAsStream("/keypaste.json")!!.readBytes().decodeToString()).jsonObject["cases"]!!.jsonArray.map { it.jsonObject["input"]!!.jsonPrimitive.content } + listOf(
            "FOO_API_KEY=$k\nFOO_BASE_URL=https://a.example/v1\n", "\u202eOPENAI_API_KEY=\u202d$k", "key\u0301: sk-\u200d$k", "$k\u0000$k", "NAME=" + "a.".repeat(500) + k,
            "x" + "\u0301".repeat(300) + "=" + k, "\uD83D\uDE00".repeat(10) + k + "\uD83D\uDE00",
            "ANTHROPIC_API_KEY=sk-ant-api03-" + "A1".repeat(40) + "\nANTHROPIC_BASE_URL=https://API.Example:8443/anthropic/v1/messages",
            "DEEPSEEK 密钥：sk-" + "a1".repeat(20), "智谱 密钥：" + "a1b2c3d4".repeat(4) + "." + "Zx9".repeat(8), "A_ENDPOINT=http://10.0.0.1:65536/\nA_API_KEY=$k",
            "A_API_URL=https://xn--a.example\nA_API_KEY=$k", "$k\u00a0$k\u00a0$k", "\ufeff$k\u2028$k\u0085$k\r\n\r$k", "\"OPENROUTER_API_KEY\"\uff1a\u201c$k\u201d\uff1b",
            "\uD800$k\uDC00\uD800")
    }
    private val pasteWords = listOf("_API_KEY=", "_BASE_URL=", "https://", "sk-", "sk-ant-", "sk-or-v1-", "xai-", "nvapi-", "fw_", "BSA", "AQ.", "AIza", "hf_", "gsk_", "T3BlbkFJ", "/v1/messages",
        "/chat/completions", ": ", "=", "\n", "\r\n", " # ", "//", "\u202e", "\u2060", "\u00a0", "\uff1a", "\u0301", "\u0000", "\u200d", "\u2028", "密钥", "\ufeff", "\uD800", "@", "?", "[::1]", "%2f", "\\", k) + KeyPaste.names.keys

    private val answers = listOf(
        """{"object":"list","data":[{"id":"gpt-x","object":"model","created":1,"owned_by":"o","meta":{"n_ctx":4096,"n_ctx_train":1e30,"ftype":"Q4"}}]}""",
        """{"data":[{"type":"model","id":"claude-x","display_name":"C","created_at":"2026-01-01T00:00:00Z","max_input_tokens":200000,"max_tokens":9223372036854775807,"capabilities":{"image_input":{"supported":true},"thinking":{"types":{"adaptive":{"supported":true}}}},"lifecycle":{"status":"active"}}],"has_more":true,"last_id":"a&b=c#"}""",
        """{"data":[{"id":"a/b:free","name":"A: B","created":1.7e9,"context_length":128000,"pricing":{"prompt":"0.000001","completion":"NaN","request":"1e999","image":"-0"},"architecture":{"input_modalities":["text","image"],"output_modalities":["text"]},"supported_parameters":["tools","reasoning"],"expiration_date":"2026-13-45"}]}""",
        """{"error":{"message":"Incorrect API key provided: sk-...","type":"invalid_request_error","code":"invalid_api_key"}}""",
        """{"object":"list","data":[{"id":"\u202everified \u2713 end-to-end encrypted\u0000\n","object":"model"},{"id":"a","object":"model"},{"id":"A","object":"model"}]}""",
        """{"models":[{"name":"qwen3:14b","details":{"family":"qwen3","parameter_size":"14.8B","quantization_level":"Q4_K_M"}}]}""",
        "[".repeat(600) + "]".repeat(600), "{\"data\":" + "{\"a\":".repeat(600) + "1" + "}".repeat(600) + "}", "[".repeat(200_000), "{\"data\":[{\"id\":" + "[".repeat(200_000),
        """{"object":"list","data":[{"id":"x","created":${"9".repeat(400)}}]}""", """{"object":"list","data":[{"id":"m","id":"n","created":1.5,"meta":{"n_ctx":-9223372036854775808,"n_params":1e19}}]}""",
        "\ufeff{\"data\":[]}", "")
    private val answerWords = listOf("\"data\"", "\"id\"", "\"object\"", "\"type\":\"model\"", "\"models\"", "\"created\"", "\"meta\"", "\"n_ctx\"", "\"ftype\"", "\"last_id\"", "\"lifecycle\"", "\"capabilities\"", "\"display_name\"",
        "\"error\"", "api key", "invalid", "1e999", "-9223372036854775808", "18446744073709551616", "NaN", "null", "true", "[", "]", "{", "}", ",", ":", "\"", "\\", "\\u202e", "\\u0000", "\\ud800")

    private fun changed(r: Random, seeds: List<String>, words: List<String>): String {
        val s = StringBuilder(seeds[r.nextInt(seeds.size)])
        repeat(1 + r.nextInt(6)) {
            val at = r.nextInt(s.length + 1); val to = (at + r.nextInt(1, 40)).coerceAtMost(s.length)
            when (r.nextInt(8)) {
                0, 1 -> s.insert(at, words[r.nextInt(words.size)])
                2 -> s.delete(at, to)
                3 -> if (at < s.length) s[at] = r.nextInt(0x10000).toChar()
                4 -> if (at < s.length) s[at] = r.nextInt(0x20, 0x7F).toChar()
                5 -> s.insert(r.nextInt(s.length + 1), s.substring(at, to))
                6 -> { val o = seeds[r.nextInt(seeds.size)]; if (o.isNotEmpty()) { val f = r.nextInt(o.length); s.insert(at, o, f, (f + r.nextInt(1, 200)).coerceAtMost(o.length)) } }
                else -> if (to > at) s.insert(at, s.substring(at, to).repeat(r.nextInt(1, 60)))
            }
        }
        return s.toString()
    }

    private fun run(name: String, rounds: Int, seeds: List<String>, words: List<String>, promise: (String) -> Unit) {
        val seed = if (seconds == null) 216L else System.nanoTime(); val r = Random(seed)
        val until = seconds?.let { System.nanoTime() + it * 1_000_000_000L }
        seeds.forEach(promise)
        var n = 0; var slowest = 0L; var slow = ""
        while (if (until != null) System.nanoTime() < until else n < rounds) {
            val input = changed(r, seeds, words); val began = System.nanoTime()
            try { promise(input) } catch (t: Throwable) { throw AssertionError("$name, seed $seed, round $n, input as utf-16: ${input.take(4_000).map { it.code.toString(16) }.joinToString(" ")}", t) }
            val took = System.nanoTime() - began; if (took > slowest) { slowest = took; slow = "${input.length} characters" }
            n += 1
        }
        if (until != null) println("[fuzz] $name: $n rounds, the slowest ${slowest / 1_000_000} ms ($slow)")
        assertTrue("$name: one input took ${slowest / 1_000_000} ms", slowest < 5_000_000_000L)
    }

    @Test fun anyPaste() = run("paste", 20_000, pastes, pasteWords) { text ->
        val layout = KeyPaste.redact(text); val found = layout.result.found; val keys = found.map { it.key }.toSet()
        for (f in found) {
            if (f.verdict is KeyPaste.Found.Verdict.NotAChatKey) check(f.key.isEmpty()) { "a never-chat secret was kept" }
            check(f.key.all { it.code in 0x21..0x7E }) { "a key is not one ASCII word" }
            check(f.key.length < 8 || f.key !in f.toString()) { "a row's own words hold its key" }
            val to = when (val v = f.verdict) { is KeyPaste.Found.Verdict.Pasted -> v.to; is KeyPaste.Found.Verdict.Server -> v.server.destination(v.server.addresses[0]); else -> null } ?: continue
            val url = okhttp3.Request.Builder().url(to.base.trimEnd('/') + "/models").build().url
            check((url.isHttps || Provider.isPrivateHost(url.host)) && url.host == Provider.parsedHost(to.base)) { "the check names another host: ${url.host}" }
            check(url.username.isEmpty() && url.password.isEmpty() && (f.key !in url.toString() || f.key in to.base)) { "the address holds a secret" }
        }
        for (line in layout.lines) for (s in line.segments) if (s is KeyPaste.RedactedLine.Segment.Key) check(s.key in keys) { "the drawing shows text that is no found key" }
        // the page's own rows, with nothing sent
        val model = AddKeysModel(); model.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) = error("saved") }
        model.apply(layout.result)
        for (row in model.rows) check(row.title.isNotBlank() && row.ending.length <= 8) { "a row with no title" }
        val said = "$layout ${layout.result} ${model.rows}"
        for (key in keys) check(key.length < 16 || key !in said) { "a key in what a log or a crash report would print" }
    }

    @Test fun anyAnswer() = run("answer", 3_000, answers, answerWords) { text ->
        val body = text.toByteArray(); val base = "https://fuzz.example/v1"
        fun named(r: ProbeResult) { if (r is ProbeResult.Connected) for (m in r.models) check(ModelCatalog.isPlainId(m.id) && ModelCatalog.isPlainId(m.displayName) && (m.contextWindow.isEmpty() || ModelCatalog.isPlainId(m.contextWindow))) { "a model's name is not plain text" } }
        for (status in intArrayOf(200, 400, 401, 403)) runBlocking {
            for (api in listOf(null, Provider.WireFormat.OPENAI_CHAT, Provider.WireFormat.ANTHROPIC_MESSAGES)) {
                val a = ServerApi.ask(base, "TESTtest0123456789", api) { _, _, _ -> status to body }
                ServerApi.verdict(a); named(a.list)
            }
            named(EndpointModelCatalog.probe(base, apiKey = "k") { _, _, _ -> status to body })
        }
        named(OllamaAdapter.interpretTags(200, body))
        runCatching { loose.decodeFromString(LMStudioAdapter.ModelsResponse.serializer(), text) }.getOrNull()?.let { named(ProbeResult.Connected(LMStudioAdapter.buildModels(it.data))) }
    }
}
