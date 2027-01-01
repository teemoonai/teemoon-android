// Ported from nearai/inference-sdk go/systemone.go and go/systemone_types.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import ai.near.inference.json.Utf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Collections

/** A System One question: noul, choice, score or box. */
public sealed class SystemOneDecisionQuestion(public val instructions: JsonNode, @get:JvmSynthetic internal val type: String) {
    public class Noul @JvmOverloads constructor(instructions: JsonNode, public val yes: JsonNode? = null, public val no: JsonNode? = null) :
        SystemOneDecisionQuestion(instructions, "noul")

    public class Choice(instructions: JsonNode, criteria: Map<String, JsonNode>) : SystemOneDecisionQuestion(instructions, "choice") {
        public val criteria: Map<String, JsonNode> = Collections.unmodifiableMap(LinkedHashMap(criteria))
    }

    public class Score(instructions: JsonNode, criteria: List<JsonNode>) : SystemOneDecisionQuestion(instructions, "score") {
        public val criteria: List<JsonNode> = Collections.unmodifiableList(ArrayList(criteria))
    }

    public class Box(instructions: JsonNode) : SystemOneDecisionQuestion(instructions, "box")

    @JvmSynthetic
    internal fun json(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("""{"type":"$type","instructions":""".toByteArray())
        out.write(instructions.toBytes())
        when (this) {
            is Noul -> if (yes != null || no != null) {
                val members = ArrayList<String>()
                yes?.let { members += "\"true\":" + it }
                no?.let { members += "\"false\":" + it }
                out.write((",\"criteria\":{" + members.joinToString(",") + "}").toByteArray(Charsets.UTF_8))
            }
            is Choice -> {
                out.write(",\"criteria\":".toByteArray())
                out.write(JsonNode.obj(criteria).toBytes())
            }
            is Score -> {
                out.write(",\"criteria\":".toByteArray())
                out.write(JsonNode.arr(criteria).toBytes())
            }
            is Box -> {}
        }
        out.write('}'.code)
        return out.toByteArray()
    }
}

public class SystemOneImageAsset(public val format: Format, public val dataBase64: String) {
    public enum class Format(public val wireName: String) {
        PNG("png"),
        JPG("jpg"),
        JPEG("jpeg"),
    }

    public constructor(format: Format, data: ByteArray) : this(format, Base64.getEncoder().encodeToString(data))

    override fun equals(other: Any?): Boolean = other is SystemOneImageAsset && format == other.format && dataBase64 == other.dataBase64
    override fun hashCode(): Int = 31 * format.hashCode() + dataBase64.hashCode()
    override fun toString(): String = "SystemOneImageAsset(${format.wireName}, ${dataBase64.length} characters)"
}

public class SystemOneDecisionBoxCoordinates internal constructor(public val top: Double, public val bottom: Double, public val left: Double, public val right: Double) {
    override fun equals(other: Any?): Boolean =
        other is SystemOneDecisionBoxCoordinates && top == other.top && bottom == other.bottom && left == other.left && right == other.right
    override fun hashCode(): Int = listOf(top, bottom, left, right).hashCode()
    override fun toString(): String = "SystemOneDecisionBoxCoordinates(top=$top, bottom=$bottom, left=$left, right=$right)"
}

public sealed class SystemOneDecisionAnswer(
    public val type: String,
) {
    public class Noul internal constructor(public val noul: Double) : SystemOneDecisionAnswer("noul")

    public class Choice internal constructor(public val choice: String, public val confidence: Double, probabilities: Map<String, Double>) :
        SystemOneDecisionAnswer("choice") {
        public val probabilities: Map<String, Double> = Collections.unmodifiableMap(LinkedHashMap(probabilities))
    }

    public class Score internal constructor(
        public val score: Double, public val confidence: Double, probabilities: Map<String, Double>, legend: Map<String, JsonNode>,
    ) : SystemOneDecisionAnswer("score") {
        public val probabilities: Map<String, Double> = Collections.unmodifiableMap(LinkedHashMap(probabilities))
        public val legend: Map<String, JsonNode> = Collections.unmodifiableMap(LinkedHashMap(legend))
    }

    public class Box internal constructor(public val box: SystemOneDecisionBoxCoordinates, public val confidence: Double?) : SystemOneDecisionAnswer("box")

    override fun toString(): String = when (this) {
        is Noul -> "Noul(noul=$noul)"
        is Choice -> "Choice(choice=$choice, confidence=$confidence, probabilities=$probabilities)"
        is Score -> "Score(score=$score, confidence=$confidence, probabilities=$probabilities, legend=$legend)"
        is Box -> "Box(box=$box, confidence=$confidence)"
    }
}

