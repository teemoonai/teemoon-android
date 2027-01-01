package ai.teemoon.app

import ai.teemoon.providers.TeemoonHttp
import android.app.PendingIntent
import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assume.assumeTrue
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.time.Duration

fun settle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
fun passTime() = settle(50)
fun onlyOnADevice(reason: String) = assumeTrue("needs a device: $reason", false)
fun tapNotification(open: PendingIntent) = InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(onScreen(), shadowOf(open).savedIntent)
const val homeBarDp = 0
const val pullSecondsToWatch = 10
fun forgetAppLog() = ShadowLog.clear()
fun appLog(): List<String> = ShadowLog.getLogsForTag("teemoon").map { it.msg }
fun testAsset(path: String): ByteArray = File("src/androidTest/assets", path).readBytes()

object StayInApp { const val onEmulator = true }
fun assumeEmulator(@Suppress("UNUSED_PARAMETER") reason: String) = Unit

private fun onScreen() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first() as ComponentActivity
fun systemBack() = if (shadowOf(onScreen().getSystemService(InputMethodManager::class.java)).isSoftInputVisible) hideKeyboard() else onScreen().onBackPressedDispatcher.onBackPressed()
fun closePopup() = systemBack()
fun hideKeyboard(settleMs: Long = 800) {
    onScreen().window.let { WindowCompat.getInsetsController(it, it.decorView).hide(WindowInsetsCompat.Type.ime()) }
    settle(settleMs)
}

object TheBrowser {
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
    fun forget() = app.clearNextStartedActivities()
    fun opensAt(host: String): Boolean = generateSequence { app.nextStartedActivity }.any { it.dataString.orEmpty().contains(host) }
    fun shows(): String = "nothing more"
}

class GoldenRule : TestWatcher() {
    override fun starting(description: Description) {
        RuntimeEnvironment.setQualifiers("w411dp-h914dp-420dpi")
        UiTestSeeding.instrumentationArmed = true
        TeemoonHttp.hostGuard = NetworkGuard.forRun(live = false, logOnly = false, log = ::println)
        JvmAndroidKeyStore.install()
        ApplicationProvider.getApplicationContext<Context>().run { applicationInfo.nativeLibraryDir = cacheDir.path }
    }
    fun capture(@Suppress("UNUSED_PARAMETER") name: String) = Unit
}

class PageSizeDialogRule : TestWatcher()
