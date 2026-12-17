// Backlog #16: the area-average downscale behind the bubble thumbnail (ImageResample), pinned on plain arrays. The stripe
// test through the real Skia re-encode is motion/ThumbnailStripeTest.
package ai.teemoon.app

import ai.teemoon.app.imaging.ImageResample
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class ImageResampleTest {
    private fun scale(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int, rowsRead: MutableList<Int> = mutableListOf()): IntArray {
        val out = IntArray(dw * dh)
        ImageResample.areaAverage(sw, sh, dw, dh,
            readRow = { y, row -> assertEquals("a row buffer, not the image", sw, row.size); rowsRead += y; System.arraycopy(src, y * sw, row, 0, sw) },
            writeRow = { y, row -> System.arraycopy(row, 0, out, y * dw, dw) })
        return out
    }
    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test fun anExactHalvingIsTheTwoByTwoMean() {
        val src = intArrayOf(grey(0), grey(255), grey(10), grey(20), grey(255), grey(0), grey(30), grey(40))   // 4×2
        assertArrayEquals(intArrayOf(grey(128), grey(25)), scale(src, 4, 2, 2, 1))   // 127.5 rounds half up; (10+20+30+40)/4
    }

    @Test fun theSameSizeIsACopy() {
        val src = IntArray(12) { (0xFF shl 24) or (it * 20 shl 8) or it }
        assertArrayEquals(src, scale(src, 4, 3, 4, 3))
    }

    @Test fun oneByOnePixelStripesAtAFractionalRatioComeOutGrey() {
        val (sw, sh, dw, dh) = listOf(2000, 30, 256, 4)
        val out = scale(IntArray(sw * sh) { if (it % sw % 2 == 0) grey(0) else grey(255) }, sw, sh, dw, dh)
        val v = out.map { (it and 0xFF).toDouble() }
        val mean = v.average(); val sd = sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
        assertTrue("mean $mean", abs(mean - 127.5) < 1.0)
        assertTrue("sd $sd: at most half a stripe uncovered per output pixel", sd < 4.0)
    }

    /** A transparent pixel's hidden colour stays out: half clear red and half opaque blue is blue at half alpha. */
    @Test fun colourIsAveragedPremultiplied() {
        val out = scale(intArrayOf(0x00FF0000, 0xFF0000FF.toInt()), 2, 1, 1, 1)
        assertEquals(0x800000FF.toInt(), out[0])
    }

    /** Every source row is read, in order, each at most twice (a row on the boundary between two output rows). */
    @Test fun theSourceIsStreamedARowAtATime() {
        val rows = mutableListOf<Int>()
        scale(IntArray(10 * 7) { grey(it % 256) }, 10, 7, 3, 3, rows)
        assertEquals((0 until 7).toList(), rows.distinct())
        assertEquals(rows.sorted(), rows)
        assertTrue(rows.groupingBy { it }.eachCount().values.all { it <= 2 })
    }

    @Test(expected = IllegalArgumentException::class) fun itNeverUpscales() { scale(IntArray(4), 2, 2, 3, 3) }
}
