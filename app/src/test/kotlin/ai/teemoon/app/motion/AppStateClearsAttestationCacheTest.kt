// ports: teemoonTests/CollateralDiskCacheTests.swift (iOS v1.2.1; deletingTheLastNearAIProviderClearsBothFiles, over ProviderStore there;
//        AppState.remove here)
//
//  part 2, over near.ai's SDK since 1.2.2 (docs/SDK_ADOPTION.md, step 5): Intel's and AMD's documents stay on disk only while a
// near.ai setup does. Deleting one of two near.ai setups keeps them; deleting the last takes them. Robolectric (the motion package: its own JVM, never beside
// Paparazzi — a Robolectric test there fails every snapshot after it).
package ai.teemoon.app.motion

import ai.teemoon.app.AppState

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AppStateClearsAttestationCacheTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val kept get() = File(context.noBackupFilesDir, "nearai-kept-documents/${"ab".repeat(32)}")

    /** The scope of every AppState a test built: ended after it, so none of its coroutines resumes inside a later test (final lows). */
    private val built = mutableListOf<kotlinx.coroutines.Job>()
    private fun ownScope() = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob().also { built += it } + kotlinx.coroutines.Dispatchers.Main.immediate)
    @After fun closeStates() { built.forEach { it.cancel() } }

    @Before fun fresh() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** The selection stays on OpenRouter throughout, so no near.ai attestation starts inside the test. */
    @Test fun deletingTheLastNearAIProviderClearsWhatItsChecksKept() {
        val direct = Provider.nearAI.copy(id = "direct", endpoint = "https://glm-5-3-flash.completions.near.ai/v1/chat/completions")
        val router = Provider.openRouter.copy(id = "router")
        val otherRouter = Provider.openRouter.copy(id = "router-2", name = "my openrouter", model = "z-ai/glm-5.3", equippedModels = listOf("z-ai/glm-5.3"))
        ConfigStore(File(context.filesDir, "providers.json")).save(listOf(router, Provider.nearAI, direct, otherRouter), router.id)
        val state = AppState(context, scope = ownScope())
        assertTrue(state.providers.value.count { it.isNearAI } == 2)
        kept.parentFile!!.mkdirs(); kept.writeText("x")

        state.remove(direct.id)
        assertTrue("another near.ai provider is still there", kept.exists())

        state.remove(otherRouter.id)
        assertTrue("not a near.ai provider", kept.exists())

        state.remove(Provider.nearAI.id)
        assertFalse("the last near.ai provider took them", kept.exists())
        assertEquals("the selection never moved", router.id, state.selectedId.value)
    }
}
