// ports: teemoon/Presentation/FirstRunMotion.swift @ iOS port pending (1.3)
// ports: teemoon/Presentation/KeyDetectionTimeline.swift @ iOS port pending (1.3)
package ai.teemoon.app

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.LocalServerKind
import android.view.HapticFeedbackConstants

/**
 * #65's motion, as values the composables read (docs/flows/65-onboarding-android/MOTION.md maps each iOS moment). The
 * bar (the maintainer 2026-12-15): Apple's own setup flows — motion explains what just happened; it never decorates or
 * delays. Springs only for movement, nothing over 1.2 s end to end, nothing blocks input, no sounds, no confetti.
 *
 * Reduce Motion on Android is the system animator duration scale at 0 ("remove animations"), which TeemoonTheme
 * provides as [LocalReduceMotion]; every function here takes it as a plain Boolean so the state sequences are JVM tests.
 * Do not put durations or haptic choices in the composables.
 */
object OnboardingMotion {
    /** iOS `.snappy` / `.smooth` and Reduce Motion's crossfade: the specs live in Motion.kt ([OnboardingSpecs]). */
    fun <T> snappy() = OnboardingSpecs.snappy<T>()
    fun <T> smooth() = OnboardingSpecs.smooth<T>()
    fun <T> crossfade() = OnboardingSpecs.crossfade<T>()

    /** "connect" while the computer is asked: it breathes down to this and back (Motion.breath); still under Reduce Motion. */
    const val PULSE_LOW = 0.45f
    /** How long the where chip keeps the check a finished download leaves in the ring's place. */
    const val LANDED_CHECK_MS = 1_600L

    /** One haptic each, never two at once, never on scroll (MOTION.md). */
    enum class Haptic {
        /** A guess or a choice (iOS `.selection`). */
        SELECTION,
        /** One per found key as the sweep passes it, and a star (iOS `.impact(.light)`). */
        LIGHT_IMPACT,
        /** ONE per completed step (iOS `.success`). */
        SUCCESS,
        /** A rejection (iOS `.error`). */
        ERROR;

        /** The View constant (CONFIRM / REJECT are API 30, SEGMENT_TICK API 34: all there at minSdk 34). */
        fun constant(): Int = when (this) {
            SELECTION -> HapticFeedbackConstants.SEGMENT_TICK
            LIGHT_IMPACT -> HapticFeedbackConstants.KEYBOARD_TAP
            SUCCESS -> HapticFeedbackConstants.CONFIRM
            ERROR -> HapticFeedbackConstants.REJECT
        }
    }
}

/** The first-run moments' timing, Reduce Motion paths, haptic triggers and TalkBack lines (iOS FirstRunMotion). */
object FirstRunMotion {
    /** The moon settles before the rows arrive. */
    const val MOON_SETTLE = 0.30
    const val ROW_STAGGER = 0.05
    /** One spring's settle. */
    const val SPRING = 0.35
    /** Nothing runs longer, end to end. */
    const val LONGEST = 1.2
    /** Rows rise this far as they fade in. */
    const val ROW_RISE_DP = 8

    fun rowDelay(index: Int, reduceMotion: Boolean): Double = if (reduceMotion) 0.0 else MOON_SETTLE + index * ROW_STAGGER

    fun arrivalEnds(rows: Int): Double = rowDelay(maxOf(0, rows - 1), reduceMotion = false) + SPRING

    enum class Insertion { RISE_AND_FADE, CROSSFADE }
    fun insertion(reduceMotion: Boolean) = if (reduceMotion) Insertion.CROSSFADE else Insertion.RISE_AND_FADE

    fun moonStartScale(reduceMotion: Boolean): Float = if (reduceMotion) 1f else 0.6f

    /**
     * Only an answer to a question asked: testing → connected is SUCCESS, testing → failed is ERROR. Nothing else.
     * [asked]: the user tapped for this probe; the form's own probe while typing settles is silent.
     */
    fun probeHaptic(old: AddEditProviderModel.ConnState, new: AddEditProviderModel.ConnState, asked: Boolean = true): OnboardingMotion.Haptic? {
        if (!asked || old != AddEditProviderModel.ConnState.Testing || old == new) return null
        return when (new) {
            AddEditProviderModel.ConnState.Connected -> OnboardingMotion.Haptic.SUCCESS
            is AddEditProviderModel.ConnState.Failed -> OnboardingMotion.Haptic.ERROR
            AddEditProviderModel.ConnState.Idle, AddEditProviderModel.ConnState.Testing -> null
        }
    }

    /** The weights were arriving and are now on the phone (not a cancel, not a switch away). */
    fun landed(before: FirstRunCard.Arriving?, after: FirstRunCard.Arriving?, installed: Boolean): Boolean =
        before != null && after == null && installed

    /** "gemma 4 e2b" for "gemma 4 e2b · tensor": the bundle's suffix comes with the file, and the downloading chip has no room for it. */
    fun chipName(model: String) = model.substringBefore(" ·").trim()

    /**
     * The model the where chip was drawing a ring for, after this look at it: kept over the moment between the download's job
     * ending and the file being seen (the chip reads "not downloaded" then), and dropped when another model is active.
     */
    fun chipArriving(was: String?, model: String?, downloading: Boolean, needsDownload: Boolean): String? = when {
        model == null -> null
        downloading -> chipName(model)
        needsDownload && was == chipName(model) -> was
        else -> null
    }

