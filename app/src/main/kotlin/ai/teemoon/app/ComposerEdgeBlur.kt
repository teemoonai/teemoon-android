// ports: teemoon/Views/Chat/ChatFadeBand.swift (iOS v1.2.0; ChatGlassFade's composer edge v3) and the way
//        teemoon/Views/Chat/TranscriptCollectionView.swift (iOS v1.2.0) lays its two edge bands over the transcript
//        (the maintainer 2026-12-04 via pm: sharp to the panel's top, a plain 2 dp blur under it; ref private notes)
//        teemoon/Views/Chat/TranscriptCollectionView.swift (iOS v1.2.0; the top is the system's soft scroll-edge effect: TitleEdge.kt; the maintainer 2026-12-05 "Good", private notes)
package ai.teemoon.app

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * How the chat's two edges are drawn. [BLUR]: Android 12+ (API 31), a RenderEffect blur of the transcript itself behind the title
 * bar and from the composer's middle down (the text above the panel is fully sharp), the composer glass over it. [SOLID]: Android 10-11
 * (no RenderEffect), and Reduce Transparency's stand-in ([systemReducesTransparency]): the page's own ground, whole from the panel's top
 * down (the 12 dp ramp above it is gone), the title bar solid. In the margin under the panel the ground is [ChatGlassFade.SOLID_MARGIN_DIM]
 * (text at half) on API 29-30, and whole (text hidden, iOS's Reduce Transparency) with the stand-in. iOS's "Reduce Transparency keeps
 * the solid ground" (ChatGlassFade.bottomStops / topStops, reduceTransparency) is this mode.
 */
internal enum class EdgeMode {
    BLUR, SOLID;
    companion object {
        fun of(sdk: Int, reduceTransparency: Boolean): EdgeMode = if (sdk >= Build.VERSION_CODES.S && !reduceTransparency) BLUR else SOLID
    }
}

/** A test's say over the mode (the JVM runs on one SDK, and layoutlib cannot blur). Null: the device's. */
internal val LocalEdgeModeOverride = staticCompositionLocalOf<EdgeMode?> { null }

/** What the composer reads to draw its panel as glass ([ChatGlassFade.PANEL_FILL] over the blurred transcript) or as its opaque fill. */
internal val LocalEdgeMode = staticCompositionLocalOf { EdgeMode.SOLID }

/**
 * Android's Reduce Transparency. Android has no such setting (iOS's UIAccessibility.isReduceTransparencyEnabled); the nearest
 * is "High contrast text" (Settings.Secure `high_text_contrast_enabled`, an unlisted key the framework reads and Settings
 * writes), which people turn on for the same reason, text that must stay legible. Read once when the screen opens
 * (docs/ANDROID_NATIVE.md, "Transcript edges").
 */
@Composable
internal fun systemReducesTransparency(): Boolean {
    val context = LocalContext.current
    return remember(context) { runCatching { android.provider.Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1 }.getOrDefault(false) }
}

@Composable
internal fun rememberEdgeMode(): EdgeMode {
    val override = LocalEdgeModeOverride.current
    val reduce = systemReducesTransparency()
    // layoutlib (Paparazzi) draws no RenderEffect: its snapshots show the fade
    if (FrameCostArms.edgeSolid) return EdgeMode.SOLID   // the device frame test's arm only (ThemeRowSlideJankTest)
    return override ?: if (LocalInspectionMode.current || android.os.Build.DEVICE == "layoutlib") EdgeMode.SOLID else EdgeMode.of(Build.VERSION.SDK_INT, reduce)
}

/**
 * The bands' arithmetic in dp from the host's top, over [ChatGlassFade]'s stops: where the bottom band starts (the panel's top, nothing above
 * it) and what a row at y reads — the blur weight and the ground's dim. [belowPanelTop] is the distance from the panel's top to the
 * host's bottom, the screen's edge the transcript runs to included.
 */
internal object ComposerEdgeBands {
    fun bottomTop(hostHeight: Double, belowPanelTop: Double): Double = hostHeight - belowPanelTop

    /** The bottom stops for a band [belowPanelTop] tall: the panel's ramp is iOS's 44 (its half is the panel's middle), the rest hidden. */
    fun bottomStops(belowPanelTop: Double, reduceTransparency: Boolean = false): List<ChatGlassFade.Stop> {
        val ramp = min(ChatGlassFade.PANEL_RAMP, belowPanelTop)
        return ChatGlassFade.bottomStops(ramp, belowPanelTop - ramp, 0.0, reduceTransparency)
    }

    fun bottomAt(y: Double, hostHeight: Double, belowPanelTop: Double, reduceTransparency: Boolean = false): ChatGlassFade.Stop {
        val h = max(belowPanelTop, 1.0)
        return sample(bottomStops(belowPanelTop, reduceTransparency), ((y - bottomTop(hostHeight, belowPanelTop)) / h).coerceIn(0.0, 1.0))
    }

    fun topAt(y: Double, titleHeight: Double, reduceTransparency: Boolean = false): ChatGlassFade.Stop {
        val h = max(max(titleHeight - ChatGlassFade.TOP_LIFT, 0.0) + ChatGlassFade.TOP_APPROACH, 1.0)
        return sample(ChatGlassFade.topStops(titleHeight, reduceTransparency), (y / h).coerceIn(0.0, 1.0))
    }

    /** The stops' linear interpolation at [t]; a repeated location is a step. */
    fun sample(stops: List<ChatGlassFade.Stop>, t: Double): ChatGlassFade.Stop {
        if (t <= stops.first().location) return stops.first()
        for (i in 1 until stops.size) {
            val a = stops[i - 1]; val b = stops[i]
            if (t <= b.location) {
                val span = b.location - a.location
                if (span <= 0.0) return b
                val f = (t - a.location) / span
                return ChatGlassFade.Stop(t, a.blur + (b.blur - a.blur) * f, a.dim + (b.dim - a.dim) * f)
            }
        }
        return stops.last()
    }
}

/** The bottom blur's radius: [ChatGlassFade.MARGIN_BLUR_RADIUS] (7: the strip is heavily blurred, under the ground's wash). The top's are [TitleEdgeBands]. */
private val BOTTOM_BLUR_RADIUS = ChatGlassFade.MARGIN_BLUR_RADIUS.dp

/** What the transcript's host is told each draw, in px from its top. All lambdas read snapshot state in the DRAW phase: a change redraws, never recomposes. */
internal class EdgeGeometry(
    /** The title bar's measured height. */
    val titleHeightPx: () -> Int,
    /** The panel's top to the host's own bottom (the extension through the screen's edge is not in it). */
    val belowPanelTopPx: () -> Int,
    /** The glass panel's backdrop ([ComposerGlass], the plain ground): drawn under the panel when not null (the default dark panel); null where the panel is its own surface. */
    val panelFrost: (() -> PanelFrost)? = null,
)

/** Where the panel sits in the host, besides its top ([EdgeGeometry.belowPanelTopPx]): its side insets, its foot's gap above the host's bottom, its corner; px. */
internal class PanelFrost(val sidePx: Float, val footPx: Float, val cornerPx: Float)

/**
 * iOS's dark composer, as Android draws it (the maintainer 2026-12-04 on the Pixel smoke sheets: "the composer is too transparent"; his pick
 * 2026-11-14, an 85% fill). iOS (ChatComposer.swift ComposerSurface): Liquid Glass `.regular` over the SYSTEM's secondary
 * background (UIColor.secondarySystemBackground, dark #1C1C1E, the same in every theme) at [ChatGlassFade.PANEL_FILL]. The glass blurs ALL of
 * its backdrop, the ground's dots included, and lightens it. Compose has no backdrop blur and no glass, so Android draws the two parts:
 *  - the backdrop: [ComposerEdgeHost] lays the plain ground under the panel's shape (the dots are the screen's background, under the host:
 *    before 2026-12-04 the panel's 15% let them through sharp);
 *  - the fill: [fill] at PANEL_FILL, the colour that lands on what iOS renders ([ios]).
 * Until 2026-12-04 the panel was the theme's panel token at 85% over the sharp dots: 19-34/255 darker than iOS and theme-hued.
 *
 * fix/120-composer-fill (the maintainer 2026-12-09 on his Pixel at 2ae6845c, via pm: "Composer still shows alot though", then his iPhone shot,
 * private notes): until this the backdrop also held the transcript blurred 18 dp, and a
 * bright line half under the panel's top drew soft light streaks across its upper half (0.019 of the text's contrast in his scrolled2
 * frame); on his iPhone the glass shows none (0.007, flat to 1-2 levels with a line half under the top), so the transcript is gone from
 * under the panel. And the colour: pm's brief read the iOS tint as the theme's ground at 0.85; iOS's source tints with the SYSTEM's
 * #1C1C1E (ChatComposer.swift ComposerSurface) and his iPhone renders sloth dark's panel #2D3132 (45.0, 49.4, 50.2 in sRGB, from the
 * Display P3 shot), a neutral grey well above the ground #15211F (the ground at 0.85 would draw ~#172422, dE76 8.7 from it). So the
 * colour follows the iPhone: the simulator's glass ([simulator], the 15 renders) is 7-10/255 lighter than the device's, and [DEVICE]
 * is that step, read on sloth dark (ComposerBleedTest holds sloth, shiba dark and nap cat light to dE76 <= 3 on the AVD).
 * Android only: iOS draws real glass (docs/ANDROID_NATIVE.md, "Transcript edges").
 */
internal object ComposerGlass {
    private const val SYSTEM_SECONDARY_DARK = 0x1C1C1E
    /**
     * Liquid Glass `.regular` in dark, per channel (r, g, b, 0-255): out = A + B × the plate under it (#1C1C1E at 85% over the ground). Least
     * squares over iOS's 15 measured renders (teemoon-ios 5e9a5e76 ThemeContrastTests.iosDarkGlass, read off the rendered composer by
     * ComposerPlaceholderPinnedTests); the largest residual is 1.1/255.
     */
    private val A = doubleArrayOf(34.72, 34.90, 28.29)
    private val B = doubleArrayOf(0.763, 0.758, 0.997)

    /**
     * The device's glass against the simulator's, per channel (r, g, b, 0-255): the maintainer's iPhone (2026-12-09, sloth dark, the body rows 4-18 pt
     * under the panel's top, P3 -> sRGB) reads (45.0, 49.4, 50.2); [simulator] over sloth's ground #15211F gives (55.3, 56.7, 58.4).
     */
    internal val DEVICE = doubleArrayOf(-10.3, -7.3, -8.2)

    private fun channels(c: Color) = doubleArrayOf(c.red * 255.0, c.green * 255.0, c.blue * 255.0)
    private fun sys(i: Int) = ((SYSTEM_SECONDARY_DARK shr (16 - 8 * i)) and 0xFF).toDouble()
    private fun color(v: DoubleArray) = Color(red = (v[0] / 255).toFloat().coerceIn(0f, 1f), green = (v[1] / 255).toFloat().coerceIn(0f, 1f), blue = (v[2] / 255).toFloat().coerceIn(0f, 1f))
    private fun glass(ground: Color, shift: Boolean): DoubleArray {
        val g = channels(ground)
        return DoubleArray(3) { i -> A[i] + B[i] * (ChatGlassFade.PANEL_FILL * sys(i) + (1 - ChatGlassFade.PANEL_FILL) * g[i]) + (if (shift) DEVICE[i] else 0.0) }
    }

    /** iOS's dark composer over [ground] as the simulator renders it (the 15 renders the fit is to). */
    fun simulator(ground: Color): Color = color(glass(ground, shift = false))

    /** iOS's dark composer over [ground] as an iPhone renders it: [simulator] moved by [DEVICE]. */
    fun ios(ground: Color): Color = color(glass(ground, shift = true))

    /** The colour Android draws at [ChatGlassFade.PANEL_FILL] over [ground] (opaque; the caller applies the alpha) to land on [ios]. */
    fun fill(ground: Color): Color {
        val g = channels(ground); val want = channels(ios(ground)); val a = ChatGlassFade.PANEL_FILL
        val x = DoubleArray(3) { i -> ((want[i] - (1 - a) * g[i]) / a / 255).coerceIn(0.0, 1.0) }
        return Color(red = x[0].toFloat(), green = x[1].toFloat(), blue = x[2].toFloat())
    }
}

/** What a [ComposerGlass] panel's composer reads: true where the host lays the ground under it (or the ground stands under it) and the panel takes [ComposerGlass.fill]. */
internal val LocalPanelGlass = staticCompositionLocalOf { false }

/**
 * The edge host's draw passes and its layer recordings (the picture, and each band's strips), counted for the jump's frame-cost check
 * (JumpCharacterJankTest logs them over the jump). Written in the draw phase only; never read by the app.
 */
object ComposerEdgeHostDraws {
    @Volatile var draws: Int = 0
    @Volatile var records: Int = 0
    /** The rows of every offscreen layer recorded (the blurs and the masks; the picture is not one), px: the render thread's cost. */
    @Volatile var offscreenRows: Long = 0
}

/**
 * The transcript with its two edges (the maintainer 2026-12-04). The content is recorded ONCE per draw into a graphics layer and drawn from it:
 *  - fully sharp, between the title bar's run-out and the panel's top: nothing is drawn over it, no band, tint or ground;
 *  - blurred at the top in [TitleEdgeBands]' blend, strongest behind the pills and running out to sharp by 45 dp below them (iOS 26's soft
 *    scroll-edge effect, TitleEdge.kt), under a faint dim; and from the panel's middle down (a 7 dp blur under the ground's wash, rising with the blur:
 *    the strip under the panel is faint, the maintainer 2026-12-05 "Match" Claude iOS), to the screen's edge;
 *  - the bottom's ramp (hidden under the panel) as a cross-fade of the sharp copy and the blur.
 * No hole under the panel: the panel is glass over the blurred band ([LocalEdgeMode]), and where it is iOS's glass ([ComposerGlass]) over its own frosted backdrop ([panelBackdrop]). The blur is the graphicsLayer's, drawn in
 * the draw phase: scrolling re-records the layers and nothing recomposes (IdlePerFrameTest).
 *
 * The frame's cost (fix/120-edge-draw-cost, JumpCharacterJankTest on the Pixel 10 Pro: v3 added 2 slow draw frames and doubled
 * p90 over the jump). Only the ramps take an offscreen mask, each a strip as tall as its ramp: where a band's blur weight is a
 * constant 1 (behind the title bar above its run-out, under the panel from its ramp's end down) the blur layer is drawn as it
 * is, and where it is a constant 0 the picture is. v3 masked the whole of each band (the bottom twice: the sharp copy and the
 * blur, each ~190 dp of offscreen at full width) to the same pixels. The strips' gradients are the bands' own, laid in the
 * band's coordinates, so every row reads the weight it read before.
 *
 * The sub-layers are re-recorded each draw though only the picture changed: a layer that is not re-recorded is not damaged
 * when the picture it draws changes under another parent first (HWUI damages a node once per frame), and its blur would go
 * stale. Recording a strip is a handful of ops on the UI thread; the render thread's offscreen passes were the cost.
 *
 * [extendPx] runs the transcript through the screen's bottom edge (the navigation bar), where the host's padding ends: the
 * list is laid out that much taller (its bottom content padding is that much more, so every end rule is where it was).
 * [extendTopPx] runs it up through the status bar the same way (fix/120-title-band-top, the maintainer 2026-12-09 via pm: "Android the blurred text doent
 * reach above the top of the title bar whereas it does in ios"): iOS 26's soft scroll-edge effect starts at the screen's top and blurs the chat
 * through the status bar's strip (iOS, TranscriptCollectionView.swift:797-800). The list is laid out that much taller upward, its top
 * content padding that much more, and the picture is drawn from the screen's top, so the title edge's layers and the host's top fade
 * ([TitleEdgeBands.topFade]) run from there; every y below is in the picture's rows.
 */
@Composable
internal fun ComposerEdgeHost(
    mode: EdgeMode, geometry: EdgeGeometry, extendPx: () -> Int, ground: Color, modifier: Modifier = Modifier, extendTopPx: () -> Int = { 0 },
    content: @Composable () -> Unit,
) {
    if (mode == EdgeMode.SOLID) { Box(modifier.fillMaxSize()) { content() }; return }
    val density = LocalDensity.current
    val picture = rememberGraphicsLayer()
    // the top's progressive blur: one layer a blurred copy (TitleEdgeBands), added up in one group with the sharp copy's share
    val titleBands = List(TitleEdgeBands.BLURRED.size) { rememberGraphicsLayer() }
    val titleGroup = rememberGraphicsLayer()
    val bottomBlur = rememberGraphicsLayer(); val bottomMask = rememberGraphicsLayer()
    val bottomRamp = rememberGraphicsLayer()
    val bottomRadius = with(density) { BOTTOM_BLUR_RADIUS.toPx() }
    Box(modifier.fillMaxSize().drawWithContent {
        ComposerEdgeHostDraws.draws++
        val extend = extendPx(); val up = extendTopPx().toFloat()
        val w = size.width; val h = size.height + extend + up
        // the picture: the host's content, once, as large as the transcript runs, from the screen's top (up px above the host's)
        picture.record(IntSize(ceil(w).toInt(), ceil(h).toInt())) { translate(0f, up) { this@drawWithContent.drawContent() } }
        ComposerEdgeHostDraws.records++
        translate(0f, -up) {
        val titleBlock = geometry.titleHeightPx().toFloat()   // the title block's height: the pills' bottom (they are as tall as the block)
        val title = if (titleBlock > 1f) titleBlock + up else 0f   // the pills' bottom in the picture's rows
        val topEnd = if (title > 1f) edgeRow(title, TitleEdgeBands.GROUP_END, density.density) else 0f   // the soft edge is gone here: sharp from here down (a whole row: titleEdge's end)
        val belowPanel = geometry.belowPanelTopPx().toFloat() + extend
        val bandTop = max(h - belowPanel, topEnd)   // the bottom band's top: the panel's top, nothing above it
        // the bottom band's ramp, the only rows where the sharp copy and the blur are both drawn: above it the picture alone, below it the blur alone
        val ramp = bottomRampRows(bandTop, h, density.density)

        if (title > 1f) {
            // sharp from the soft edge's end to the bottom ramp; above it the transcript blurred in bands, a radius that runs out downward
            clipRect(0f, topEnd, w, ramp.start) { drawLayer(picture) }
            titleEdge(picture, titleBands, titleGroup, title, w, h, density.density, ground, fromScreenTop = up > 0f)
        } else clipRect(0f, up, w, ramp.start) { drawLayer(picture) }   // no title bar: nothing runs under the status bar
        if (ramp.end > ramp.start) rampSharp(picture, bottomRamp, bandTop, h, w, fromTop = false, bottomWeights = bottomBlurWeights(bandTop, h, density.density), strip = ramp)
        band(picture, bottomBlur, bottomMask, bandTop, h, w, bottomRadius, topStops = false, ground = ground, title = title, h = h, density = density.density, strip = ramp)
        // the glass panel's backdrop, over the band's rows under the panel: the plain ground (ComposerGlass; no transcript, fix/120-composer-fill)
        geometry.panelFrost?.invoke()?.let { f ->
            panelBackdrop(f, w, top = size.height + up - geometry.belowPanelTopPx(), bottom = size.height + up - f.footPx, ground = ground)
        }
        }
    }) {
        Box(Modifier.layout { m, c ->
            val e = extendPx(); val u = extendTopPx()
            val p = m.measure(c.copy(minHeight = c.maxHeight + e + u, maxHeight = c.maxHeight + e + u))
            layout(p.width, c.maxHeight) { p.place(0, -u) }
        }) { content() }
        // the band's start, laid where the draw puts it, for the tour and the JVM check: a 1 dp node, its top the blur's first row
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp)
            .offset { IntOffset(0, 1.dp.roundToPx() - geometry.belowPanelTopPx()) }.testTag("chat.edgeBlurStart"))
    }
}

