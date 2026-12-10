// android-only: the far jump's rows composed ahead of the snap, a row per idle slot, so the snap frame composes nothing.
package ai.teemoon.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListPrefetchScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The transcript's prefetch: the list's own (Compose's default, one row ahead of a scroll) plus the jump's. The jump asks for the
 * rows at the end of the chat, from the last one up, each composed and measured in the idle time after a frame (Compose's
 * prefetch scheduler, which pauses a row's composition at a frame's deadline and resumes it after the next frame) and held
 * composed until the list lays it out. Not marked urgent: an urgent request composes its row whole, and on the Pixel a rich
 * reply took 50-73 ms in one piece (8.4% janky frames against 5.5% unmarked). Their measured heights place the snap exactly, so the snap lays out rows that are composed already and the glide
 * brings in rows that are composed already (JumpSnapFrameTest).
 *
 * Why (the Pixel 10 Pro, 2026-12-04, JumpCharacterJankTest): the snap scrolled to the slack spacer one screen below the end and
 * the list measured back from it, composing the last two screens of rich rows in ONE frame (UI thread 260-313 ms); the rows of
 * the last screen, measured but not shown, left composition after that frame and were composed again as the glide reached
 * them (a 92-105 ms frame mid-glide).
 */
@OptIn(ExperimentalFoundationApi::class)
internal class JumpPrefetch : LazyListPrefetchStrategy {
    private val base: LazyListPrefetchStrategy = LazyListPrefetchStrategy()
    // the list's prefetch scope, handed to every callback (LazyListState's own, one object for the state's life)
    private var scope: LazyListPrefetchScope? = null
    private val handles = HashMap<Int, LazyLayoutPrefetchState.PrefetchHandle>()
    private val sizes = HashMap<Int, CompletableDeferred<Int>>()

    override fun LazyListPrefetchScope.onScroll(delta: Float, layoutInfo: LazyListLayoutInfo) {
        scope = this
        with(base) { onScroll(delta, layoutInfo) }
    }

    override fun LazyListPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyListLayoutInfo) {
        scope = this
        with(base) { onVisibleItemsUpdated(layoutInfo) }
    }

    /**
     * The device's scheduler (null: the list's own, AndroidPrefetchScheduler, which works in the time left after each frame).
     * Robolectric gets a no-op one from Compose, so JumpSnapFrameTest hands its
     * own here, one request after each frame. Compose has deprecated choosing a scheduler; only the test does.
     */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override val prefetchScheduler: androidx.compose.foundation.lazy.layout.PrefetchScheduler? get() = schedulerForTests

    companion object {
        @Suppress("DEPRECATION")
        @Volatile internal var schedulerForTests: androidx.compose.foundation.lazy.layout.PrefetchScheduler? = null
    }

    override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) = with(base) { onNestedPrefetch(firstVisibleItemIndex) }

    /**
     * Whether rows can be composed ahead here: not in Robolectric, where Compose gives the list a no-op scheduler (its
     * rememberDefaultPrefetchScheduler), unless a test hands one in ([schedulerForTests]). Without it the jump measures back from the end.
     */
    val available: Boolean get() = schedulerForTests != null || android.os.Build.FINGERPRINT != "robolectric"

    /** Asks for row [index] to be composed and measured ahead of the list (nothing when it is asked already, or there is no scope yet). */
    fun request(index: Int) {
        val s = scope ?: return
        if (!available) return
        sizes.getOrPut(index) { CompletableDeferred<Int>().also { d -> JumpTimeline.mark("ask $index"); handles[index] = s.schedulePrefetch(index) { JumpTimeline.mark("row $index $mainAxisSize"); d.complete(mainAxisSize) } } }
    }

    /** Row [index]'s height in px once it is composed ahead, or null when it cannot be ([available], no scope) or takes over [timeoutMs]. */
    suspend fun measure(index: Int, timeoutMs: Long = 1_000): Int? {
        request(index)
        val size = sizes[index] ?: return null
        return withTimeoutOrNull(timeoutMs) { size.await() }
    }

    /** Lets go of every row asked for: a row the list has laid out is the list's already; the others leave composition. */
    fun release() {
        handles.values.forEach { it.cancel() }
        handles.clear(); sizes.clear()
    }
}

/** The transcript's list state, its prefetch [prefetch] (the list's own and the jump's). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberTranscriptListState(prefetch: JumpPrefetch): LazyListState = rememberLazyListState(prefetchStrategy = prefetch)

/** The last jump's steps on System.nanoTime (framestats' clock), for JumpCharacterJankTest to put beside its frames. Cleared at each tap. */
object JumpTimeline {
    val events = java.util.concurrent.ConcurrentLinkedQueue<Pair<Long, String>>()
    fun mark(what: String) { if (events.size < 200) events += System.nanoTime() to what }
}
