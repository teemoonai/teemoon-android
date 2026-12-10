package ai.teemoon.app

// android-only: UIKit's continuous corner (`.continuous`, CALayer.cornerCurve = .continuous), which Compose does not
// draw. Its RoundedCornerShape is a circular arc that meets the straight side with a jump in curvature; iOS's corner
// eases in from the side over ~1.6x the radius, so the same radius reads softer there (the maintainer on the Pixel, build
// 73111382, via pm 2026-12-09: "The Android sheets dont have as nice curves as ios sheets").
//
// THE CONSTRUCTION is Figma's "corner smoothing" (Figma, "Desperately seeking squircles", 2018; the same numbers as the
// figma-squircle package's getPathParamsForCorner, MIT, written out here rather than added as a dependency): each corner
// is a cubic from the straight side, a circular arc of the corner radius over 90·(1−s) degrees, and the mirrored cubic
// back to the other side, the whole corner spanning p = (1+s)·r along each side. s = 0 is the circular arc exactly; Figma
// names s = 0.6 the iOS look. Measured against two iOS 26 simulator stills (tools/ios_corner_profile.py: the where
// sheet at rest, iOS, and the model card at the large detent, iOS): the 60% curve fits iOS's edge to
// 0.13–0.16 pt rms, a circle of the best radius to 0.29–0.31 pt; SheetCornerProfileTest holds that line.
//
// CLAMPING, as UIKit does as a continuous corner nears a capsule: the corner never spans more than half the shorter side.
// The radius is capped there first, then the span, and the smoothing gives way (s = p/r − 1) so the curve stays one
// smooth corner rather than overlapping its neighbour — figma-squircle's `preserveSmoothing = false`.
//
// EVERYWHERE (the maintainer 2026-12-09, answered in pm: "Everywhere, in 1.2.0 (Recommended)"): SwiftUI's RoundedRectangle and
// .rect(cornerRadius:) are continuous by default, so every rounded rectangle here takes this shape — cards, groups and
// menus (themeCorners), the composer panel and everything drawn in its shape, bubbles, images, tiles, code blocks.
// Capsules (CircleShape, RoundedCornerShape(50)) stay true semicircles, as iOS's Capsule. A shape with only some corners
// rounded (a code block's bar, the chats list's first and last rows) takes per-corner radii: a corner of 0 is square, and
// each rounded corner's budget is half its side where the next corner on that side is rounded too, else the whole side.
// ElementCornerProfileTest holds a card, the composer and a bubble to iOS's edge.
//
// The outline is one convex path (Outline.Generic), so clip, background, border and shadow all take it; Android draws a
// generic outline's shadow from API 29 when the path is convex, and this one always is.

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Figma's corner smoothing for the iOS look (Figma: "iOS: 60%"). */
const val IOS_CORNER_SMOOTHING = 0.6f

/**
 * Continuous corners, each of its own radius (start/end follow the layout direction, as RoundedCornerShape's), smoothed by
 * [smoothing] (0 = a circular arc, as RoundedCornerShape). A corner of 0 is square.
 */
@Immutable
data class ContinuousCornerShape(
    val topStart: Dp, val topEnd: Dp, val bottomEnd: Dp, val bottomStart: Dp, val smoothing: Float = IOS_CORNER_SMOOTHING,
) : Shape {
    /** All four corners of [radius]. */
    constructor(radius: Dp, smoothing: Float = IOS_CORNER_SMOOTHING) : this(radius, radius, radius, radius, smoothing)

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val ltr = layoutDirection == LayoutDirection.Ltr
        val (ts, te, be, bs) = with(density) { listOf(topStart.toPx(), topEnd.toPx(), bottomEnd.toPx(), bottomStart.toPx()) }
        val tl = if (ltr) ts else te; val tr = if (ltr) te else ts
        val br = if (ltr) be else bs; val bl = if (ltr) bs else be
        if (maxOf(tl, tr, br, bl) <= 0f || size.minDimension <= 0f) return Outline.Rectangle(Rect(Offset.Zero, size))
        return Outline.Generic(continuousRectPath(size, CornerRadii(tl, tr, br, bl), smoothing))
    }
}

/** A continuous rect's four corner radii in px, clockwise from the top-left. */
internal data class CornerRadii(val topLeft: Float, val topRight: Float, val bottomRight: Float, val bottomLeft: Float) {
    constructor(r: Float) : this(r, r, r, r)
}