/**
 * The top edge ([TitleEdgeBands]): every row a blend of the picture blurred at two neighbouring radii (or the last blur and the sharp picture), the
 * weights adding to 1, so the blur grows smoothly up the screen with no row where one radius stops and the next starts. One group layer as tall as the
 * edge holds the blend, exactly: the sharp picture first, masked to its share (DstIn), then each blurred copy ADDED (BlendMode.Plus) on top. Each copy
 * takes its share BEFORE its blur (its layer draws the picture, then its weights as a DstIn gradient, and the RenderEffect blurs the result): no mask
 * pass of its own, and its edges fade with the weights. The ground's dim is a gradient over the group. [TitleEdgeBands.PASSES] offscreen passes.
 *
 * TileMode.Decal, never Clamp (fix/120-title-edge-rect, the maintainer's Pixel 2026-12-06: a hard-edged rectangle behind the pills): the blur's source is
 * bounded by what the layer actually draws, the text's own extent, and Clamp repeats that bound's edge pixels outward, so the blurred text ended in a
 * hard rectangle at the text block's sides and at the host's top. Decal reads nothing past the bound, and the copy's weights and the host's top fade
 * ([TitleEdgeBands.topFade]) take the text to nothing before any bound, so no edge of it shows.
 *
 * [fromScreenTop]: the picture runs from the screen's top (ComposerEdgeHost's extendTopPx, fix/120-title-band-top). Then there is no host's top
 * to fade from: the maintainer 2026-12-09 via pm, "Android blurred text doesnt extend to top of screen while ios does" (87beb09b kept the 16 dp fade,
 * so the status bar's top rows showed the ground and its dots, and the blur was one band low in it; iOS 26's blurred chat reaches the top pixel
 * row behind the clock). So no top fade, and the copies that reach row 0 read a mirror of the picture's top rows above it: Decal reads
 * nothing past row 0, so the blur would pull transparency into the top rows and leave them half the ground. The screen's top is a real
 * edge (nothing is drawn past it), so no hard edge of the blur can show there; the sides stay Decal.
 */
