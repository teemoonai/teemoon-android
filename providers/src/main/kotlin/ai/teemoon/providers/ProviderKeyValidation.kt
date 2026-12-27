// ports: teemoon/Providers/ProviderKeyValidator.swift (iOS v1.3.0; validate; the URLs and enums are ProviderKeyValidator.kt)
package ai.teemoon.providers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Brave web-search endpoint used to validate a subscription token. */
const val BRAVE_WEB_SEARCH_URL = "https://api.search.brave.com/res/v1/web/search"

private val validatorClient: OkHttpClient by lazy { TeemoonHttp.builder().addInterceptor(NearKeyWire.noKeyToNear).callTimeout(10, TimeUnit.SECONDS).build() }

/** GET with headers → HTTP status. Throws on transport failure. The production seam is OkHttp. */
typealias StatusFetch = suspend (url: String, headers: Map<String, String>) -> Int

/** The same with the start of the answer's body, for a check whose status alone does not say whose fault it was. */
typealias AnswerFetch = suspend (url: String, headers: Map<String, String>) -> Pair<Int, ByteArray>

val liveStatusFetch: StatusFetch = { url, headers ->
    withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).get(); headers.forEach { (k, v) -> b.header(k, v) }
        // a Messages key's save check (x-api-key) follows no redirect ([TeemoonHttp.forHeaders]): a 3xx is its answer
        TeemoonHttp.forHeaders(validatorClient, headers.keys).newCall(b.build()).let { call -> BoundedAnswer.read(call) { it.code } }
    }
}

/**
 * POST `{}` → HTTP status and the body's first [ANSWER_BYTES]: a custom server's key check (#211), and the request [NearKeyWire.messages] makes of a verified gateway for a near.ai
 * Messages key (D3, the maintainer's process: pm's call, 2026-12-18; review N2): near.ai's `/v1/models` answers any key, so it vouched for
 * nothing; its `/v1/messages` reads the key first, and a body with no `model` and no `messages` is a 400 for a key it accepts, so nothing is
 * billed. Never follows a redirect, whatever the headers: a 3xx is the answer.
 */
val liveMessagesKeyCheck: AnswerFetch = { url, headers ->
    withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).post("{}".toRequestBody("application/json".toMediaType())); headers.forEach { (k, v) -> b.header(k, v) }
        validatorClient.newBuilder().followRedirects(false).followSslRedirects(false).build().newCall(b.build()).let { call -> BoundedAnswer.read(call) { r ->
            // a body that breaks off takes nothing from the status
            r.code to runCatching { r.body.source().let { it.request(ANSWER_BYTES); it.buffer.readByteArray(minOf(it.buffer.size, ANSWER_BYTES)) } }.getOrDefault(ByteArray(0))
        } }
    }
}

/** As much of an answer as [EndpointModelCatalog.saysKeyIsBad] reads; a longer one is no error message. */
private const val ANSWER_BYTES = 8192L

/** Performs a lightweight authenticated request against the endpoint and maps the HTTP status to a result. */
suspend fun ProviderKeyValidator.validate(key: String, endpoint: ProviderKeyValidator.Endpoint, fetch: StatusFetch = liveStatusFetch): ProviderKeyValidator.ValidationResult {
    if (!CredentialHeaders.isSendable(key)) return ProviderKeyValidator.ValidationResult.UNAUTHORIZED
    val (url, headers) = when (endpoint) {
        ProviderKeyValidator.Endpoint.BRAVE_SEARCH -> "$BRAVE_WEB_SEARCH_URL?q=test&count=1" to mapOf("X-Subscription-Token" to key)
        ProviderKeyValidator.Endpoint.OPEN_ROUTER -> ProviderKeyValidator.OPEN_ROUTER_AUTH_KEY_URL to mapOf("Authorization" to "Bearer $key")
    }
    val status = try { fetch(url, headers) } catch (e: CancellationException) { throw e } catch (_: Exception) { return ProviderKeyValidator.ValidationResult.OTHER_FAILURE }
    return when (status) {
        200 -> ProviderKeyValidator.ValidationResult.SUCCESS
        401, 403 -> ProviderKeyValidator.ValidationResult.UNAUTHORIZED
        402 -> ProviderKeyValidator.ValidationResult.PAYMENT_REQUIRED
        429 -> ProviderKeyValidator.ValidationResult.RATE_LIMITED
        else -> ProviderKeyValidator.ValidationResult.OTHER_FAILURE
    }
}
