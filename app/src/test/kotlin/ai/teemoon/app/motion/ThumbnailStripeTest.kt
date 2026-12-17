// Backlog #16 (marketing's 1040px capture, 2026-12): the photo in a chat bubble was streaky — moiré — since 1.1.x. iOS makes
// its thumbnail with ImageIO's downsampler (CGImageSourceCreateThumbnailAtIndex with a max pixel size), which filters;
// Android made it with one bilinear Bitmap.createScaledBitmap from the stored image, a 2-tap filter at a ~8× reduction,
// which samples rather than averages and folds fine detail into stripes. The stripe test (planned 12-10, "plan b + a
// stripe test"): a 1-px black/white stripe image through the real re-encode, its thumbnail read back as the bubble does.
// Robolectric with native graphics, so the scaling and the JPEG are Skia's own; the motion package's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.imaging.ImageCaps
import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.app.imaging.ImageDecodeService
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class)
class ThumbnailStripeTest {
    /**
     * 2000 × 1500, under the stored cap so the stored image IS the source, and a 7.8125× reduction to the 256 × 192
     * thumbnail: not a whole number, so a sampling filter lands on every phase of the stripes and draws them as bands.
     */
    private fun stripes(vertical: Boolean, w: Int = 2000, h: Int = 1500): Bitmap {
        val px = IntArray(w * h) { i -> val (x, y) = i % w to i / w; if (((if (vertical) x else y) and 1) == 0) 0xFF000000.toInt() else -1 }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, w, 0, 0, w, h) }
    }

    private class Stats(val mean: Double, val sd: Double)
    private fun thumbOf(src: Bitmap): Bitmap {
        val out = ImageDecodeService.reencoded(src, alpha = false, ImageCaps.MAX_LONG_SIDE, ImageCaps.THUMB_LONG_SIDE) as ImageDecodeFrame.Decoded
        return BitmapFactory.decodeByteArray(out.thumbnail, 0, out.thumbnail.size)   // as ImageThumbRow reads it
    }
    private fun luma(b: Bitmap): Stats {
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val v = px.map { ((it shr 16 and 0xFF) + (it shr 8 and 0xFF) + (it and 0xFF)) / 3.0 }
        val mean = v.average()
        return Stats(mean, sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size))
    }

    /**
     * Half the source is 0 and half 255, so a thumbnail that averages what each of its pixels covers is a flat 127.5.
     * Bounds, in 8-bit levels:
     *  - mean within 6 of 127.5: any filter that weighs the source fairly keeps the mean; a sampler can drift.
     *  - standard deviation ≤ 8 (variance ≤ 64). An exact area average over 7.8125 px of 1-px stripes leaves at most
     *    half a stripe uncovered per pixel, ~2.9 levels sd (computed for this geometry); JPEG q85 adds ~1–2 on a near-flat
     *    field. 8 is ~2.5× that, and ~9× under the bilinear thumbnail's ~73 (full black-to-white bands), so it tells a
     *    filtering downscale from a sampling one without pinning one filter's exact residue.
     */
    private fun assertNoMoire(what: String, t: Bitmap) {
        assertEquals("$what width", 256, t.width); assertEquals("$what height", 192, t.height)
        val s = luma(t)
        assertTrue("$what: mean ${"%.1f".format(s.mean)}, not ~127.5", kotlin.math.abs(s.mean - 127.5) <= 6.0)
        assertTrue("$what: aliasing — sd ${"%.1f".format(s.sd)} levels (≤ 8 for a filtered downscale)", s.sd <= 8.0)
    }

    @Test fun verticalStripesComeOutGrey() = assertNoMoire("vertical stripes", thumbOf(stripes(vertical = true)))
    @Test fun horizontalStripesComeOutGrey() = assertNoMoire("horizontal stripes", thumbOf(stripes(vertical = false)))

    /** A source over the stored cap (4000 × 3000, as a phone photo): the thumbnail is filtered from the decode, not from a stored image that a 2× bilinear pass already folded. */
    @Test fun aSourceOverTheStoredCapComesOutGreyToo() = assertNoMoire("4000×3000 stripes", thumbOf(stripes(vertical = true, w = 4000, h = 3000)))
}
