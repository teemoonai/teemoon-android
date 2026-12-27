// ports: teemoon/Providers/Adapters/AnthropicAdapter.swift @ iOS port pending (1.2.2)
//        (spec: teemoon-ios docs/ANTHROPIC_MESSAGES.md §2, §7)
//
// Anthropic's model list: `GET {base}/models?limit=1000`, paged with `after_id = last_id` while `has_more`, sent with the same
// x-api-key and anthropic-version as a Messages request. The models are whatever the live list answers: no compiled catalogue.
// The list carries no price: ListPriceSnapshot fills it for this host or it stays blank (the honest-blank rule, §7).
package ai.teemoon.providers

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URLEncoder
import java.time.Instant

object AnthropicAdapter {

    /** The `anthropic-version` every request to Anthropic's API carries (the Messages request reads the same constant). */
    const val VERSION = "2026-10-21"

    /** A runaway `has_more` stops here; one page of 1000 is the expected case. */
    const val MAX_PAGES = 20

    private val json = Json { ignoreUnknownKeys = true }

    /** `anthropic-version` beside the key. Never `Authorization: Bearer` (the docs' example uses it; teemoon sends x-api-key, §10.3). */
    fun headers(apiKey: String, to: String? = null): Map<String, String> {
        val h = linkedMapOf("anthropic-version" to VERSION)
        val key = CredentialHeaders.checked(apiKey, to)
        if (key.isNotEmpty()) h["x-api-key"] = key
        return h
    }

    suspend fun listModels(
        baseUrl: String,
        apiKey: String,
        fetch: suspend (url: String, headers: Map<String, String>, timeoutMs: Long) -> Pair<Int, ByteArray>,
    ): EndpointModelCatalog.ProbeResult =
        // every page is one answer: twenty slow ones held a key's row for minutes
        withTimeoutOrNull(BoundedAnswer.DEADLINE_MS) { pages(baseUrl, apiKey, fetch) } ?: EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)

    private suspend fun pages(
        baseUrl: String,
        apiKey: String,
        fetch: suspend (url: String, headers: Map<String, String>, timeoutMs: Long) -> Pair<Int, ByteArray>,
    ): EndpointModelCatalog.ProbeResult {
        if (apiKey.isNotBlank() && !CredentialHeaders.isSendable(apiKey.trim(), baseUrl)) return EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
        val models = ArrayList<KnownModel>()
        var after: String? = null
        val host = Provider.parsedHost(baseUrl)
        repeat(MAX_PAGES) {
            val (status, data) = try {
                fetch(pageUrl(baseUrl, after), headers(apiKey, baseUrl), EndpointModelCatalog.PROBE_TIMEOUT_MS)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                return EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.failureKindForTransport(e))
            }
            EndpointModelCatalog.failureKind(status, data, sentKey = apiKey.isNotBlank())?.let { return EndpointModelCatalog.ProbeResult.Failed(it, status.takeIf { after == null }) }   // a later page's says nothing of the list
            val page = BoundedAnswer.reading(data.size) { runCatching { json.parseToJsonElement(data.decodeToString()) as? JsonObject }.getOrNull() }
                ?: return EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.BAD_RESPONSE)
            // a server that takes Messages and lists the openai way: its rows are read as that list's are, one page
            if (!Provider.isAnthropicHost(host) && !ServerApi.isAnthropicList(page))
                return BoundedAnswer.reading(data.size) { runCatching { EndpointModelCatalog.connected(EndpointModelCatalog.decode(data.decodeToString()), baseUrl) }.getOrDefault(done(emptyList())) }
            models += BoundedAnswer.reading(data.size) { rows(page, host) } ?: return EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.BAD_RESPONSE)
            val last = page.str("last_id")?.takeIf(ModelCatalog::isPlainId)   // it goes into the next address
            if ((page["has_more"] as? JsonPrimitive)?.booleanOrNull != true || last == null || last == after || models.size >= ModelCatalog.MAX_LISTED) return done(models)
            after = last
        }
        return done(models)
    }

    private fun rows(page: JsonObject, host: String?): List<KnownModel>? = (page["data"] as? JsonArray)?.take(ModelCatalog.MAX_LISTED)?.mapNotNull { (it as? JsonObject)?.let { m -> knownModel(m, host) } }

    /** One page in Anthropic's shape, as a list of its own. */
    fun page(page: JsonObject, host: String?): EndpointModelCatalog.ProbeResult = done(rows(page, host).orEmpty())

    private fun done(models: List<KnownModel>) =
        if (models.isEmpty()) EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.BAD_RESPONSE)
        else EndpointModelCatalog.ProbeResult.Connected(models.take(ModelCatalog.MAX_LISTED))

    fun pageUrl(baseUrl: String, after: String?): String =
        baseUrl.trimEnd('/') + "/models?limit=1000" + (after?.let { "&after_id=" + URLEncoder.encode(it, "UTF-8") } ?: "")

    /** null for a retired model: it is never requested. A deprecated one still lists. */
    fun knownModel(m: JsonObject, host: String?): KnownModel? {
        val id = m.str("id")?.takeIf(ModelCatalog::isPlainId) ?: return null
        // "active" | "deprecated" | "retired", as a string or `{ "status": … }`; read loosely, never fatal.
        val lifecycle = m.str("lifecycle") ?: (m["lifecycle"] as? JsonObject)?.str("status")
        if (lifecycle == "retired") return null
        val caps = m["capabilities"] as? JsonObject
        val anthropics = Provider.isAnthropicHost(host)
        val set = linkedSetOf(ModelCapability.TOOLS)
        if (caps.supported("image_input")) set += ModelCapability.VISION
        // Adaptive thinking only: the Messages body sends `thinking: {type: adaptive}` for this bit and nothing else.
        val adaptive = ((caps?.get("thinking") as? JsonObject)?.get("types") as? JsonObject).supported("adaptive")
        if (adaptive) set += ModelCapability.THINKING
        return KnownModel(
            id = id,
            displayName = m.str("display_name")?.takeIf { it.isNotBlank() && ModelCatalog.isPlainId(it) } ?: ModelCatalog.displayName(id),
            // another server's Messages list can hold any vendor's models, and says less about them: unknown stays unknown
            vendor = if (anthropics) "anthropic" else ModelCatalog.familyVendor(ModelCatalog.slug(id)) ?: ModelCatalog.vendorLabel(id),
            price = ListPriceSnapshot.price(host, id),
            contextWindow = ModelCatalog.contextLabel(m.int("max_input_tokens")),
            created = m.str("created_at")?.let { runCatching { Instant.parse(it) }.getOrNull() },
            capabilities = set.takeIf { anthropics || caps != null },
            maxOutputTokens = m.int("max_tokens"),
            inputModalities = if (ModelCapability.VISION in set) listOf("text", "image") else listOf("text"),
            openWeights = false.takeIf { anthropics },
        )
    }

    private fun JsonObject?.supported(key: String): Boolean =
        ((this?.get(key) as? JsonObject)?.get("supported") as? JsonPrimitive)?.booleanOrNull == true

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.intOrNull
}