/**
 * One corner of a continuous rounded rect, in its own frame: u along the top side away from the corner, v down the left
 * side, from the top side's tangent point (p, 0) to the left side's (0, p). Three cubics: the ease-in, the arc (a cubic
 * within 0.03% of the radius for the ≤ 90° it spans), the ease-out.
 */
internal class CornerCurve(val p: Float, val cubics: List<FloatArray>)

internal fun cornerCurve(radius: Float, smoothing: Float, budget: Float): CornerCurve {
    val r = min(radius, budget)
    val p = min((1f + smoothing) * r, budget)
    val s = if (r > 0f) (p / r - 1f).coerceIn(0f, smoothing) else 0f
    val arcDeg = 90.0 * (1.0 - s)
    val arcLen = sin(Math.toRadians(arcDeg / 2)) * r * sqrt(2.0)
    val alpha = (90.0 - arcDeg) / 2
    val p34 = r * tan(Math.toRadians(alpha / 2))
    val beta = 45.0 * s
    val c = p34 * cos(Math.toRadians(beta))
    val d = c * tan(Math.toRadians(beta))
    val b = (p - arcLen - c - d) / 3
    val a = 2 * b
    val pd = p.toDouble()
    // ease-in: along the top side, then bending down to the arc's start
    val e0 = doubleArrayOf(pd, 0.0, pd - a, 0.0, pd - a - b, 0.0, pd - a - b - c, d)
    // the arc: centre (r, r), from its start to its mirror across the diagonal
    val t0 = kotlin.math.atan2(d - r, pd - a - b - c - r)
    // the sweep runs toward the left side, angle decreasing (−90° → −180° at s = 0, where atan2 says +180°)
    val t1 = kotlin.math.atan2(pd - a - b - c - r, d - r).let { if (it > t0) it - 2 * Math.PI else it }
    val k = 4.0 / 3.0 * tan((t1 - t0) / 4) * r
    val arc = doubleArrayOf(
        r + r * cos(t0), r + r * sin(t0),
        r + r * cos(t0) - k * sin(t0), r + r * sin(t0) + k * cos(t0),
        r + r * cos(t1) + k * sin(t1), r + r * sin(t1) - k * cos(t1),
        r + r * cos(t1), r + r * sin(t1),
    )
    // ease-out: the ease-in mirrored across the diagonal, run backwards
    val e1 = doubleArrayOf(d, pd - a - b - c, 0.0, pd - a - b, 0.0, pd - a, 0.0, pd)
    return CornerCurve(p, listOf(e0, arc, e1).map { seg -> FloatArray(8) { seg[it].toFloat() } })
}

/** The four corners' curves of a [size] rect: each corner's budget is half a side it shares with another rounded corner, else the whole side. */
private class RectCorners(size: Size, radii: CornerRadii, private val smoothing: Float) {
    private val w = size.width; private val h = size.height
    private fun curve(r: Float, hNext: Float, vNext: Float): CornerCurve? = if (r <= 0f) null else
        cornerCurve(r, smoothing, min(if (hNext > 0f) w / 2f else w, if (vNext > 0f) h / 2f else h))
    val tl = curve(radii.topLeft, radii.topRight, radii.bottomLeft)
    val tr = curve(radii.topRight, radii.topLeft, radii.bottomRight)
    val br = curve(radii.bottomRight, radii.bottomLeft, radii.topRight)
    val bl = curve(radii.bottomLeft, radii.bottomRight, radii.topLeft)
}

private fun reversed(c: CornerCurve) = c.cubics.reversed().map { s -> floatArrayOf(s[6], s[7], s[4], s[5], s[2], s[3], s[0], s[1]) }

private fun Path.corner(segs: List<FloatArray>, x: (Float) -> Float, y: (Float) -> Float) {
    for (s in segs) cubicTo(x(s[2]), y(s[3]), x(s[4]), y(s[5]), x(s[6]), y(s[7]))
}

/** The continuous rounded rect of [size], all corners [radius], clockwise from the top-left corner's left tangent. */
internal fun continuousRectPath(size: Size, radius: Float, smoothing: Float = IOS_CORNER_SMOOTHING): Path =
    continuousRectPath(size, CornerRadii(radius), smoothing)

