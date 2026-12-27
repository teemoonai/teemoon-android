// Android-only (1.2.2, #100): the seeded launch's near.ai /v1/models, a fixed body in place of near.ai's real one.
package ai.teemoon.app

import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.LiveCatalogStore
import ai.teemoon.providers.ModelCatalog
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider

/**
 * Opening the where sheet refreshes the catalogues (AppState.refreshHome → refreshCatalogues), and under ui-testing that
 * fetched near.ai's real /v1/models: the chip and the rows then named whatever near.ai served that day, and an offline
 * journey depended on near.ai being up. A seeded launch serves this body instead, through the same parse as the live
 * one (NearAIModelCatalog.fetchLive: its `owned_by` records the tiers, its `name` is the chip's words), so the rest of
 * the app sees a real-shaped list. Every other CLOUD catalogue (Fireworks, OpenRouter, xAI, NVIDIA, Anthropic, an unknown
 * cloud) is a fixture failure, a refused key, with no wire at all: C7's "couldn't load models" and its "try again" run offline
 * on it (UserJourneysTest), and nothing a journey does reaches a provider's catalogue. A private host (the fake SSE server,
 * the Mac's Ollama) is the journey's own server and is listed by the store as usual. A test that needs a provider's real
 * list belongs to the live suite, which (UiTestSeeding.liveRun) gets the real lists.
 */
internal object UiTestModelsFixture {
    /** The chip's words for near.ai's default model under the fixture: its `name`, lowercased as WhereProviderPresentation.chipLabel draws it. */
    const val NEAR_AI_NAME = "uitest 1214 flash"

    val NEAR_AI_BODY = """
        {"object":"list","data":[
          {"id":"${Provider.nearAI.model}","object":"model","owned_by":"nearai","name":"$NEAR_AI_NAME",
           "pricing":{"prompt":"0.00000015","completion":"0.0000005"},"context_length":1000000},
          {"id":"deepseek-ai/DeepSeek-V4.1-Flash-1017","object":"model","owned_by":"nearai","name":"uitest deepseek flash",
           "pricing":{"prompt":"0.0000003","completion":"0.0000012"},"context_length":128000},
          {"id":"anthropic/claude-sonnet-5","object":"model","owned_by":"anthropic","name":"uitest proxied claude",
           "pricing":{"prompt":"0.000003","completion":"0.000015"},"context_length":200000}
        ]}
    """.trimIndent()

    private var live: (suspend (EndpointModelCatalog.Source, String, String, String?) -> EndpointModelCatalog.ProbeResult)? = null

    /** What every other cloud catalogue answers under the fixture: the key refused, as a provider's 401 reads. */
    val CLOUD_FAILURE = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)

    /** near.ai's list from [NEAR_AI_BODY]; any other cloud source [CLOUD_FAILURE]; a private host as [fallback] lists it. */
    fun lister(fallback: suspend (EndpointModelCatalog.Source, String, String, String?) -> EndpointModelCatalog.ProbeResult):
        suspend (EndpointModelCatalog.Source, String, String, String?) -> EndpointModelCatalog.ProbeResult = { source, base, key, header ->
        val host = runCatching { java.net.URI(base).host }.getOrNull()
        when {
            source == EndpointModelCatalog.Source.NEAR_AI ->
                NearAIModelCatalog.fetchLive(fetch = { NearAIModelCatalog.HttpReply(200, NEAR_AI_BODY) })
                    ?.let { EndpointModelCatalog.ProbeResult.Connected(it) }
                    ?: EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.BAD_RESPONSE)
            host != null && Provider.isPrivateHost(host) -> fallback(source, base, key, header)
            else -> CLOUD_FAILURE
        }
    }

    /** Set either way on a seeded launch (one launch's choice never carries into the next): the fixture [on], else the store's own lister. */
    fun install(store: LiveCatalogStore, on: Boolean) {
        val original = live ?: store.list.also { live = it }
        store.list = if (on) lister(original) else original
    }
}
