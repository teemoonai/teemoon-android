// Android-only (1.2.2, security review 2026-12-22): what a seeded launch's key forms ask, in place of the live wire.
package ai.teemoon.app

import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.ModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.ServerApi

/**
 * A journey's key is a stand-in ("uitest-near-key"), and a stand-in must never reach a real provider. A seeded launch had
 * replaced one check only, near.ai's on save, and only when the journey asked (`seed_near_key_check`): the send-time key card,
 * "autodetect keys" and every other provider's form asked the live wire with whatever was typed.
 *
 * Under ui-testing every key check and model list those screens ask (AppState.probeCatalog) is answered here, with no wire, for
 * any host that is not private: the key refused, as a provider answers a stand-in (near.ai's save check: the seeded status, when
 * a journey gave one), and the lists as [UiTestModelsFixture] serves the where sheet's. A private host (the fake SSE server, the
 * Mac's Ollama) is the journey's own server and is asked as usual. The live suite (UiTestSeeding.liveRun) uses real keys on
 * purpose and keeps the live wire; only a seeded near.ai status applies there, as before.
 */
internal object UiTestKeyWire {
    /** What a provider answers a key it does not know. */
    const val REFUSED = 401

    private fun own(url: String?): Boolean = url?.let { Provider.parsedHost(it) }?.let { Provider.isPrivateHost(it) } ?: false

    fun catalog(live: EndpointProbe.Catalog, nearStatus: Int?, liveRun: Boolean): EndpointProbe.Catalog {
        if (liveRun) return if (nearStatus == null) live else live.copy(checkAttestation = { _, _ -> nearStatus })
        val lists = UiTestModelsFixture.lister { source, base, key, header -> ModelCatalog.liveCatalog(source, base, key, header) }
        return live.copy(
            liveCatalog = { host, base, key, header -> if (own(base)) live.liveCatalog(host, base, key, header) else lists(EndpointModelCatalog.Source.resolve(host), base, key, header) },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.UNAUTHORIZED },
            checkModels = { base, key, header -> if (own(base)) live.checkModels(base, key, header) else UiTestModelsFixture.CLOUD_FAILURE },
            checkAttestation = { url, headers -> if (own(url)) live.checkAttestation(url, headers) else nearStatus ?: REFUSED },
            checkKeyStatus = { url, headers -> if (own(url)) live.checkKeyStatus(url, headers) else REFUSED },
            checkMessagesKey = { url, headers -> if (own(url)) live.checkMessagesKey(url, headers) else REFUSED },
            checkWireKey = { url, headers -> if (own(url)) live.checkWireKey(url, headers) else REFUSED to ByteArray(0) },
            askServer = { base, key, known, header -> if (own(base)) live.askServer(base, key, known, header) else ServerApi.Answer(known, header, UiTestModelsFixture.CLOUD_FAILURE) },
        )
    }
}