private fun DrawScope.titleEdge(picture: GraphicsLayer, layers: List<GraphicsLayer>, group: GraphicsLayer, pillsBottom: Float, w: Float, h: Float, density: Float, ground: Color, fromScreenTop: Boolean = false) {
    val end = min(edgeRow(pillsBottom, TitleEdgeBands.GROUP_END, density), floor(h))   // past END: the last copy's blur tail ends inside the group
    if (end < 1f) return
    val iw = ceil(w).toInt()
    // every bound a WHOLE row (fix/120-title-blur-image): a stop's dp lands between rows (18 dp is 47.25 px at 2.625), and a DstIn mask whose top is a
    // fraction into a row covers that row only partly, so the row keeps (1 - coverage) of the sharp picture under the mask: added (Plus) to the blurred
    // copies, it drew a one-row bright line across a photo 18 dp under the pills (the maintainer 2026-12-08, +27 luma), and the group's last row and the sharp
    // picture's first overlapped at 30 dp (+4). Text has too little ink in one row to show it. The weights still read each row's own y.
    fun px(dp: Double): Float = edgeRow(pillsBottom, dp, density)
    // a layer's weights (and the host's top fade) as a vertical gradient over [y0, y1], sampled every 2 dp: the stops are linear, so the samples are exact at them
    fun weights(layer: TitleEdgeBands.Layer, y0: Float, y1: Float): Brush {
        val n = max(2, ceil((y1 - y0) / (2f * density)).toInt())
        val stops = Array(n + 1) { i ->
            val y = y0 + (y1 - y0) * i / n
            val wt = TitleEdgeBands.weight(layer, ((y - pillsBottom) / density).toDouble()) * (if (fromScreenTop) 1.0 else TitleEdgeBands.topFade((y / density).toDouble()))
            (i.toFloat() / n) to Color.Black.copy(alpha = wt.toFloat().coerceIn(0f, 1f))
        }
        return Brush.verticalGradient(colorStops = stops, startY = y0, endY = y1)
    }
    group.compositingStrategy = CompositingStrategy.Offscreen
    group.record(IntSize(iw, ceil(end).toInt())) {
        // the sharp copy's share: drawn from where it starts, then masked to its weights (the group holds nothing else yet)
        val sharp = TitleEdgeBands.LAYERS.single { it.radius == 0.0 }
        val s0 = max(px(TitleEdgeBands.span(sharp).first), 0f)
        if (s0 < end) {
            clipRect(0f, s0, w, end) { drawLayer(picture) }
            drawRect(weights(sharp, s0, end), topLeft = androidx.compose.ui.geometry.Offset(0f, s0), size = Size(w, end - s0), blendMode = BlendMode.DstIn)
        }
        for ((i, b) in TitleEdgeBands.BLURRED.withIndex()) {
            val (from, to) = TitleEdgeBands.span(b)
            val y0 = if (from.isInfinite()) 0f else max(px(from), 0f)
            val y1 = if (to.isInfinite()) end else min(px(to), end)
            if (y1 - y0 < 1f) continue
            val r = (b.radius * density).toFloat(); val margin = ceil(r * 3f)
            // the copy reads a margin of real content past its rows (the blur pulls it in), and its weights are 0 there
            // from the screen's top: the margin above row 0 is the picture's top rows mirrored (no transparent rows for the blur to pull in)
            val mirror = fromScreenTop && y0 <= 0f
            val srcTop = if (mirror) -margin else max(floor(y0 - margin), 0f); val srcBottom = min(ceil(y1 + margin), floor(h))
            val layer = layers[i]
            layer.renderEffect = BlurEffect(r, r, TileMode.Decal)
            layer.blendMode = BlendMode.Plus
            layer.record(IntSize(iw, ceil(srcBottom - srcTop).toInt())) {
                translate(0f, -srcTop) {
                    drawLayer(picture)
                    if (mirror) clipRect(0f, srcTop, w, 0f) { scale(1f, -1f, pivot = androidx.compose.ui.geometry.Offset(0f, 0f)) { drawLayer(picture) } }
                    drawRect(weights(b, srcTop, srcBottom), topLeft = androidx.compose.ui.geometry.Offset(0f, srcTop), size = Size(w, srcBottom - srcTop), blendMode = BlendMode.DstIn)
                }
            }
            ComposerEdgeHostDraws.records++; ComposerEdgeHostDraws.offscreenRows += ceil(srcBottom - srcTop).toLong()
            translate(0f, srcTop) { drawLayer(layer) }
        }
    }
    ComposerEdgeHostDraws.records++; ComposerEdgeHostDraws.offscreenRows += ceil(end).toLong()
    drawLayer(group)
    // the dim: the ground over the blur, TitleEdgeBands.DIM_STOPS (dp below the pills) as gradient stops
    val last = TitleEdgeBands.DIM_STOPS.last().first
    val dimEnd = pillsBottom + (last * density).toFloat()
    if (dimEnd > 1f && pillsBottom > 0f) {
        val stops = arrayOf(0f to ground.copy(alpha = TitleEdgeBands.DIM_STOPS.first().second.toFloat())) +
            TitleEdgeBands.DIM_STOPS.map { (y, a) -> ((pillsBottom + (y * density).toFloat()) / dimEnd) to ground.copy(alpha = a.toFloat()) }.toTypedArray()
        drawRect(Brush.verticalGradient(colorStops = stops, startY = 0f, endY = dimEnd), topLeft = androidx.compose.ui.geometry.Offset(0f, 0f), size = Size(w, dimEnd))
    }
}

