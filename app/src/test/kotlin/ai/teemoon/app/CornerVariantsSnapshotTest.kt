// Backlog #63 (the maintainer 2026-12-13: "in ios the corners are designed so that they look correct next to each other but in
// android, we're using the standard rounded corner and it doesnt look right next to the circle buttons"). VARIANTS, not
// baselines: nothing here is shipped, and no shipped file reads [CornerVariant]. Each variant is drawn with the shipped parts
// (NavBar, CircleButton, GroupedPage, InsetGroup, EvidenceCard, Composer, AlertColors) inside a frame that varies only
// the corner and the button's inset:
//   A  today: the sheet at rest is IosSheet's 52 - 8 = 44 dp circular corner (Paparazzi has no display radius, so
//      screenCorner() falls back to 52), its X a 44 dp disc 16 dp under the top and 8 dp in from the start; the composer
//      panel a 30 dp continuous corner round 34 dp discs 8 dp from its sides and bottom; the alert a 28 dp circular corner
//      round 48 dp capsules 20 dp in.
//   B  concentric, plain arcs: ONE token ([ConcentricCorners.radius]) makes each corner the button's radius plus the gap
//      to it, the same gap on both sides of the corner. Sheet: 22 + 16 = 38 (the X moves 8 dp in, to 16 from the start,
//      as its 16 from the top); composer: 17 + 8 = 25.
//   C  B with continuous corners (ContinuousCornerShape's Figma 60% smoothing, already held to iOS's edge by
//      SheetCornerProfileTest; no new dependency), drawn the cheap way (CornerVariantShapes.kt, C_GROUND): the sheet's
//      continuous ground drawn from one cached outline, its content clipped by the native circle inside it.
//   D  C on every rounded container that holds a round button (the sites are listed in the report and below): here the
//      sheet and the composer as in C, and the alert at 24 + 20 = 44 continuous.
// Record on the Mac or in the cloud: `./gradlew :app:recordPaparazziDebug --tests 'ai.teemoon.app.CornerVariants*'`.
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CornerVariantsTokenTest {
    @Test fun theConcentricRadiiAreTheButtonsRadiusPlusTheGap() {
        assertEquals(38.dp, ConcentricCorners.SHEET)
        assertEquals(25.dp, ConcentricCorners.COMPOSER)
        assertEquals(44.dp, ConcentricCorners.ALERT)
    }

    @Test fun todayIsWhatTheShippedCodeDraws() {
        assertEquals("IosSheet at rest in a snapshot", 44.dp, CornerVariantShapes.TODAY_SHEET)
        assertEquals(30.dp, ComposerSpacing.PANEL_RADIUS)
        assertEquals(34.dp, ComposerSpacing.ROW_ITEM)
        assertEquals(8.dp, ComposerSpacing.ROW_EDGE)
    }
}

