// ports: teemoon/Views/Settings/CloudKeyProviderPickerView.swift (iOS v1.3.0)
package ai.teemoon.app

import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import ai.teemoon.providers.WhereProviderPresentation
import ai.teemoon.providers.presetDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudKeyPickerTest {
    /** Models near.ai set up with its list loaded: see [ai.teemoon.providers.NearAIModelCatalog.tierListSeen] (iOS). */
    init { ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN)) }


    @Test fun everyOfferedPresetBecomesARow() {
        val rows = CloudKeyPicker.rows(Provider.presets)
        assertEquals(Provider.presets.size, rows.size)
        assertEquals(Provider.presets.map { it.name }.toSet(), rows.map { it.presetName }.toSet())
        assertEquals("near.ai first, and anthropic is not offered", listOf("near.ai", "grok", "fireworks", "openrouter", "nvidia", "brave answers"), rows.map { it.title })
    }

    /** Titles are lowercase, like every other title in this app. */
    @Test fun titlesAreLowercase() {
        for (row in CloudKeyPicker.rows(Provider.presets)) assertEquals(row.title.lowercase(), row.title)
    }

    /**
     * Every shipped preset has a caption. A row with no second line next to rows that have one reads as a provider
     * about which nothing is known, which is the opposite of the message — these are the vetted ones.
     */
    @Test fun everyPresetHasACaption() {
        for (row in CloudKeyPicker.rows(Provider.presets)) assertNotNull("${row.presetName} has no caption", row.caption)
    }

    /**
     * The picker's caption is the SHORT one, not the add form's footer. Pinned as a length bound rather than as
     * exact strings: the row caps at two lines, and `presetDescription` runs past that on every preset.
     */
    @Test fun captionsAreShortEnoughForATwoLineRow() {
        for (row in CloudKeyPicker.rows(Provider.presets)) {
            assertTrue("${row.presetName}: ${row.caption!!.length} chars is a paragraph, not a caption", row.caption.length <= 64)
        }
        // …and it really is a different string from the form's, or this test passes by accident.
        val nearAI = Provider.presets.first { it.id == Provider.nearAI.id }
        assertTrue(WhereProviderPresentation.presetCaption(nearAI) != nearAI.presetDescription)
    }

    /**
     * The e2ee tag comes off the preset's own capabilities. The UI never composes trust language (§9.5), so a new
     * claim on this row would have to be a new capability first.
     */
    @Test fun theE2eeTagTracksTheCapability() {
        for (row in CloudKeyPicker.rows(Provider.presets)) {
            val preset = Provider.presets.first { it.name == row.presetName }
            assertEquals(row.presetName, ProviderCapability.END_TO_END_ENCRYPTION in preset.capabilities, row.showsE2EE)
        }
        // near.ai is the one that carries it — if that stops being true the tag is not tracking anything.
        assertTrue(CloudKeyPicker.rows(Provider.presets).any { it.showsE2EE })
    }

    /** No presets left to offer is a STATE, not an error: the copy says where to go instead. */
    @Test fun theEmptyListHasSomewhereToSend() {
        assertTrue(CloudKeyPicker.rows(emptyList()).isEmpty())
        assertTrue(CloudKeyPicker.NOTHING_LEFT.contains("places & keys"))
    }
}