/** The row [dp] below the pills' bottom ([pillsBottom], px), rounded to a whole row: the top edge's bounds (titleEdge, and the sharp picture's top). */
internal fun edgeRow(pillsBottom: Float, dp: Double, density: Float): Float = kotlin.math.round(pillsBottom + (dp * density).toFloat())

/** Whole rows [start, end) of a band where its blur weight is neither 0 nor 1, the only rows that take an offscreen mask. */
internal data class EdgeStrip(val start: Float, val end: Float)

/**
 * The bottom band's ramp in px, widened to whole rows: from the last row at weight 0 (the panel's middle) to the first at weight 1.
 * The stops are [ComposerEdgeBands.bottomStops]: 0 to the ramp's start, 1 from its end. A band shorter than the ramp's start has none.
 */
internal fun bottomRampRows(y0: Float, y1: Float, density: Float): EdgeStrip {
    val stops = ComposerEdgeBands.bottomStops(((y1 - y0) / density).toDouble())
    val bh = y1 - y0
    val zero = stops.last { it.blur <= 0.0 }.location.toFloat()           // weight 0 down to here
    val one = stops.firstOrNull { it.blur >= 1.0 }?.location?.toFloat() ?: 1f   // weight 1 from here
    val s = kotlin.math.floor(y0 + zero * bh).coerceIn(y0, y1)
    val e = ceil(y0 + one * bh).coerceIn(s, y1)
    return EdgeStrip(s, e)
}

