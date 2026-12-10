package ai.teemoon.app

// android-only: the harness of the real-clock frame probes (JumpFromTopTest). No compose test rule: a
// compose rule swaps every window's Recomposer for one on the TEST frame clock, and animations then step when the test
// advances that clock (ProofClipsTest's manual pump), not on the display's vsync — the frame times would be the harness's,
// not the app's. Here the app runs on its own Choreographer clock as on a phone in a hand. The semantics tree is read
// in-process (ViewRootForTest, on the main thread, never inside a measured window), and input goes in through
// UiAutomation WITHOUT accessibility (FLAG_DONT_USE_ACCESSIBILITY), so Compose does not pay for an accessibility client
// while it is measured. Every injected event is preceded by a check that the app under test is the resumed activity.

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue

abstract class RealClockDriver {
    protected val inst = InstrumentationRegistry.getInstrumentation()
    protected val ctx = inst.targetContext
    protected val args = InstrumentationRegistry.getArguments()
    protected val uia: UiAutomation = inst.getUiAutomation(UiAutomation.FLAG_DONT_USE_ACCESSIBILITY)
    protected val pkg: String = ctx.packageName
    protected var scenario: ActivityScenario<MainActivity>? = null
    protected var server: FakeSseServer? = null

    @After fun closeDriver() { scenario?.close(); server?.close() }

    protected fun shell(cmd: String): String = ParcelFileDescriptor.AutoCloseInputStream(uia.executeShellCommand(cmd)).bufferedReader().readText()

    // ── the semantics tree, read in-process on the main thread

    protected fun roots(v: View, acc: MutableList<ViewRootForTest>) {
        if (v is ViewRootForTest) acc += v
        if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), acc)
    }
    protected fun <T> onTree(read: (List<SemanticsNode>) -> T): T {
        var r: Result<T>? = null
        scenario!!.onActivity { a ->
            val vs = mutableListOf<ViewRootForTest>(); roots(a.window.decorView, vs)
            val all = mutableListOf<SemanticsNode>()
            fun walk(n: SemanticsNode) { all += n; n.children.forEach(::walk) }
            vs.forEach { walk(it.semanticsOwner.rootSemanticsNode) }
            r = runCatching { read(all) }
        }
        return r!!.getOrThrow()
    }
    protected fun SemanticsNode.text() = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    protected fun SemanticsNode.desc() = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
    protected fun SemanticsNode.tag() = config.getOrNull(SemanticsProperties.TestTag).orEmpty()
    protected fun SemanticsNode.center(): Offset {
        val p = runCatching { layoutInfo.coordinates.positionOnScreen() }.getOrNull()
        val b = boundsInWindow
        return if (p != null && p.x.isFinite()) Offset(p.x + b.width / 2, p.y + b.height / 2) else b.center
    }
    /** The centre of the first node matching, or null. */
    protected fun find(m: (SemanticsNode) -> Boolean): Offset? = onTree { all -> all.firstOrNull { m(it) && it.boundsInWindow.height > 0 }?.center() }
    protected fun byTag(tag: String) = find { it.tag() == tag }
    protected fun byLabel(label: String) = find { it.text().contains(label) || it.desc().contains(label) }
    protected fun waitFor(why: String, ms: Long = 20_000, get: () -> Offset?): Offset {
        val end = SystemClock.uptimeMillis() + ms
        while (true) { get()?.let { return it }; assertTrue(why, SystemClock.uptimeMillis() < end); Thread.sleep(100) }
    }
    /** The transcript is at its very top: its vertical scroll position reads 0. */
    protected fun atTop(): Boolean = onTree { all -> all.firstOrNull { it.tag() == "chat.transcript" }?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke() == 0f }

    // ── input: only ever into the e2e app

    protected fun assertE2eInFront() {
        val top = shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("topResumedActivity") }.orEmpty()
        assertTrue("not the e2e app in front, refusing input: $top", top.contains("$pkg/"))
    }
    protected fun inject(action: Int, down: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue("input refused", uia.injectInputEvent(e, true)); e.recycle()
    }
    protected fun tap(p: Offset) {
        val d = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, d, p.x, p.y); Thread.sleep(40); inject(MotionEvent.ACTION_UP, d, p.x, p.y)
    }
    /** A fast swipe down (content moves toward the top): [dy] px in [ms] ms, a move every 8 ms. */
    protected fun fling(x: Float, y0: Float, dy: Float, ms: Long = 70) {
        val d = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, d, x, y0)
        val steps = (ms / 8).toInt().coerceAtLeast(2)
        for (i in 1..steps) { Thread.sleep(8); inject(MotionEvent.ACTION_MOVE, d, x, y0 + dy * i / steps) }
        inject(MotionEvent.ACTION_UP, d, x, y0 + dy)
    }

    /** One character as the virtual keyboard's key events (down/up, with shift where needed). */
    protected fun typeChar(c: Char) {
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(charArrayOf(c)) ?: error("no key events for '$c'")
        for (e in events) assertTrue("key refused", uia.injectInputEvent(android.view.KeyEvent.changeTimeRepeat(e, SystemClock.uptimeMillis(), 0), true))
    }

    companion object { const val TAG = "teemoon" }
}