/** The named answers of a System One request and the ID of its receipt. */
public class SystemOneDecision private constructor(
    public val model: String,
    answers: Map<String, SystemOneDecisionAnswer>,
    @get:JvmName("getInputTokens") public val inputTokens: ULong?,
    @get:JvmName("getOutputTokens") public val outputTokens: ULong?,
    /** The ID to pass to `verifyResponse`. */
    public val decisionId: String,
    public val json: JsonNode,
    data: ByteArray,
) : ReceiptIdentifiable {
    private val bytes = data.copyOf()

    public val data: ByteArray get() = bytes.copyOf()

    public val answers: Map<String, SystemOneDecisionAnswer> = Collections.unmodifiableMap(LinkedHashMap(answers))

    override val receiptId: String? get() = decisionId

    override fun toString(): String = "SystemOneDecision(decisionId=$decisionId)"

    internal companion object {
        @JvmSynthetic
        internal fun of(
            model: String, answers: Map<String, SystemOneDecisionAnswer>, inputTokens: ULong?, outputTokens: ULong?, decisionId: String, json: JsonNode, data: ByteArray,
        ) = SystemOneDecision(model, answers, inputTokens, outputTokens, decisionId, json, data)
    }
}

internal object SystemOneDecoding {
    private class Invalid : Exception()

    class Response(
        val model: String, val answers: Map<String, SystemOneDecisionAnswer>, val inputTokens: ULong?, val outputTokens: ULong?, val json: JsonNode,
    )

    private const val MAX_DEPTH = JsonNode.MAX_DEPTH + 4

    fun invalid(): NearAIException = NearAIException.detail(ErrorCode.API_INVALID_RESPONSE, "resource", "systemone")

    fun isContent(value: JsonNode?): Boolean = value is JsonNode.Str || value is JsonNode.Obj || value is JsonNode.Arr

    private fun isContent(value: JsonValue?): Boolean = value is JsonValue.Str || value is JsonValue.Obj || value is JsonValue.Arr

    fun response(body: ByteArray): Response =
        try {
            val fields = GoJson.parseObject(body) ?: throw Invalid()
            val id = fields["id"]
            if (id != null && id !== JsonValue.Null && id !is JsonValue.Str) throw Invalid()
            val model = fields["model"]?.stringOrNull
            if (model.isNullOrEmpty()) throw Invalid()
            val rawAnswers = fields["answers"]?.objectOrNull ?: throw Invalid()
            val answers = LinkedHashMap<String, SystemOneDecisionAnswer>()
            for ((name, raw) in rawAnswers.fields) answers[name] = answer(raw)
            val usage = fields["usage"]?.objectOrNull ?: throw Invalid()
            val inputTokens = tokens(usage["input_tokens"])
            val outputTokens = tokens(usage["output_tokens"])
            if (!JsonNode.fits(fields, MAX_DEPTH)) throw Invalid()
            Response(model, answers, inputTokens, outputTokens, JsonNode.from(fields))
        } catch (e: Invalid) {
            throw invalid()
        }

    private fun tokens(value: JsonValue?): ULong? {
        if (value == null) throw Invalid()
        if (value === JsonValue.Null) return null
        return E2eeV4.parseExactUint64(value) ?: throw Invalid()
    }

    private fun number(value: JsonValue?): Double {
        val n = (value as? JsonValue.Number)?.text?.toDoubleOrNull() ?: throw Invalid()
        if (n.isNaN() || n.isInfinite()) throw Invalid()
        return n
    }

