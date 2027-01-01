// AppState.heal() runs the launch repairs in iOS ProviderStore's order, each on the list the step before left (iOS
// ProviderStore.swift init, ~327-340, same at the ports.json baseline). Android once computed both duplicate merges on the SAME
// list: a home server saved twice got two merge sentences for one duplicate, and when the endpoint duplicate and the machine
// duplicate sat on different records the machine merge's list overwrote the endpoint merge, so the endpoint duplicate survived,
// was merged again next launch, and the notice repeated.
//
// Flags-before-labels is NOT observable here: healSelfHostedKeyFlags only flips requiresAPIKey, and healAutoLabels reads neither
// that flag nor anything the flag heal changes, so either order gives the same list. The order is kept as iOS has it, uncovered.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.ConfigLoad
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class HealOrderTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val configFile get() = File(context.filesDir, "providers.json")
    private val merged = Regex("teemoon merged")

    @Before fun fresh() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        configFile.delete()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** What the old add form saved for a keyless box: requiresAPIKey true with no key stored. */
    private fun home(id: String, model: String) = Provider(id = id, name = "ollama", endpoint = "https://box.ts.net:11434/v1", model = model,
        requiresAPIKey = true, equippedModels = listOf(model))

    private fun saved() = (ConfigStore(configFile).load() as ConfigLoad.Ok).snapshot.providers

    @Test fun aHomeServerSavedTwiceIsOneMergeAndOneSentence() {
        ConfigStore(configFile).save(listOf(home("h1", "gemma4:e4b"), home("h2", "qwen3.5:4b")), "h1")
        val notice = AppState(context).mergeNotice.value!!
        assertEquals("one duplicate, one sentence: $notice", 1, merged.findAll(notice).count())
        assertEquals(1, saved().size)
        assertEquals(listOf("gemma4:e4b", "qwen3.5:4b"), saved().single().equipped)
    }

    @Test fun anEndpointDuplicateAndAMachineDuplicateOnDifferentRecordsAreBothMergedInOneLaunch() {
        val router = Provider.openRouter.copy(id = "r1", equippedModels = listOf(Provider.openRouter.model))
        val routerAgain = Provider.openRouter.copy(id = "r2", name = "my openrouter", model = "z-ai/glm-5.3", equippedModels = listOf("z-ai/glm-5.3"))
        ConfigStore(configFile).save(listOf(router, home("h1", "gemma4:e4b"), routerAgain, home("h2", "qwen3.5:4b")), "r1")
        val first = AppState(context)
        val notice = first.mergeNotice.value!!
        assertEquals("both merges said, once each: $notice", 2, merged.findAll(notice).count())
        assertEquals(2, saved().size)
        val healed = configFile.readText()

        // the next launch has nothing left to merge: no rewrite, and the pending notice is the same text, not extended
        val second = AppState(context)
        assertEquals(notice, second.mergeNotice.value)
        assertEquals(healed, configFile.readText())
    }
}
