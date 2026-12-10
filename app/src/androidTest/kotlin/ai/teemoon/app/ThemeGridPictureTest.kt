package ai.teemoon.app

// android-only: the appearance grid's pictures are its live chats, on the device (perf/120-theme-grid-scroll). ThemeMiniChat
// draws each mini chat live once, then its bitmap; Robolectric's capture draws the edge host's blurs sharp, so pixel for
// pixel is held here: the grid's visible part on screen drawn live (MiniChatRaster.enabled false) and from the pictures.
// Phone-safe as ThemeGridScrollJankTest: the e2e app only, input only after the checks, no settings changes; only the grid's
// crops are saved (gridscroll/live.png, picture.png), nothing else on the screen.
//   adb shell am instrument -w -e class ai.teemoon.app.ThemeGridPictureTest ai.teemoon.e2e.test/ai.teemoon.app.TeemoonTestRunner

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ThemeGridPictureTest : ThemeGridDriver() {
    @org.junit.After fun picturesBackOn() { MiniChatRaster.enabled = true }

    /**
     * The pictures are the chats (ThemeMiniChat draws each one live once, then its bitmap): the grid's visible part on
     * screen, drawn live (MiniChatRaster.enabled false, as before the pictures) and from the pictures, pixel for pixel.
     * The crops of the grid only are kept (gridscroll/live.png, picture.png); nothing else on the screen is saved.
     */
    @Test fun thePicturesAreTheLiveChats() {
        val crops = listOf(false, true).map { pictures ->
            MiniChatRaster.enabled = pictures
            val r0 = MiniChatRaster.rasters
            val page = openAppearance()
            Thread.sleep(3_000)   // settled, still and pictured
            val grid = box("appearance.theme")
            assertOnTheGrid("screenshot")
            val shot = uia.takeScreenshot()
            val top = maxOf(grid.top, page.top).toInt(); val bottom = minOf(grid.bottom, page.bottom, shot.height.toFloat()).toInt()
            val left = grid.left.toInt().coerceAtLeast(0); val right = minOf(grid.right.toInt(), shot.width)
            val crop = android.graphics.Bitmap.createBitmap(shot, left, top, right - left, bottom - top)
            File(out, "${if (pictures) "picture" else "live"}.png").outputStream().use { crop.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            Log.w(TAG, "[gridscroll] ${if (pictures) "pictures" else "live"}: ${MiniChatRaster.rasters - r0} pictures taken; grid crop ${crop.width}x${crop.height} at y $top")
            close()
            crop
        }
        val (a, b) = crops
        assertTrue("the crops differ in size", a.width == b.width && a.height == b.height)
        val pa = IntArray(a.width * a.height); a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        val pb = IntArray(b.width * b.height); b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        fun ch(c: Int, k: Int) = (c shr k) and 0xff
        val diff = pa.indices.count { pa[it] != pb[it] }
        val over8 = pa.indices.count { i -> listOf(0, 8, 16).any { k -> kotlin.math.abs(ch(pa[i], k) - ch(pb[i], k)) > 8 } }
        val max = pa.indices.maxOf { i -> listOf(0, 8, 16).maxOf { k -> kotlin.math.abs(ch(pa[i], k) - ch(pb[i], k)) } }
        Log.w(TAG, "[gridscroll] live vs pictures: $diff of ${pa.size} pixels differ, $over8 by more than 8, max channel delta $max")
        // Pixel 10 Pro 2026-12-09 at 6938a1b1: 23438 of 890604 differ, 22958 of them by 1 (the composer's translucent fill
        // rounds once more through the bitmap), and 2 by more than 8 (10 and 11), both on the anti-aliased rim of one cell's
        // rounded clip, where the live chat and its picture meet the curve at different coverage. Invisible; so a few rim
        // pixels may pass 8, none may pass 16, and any real drift (a moved dot pattern, a missing blur) fails by thousands.
        assertTrue("$diff of ${pa.size} grid pixels differ from the live chats ($over8 by more than 8, max delta $max)", over8 <= 8 && max <= 16)
    }
}
