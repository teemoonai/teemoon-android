// The chat's title bar (the maintainer 2026-11-14): Material's default — no hairline under it, its solid black the page's own,
// and that ground reaching 8 dp below the bottom of its round buttons, so text scrolled up disappears cleanly below
// them instead of running into them ("the chat text touches the round buttons"; "you can see a faint line below
// titlebar" — the lifted bar's hairline).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class TitleGroundTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** A long chat scrolled so text sits under the bar. */
    private fun scrolledChat() {
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val now = 1_756_900_000_000L
        val para = List(6) { "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext." }.joinToString(" ")
        vm.restore((0 until 12).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question $i", now + i * 2_000), MessageEntity("a$i", "t1", "assistant", para, now + i * 2_000 + 1_000)) })
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        rule.mainClock.advanceTimeBy(2_000)
        rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performScrollToIndex(8)
        rule.mainClock.advanceTimeBy(1_000)
    }

    @Test fun theBarsGroundReaches8dpBelowItsButtons() {
        scrolledChat()
        val bar = rule.onNodeWithTag("chat.titleBar", useUnmergedTree = true).getBoundsInRoot()
        // the merged node is the 44 dp clickable circle (the unmerged one is its 22 dp icon)
        val button = rule.onNodeWithContentDescription("settings").getBoundsInRoot()
        assertTrue("the ground ends ${(bar.bottom - button.bottom).value} dp below the button; 8 wanted", bar.bottom.value >= button.bottom.value + 8f - 0.5f)
    }

    @Test fun noHairlineUnderTheBarWhileScrolled() {
        scrolledChat()
        val bar = rule.onNodeWithTag("chat.titleBar", useUnmergedTree = true).getBoundsInRoot()
        val density = rule.activity.resources.displayMetrics.density
        val img = rule.onRoot().captureToImage().toPixelMap()
        val row = (bar.bottom.value * density).toInt() - 1
        // No hairline: a line is lit across the whole row in ONE colour. Since the soft top edge (the maintainer 2026-12-05, iOS) the rows under the pills
        // show the transcript blurred, so text there is lit, in many tones; before it this row was the page's own ground and the test asked for none lit
        // (it read 12 of 1233 px lit on b792cb3f, from the round buttons' shadows, and was already red there).
        val lit = (0 until img.width).map { x -> img[x, row] }.filter { c -> c.red > 0.02f || c.green > 0.02f || c.blue > 0.02f }
        val tones = lit.map { (it.red * 255).toInt() }.let { if (it.isEmpty()) 0 else it.max() - it.min() }
        assertTrue("the bar's last row has no hairline: ${lit.size} of ${img.width} px lit within $tones levels", lit.size < img.width * 0.9 || tones > 24)
    }
}
