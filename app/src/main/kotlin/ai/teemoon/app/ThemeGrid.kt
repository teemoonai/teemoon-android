// design: Android leads (1.2.0 themes). Settings → appearance opens on the theme grid (the maintainer 2026-12-01, pm: "should theme
//         be the first thing in the appearance settings panel? is the way we're presenting the themes in the list the best
//         way to have the user preview and select?"; he picked variant "A", the grid of mini chat screens, over a carousel
//         and a live page: the planning notes). Each theme is the real chat screen in that
//         theme and the current mode, scaled down; a tap applies it. Replaces the theme cards' pushed page.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * The grid's measures, and how many columns it takes. A miniature draws the chat at [MINI_W] × [MINI_H] and scales it to
 * its cell; its text stays at font scale 1.0 (it is a picture of the chat), so what decides the columns is how small that
 * picture gets against the reader's font scale. The rule, measured on the variants' stills (the planning notes
 * appearance-variants): the chat's 17 sp body, scaled, must stay at least [MIN_BODY_SP] × the font scale. At 411 dp two
 * columns give 183.5 dp cells, a 0.51 scale, 8.7 sp: two columns up to font scale 1.44, one at 1.5 and 2.0. On a 360 dp
 * phone (158 dp cells, 0.44) the switch is at 1.24. ThemeGridGeometryTest pins these.
 */
object ThemeGridGeometry {
    /** The miniature's tag: a picture of a chat, whose own controls are not the page's. */
    const val MINI_TAG = "theme.mini"
    val MINI_W = 360.dp
    val MINI_H = 470.dp
    val SIDE = 16.dp
    val GAP = 12.dp
    /** The chat body's size; the scaled body must read at [MIN_BODY_SP] × font scale or more. */
    const val BODY_SP = 17f
    const val MIN_BODY_SP = 6f
    const val MAX_COLUMNS = 2
    /** One column: the miniature no wider than this, centred (a full-width chat per theme made the page ~4,000 dp at 2.0). */
    val ONE_COLUMN_MAX = 300.dp

    fun cellWidth(available: Dp, columns: Int): Dp = (available - SIDE * 2 - GAP * (columns - 1)) / columns
    fun scale(cell: Dp): Float = cell / MINI_W
    fun reads(cell: Dp, fontScale: Float): Boolean = BODY_SP * scale(cell) >= MIN_BODY_SP * fontScale.coerceAtLeast(1f)
    fun columns(available: Dp, fontScale: Float): Int = (MAX_COLUMNS downTo 2).firstOrNull { reads(cellWidth(available, it), fontScale) } ?: 1
    /** The miniature's width in a cell of [columns]. */
    fun miniWidth(available: Dp, columns: Int): Dp = cellWidth(available, columns).let { if (columns == 1) minOf(it, ONE_COLUMN_MAX) else it }
}

/**
 * One theme's chat: the real [ChatScreen] in [theme] at [dark], the approved preview turn in it, drawn at
 * [ThemeGridGeometry.MINI_W] × [ThemeGridGeometry.MINI_H] and scaled to the width it is given. Not interactive and silent
 * to TalkBack: the grid's cell is the control. Its text stays at font scale 1.0 (see [ThemeGridGeometry]).
 *
 * Drawn once, then a picture (perf/120-theme-grid-scroll, the maintainer 2026-12-08 on the Pixel: "Setting appearance themes is not
 * smoothly scrolling"). Live, each mini chat redrew on every scroll frame: its ground reads its position in the root in
 * the draw phase (themePattern, so the chat's dots line up across its pieces), and the edge host under it re-recorded its
 * picture and its blur layers each time, seven chats a frame (ThemeGridScrollCostTest: 630 edge-host draws over 120 frames).
 * So the chat is composed and drawn live until it has settled, recorded once into a bitmap, and from then on the cell draws
 * that bitmap at the same pixel size and the live chat leaves the composition. A new theme, mode, density, font scale or
 * width draws it live once more (the key). The same shape as the theme row's characters (ThemeRow.kt, rasterised once).
 */
