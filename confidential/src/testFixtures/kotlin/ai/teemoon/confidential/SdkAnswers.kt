@file:OptIn(SdkClockApi::class)

package ai.teemoon.confidential

import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.NearAIHosts
import ai.teemoon.nearai.SdkClockApi
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.TransportResponse
import ai.teemoon.nearai.TransportStreamingResponse
import ai.teemoon.nearai.VerifiedCaches
import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.verifier.VerifierEngine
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
    val paths: List<String> get() = synchronized(asked) { asked.map { it.removePrefix(NearAIHosts.AMD_KDS) } }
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

/** teemoon's two hardware checks as the app makes them, over [client] at [atSeconds], with what [shelf] keeps from before, or nothing: near.ai's SDK, on [engine] or the installed one. */
fun hardwareAt(client: CollateralHttpClient, atSeconds: Long, shelf: KeptDocuments.Shelf? = null, engine: () -> VerifierEngine? = { NearSdkVerifiers.engine }): NearSdkHardware {
    val clock = FixedClock(Instant.ofEpochSecond(atSeconds)); val caches = VerifiedCaches(clock); val answers = Answers(client)
    val env = { SdkEnvironment(answers, clock = clock, caches = caches, verifierLimits = NearSdkVerifiers.LIMITS, verifierEngine = engine()) }
    return if (shelf == null) NearSdkHardware(env) else NearSdkHardware(env, shelf = shelf)
}

/** teemoon's question to NVIDIA as the app makes it, over [client] at [atSeconds]. */
fun nvidiaAt(client: CollateralHttpClient, atSeconds: Long): NearSdkNvidia {
    val clock = FixedClock(Instant.ofEpochSecond(atSeconds))
    return NearSdkNvidia(SdkEnvironment(Answers(client), clock = clock, caches = VerifiedCaches(clock)))
}
