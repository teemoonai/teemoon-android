// android-only: 1.1.1 audit B9 — what a share to teemoon may hand the image reader.
package ai.teemoon.app

import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.app.imaging.ImageRejection
import ai.teemoon.app.imaging.PickedImages
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A share's EXTRA_STREAM is whatever URI the sending app chose. Read with teemoon's own identity, a `file:` URI into
 * teemoon's data, or a content URI of teemoon's own FileProvider, would hand that app teemoon's files as a "photo"
 * (the decoded image lands in a chat the sender may later see shared back). Only a content URI of another app's
 * provider is read.
 */
class SharedStreamTest {
    private val own = "ai.teemoon"

    @Test fun anotherAppsContentUriIsRead() {
        assertTrue(PickedImages.sharedStream("content", "com.google.android.apps.photos.contentprovider", own))
        assertTrue(PickedImages.sharedStream("content", "media", own))
        assertTrue("another app whose name merely starts with ours", PickedImages.sharedStream("content", "ai.teemoonish.files", own))
    }

    @Test fun hostileStreamsAreRefused() {
        val refused = listOf(
            "file" to "",                                    // file:///data/data/ai.teemoon/databases/chats.db
            "file" to null,
            "content" to "ai.teemoon.files",                 // our own FileProvider
            "content" to "ai.teemoon",
            "content" to "ai.teemoon.androidx-startup",
            "content" to "0@ai.teemoon.files",               // user-qualified: ContentResolver strips the user id
            "content" to "AI.TEEMOON.FILES",
            "content" to "ai.teemoon.files:443",
            "content" to null,
            "content" to "",
            "http" to "example.com",
            "https" to "example.com",
            "android.resource" to "ai.teemoon",
            "data" to null,
            null to null,
        )
        for ((scheme, authority) in refused) assertFalse("$scheme://$authority was admitted", PickedImages.sharedStream(scheme, authority, own))
        assertFalse("the dev build's own provider", PickedImages.sharedStream("content", "ai.teemoon.dev.files", "ai.teemoon.dev"))
    }

    /**
     * Through readShared: a file: URI into the app's own files, or the app's own provider, is never opened, let alone
     * decoded; another app's photo is. (Plain JVM: Robolectric may not share the unit task's JVM with Paparazzi.)
     */
    @Test fun ourOwnDataIsNeverRead() = runBlocking {
        var opened = 0
        val read: suspend () -> ImageDecodeFrame = { opened++; ImageDecodeFrame.Rejected(ImageRejection.TOO_MANY_BYTES) }
        for ((scheme, authority) in listOf("file" to "", "content" to "ai.teemoon.files", "content" to "0@ai.teemoon.files")) {
            assertEquals("$scheme://$authority", ImageDecodeFrame.Rejected(ImageRejection.UNREADABLE), PickedImages.readShared(scheme, authority, own, read))
        }
        assertEquals("the app's own data was opened", 0, opened)
        PickedImages.readShared("content", "media", own, read)
        assertEquals("another app's photo is read", 1, opened)
    }
}
