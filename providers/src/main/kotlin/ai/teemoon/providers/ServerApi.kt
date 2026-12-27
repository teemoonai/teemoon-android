// android-first: iOS port pending (1.2.2)
package ai.teemoon.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.Provider.WireFormat

/** One GET that follows no redirect: status and body. */
private typealias Fetch = suspend (url: String, headers: Map<String, String>, timeoutMs: Long) -> Pair<Int, ByteArray>

/**
 * WHICH API A CUSTOM SERVER SPEAKS, and which header its key goes in (the maintainer's call, 2026-12-22): the form asks for an
 * address and a key, never for a format. This is the one place that decides, and three readers take its answer: the form's
 * "connect" and its save check ([ask]), and the address the setup is saved with ([Provider.wireFormatOf], which reads
 * [fromAddress]; every send reads it back from there).
 *
 * The order, first match wins:
 * 1. what the user chose under "advanced" ([chosen]);
 * 2. the address: a path ending `/chat/completions` is chat completions, one ending `/messages` is Messages, Anthropic's own
 *    host is Messages ([fromAddress]);
 * 3. the model list: Anthropic's shape is Messages ([isAnthropicList]);
 * 4. chat completions.
 *
 * WHERE THE KEY GOES. Only to the address the form holds: every request is that base plus `/models`, and none follows a redirect
 * (a 3xx is the answer, and it says nothing). Messages sends `x-api-key`, chat completions `Authorization: Bearer`. A server that
 * refuses the first way as unauthorised is asked once more in the other header, and only while nothing says its API: a provider of the table,
 * or an address that says chat completions, takes its key in that API's own header, and a second ask sent a refused key again for nothing
 * (the review of 2026-12-24). An address known to be Messages is never asked with Bearer. A list that answers the other
 * header counts only when the same list, asked with no key, is not shown: one open to anyone never read the key ([ask]).
 *
 * Hosts with their own catalogue (near.ai, OpenRouter, Grok, Fireworks, NVIDIA) are not asked here ([asks]): their lists and key checks
 * stay their own, near.ai's Messages handling included.
 */
object ServerApi {

    /** What "advanced" saves when the user chose ([Provider.apiChoice]); null is automatic. Words on disk: never renamed. */
    const val CHAT_COMPLETIONS = "chat-completions"
    const val MESSAGES = "messages"

    /** [Provider.apiChoice] read back. A word this build does not know reads as automatic, never as a failed config. */
    fun chosen(raw: String?): WireFormat? = when (raw) {
        CHAT_COMPLETIONS -> WireFormat.OPENAI_CHAT
        MESSAGES -> WireFormat.ANTHROPIC_MESSAGES
        else -> null
    }

    fun raw(api: WireFormat?): String? = when (api) {
        WireFormat.OPENAI_CHAT -> CHAT_COMPLETIONS
        WireFormat.ANTHROPIC_MESSAGES -> MESSAGES
        null -> null
    }

    /** What the address alone says; null when it says nothing. */
    fun fromAddress(endpoint: String): WireFormat? = when {
        Provider.chatPath(endpoint) -> WireFormat.OPENAI_CHAT
        Provider.messagesPath(endpoint) || Provider.isAnthropicHost(Provider.parsedHost(endpoint)) -> WireFormat.ANTHROPIC_MESSAGES
        else -> null
    }

    /** Whether [host] is asked here: an unknown server or Anthropic's own; never one with its own catalogue. */
    fun asks(host: String?): Boolean = when (EndpointModelCatalog.Source.resolve(host)) {
        EndpointModelCatalog.Source.GENERIC, EndpointModelCatalog.Source.ANTHROPIC -> true
        else -> false
    }

    /**
     * A typed address reduced to its base: no `/chat/completions` or `/messages`, no trailing slash, and `/v1` supplied when only a
     * host (and port) was typed. A typed path is a decision, `/messages` at the root included.
     */
    fun base(endpoint: String): String {
        var s = endpoint
        if (s.endsWith("/chat/completions")) s = s.removeSuffix("/chat/completions")
        while (s.endsWith("/")) s = s.dropLast(1)
        // A Messages address's base is what is before `/messages`: the list is asked under it, and the save puts the path back.
        if (Provider.messagesPath(s)) return Provider.baseUrlOf(s) ?: s.dropLast("/messages".length)
        // Nor for a provider whose own address has no path (deepseek; perplexity until 2026-12-23): an edit moved its key and its requests to /v1.
        if (runCatching { java.net.URI(s).path.isNullOrEmpty() }.getOrDefault(false) && !KeyServer.isOwnAddress(s)) s += "/v1"
        return s
    }

    /** The address a setup is saved with, and a send posts to: the base plus the API's own path. */
    fun endpoint(base: String, api: WireFormat): String = base + if (api == WireFormat.ANTHROPIC_MESSAGES) "/messages" else "/chat/completions"

    /**
     * @property api null only when nothing said: no list came back and neither the user nor the address decided.
     * @property authHeaderName the header a chat-completions key was accepted in when it is not Bearer; saved as [Provider.authHeaderName].
     */
    data class Answer(val api: WireFormat?, val authHeaderName: String?, val list: ProbeResult)

