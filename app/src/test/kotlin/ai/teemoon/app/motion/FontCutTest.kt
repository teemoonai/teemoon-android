// Settings › appearance › width (android-only, 1.2.2): the real Roboto Flex, drawn by the real theme. Which thread opens its file, and
// which widths the text passes through on the way. Where the file is opened is seen by the file itself: the JVM's streams tell StrictMode nothing.
package ai.teemoon.app.motion

import ai.teemoon.app.AppFontDesign
import ai.teemoon.app.AppFontWidth
import ai.teemoon.app.FlexCuts
import ai.teemoon.app.LocalFlexCuts
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TestFaces
import ai.teemoon.providers.DiskLane
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * protects: no disk read on the main thread while drawing, and a picked or saved width never drawn as another first (the emulator run of
 * 2026-12-22: UserJourneysTest#appearanceChoicesStickAcrossARelaunch, 3 of 3).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class)
class FontCutTest {
    @get:Rule val rule = createComposeRule()

    private val openedBy = Collections.synchronizedList(ArrayList<Thread>())
    /** The font file; every stream opened on it is noted with its thread. */
    private inner class Watched(path: String) : File(path) {
        override fun getPath(): String {
            if (Throwable().stackTrace.any { it.className == "java.io.FileInputStream" }) openedBy += Thread.currentThread()
            return super.getPath()
        }
    }
    /** The app's lane, held shut until [open]. */
    private class Held(private val lane: DiskLane = DiskLane.ordered("test-font-cuts")) : DiskLane by lane {
        private val gate = CountDownLatch(1)
        override fun run(work: () -> Unit) = lane.run { gate.await(20, TimeUnit.SECONDS); work() }
        fun open() = gate.countDown()
    }

    private var width by mutableStateOf(AppFontWidth.STANDARD)
    private var design by mutableStateOf(AppFontDesign.STANDARD)
    /** Every width the line was laid out at, in order. */
    private val drawn = Collections.synchronizedList(ArrayList<Int>())
    private fun show(cuts: FlexCuts) = rule.setContent {
        CompositionLocalProvider(LocalFlexCuts provides cuts) { TeemoonTheme(fontDesign = design, fontWidth = width) {
            Text("how wide is this line", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.onSizeChanged { drawn += it.width })
            Text("and this one", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
        } }
    }
    private fun cuts(lane: DiskLane) = FlexCuts(Watched(TestFaces.robotoFlexFile().path), lane)
    private fun assertNeverOnMain() {
        rule.waitForIdle()
        assertTrue("precondition: the file was read", openedBy.isNotEmpty())
        assertEquals("the font file was opened on the main thread", 0, openedBy.count { !it.name.startsWith("test-font-cuts") })
    }

    /** Picked while the app is up: the width on screen stays until the new one is loaded, then the new one, and nothing between. */
    @Test fun aPickedWidthReplacesTheOldOneInOneStep() {
        val lane = Held()
        show(cuts(lane)); rule.waitForIdle()
        val standard = drawn.single()
        rule.runOnUiThread { width = AppFontWidth.CONDENSED }; rule.waitForIdle()
        assertEquals("the line changed before its font was loaded", listOf(standard), drawn.toList())
        lane.open(); rule.waitUntil(10_000) { drawn.size > 1 }; rule.waitForIdle()
        assertEquals("the line passed through another width: $drawn", 2, drawn.size)
        assertTrue("condensed is not narrower: $drawn", drawn[1] < standard)
        // and back, at once: the standard width needs no file
        rule.runOnUiThread { width = AppFontWidth.STANDARD }; rule.waitForIdle()
        assertEquals(listOf(standard, drawn[1], standard), drawn.toList())
        assertNeverOnMain()
    }

    /** Launched with a width saved, its load slower than the app's start: the first frame is already in it. */
    @Test fun aSavedWidthIsTheFirstOneDrawn() {
        val lane = Held(); width = AppFontWidth.EXPANDED
        thread { Thread.sleep(300); lane.open() }
        show(cuts(lane)); rule.waitForIdle()
        val first = drawn.single()
        rule.runOnUiThread { width = AppFontWidth.STANDARD }; rule.waitForIdle()
        assertTrue("the first frame was not the saved width: $drawn", first > drawn.last() && drawn.size == 2)
        assertNeverOnMain()
    }

    /** From another design with a width saved under it: its own face stays until the cut is there. */
    @Test fun leavingSerifForASavedWidthPassesThroughNoOther() {
        val lane = Held(); design = AppFontDesign.SERIF; width = AppFontWidth.CONDENSED
        show(cuts(lane)); rule.waitForIdle()
        val serif = drawn.single()
        rule.runOnUiThread { design = AppFontDesign.STANDARD }; rule.waitForIdle()
        assertEquals(listOf(serif), drawn.toList())
        lane.open(); rule.waitUntil(10_000) { drawn.size > 1 }; rule.waitForIdle()
        assertEquals("$drawn", 2, drawn.size); assertNeverOnMain()
    }
}
