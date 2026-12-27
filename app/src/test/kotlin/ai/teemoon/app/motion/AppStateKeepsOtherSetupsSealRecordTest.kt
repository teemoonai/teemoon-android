// android-side ( round 2, review N3; iOS port pending (1.2.2)).
//
// D2 (the maintainer's process: 2026-12-18): deleting a near.ai setup never wipes another setup's seal record. AppState.remove
// cleared `nearai.sealedModels` on ANY near.ai delete, so deleting a second near.ai setup let the first one's sealed model go plain with
// no ask. Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AppState
import ai.teemoon.confidential.SealedModels
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.Provider
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class AppStateKeepsOtherSetupsSealRecordTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE)

    @Before fun fresh() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path
        File(context.filesDir, "providers.json").delete()
        prefs.edit().clear().commit()
    }

    /** The selection stays on OpenRouter throughout, so no near.ai attestation starts inside the test. */
    @Test fun deletingOneOfTwoNearAISetupsKeepsTheRecord() {
        val a = Provider.nearAI.copy(id = "a")
        val b = Provider.nearAI.copy(id = "b", endpoint = "https://cloud-api.near.ai/v1/messages")
        val router = Provider.openRouter.copy(id = "router")
        ConfigStore(File(context.filesDir, "providers.json")).save(listOf(router, a, b), router.id)
        val model = Provider.nearAI.model.lowercase()
        prefs.edit().putStringSet(SealedModels.KEY, setOf(model)).putStringSet(SealedModels.SETUPS_KEY, setOf("a $model", "b $model"))
            .putStringSet(SealedModels.ACCEPTED_KEY, setOf("b $model")).commit()   // R1: b, on /v1/messages, answered "send without encryption"
        val state = AppState(context)

        state.remove(a.id)
        assertEquals("b is still near.ai: the record stays", setOf(model), prefs.getStringSet(SealedModels.KEY, null))
        assertEquals("a's own marks went", setOf("b $model"), prefs.getStringSet(SealedModels.SETUPS_KEY, null))
        assertEquals("b's acceptance stays with b", setOf("b $model"), prefs.getStringSet(SealedModels.ACCEPTED_KEY, null))

        state.remove(b.id)
        assertNull("the last near.ai setup clears it", prefs.getStringSet(SealedModels.KEY, null))
        assertNull(prefs.getStringSet(SealedModels.SETUPS_KEY, null))
        assertNull("and every acceptance", prefs.getStringSet(SealedModels.ACCEPTED_KEY, null))
    }

    /** R1 (review round 3): a delete takes the deleted setup's own acceptance, and leaves the model armed while near.ai setups remain. */
    @Test fun deletingAMessagesSetupTakesItsOwnAcceptance() {
        val a = Provider.nearAI.copy(id = "a")
        val b = Provider.nearAI.copy(id = "b", endpoint = "https://cloud-api.near.ai/v1/messages")
        val c = Provider.nearAI.copy(id = "c", endpoint = "https://cloud-api.near.ai/v1/messages")
        val router = Provider.openRouter.copy(id = "router")
        ConfigStore(File(context.filesDir, "providers.json")).save(listOf(router, a, b, c), router.id)
        val model = Provider.nearAI.model.lowercase()
        prefs.edit().putStringSet(SealedModels.KEY, setOf(model)).putStringSet(SealedModels.ACCEPTED_KEY, setOf("b $model", "c $model")).commit()
        AppState(context).remove(b.id)
        assertEquals(setOf(model), prefs.getStringSet(SealedModels.KEY, null))
        assertEquals(setOf("c $model"), prefs.getStringSet(SealedModels.ACCEPTED_KEY, null))
    }
}