@Composable
fun ThemeMiniChat(theme: ThemeSpec, dark: Boolean, modifier: Modifier = Modifier) {
    val d = LocalDensity.current
    // a picture, not controls: TalkBack never reaches inside (the merged tree drops it); the tag lets the sweep, which walks
    // the unmerged tree where cleared nodes still show, skip it
    BoxWithConstraints(modifier.clearAndSetSemantics { testTag = ThemeGridGeometry.MINI_TAG }) {
        val width = maxWidth
        val key = MiniChatRaster.Key(theme, dark, d.density, d.fontScale, constraints.maxWidth)
        var shot by remember(key) { mutableStateOf<ImageBitmap?>(null) }
        val picture = shot
        if (picture != null && MiniChatRaster.enabled) {
            // the picture, at the live chat's own pixel size: drawn as it was, then only moved by the scroll
            Layout({}, Modifier.drawBehind { drawImage(picture) }) { _, _ -> layout(picture.width, picture.height) {} }
        } else {
            val layer = rememberGraphicsLayer()
            // the live chat's draws (a plain count: a state read and written in the draw would redraw it for ever); [drew]
            // carries it out to the picture's wait, [poke] asks for one more draw
            val draws = remember(key) { IntArray(1) }
            val drew = remember(key) { mutableIntStateOf(0) }
            val poke = remember(key) { mutableIntStateOf(0) }
            Box(Modifier.drawWithContent {
                poke.intValue
                layer.record { this@drawWithContent.drawContent() }; drawLayer(layer)
                drew.intValue = ++draws[0]
            }) {
                LiveMiniChat(theme, dark, width)
            }
            if (MiniChatRaster.enabled) LaunchedEffect(key) {
                // settled: the title block and the composer are measured after the first frame (onGloballyPositioned) and the
                // transcript pads to them in the next; then still: no draw for [STILL_FRAMES] frames (the character's
                // entrance and the list's first scroll draw every frame), or [MAX_SETTLE_FRAMES] at the most
                repeat(MiniChatRaster.SETTLE_FRAMES) { withFrameNanos { } }
                var seen = -1; var still = 0; var n = 0
                while (still < MiniChatRaster.STILL_FRAMES && n < MiniChatRaster.MAX_SETTLE_FRAMES) {
                    withFrameNanos { }; n++
                    if (draws[0] == seen) still++ else { seen = draws[0]; still = 0 }
                }
                // one recording of the still chat (the window draws only when asked on the JVM: waiting asks for no frame)
                val before = draws[0]
                poke.intValue++
                snapshotFlow { drew.intValue }.first { it > before }
                shot = layer.toImageBitmap()
                MiniChatRaster.rasters++
            }
        }
    }
}

/** The mini chats' pictures: the switch the tests turn off to compare with the live chats, and a count of the pictures taken. */
object MiniChatRaster {
    /** What a picture is drawn for: any change draws the chat live once more. */
    data class Key(val theme: ThemeSpec, val dark: Boolean, val density: Float, val fontScale: Float, val widthPx: Int)
    const val SETTLE_FRAMES = 4
    const val STILL_FRAMES = 3
    const val MAX_SETTLE_FRAMES = 90
    /** Test hook: false draws every mini chat live, as before the pictures. */
    @Volatile var enabled = true
    /** Pictures taken; written on the main thread, read by the tests only. */
    @Volatile var rasters = 0
}