    private fun probability(value: JsonValue?): Double {
        val p = number(value)
        if (p < 0 || p > 1) throw Invalid()
        return p
    }

    private fun answer(raw: JsonValue): SystemOneDecisionAnswer {
        val fields = raw.objectOrNull ?: throw Invalid()
        val type = fields["type"]?.stringOrNull ?: throw Invalid()
        if (type == "noul") return SystemOneDecisionAnswer.Noul(probability(fields["noul"]))
        if (type == "box") {
            val box = fields["box"]?.objectOrNull ?: throw Invalid()
            val coordinates = SystemOneDecisionBoxCoordinates(number(box["top"]), number(box["bottom"]), number(box["left"]), number(box["right"]))
            val confidence = fields["confidence"]?.takeUnless { it === JsonValue.Null }?.let(::number)
            return SystemOneDecisionAnswer.Box(coordinates, confidence)
        }
        if (type != "choice" && type != "score") throw Invalid()
        val confidence = probability(fields["confidence"])
        val rawProbabilities = fields["probabilities"]?.objectOrNull ?: throw Invalid()
        val probabilities = LinkedHashMap<String, Double>()
        for ((name, value) in rawProbabilities.fields) probabilities[name] = probability(value)
        if (type == "choice") {
            val choice = fields["choice"]?.stringOrNull ?: throw Invalid()
            return SystemOneDecisionAnswer.Choice(choice, confidence, probabilities)
        }
        val score = number(fields["score"])
        val rawLegend = fields["legend"]?.objectOrNull ?: throw Invalid()
        val legend = LinkedHashMap<String, JsonNode>()
        for ((name, value) in rawLegend.fields) {
            if (!isContent(value) || !JsonNode.fits(value)) throw Invalid()
            legend[name] = JsonNode.from(value)
        }
        return SystemOneDecisionAnswer.Score(score, confidence, probabilities, legend)
    }
}

private const val HEADER_TOKEN = "!#$%&'*+-.^_`|~0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

internal fun validHeader(name: String, value: String): Boolean {
    if (name.isEmpty() || name.any { it !in HEADER_TOKEN }) return false
    return value.toByteArray(Charsets.UTF_8).all { b ->
        val c = b.toInt() and 255
        (c >= 0x20 && c != 0x7f) || c == 0x09
    }
}

