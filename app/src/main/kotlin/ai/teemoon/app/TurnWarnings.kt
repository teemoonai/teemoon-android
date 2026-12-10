package ai.teemoon.app

import android.util.Log

/**
 * Where a turn's warnings go: the log, as iOS's `logger.warning` (HTTPTransport.swift, GenerationEngine.swift) —
 * a truncated prompt, stripped tool markup, a withheld reply, an unverified signature. Never the screen: showing them
 * would be new on both platforms, a product item of its own (pm, 2026-10-25). Until 1.1.0 they were collected into
 * ChatUiState.warnings, which nothing read, while the docs said they were shown (audit gardener #1).
 *
 * The engine's messages carry counts, not content (GenerationEngineTest.theContainmentWarningCarriesCountsNotTheRemovedText).
 */
object TurnWarnings {
    /** The system log. Replaced in tests; `adb logcat -s teemoon` reads it on a device. */
    @Volatile var logger: (String) -> Unit = { Log.w("teemoon", it) }

    /**
     * 1.1.1 audit B11: the system log is readable by bug reports and anything granted READ_LOGS, and a warning's text is
     * not always the app's own (a verifier's mismatch detail, a fetch error, an exception's message). A release build
     * logs the warning's kind only — iOS's `Logger` likewise shows its interpolations as `<private>` outside a debugger.
     */
    @Volatile var includeText: Boolean = isDebugBuild

    fun log(message: String) = logger("[warning] " + if (includeText) message else kind(message))

    /** A fixed label per known warning, matched on the engine's own leading words; never any of the message itself. */
    private val KINDS = listOf(
        "[TEE]" to "TEE", "[context]" to "context", "[containment]" to "containment",
        "round budget exhausted" to "round budget", "reasoning-only reply" to "reasoning-only reply",
        "write to deleted thread dropped" to "store write dropped",
    )

    private fun kind(message: String): String = KINDS.firstOrNull { message.startsWith(it.first) }?.second ?: "other"
}
