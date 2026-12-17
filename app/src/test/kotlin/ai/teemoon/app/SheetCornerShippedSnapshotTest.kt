// Backlog #63 (pm's decision 2026-12-14, variant B with the display's corner): the shipped IosSheet at rest with a header of
// round buttons (the X at the start, "+" at the end), over a grey stand-in for the dimmed chat so the edge reads in dark too.
// Paparazzi reports no display radius, so the sheet takes IosSheet's 52 dp fallback: the corner 44 at rest, the buttons 22 in.
// proof/63/shipped_corner_3x.png is this golden's top-start corner before and after.
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test

abstract class SheetCornerShippedLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 822, screenHeight = 1400, density = Density.XHIGH)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))

    @Test fun sheetAtRest() = paparazzi.snapshot {
        TeemoonTheme(dark = !light) {
            Surface {
                Box(Modifier.fillMaxSize().background(Color(0xFF8E8E93))) {
                    IosSheet(visible = true, tops = listOf(SheetDetents.MEDIUM), onDismiss = {}, grabber = true, containerColor = TeemoonColors.groupedBackground, atRest = true) {
                        GroupedPage(header = {
                            NavBar("chats", leading = { CircleButton(Icons.Filled.Close, "close", {}) }, trailing = { CircleButton(Icons.Filled.Add, "new chat", {}) })
                        }) {
                            InsetGroup { InsetRow("appearance", chevron = true); InsetRow("chats", chevron = true) }
                        }
                    }
                }
            }
        }
    }
}

class SheetCornerShippedSnapshotTest : SheetCornerShippedLooks(light = false)
class SheetCornerShippedLightSnapshotTest : SheetCornerShippedLooks(light = true)