/** The bottom band's blur weights over [y0, y1]: the stops themselves, as gradient stops (location along the band, weight). */
private fun bottomBlurWeights(y0: Float, y1: Float, density: Float): List<Pair<Float, Float>> =
    ComposerEdgeBands.bottomStops(((y1 - y0) / density).toDouble()).map { it.location.toFloat() to it.blur.toFloat().coerceIn(0f, 1f) }

/**
 * The sharp copy's share of a ramp, (1 - blur weight), through an offscreen layer with a DstIn gradient. [strip]: only those rows
 * get the layer (the bottom's ramp; above it the picture is drawn plainly, below it not at all); the gradient stays laid over the
 * whole of [y0, y1], so each row reads the weight it read when the layer covered the band.
 */
private fun DrawScope.rampSharp(picture: GraphicsLayer, layer: GraphicsLayer, y0: Float, y1: Float, w: Float, fromTop: Boolean, bottomWeights: List<Pair<Float, Float>>? = null, strip: EdgeStrip? = null) {
    val hh = y1 - y0
    if (hh < 1f) return
    // the picture's strip with the blur weight taken out of it: (1 - blur) is the sharp copy's share
    val mask = if (bottomWeights != null) Brush.verticalGradient(colorStops = bottomWeights.map { (at, blur) -> at to Color.Black.copy(alpha = 1f - blur) }.toTypedArray(), startY = 0f, endY = hh)
    else if (fromTop) Brush.verticalGradient(0f to Color.Black.copy(alpha = 0f), 1f to Color.Black, startY = 0f, endY = hh)
    else Brush.verticalGradient(0f to Color.Black, 1f to Color.Black.copy(alpha = 0f), startY = 0f, endY = hh)
    val s0 = strip?.start ?: y0; val s1 = strip?.end ?: y1
    if (s1 - s0 < 1f) return
    layer.compositingStrategy = CompositingStrategy.Offscreen
    layer.record(IntSize(ceil(w).toInt(), ceil(s1 - s0).toInt())) {
        translate(0f, -s0) { drawLayer(picture) }
        translate(0f, y0 - s0) { drawRect(mask, size = Size(w, hh), blendMode = BlendMode.DstIn) }
    }
    ComposerEdgeHostDraws.records++; ComposerEdgeHostDraws.offscreenRows += ceil(s1 - s0).toLong()
    translate(0f, s0) { drawLayer(layer) }
}