    /** The ring's model is on the phone now: the check, then nothing. Not a stopped download, not a switch away. */
    fun chipLanded(was: String?, model: String?, downloading: Boolean, needsDownload: Boolean): Boolean =
        was != null && model != null && was == chipName(model) && !downloading && !needsDownload

    /** The held line's badge: a clock while held, a check once it is sending. */
    enum class HeldBadge { CLOCK, CHECK }
    fun heldBadge(sending: Boolean) = if (sending) HeldBadge.CHECK else HeldBadge.CLOCK

    // TalkBack: one sentence per result. DRAFT.
    fun announceConnected(address: String, kind: LocalServerKind) = when (kind) {
        LocalServerKind.OLLAMA -> "connected to ollama at $address."
        LocalServerKind.LM_STUDIO -> "connected to lm studio at $address."
        LocalServerKind.UNKNOWN -> "connected to $address."
    }
    fun announceNothingAnswered(address: String) = "no reply from $address. a checklist follows."
    fun announceLanded(name: String) = "$name is ready."
}

/**
 * The key-detection moment's timing (iOS KeyDetectionTimeline): redacted paste, one sweep, keys fly to their rows, list.
 * Never longer than 1.2 s, never blocking: the rows exist from the first frame. Reduce Motion: the redacted paste
 * crossfades straight into the list, with no sweep and no ticks.
 */
data class KeyDetectionTimeline(val found: Int, val lines: Int) {
    enum class Phase { REDACTED, SWEEPING, FLYING, LIST }

    /** Rows arrive in paste order, 60 ms apart, tighter when there are many so the whole stays under 1.2 s. */
    val stagger: Double
        get() {
            if (found <= 1) return MAX_STAGGER
            val room = MAX_TOTAL - SWEEP_DURATION - FLY_DURATION
            return minOf(MAX_STAGGER, room / (found - 1))
        }

    /** When the sweep reaches pasted line [line]. */
    fun sweepDelay(line: Int): Double = if (lines <= 1) 0.0 else SWEEP_DURATION * line / (lines - 1)

    /** When found row [row] starts its flight. */
    fun flyDelay(row: Int): Double = SWEEP_DURATION + stagger * maxOf(0, row)

    /**
     * Android: when found row [row] starts to arrive, after the drawn paste has left ([LEAVE_DURATION]). Rows rise in place here
     * (docs/flows/65-onboarding-android/MOTION.md), so nothing waits out a flight, and the last one is still by [MAX_TOTAL].
     */
    fun arrivalDelay(row: Int): Double =
        minOf(MAX_STAGGER, (MAX_TOTAL - SWEEP_DURATION - LEAVE_DURATION - FLY_DURATION) / maxOf(1, found - 1)) * maxOf(0, row)

    val total: Double get() = flyDelay(maxOf(0, found - 1)) + FLY_DURATION

    companion object {
        const val SWEEP_DURATION = 0.5
        const val FLY_DURATION = 0.35
        const val MAX_STAGGER = 0.06
        /** The drawn paste's fade, before the first row: the two are never on the screen together. */
        const val LEAVE_DURATION = 0.1
        const val MAX_TOTAL = 1.2
        /** Reduce Motion: how long the redacted paste holds before the crossfade. */
        const val REDUCED_HOLD = 0.25

        fun phases(reduceMotion: Boolean): List<Phase> =
            if (reduceMotion) listOf(Phase.REDACTED, Phase.LIST) else listOf(Phase.REDACTED, Phase.SWEEPING, Phase.FLYING, Phase.LIST)

        /** One light tick per found key as the sweep passes it; none without the sweep. */
        fun lightTicks(found: Int, reduceMotion: Boolean): Int = if (reduceMotion) 0 else found
    }
}

/**
 * Which haptic a counter change calls for. The models count (AddKeysModel.checksFinished / rejections, KeyFixModel.saves /
 * rejections, AddEditProviderModel.keyRejections); a composable keys a LaunchedEffect on the counter and plays this once.
 * A counter that did not go up plays nothing, so a recomposition never buzzes twice.
 */
object OnboardingHaptics {
    fun onCount(before: Int, after: Int, haptic: OnboardingMotion.Haptic): OnboardingMotion.Haptic? = if (after > before) haptic else null

    /** The save button: SUCCESS when it reaches its checkmark, nothing for save → checking. */
    fun saveButton(old: AddEditProviderModel.SaveButton, new: AddEditProviderModel.SaveButton): OnboardingMotion.Haptic? =
        if (old != new && new == AddEditProviderModel.SaveButton.SAVED) OnboardingMotion.Haptic.SUCCESS else null

    /** E2's star: a light tick on star only; unstar is quiet. */
    fun star(wasStarred: Boolean, isStarred: Boolean): OnboardingMotion.Haptic? =
        if (ai.teemoon.providers.ModelStars.ticks(wasStarred, isStarred)) OnboardingMotion.Haptic.LIGHT_IMPACT else null

    /** C1: SELECTION when the guess's identity changes to a guess, not per keystroke. */
    fun guess(old: String?, new: String?): OnboardingMotion.Haptic? = if (new != null && new != old) OnboardingMotion.Haptic.SELECTION else null
}
