// The jump character hides while any trust surface is up (the trust sheet, the incident sheet) and comes back when the last
// one closes, and only then (backlog #12; iOS teemoonTests/TrustPresenceTests.swift, fix/121-trust-presence 9062c404, tests
// cd1fc57). On iOS the count was a bare counter bumped by onAppear/onDisappear, which SwiftUI does not pair one to one (a
// nested sheet closing re-fires the presenter's onAppear; a swipe-down can deliver onDisappear twice), so the count stranded
// high (character hidden on a bare chat) or dropped early (character drawn over a trust screen still up). iOS moved to tokens.
//
// Android registers a trust surface with TrustSurface(): a DisposableEffect, which Compose pairs exactly (one onDispose per
// effect start, none without one; a recomposition that keeps the call site runs neither). Each test below is the iOS
// sequence, written as the Compose events that would produce it. They pass on the counter: Android has no double fire.
// Robolectric (Compose on the JVM): in the motion package, so it runs in testDebugMotionCheck.
package ai.teemoon.app.motion

import ai.teemoon.app.LocalTrustPresence
import ai.teemoon.app.TrustPresence
import ai.teemoon.app.TrustSurface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class TrustPresenceTest {
    @get:Rule val rule = createComposeRule()

    private val presence = TrustPresence()
    private var ladderUp by mutableStateOf(false)
    private var incidentUp by mutableStateOf(false)
    /** Bumped to recompose both surfaces in place (iOS: an onAppear re-fired with no disappear between). */
    private var tick by mutableIntStateOf(0)

    private fun host() = rule.setContent {
        CompositionLocalProvider(LocalTrustPresence provides presence) {
            tick.let { if (ladderUp) key("ladder", it % 1) { TrustSurface() } }
            tick.let { if (incidentUp) key("incident", it % 1) { TrustSurface() } }
        }
    }

    private fun count(): Int { rule.waitForIdle(); return presence.count }

    /** The ladder recomposed while up (iOS: a nested picker closing re-fired its onAppear). One ladder, one hold. */
    @Test fun aLadderRecomposingWhileUpDoesNotStrandTheCharacter() {
        host()
        ladderUp = true
        assertEquals(1, count())
        tick++; tick++
        assertEquals("one ladder up counts once", 1, count())
        ladderUp = false
        assertEquals("the ladder closed and the character stayed hidden", 0, count())
    }

    /** The incident sheet over the ladder: each holds until it closes itself, whatever order they go in. */
    @Test fun nestedSurfacesHoldUntilTheLastCloses() {
        host()
        ladderUp = true; incidentUp = true
        assertEquals(2, count())
        ladderUp = false
        assertEquals("the incident sheet is still up", 1, count())
        incidentUp = false
        assertEquals(0, count())
    }

    /** The ladder leaves while the incident sheet is up, and the tree recomposes after (iOS: a second onDisappear). */
    @Test fun aClosedLadderRecomposingAgainKeepsTheOtherSurfaceUp() {
        host()
        ladderUp = true; incidentUp = true
        count()
        ladderUp = false
        count()
        tick++
        assertEquals("the character came back over the incident sheet", 1, count())
        incidentUp = false
        assertEquals(0, count())
    }

    /** A swipe-down let go: the ladder leaves and comes back in the same frame, then the real close releases it. */
    @Test fun aLadderLeavingAndReturningReholdsAndTheRealCloseReleases() {
        host()
        ladderUp = true
        count()
        rule.runOnIdle { ladderUp = false; ladderUp = true }
        assertEquals(1, count())
        ladderUp = false; count()
        ladderUp = true
        assertEquals(1, count())
        ladderUp = false
        assertEquals(0, count())
    }

    /** A surface's effect restarted on a new key disposes once and starts once (iOS: one token dismissed twice). */
    @Test fun aRestartedSurfaceReleasesItsOwnHoldOnce() {
        var gen by mutableIntStateOf(0)
        rule.setContent {
            CompositionLocalProvider(LocalTrustPresence provides presence) {
                key(gen) { TrustSurface() }
                if (incidentUp) TrustSurface()
            }
        }
        incidentUp = true
        assertEquals(2, count())
        gen++; gen++
        assertEquals("a restart took the incident sheet's hold", 2, count())
        incidentUp = false
        assertEquals(1, count())
    }

    /** A surface never shown releases nothing (iOS: an onDisappear with no onAppear, or a nil token). */
    @Test fun aSurfaceNeverShownReleasesNothing() {
        host()
        incidentUp = true
        assertEquals(1, count())
        ladderUp = false; tick++
        assertEquals("a surface never up took another surface's hold", 1, count())
        incidentUp = false
        assertEquals(0, count())
    }
}
