// design: Android leads (1.2.0 themes). The theme card (since 2026-12-01 the picker is ThemeGrid.kt's grid; the card stays
//         for the square-shape check). Was: settings → appearance → theme: one card per theme, replacing the colour picker
//         (the maintainer, pm 2026-11-29: "I would think theme cards replace the color picker"; DECISION: one picker, theme cards
//         only). Mode (automatic / dark / light) stays its own row.
package ai.teemoon.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The theme page's words: the maintainer's WORDING GO (private notes, 2026-11-29, "Yes, as written"). ApprovedThemeWording120Test pins them. */
object ThemeCopy {
    /** The appearance row and the page's title; replaces "color". */
    const val THEME = "theme"

    // WORDING GO 2026-12-01 (the maintainer, pm, "Yes, as written"; private notes): the appearance grid's words.
    /** TalkBack's label for a theme in the grid; "selected" is the system's own, from the `selected` semantics. */
    fun a11y(themeName: String) = "$themeName theme"
    /** The grid's preview chat: the user's turn and the reply. */
    const val PREVIEW_ASK = "what's the moon doing tonight?"
    const val PREVIEW_REPLY = "a waxing crescent, about a third lit. it sets a little before midnight."
}

/**
 * One theme's card, drawn in that theme's own colours for the current mode: its ground, its name in its display font and
 * title colour (ThemeContrastTest holds the title on the ground at 4.5:1), five swatches (surface, bubble, accent fill,
 * accent text, ink) and its mascot if it has one. Selected: a 2dp ink ring and a check. One control for TalkBack: the
 * name, selected or not.
 */
@Composable
fun ThemeCard(theme: ThemeSpec, selected: Boolean, onPick: () -> Unit, modifier: Modifier = Modifier) {
    val dark = TeemoonColors.palette.dark
    val c = theme.colors(dark)
    val shape = themeCorners(16.dp)
    Row(modifier.fillMaxWidth().heightIn(min = 76.dp).clip(shape).background(c.ground)
        .border(if (selected) 2.dp else 1.dp, if (selected) TeemoonColors.label else TeemoonColors.separator, shape)
        .clickable(onClick = onPick).semantics(mergeDescendants = true) { role = Role.RadioButton; this.selected = selected }
        .testTag("theme.card.${theme.id.stored}").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val base = MaterialTheme.typography.titleMedium
            Text(theme.name, color = c.title, maxLines = 1,
                style = theme.type.display?.let { base.copy(fontFamily = it, fontWeight = FontWeight.Normal) } ?: base)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (s in listOf(c.card, c.bubble, c.accentFill, c.accentText, c.ink)) Swatch(s, c.separator)
            }
        }
        theme.character?.takeIf { it.mascot != null }?.let { Image(painterResource(it.drawable), contentDescription = null, modifier = Modifier.size(48.dp)) }
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = c.ink, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Swatch(colour: Color, edge: Color) = Box(Modifier.size(18.dp).clip(CircleShape).background(colour).border(1.dp, edge, CircleShape))