private fun DrawScope.band(
    picture: GraphicsLayer, blur: GraphicsLayer, mask: GraphicsLayer, y0: Float, y1: Float, w: Float, radius: Float,
    topStops: Boolean, ground: Color, title: Float, h: Float, density: Float, strip: EdgeStrip? = null,
) {
    val bh = y1 - y0
    if (bh < 1f) return
    // the blur reads a margin of real content beyond the band's open edge, never the clamped edge row
    val margin = ceil(radius * 3f)
    // the blur weights' gradient is laid over [gTop, gBottom], the whole band and its margin, whatever rows the layers cover
    val gTop = if (topStops) y0 else max(y0 - margin, 0f)
    val gBottom = if (topStops) min(y1 + margin, h) else y1
    val gH = gBottom - gTop
    val d = density.toDouble()
    // the stops' weights at 8 sample rows: the gradients are the stops
    val n = 8
    // the top's weights are sampled; the bottom's are the stops themselves (its ramp is 12 dp of a 116 dp band: a sample every 14 dp would smear it)
    val blurStops: Array<Pair<Float, Color>> = if (!topStops) ComposerEdgeBands.bottomStops(bh / d).map { ((y0 + it.location.toFloat() * bh - gTop) / gH) to Color.Black.copy(alpha = it.blur.toFloat().coerceIn(0f, 1f)) }.toTypedArray()
    else Array(n + 1) { i ->
        val y = y0 + bh * i / n
        val s = ComposerEdgeBands.topAt((y / d), (title / d))
        ((y - gTop) / gH) to Color.Black.copy(alpha = s.blur.toFloat().coerceIn(0f, 1f))
    }
    // the rows that need the mask: the bottom's ramp ([strip]); the top's from the last of its leading samples at weight 1 (the gradient
    // between two 1s is 1) to the band's foot. Above the bottom's ramp the band draws nothing; at weight 1 the blur is drawn as it is.
    val m0: Float; val m1: Float
    if (topStops) {
        val held = (0..n).takeWhile { i -> blurStops[i].second.alpha >= 1f }.lastOrNull()
        m0 = if (held == null || held == 0) y0 else kotlin.math.floor(y0 + bh * held / n); m1 = ceil(y1)
    } else { m0 = strip?.start ?: y0; m1 = strip?.end ?: y1 }
    // the bottom's blur layer starts a margin above its ramp, not above the band (the rows between were weight 0), moved in whole steps
    // of 4 rows so a downsampling blur keeps the grid it had
    val srcTop = if (topStops) gTop else max(gTop + kotlin.math.floor((m0 - y0) / 4f) * 4f, 0f)
    val srcH = gBottom - srcTop
    blur.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
    blur.record(IntSize(ceil(w).toInt(), ceil(srcH).toInt())) { translate(0f, -srcTop) { drawLayer(picture) } }
    ComposerEdgeHostDraws.records++; ComposerEdgeHostDraws.offscreenRows += ceil(srcH).toLong()
    val masked = m1 - m0 >= 1f
    if (masked) {
        mask.compositingStrategy = CompositingStrategy.Offscreen
        mask.record(IntSize(ceil(w).toInt(), ceil(m1 - m0).toInt())) {
            translate(0f, srcTop - m0) { drawLayer(blur) }
            drawRect(Brush.verticalGradient(colorStops = blurStops, startY = gTop - m0, endY = gTop - m0 + gH), size = Size(w, m1 - m0), blendMode = BlendMode.DstIn)
        }
        ComposerEdgeHostDraws.records++; ComposerEdgeHostDraws.offscreenRows += ceil(m1 - m0).toLong()
    }
    clipRect(0f, y0, w, y1) {
        // the weight-1 rows: the blur itself (the top's above its mask, the bottom's below its ramp)
        if (topStops) { if (m0 > y0) clipRect(0f, y0, w, m0) { translate(0f, srcTop) { drawLayer(blur) } } }
        else if (y1 > m1) clipRect(0f, m1, w, y1) { translate(0f, srcTop) { drawLayer(blur) } }
        if (masked) clipRect(0f, m0, w, m1) { translate(0f, m0) { drawLayer(mask) } }
        // the bottom's ground wash (the maintainer 2026-12-05, "Match" Claude iOS's faint strip): the stops' dim, which rises with the blur weight, as a
        // plain gradient over the blur — no offscreen pass, no tint. ComposerEdgeMarginTest holds what it leaves (at most 0.12 of the text).
        if (!topStops) {
            val wash = ComposerEdgeBands.bottomStops(bh / d).map { it.location.toFloat() to ground.copy(alpha = it.dim.toFloat().coerceIn(0f, 1f)) }.toTypedArray()
            val from = strip?.start ?: y0
            drawRect(Brush.verticalGradient(colorStops = wash, startY = y0, endY = y1), topLeft = androidx.compose.ui.geometry.Offset(0f, from), size = Size(w, y1 - from))
        } else {
            val dimStops = Array(n + 1) { i ->
                val y = y0 + bh * i / n
                val s = ComposerEdgeBands.topAt(y / d, title / d)
                (i.toFloat() / n) to ground.copy(alpha = s.dim.toFloat().coerceIn(0f, 1f))
            }
            drawRect(Brush.verticalGradient(colorStops = dimStops, startY = y0, endY = y1), topLeft = androidx.compose.ui.geometry.Offset(0f, y0), size = Size(w, bh))
        }
    }
}