abstract class CornerVariantsLooks(private val light: Boolean) {
    // 2x, kept at device resolution: a corner is a few dp of curve, and Paparazzi's 1000 px cap would halve it
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 822, screenHeight = 760, density = Density.XHIGH)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))

    private fun shoot(content: @Composable () -> Unit) = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { content() } } }

    // ── the sheet: the trust sheet's header at rest over the dimmed chat ──

    /**
     * IosSheet's frame at its resting detent, copied (it cannot be told a corner): 8 dp in from the sides, its ground in the
     * shape and the clip trimming the page, the page 16 dp under the top edge, the grabber off as on the trust sheet.
     */
    @Composable private fun SheetFrame(v: CornerVariant) {
        // the chat under the scrim stands in as a mid grey, so the sheet's edge reads in dark as in light (the real dark
        // chat is nearly the sheet's own black, which hides the corner the review is about)
        Box(Modifier.fillMaxSize().background(Color(0xFF8E8E93))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            Box(Modifier.fillMaxSize().padding(top = 56.dp).padding(horizontal = SHEET_SIDE_INSET)
                .sheetCorners(CornerVariantShapes.sheetMode(v), TeemoonColors.groupedBackground)
                .consumeWindowInsets(WindowInsets.statusBars).consumeWindowInsets(WindowInsets.navigationBars)) {
                Box(Modifier.fillMaxSize().padding(top = 16.dp)) {
                    val extra = CornerVariantShapes.xStart(v) - CornerVariantShapes.TODAY_X_START
                    GroupedPage(header = {
                        NavBar("who can read this?", leading = { CircleButton(Icons.Filled.Close, "close", {}) }, modifier = Modifier.padding(horizontal = extra))
                    }, topInset = 20.dp) {
                        InsetGroup { InsetRow("everyday", chevron = true); InsetRow("expert", chevron = true) }
                        Spacer(Modifier.height(24.dp))
                        Box(Modifier.padding(horizontal = 16.dp)) { EvidenceCard("evidence", "a trust ladder card") { Text("sealed") } }
                    }
                }
            }
        }
    }

    @Test fun sheet_A() = shoot { SheetFrame(CornerVariant.A) }
    @Test fun sheet_B() = shoot { SheetFrame(CornerVariant.B) }
    @Test fun sheet_C() = shoot { SheetFrame(CornerVariant.C) }
    @Test fun sheet_D() = shoot { SheetFrame(CornerVariant.D) }

    // ── the card: the composer panel (its "+" and send discs sit in its bottom corners), and the alert for D ──

    /**
     * The shipped composer with its own corner switched off (the theme's panelRadius 0: a plain rect), inside a frame of the
     * variant's shape that draws what the panel draws in it: dark, the clip and the hairline; light, Lift's floating surface.
     */
    @Composable private fun ComposerIn(v: CornerVariant) {
        val composer: @Composable () -> Unit = {
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { iconOnly -> WhereChip("gemma 4 e2b", "on this device", ai.teemoon.providers.WhereLocality.PHONE, onClick = {}, iconOnly = iconOnly) },
                webChip = { iconOnly -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = iconOnly) })
        }
        val shape = CornerVariantShapes.composerShape(v) ?: return composer()
        val axes = LocalThemeAxes.current
        val frame = if (LocalLightStyle.current != null) Modifier.floatingSurface(shape, Color.Transparent)
            else Modifier.clip(shape).border(ComposerSpacing.PANEL_EDGE, TeemoonColors.separator, shape)
        Box(frame) { CompositionLocalProvider(LocalThemeAxes provides axes.copy(shape = axes.shape.copy(panelRadius = 0.dp))) { composer() } }
    }

    /** IosAlertCard with its corner as a parameter (the shipped card hardcodes themeCorners(28)); colours from AlertColors. */
    @Composable private fun AlertIn(v: CornerVariant) {
        val s = ThreadsAlerts.deleteChat({}, {})
        val shape = CornerVariantShapes.alertShape(v) ?: return IosAlertCard(s.title, s.message, s.actions, s.destructive)
        val c = AlertColors.of(TeemoonColors.palette, LocalLightStyle.current)
        Column(Modifier.fillMaxWidth().clip(shape).background(c.card).then(c.edge?.let { Modifier.border(0.5.dp, it, shape) } ?: Modifier).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s.title.isNotEmpty()) Text(s.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = c.title)
            if (s.message.isNotEmpty()) Text(s.message, style = MaterialTheme.typography.bodyMedium, color = c.message, modifier = Modifier.padding(bottom = 6.dp))
            s.actions.forEach { (label, act) ->
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.button).clickable(onClick = act)
                    .padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = if (label in s.destructive) c.destructive else c.accent)
                }
            }
        }
    }

    @Composable private fun Cards(v: CornerVariant) = Column(Modifier.fillMaxSize().background(TeemoonColors.background).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(32.dp)) {
        ComposerIn(v)
        Box(Modifier.padding(horizontal = 32.dp)) { AlertIn(v) }
    }

    @Test fun card_A() = shoot { Cards(CornerVariant.A) }
    @Test fun card_B() = shoot { Cards(CornerVariant.B) }
    @Test fun card_C() = shoot { Cards(CornerVariant.C) }
    @Test fun card_D() = shoot { Cards(CornerVariant.D) }
}

class CornerVariantsSnapshotTest : CornerVariantsLooks(light = false)
class CornerVariantsLightSnapshotTest : CornerVariantsLooks(light = true)
