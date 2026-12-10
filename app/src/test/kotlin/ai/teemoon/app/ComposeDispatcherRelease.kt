// Test infrastructure only (Robolectric, every JVM test task): registered in
// src/test/resources/META-INF/services/org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin.
package ai.teemoon.app

import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Runs the queue of Compose's process-wide UI dispatcher when Robolectric's reset left it stuck, before every test.
 *
 * AndroidUiDispatcher.Main is one per JVM (a lazy static). It runs its queue when a Handler message or a Choreographer
 * frame callback it posted fires, and sets scheduledTrampolineDispatch / scheduledFrameDispatch until then. When a test
 * ends with a dispatch pending, Robolectric's teardown clears the main looper's queue and the Choreographer's callback
 * queues, so both wake-ups are gone while both flags stay set: the dispatcher never posts again and its queue never runs,
 * for every later test in that JVM. The first thing on that queue is GlobalSnapshotManager's loop, so from then on a
 * snapshot write outside composition (a test's `mutableStateOf` switch, a theme switch, a ViewModel's state) is announced
 * only when a test happens to call runOnIdle / waitForIdle. Tests that step frames by hand saw the write late or not at all
 * (fix/120-test-order traced it: ThemeLayoutPinnedTest after PreinstallCheckTest; fix/120-jumpchar-flake: JumpCharacterTest,
 * whose failing set changed with the classes run before it).
 *
 * The plugin runs the dispatcher's own callback once, on the main thread at setup: its queue runs (GlobalSnapshotManager's
 * loop sends the pending notifications and waits again) and both flags clear, so the test's first dispatch posts afresh on
 * the test's looper. (Posting the lost message again from here did not survive to the test: the dispatcher stayed stuck.)
 * Traced 2026-12-01: in a full motion run the dispatcher was stuck at the setup of most classes; with this, both flags
 * were clear at every JumpCharacterTest setup. Fail loud: if Compose renames these internals the setup throws.
 */
class ComposeDispatcherRelease : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val k = AndroidUiDispatcher::class.java
        val lazy = k.getDeclaredField("Main\$delegate").apply { isAccessible = true }.get(null) as Lazy<*>
        if (!lazy.isInitialized()) return   // no Compose UI has run in this JVM yet
        val main = AndroidUiDispatcher.Main[kotlin.coroutines.ContinuationInterceptor] as AndroidUiDispatcher
        fun field(name: String) = k.getDeclaredField(name).apply { isAccessible = true }
        // Its own Runnable: runs the queue, then clears both flags (and drops the frame callback) once nothing waits on a frame.
        if (field("scheduledTrampolineDispatch").getBoolean(main) || field("scheduledFrameDispatch").getBoolean(main)) (field("dispatchCallback").get(main) as Runnable).run()
    }
}
