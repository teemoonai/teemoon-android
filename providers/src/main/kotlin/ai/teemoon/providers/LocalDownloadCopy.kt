// Android-first (#68, onboarding map 2026-12-14). iOS followed with DownloadSpaceCheck; the sentence is the same on both:
// ports: teemoon/Providers/DownloadSpaceCheck.swift (iOS v1.2.1; message(requiredBytes:availableBytes:), the wording only; the check itself is LocalModelDownloader.spaceShortfall)
package ai.teemoon.providers

import java.util.Locale

/** User-visible copy for the on-device model download. */
object LocalDownloadCopy {
    // Final wording (#68, the maintainer 2026-12-16): change only with his go. Shown on the model's Where row; nothing was downloaded.
    fun notEnoughSpace(needBytes: Long, freeBytes: Long): String =
        "not enough free space. this download needs about ${gb(needBytes)} free and the phone has ${gb(freeBytes)} free. free up some space, then tap download again."

    private fun gb(bytes: Long): String = String.format(Locale.US, "%.1f gb", bytes.coerceAtLeast(0L) / (1024.0 * 1024 * 1024))
}
