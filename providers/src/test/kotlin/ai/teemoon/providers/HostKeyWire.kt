// ports: teemoonTests/AddKeysModelTests.swift @ iOS port pending (1.3) (HostKeyWire: answers by host, records what was asked)
package ai.teemoon.providers

import java.io.IOException
import java.net.URI

/**
 * The save check's three surfaces, answered by host with a status; a host with no answer is offline (a thrown
 * IOException). Records every ask as (host, path, key) so a test can say which provider saw which key. Never touches
 * the network.
 */
class HostKeyWire(private val answers: Map<String, Int>) {
    data class Asked(val host: String, val path: String, val key: String)

    val asked = ArrayList<Asked>()
    /** The headers of every Messages-list check (checkKeyStatus), in order: what an Anthropic key's check sent. */
    val keyStatusHeaders = ArrayList<Map<String, String>>()
    /** Every POST of a custom server's key check, url and headers; [wireStatus] answers it (400: taken). */
    val wirePosts = ArrayList<Pair<String, Map<String, String>>>()
    var wireStatus: (String) -> Int = { 400 }
    var wireBody = "{}"

    private fun status(host: String): Int = synchronized(asked) { answers[host] } ?: throw IOException("offline: $host")

    private fun models(base: String, key: String): EndpointModelCatalog.ProbeResult {
        val u = URI("$base/models")
        synchronized(asked) { asked += Asked(u.host, u.path, key) }
        return when (status(u.host)) {
            in 200..299 -> EndpointModelCatalog.ProbeResult.Connected(emptyList())
            // xAI answers a bad key with 400 "incorrect api key", which the probe reads as unauthorized
            400, 401, 403 -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
            402 -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.PAYMENT_REQUIRED)
            else -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)
        }
    }

    val catalog = EndpointProbe.Catalog(
        detectKind = { LocalServerKind.UNKNOWN },
        listOllama = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) },
        listLMStudio = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) },
        liveCatalog = { _, _, _, _ -> error("the save check never lists through the adapters") },
        loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
        validateKey = { key, _ ->
            synchronized(asked) { asked += Asked("openrouter.ai", "/api/v1/auth/key", key) }
            when (status("openrouter.ai")) {
                in 200..299 -> ProviderKeyValidator.ValidationResult.SUCCESS
                401, 403 -> ProviderKeyValidator.ValidationResult.UNAUTHORIZED
                402 -> ProviderKeyValidator.ValidationResult.PAYMENT_REQUIRED
                else -> ProviderKeyValidator.ValidationResult.OTHER_FAILURE
            }
        },
        checkModels = { base, key, _ -> models(base, key) },
        checkAttestation = { url, headers ->
            val u = URI(url)
            synchronized(asked) { asked += Asked(u.host, u.path, headers["Authorization"].orEmpty().removePrefix("Bearer ")) }
            status(u.host)
        },
        // A Messages key's save check: Anthropic's own /v1/models with x-api-key + anthropic-version (never the live fetch here)
        checkKeyStatus = { url, headers ->
            val u = URI(url)
            synchronized(asked) { asked += Asked(u.host, u.path, headers["x-api-key"].orEmpty()); keyStatusHeaders += headers }
            status(u.host)
        },
        checkMessagesKey = { url, _ -> error("no near.ai Messages setup here: $url") },
        // a custom server's chat path after an open list: recorded; 400 = the key is taken, unless [wireStatus] says otherwise
        checkWireKey = { url, headers -> synchronized(wirePosts) { wirePosts += url to headers }; wireStatus(url) to wireBody.toByteArray() },
        // a custom server, asked by "connect" and by its save check (ServerApi's own rules: CustomServerApiWireTest); offline throws, as above
        askServer = { base, key, known, header -> ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header, models(base, key)) },
    )

    companion object {
        /** The one list [answer] gives, whichever way a server is asked for it: the adapters' and a custom server's. */
        fun EndpointProbe.Catalog.listing(answer: (host: String?, base: String, key: String) -> EndpointModelCatalog.ProbeResult) = copy(
            liveCatalog = { host, base, key, _ -> answer(host, base, key) },
            askServer = { base, key, known, header -> ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header, answer(URI(base).host, base, key)) })

        const val OR1 = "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"
        const val OR2 = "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"
        const val XAI = "xai-TESTxTESTxTESTxTEST0123456789abcdefABCDEF0123456789abcdefABCDEF0123456789"
        const val NV = "nvapi-TEST_test-TEST_test-0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJ"
        const val FW = "fw_TESTtestTESTtest0123456789ab"
        const val BSA = "BSATESTtestTESTtest0123456789a"
        const val NEAR = "sk-0123456789abcdef0123456789abcdef"
        /** The kit's anthropic vector (conformance/vendor/keypaste.json `guesses`). */
        const val ANT = "sk-ant-api03-TESTtestTEST_test-0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_testAA"

        val allWork = mapOf("openrouter.ai" to 200, "api.x.ai" to 200, "api.fireworks.ai" to 200, "cloud-api.near.ai" to 200)
    }
}
