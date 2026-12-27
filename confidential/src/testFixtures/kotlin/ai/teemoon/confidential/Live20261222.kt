// near.ai's attestation answers as recorded on 2026-12-22T06:08Z..06:12Z (public attestation data, asked keyless), for the replay
// suites: the gateway's `?model=` answer for each of sixteen models and five direct-host answers (`signing_algo=ed25519`).
// src/testFixtures/resources/fixtures/nearai-live-20261222/README.md says what was trimmed and what was not recorded. iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.zip.GZIPInputStream

object Live20261222 {
    private const val DIR = "/fixtures/nearai-live-20261222"
    private fun gz(name: String): ByteArray = GZIPInputStream(Live20261222::class.java.getResourceAsStream("$DIR/$name")!!).readBytes()
    private val root: JsonObject by lazy { Json.parseToJsonElement(String(gz("answers.json.gz"))).jsonObject }
    private val shared: JsonObject by lazy { root.getValue("shared").jsonObject }

    /** A value stored once is put back where it stood: the answer reads as near.ai served it, minus the fields the README lists. */
    private fun whole(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> (e["\$shared"] as? JsonPrimitive)?.takeIf { e.size == 1 }?.let { whole(shared.getValue(it.content)) } ?: JsonObject(e.mapValues { whole(it.value) })
        is JsonArray -> JsonArray(e.map(::whole))
        else -> e
    }

    /** One recorded answer: [n] is its number in the audit's call log, [nonce] the one its request carried, [at] when it was asked. */
    class Answer(val n: Int, val host: String, val query: String, val at: Instant, val json: JsonObject) {
        val nonce: String get() = Regex("nonce=([0-9a-f]{64})").find(query)!!.groupValues[1]
        /** The model the gateway was asked for, or the one a direct host says it serves. */
        val model: String get() = Regex("model=([^&]+)").find(query)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            ?: json.getValue("model_name").jsonPrimitive.content
        val direct: Boolean get() = "model_attestations" !in json
        val body: ByteArray get() = json.toString().toByteArray()
        val list: List<JsonObject> get() = json.getValue("model_attestations").jsonArray.map { it.jsonObject }
        /** The sealed key: the first listed entry's, or a direct answer's own. */
        val key: ByteArray get() = (if (direct) json else list[0]).getValue("signing_public_key").jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val gateway: JsonObject get() = json.getValue("gateway_attestation").jsonObject
    }

    val answers: List<Answer> by lazy {
        root.getValue("answers").jsonObject.map { (n, a) ->
            val o = a.jsonObject
            fun s(k: String) = o.getValue(k).jsonPrimitive.content
            Answer(n.toInt(), s("host"), s("query"), Instant.parse(s("time_utc")), whole(o.getValue("body")).jsonObject)
        }.sortedBy { it.n }
    }
    fun answer(n: Int): Answer = answers.first { it.n == n }
    val lists: List<Answer> get() = answers.filter { !it.direct }
    val directs: List<Answer> get() = answers.filter { it.direct }
    fun listFor(model: String): Answer = lists.first { it.model == model }

    /** What a fetch of each recipe revision the recorded action logs name found on 2026-12-22: its sha256 and service names. */
    val recipeFetches: Map<Pair<String, String>, ComposeFileFetch> by lazy {
        Json.parseToJsonElement(String(gz("recipes.json.gz"))).jsonArray.associate { e ->
            val o = e.jsonObject
            (o.getValue("commit").jsonPrimitive.content to o.getValue("file").jsonPrimitive.content) to
                ComposeFileFetch.Digest(o.getValue("sha256").jsonPrimitive.content, o.getValue("services").jsonArray.map { it.jsonPrimitive.content })
        }
    }
    /** The body of a recipe revision kept whole (DeepSeek-V4.1-Flash-1017's two running revisions), by the first eight of its sha256. */
    fun recipeBody(sha8: String): String = String(gz("recipe-$sha8.yaml.gz"))
}
