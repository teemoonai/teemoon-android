// An update from 1.2.1 to 1.2.2 (docs/SDK_ADOPTION.md, section 8). iOS port pending (1.2.2). Robolectric: the motion package, its own JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.AppState
import ai.teemoon.confidential.FileKnownMismatchStore
import ai.teemoon.confidential.KnownFile
import ai.teemoon.confidential.KnownMismatches
import ai.teemoon.confidential.SealedModels
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.Provider
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

// protects: an update keeps what was sent sealed and what was found wrong, and leaves none of the old check files behind
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class UpgradeFrom121Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val built = mutableListOf<kotlinx.coroutines.Job>()
    @After fun closeStates() { built.forEach { it.cancel() } }

    @Test fun aStartAfterTheUpdateKeepsTheMarksAndDropsTheOldFiles() {
        context.applicationInfo.nativeLibraryDir = context.cacheDir.path
        val dir = context.noBackupFilesDir
        // the plain provider is selected, so no check of near.ai starts inside the test
        ConfigStore(File(context.filesDir, "providers.json")).save(listOf(Provider.openRouter, Provider.nearAI), Provider.openRouter.id)
        // 1.2.1's files as it wrote them: three caches nothing reads any more, one of them a folder, and an interrupted write; and the SDK's own store of the builds before 2026-12-24
        val old = listOf(File(dir, "intel-pcs-collateral.json"), File(dir, "intel-pcs-collateral.json.tmp"), File(dir, "nvidia-nras-jwks.json"), File(dir, "amd-kds/a chip's certificate"),
            File(dir, "nearai-sdk-collateral/intelPCS/${"ab".repeat(32)}"))
        old.forEach { it.parentFile!!.mkdirs(); it.writeText("{}") }
        val passing = File(dir, "nearai-last-passing.json").also { it.writeText("""{"version":1,"entries":{}}""") }
        val place = "${Provider.nearAI.id}|${Provider.nearAI.model}"
        val found = KnownMismatches(files = setOf(KNOWN))
        FileKnownMismatchStore(File(dir, FileKnownMismatchStore.FILE_NAME)).save(place, found)
        context.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE).edit().putStringSet(SealedModels.KEY, setOf(Provider.nearAI.model.lowercase())).commit()

        val state = AppState(context, scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob().also { built += it } + kotlinx.coroutines.Dispatchers.Main.immediate))
        val until = System.nanoTime() + 5_000_000_000
        while (old.any { it.exists() } && System.nanoTime() < until) Thread.sleep(10)   // on the launch's own disk thread
        assertEquals("1.2.1's check files are gone", emptyList<File>(), old.filter { it.exists() })
        assertFalse(File(dir, "amd-kds").exists()); assertFalse(File(dir, "nearai-sdk-collateral").exists())
        assertTrue("the last passing record is kept", passing.exists())
        assertTrue("what was sent sealed stays marked", Provider.nearAI.model.lowercase() in state.session.sealedModels.ids)
        assertEquals("what was found wrong stays known", found, FileKnownMismatchStore(File(dir, FileKnownMismatchStore.FILE_NAME)).load(place))
    }

    private companion object { val KNOWN = KnownFile("c".repeat(40), "services.yaml", "0".repeat(64)) }
}
