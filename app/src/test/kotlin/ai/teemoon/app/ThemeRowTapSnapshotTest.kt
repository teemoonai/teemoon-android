//  (review picked variant A 2026-12-12; variants/121-character-tap bf7c14b, proof/13/A): the chat at the end, its theme
// row closed and open after a tap on the character — the same row the long press opens, in place, the current theme
// hopped with its name, no scrim, blur or zoom — for teemoon and pond, dark and light. The open row is a settled sticky
// session (ThemeRowSession.settled, as ThemeRowFitTest draws it): its motion is ThemeRowTapTest's (the motion JVM).
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.Before
import org.junit.Rule
import org.junit.Test

abstract class ThemeRowTapLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 412, screenHeight = 915, density = Density.MEDIUM)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val mode get() = if (light) "light" else "dark"

    @Before fun setUp() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    /** Two exchanges, the reader at the end: the jump is not offered, so a tap on the character is the row's. */
    private fun vm(): ChatViewModel {
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val now = 1_756_900_000_000L
        vm.restore((0 until 2).flatMap { i -> listOf(
            MessageEntity("u$i", "t1", "user", listOf("what is a trusted execution environment?", "so my data never leaves it?")[i], now + i * 2_000),
            MessageEntity("a$i", "t1", "assistant", listOf("A sealed part of the processor that runs code where even the host can't look in.",
                "Exactly. Your words go in, the model runs inside, and only the reply comes back out.")[i], now + i * 2_000 + 1_000)) })
        return vm
    }

    protected fun shot(theme: ThemeSpec, open: Boolean) = paparazzi.snapshot("${theme.id.stored}_${mode}_${if (open) "open" else "closed"}") {
        SnapshotLanding {
            val settings = remember { AppSettings(InMemoryPrefs()).apply { appTheme = theme.id } }
            val switcher = remember { ThemeSwitcher(saved = { settings.appTheme }, save = { settings.appTheme = it }) }
            val start = Themes.all.indexOfFirst { it.id == theme.id }
            remember { if (open) switcher.row = ThemeRowSession.settled(start, Themes.all.size, hover = start, sticky = true) }
            TeemoonTheme(theme = switcher.shownSpec, materialFrom = switcher.savedSpec, dark = !light) {
                CompositionLocalProvider(LocalThemeSwitcher provides switcher) {
                    ThemeRowHost {
                        ChatScreen(focusOnEmpty = false, vm = remember { vm() }, title = "a short chat", hasProvider = true, onOpenSettings = {},
                            webSearchState = WebSearchChipState.OFF, whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD,
                            onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    }
                }
            }
        }
    }

    @Test fun teemoonClosed() = shot(Themes.TEEMOON, open = false)
    @Test fun teemoonOpen() = shot(Themes.TEEMOON, open = true)
    @Test fun pondClosed() = shot(Themes.POND, open = false)
    @Test fun pondOpen() = shot(Themes.POND, open = true)
}

class ThemeRowTapDarkSnapshotTest : ThemeRowTapLooks(light = false)
class ThemeRowTapLightSnapshotTest : ThemeRowTapLooks(light = true)
