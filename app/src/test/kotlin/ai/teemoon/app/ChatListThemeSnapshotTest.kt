// The chats list beside settings, themed as settings is (the maintainer via pm 2026-12-06: "the chat list looks half themed"; iOS
// 61746cb7): mochi, nap cat and teemoon, light and dark, and teemoon at the largest text. Each golden is the two sheets
// side by side, so a title, preview, date, header or divider that is not settings' shows beside the one that is. The
// measured half is ChatListThemeTest.
package ai.teemoon.app

import ai.teemoon.chat.ThreadEntity
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class ChatListThemeLooks(private val light: Boolean, private val scale: Float = 1f) {
    private val pair = DeviceConfig.PIXEL_5.copy(screenWidth = 822, screenHeight = if (scale > 1f) 1400 else 891, density = Density.MEDIUM, fontScale = scale)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(pair, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val mode get() = (if (light) "light" else "dark") + (if (scale > 1f) "-largest" else "")

    private val now = 1_764_979_200_000L   // 2025-12-06 00:00 UTC; the rows sit in today, yesterday and the week before
    private val threads = listOf(
        ThreadEntity("t1", "packing list for lisbon", now + 9 * 3_600_000L),
        ThreadEntity("t2", "what is a trusted execution environment?", now + 7 * 3_600_000L),
        ThreadEntity("t3", "rewrite my cover letter", now - 5 * 3_600_000L),
        ThreadEntity("t4", "symptoms of iron deficiency", now - 3 * 86_400_000L),
        ThreadEntity("t5", "summarise the lease agreement", now - 4 * 86_400_000L),
    )
    private val previews = mapOf(
        "t1" to "a light rain jacket, two pairs of shoes and a power adapter.",
        "t2" to "a sealed part of the chip that even the host cannot read.",
        "t3" to "here is a tighter version that leads with the result.",
        "t4" to "tiredness, pale skin and cold hands are the common ones.",
        "t5" to "the deposit is returned within thirty days of moving out.",
    )

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { savedZone?.let { TimeZone.setDefault(it) } }

    protected fun shot(theme: ThemeSpec) = paparazzi.snapshot("${theme.id.stored}_$mode") { SnapshotLanding { TeemoonTheme(theme = theme, dark = !light) {
        // both are sheets over the chat, on the sheet's rung, as the app presents them
        val p = LocalTeemoonPalette.current
        CompositionLocalProvider(LocalTeemoonPalette provides p.elevated()) {
            Surface(color = TeemoonColors.groupedBackground) {
                Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        ThreadsScreen(threads, onOpen = {}, onNew = {}, onClose = {}, previews = previews, nowMs = { now + 12 * 3_600_000L })
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        SettingsRootScreen(managedCount = 2, developerMode = false, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {},
                            onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {})
                    }
                }
            }
        }
    } } }
}

abstract class ChatListThemeModeLooks(light: Boolean) : ChatListThemeLooks(light) {
    @Test fun mochi() = shot(Themes.MOCHI)
    @Test fun napCat() = shot(Themes.NAP_CAT)
    @Test fun teemoon() = shot(Themes.TEEMOON)
}

class ChatListThemeDarkSnapshotTest : ChatListThemeModeLooks(light = false)
class ChatListThemeLightSnapshotTest : ChatListThemeModeLooks(light = true)

/** The phone's largest font (200%): the titles and dates still fit their rows; teemoon, dark. */
class ChatListThemeLargestSnapshotTest : ChatListThemeLooks(light = false, scale = 2f) {
    @Test fun teemoon() = shot(Themes.TEEMOON)
}
