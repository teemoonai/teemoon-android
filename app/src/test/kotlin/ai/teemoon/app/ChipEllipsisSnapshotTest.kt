// The thinking chip in mochi (M PLUS Rounded 1c), dark, at the default text size and the largest: the "…" on the baseline
// as three of the face's periods (the maintainer 2026-12-09, "not at period height"). ChipEllipsisBaselineTest measures it; these
// are the pictures, on a phone-density frame.
package ai.teemoon.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

abstract class ChipEllipsisLooks(fontScale: Float) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 1100, fontScale = fontScale), useDeviceResolution = true, theme = paparazziTheme(false))

    @Test fun mochiDark_thinkingChips() {
        val mochi = Themes.all.first { it.id == ThemeId.MOCHI }
        paparazzi.snapshot { TeemoonTheme(theme = mochi, dark = true) { Surface { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ActivityChip(ActivityState.Thinking, null)
            ActivityChip(ActivityState.Thinking, 45.0)
            ActivityChip(ActivityState.ThinkingHarder, 9.0)
            ActivityChip(ActivityState.Searching, null)
        } } } }
    }
}

class ChipEllipsisSnapshotTest : ChipEllipsisLooks(1f)
class ChipEllipsisLargestTextSnapshotTest : ChipEllipsisLooks(2f)
