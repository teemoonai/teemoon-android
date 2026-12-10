// ports: teemoonTests/ProviderTests.swift (iOS v1.2.0; RetiredNearAIModelHealingTests.aHealOffASealedModelKeepsTheDowngradeAsk,
//        aHealOffAPlainModelAddsNoMark; iOS fix/120-heal-keeps-sealed, red)
//
// Audit 1.2.0 whole-cut LOW (2026-12-09, also in 1.1.1): the launch heal moved a setup off a retired near.ai model a send had
// gone to sealed, but the sealed mark stayed on the retired id. The downgrade ask is keyed on the ACTIVE id being marked, so a
// replacement running outside near.ai's enclaves sent over ordinary TLS with no ask.
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.NearAIModelCatalog.Confidentiality
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderHealing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HealKeepsSealedTest {
    @Before @After fun offline() { NearAIModelCatalog.resetTierCache() }

    private val v4 = "deepseek-ai/DeepSeek-V4-Flash"
    private val v41 = "deepseek-ai/DeepSeek-V4.1-Flash-1017"

    /** The launch heal as AppState.healRetiredNearAIModelsFromLive applies it: the mark is carried before the list is saved. */
    private fun heal(sealed: SealedModels, model: String, served: List<String>): Provider {
        val h = ProviderHealing.healRetiredNearAIModels(listOf(Provider.nearAI.copy(model = model)), served)
        sealed.carry(h.replaced)
        return h.providers.single()
    }

    private fun aHealOffASealedModelKeepsTheDowngradeAsk(case: String, served: List<String>, landsOn: String) {
        NearAIModelCatalog.resetTierCache()
        val sealed = SealedModels(InMemorySealedModelStore())
        sealed.arm(v4)
        val healed = heal(sealed, v4, served)
        assertEquals(case, landsOn, healed.model)
        NearAIModelCatalog.recordTiers(mapOf(landsOn to Confidentiality.TEE_THIRD_PARTY))   // the replacement runs outside near.ai's enclaves
        assertTrue("$case: the move dropped the sealed mark, so no ask", TierDowngrade.owed(healed, sealed.read))
    }

    @Test fun theReviewedSuccessor() = aHealOffASealedModelKeepsTheDowngradeAsk("the reviewed successor", listOf("z-ai/glm-5.3-flash", v41), v41)
    @Test fun thePresetDefault() = aHealOffASealedModelKeepsTheDowngradeAsk("the preset default", listOf("z-ai/glm-5.3-flash", "Qwen/Qwen3.8-27B"), "z-ai/glm-5.3-flash")
    @Test fun theFirstServedModel() = aHealOffASealedModelKeepsTheDowngradeAsk("the first served model", listOf("Qwen/Qwen3.8-27B"), "Qwen/Qwen3.8-27B")

    /** A model never sent sealed gains no mark from a heal. */
    @Test fun aHealOffAPlainModelAddsNoMark() {
        val sealed = SealedModels(InMemorySealedModelStore())
        val healed = heal(sealed, "z-ai/glm-5.2", listOf("z-ai/glm-5.3-flash", "Qwen/Qwen3.8-27B"))
        assertFalse(healed.model.lowercase() in sealed.ids)
        assertTrue(sealed.ids.isEmpty())
    }
}
