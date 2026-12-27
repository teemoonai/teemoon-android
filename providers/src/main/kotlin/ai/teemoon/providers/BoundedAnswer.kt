// ports: teemoon/Inference/BoundedAnswer.swift @ iOS port pending (1.2.2) (the caps and the deadline; OkHttp's callTimeout is already a
//        whole-call deadline, so what is bounded here is the size and several requests for one answer)
package ai.teemoon.providers

import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import okhttp3.Call
import okhttp3.Response

/**
 * One answer of a server the user, or a pasted text, named: never more than a cap, never later than a deadline. Never read a key check or
 * a model list with `body.bytes()` or `body.string()`: a server that never stops, or a small compressed answer that unpacks to gigabytes,
 * fills memory, and an OutOfMemoryError is not an Exception: it closes the app.
 */
object BoundedAnswer {
    const val KEY_CHECK_CAP = 8L shl 20
    const val LIST_CAP = 32L shl 20
    /** All of one answer, its pages and second asks included. Each request in it has a shorter limit of its own. */
    const val DEADLINE_MS = 30_000L
    /** Of a refusal only this much is read: [EndpointModelCatalog.saysKeyIsBad] takes a longer body for no error message. */
    private const val REFUSAL_BYTES = 8192L

    class TooLong(cap: Long) : IOException("the answer is longer than $cap bytes")

    /**
     * The body, counted as it is unpacked; one byte past [cap] throws [TooLong]. A refusal's status stands whatever its body does. So does a
     * body with a value for every few of its bytes: read as JSON each value is an object of its own, and 8 MB of "0,0,0" is a quarter of a
     * gigabyte. A provider's own list has one in about 25 bytes; the limit is one in 16 of the cap.
     */
    fun bytes(response: Response, cap: Long): ByteArray {
        val source = response.body.source()
        if (!response.isSuccessful) {
            runCatching { source.request(REFUSAL_BYTES) }
            return source.buffer.readByteArray(minOf(source.buffer.size, REFUSAL_BYTES))
        }
        if (source.request(cap + 1)) throw TooLong(cap)
        val body = source.buffer.readByteArray()
        if (body.count { it == COMMA || it == LIST || it == OBJECT } > cap / 16) throw TooLong(cap)
        return body
    }

    /** One answer is read as JSON at a time: eight rows are checked at once, and eight such readings together are more than an app is given. */
    suspend fun <T> reading(bytes: Int, work: () -> T): T =
        // a long one never on the caller's thread, which is often the screen's; a short one is not worth the hop
        if (bytes < READ_IN_PLACE) work() else oneReader.withLock { withContext(Dispatchers.Default) { work() } }
    private const val READ_IN_PLACE = 64 * 1024
    private val oneReader = Mutex()

    private const val COMMA = ','.code.toByte()
    private const val LIST = '['.code.toByte()
    private const val OBJECT = '{'.code.toByte()

    /** [call] on the IO pool, dropped the moment the coroutine is cancelled: a blocking read in `withContext` waits out its own timeout. */
    suspend fun <T> read(call: Call, read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { io.execute { call.cancel() } }   // it can close a socket: never on the caller's thread
        io.execute {
            val answer = try { call.execute().use(read) } catch (t: Throwable) { cont.resumeWithException(t); return@execute }
            cont.resume(answer)
        }
    }

    private val io = Executor { Dispatchers.IO.dispatch(EmptyCoroutineContext, it) }
}

/** A server's list of [T], read to its end and kept to [ModelCatalog.MAX_LISTED]: the rest are dropped one by one, never held together. */
open class CutListSerializer<T>(private val row: KSerializer<T>) : KSerializer<List<T>> {
    private val whole = ListSerializer(row)
    override val descriptor: SerialDescriptor get() = whole.descriptor
    override fun serialize(encoder: Encoder, value: List<T>) = whole.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): List<T> {
        val kept = ArrayList<T>()
        val list = decoder.beginStructure(descriptor)
        while (true) {
            val i = list.decodeElementIndex(descriptor)
            if (i == CompositeDecoder.DECODE_DONE) break
            val one = list.decodeSerializableElement(descriptor, i, row)
            if (kept.size < ModelCatalog.MAX_LISTED) kept += one
        }
        list.endStructure(descriptor)
        return kept
    }
}
