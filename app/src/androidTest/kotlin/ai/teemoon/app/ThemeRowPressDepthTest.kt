package ai.teemoon.app

// android-only: the theme row (ThemeRow.kt) held by a real finger at the heights a thumb takes. pm 2026-12-06, the maintainer: "if i
// long press i have to also shift up to see the selections bounce". Once the long press has opened the row, the same
// finger picks by its x alone at any height from the row's top down to the screen's bottom, and the lift keeps the slot
// under that x (ThemeRowGeometry.slotAt); more than 60dp above the row's top cancels. The iOS side is
// teemoonUITests/ThemeRowPressDepthUITests.swift (teemoon-ios fix/row-press-depth).
//
// Real MotionEvents through the window (RealClockDriver: UiAutomation, each one after a check that the e2e app is in front),
// on the app's own frame clock, so the touch takes the path a finger's does — not Compose's test injection. A seeded chat
// on the fake local endpoint: nothing leaves the device.

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.SemanticsNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeRowPressDepthTest : RealClockDriver() {
    private val all = Themes.all
    private val density get() = ctx.resources.displayMetrics.density
    private fun appTheme() = (ctx.applicationContext as TeemoonApplication).state?.settings?.appTheme

    private fun open() {
        server = FakeSseServer(lines = 2, delayMs = 10)
        scenario = ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl)
            putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
            putExtra(UiTestSeeding.EXTRA_LONG_THREAD, 6)
        })
        waitFor("the chat did not open") { byTag("chat.composer") }
        Thread.sleep(2_500)   // the seeding runs off the main thread
        assertE2eInFront(); tap(waitFor("no chats button") { byLabel("chats") }); Thread.sleep(800)
        assertE2eInFront(); tap(waitFor("no long thread in the list") { byLabel("long thread") }); Thread.sleep(1_500)
        waitFor("no jump character in the chat") { byTag("chat.jumpCharacter") }
        Thread.sleep(800)
    }

    /** A node's box on the screen (the injected events' space). */
    private fun SemanticsNode.onScreen(): Rect {
        val p = layoutInfo.coordinates.positionOnScreen()
        return Rect(p, androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat()))
    }
    private fun box(tag: String): Rect = onTree { a -> a.first { it.tag() == tag && it.boundsInWindow.height > 0 }.onScreen() }
    private fun rowOpen(): Boolean = onTree { a -> a.any { it.tag() == "themeRow" } }

    /** The held finger from [a] to [b], a move every 16 ms over [ms]. */
    private fun drag(down: Long, a: Offset, b: Offset, ms: Long = 400) {
        val steps = (ms / 16).toInt().coerceAtLeast(2)
        for (i in 1..steps) { Thread.sleep(16); val p = a + (b - a) * (i.toFloat() / steps); inject(MotionEvent.ACTION_MOVE, down, p.x, p.y) }
    }

    /**
     * Long-press the character, take the finger to [y] (screen px, from the panel's box) at the press's x, slide sideways at
     * that height to the slot three ahead, hold, lift: [expectPick] — the slot is kept — or the start stays (a cancel).
     */
    private fun pressAndSlide(why: String, y: (panel: Rect, press: Offset) -> Float, expectPick: Boolean = true) {
        val start = all.indexOfFirst { it.id == appTheme() }.coerceAtLeast(0)
        val k = (start + 3) % all.size
        val press = box("chat.jumpCharacter").center
        val panel = box("chat.panel")
        val slotX = ThemeRowGeometry.slotCentre(k, panel.left, panel.width, all.size)
        val at = y(panel, press)
        Log.w(TAG, "[rowdepth] $why: press $press, panel $panel, to y $at, slot $k x $slotX")
        assertE2eInFront()
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, down, press.x, press.y)
        try {
            Thread.sleep(ThemeRowMotion.HOLD_MS + 1_200L)   // the hold, and the row's wave settled
            assertTrue("$why: the long press did not open the row", rowOpen())
            drag(down, press, Offset(press.x, at), 250)
            drag(down, Offset(press.x, at), Offset(slotX, at), 450)
            Thread.sleep(400)
        } finally {
            assertE2eInFront()
            inject(MotionEvent.ACTION_UP, down, slotX, at)
        }
        Thread.sleep(2_500)   // the close: the pick's double hop and the hop home
        assertTrue("$why: the row is still open", !rowOpen())
        if (expectPick) assertEquals("$why: slid sideways at y $at to ${all[k].id.stored}; the lift kept", all[k].id, appTheme())
        else assertEquals("$why: the cancel kept the start", all[start].id, appTheme())
    }

    /** At the press's own height, below the row's top: the slot under the finger's x is kept. */
    @Test fun slideAtThePressHeight() {
        open()
        pressAndSlide("at the press's height", { _, p -> p.y })
    }

    /** Down over the composer's field (its middle), then along it: still the slot under x. */
    @Test fun slideOverTheComposer() {
        open()
        pressAndSlide("over the composer", { panel, _ -> panel.center.y })
    }

    /** Just under the composer's top edge, where a thumb held low lands. */
    @Test fun slideJustBelowTheComposerEdge() {
        open()
        pressAndSlide("just below the composer's edge", { panel, _ -> panel.top + 6 * density })
    }

    /** Far above the row (the row's top less 80dp, past the 60dp reach): the row is cancelled and the lift keeps nothing. */
    @Test fun farAboveTheRowCancels() {
        open()
        pressAndSlide("far above the row", { panel, _ -> panel.top - (62 + 80) * density }, expectPick = false)
    }
}
