// ports: teemoon/Views/Chat/TrustUi112Views.swift + TrustLadderView.swift (iOS v1.2.1; the view side: the X's place and what a tap does; backlog #60).
// Robolectric, in the motion package, so it runs in testDebugMotionCheck's JVM, never beside Paparazzi.
package ai.teemoon.app.motion

import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.IncidentCard
import ai.teemoon.app.IncidentCardDismissal
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustRung
import ai.teemoon.app.TrustScreen
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.IncidentNoticeCopy
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)   // real text measurement: the 200% title must actually wrap
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class IncidentCardXTest {
    @get:Rule val rule = createComposeRule()
    private val f = TrustUi112Fixtures

    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    /** The trust sheet as MainActivity hosts it: the card from the dismissal rule, the X storing the dismissal. */
    @Test fun tappingTheXHidesTheCardAndKeepsTheExpertRow() {
        val snap = f.snapshot()
        val d = IncidentCardDismissal(InMemoryPrefs())
        rule.setContent {
            val rev by d.revision.collectAsState()
            TeemoonTheme { TrustScreen(snap, onBack = {}, onReverify = {}, incidentCard = remember(rev) { IncidentCardDismissal.card(snap.incidents, d::isDismissed) },
                onDismissIncidentCard = d::dismiss) }
        }
        rule.onNodeWithTag("trust.incidentCard").assertIsDisplayed()
        rule.onNodeWithContentDescription(IncidentNoticeCopy.DISMISS).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("trust.incidentCard").assertDoesNotExist()
        assertTrue(d.isDismissed(snap.everydayIncident!!))
    }

    @Test fun theExpertIncidentsListIgnoresTheDismissal() {
        val snap = f.snapshot()
        val d = IncidentCardDismissal(InMemoryPrefs()).also { it.dismiss(snap.everydayIncident!!) }
        rule.setContent { TeemoonTheme { TrustScreen(snap, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT,
            incidentCard = IncidentCardDismissal.card(snap.incidents, d::isDismissed), onDismissIncidentCard = d::dismiss) } }
        rule.onNodeWithTag("expert.incidents").assertExists()
        rule.onNodeWithTag("incident." + TrustUi112Fixtures.PAGE).assertExists()
    }

    /** At 200% the title wraps; its box ends where the X's 44 target begins, never under it. The target sits in the card's corner. */
    @Test fun atTheLargestTextTheWrappedTitleClearsTheX() {
        val n = f.snapshot(open = true).everydayIncident!!
        rule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                TeemoonTheme { Box(Modifier.width(411.dp).padding(20.dp)) { IncidentCard(n, onDismiss = {}) } }
            }
        }
        val card = rule.onNodeWithTag("trust.incidentCard").getBoundsInRoot()
        val x = rule.onNodeWithTag("trust.incidentCard.dismiss").getBoundsInRoot()
        val title = rule.onNodeWithTag("trust.incidentCard.title", useUnmergedTree = true).getBoundsInRoot()
        assertEquals(44f, (x.right - x.left).value, 0.5f); assertEquals(44f, (x.bottom - x.top).value, 0.5f)
        assertEquals("the target's box is in the card's corner", card.right.value, x.right.value, 0.5f)
        assertEquals(card.top.value, x.top.value, 0.5f)
        assertTrue("the title wraps at 200% (${title.bottom - title.top})", (title.bottom - title.top).value > 40f)
        assertTrue("the title (right ${title.right}) stays clear of the X (left ${x.left})", title.right <= x.left + 0.5.dp)
    }
}
