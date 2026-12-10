package ai.teemoon.app

import android.os.Build
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

/**
 * The instrumentation runner, which arms seeding (UiTestSeeding.armed) inside the app's process before any test runs.
 * Only code running in this process can set the flag — an intent extra, which any app can send, no longer can.
 *
 * It also grants POST_NOTIFICATIONS before any test runs. The app asks for it at the first send, and on a fresh
 * install the system's GrantPermissionsActivity then takes the window: every later Compose lookup in the test fails
 * with "No compose hierarchies found" (FollowContractTest and ScreenInvariantsTest lost every test to it on the AVD,
 * one ask per test in logcat). SmokeTourTest, SendMotionTest and TitlesJourneyTest granted it themselves; the rest
 * did not. NotificationPermissionJourneyTest tests the ask itself, so a run naming it is left alone (tools/device_suite.sh
 * revokes the permission before it and grants it back after).
 */
class TeemoonTestRunner : AndroidJUnitRunner() {
    private var classArg: String? = null

    override fun onCreate(arguments: Bundle?) {
        UiTestSeeding.instrumentationArmed = true
        classArg = arguments?.getString("class")
        super.onCreate(arguments)
    }

    override fun onStart() {
        if (Build.VERSION.SDK_INT >= 33 && classArg?.contains("NotificationPermissionJourneyTest") != true) {
            runCatching {
                uiAutomation.grantRuntimePermission(targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        super.onStart()
    }
}
