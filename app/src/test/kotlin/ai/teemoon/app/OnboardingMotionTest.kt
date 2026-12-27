// ports: teemoonTests/KeyMotionTests.swift @ iOS port pending (1.3)
// ports: teemoonTests/FirstRunMotionTests.swift @ iOS port pending (1.3)
//
//  motion as state sequences (MOTION.md, MOTION-first-run.md): what runs in what order, how long, what Reduce Motion
// leaves, and which one haptic each moment plays. The redacted paste keeps no text but the keys.
package ai.teemoon.app

import ai.teemoon.app.OnboardingMotion.Haptic
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.ConnState
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.LocalServerKind
import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactedPasteTest {
    private val or1 = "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"
    private val xai = "xai-TESTxTESTxTESTxTEST0123456789abcdefABCDEF0123456789abcdefABCDEF0123456789"
    private val dump = """
        HOME=/Users/someone
        AWS_SECRET_ACCESS_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY
        GITHUB_TOKEN=ghp_EXAMPLEexampleEXAMPLEexample012345
        OPENROUTER_API_KEY=$or1

        here is grok: $xai and again $or1
    """.trimIndent()

    @Test fun noTextButTheKeysSurvivesIntoTheDrawing() {
        val layout = KeyPaste.redact(dump)
        val drawn = layout.lines.flatMap { it.segments }.joinToString { s -> if (s is KeyPaste.RedactedLine.Segment.Key) s.key else s.toString() }
        for (secret in listOf("Users", "wJalr", "EXAMPLEKEY", "ghp_", "GITHUB", "OPENROUTER_API_KEY", "here", "grok:")) {
            assertFalse("$secret would be readable", drawn.contains(secret))
        }
        assertEquals("one drawn line per pasted line, so the box doesn't jump", 6, layout.lines.size)
        assertTrue(layout.lines[4].segments.isEmpty())
    }

    @Test fun keysAreDrawnSharpAndOnlyTheirFirstSightingFlies() {
        val layout = KeyPaste.redact(dump)
        val keys = layout.lines.flatMap { it.segments }.filterIsInstance<KeyPaste.RedactedLine.Segment.Key>()
        assertEquals(listOf(or1, xai, or1), keys.map { it.key })
        assertEquals("a repeat has no found row to fly into; github's token is row 0, named and never drawn", listOf(1, 2, null), keys.map { it.found })
        assertEquals(KeyPaste.parse(dump), layout.result)
    }

    @Test fun otherTextBecomesBarsOfItsLength() {
        assertEquals(listOf(KeyPaste.RedactedLine.Segment.Bar(19)), KeyPaste.redact("HOME=/Users/someone").lines[0].segments)
        assertEquals(listOf(KeyPaste.RedactedLine.Segment.Bar(1), KeyPaste.RedactedLine.Segment.Space, KeyPaste.RedactedLine.Segment.Bar(1)),
            KeyPaste.redact("a b").lines[0].segments)
    }
}

class KeyDetectionTimelineTest {
    @Test fun fullMotionRunsRedactedSweepFlyList() {
        assertEquals(listOf(KeyDetectionTimeline.Phase.REDACTED, KeyDetectionTimeline.Phase.SWEEPING, KeyDetectionTimeline.Phase.FLYING,
            KeyDetectionTimeline.Phase.LIST), KeyDetectionTimeline.phases(reduceMotion = false))
    }

    @Test fun reduceMotionCrossfadesStraightToTheList() {
        assertEquals(listOf(KeyDetectionTimeline.Phase.REDACTED, KeyDetectionTimeline.Phase.LIST), KeyDetectionTimeline.phases(reduceMotion = true))
        assertEquals(0, KeyDetectionTimeline.lightTicks(found = 4, reduceMotion = true))
    }

    @Test fun theWholeMomentFitsInOnePointTwoSeconds() {
        for (found in listOf(1, 2, 4, 10, 30, 80)) {
            val t = KeyDetectionTimeline(found, maxOf(found, 40))
            assertTrue("$found", t.total <= 1.2 + 1e-9)
            assertTrue("$found", t.flyDelay(found - 1) + KeyDetectionTimeline.FLY_DURATION <= t.total + 1e-9)
        }
    }

