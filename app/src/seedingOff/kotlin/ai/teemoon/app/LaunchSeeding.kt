package ai.teemoon.app

// Android-only (no Swift source): the store build's launch seeding, which is none (src/seeding holds the real one).

import ai.teemoon.chat.ChatRepository
import android.content.Intent

/**
 * Every variant but debug and the measured build types compiles this (app/build.gradle.kts): no launch is armed, no extra
 * is read, and nothing of UiTestSeeding is in the dex (tools/check_release_seeds.py). Keep it free of strings.
 */
internal object LaunchSeeding {
    /** Nothing forced: the store session's verdict is always its own (1.2.0 audit: no seed writer ships). */
    val trustSeeds: ai.teemoon.confidential.TrustSeedSource get() = ai.teemoon.confidential.TrustSeedSource.None
    @Suppress("UNUSED_PARAMETER") fun armed(activity: MainActivity, intent: Intent?): Boolean = false
    @Suppress("UNUSED_PARAMETER") fun uiTestingFlag(intent: Intent?): Boolean = false
    @Suppress("UNUSED_PARAMETER") fun beforeRepo(activity: MainActivity, app: AppState, intent: Intent?) {}
    @Suppress("UNUSED_PARAMETER") fun scriptedTransport(text: String): ai.teemoon.inference.GenerationTransport? = null
    @Suppress("UNUSED_PARAMETER") fun afterRepo(activity: MainActivity, app: AppState, repo: ChatRepository, intent: Intent?): Route? = null
}
