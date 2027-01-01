@file:OptIn(SdkClockApi::class)

package ai.teemoon.confidential

import ai.near.inference.ErrorCode
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.SdkClock
import ai.near.inference.SdkClockApi
import ai.near.inference.SdkEnvironment
import ai.near.inference.TransportRequest
import ai.near.inference.TransportResponse
import ai.near.inference.TransportStreamingResponse
import ai.near.inference.testing.FixedClock
import ai.near.inference.verifier.VerifierEngine
import java.time.Instant
import java.util.Collections

// near.ai's shared SDK over scripted answers, for this module's tests, the app's and the device tests. Nothing here touches the network.

/** Intel's or AMD's service, scripted: the body and headers of a 200, or a throw ([CollateralHttpException], [Throttled], [java.io.IOException]). */
fun interface CollateralHttpClient {
    suspend fun get(url: String): Pair<ByteArray, Map<String, String>>
}

/** HTTP 429, with the hint a service gives beside it. */
class Throttled(val headers: Map<String, String> = emptyMap()) : Exception("HTTP 429")

/** [client] under the SDK, as a transport. [asked]: every URL asked for, in order. */
class Answers(private val client: CollateralHttpClient) : HttpTransport {
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    /** What AMD was asked for, without its host. */
    val paths: List<String> get() = synchronized(asked) { asked.map { it.removePrefix(DocumentService.AMD_KDS) } }
    fun count(part: String): Int = synchronized(asked) { asked.count { part in it } }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
    override suspend fun send(request: TransportRequest): TransportResponse {
        asked += request.url
        val (body, headers) = try { client.get(request.url) }
            catch (e: CollateralHttpException) { if (e.status < 0) throw java.io.IOException("no response from ${e.host}"); return TransportResponse(e.status, HttpHeaders(), ByteArray(0)) }
            catch (e: Throttled) { return TransportResponse(429, HttpHeaders(e.headers.toList()), ByteArray(0)) }
        // as every transport of the SDK must (HttpTransport, point 6)
        if (body.size > request.maxResponseBytes) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE, mapOf("limit" to request.maxResponseBytes))
        return TransportResponse(200, HttpHeaders(headers.toList()), body)
    }
}

fun underClock(transport: HttpTransport, clock: SdkClock, engine: () -> VerifierEngine? = { NearSdkVerifiers.engine }): () -> SdkEnvironment {
    var made: SdkEnvironment? = null
    return { engine().let { now -> synchronized(clock) { made?.takeIf { it.verifierEngine === now } ?: SdkEnvironment(transport, clock, NearSdkVerifiers.LIMITS, now).also { made = it } } } }
}

/** teemoon's two hardware checks as the app makes them, over [client] at [atSeconds], with what [shelf] keeps from before, or nothing: near.ai's SDK, on [engine] or the installed one. */
fun hardwareAt(client: CollateralHttpClient, atSeconds: Long, shelf: KeptDocuments.Shelf? = null, engine: () -> VerifierEngine? = { NearSdkVerifiers.engine }): NearSdkHardware {
    val clock = FixedClock(Instant.ofEpochSecond(atSeconds)); val answers = Answers(client)
    val env = underClock(answers, clock, engine)
    return if (shelf == null) NearSdkHardware(env) else NearSdkHardware(env, shelf = shelf)
}

/** teemoon's question to NVIDIA as the app makes it, over [client] at [atSeconds]. */
fun nvidiaAt(client: CollateralHttpClient, atSeconds: Long): NearSdkNvidia {
    val clock = FixedClock(Instant.ofEpochSecond(atSeconds))
    return NearSdkNvidia(SdkEnvironment(Answers(client), clock))
}
