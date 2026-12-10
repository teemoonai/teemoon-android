// android-only: 1.1.1 audit B9 follow-up — what a paste may hand the image reader.
package ai.teemoon.app

import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.app.imaging.ImageDecoderPort
import ai.teemoon.app.imaging.ImageRejection
import ai.teemoon.app.imaging.PickedImages
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A clipboard URI is whatever the app that set the clip chose, and teemoon opens it with its own identity — the same
 * hole B9 closed for a share. A paste of teemoon's own provider, or of a `file:` URI, is the "couldn't be read" tile and
 * is never opened; another app's content URI is read. (Plain JVM, as SharedStreamTest: no Robolectric.)
 */
class PastedStreamTest {
    private val own = "ai.teemoon"
    private val decoded = ImageDecodeFrame.Rejected(ImageRejection.DECODER_FAILED)   // a stand-in the fake decoder returns
    private val decoder = ImageDecoderPort { decoded }

    @Test fun ourOwnDataIsNeverReadFromAPaste() = runBlocking {
        val opened = ArrayList<Int>()
        val streams = listOf(
            "content" to "ai.teemoon.files",            // our own FileProvider
            "file" to "",                               // file:///data/data/ai.teemoon/databases/chats.db
            "content" to "com.google.android.apps.photos.contentprovider",
            "content" to "0@ai.teemoon.files",
            "content" to "media",
            "file" to null,
        )
        val out = PickedImages.readPasted(streams.map { Triple(it.first, it.second, "") }, own, open = { i -> opened += i; byteArrayOf(1) }, decoder = decoder)
        val refused = ImageDecodeFrame.Rejected(ImageRejection.UNREADABLE)
        assertEquals(listOf(refused, refused, decoded, refused, decoded, refused), out)
        assertEquals("only another app's URIs were opened", listOf(2, 4), opened)
    }

    /**
     * Audit, after 170ebae4: the viewer's "copy" (Clipboard.copy with ImageClip) puts teemoon's own FileProvider URI on
     * the clipboard, so a paste of it back into teemoon must still read. Only that exact URI, the one teemoon itself just
     * put there, passes; another URI of our own provider still doesn't.
     */
    @Test fun anImageTeemoonJustCopiedPastesBack() = runBlocking {
        val copied = "content://ai.teemoon.files/attachments/a1.jpg"
        val opened = ArrayList<Int>()
        val streams = listOf(
            Triple("content", "ai.teemoon.files", copied),
            Triple("content", "ai.teemoon.files", "content://ai.teemoon.files/attachments/other.jpg"),
            Triple("content", "0@ai.teemoon.files", "content://0@ai.teemoon.files/attachments/a1.jpg"),
        )
        val out = PickedImages.readPasted(streams, own, ownCopies = setOf(copied), open = { i -> opened += i; byteArrayOf(1) }, decoder = decoder)
        val refused = ImageDecodeFrame.Rejected(ImageRejection.UNREADABLE)
        assertEquals(listOf(decoded, refused, refused), out)
        assertEquals("only the URI teemoon copied was opened", listOf(0), opened)
    }
}
