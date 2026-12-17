// Backlog #63, test-only (sharedTest: the JVM stills and counts, and the device's frame-time run read the same shapes).
// Nothing shipped reads this file. The variants:
//   A  today: a circular corner (RoundedCornerShape → Outline.Rounded, HWUI's round-rect fast path), at the sheet's
//      display radius less its 8 dp float inset; the X 16 dp under the top, 8 dp in from the start.
//   B  concentric: the SAME RoundedCornerShape (Outline.Rounded, the same fast path), only the radius moves — one token,
//      the button's radius plus the gap to it, the same gap on both sides of the corner.
//   C  B's radius with iOS's continuous corner. Two ways to draw it, both measured on the device:
//      C_CLIP    what 2c9a984 / e041511 shipped and dbf6102 / f554eac reverted: a Generic outline as the clip AND the ground.
//                HWUI has no fast path for a path clip: on the Pixel it cost ~4-5 ms of COMMAND_ISSUE a frame while a
//                sheet scrolled (private notes). Kept as the control.
//      C_GROUND  the continuous ground DRAWN from a cached outline (a convex path fill, never a clip); the content clipped
//                by Android's native round rect of radius (1 + s)·r. That circle leaves each side where the continuous
//                corner does and stays inside it everywhere (CornerVariantShapesTest), so the content never pokes past the
//                ground; what it trims more than the ground (≤ 0.18 r at the diagonal) shows the ground's own colour, the
//                theme pattern's dots excepted.
//   D  C everywhere a rounded container holds a round button.
package ai.teemoon.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background

/** The four looks under review (the stills). */
internal enum class CornerVariant { A, B, C, D }

/** How a sheet draws its corner (the device run measures each). */
internal enum class SheetCornerMode { A_TODAY, B_CONCENTRIC, C_CLIP, C_GROUND }

/**
 * Variant B's one token: a corner that holds a round button is the button's radius plus the gap from the container's edge
 * to the button, that gap the same on both sides of the corner. The button's circle and the corner's arc then share a centre.
 */
internal object ConcentricCorners {
    fun radius(buttonDiameter: Dp, inset: Dp): Dp = buttonDiameter / 2 + inset

    /** The sheet's X ([CircleButton], 44) and its gap: today's 16 from the top, now from the start too. */
    val SHEET_BUTTON = 44.dp
    val SHEET_INSET = 16.dp
    val SHEET = radius(SHEET_BUTTON, SHEET_INSET)

    /** The composer's "+" and send discs ([ComposerSpacing.ROW_ITEM]) and their gap ([ComposerSpacing.ROW_EDGE], sides and bottom). */
    val COMPOSER = radius(ComposerSpacing.ROW_ITEM, ComposerSpacing.ROW_EDGE)

    /** The alert's 48 dp capsules and its 20 dp padding. */
    val ALERT = radius(48.dp, 20.dp)
}

/**
 * C's shape: ONE immutable instance per container (a val here, never built in composition), its outline cached per size,
 * layout direction and density, so createOutline builds a path once for a size it has not seen and allocates nothing for
 * one it has. [builds] counts the paths built (CornerVariantShapesTest holds it to one per distinct size).
 */
@Immutable
internal class CachedContinuousCornerShape(val radius: Dp, val smoothing: Float = IOS_CORNER_SMOOTHING) : Shape {
    private data class Key(val width: Float, val height: Float, val direction: LayoutDirection, val density: Float)
    private val outlines = LinkedHashMap<Key, Outline>()
    private val shape = ContinuousCornerShape(radius, smoothing)

    /** Paths built (one per distinct size seen, within the last [KEPT]). */
    var builds = 0
        private set
    /** createOutline calls, cached or not. */
    var calls = 0
        private set

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        calls++
        val key = Key(size.width, size.height, layoutDirection, density.density)
        outlines[key]?.let { return it }
        builds++
        if (outlines.size >= KEPT) outlines.remove(outlines.keys.first())
        return shape.createOutline(size, layoutDirection, density).also { outlines[key] = it }
    }

    fun resetCounts() { builds = 0; calls = 0 }

    private companion object {
        /** A sheet rests at one or two detents and a card at one size: a few sizes cover every steady state. */
        const val KEPT = 4
    }
}

/** C_GROUND's content clip: the native circle that leaves the side where the continuous corner of [radius] does. */
internal fun innerCircleRadius(radius: Dp, smoothing: Float = IOS_CORNER_SMOOTHING): Dp = radius * (1f + smoothing)

/** The shapes, built once (out of recomposition). */
internal object CornerVariantShapes {
    /** Today's sheet corner at rest where the display reports no radius (Paparazzi, Android 10-11): 52 less the 8 dp inset. */
    val TODAY_SHEET = 52.dp - SHEET_SIDE_INSET
    val todaySheet = RoundedCornerShape(TODAY_SHEET)
    val concentricSheet = RoundedCornerShape(ConcentricCorners.SHEET)
    val continuousSheet = CachedContinuousCornerShape(ConcentricCorners.SHEET)
    val continuousSheetClip = RoundedCornerShape(innerCircleRadius(ConcentricCorners.SHEET))

    val concentricComposer = RoundedCornerShape(ConcentricCorners.COMPOSER)
    val continuousComposer = CachedContinuousCornerShape(ConcentricCorners.COMPOSER)
    val continuousAlert = CachedContinuousCornerShape(ConcentricCorners.ALERT)

    /** Today's X: NavBar's 8 dp side padding. */
    val TODAY_X_START = 8.dp
    fun xStart(v: CornerVariant): Dp = if (v == CornerVariant.A) TODAY_X_START else ConcentricCorners.SHEET_INSET

    fun sheetMode(v: CornerVariant): SheetCornerMode = when (v) {
        CornerVariant.A -> SheetCornerMode.A_TODAY
        CornerVariant.B -> SheetCornerMode.B_CONCENTRIC
        CornerVariant.C, CornerVariant.D -> SheetCornerMode.C_GROUND
    }
    /** Null: the shipped composer (30 continuous). */
    fun composerShape(v: CornerVariant): Shape? = when (v) {
        CornerVariant.A -> null
        CornerVariant.B -> concentricComposer
        CornerVariant.C, CornerVariant.D -> continuousComposer
    }
    /** Null: the shipped alert card (28 circular). Only D moves it. */
    fun alertShape(v: CornerVariant): Shape? = if (v == CornerVariant.D) continuousAlert else null
}

/** A sheet's ground and content clip in [mode] (IosSheet draws `.clip(shape).background(ground, shape)`; A and B are that). */
internal fun Modifier.sheetCorners(mode: SheetCornerMode, ground: Color): Modifier = when (mode) {
    SheetCornerMode.A_TODAY -> clip(CornerVariantShapes.todaySheet).background(ground, CornerVariantShapes.todaySheet)
    SheetCornerMode.B_CONCENTRIC -> clip(CornerVariantShapes.concentricSheet).background(ground, CornerVariantShapes.concentricSheet)
    SheetCornerMode.C_CLIP -> clip(CornerVariantShapes.continuousSheet).background(ground, CornerVariantShapes.continuousSheet)
    SheetCornerMode.C_GROUND -> continuousGround(CornerVariantShapes.continuousSheet, ground, CornerVariantShapes.continuousSheetClip)
}

/** The continuous ground drawn behind (a path fill, no clip), the content clipped by the native [clip]. */
internal fun Modifier.continuousGround(shape: CachedContinuousCornerShape, ground: Color, clip: Shape): Modifier =
    drawBehind { drawOutline(shape.createOutline(size, layoutDirection, this), ground) }.clip(clip)