/** The continuous rounded rect of [size] with per-corner [radii], clockwise from the top-left corner's left tangent. */
internal fun continuousRectPath(size: Size, radii: CornerRadii, smoothing: Float = IOS_CORNER_SMOOTHING): Path {
    val w = size.width; val h = size.height
    val c = RectCorners(size, radii, smoothing)
    val path = Path()
    path.moveTo(0f, c.tl?.p ?: 0f)
    c.tl?.let { path.corner(reversed(it), { u -> u }, { v -> v }) }                // top-left: left side → top side
    path.lineTo(w - (c.tr?.p ?: 0f), 0f)
    c.tr?.let { path.corner(it.cubics, { u -> w - u }, { v -> v }) }               // top-right: top side → right side
    path.lineTo(w, h - (c.br?.p ?: 0f))
    c.br?.let { path.corner(reversed(it), { u -> w - u }, { v -> h - v }) }        // bottom-right: right side → bottom side
    path.lineTo(c.bl?.p ?: 0f, h)
    c.bl?.let { path.corner(it.cubics, { u -> u }, { v -> h - v }) }               // bottom-left: bottom side → left side
    path.close()
    return path
}

/** [continuousRectPath] placed at [rect] (a RoundRect's replacement where code draws or clips a path, not a Shape). */
internal fun continuousRectPath(rect: Rect, radius: Float, smoothing: Float = IOS_CORNER_SMOOTHING): Path =
    continuousRectPath(rect.size, radius, smoothing).apply { translate(rect.topLeft) }

/**
 * The OUTER edge of one row of a card drawn as separate rows (the chats list), open where the card goes on: both sides;
 * the top corners and top side on the [first] row; the bottom corners and bottom side on the [last]. Corners of [radius].
 */
internal fun continuousRowEdgePath(size: Size, radius: Float, first: Boolean, last: Boolean, smoothing: Float = IOS_CORNER_SMOOTHING): Path {
    val w = size.width; val h = size.height
    val c = RectCorners(size, CornerRadii(if (first) radius else 0f, if (first) radius else 0f, if (last) radius else 0f, if (last) radius else 0f), smoothing)
    val path = Path()
    if (first) {
        path.moveTo(0f, c.tl?.p ?: 0f)
        c.tl?.let { path.corner(reversed(it), { u -> u }, { v -> v }) }
        path.lineTo(w - (c.tr?.p ?: 0f), 0f)
        c.tr?.let { path.corner(it.cubics, { u -> w - u }, { v -> v }) }
    } else path.moveTo(w, 0f)
    path.lineTo(w, h - (if (last) c.br?.p ?: 0f else 0f))
    if (last) {
        c.br?.let { path.corner(reversed(it), { u -> w - u }, { v -> h - v }) }
        path.lineTo(c.bl?.p ?: 0f, h)
        c.bl?.let { path.corner(it.cubics, { u -> u }, { v -> h - v }) }
    } else path.moveTo(0f, h)
    path.lineTo(0f, if (first) c.tl?.p ?: 0f else 0f)
    return path
}

/**
 * Whether [point] lies inside the continuous rounded rect [rect] with corners [radius] — pure arithmetic (no Path), for
 * hit tests and the JVM tests: inside the rect, and, within a corner's span, on the inner side of its curve (flattened).
 */
internal fun continuousRectContains(rect: Rect, radius: Float, point: Offset, smoothing: Float = IOS_CORNER_SMOOTHING): Boolean {
    if (!rect.contains(point)) return false
    if (radius <= 0f) return true
    val c = cornerCurve(radius, smoothing, rect.minDimension / 2f)
    // the point in its nearest corner's frame: u in from the corner's vertical side, v down from its horizontal one
    val u = min(point.x - rect.left, rect.right - point.x)
    val v = min(point.y - rect.top, rect.bottom - point.y)
    if (u >= c.p || v >= c.p) return true
    // the curve from (p, 0) to (0, p) and the corner (0, 0) close a region that is OUTSIDE the shape
    val poly = ArrayList<Offset>()
    for (s in c.cubics) for (i in 0..16) {
        val t = i / 16f; val m = 1 - t
        val a = m * m * m; val b = 3 * m * m * t; val d = 3 * m * t * t; val e = t * t * t
        poly += Offset(a * s[0] + b * s[2] + d * s[4] + e * s[6], a * s[1] + b * s[3] + d * s[5] + e * s[7])
    }
    poly += Offset(0f, 0f)
    var outside = false
    var j = poly.size - 1
    for (i in poly.indices) {
        val pi = poly[i]; val pj = poly[j]
        if ((pi.y > v) != (pj.y > v) && u < (pj.x - pi.x) * (v - pi.y) / (pj.y - pi.y) + pi.x) outside = !outside
        j = i
    }
    return !outside
}

@Suppress("unused") private val ZERO = 0.dp
