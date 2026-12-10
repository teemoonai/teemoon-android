// android-only: 1.1.1 audit B13 — the main process's parse of the isolated decoder's reply.
package ai.teemoon.app

import ai.teemoon.app.imaging.ImageCaps
import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.app.imaging.ImageRejection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * The isolated decoder parses WebP, HEIF/HEIC, AVIF and TIFF with Android's ImageDecoder, whose parsers are not
 * memory-safe (IMAGE_DECODER.md, "Two walls"). If one of them is exploited, the reply the main process reads is the
 * attacker's. So the main process must read every reply under the same bounds whatever the input's format was, and
 * must never take a reply in one of those formats: they are decoded and re-encoded (JPEG/PNG) in the isolated
 * process end to end, and nothing in the main process parses them.
 */
class ImageDecodeFrameTest {
    private val magic = 0x7E1D_EC0D
    private val platformFormats = listOf("image/webp", "image/heif", "image/heic", "image/avif", "image/tiff")
    private val everyFormat = listOf("image/jpeg", "image/png") + platformFormats
    private val rejected = ImageDecodeFrame.Rejected(ImageRejection.DECODER_FAILED)

    private fun frame(mime: String, w: Int = 16, h: Int = 16, imageLen: Int = 4, image: ByteArray? = ByteArray(imageLen), thumbLen: Int = 4, thumb: ByteArray? = ByteArray(thumbLen)): ByteArray =
        ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).apply {
                writeInt(magic); writeInt(-1); writeUTF(mime); writeInt(w); writeInt(h)
                writeInt(imageLen); image?.let { write(it) }
                writeInt(thumbLen); thumb?.let { write(it) }
                flush()
            }
        }.toByteArray()

    private fun read(bytes: ByteArray) = ImageDecodeFrame.read(ByteArrayInputStream(bytes))

    @Test fun aWellFormedJpegOrPngReplyIsTaken() {
        for (mime in listOf("image/jpeg", "image/png")) assertTrue(mime, read(frame(mime)) is ImageDecodeFrame.Decoded)
    }

    /** WebP, HEIF, AVIF and TIFF exist only inside the isolated process: a reply claiming one is not a frame it wrote. */
    @Test fun aReplyInAPlatformFormatIsRefusedEvenWithinTheBounds() {
        for (mime in platformFormats) assertEquals("$mime reply was taken by the main process", rejected, read(frame(mime)))
    }

    /** Over a bound, for every format: the image, the thumbnail (each sent whole), the size, a length that lies. */
    @Test fun anOverBoundReplyIsRefusedForEveryFormat() {
        val over = ImageCaps.MAX_BYTES + 1
        val big = ByteArray(over)
        for (mime in everyFormat) {
            assertEquals("$mime: image over the cap", rejected, read(frame(mime, imageLen = over, image = big)))
            assertEquals("$mime: thumbnail over the cap", rejected, read(frame(mime, thumbLen = over, thumb = big)))
            assertEquals("$mime: width over the long side", rejected, read(frame(mime, w = ImageCaps.MAX_LONG_SIDE + 1)))
            assertEquals("$mime: height over the long side", rejected, read(frame(mime, h = ImageCaps.MAX_LONG_SIDE + 1)))
            assertEquals("$mime: no width", rejected, read(frame(mime, w = 0)))
            assertEquals("$mime: a negative length", rejected, read(frame(mime, imageLen = -1, image = null)))
            assertEquals("$mime: an empty image", rejected, read(frame(mime, imageLen = 0, image = null)))
            assertEquals("$mime: a length that claims more than is sent", rejected, read(frame(mime, imageLen = 1 shl 20, image = ByteArray(10), thumb = null)))
        }
    }
}
