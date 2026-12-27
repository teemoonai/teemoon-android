// android-only: the store and dev builds' half of the teemoon play seam (#65), which is nothing. iOS compiles start over in
// under `#if PLAY` (teemoon/App/PlayBuild.swift); Android compiles src/playOn + src/playOnly instead of this file only under
// `-Pteemoon.playId=true` (app/build.gradle.kts, docs/ANDROID_NATIVE.md). Keep it free of start over's names and strings:
// PlayBuildGuardTest scans it, and tools/check_play_build.py reads the packaged store APK for the classes.
package ai.teemoon.app

import android.content.Context
import androidx.compose.runtime.Composable

object PlayBuild {
    val isPlay: Boolean = false
    /** Settings › "start over" (teemoon play only). */
    val offersStartOver: Boolean get() = isPlay
    /** At process start, before any store opens: nothing to do outside teemoon play. */
    @Suppress("UNUSED_PARAMETER") fun beforeStores(context: Context) = Unit
    /** The settings root's "teemoon play" section: none here. */
    @Suppress("UNUSED_PARAMETER") @Composable fun SettingsSection(onOpen: () -> Unit) = Unit
    /** The page that section opens: never opened here. */
    @Suppress("UNUSED_PARAMETER") @Composable fun SettingsPage(onBack: () -> Unit) = Unit
}
