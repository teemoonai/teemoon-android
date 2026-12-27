package ai.teemoon.app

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
 * did not. NotificationPermissionJourneyTest tests the ask itself, so a run naming it is left alone (tools/device.sh
 * revokes the permission before it and grants it back after).
 */
class TeemoonTestRunner : AndroidJUnitRunner() {
    private var classArg: String? = null
    private var diskOnMain: String? = null

    override fun onCreate(arguments: Bundle?) {
        UiTestSeeding.instrumentationArmed = true
        // No live host unless this is the live suite (NetworkGuard): set before the app's first request
        val live = arguments?.getString("teemoon_live") == "true"
        UiTestSeeding.liveRun = live
        ai.teemoon.providers.TeemoonHttp.hostGuard = NetworkGuard.forRun(live = live, logOnly = arguments?.getString("liveHosts") == "log") { android.util.Log.e("NetworkGuard", it) }
        classArg = arguments?.getString("class")
        diskOnMain = arguments?.getString("mainThreadDisk")
        super.onCreate(arguments)
    }

    /**
     * A main-thread disk read or write FAILS the run (1.2.2, MainThreadDiskGuard): the debug app's own policy
     * (DebugDiagnostics) only logs, so the maintainer's phone never crashes on one; under instrumentation the policy is
     * replaced, after the app's onCreate, by one whose listener throws on the main thread for anything not on
     * MainThreadDiskGuard.ALLOWED. The process dies with the violation's stack and the running test is reported failed.
     * `-e mainThreadDisk log` keeps the run going and only logs (tag MainThreadDisk), for triage.
     */
    override fun callApplicationOnCreate(app: android.app.Application) {
        super.callApplicationOnCreate(app)
        val logOnly = diskOnMain == "log"
        android.os.StrictMode.setThreadPolicy(MainThreadDiskGuard.policy { v ->
            val report = MainThreadDiskGuard.describe(listOf(v))
            if (logOnly) android.util.Log.e("MainThreadDisk", report) else throw AssertionError(report)
        })
    }

    override fun onStart() {
        if (classArg?.contains("NotificationPermissionJourneyTest") != true) {
            runCatching {
                uiAutomation.grantRuntimePermission(targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        super.onStart()
    }
}