/**
 * The glass panel's backdrop ([ComposerGlass]): inside the panel's rounded shape, the plain ground, over the screen's own dots (which lie
 * under this host) and the band's blurred rows. No transcript under it since fix/120-composer-fill (the maintainer 2026-12-09, "Composer still shows
 * alot though"): the 18 dp frost of it drew bright text as light streaks through the 15% the fill leaves; his iPhone's glass shows none.
 * No offscreen pass.
 */
private fun DrawScope.panelBackdrop(f: PanelFrost, w: Float, top: Float, bottom: Float, ground: Color) {
    if (bottom - top < 1f || w - 2 * f.sidePx < 1f) return
    // the panel's own shape (ContinuousCornerShape), so the backdrop's corners lie under the panel's
    val shape = continuousRectPath(androidx.compose.ui.geometry.Rect(f.sidePx, top, w - f.sidePx, bottom), f.cornerPx)
    clipPath(shape) { drawRect(ground, topLeft = androidx.compose.ui.geometry.Offset(0f, top), size = Size(w, bottom - top)) }
}

/** The transcript's content padding, its bottom read where the list measures: the composer's inset and the gap, plus [extend], the run through the screen's edge. */
internal class EdgeListPadding(private val start: Dp, private val end: Dp, private val top: Dp, private val bottom: Dp, private val extendTop: () -> Dp = { 0.dp }, private val extend: () -> Dp) : androidx.compose.foundation.layout.PaddingValues {
    override fun calculateLeftPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) start else end
    override fun calculateRightPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) end else start
    override fun calculateTopPadding() = top + extendTop()
    override fun calculateBottomPadding() = bottom + extend()
}

