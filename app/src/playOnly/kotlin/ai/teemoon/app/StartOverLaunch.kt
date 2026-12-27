// ports: teemoon/App/StartOver.swift @ iOS port pending (1.3) (StartOver.app and wipeAppKeychain, on Android's directories and keystore)
// teemoon play only (#65), src/playOnly: never in the store build (PlayBuildGuardTest, tools/check_play_build.py).
package ai.teemoon.app

import android.app.Activity
import android.content.Context
import android.util.Log
import java.io.File
import java.security.KeyStore

/**
 * [StartOver] on this app: its directories, its keystore, and the launch hook that runs the wipe before any store opens.
 *
 * What goes is everything in the app's data directory — Room's database and its sidecars (`databases/`: chats), the
 * preference files (`shared_prefs/`: settings, onboarding state, developer mode), `files/` (providers.json: setups;
 * keys/: the sealed api keys; attachments, the attestation caches), `no_backup/`, the caches — and the app's external
 * cache and files directories, then every Android Keystore entry (the api-key master key, the session-affinity key).
 * What stays: `files/LocalModels` when "keep downloaded gemma" is on, and the runtime's own `code_cache` and `lib`.
 * The marker sits in the data directory itself, beside those folders.
 */
object StartOverLaunch {
    private const val TAG = "start-over"

    fun of(context: Context): StartOver {
        val data = context.dataDir
        return StartOver(
            marker = File(data, StartOver.MARKER_NAME),
            roots = listOf(data) + listOfNotNull(context.externalCacheDir, context.getExternalFilesDir(null)),
            alwaysKept = listOf(File(data, "code_cache"), File(data, "lib")),
            // the one place the phone's weights live (AppState.localStorage)
            keptWhenKeepingModels = listOf(File(context.filesDir, "LocalModels")),
            wipeKeys = ::wipeKeystore,
            log = { Log.w(TAG, it) },
        )
    }

    /**
     * TeemoonApplication.onCreate, before anything opens a store. The wipe is file work, and the launch does none on the
     * main thread (1.2.2, MainThreadDiskGuard; docs/ARCHITECTURE.md): it runs on its own thread and the launch waits for
     * it, as AppState waits for its launch lane's first reads. Without a marker that is one file check.
     */
    fun beforeStores(context: Context) {
        val worker = Thread({
            try { if (of(context).runIfPending()) Log.i(TAG, "started over") }
            catch (e: Exception) { Log.e(TAG, "start over failed", e) }
        }, "teemoon-start-over")
        worker.start()
        worker.join()
    }

    /** Every entry this app's keystore holds. Android's keystore is per app (per UID), so no other app's. */
    fun wipeKeystore() {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (alias in ks.aliases().toList()) runCatching { ks.deleteEntry(alias) }.onFailure { Log.w(TAG, "keystore entry not deleted: $it") }
    }

    /**
     * The row, after its marker is written: close this app. Its task leaves recents, so "open it again" is a fresh launch,
     * and the process ends, so nothing holds the store open while the next launch wipes it (iOS: exit(0)). A running
     * download or turn ends with the process; neither service is sticky, so neither comes back on its own.
     */
    fun quit(activity: Activity?) {
        activity?.finishAndRemoveTask()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