    /**
     * Asks [base] for its models with [key]. [known] is what the user chose or the address said; [authHeaderName] the header a saved
     * setup's key goes in, tried first.
     */
    suspend fun ask(
        base: String, key: String, known: WireFormat?, authHeaderName: String? = null,
        fetch: Fetch = EndpointModelCatalog::fetchFollowingNothing,
    ): Answer {
        if (known == WireFormat.ANTHROPIC_MESSAGES) return messages(base, key, fetch)
        var header = authHeaderName
        var (list, shape) = chatList(base, key, header, fetch)
        val swaps = header == null || header.equals(TeemoonHttp.API_KEY_HEADER, ignoreCase = true)   // a header of the setup's own is never traded
        if (list == ProbeResult.Failed(FailureKind.UNAUTHORIZED) && key.isNotBlank() && swaps && known == null) {
            val other = if (header == null) TeemoonHttp.API_KEY_HEADER else null
            val second = chatList(base, key, other, fetch)
            // only a list is an answer: anything else leaves the first refusal standing, and there is no third try with the key.
            // Nor is a list the server shows to anyone: asked once more with no key at all, a server that still lists never read the
            // second header, and the refusal of the first stands. It saved a refused key as a setup that sends in the wrong header,
            // from the form and from "autodetect keys" alike (1.2.2); both ask here, so the guard is here once.
            if (second.first is ProbeResult.Connected && chatList(base, "", null, fetch).first !is ProbeResult.Connected) { list = second.first; shape = second.second; header = other }
        }
        // Messages found by the list: listed once more as a Messages send asks, so what is said about the key is about that header
        if (known == null && shape == WireFormat.ANTHROPIC_MESSAGES) return messages(base, key, fetch)
        return Answer(if (list is ProbeResult.Connected) WireFormat.OPENAI_CHAT else known, header, list)
    }

    /** What an ask says about its key, for the save check. A server with no list at that path, or no answer, says nothing about it. */
    fun verdict(answer: Answer): AddEditProviderModel.SaveKeyCheck = when (val list = answer.list) {
        is ProbeResult.Connected -> AddEditProviderModel.SaveKeyCheck.ACCEPTED
        is ProbeResult.Failed -> when (list.kind) {
            FailureKind.UNAUTHORIZED -> AddEditProviderModel.SaveKeyCheck.REJECTED
            FailureKind.PAYMENT_REQUIRED -> AddEditProviderModel.SaveKeyCheck.NO_CREDIT
            else -> AddEditProviderModel.SaveKeyCheck.UNCHECKED
        }
    }

    /**
     * Whether a list request with no key was REFUSED, which is what makes the same list, answered to a key, say that the key works: any 4xx (google
     * answers 404) but a time-out (408) and a busy server (429). A 5xx, a redirect or no answer proves nothing (the maintainer, 2026-12-27).
     */
    fun refusesWithNoKey(list: ProbeResult?): Boolean = list is ProbeResult.Failed &&
        (list.kind == FailureKind.UNAUTHORIZED || list.kind == FailureKind.FORBIDDEN || list.status.let { it != null && it in 400..499 && it != 408 && it != 429 })

    private suspend fun messages(base: String, key: String, fetch: Fetch) =
        Answer(WireFormat.ANTHROPIC_MESSAGES, null, AnthropicAdapter.listModels(base, key, fetch))

    /** `{base}/models` once, with the key under [header] (null: Bearer), and whose shape the answer has. */
    private suspend fun chatList(base: String, key: String, header: String?, fetch: Fetch): Pair<ProbeResult, WireFormat?> {
        val url = base.trimEnd('/') + "/models"
        if (key.isNotBlank() && !CredentialHeaders.isSendable(key.trim(), url)) return ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED) to null
        val headers = LinkedHashMap<String, String>()
        CredentialHeaders.attach(headers, key, header, url)
        // a server that takes x-api-key may be Anthropic's API, which answers nothing without its version
        if (header.equals(TeemoonHttp.API_KEY_HEADER, ignoreCase = true)) headers["anthropic-version"] = AnthropicAdapter.VERSION
        val (status, body) = try {
            fetch(url, headers, EndpointModelCatalog.PROBE_TIMEOUT_MS)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return ProbeResult.Failed(EndpointModelCatalog.failureKindForTransport(e)) to null
        }
        // Google answers 400 to a key it refuses, and to one of its newer AQ. format in words that name no key. A list request holds
        // nothing else to refuse.
        if (status == 400 && key.isNotBlank() && Provider.parsedHost(base) == GOOGLE_HOST) return ProbeResult.Failed(FailureKind.UNAUTHORIZED) to null
        EndpointModelCatalog.failureKind(status, body, sentKey = key.isNotBlank())?.let { return ProbeResult.Failed(it, status) to null }
        return BoundedAnswer.reading(body.size) { read(body.decodeToString(), base) }
    }

    private fun read(text: String, base: String): Pair<ProbeResult, WireFormat?> {
        val messages = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()?.takeIf(::isAnthropicList)?.let { AnthropicAdapter.page(it, Provider.parsedHost(base)) }
        if (messages != null) return messages to WireFormat.ANTHROPIC_MESSAGES
        val rows = runCatching { EndpointModelCatalog.decode(text) }.getOrNull() ?: return ProbeResult.Failed(FailureKind.BAD_RESPONSE) to null
        return EndpointModelCatalog.connected(rows, base) to WireFormat.OPENAI_CHAT
    }

    private const val GOOGLE_HOST = "generativelanguage.googleapis.com"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Anthropic's list shape: no top-level `object` (OpenAI's says "list"), and at least one row, every one with `type` "model" and no
     * `object`. A list that says both ways is a server that takes either: not this shape, so chat completions.
     */
    fun isAnthropicList(page: JsonObject): Boolean {
        val rows = page["data"] as? JsonArray ?: return false
        return "object" !in page && rows.isNotEmpty() && rows.all { row ->
            row is JsonObject && "object" !in row && (row["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content == "model"
        }
    }
}
