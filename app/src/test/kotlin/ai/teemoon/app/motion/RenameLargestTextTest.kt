// The smoke tour's rename at the largest text (49a9d250 on the Pixel, 2026-12-03: "light-fs2.0: timed out waiting for the rename
// sheet to close"). The tour's one-exchange chat ("lisbon weekend plan", its fixture reply) at font 2.0 overflows its room and
// rests at its end; the title's long-press opens the rename sheet, whose field takes focus and brings up the keyboard. On the
// Pixel the keyboard left within half a second, the field kept the old name and save never closed the sheet. Here, as the
// tour does it: the title's menu, rename, the keyboard sliding up, the new name typed, save — the sheet closes and the chat
// is renamed. Font 1.0 too (the reply fits there). Robolectric, the motion JVM, the keyboard played by ScriptedKeyboard.
// The JVM did not reproduce the Pixel's failure (this passes on 49a9d250 too: its keyboard is played, not the system's); it
// holds the flow the tour drives. The device's check is SmokeTourTest's largest-text pass (then #teemoonLargestText; since 2026-12-12 the -fs2.0 pass of #light and #dark), red on 49a9d250 and green with
// ChatScreen's sheetOverChat gate on the keyboard's room-loss scroll.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.Themes
import ai.teemoon.app.TitleCopy
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h918dp-420dpi", application = android.app.Application::class)
class RenameLargestTextTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** The smoke tour's fixture (FakeSseServer, lines = 3), word for word. */
    private val words = ("attestation quote enclave measurement provenance transcript verifier ledger " +
        "signature manifest artifact digest revision endpoint gateway registry policy").split(" ")
    private val reply = (0 until 3).joinToString("\n\n") { i -> "Paragraph $i: " + (0 until 12).joinToString(" ") { j -> words[(i * 7 + j * 3) % words.size] + "-$i$j" } + "." }
    private var scale by mutableStateOf(0f)
    private var round by mutableStateOf(0)
    private val renamed = ArrayList<String?>()

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(s: Float) {
        if (round == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                if (scale == 0f) return@setContent
                key(round) {
                    val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        val now = 1_756_900_000_000L
                        restore(listOf(MessageEntity("u0", "t1", "user", "plan a long weekend in lisbon", now), MessageEntity("a0", "t1", "assistant", reply, now + 1_000)))
                    } }
                    TeemoonTheme(theme = Themes.TEEMOON) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = "lisbon weekend plan", renameTo = "lisbon weekend plan", onRename = { renamed += it },
                                hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "fake-model", wherePlace = "127.0.0.1", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { scale = s; round++ }
        step(3_300)
    }

    private fun exists(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private val field = hasSetTextAction() and hasAnyAncestor(hasTestTag("rename.field"))

    @Test fun theRenameSheetSavesAtTheLargestText() {
        val failures = ArrayList<String>()
        for (s in listOf(2f, 1f)) {
            show(s); renamed.clear()
            val where = "font $s"
            rule.onAllNodes(hasTestTag("chat.titleBlock")).onFirst().performTouchInput { longClick() }; step(600)
            rule.onAllNodes(hasText(TitleCopy.RENAME) and hasAnyAncestor(isPopup())).onFirst().performClick(); step(200)
            // the keyboard comes up as the field takes focus (the sheet's own request), sliding over ~345 ms
            val k = ScriptedKeyboard(rule.activity, heightDp = 300f); k.show(atMs = 0)
            for (ms in 0L..400L step 16) { k.apply(ms); step(16) }
            step(700)
            val f = rule.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes()
            if (f.isEmpty()) { failures += "$where: the rename sheet's field is gone"; ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); continue }
            if (f[0].config.getOrNull(SemanticsProperties.Focused) != true) failures += "$where: the rename field lost its focus as the keyboard came up (the keyboard goes with it)"
            rule.onAllNodes(field, useUnmergedTree = true).onFirst().performTextReplacement("smoke trip"); step(300)
            rule.onAllNodes(hasText(TitleCopy.SAVE) and hasAnyAncestor(hasTestTag("rename.sheet"))).onFirst().performClick(); step(800)
            ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); step(600)
            if (exists("rename.sheet")) failures += "$where: save did not close the rename sheet"
            if (renamed != listOf("smoke trip")) failures += "$where: saved $renamed, wants [smoke trip]"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertEquals(listOf("smoke trip"), renamed)
    }
}
