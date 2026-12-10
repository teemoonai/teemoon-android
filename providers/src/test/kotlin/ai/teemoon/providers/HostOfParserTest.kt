// Android-only rows (audit 1.2.0 area 2): iOS reads the host with URL(string:).host already (release/1.1.2 8f95a3fa, WhereLocality.swift isNearAI), so there is no iOS test to port
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 1.2.0 area 2 (LOW, armed, also in 1.1.1): `Provider.hostOf` cut the host out of the endpoint by string, so
 * `https://near.ai:443@host.example/v1` read as near.ai while OkHttp connected to host.example — and a saved crafted
 * address collected near.ai's attestation, E2EE and caption. Every classification now reads the host OkHttp would
 * connect to; an address OkHttp cannot parse is neither near.ai nor private.
 */
class HostOfParserTest {
    private fun provider(endpoint: String) = Provider(id = "p", name = "p", endpoint = endpoint, model = "z-ai/glm-5.3-flash")

    // (1) userinfo
    @Test fun theUserinfoFormIsNotNearAI() {
        val p = provider("https://near.ai:443@host.example/v1")
        assertEquals("host.example", Provider.hostOf(p.endpoint))
        assertFalse(p.isNearAI)
        assertFalse(ProviderCapability.END_TO_END_ENCRYPTION in p.capabilities)
        assertFalse(ProviderCapability.ATTESTATION in p.capabilities)
        assertFalse(p.claimsEndToEndEncryption)
        assertFalse(provider("https://cloud-api.near.ai@host.example/v1").isNearAI)
    }

    // (2) a query, fragment or path that ends ".near.ai"
    @Test fun aQueryFragmentOrPathEndingNearAIIsNotNearAI() {
        for (e in listOf(
            "https://evil.example/v1?x=.near.ai",
            "https://evil.example/.near.ai",
            "https://evil.example?x=.near.ai",
            "https://evil.example#.near.ai",
        )) {
            assertFalse(e, provider(e).isNearAI)
            assertEquals(e, "evil.example", Provider.hostOf(e))
        }
    }

    // (3) the private-address forms
    @Test fun thePrivateAddressFormsAreNotPrivate() {
        for (e in listOf(
            "http://192.168.1.5@evil.example/v1",
            "http://localhost@evil.example",
            "http://localhost:80@evil.example/v1",
            "http://192.168.1.5:11434@evil.example/v1",
            "http://evil.example?.local",
            "http://evil.example#.ts.net",
        )) {
            assertFalse(e, provider(e).isSelfHosted)
            assertEquals(e, "evil.example", Provider.hostOf(e))
        }
    }

    @Test fun anUnparseableAddressIsNeitherNearAINorPrivate() {
        for (e in listOf("cloud-api.near.ai/v1", "ftp://cloud-api.near.ai/v1", "http://", "https://exa mple.near.ai/v1", "localhost:11434/v1")) {
            assertEquals(e, "", Provider.hostOf(e))
            assertFalse(e, provider(e).isNearAI)
            assertFalse(e, provider(e).isSelfHosted)
        }
    }

    // Positive controls
    @Test fun realNearAIHostsStillAre() {
        for (e in listOf(
            "https://cloud-api.near.ai/v1/chat/completions",
            "https://cloud-api.near.ai/v1",
            "https://glm-5-3-flash.completions.near.ai/v1",
            "https://near.ai/v1",
            "https://cloud-api.near.ai:443/v1",
            "HTTPS://Cloud-API.NEAR.AI/v1",
        )) assertTrue(e, provider(e).isNearAI)
        assertTrue(Provider.nearAI.isNearAI)
    }

    @Test fun realPrivateHostsStillAre() {
        for (e in listOf(
            "http://10.0.0.5:11434/v1",
            "http://192.168.1.5:1234/v1",
            "http://127.0.0.1:8080/v1",
            "http://localhost:11434/v1",
            "http://mac-studio.local:11434/v1",
            "https://ringzero.tailnet-name.ts.net/v1",
            "http://172.16.4.2/v1",
            "http://100.101.102.103:11434/v1",
            "http://10.0.2.2:11434/v1",
            "http://[::1]:8080/v1",
        )) assertTrue(e, provider(e).isSelfHosted)
        assertFalse(provider("https://api.openai.com/v1").isSelfHosted)
        assertFalse(provider("http://8.8.8.8/v1").isSelfHosted)
    }

    /** The home label and the live-catalog source read the same parsed host. */
    @Test fun theWhereSurfacesReadTheParsedHost() {
        val crafted = provider("https://near.ai:443@host.example/v1")
        assertEquals(null, WhereProviderPresentation.liveCatalogSource(crafted).takeIf { it == EndpointModelCatalog.Source.NEAR_AI })
        assertFalse(WhereProviderPresentation.showsConfidentialityTags(crafted))
        val home = provider("http://localhost:80@evil.example/v1")
        assertEquals(WhereLocality.CLOUD, WhereLocality.of(home))
    }
}