    @Test fun rowsArriveInPasteOrderSixtyMillisecondsApart() {
        val t = KeyDetectionTimeline(4, 40)
        assertEquals(0.06, t.stagger, 1e-12)
        val expected = listOf(0.0, 0.06, 0.12, 0.18).map { it + KeyDetectionTimeline.SWEEP_DURATION }
        (0 until 4).forEach { assertEquals(expected[it], t.flyDelay(it), 1e-9) }
    }

    @Test fun theSweepReachesEachLineInOrderWithinHalfASecond() {
        val t = KeyDetectionTimeline(2, 10)
        val delays = (0 until 10).map(t::sweepDelay)
        assertEquals(delays.sorted(), delays)
        assertEquals(0.0, delays.first(), 0.0)
        assertTrue(delays.all { it in 0.0..KeyDetectionTimeline.SWEEP_DURATION })
    }

    @Test fun oneLightTickPerFoundKey() {
        assertEquals(4, KeyDetectionTimeline.lightTicks(found = 4, reduceMotion = false))
    }
}

class OnboardingHapticsTest {
    @Test fun eachHapticIsOnePlatformConstant() {
        assertEquals(HapticFeedbackConstants.CONFIRM, Haptic.SUCCESS.constant())
        assertEquals(HapticFeedbackConstants.REJECT, Haptic.ERROR.constant())
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, Haptic.SELECTION.constant())
        assertEquals(HapticFeedbackConstants.KEYBOARD_TAP, Haptic.LIGHT_IMPACT.constant())
    }

    /** A counter going up plays its haptic once; the same value again (a recomposition) plays nothing. */
    @Test fun aCounterPlaysOncePerStep() {
        assertEquals(Haptic.SUCCESS, OnboardingHaptics.onCount(0, 1, Haptic.SUCCESS))
        assertNull(OnboardingHaptics.onCount(1, 1, Haptic.SUCCESS))
    }

    @Test fun theSaveButtonSucceedsOnTheCheckmarkOnly() {
        assertNull(OnboardingHaptics.saveButton(AddEditProviderModel.SaveButton.SAVE, AddEditProviderModel.SaveButton.CHECKING))
        assertEquals(Haptic.SUCCESS, OnboardingHaptics.saveButton(AddEditProviderModel.SaveButton.CHECKING, AddEditProviderModel.SaveButton.SAVED))
        assertNull(OnboardingHaptics.saveButton(AddEditProviderModel.SaveButton.CHECKING, AddEditProviderModel.SaveButton.SAVE))
    }

    @Test fun onlyStarringTicks() {
        assertEquals(Haptic.LIGHT_IMPACT, OnboardingHaptics.star(wasStarred = false, isStarred = true))
        assertNull(OnboardingHaptics.star(wasStarred = true, isStarred = false))
    }

    @Test fun theGuessTicksWhenItChangesNotPerKeystroke() {
        assertEquals(Haptic.SELECTION, OnboardingHaptics.guess(null, "looks:openrouter"))
        assertNull(OnboardingHaptics.guess("looks:openrouter", "looks:openrouter"))
        assertNull("an emptied field is quiet", OnboardingHaptics.guess("looks:openrouter", null))
    }
}

class FirstRunMotionTest {
    @Test fun rowsArriveStaggeredAndFinishWithinTheBudget() {
        assertEquals(FirstRunMotion.MOON_SETTLE, FirstRunMotion.rowDelay(0, reduceMotion = false), 0.0)
        assertEquals(FirstRunMotion.MOON_SETTLE + 0.10, FirstRunMotion.rowDelay(2, reduceMotion = false), 1e-12)
        assertTrue(FirstRunMotion.arrivalEnds(3) <= FirstRunMotion.LONGEST)
        assertTrue(FirstRunMotion.LONGEST <= 1.2)
    }

