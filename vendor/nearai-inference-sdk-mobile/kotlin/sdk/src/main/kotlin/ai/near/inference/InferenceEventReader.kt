// Ported from nearai/inference-sdk go/client.go (the stream half of sendCompletion) and go/stream.go
// (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.isActive
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class InferenceStreamRules private constructor(
    private val endpoint: InferenceEndpoint,
    parts: PreparedE2eeChatRequest.SseParts?,
    val strictTail: Boolean,
    /** A sealed stream may name no ID. One that does reserves it with its first event. */
    private val reserve: ((String) -> Unit)?,
) {
    constructor(endpoint: InferenceEndpoint, prepared: PreparedE2eeChatRequest?) : this(endpoint, prepared?.sseParts(), prepared?.isV4 ?: false, null)

    constructor(endpoint: InferenceEndpoint, decryptor: PostQuantumStreamDecryptor, reserve: (String) -> Unit) :
        this(endpoint, PreparedE2eeChatRequest.SseParts(decryptor::decrypt, decryptor::finish) { decryptor.streamId }, true, reserve)

    private var reserved = false
    private val decrypt = parts?.decrypt
    private val decryptFinish = parts?.finish
    private val authenticatedId = parts?.streamId

    private var id = ""
    private var messageStarted = false

    @Volatile
    var terminalSeen = false
        private set

    @Volatile
    var pendingError: NearAIException? = null
        private set

    val streamId: String get() = authenticatedId?.invoke() ?: id

    fun record(record: ByteArray): ByteArray? {
        pendingError?.let { throw it }
        if (authenticatedId == null) observe(record)
        val decrypt = decrypt ?: return record
        val opened = decrypt(record)
        if (reserve != null && !reserved && streamId.isNotEmpty()) {
            reserve(streamId)
            reserved = true
        }
        return opened
    }

    fun finish(): String {
        pendingError?.let { throw it }
        if (authenticatedId != null) {
            decryptFinish?.invoke()
            val id = streamId
            if (id.isEmpty() && reserve == null) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
            return id
        }
        if (id.isEmpty() || (endpoint == InferenceEndpoint.MESSAGES && !terminalSeen)) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        return id
    }

    private fun observe(record: ByteArray) {
        val fields = Sse.fields(String(record, Charsets.UTF_8))
        val done = fields.data == "[DONE]"
        if (endpoint == InferenceEndpoint.MESSAGES && (!isComplete(record) || done)) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        if (done && id.isEmpty()) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        val errorEvent = fields.event == "error"
        if (!errorEvent && (fields.data.isEmpty() || done)) return
        val obj = GoJson.parseObject(fields.data.toByteArray(Charsets.UTF_8)) ?: throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        if (errorEvent || obj["type"] == JsonValue.Str("error") || "error" in obj.fields) {
            pendingError = NearAIException(ErrorCode.API_INVALID_RESPONSE)
            return
        }
        var subject: JsonValue.Obj? = obj
        if (endpoint == InferenceEndpoint.MESSAGES) {
            val kind = obj["type"]?.stringOrNull ?: ""
            if (kind.isEmpty() || (fields.hasEvent && fields.event != kind)) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
            if (kind == "message_stop") terminalSeen = true
            if (kind == "message_start") {
                if (messageStarted) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
                messageStarted = true
                subject = obj["message"]?.objectOrNull
            } else {
                subject = null
            }
        }
        if (endpoint == InferenceEndpoint.RESPONSES) {
            // Output item IDs are not response IDs. Lifecycle events carry the receipt ID inside their response object.
            val type = obj["type"]?.stringOrNull
            if (type == "response.completed" || type == "response.incomplete" || type == "response.failed") terminalSeen = true
            val response = obj["response"]
            if (response == null && !terminalSeen) return
            subject = response?.objectOrNull
        } else if (subject?.get("id") == null) {
            return
        }
        val candidate = subject?.get("id")?.stringOrNull ?: ""
        if (candidate.isEmpty() || (id.isNotEmpty() && candidate != id)) throw NearAIException(ErrorCode.API_INVALID_RESPONSE)
        id = candidate
    }

    companion object {
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()

        fun isComplete(record: ByteArray): Boolean {
            var end = record.size
            repeat(2) {
                end -= when {
                    end >= 2 && record[end - 2] == CR && record[end - 1] == LF -> 2
                    end >= 1 && (record[end - 1] == LF || record[end - 1] == CR) -> 1
                    else -> return false
                }
            }
            return true
        }
    }
}

