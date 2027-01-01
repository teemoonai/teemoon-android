package ai.teemoon.app

// android-only: the store review prompt where there is no store. This is the GitHub APK and every local build; the Play
// bundle builds src/store-play instead (app/build.gradle.kts, `-Pteemoon.store=play`). The APK
// carries no Google Play libraries at all, not a disabled one.

import android.app.Activity

object StoreReview {
    fun request(activity: Activity) = Unit
}