/**
 * A peeker under the glass panel: only its part above the panel's top edge is drawn; the part below it is not drawn at all, so the
 * panel hides it as it hides the transcript (fix/120-peek-hidden, the maintainer 2026-12-09 on his Pixel at 452f4720, via pm: "I can clearly
 * see the moon in the composer blurred but visible"; his iPhone shot private notes shows
 * none of the sloth through the panel). This replaces peekFrost (d943b487, pm 2026-12-04), which drew the hidden part blurred 18 dp
 * under the 85% fill on the premise that iOS's glass frosts the character too; 18f444e4 took the transcript out from under the panel
 * (the plain ground under it), and the frosted character was the last thing showing through. iOS hides it completely (teemoon-ios
 * 09461509, ChatView.swift:445-455 `peekerCover`, drawn at :693-694 between the peeker and the glass: the chat's ground in the panel's
 * shape across the peeker's columns, added because dark's glass drew "a blurred ghost of the hidden part"; its check
 * JumpCharacterChatTests.swift:166, ported as PeekHiddenTest). Android draws the same picture by not drawing the hidden part: the
 * panel's backdrop (the ground in its shape, [panelBackdrop] / the !hosted ground box) is already under it, so a cover would paint
 * the same ground again, and an offscreen layer goes (the frost's). The cut is the panel's top edge, straight: the peeker's columns are
 * clear of the panel's corners (MascotPlacement.END in from its right), where iOS's cover would end anyway. An opaque panel wherever a
 * character peeks (402a0261, the old OPAQUE_PANEL_OVER_PEEK) would hide it too but is not iOS's glass. Above the edge the drawing is as
 * it was. Draw phase only: the character's own layer animations (the bob, the reactions' press) redraw it inside the cut,
 * nothing recomposes. [edgePx]: the panel's top in this box.
 */
internal fun Modifier.peekAboveEdge(edgePx: () -> Float): Modifier = drawWithContent {
    val edge = edgePx().coerceIn(0f, size.height)
    // the drawing stands up past this box's top, so a wide clip (a layer would clip it to the box)
    clipRect(-100_000f, -100_000f, size.width + 100_000f, edge) { this@drawWithContent.drawContent() }
}
