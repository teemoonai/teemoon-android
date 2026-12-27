// Android-only (no Swift source): the store build's process start, which does nothing (src/devTools holds the dev build's).
package ai.teemoon.app

import android.content.Context

/** Every variant without the dev pages compiles this (app/build.gradle.kts). Keep it free of strings. */
internal object DevStartup {
    @Suppress("UNUSED_PARAMETER")
    fun onProcessStart(context: Context) {}

    @Suppress("UNUSED_PARAMETER")
    fun holdsAttachments(context: Context): Boolean = false
}