internal suspend fun InferenceEngine.systemOne(
    model: String, state: JsonNode, questions: Map<String, SystemOneDecisionQuestion>, assets: Map<String, SystemOneImageAsset>, headers: HttpHeaders,
    maxRetries: Int?,
): SystemOneDecision {
    val generation = responseCacheGeneration
    if (config.e2ee || config.ohttp || config.signingAlgorithm.isPostQuantum) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "resource", "systemone")
    if (model.isEmpty()) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "resource", "systemone")
    if (!SystemOneDecoding.isContent(state) || questions.isEmpty()) {
        throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "expected", "a state and at least one question")
    }
    if (questions.values.any { !SystemOneDecoding.isContent(it.instructions) }) {
        throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "expected", "named questions with a type and instructions")
    }
    if (headers.any { (name, value) -> !validHeader(name, value) }) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "headers")

    fun named(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write('{'.code)
        entries.sortedWith { a, b -> Utf8.byteOrder.compare(a.first, b.first) }.forEachIndexed { i, (name, value) ->
            if (i > 0) out.write(','.code)
            out.write(JsonNode.of(name).toBytes())
            out.write(':'.code)
            out.write(value)
        }
        out.write('}'.code)
        return out.toByteArray()
    }
    val written = ByteArrayOutputStream()
    written.write("{\"model\":".toByteArray())
    written.write(JsonNode.of(model).toBytes())
    written.write(",\"state\":".toByteArray())
    written.write(state.toBytes())
    written.write(",\"questions\":".toByteArray())
    written.write(named(questions.map { it.key to it.value.json() }))
    if (assets.isNotEmpty()) {
        written.write(",\"assets\":".toByteArray())
        written.write(
            named(
                assets.map { (name, asset) ->
                    name to ("{\"format\":\"${asset.format.wireName}\",\"data_base64\":" + JsonNode.of(asset.dataBase64) + "}").toByteArray(Charsets.UTF_8)
                },
            ),
        )
    }
    written.write('}'.code)
    val body = written.toByteArray()

    var h = api.headers
    val seen = HashSet<String>()
    for ((rawName, value) in headers) {
        val name = AttestationClient.canonicalName(rawName)
        if (seen.add(name)) h = h.without(name)
        h = h.adding(name, value)
    }
    for (name in listOf("Authorization", "Api-Key")) {
        h = h.without(name)
        for (value in api.headers.values(name)) h = h.adding(name, value)
    }
    for (name in PreparedE2eeChatRequest.E2EE_HEADERS + PreparedE2eeChatRequest.BODY_HEADERS) h = h.without(name)
    h = h.without("Host").with("Accept-Encoding", "identity").with("Content-Type", "application/json").with("Accept", "application/json")
        .with(PreparedE2eeChatRequest.NO_ALIASING_HEADER, "true")
    val base = TransportRequest("POST", api.base + "systemone", h, body, environment.timeouts.inference, config.maxResponseBytes)
    val count = maxRetries ?: config.maxRetries

    class Attempt(val response: TransportStreamingResponse, val session: InferenceSession)
    return run {
        val attempt = retrying<Attempt>(count, head = { it.response.status to it.response.headers }, discard = { it.response.close() }) {
            val session = session(model)
            var request = base
            val key = session.selected?.signingPublicKey
            if (key != null) request = request.copy(headers = request.headers.with("X-Model-Pub-Key", key))
            ensureOpen()
            try {
                Attempt(session.transport.stream(request), session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("resource" to "systemone", "reason" to "request"), cause = e)
                if (InferenceEngine.classifySendError(e) is TransientSend) throw TransientSend(failure)
                throw failure
            }
        }
        val response = attempt.response
        try {
            if (response.status !in 200..299) {
                val details = LinkedHashMap<String, Any?>()
                details["resource"] = "systemone"
                details["status"] = response.status
                val refusal = try {
                    val read = ByteArrayOutputStream()
                    response.body.collect { read.write(it) }
                    api.decoded(read.toByteArray(), response.headers["Content-Encoding"])
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ByteArray(0)
                }
                currentCoroutineContext().ensureActive()
                if (refusal.isNotEmpty()) details["body"] = String(refusal, 0, minOf(refusal.size, 64 shl 10), Charsets.UTF_8)
                val decision = responseRetryDelay(response.status, response.headers, environment.clock.now())
                if (decision is RetryDecision.After) details["retryAfterMs"] = decision.delay.inWholeMilliseconds.toInt()
                throw NearAIException(ErrorCode.API_HTTP_STATUS, details)
            }
            val id = response.headers["X-Generation-Id"]
            if (id.isNullOrEmpty()) throw NearAIException.detail(ErrorCode.API_INVALID_RESPONSE, "resource", "systemone.x-generation-id")
            val wire = try {
                val read = ByteArrayOutputStream()
                response.body.collect { read.write(it) }
                api.decoded(read.toByteArray(), response.headers["Content-Encoding"])
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is NearAIException && e.code != ErrorCode.API_INVALID_RESPONSE) throw e
                currentCoroutineContext().ensureActive()
                throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("resource" to "systemone", "reason" to "response_body"), cause = e)
            }
            val decoded = SystemOneDecoding.response(wire)
            for ((name, question) in questions) {
                if (decoded.answers[name]?.type != question.type) throw NearAIException.detail(ErrorCode.API_INVALID_RESPONSE, "resource", "systemone.answers")
            }
            register(id, body, wire, attempt.session, gatewayOnly = false, generation = generation)
            SystemOneDecision.of(decoded.model, decoded.answers, decoded.inputTokens, decoded.outputTokens, id, decoded.json, wire)
        } finally {
            response.close()
        }
    }
}
