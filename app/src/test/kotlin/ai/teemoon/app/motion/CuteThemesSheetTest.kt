// The cute themes' contact sheet (1.2.0, round 2; the maintainer 2026-12-01 in review, "Add to 1.2.0"): every theme in Themes.all, dark
// and light, the chat under a Pixel's bars (a user turn, a reply with a link and the jump character on the composer) and the
// character alone at 160 dp on the theme's ground. Evidence only: it runs with TEEMOON_CUTE_OUT set (the folder the images go
// to; the planning notes lays them out). Robolectric with native graphics, the motion package's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.LocalMoonDate
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xxhdpi", application = android.app.Application::class)
class CuteThemesSheetTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var theme by mutableStateOf(Themes.TEEMOON)
    private var dark by mutableStateOf(true)
    private var alone by mutableStateOf(false)
    private var round by mutableStateOf(0)
    private var vm: ChatViewModel? = null

    private fun newChat(): ChatViewModel {
        val m = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val now = 1_756_900_000_000L
        m.restore(listOf(
            MessageEntity("u0", "t1", "user", "how long does the check take?", now),
            MessageEntity("a0", "t1", "assistant", "About 70% of it is the hardware report, which takes 2–3 seconds; the rest is the signature check. " +
                "The [attestation guide](https://example.com) has the steps.", now + 1_000, generatingTimeMs = 4_300)))
        return m
    }

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    @Test fun everyThemeDarkAndLightChatAndCharacter() {
        val out = System.getenv("TEEMOON_CUTE_OUT")?.let { java.io.File(it).apply { mkdirs() } }
        assumeTrue("set TEEMOON_CUTE_OUT to render the cute themes' sheet", out != null)
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        vm = newChat()
        rule.mainClock.autoAdvance = false
        rule.setContent { key(round) { val m = vm!!
            TeemoonTheme(theme = theme, dark = dark) {
                CompositionLocalProvider(LocalMoonDate provides java.time.LocalDate.of(2026, 11, 14)) {
                    if (alone) Box(Modifier.testTag("alone").background(theme.colors(dark).ground).padding(20.dp)) {
                        Image(painterResource(theme.character!!.drawable), null, Modifier.size(160.dp))
                        theme.character!!.part.takeIf { it != 0 }?.let { Image(painterResource(it), null, Modifier.size(160.dp)) }
                    } else ChatScreen(focusOnEmpty = false, vm = m, title = theme.name, hasProvider = true, onOpenSettings = {}, onBack = {}, webSearchState = WebSearchChipState.OFF,
                        whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                }
            }
        } }
        val d = rule.activity.resources.displayMetrics.density
        val bars = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (24 * d).toInt(), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (48 * d).toInt())).build()
        for (t: ThemeSpec in Themes.all) for (dk in listOf(true, false)) for (a in listOf(false, true)) {
            vm = newChat(); rule.runOnIdle { theme = t; dark = dk; alone = a; round++ }
            rule.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(rule.activity.window.decorView, bars) }
            step(1_500)
            val bmp = (if (a) rule.onNodeWithTag("alone") else rule.onRoot()).captureToImage().asAndroidBitmap()
            val name = "${t.id.stored}_${if (dk) "dark" else "light"}_${if (a) "character" else "chat"}.png"
            java.io.File(out, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
