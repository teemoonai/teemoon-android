// Backlog #16 (2026-12-12): the bubble thumbnail's downscale. iOS makes the thumbnail with ImageIO's downsampler
// (CGImageSourceCreateThumbnailAtIndex, kCGImageSourceThumbnailMaxPixelSize), which filters; Android made it with one
// bilinear Bitmap.createScaledBitmap — a 2-tap filter that, at the ~8× reduction from a stored 2048 to the 256 thumbnail,
// samples instead of averaging and folds fine detail (fabric, screens, railings) into streaks: the moiré marketing saw
// on a 1040px capture, there since 1.1.x. This is the filtering half, as an exact area average (a box filter of the
// reduction's width), pure Kotlin so the JVM tests pin it without a device. The stripe test is ThumbnailStripeTest.
package ai.teemoon.app.imaging

/**
 * An exact area-average downscale: each output pixel is the mean of the source area it covers, partial pixels weighted
 * by the fraction covered. Colour is averaged premultiplied by alpha, so a transparent pixel's hidden colour doesn't
 * bleed into its neighbours, and written out straight (unpremultiplied) as Bitmap.getPixels/setPixels take it.
 *
 * Memory: the source is read ONE ROW AT A TIME through [readRow] and the output is handed back one row at a time to
 * [writeRow], so a call holds one source row, one output row and four accumulators the output's width — never a copy of
 * the source, and no intermediate bitmap (the 12-10 "plan b" halving chain would have held a quarter-size one).
 */
object ImageResample {
    fun areaAverage(srcW: Int, srcH: Int, dstW: Int, dstH: Int, readRow: (y: Int, row: IntArray) -> Unit, writeRow: (y: Int, row: IntArray) -> Unit) {
        require(srcW > 0 && srcH > 0 && dstW > 0 && dstH > 0 && dstW <= srcW && dstH <= srcH) { "a downscale: $srcW×$srcH → $dstW×$dstH" }
        val cols = Spans(srcW, dstW)
        val rows = Spans(srcH, dstH)
        val src = IntArray(srcW)
        val out = IntArray(dstW)
        val a = DoubleArray(dstW); val r = DoubleArray(dstW); val g = DoubleArray(dstW); val b = DoubleArray(dstW)
        for (j in 0 until dstH) {
            a.fill(0.0); r.fill(0.0); g.fill(0.0); b.fill(0.0)
            // a source row on the boundary between two output rows is read for each, weighted by its share of either
            for (yi in rows.start[j] until rows.start[j + 1]) {
                val wy = rows.weight[yi]
                readRow(rows.index[yi], src)
                for (i in 0 until dstW) {
                    var sa = 0.0; var sr = 0.0; var sg = 0.0; var sb = 0.0
                    for (xi in cols.start[i] until cols.start[i + 1]) {
                        val p = src[cols.index[xi]]
                        val pa = (p ushr 24) * cols.weight[xi]
                        sa += pa; sr += (p shr 16 and 0xFF) * pa; sg += (p shr 8 and 0xFF) * pa; sb += (p and 0xFF) * pa
                    }
                    a[i] += sa * wy; r[i] += sr * wy; g[i] += sg * wy; b[i] += sb * wy
                }
            }
            for (i in 0 until dstW) {
                // the weights in either direction sum to 1, so a[i] is already the mean alpha (0..255)
                val alpha = a[i]
                out[i] = if (alpha <= 0.0) 0 else (level(alpha) shl 24) or (level(r[i] / alpha) shl 16) or (level(g[i] / alpha) shl 8) or level(b[i] / alpha)
            }
            writeRow(j, out)
        }
    }

    private fun level(v: Double): Int = (v + 0.5).toInt().coerceIn(0, 255)

    /**
     * For each output index k, the source indices it covers — index[start[k] until start[k+1]] — with each one's share of
     * it in weight (the shares of one output index sum to 1). Output k covers the source interval [k·s, (k+1)·s), s = src/dst.
     */
    private class Spans(src: Int, dst: Int) {
        val start = IntArray(dst + 1)
        val index: IntArray
        val weight: DoubleArray
        init {
            val scale = src.toDouble() / dst
            val idx = ArrayList<Int>(src + dst); val wts = ArrayList<Double>(src + dst)
            for (k in 0 until dst) {
                start[k] = idx.size
                val lo = k * scale; val hi = if (k == dst - 1) src.toDouble() else (k + 1) * scale
                var s = lo.toInt()
                while (s < hi && s < src) {
                    val cover = minOf(hi, s + 1.0) - maxOf(lo, s.toDouble())
                    if (cover > 1e-9) { idx += s; wts += cover / (hi - lo) }
                    s++
                }
            }
            start[dst] = idx.size
            index = idx.toIntArray(); weight = wts.toDoubleArray()
        }
    }
}