/** The mini chat itself: the real chat screen at the miniature's size, scaled to [width]. */
@Composable
private fun LiveMiniChat(theme: ThemeSpec, dark: Boolean, width: Dp) {
    val vm = remember(theme) {
        ChatViewModel().apply {
            restore(listOf(
                MessageEntity("preview.ask", "preview", "user", ThemeCopy.PREVIEW_ASK, 0L, isE2EE = true),
                MessageEntity("preview.reply", "preview", "assistant", ThemeCopy.PREVIEW_REPLY, 0L, isE2EE = true)))
        }
    }
    val d = LocalDensity.current
    Scaled(ThemeGridGeometry.MINI_W, ThemeGridGeometry.MINI_H, ThemeGridGeometry.scale(width)) {
        // a picture: its character does not idle (LocalCharacterIdles), so the grid runs no animation per cell
        CompositionLocalProvider(LocalDensity provides Density(d.density, 1f), LocalTranscriptChrome provides null, LocalCharacterIdles provides false) {
            TeemoonTheme(theme = theme, dark = dark) {
                Box(Modifier.consumeWindowInsets(WindowInsets.safeDrawing)) {
                    ChatScreen(vm = vm, title = "teemoon", focusOnEmpty = false, hasProvider = true, hasAnySetup = true,
                        whereModel = "glm-5.2", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD,
                        webSearchState = WebSearchChipState.OFF, pickImages = null)
                }
            }
        }
    }
}

/** Measures [content] at [w] × [h] and draws it at [scale] from the top left; the slot is the scaled size. */
@Composable
private fun Scaled(w: Dp, h: Dp, scale: Float, content: @Composable () -> Unit) {
    Layout(content, Modifier.clipToBounds()) { ms, _ ->
        val wp = w.roundToPx(); val hp = h.roundToPx()
        val p = ms.first().measure(Constraints.fixed(wp, hp))
        layout((wp * scale).roundToInt(), (hp * scale).roundToInt()) {
            p.placeWithLayer(0, 0) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
        }
    }
}

/**
 * The themes as a grid of mini chats, [themes] in order, [ThemeGridGeometry.columns] across. Each cell is one control for
 * TalkBack: "<name> theme", a radio button, selected or not. The selected one has a 3 dp ink ring and a check by its name.
 */
@Composable
fun ThemeGrid(selected: ThemeSpec, onPick: (ThemeSpec) -> Unit, modifier: Modifier = Modifier, themes: List<ThemeSpec> = Themes.all) {
    val dark = TeemoonColors.palette.dark
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth().testTag("appearance.theme")) {
        val columns = ThemeGridGeometry.columns(maxWidth, fontScale)
        val mini = ThemeGridGeometry.miniWidth(maxWidth, columns)
        Column(Modifier.fillMaxWidth().padding(horizontal = ThemeGridGeometry.SIDE).testTag("theme.grid.columns.$columns"),
            verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            for (row in themes.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(ThemeGridGeometry.GAP)) {
                for (t in row) ThemeGridCell(t, t == selected, dark, onPick = { onPick(t) }, Modifier.width(mini))
                repeat(columns - row.size) { Spacer(Modifier.width(mini)) }
            }
        }
    }
}

@Composable
private fun ThemeGridCell(theme: ThemeSpec, selected: Boolean, dark: Boolean, onPick: () -> Unit, modifier: Modifier) {
    val shape = ContinuousCornerShape(14.dp)
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = ThemeCopy.a11y(theme.name); role = Role.RadioButton; this.selected = selected }
        .testTag("theme.grid.${theme.id.stored}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.clip(shape).border(if (selected) 3.dp else 1.dp, if (selected) TeemoonColors.label else TeemoonColors.separator, shape)) {
            ThemeMiniChat(theme, dark, Modifier.fillMaxWidth())
            // over the chat, so none of its own controls takes the tap
            Box(Modifier.matchParentSize().clickable(onClick = onPick))
        }
        // the cell's label is "<name> theme" (above): the name and the check stay out of what TalkBack reads; the check is
        // tagged for the tests, which read the unmerged tree
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
            if (selected) Icon(Icons.Filled.Check, null, tint = TeemoonColors.label, modifier = Modifier.size(16.dp).semantics { hideFromAccessibility() }.testTag("theme.grid.check"))
            Text(theme.name, style = MaterialTheme.typography.bodyMedium, color = if (selected) TeemoonColors.label else TeemoonColors.secondaryLabel,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, textAlign = TextAlign.Center, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}
