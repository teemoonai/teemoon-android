// ports: teemoonTests/KeyProvidersTests.swift @ iOS port pending (1.2.2) (KeyProviderTableTests)
// ports: teemoonTests/KeyServerRequestTests.swift @ iOS port pending (1.2.2) (KeyServerEditFormTests)
//
// protects: "a key goes only to its own provider's address, over https" (the maintainer's rules, 2026-12-22). The table says where a
// pasted key is sent, so it is held to conformance/vendor/keyproviders.json (a source per entry), and each of its addresses to the
// check, the chat and the edit form that use it.
package ai.teemoon.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyProviderTableTest {
    private val bytes by lazy { javaClass.getResourceAsStream("/keyproviders.json")!!.readBytes() }
    private val kit by lazy { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.all(k: String) = this[k]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.words(k: String) = this[k]!!.jsonArray.map { it.jsonPrimitive.content }
    private fun start(o: JsonObject) = KeyStart(o.s("prefix")!!, mapOf("any" to KeyStart.Body.ANY, "alnum" to KeyStart.Body.ALNUM, "alnum+digit" to KeyStart.Body.ALNUM_WITH_DIGIT).getValue(o.s("body")!!))

    @Test fun theTableIsTheFixtures() {
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("the shared file, byte for byte", "f935b64d24dc163c0c4b824283269d303aebc44acc062d44987180541f6da6f5", sha)
        assertEquals("0.3.0", kit.s("kitVersion"))
        assertEquals(63, KeyProviderTable.servers.size)
        assertEquals(kit.s("openAIMarker"), KeyProviderTable.OPEN_AI_MARKER)
        assertEquals(kit.all("providers").map { p ->
            KeyServer(p.s("label")!!, p.words("names"), p.words("spoken"), p.all("prefixes").map(::start), p.all("addresses").map { KeyServer.Address(it.s("region"), it.s("base")!!) }, p.s("wire") == "anthropic", p.s("onlyItsPrefixes") == "true")
        }, KeyProviderTable.servers)
        assertEquals(kit.all("never_a_chat_key").map { Triple(start(it), it.s("label"), it.s("why")) }, KeyProviderTable.neverChat.map { Triple(it.prefix, it.label, it.why.word) })
        assertEquals(kit.all("presetSpoken").map { it.s("service") to it.words("spoken") }, KeyProviderTable.presetSpoken.map { (s, w) -> s.word to w })
        assertEquals(kit.words("compatibleWords"), KeyProviderTable.compatibleWords)
        val spoken = KeyProviderTable.servers.flatMap { it.spoken } + KeyProviderTable.presetSpoken.flatMap { it.second }
        assertEquals("a name is one provider's", spoken.size, spoken.toSet().size)
        assertTrue(spoken.all { it == it.lowercase() && it.isNotEmpty() })
        assertTrue(kit.all("spokenLeftOut").none { it.s("word") in spoken })
        assertTrue("opencode's address is unconfirmed", KeyProviderTable.servers.none { s -> "opencode" in s.label || s.addresses.any { "opencode" in it.base } })
    }

    // protects: "a key goes only to its own provider's address": the addresses found wrong or missing on 2026-12-23, by name
    @Test fun theAddressesCorrectedOn20261223() {
        fun base(name: String) = KeyServer.named(name)!!.addresses.map { it.base }
        assertEquals(listOf("https://api.perplexity.ai/v1"), base("PERPLEXITY_API_KEY"))
        for (name in listOf("COHERE_API_KEY", "CO_API_KEY")) assertEquals(listOf("https://api.cohere.ai/compatibility/v1"), base(name))
        assertEquals(listOf("https://api.deepinfra.com/v1/openai"), base("DEEPINFRA_API_KEY"))
        assertTrue("https://api.minimax.cn/anthropic/v1" in base("MINIMAX_API_KEY"))
    }

    @Test fun noNamePrefixLabelOrHostIsTwoProviders() {
        val servers = KeyProviderTable.servers
        val names = servers.flatMap { it.names } + KeyPaste.names.keys
        assertEquals(names.size, names.toSet().size); assertTrue(names.all { it == it.uppercase() })
        val prefixes = servers.flatMap { it.prefixes }.map { it.prefix } + KeyProviderTable.neverChat.map { it.prefix.prefix } + KeyPrefix.table.map { it.first }
        assertEquals(prefixes.size, prefixes.toSet().size)
        val hosts = servers.flatMap { it.addresses }.map { it.host } + KeyService.entries.mapNotNull { it.host }
        assertEquals("brave's two services share one host; nothing else does", hosts.size - 1, hosts.toSet().size)
        val labels = servers.map { it.label } + KeyService.entries.map { it.displayName }
        assertEquals(labels.size, labels.toSet().size)
    }

    // protects: "the near.ai key goes only to a verified gateway" (security review, 2026-12-23): an address typed with the host's trailing dot was
    // some other server's, and its key went out plain, unverified and unsealed
    @Test fun aHostWithATrailingDotIsTheSameHost() {
        for (host in listOf("cloud-api.near.ai.", "CLOUD-API.NEAR.AI.", "near.ai.", "near.ai")) assertTrue(host, Provider.isNearAIHost(host))
        for (host in listOf("evilnear.ai", "near.ai.evil.com", "near.ai.evil.com.")) assertFalse(host, Provider.isNearAIHost(host))
        val typed = Provider(id = "t", name = "t", endpoint = "https://cloud-api.near.ai./v1", model = "m")
        assertTrue("sealed as near.ai's", typed.isNearAI && ProviderCapability.ATTESTATION in typed.capabilities)
        val refused = runCatching { okhttp3.OkHttpClient.Builder().addInterceptor(NearKeyWire.noKeyToNear).addInterceptor { error("a key left for near.ai") }.build()
            .newCall(okhttp3.Request.Builder().url("https://cloud-api.near.ai./v1/models").header("Authorization", "Bearer k").build()).execute() }.exceptionOrNull()
        assertTrue("$refused", refused is java.io.IOException)
    }

    /** Several addresses end in /openai, /api/paas/v4 or nothing. What is saved, listed and sent to is exactly the base. */
    @Test fun everyAddressIsKeptByItsSetupItsCheckAndItsEditForm() {
        for (server in KeyProviderTable.servers) for (address in server.addresses) {
            val what = "${server.label} ${address.region}"
            assertTrue(what, address.base.startsWith("https://") && !address.base.endsWith("/"))
            assertEquals(what, address.host, Provider.parsedHost(address.base))
            val setup = server.destination(address).provider()
            assertEquals(what, address.base + if (server.messages) "/messages" else "/chat/completions", setup.endpoint)
            assertEquals(what, setup.endpoint, setup.chatCompletionsUrl); assertEquals(what, address.base, setup.openAIBaseUrl)
            assertEquals(what, if (server.messages) Provider.WireFormat.ANTHROPIC_MESSAGES else Provider.WireFormat.OPENAI_CHAT, setup.wireFormat)
            assertTrue(what, setup.name.lowercase() == server.label && setup.requiresAPIKey && setup.authHeaderName == null)
            // deepseek has no path: the form added /v1 on edit, and moved the key and every request (2026-12-22)
            assertEquals(what, address.base, SaveKeyProbe.base(setup.endpoint))
            val form = AddEditProviderModel(AddEditProviderModel.Mode.Edit(setup.copy(id = "s", model = "m"))).apply { loadInitialValues() }
            assertEquals(what, setup.endpoint, form.savedEndpoint); assertEquals(what, address.base, form.probeBaseURL)
        }
        assertEquals("https://llm.acme.example/v1", ServerApi.base("https://llm.acme.example"))
        assertFalse(KeyServer.isOwnAddress("https://llm.acme.example"))
    }
}