internal class InferenceEventReader(
    private val response: TransportStreamingResponse,
    private val rules: InferenceStreamRules,
    scope: CoroutineScope,
    finished: (id: String, wire: ByteArray) -> Unit,
    private val invalid: (id: String) -> Unit,
) {
    private val channel: ReceiveChannel<ByteArray> = response.body.buffer(Channel.RENDEZVOUS).produceIn(scope)
    private val capture = ByteArrayOutputStream()
    private val core = SseDecryptCore(
        decrypt = { rules.record(it) },
        finish = {
            val id = rules.finish()
            finished(id, capture.toByteArray())
            registeredId = id
        },
        strictTail = rules.strictTail,
        terminal = { rules.terminalSeen },
    )
    @Volatile
    private var registeredId = ""

    val receiptId: String get() = registeredId

    private var ready: List<ByteArray> = emptyList()
    private var readyAt = 0
    private var ended = false
    private var failed: Throwable? = null
    private var invalidRemembered = false
    private val reading = AtomicBoolean(false)
    private val aborted = AtomicReference<NearAIException?>(null)
    private val ending = AtomicReference<(() -> Unit)?>(null)

    var onEnd: (() -> Unit)?
        get() = ending.get()
        set(value) = ending.set(value)

    suspend fun next(): ByteArray? {
        if (!reading.compareAndSet(false, true)) throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("reason" to "concurrent_iteration"))
        try {
            failed?.let { throw it }
            try {
                return nextRecord()
            } catch (e: Throwable) {
                var typed: Throwable = e
                if (e is CancellationException && currentCoroutineContext().isActive) {
                    typed = aborted.get() ?: NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "cancelled"), isRetryable = true, cause = e)
                }
                if (e !is NearAIException && e !is CancellationException && e is Exception) {
                    typed = if (!currentCoroutineContext().isActive) CancellationException("the reader was cancelled") else NearAIException(ErrorCode.API_TRANSPORT_FAILED, isRetryable = true, cause = e)
                }
                fail(typed)
                throw typed
            }
        } finally {
            reading.set(false)
        }
    }

    private fun rememberInvalid() {
        if (invalidRemembered) return
        invalidRemembered = true
        val id = rules.streamId
        if (id.isNotEmpty()) invalid(id)
    }

    private suspend fun nextRecord(): ByteArray? {
        while (true) {
            if (readyAt < ready.size) return ready[readyAt++]
            aborted.get()?.let { throw it }
            rules.pendingError?.let {
                // Deliver the provider event before reporting the stream error.
                rememberInvalid()
                throw it
            }
            if (ended) {
                core.throwIfFailed()
                finishConnection()
                return null
            }
            currentCoroutineContext().ensureActive()
            val received = try {
                channel.receiveCatching()
            } catch (e: Throwable) {
                aborted.get()?.let { throw it }
                throw e
            }
            aborted.get()?.let { throw it }
            ready = emptyList()
            readyAt = 0
            val chunk = received.getOrNull()
            if (chunk != null) {
                capture.write(chunk)
                ready = core.feed(chunk)
                if (rules.pendingError != null) {
                    // Drop the captured bytes as soon as the stream is known to be invalid.
                    closeSource()
                    capture.reset()
                }
            } else {
                received.exceptionOrNull()?.let { throw it }
                ended = true
                ready = core.end()
            }
        }
    }

    private fun fail(error: Throwable) {
        if (failed != null) return
        failed = error
        if (error is NearAIException && error.code == ErrorCode.API_INVALID_RESPONSE) rememberInvalid()
        capture.reset()
        finishConnection()
    }

    private fun closeSource() {
        channel.cancel()
        response.close()
    }

    private fun finishConnection() {
        closeSource()
        ending.getAndSet(null)?.invoke()
    }

    fun close() {
        abort(NearAIException(ErrorCode.API_STREAM_ABORTED, mapOf("reason" to "closed")))
    }

    fun abort(error: NearAIException) {
        aborted.compareAndSet(null, error)
        finishConnection()
    }
}
