// protects: the model each provider starts with, the same on both phones (the maintainer, 2026-12-27): near.ai DeepSeek V4.1 Flash 1214, fireworks
// Kimi K3, nvidia Nemotron 3.5 Lightning; grok, anthropic and openrouter by their rule on the live list. By every way a setup starts, and never
// over a setup already saved.
package ai.teemoon.providers

import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.NearAIModelCatalog.Confidentiality
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class StartingModelsTest {
    @Before fun tiersSeen() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.tierListSeenOverride = true }
    @After fun follow() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.tierListSeenOverride = null }

    private val near = "deepseek-ai/DeepSeek-V4.1-Flash-1214"; private val fire = "accounts/fireworks/models/kimi-k3"; private val nv = "nvidia/nemotron-3.5-lightning-30b-a3b"
    private fun km(id: String, price: String = "", open: Boolean? = true) = KnownModel(id, id, "v", price, contextWindow = "1M", openWeights = open)
    private fun rule(p: Provider) = p.defaultModelRule!!

    @Test fun theDecidedModelsBeforeAListIsRead() =
        assertEquals(listOf(near, fire, nv), listOf(Provider.nearAI, Provider.fireworks, Provider.nvidia).map { it.model })

    /** The iPhone's table, byte for byte: its models are the presets' own, its rules the providers', its lists give the same model. */
    @Test fun theTableBothPhonesReadIsHeld() {
        val bytes = StartingModelsTest::class.java.getResourceAsStream("/startingmodels.json")!!.readBytes()
        assertEquals("648688b90e2e63b1e019b8e5ad9ec714835e2a9e54befe409b09a95da8c0d7f6", java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        val kit = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
        val rows = kit["providers"]!!.jsonArray.map { it.jsonObject }.associateBy { it.s("provider")!! }; assertEquals(setOf("near.ai", "fireworks", "nvidia"), rows.keys)
        fun after(r: JsonObject) = when (val o = r.s("otherwise")) { "mostExpensive" -> ModelDefaultRule.MostExpensive(e2eeOnly = r.s("sealedOnly") == "true"); "strongestOpenWeight" -> ModelDefaultRule.StrongestOpenWeight; else -> error("unknown rule $o") }
        for (r in rows.values) { val p = Provider.presets.single { it.endpoint == r.s("endpoint") }
            assertEquals(r.s("preferred"), p.model); assertEquals(ModelDefaultRule.Preferring(p.model, after(r)), rule(p)) }
        val cases = kit["cases"]!!.jsonArray.map { it.jsonObject }; assertEquals(9, cases.size)
        for (c in cases) { val r = rows.getValue(c.s("provider")!!)
            val list = c["list"]!!.jsonArray.map { it.jsonObject }.map { m -> KnownModel(m.s("id")!!, m.s("id")!!, "v", m.s("price") ?: "", openWeights = m.s("openWeights")?.toBoolean()) }
            assertEquals(c.s("name"), c.s("expect"), ModelDefaultRule.Preferring(c.s("preferred") ?: r.s("preferred")!!, after(r)).resolve(list)) }
    }

    @Test fun theLiveListsRowWinsOverADearerOneAndWithoutItTheRuleTakesOver() {
        val rest = mapOf(Provider.nearAI to "z-ai/glm-5.2", Provider.fireworks to "accounts/fireworks/models/big-9t", Provider.nvidia to "nvidia/huge-550b")
        for ((p, dear) in rest) { val list = listOf(km("$dear-abliterated", "$90/$90"), km(dear, "$9/$9"), km("small-1b", "$0.10/$0.10"))
            assertEquals(p.name, p.model, rule(p).resolve(list + km(p.model, "$0.15/$0.60"))); assertEquals("${p.name}: in the list's own spelling", p.model.uppercase(), rule(p).resolve(list + km(p.model.uppercase())))
            assertEquals("${p.name}: gone from the list", dear, rule(p).resolve(list)) }
        assertEquals("a saved record finds its provider's rule", near, rule(Provider.nearAI.copy(id = "mine")).resolve(listOf(km("z-ai/glm-5.2", "$9/$9"), km(near))))
    }

    @Test fun nearAIsPickCountsOnlyWhileItIsSealed() {
        NearAIModelCatalog.recordTiers(mapOf(near to Confidentiality.PROXIED, "z-ai/glm-5.2" to Confidentiality.TEE_OWN))
        assertEquals("z-ai/glm-5.2", rule(Provider.nearAI).resolve(listOf(km(near, "$9/$9"), km("z-ai/glm-5.2", "$1/$1"))))
    }

    private val lists = mapOf("cloud-api.near.ai" to listOf(km("z-ai/glm-5.2", "$9/$9"), km(near, "$0.15/$0.60")), "api.fireworks.ai" to listOf(km("accounts/fireworks/models/big-9t", "$90/$90"), km(fire)),
        "integrate.api.nvidia.com" to listOf(km("nvidia/huge-550b"), km(nv)), "api.x.ai" to listOf(km("grok-newest", open = false), km(Provider.grok.model, open = false)),
        "openrouter.ai" to listOf(km("a/strong-2t", "$9/$9"), km(Provider.openRouter.model, "$1/$1")))
    private val starts = mapOf("near.ai" to near, "fireworks" to fire, "nvidia" to nv, "grok" to "grok-newest", "openrouter" to "a/strong-2t")
    private val catalog = HostKeyWire(HostKeyWire.allWork).catalog.copy(liveCatalog = { host, _, _, _ -> ProbeResult.Connected(lists.getValue(host!!)) }, checkModels = { base, _, _ -> ProbeResult.Connected(lists.getValue(Provider.parsedHost(base)!!)) })
    private class Setups(vararg had: Provider) : AddKeysModel.Store { val had = had.toList(); val saved = ArrayList<Provider>()
        override fun credential(endpoint: String) = had.firstOrNull { it.endpoint == endpoint }?.let { "an-older-key-0123456789" }
        override fun setup(endpoint: String) = had.firstOrNull { it.endpoint == endpoint }
        override fun connect(preset: Provider, apiKey: String) { saved += preset } }

    @Test fun autodetectStartsThemThere() = runBlocking {
        val store = Setups(); val m = AddKeysModel(catalog).also { it.store = store }
        m.paste("${HostKeyWire.NEAR}\n${HostKeyWire.FW}\n${HostKeyWire.NV}\n${HostKeyWire.XAI}\n${HostKeyWire.OR1}\n"); m.rows.forEach { r -> if (r.choices.isNotEmpty()) m.answer(r.id, KeyChoice.Service(KeyService.NEAR_AI)) }; m.checkAll(); m.readLists()
        assertEquals(starts, m.rows.associate { it.title to m.startingModel(it)?.id }); m.checkAndSave(); assertEquals(starts.values.toSet(), store.saved.map { it.model }.toSet())
        val mine = Provider.nearAI.copy(id = "mine", model = "z-ai/glm-5.3-flash"); val again = AddKeysModel(catalog).also { it.store = Setups(mine) }
        again.paste(HostKeyWire.NEAR); again.answer(0, KeyChoice.Service(KeyService.NEAR_AI)); again.checkAll(); again.decideReplace(0, true); again.readLists(); assertEquals("a saved setup keeps its model", "z-ai/glm-5.3-flash", again.startingModel(again.rows[0])?.id)
    }

    @Test fun theKeyFormStartsThemThereAndAnEditKeepsTheSetups() = runBlocking {
        for (p in listOf(Provider.nearAI, Provider.fireworks, Provider.nvidia, Provider.grok, Provider.openRouter)) {
            val f = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = "a-key-0123456789abcdef", initialPreset = p).also { it.probeCatalog = catalog; it.loadInitialValues() }
            f.probe(userInitiated = true); assertEquals(p.name, starts[p.name.lowercase()], f.model)
            val other = lists.getValue(Provider.parsedHost(p.endpoint)!!).first { it.id != f.model }; f.pickStartingModel(other); f.probe(userInitiated = true); assertEquals("${p.name}: the user's pick stays", other.id, f.model)
        }
        val saved = Provider.grok.copy(id = "mine"); val e = AddEditProviderModel(AddEditProviderModel.Mode.Edit(saved)).also { it.probeCatalog = catalog; it.loadInitialValues() }
        e.probe(userInitiated = true); assertEquals("a saved setup keeps its model", Provider.grok.model, e.model)
    }
}
