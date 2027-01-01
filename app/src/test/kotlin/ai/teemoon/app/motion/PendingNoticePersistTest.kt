// A retirement heal's "tidied up" notice waits until the user dismisses it (iOS keeps it on disk in teemoon-pending-notice.txt;
// f742cc7, kept by 586c764e's announceRetirements). Android held it in memory only, so a heal at launch was lost when the app
// was killed before the Where sheet was opened. Each AppState below is a new process over the same app files.
package ai.teemoon.app.motion

import ai.teemoon.app.*
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.Provider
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
class PendingNoticePersistTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val k2p6 = "accounts/fireworks/models/kimi-k2p6"
    private val fireworksSaid = "kimi k2.6 is no longer on fireworks, so your fireworks setup now uses kimi k3 (\$3.00/\$15.00 per 1M tokens, was \$0.95/\$4.00)."
    private val nvidiaSaid = "nemotron 3 super is no longer on nvidia, so your nvidia setup now uses nemotron 3.5 lightning."

    @Before fun fresh() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path   // AppState reads it at construction; Robolectric leaves it null
        File(context.filesDir, "providers.json").delete()
        context.getSharedPreferences("teemoon-settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun save(vararg providers: Provider) = ConfigStore(File(context.filesDir, "providers.json")).save(providers.toList(), providers.first().id)

    @Test fun aNoticeSurvivesTheProcessUntilItIsDismissed() {
        save(Provider.fireworks.withModel(k2p6))
        assertEquals(fireworksSaid, AppState(context).mergeNotice.value)
        // killed before the Where sheet opened: the config is already healed, so only a saved notice can show it again
        val restarted = AppState(context)
        assertEquals(fireworksSaid, restarted.mergeNotice.value)
        restarted.dismissMergeNotice()
        assertNull(restarted.mergeNotice.value)
        assertNull("dismissed, then another restart: gone", AppState(context).mergeNotice.value)
    }

    @Test fun aSecondHealWhileOneIsPendingMergesAndTheMergedTextPersists() {
        save(Provider.fireworks.withModel(k2p6))
        AppState(context)
        // the next launch heals another retirement while the first is still pending
        ConfigStore(File(context.filesDir, "providers.json")).save(listOf(Provider.fireworks, Provider.nvidia.withModel("nvidia/nemotron-3-super-120b-a12b")), Provider.fireworks.id)
        val merged = "$fireworksSaid $nvidiaSaid"
        assertEquals(merged, AppState(context).mergeNotice.value)
        assertEquals(merged, AppState(context).mergeNotice.value)
    }
}
