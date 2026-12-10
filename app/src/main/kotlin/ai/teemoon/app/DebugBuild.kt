package ai.teemoon.app

/** The one debug-build read for code that must be inert in a release build (1.1.1 audit B11, B19). */
internal val isDebugBuild: Boolean get() = BuildConfig.DEBUG

/**
 * A screenshot test's seam (1.1.1 audit B19): a value only a Paparazzi test supplies — a pinned date, pinned chrome
 * heights, a seeded search answer. The app never supplies one. In a release build the seam reads null whatever was
 * supplied, so it cannot change a frame, and the chrome checks (which run only on a pinned value) cannot throw. Paparazzi
 * runs the debug variant, where the value passes through and every golden is unchanged.
 */
internal fun <T : Any> screenshotSeam(value: T?, debug: Boolean = isDebugBuild): T? = if (debug) value else null