    @Test fun reduceMotionCrossfadesWithNoStaggerAndNoMovement() {
        assertEquals(0.0, FirstRunMotion.rowDelay(2, reduceMotion = true), 0.0)
        assertEquals(FirstRunMotion.Insertion.CROSSFADE, FirstRunMotion.insertion(reduceMotion = true))
        assertEquals(FirstRunMotion.Insertion.RISE_AND_FADE, FirstRunMotion.insertion(reduceMotion = false))
        assertEquals("no scale under Reduce Motion", 1f, FirstRunMotion.moonStartScale(reduceMotion = true))
        assertTrue(FirstRunMotion.moonStartScale(reduceMotion = false) < 1f)
    }

    @Test fun aProbeThatConnectsSucceedsOnce() {
        assertEquals(Haptic.SUCCESS, FirstRunMotion.probeHaptic(ConnState.Testing, ConnState.Connected))
        assertNull("no second success", FirstRunMotion.probeHaptic(ConnState.Connected, ConnState.Connected))
        assertNull("only an answer to a question asked", FirstRunMotion.probeHaptic(ConnState.Idle, ConnState.Connected))
    }

    @Test fun aProbeThatFailsErrorsOnce() {
        assertEquals(Haptic.ERROR, FirstRunMotion.probeHaptic(ConnState.Testing, ConnState.Failed(FailureKind.NOTHING_LISTENING)))
        assertEquals(Haptic.ERROR, FirstRunMotion.probeHaptic(ConnState.Testing, ConnState.Failed(FailureKind.UNAUTHORIZED)))
        assertNull(FirstRunMotion.probeHaptic(ConnState.Failed(FailureKind.NOTHING_LISTENING), ConnState.Failed(FailureKind.NOTHING_LISTENING)))
    }

    @Test fun askingAndResettingAreSilent() {
        assertNull(FirstRunMotion.probeHaptic(ConnState.Idle, ConnState.Testing))
        assertNull(FirstRunMotion.probeHaptic(ConnState.Failed(FailureKind.OFFLINE), ConnState.Testing))
        assertNull(FirstRunMotion.probeHaptic(ConnState.Connected, ConnState.Idle))
    }

    /** The form also probes by itself while typing settles; those answers are silent, or typing would buzz. */
    @Test fun onlyAProbeTheUserAskedForIsFelt() {
        assertNull(FirstRunMotion.probeHaptic(ConnState.Testing, ConnState.Failed(FailureKind.NOTHING_LISTENING), asked = false))
        assertNull(FirstRunMotion.probeHaptic(ConnState.Testing, ConnState.Connected, asked = false))
        assertEquals(Haptic.SUCCESS, FirstRunMotion.probeHaptic(ConnState.Testing, ConnState.Connected, asked = true))
    }

    @Test fun theLandingIsOneSuccess() {
        val gemma = LocalModelCatalog.all[0]
        val arriving = FirstRunCard.Arriving(gemma, 0.99)
        assertTrue(FirstRunMotion.landed(arriving, null, installed = true))
        assertFalse("nothing was arriving", FirstRunMotion.landed(null, null, installed = true))
        assertFalse("cancelled, not landed", FirstRunMotion.landed(arriving, null, installed = false))
        assertFalse(FirstRunMotion.landed(arriving, arriving, installed = false))
    }

    @Test fun theHeldBadgeMorphsFromClockToCheck() {
        assertEquals(FirstRunMotion.HeldBadge.CLOCK, FirstRunMotion.heldBadge(sending = false))
        assertEquals(FirstRunMotion.HeldBadge.CHECK, FirstRunMotion.heldBadge(sending = true))
    }

    @Test fun eachResultIsOneSentence() {
        val all = listOf(
            FirstRunMotion.announceConnected("192.168.1.20:11434", LocalServerKind.OLLAMA),
            FirstRunMotion.announceNothingAnswered("192.168.1.20:11434"),
            FirstRunMotion.announceLanded("gemma 4 e2b"),
        )
        assertEquals(listOf("connected to ollama at 192.168.1.20:11434.", "no reply from 192.168.1.20:11434. a checklist follows.", "gemma 4 e2b is ready."), all)
        all.forEach { assertTrue(it.endsWith(".")) }
        assertEquals("connected to lm studio at h:1.", FirstRunMotion.announceConnected("h:1", LocalServerKind.LM_STUDIO))
        assertEquals("connected to h:1.", FirstRunMotion.announceConnected("h:1", LocalServerKind.UNKNOWN))
    }
}
