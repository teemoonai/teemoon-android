// protects: a seeded launch's near.ai catalogue is the fixed /v1/models body, never near.ai's real one (1.2.2), and
// the chip names the seeded model; an instrumented run refuses every live host unless it is the live suite.
package ai.teemoon.app

import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.LiveCatalogStore
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.TeemoonHttp
import ai.teemoon.providers.WhereProviderPresentation
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTestModelsFixtureTest {
    @After fun reset() { NearAIModelCatalog.resetTierCache(); TeemoonHttp.hostGuard = null }

    @Test fun theWhereSheetsRefreshListsTheFixtureAndTheChipNamesItsModel() = runBlocking {
        NearAIModelCatalog.endpointDirectory = ai.teemoon.providers.EndpointDirectory(fetch = { null })   // no host lookup on the wire
        var liveAsked = 0
        val store = LiveCatalogStore(null, list = { _, _, _, _ -> liveAsked++; EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) })
        UiTestModelsFixture.install(store, on = true)
        // what refreshCatalogues does for a near.ai setup
        store.refreshAll(listOf(Provider.nearAI), maxAgeMs = 0, credential = { "uitest-near-key" })
        assertEquals("near.ai was asked for its real list", 0, liveAsked)
        assertEquals(UiTestModelsFixture.NEAR_AI_NAME, WhereProviderPresentation.chipLabel(Provider.nearAI, store))
        // the body's owned_by recorded the tiers, as the live list's does
        assertEquals(NearAIModelCatalog.Confidentiality.PROXIED, NearAIModelCatalog.confidentiality("anthropic/claude-sonnet-5"))
        // every other cloud catalogue is a fixture failure (a refused key), never the wire: C7's "couldn't load models" offline
        assertEquals(EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED),
            store.list(EndpointModelCatalog.Source.FIREWORKS, "https://api.fireworks.ai/inference/v1", "uitest-refused-key", null))
        store.refreshAll(listOf(Provider.fireworks), maxAgeMs = 0, credential = { "k" })
        assertEquals("a cloud catalogue other than near.ai's reached the store's own lister", 0, liveAsked)
        // a private host (the fake server, the Mac's Ollama) is the journey's own server: the store's lister answers it
        store.list(EndpointModelCatalog.Source.GENERIC, "http://10.0.2.2:8080/v1", "", null)
        assertEquals(1, liveAsked)
        // off again: the store's own lister answers near.ai too
        UiTestModelsFixture.install(store, on = false)
        store.refreshAll(listOf(Provider.nearAI), maxAgeMs = 0, credential = { "uitest-near-key" })
        assertEquals(2, liveAsked)
    }

    @Test fun theGuardRefusesALiveHostAndLetsThePrivateOnesThrough() {
        val logged = mutableListOf<String>()
        val guard = NetworkGuard.forRun(live = false, logOnly = false) { logged += it }
        assertNotNull(guard("cloud-api.near.ai"))
        assertNotNull(guard("api.fireworks.ai"))
        for (h in listOf("127.0.0.1", "localhost", "10.0.2.2", "192.168.1.20")) assertNull(h, guard(h))
        assertEquals("each refusal is logged with its host", 2, logged.size); assertTrue(logged[0].contains("cloud-api.near.ai"))
        assertNull(NetworkGuard.forRun(live = true, logOnly = false) { }("cloud-api.near.ai"))
        assertNull("log mode lets it through", NetworkGuard.forRun(live = false, logOnly = true) { }("cloud-api.near.ai"))
    }

    @Test fun theClientsGuardRefusesBeforeTheRequestGoesOn() {
        // the interceptor every TeemoonHttp client carries, over a stand-in chain: a real client runs OkHttp's platform
        // probe, which fails beside Robolectric's and Paparazzi's classes in the full suite
        var proceeded = 0
        val chain = java.lang.reflect.Proxy.newProxyInstance(okhttp3.Interceptor.Chain::class.java.classLoader, arrayOf(okhttp3.Interceptor.Chain::class.java)) { _, m, _ ->
            when (m.name) {
                "request" -> Request.Builder().url("https://cloud-api.near.ai/v1/models").build()
                "proceed" -> { proceeded++; throw java.io.IOException("went on") }
                else -> throw UnsupportedOperationException(m.name)
            }
        } as okhttp3.Interceptor.Chain
        TeemoonHttp.hostGuard = NetworkGuard.forRun(live = false, logOnly = false) { }
        val thrown = runCatching { TeemoonHttp.testHostGuard.intercept(chain) }.exceptionOrNull()
        assertTrue("$thrown", thrown is java.io.IOException && thrown.message!!.contains("[network guard] cloud-api.near.ai"))
        assertEquals("the request went on past the guard", 0, proceeded)
        // no guard (every shipped run): the request goes on untouched
        TeemoonHttp.hostGuard = null
        runCatching { TeemoonHttp.testHostGuard.intercept(chain) }
        assertEquals(1, proceeded)
    }
}
