// ports: teemoon/App/PlayBuild.swift @ iOS port pending (1.3)
// The teemoon play half of the seam (#65), src/playOn: compiled only under `-Pteemoon.playId=true` (app/build.gradle.kts),
// the Android form of iOS's `#if PLAY`. src/playOff holds the store's half, the same API doing nothing; main code reaches
// start over only through these members (PlayBuildGuardTest).
package ai.teemoon.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object PlayBuild {
    val isPlay: Boolean = true
    /** Settings › "start over" (teemoon play only). */
    val offersStartOver: Boolean get() = isPlay
    /** At process start, before any store opens: a start over the row asked for runs now (StartOverLaunch). */
    fun beforeStores(context: Context) = StartOverLaunch.beforeStores(context)
    /** The settings root's "teemoon play" section: its one row, start over. */
    @Composable fun SettingsSection(onOpen: () -> Unit) = StartOverSettingsSection(onOpen)
    /** The start-over page: the marker is written off the main thread; once it is, the page fades and the app closes. */
    @Composable fun SettingsPage(onBack: () -> Unit) {
        val context = LocalContext.current
        val model = remember { StartOverModel() }
        val scope = rememberCoroutineScope()
        StartOverScreen(model, onBack = onBack,
            onConfirm = { scope.launch { model.confirm { keep -> withContext(Dispatchers.IO) { StartOverLaunch.of(context.applicationContext).request(keep) } } } },
            onFaded = { StartOverLaunch.quit(context.activity()) })
    }

    private fun Context.activity(): Activity? = generateSequence(this) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
}
