// Lift (1.1.2 light, the maintainer 2026-11-25): every screen that has dark goldens is drawn light too, and at the largest text
// size in light. A snapshot class is `abstract class XLooks(light, lightScale)` with `class XSnapshotTest` (dark, the
// golden it always had: [lookOf] hands its config back untouched), `class XLightSnapshotTest` and, where the screen has
// no largest-text golden of its own, `class XLightLargestTextSnapshotTest`.
package ai.teemoon.app

import app.cash.paparazzi.DeviceConfig
import com.android.resources.NightMode

/**
 * The device for one look. Dark: [config] exactly, so dark goldens stay byte-identical. Light: the system in day mode,
 * and with [lightScale] the font at that scale on a screen as much taller, so the grown page is drawn whole rather
 * than cut off at the old height (the rule renders it unscaled).
 */
internal fun lookOf(config: DeviceConfig, light: Boolean, lightScale: Float?): DeviceConfig {
    if (!light) return config
    val scaled = lightScale?.takeIf { it > config.fontScale }
    return config.copy(nightMode = NightMode.NOTNIGHT, fontScale = scaled ?: config.fontScale,
        screenHeight = scaled?.let { (config.screenHeight * it / config.fontScale).toInt() } ?: config.screenHeight)
}

/**
 * The canvas under the content: Paparazzi's default dark theme for dark (its goldens unchanged), the light one for
 * light, so a light golden shows no dark block below a short page.
 */
internal fun paparazziTheme(light: Boolean): String = if (light) "android:Theme.Material.Light.NoActionBar.Fullscreen" else "android:Theme.Material.NoActionBar.Fullscreen"

/**
 * The default theme's jump character strip at mdpi (1.2.0 jump characters: the full moon B3 rises behind the composer's corner
 * and the composer block reserves the part above the edge, 0.534 of its 76dp box, JumpCharacterGeometry.visible): a snapshot that
 * pins the chat's chrome adds it to the inset. JumpCharacterLogicTest holds it to the theme. (Moved here from
 * JumpToLatestSnapshotTest, cut 2026-12-05.)
 */
internal const val JUMP_STRIP_MDPI = 41
