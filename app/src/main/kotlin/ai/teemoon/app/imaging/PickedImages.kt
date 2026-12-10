package ai.teemoon.app.imaging

import android.content.ContentResolver
import android.net.Uri

/**
 * What the composer does with a picked photo (IMAGES.md §4; audit's picker contract). The system Photo Picker, or the
 * documents UI it falls back to on a phone without Play, hands over a content URI — any app could have put any bytes
 * behind it, so nothing about it is trusted: not the type it claims, not the file name, not the container. This reads at
 * most 20 MiB + 1 of its bytes through the content resolver (no parsing in this process) and hands them to the isolated
 * decoder, which keeps JPEG, PNG, GIF and BMP (Wuffs) or WebP and HEIC (ImageDecoder, the maintainer 2026-11-11) by magic
 * number and returns pixels it re-encoded — so a photo's EXIF, XMP or ICC, and the GPS position a camera writes there,
 * never reach the store or a provider. Anything else — a video, a document — is refused with [ImageCopy.UNREADABLE].
 */
object PickedImages {
    suspend fun read(resolver: ContentResolver, uri: Uri, decoder: ImageDecoderPort): ImageDecodeFrame {
        val bytes = runCatching { resolver.openInputStream(uri)?.use { ImageDecodeService.readCapped(it) } }.getOrNull()
            ?: return ImageDecodeFrame.Rejected(ImageRejection.TOO_MANY_BYTES)
        return decoder.decode(bytes)
    }

    /**
     * A photo another app SHARED to teemoon (ShareIn): read as [read] reads a picked one, but only from a stream
     * [sharedStream] admits. Anything else is the "couldn't be read" tile, and nothing of it is opened.
     */
    suspend fun readShared(resolver: ContentResolver, uri: Uri, ownPackage: String, decoder: ImageDecoderPort): ImageDecodeFrame =
        readShared(uri.scheme, uri.authority, ownPackage) { read(resolver, uri, decoder) }

    /** [readShared] with the read as a step, so the gate is held on the JVM without Robolectric (it shares Paparazzi's JVM). */
    internal suspend fun readShared(scheme: String?, authority: String?, ownPackage: String, read: suspend () -> ImageDecodeFrame): ImageDecodeFrame =
        if (sharedStream(scheme, authority, ownPackage)) read() else ImageDecodeFrame.Rejected(ImageRejection.UNREADABLE)

    /**
     * 1.1.1 audit B9: a share's EXTRA_STREAM is whatever URI the sending app chose, and teemoon opens it with its OWN
     * identity — so a `file:` URI into teemoon's data (file:///data/data/ai.teemoon/…) or a content URI of teemoon's own
     * provider would read teemoon's files as a "photo" into a chat. Only `content:` from another app's provider is read.
     * Every provider teemoon declares is `${applicationId}…`, so its authority is [ownPackage] or under it; the
     * authority is compared without a user id (`0@…`, which ContentResolver strips before it finds the provider) or a
     * port, and case-insensitively. The paste passes the same gate ([readPasted]); the picker and the camera (our own
     * FileProvider, by design) keep [read].
     */
    fun sharedStream(scheme: String?, authority: String?, ownPackage: String): Boolean {
        if (scheme != "content") return false
        val host = authority?.substringAfterLast('@')?.substringBefore(':')?.trim()?.lowercase()
        if (host.isNullOrEmpty()) return false
        val own = ownPackage.lowercase()
        return host != own && !host.startsWith("$own.")
    }

    /**
     * A paste's images: every URI's bytes read first, at once — a clip's read grant can end when the clipboard changes,
     * and decoding ten images one by one would leave the last ones waiting on it — then each decoded in clip order.
     * 1.1.1 audit B9 follow-up: a clip's URI is whatever the app that set the clipboard chose, read with teemoon's own
     * identity as a share's is, so it passes [sharedStream] too. A `file:` URI or one of teemoon's own providers is the
     * "couldn't be read" tile ([ImageRejection.UNREADABLE]) and is never opened; the others keep their clip order.
     */
    suspend fun readPasted(resolver: ContentResolver, uris: List<Uri>, ownPackage: String, decoder: ImageDecoderPort,
                           ownCopies: Set<String> = emptySet()): List<ImageDecodeFrame> =
        readPasted(uris.map { Triple(it.scheme, it.authority, it.toString()) }, ownPackage, ownCopies,
            { i -> runCatching { resolver.openInputStream(uris[i])?.use { ImageDecodeService.readCapped(it) } }.getOrNull() }, decoder)

    /** [readPasted] with the open as a step, so the gate is held on the JVM (as [readShared]). */
    internal suspend fun readPasted(streams: List<Triple<String?, String?, String>>, ownPackage: String, ownCopies: Set<String> = emptySet(),
                                    open: (Int) -> ByteArray?, decoder: ImageDecoderPort): List<ImageDecodeFrame> {
        // Audit, after 170ebae4: the viewer's "copy" puts our own FileProvider URI on the clipboard (Clipboard.copy +
        // ImageClip), so copy → paste inside teemoon must still read. Only a URI teemoon itself put there passes, by exact
        // match, under our provider's plain authority; any other URI of ours stays refused.
        fun ownCopy(scheme: String?, authority: String?, uri: String) =
            scheme == "content" && authority == "$ownPackage.files" && uri in ownCopies
        val admitted = streams.map { (scheme, authority, uri) -> sharedStream(scheme, authority, ownPackage) || ownCopy(scheme, authority, uri) }
        val bytes = streams.indices.map { i -> if (admitted[i]) open(i) else null }
        return bytes.mapIndexed { i, b ->
            if (!admitted[i]) ImageDecodeFrame.Rejected(ImageRejection.UNREADABLE)
            else b?.let { decoder.decode(it) } ?: ImageDecodeFrame.Rejected(ImageRejection.TOO_MANY_BYTES)
        }
    }
}
