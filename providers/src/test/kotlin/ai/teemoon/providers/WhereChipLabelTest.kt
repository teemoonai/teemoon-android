// ports: teemoonTests/WherePresentationTests.swift (iOS v1.2.1; theChipShowsTheCataloguesNameWhenThereIsOne, UI audit #5),
//        plus an Android case over a real LiveCatalogStore: near.ai's saved /models row names the chip (backlog #45).
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhereChipLabelTest {

    @get:Rule val tmp = TemporaryFolder()

    /**
     * UI audit #5 (iOS, 2026-10-25): the chip read "glm-5p3-flash". It shows the name the provider's own catalogue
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
     * Backlog #45: Android's chip read "glm-5.3-flash" next to iOS's "glm 5.3 flash · near.ai". The name is whatever
     * near.ai's /models answered (`name`, saved by the store), matched to the setup's id case-insensitively — no table.
     */
    @Test fun nearAIsChipReadsTheNameItsModelsListGave() {
        val store = LiveCatalogStore(tmp.newFolder())
        val p = Provider.nearAI
        // before near.ai has answered once there is no name to show: the id, as before
        assertEquals(WhereProviderPresentation.modelLabel(p), WhereProviderPresentation.chipLabel(p, store))
        val served = "GLM 5.3 Flash"   // stands in for near.ai's own `name` field; any served name is shown, lowercased
        store.record(listOf(KnownModel(id = p.model.uppercase(), displayName = served, vendor = "z-ai", price = "")), p, "")
        assertEquals(served.lowercase(), WhereProviderPresentation.chipLabel(p, store))
    }
}
