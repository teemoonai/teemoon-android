// design: 1.1.2 light round 2b, "Lift" (the maintainer 2026-11-25, "Lift is good") — Android-native, no iOS source: iOS is pinned dark.
// Hairline-weight glyphs for light, standing in for the stock Material icons on the chrome (menu, settings, close, +, web,
// the title chevron; the web chip keeps iOS's magnifier, the maintainer 2026-11-25). One stroke weight, 1.5dp, round caps. Since pm 2026-11-29 (q13) dark draws them too:
// one glyph per action in both modes.
package ai.teemoon.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The chrome's line glyph for a stock icon (both appearances), or null when there is none (the caller draws the stock icon). */
fun lightGlyphFor(icon: ImageVector): (DrawScope.(Color) -> Unit)? = when (icon) {
    Icons.AutoMirrored.Filled.List -> { c -> menu(c) }
    Icons.Filled.Settings -> { c -> sliders(c) }
    Icons.Filled.Close -> { c -> cross(c) }
    Icons.Filled.Add -> { c -> plus(c) }
    Icons.Filled.KeyboardArrowDown -> { c -> chevronDown(c) }
    else -> null
}

@Composable
fun LightGlyph(draw: DrawScope.(Color) -> Unit, tint: Color, size: Dp, modifier: Modifier = Modifier) = Canvas(modifier.size(size)) { draw(tint) }

private val STROKE = 1.5.dp
private fun DrawScope.line(c: Color, a: Offset, b: Offset) = drawLine(c, a, b, STROKE.toPx(), StrokeCap.Round)

/** Two strokes, the lower one shorter: a list, quieter than three bars. */
private fun DrawScope.menu(c: Color) { val w = size.width; val h = size.height
    line(c, Offset(w * 0.16f, h * 0.36f), Offset(w * 0.84f, h * 0.36f)); line(c, Offset(w * 0.16f, h * 0.64f), Offset(w * 0.6f, h * 0.64f)) }

/** Two sliders with their knobs: settings without a gear. */
private fun DrawScope.sliders(c: Color) { val w = size.width; val h = size.height; val r = w * 0.11f; val s = Stroke(STROKE.toPx())
    line(c, Offset(w * 0.12f, h * 0.34f), Offset(w * 0.52f, h * 0.34f)); line(c, Offset(w * 0.52f + 2 * r, h * 0.34f), Offset(w * 0.88f, h * 0.34f))
    drawCircle(c, r, Offset(w * 0.52f + r, h * 0.34f), style = s)
    line(c, Offset(w * 0.12f, h * 0.68f), Offset(w * 0.3f, h * 0.68f)); line(c, Offset(w * 0.3f + 2 * r, h * 0.68f), Offset(w * 0.88f, h * 0.68f))
    drawCircle(c, r, Offset(w * 0.3f + r, h * 0.68f), style = s) }

private fun DrawScope.cross(c: Color) { val w = size.width; val h = size.height
    line(c, Offset(w * 0.26f, h * 0.26f), Offset(w * 0.74f, h * 0.74f)); line(c, Offset(w * 0.74f, h * 0.26f), Offset(w * 0.26f, h * 0.74f)) }

private fun DrawScope.plus(c: Color) { val w = size.width; val h = size.height
    line(c, Offset(w * 0.5f, h * 0.2f), Offset(w * 0.5f, h * 0.8f)); line(c, Offset(w * 0.2f, h * 0.5f), Offset(w * 0.8f, h * 0.5f)) }

private fun DrawScope.chevronDown(c: Color) { val w = size.width; val h = size.height
    line(c, Offset(w * 0.3f, h * 0.42f), Offset(w * 0.5f, h * 0.6f)); line(c, Offset(w * 0.5f, h * 0.6f), Offset(w * 0.7f, h * 0.42f)) }
