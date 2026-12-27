// ports: teemoon/Views/Settings/StartOverView.swift @ iOS port pending (1.3)
// Paparazzi baselines of teemoon play's start-over page: the toggle on (a new page), off, and the footer after a request
// that could not be written; and the settings root's "teemoon play" section. The page is src/playOnly's, which the JVM suite
// compiles on every run (app/build.gradle.kts). docs/flows/65-onboarding-android/ carries copies of the dark ones.
package ai.teemoon.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

abstract class StartOverLooks(private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 360, screenHeight = 640, density = com.android.resources.Density.MEDIUM), light, null),
        theme = paparazziTheme(light))

    private fun page(model: StartOverModel) = paparazzi.snapshot {
        TeemoonTheme(dark = !light) { Surface { StartOverScreen(model, onBack = {}, onConfirm = {}, onFaded = {}) } }
    }

    /** A new page: "keep downloaded gemma" on. */
    @Test fun startOver() = page(StartOverModel())
    @Test fun startOver_keepOff() = page(StartOverModel(keepGemma = false))
    /** The marker could not be written: the button's footer says why, and the page stays. */
    @Test fun startOver_failed() = page(StartOverModel().apply { runBlocking { confirm { throw java.io.IOException("no space left on device") } } })
    /** The settings root's play section, as its row draws (the root itself is SettingsScreensSnapshotTest's). */
    @Test fun settingsSection() = paparazzi.snapshot {
        TeemoonTheme(dark = !light) { Surface(Modifier.fillMaxSize(), color = TeemoonColors.groupedBackground) { Column { StartOverSettingsSection(onOpen = {}) } } }
    }
}

class StartOverSnapshotTest : StartOverLooks(light = false)
class StartOverLightSnapshotTest : StartOverLooks(light = true)
