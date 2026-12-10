package ai.teemoon.app

// android-only: device tests never leave the app on a physical phone (the maintainer's Pixel, 2026-11-30 and 2026-12-06: a system
// back from the chats list, a home press and links opened in his browser surfaced his own apps under a running suite, and
// a journey's failure screenshot caught his chat). On a phone a test leaves only through the app's own controls. A test
// whose subject IS leaving — system back past a screen, home, a link opening the browser — calls [assumeEmulator] first:
// on the AVD it runs, on a phone JUnit reports it skipped.

import android.os.Build
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assume.assumeTrue

object StayInApp {
    /**
     * The AVD's kernel reports its virtual board as the hardware: "ranchu" (every emulator since API 25) or "goldfish"
     * (older). A phone never does. Anything else counts as a phone, so an unknown device is held to the stricter rule.
     */
    val onEmulator: Boolean get() = Build.HARDWARE.orEmpty().lowercase() in EMULATOR_BOARDS
    private val EMULATOR_BOARDS = setOf("ranchu", "goldfish")
}

/** Skips the calling test on a physical device; call it FIRST, before anything is launched. [reason] says what would leave. */
fun assumeEmulator(reason: String) = assumeTrue("skipped on a physical device (it leaves the app): $reason", StayInApp.onEmulator)

/**
 * Puts the soft keyboard away from inside the app — the resumed activity's window hides its IME — where a test used to
 * press system back for it. A back with no keyboard up pops the screen instead, and from the chats list it leaves the app.
 */
fun hideKeyboard(settleMs: Long = 800) {
    val ins = InstrumentationRegistry.getInstrumentation()
    ins.runOnMainSync {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()?.let { a ->
            WindowCompat.getInsetsController(a.window, a.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
    }
    ins.waitForIdleSync(); Thread.sleep(settleMs)
}

/** A system back, refused on a phone: a test calling it must have called [assumeEmulator] first. */
fun systemBack() {
    check(StayInApp.onEmulator) { "system back on a physical device: guard the test with assumeEmulator(…)" }
    InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
}
