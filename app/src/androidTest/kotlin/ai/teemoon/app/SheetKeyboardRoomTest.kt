package ai.teemoon.app

// android-only: a sheet's room above the keyboard (the 1.2.2 emulator run, 2026-12-22).

import android.content.Intent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * protects: (the 1.2.2 emulator run, 2026-12-22, `i6-…png`): on the web search key page the key field sat under the keyboard.
 * The field in use must end above the keyboard on every sheet with a text field near its bottom.
 */
@RunWith(AndroidJUnit4::class)
class SheetKeyboardRoomTest {
    @get:Rule val compose = emptyComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun open(vararg steps: Pair<String, Boolean>, check: () -> Unit) {
        ActivityScenario.launch<MainActivity>(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)).use { s ->
            for ((label, isDescription) in steps) {
                val m = if (isDescription) hasContentDescription(label) else hasText(label)
                compose.waitUntil(10_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
                val all = compose.onAllNodes(m); val last = all[all.fetchSemanticsNodes().size - 1]
                runCatching { last.performScrollTo() }   // places & keys is one page: a row can start below the sheet's edge
                last.performClick(); compose.waitForIdle(); Thread.sleep(700)
            }
            val fields = compose.onAllNodes(hasSetTextAction())
            val field = fields[fields.fetchSemanticsNodes().size - 1]
            field.performClick()
            var keyboardTop = 0; var up = false
            val deadline = System.currentTimeMillis() + 8_000
            while (System.currentTimeMillis() < deadline) {
                s.onActivity { a -> val insets = ViewCompat.getRootWindowInsets(a.window.decorView)
                    up = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    keyboardTop = a.window.decorView.height - (insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0) }
                if (up) break
                Thread.sleep(100)
            }
            assertTrue("the keyboard never came up", up)
            Thread.sleep(1_500); compose.waitForIdle()   // the keyboard's and the sheet's motion settle
            s.onActivity { a -> val insets = ViewCompat.getRootWindowInsets(a.window.decorView)
                keyboardTop = a.window.decorView.height - (insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0) }
            // the field in use, found again: a row may be laid out anew as the keyboard comes up
            val box = compose.onNode(hasSetTextAction() and isFocused()).fetchSemanticsNode().boundsInWindow
            // the field's row, not only its text: the rows pad their field 12dp above and below
            val rowBottom = box.bottom + 12f * ctx.resources.displayMetrics.density
            assertTrue("${steps.toList()}: the field's row ends at $rowBottom, under the keyboard's top at $keyboardTop", rowBottom <= keyboardTop + 1)
            assertTrue("${steps.toList()}: the field in use is above the sheet's top (${box.top})", box.top >= 0)
            check()
        }
    }

    @Test fun theWebSearchKeyFieldIsAboveTheKeyboard() = open("settings" to true, "search" to false) {}

    @Test fun theChatsSearchFieldIsAboveTheKeyboard() = open("chats" to true) {}

    @Test fun theConnectAComputerKeyFieldIsAboveTheKeyboard() = open("settings" to true, "places & keys" to false, "connect a computer" to false, "advanced" to false) {}
}
