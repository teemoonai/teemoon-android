package ai.teemoon.confidential

import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.Collections

/**
 * A stand-in for the network under a near.ai send, for tests: [client]'s interceptors answer. There is no TLS, so it reports the key each
 * request was pinned to ([pins], in order; null for none); a real refusal is NearWireTest's, over a real server with two keys.
 */
class StubWire(private val client: OkHttpClient) {
    val pins: MutableList<String?> = Collections.synchronizedList(ArrayList())
    val wire = NearWire(object : HttpTransport {
        private suspend fun answer(request: TransportRequest): Pair<Call, Response> = withContext(Dispatchers.IO) {
            pins += request.pinnedSpkiSha256?.toHex()
            val b = Request.Builder().url(request.url); for ((k, v) in request.headers) b.header(k, v)
            client.newCall(b.method(request.method, request.body?.toRequestBody("application/json".toMediaType())).build()).let { it to it.execute() }
        }
        private fun headers(r: Response) = HttpHeaders((0 until r.headers.size).map { r.headers.name(it) to r.headers.value(it) } + listOfNotNull(r.body.contentType()?.let { "Content-Type" to "$it" }))
        override suspend fun send(request: TransportRequest): TransportResponse =
            answer(request).second.use { TransportResponse(it.code, headers(it), it.body.bytes(), request.pinnedSpkiSha256) }
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
            val (call, r) = answer(request); val source = r.body.source()
            return TransportStreamingResponse(r.code, headers(r), flow { coroutineScope {
                // as the real transport: the reader's end cancels the call, and with it a read in progress
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
                try { while (!source.exhausted()) emit(source.buffer.readByteArray()) } finally { watcher.cancel() }
            } }.flowOn(Dispatchers.IO), request.pinnedSpkiSha256, onClose = { call.cancel(); r.close() })
        }
    })
}
