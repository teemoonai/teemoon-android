// ports: teemoonTests/WherePresentationTests.swift (iOS v1.3.0; theChipShowsTheCataloguesNameWhenThereIsOne, UI audit ),
//        plus an Android case over a real LiveCatalogStore: near.ai's saved /models row names the chip.
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhereChipLabelTest {

    @get:Rule val tmp = TemporaryFolder()

    /**
     * UI audit (iOS, 2026-10-25): the chip read "glm-5p3-flash". It shows the name the provider's own catalogue
     * gave the model (saved by LiveCatalogStore), else the id as before; a phone model keeps its own name.
     */
    @Test fun theChipShowsTheCataloguesNameWhenThereIsOne() {
        val fireworks = Provider(id = "fw", name = "fireworks", endpoint = "https://api.fireworks.ai/inference/v1",
            model = "accounts/fireworks/models/glm-5p3-flash")
        assertEquals("glm-5.3 flash", WhereProviderPresentation.modelLabel(fireworks, catalogName = "GLM-5.3 Flash"))
        assertEquals(WhereProviderPresentation.modelLabel(fireworks), WhereProviderPresentation.modelLabel(fireworks, catalogName = "  "))
        val phone = Provider.local(LocalModelCatalog.all[0])
        assertEquals(WhereProviderPresentation.modelLabel(phone), WhereProviderPresentation.modelLabel(phone, catalogName = "something else"))
    }

    /**
     * : Android's chip read "glm-5.3-flash" next to iOS's "glm 5.3 flash · near.ai". The name is whatever
     * near.ai's /models answered (`name`, saved by the store), matched to the setup's id case-insensitively — no table.
     */
    @Test fun nearAIsChipReadsTheNameItsModelsListGave() {
        val store = LiveCatalogStore(tmp.newFolder())
        val p = Provider.nearAI
        // before near.ai has answered once there is no served name to show: the key form's name for it (AddFormsParityReviewTest), not the raw id
        assertEquals("deepseek v4.1 flash 1214", WhereProviderPresentation.chipLabel(p, store))
        val served = "DeepSeek V4.1 Flash (1214)"   // stands in for near.ai's own `name` field; any served name is shown, lowercased
        store.record(listOf(KnownModel(id = p.model.uppercase(), displayName = served, vendor = "z-ai", price = "")), p, "")
        assertEquals(served.lowercase(), WhereProviderPresentation.chipLabel(p, store))
    }
}
