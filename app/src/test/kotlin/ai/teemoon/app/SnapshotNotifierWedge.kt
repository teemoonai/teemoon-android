// CI's condition, on any machine (fix/120-ci-scroll; the mechanism is in SnapshotLanding.kt): AndroidUiDispatcher.Main,
// one object for the whole test JVM, left believing its posts are pending after the layoutlib session that held them is
// gone, so it never posts again and no later Paparazzi test gets a second composition. [wedge] puts it there the way a
// write to snapshot state with no session current does (Compose's GlobalSnapshotManager posts, layoutlib drops it);
// [revive] clears the flags and posts afresh into the current session. Reflection on layoutlib and Compose internals:
// if either moves, this throws, loudly, rather than letting the check it serves pass without the condition.
package ai.teemoon.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

internal object SnapshotNotifierWedge {
    private val dispatcher get() = AndroidUiDispatcher.Main[ContinuationInterceptor] as AndroidUiDispatcher
    private fun field(name: String) = AndroidUiDispatcher::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** Whether AndroidUiDispatcher.Main believes a post is pending (true for good once wedged). */
    val stuck: Boolean get() = field("scheduledTrampolineDispatch").getBoolean(dispatcher)

    /** Leave the dispatcher as CI's full run did: believing a post is pending that no session will ever run. */
    fun wedge() {
        val current = Class.forName("com.android.layoutlib.bridge.impl.RenderAction").getDeclaredField("sCurrentContext").apply { isAccessible = true }
        val context = current.get(null)
        current.set(null, null)
        try {
            val gsm = Class.forName("androidx.compose.ui.platform.GlobalSnapshotManager")
            gsm.getMethod("ensureStarted").invoke(gsm.getField("INSTANCE").get(null))
            mutableStateOf(0).value = 1   // a write in the global snapshot: the notifier's post, dropped
        } finally { current.set(null, context) }
        check(stuck) { "the wedge did not take: AndroidUiDispatcher.Main still posts" }
    }

    /** Let the dispatcher post again, inside a Paparazzi test: the posts land in its session, and what waited runs. */
    fun revive() {
        val d = dispatcher
        synchronized(field("lock").get(d)!!) { field("scheduledTrampolineDispatch").setBoolean(d, false); field("scheduledFrameDispatch").setBoolean(d, false) }
        d.dispatch(EmptyCoroutineContext) {}   // re-posts, and drains what waited behind the dropped post
    }
}
