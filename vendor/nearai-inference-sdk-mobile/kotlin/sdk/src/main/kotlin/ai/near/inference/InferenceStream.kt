package ai.near.inference

import ai.near.inference.json.GoJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

/** A reply whose receipt `verifyResponse` can fetch. */
public interface ReceiptIdentifiable {
    public val receiptId: String?
}

/** The events of one streamed reply. It has one reader. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
public class InferenceStream<T> private constructor(
    private val start: suspend () -> InferenceReply,
    private val event: (JsonNode) -> T,
) : Flow<T>, ReceiptIdentifiable {
    private sealed class Phase {
        object Idle : Phase()
        object Started : Phase()
        class Ended(val id: String) : Phase()
        class Failed(val error: Throwable) : Phase()
    }

    private val lock = Any()
    private var phase: Phase = Phase.Idle

    /** The reply's ID, set once the stream ended without an error. */
    override val receiptId: String? get() = synchronized(lock) { (phase as? Phase.Ended)?.id }

    private val events = flow {
        synchronized(lock) {
            when (val p = phase) {
                Phase.Idle -> phase = Phase.Started
                Phase.Started -> throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("reason" to "already_collected"))
                is Phase.Ended -> return@flow
                is Phase.Failed -> throw p.error
            }
        }
        var reader: InferenceEventReader? = null
        try {
            val reply = start()
            reader = (reply.body as? InferenceReply.Body.Events)?.reader
                ?: throw NearAIException(ErrorCode.API_INVALID_RESPONSE, mapOf("reason" to "not_an_event_stream"))
            while (true) {
                val record = reader.next() ?: break
                val data = Sse.fields(String(record, Charsets.UTF_8)).data
                if (data.isEmpty() || data == "[DONE]") continue
                val value = GoJson.parse(data.toByteArray(Charsets.UTF_8))?.takeIf(JsonNode::fits) ?: throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
                emit(event(JsonNode.from(value)))
            }
            val id = reader.receiptId
            synchronized(lock) { phase = Phase.Ended(id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            synchronized(lock) { phase = Phase.Failed(e) }
            throw e
        } finally {
            if (synchronized(lock) { phase !is Phase.Ended }) reader?.close()
        }
    }

    override suspend fun collect(collector: FlowCollector<T>): Unit = events.collect(collector)

    internal companion object {
        @JvmSynthetic
        internal fun <T> of(start: suspend () -> InferenceReply, event: (JsonNode) -> T): InferenceStream<T> = InferenceStream(start, event)
    }
}

internal suspend fun InferenceEngine.post(endpoint: InferenceEndpoint, body: ByteArray, headers: HttpHeaders, maxRetries: Int?): InferenceReply =
    roundTrip(TransportRequest("POST", api.base + endpoint.path, headers, body, environment.timeouts.inference), maxRetries)

internal fun InferenceEngine.requireSuccess(reply: InferenceReply) {
    if (reply.status in 200..299) return
    val details = LinkedHashMap<String, Any?>()
    details["status"] = reply.status
    when (val body = reply.body) {
        is InferenceReply.Body.Complete ->
            if (body.bytes.isNotEmpty()) details["body"] = String(body.bytes, 0, minOf(body.bytes.size, 64 shl 10), Charsets.UTF_8)
        is InferenceReply.Body.Events -> body.reader.close()
    }
    val decision = responseRetryDelay(reply.status, reply.headers, environment.clock.now())
    if (decision is RetryDecision.After) details["retryAfterMs"] = decision.delay.inWholeMilliseconds.toInt()
    // Not retryable: never suggest sending an inference request again.
    throw NearAIException(ErrorCode.API_HTTP_STATUS, details)
}

internal class CreatedReply(val json: JsonNode, val data: ByteArray, val id: String?) {
    operator fun component1(): JsonNode = json
    operator fun component2(): ByteArray = data
}

internal suspend fun InferenceEngine.create(endpoint: InferenceEndpoint, body: ByteArray, headers: HttpHeaders, maxRetries: Int?): CreatedReply {
    val reply = post(endpoint, body, headers, maxRetries)
    requireSuccess(reply)
    return when (val b = reply.body) {
        is InferenceReply.Body.Complete -> {
            val json = JsonNode.parse(b.bytes)
            // With ML-DSA and no encryption the ID is the header's, whatever the body says.
            val header = config.signingAlgorithm.isPostQuantum && !config.e2ee && endpoint.carriesIdInHeader
            CreatedReply(json, b.bytes, if (header) reply.headers["Inference-Id"] else json.string("id"))
        }
        is InferenceReply.Body.Events -> {
            b.reader.close()
            throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("reason" to "use stream for a streamed reply"))
        }
    }
}

internal fun <T> InferenceEngine.events(
    endpoint: InferenceEndpoint, body: ByteArray, headers: HttpHeaders, maxRetries: Int?, event: (JsonNode) -> T,
): InferenceStream<T> {
    val sent = body.copyOf()
    return InferenceStream.of(
        start = {
            val reply = post(endpoint, sent, headers, maxRetries)
            requireSuccess(reply)
            reply
        },
        event = event,
    )
}
