// The 1.1.2 re-cut restores the expert rung 1.1.1 shipped (the maintainer 2026-11-28 in pm: "Also i didnt want attesrstion expert to
// chabge"; private notes). Red first on line/112 (2A): near.ai's checks, who can read your message,
// details collapsed, a copy-script button. Kept from 1.1.2, by decision: (a) the incidents card (the maintainer "Yes to all three",
// 2026-11-25, private notes; "trust card + expert row stay", 2026-11-27, incident-exposure-filter.md:43).
// Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustRung
import ai.teemoon.app.TrustScreen
import ai.teemoon.app.TrustSnapshot
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.confidential.IncidentNoticeCopy
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ExpertRestoreTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val f = TrustUi112Fixtures

    @Before fun offline() {
        ai.teemoon.providers.NearAIModelCatalog.resetTierCache()
        ai.teemoon.providers.NearAIModelCatalog.endpointDirectory = ai.teemoon.providers.EndpointDirectory(fetch = { null })
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf((ai.teemoon.confidential.AttestationRecord.preview.model ?: ai.teemoon.providers.Provider.nearAI.model) to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun reset() { ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    private fun expert(s: TrustSnapshot, onShowExposed: (() -> Unit)? = null) = rule.setContent {
        TeemoonTheme(dark = true) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT, onShowExposed = onShowExposed) }
    }

    /** The top of each section's title in the scrolled column (positionInRoot: boundsInRoot clips off-screen nodes to 0). */
    private fun top(text: String): Float = rule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test fun theSectionsReadIn111sOrder() {
        val s = f.snapshot(incidents = false)
        expert(s)
        val order = listOf("how your words reach ${s.modelName}, sealed to its enclave key", "known code", "genuine hardware",
            "model node's tls key", "disclosed limits", "what you still trust", "re-check the live service yourself")
        val tops = order.map(::top)
        assertEquals("1.1.1's order: $order", tops.sorted(), tops)
    }

    @Test fun no2A() {
        expert(f.snapshot(incidents = false))
        for (gone in listOf("near.ai's checks", "who can read your message", "details", "copy the verification script", "limits teemoon discloses"))
            assertEquals("\"$gone\" is 2A's", 0, rule.onAllNodesWithText(gone, substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        for (tag in listOf("expert.checks", "expert.readers", "expert.details", "expert.copyScript"))
            assertEquals("$tag is 2A's", 0, rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size)
    }

    /** 1.1.1 shows the script inline under "re-check the live service yourself", not behind a button. */
    @Test fun theScriptIsInline() {
        expert(f.snapshot(incidents = false))
        rule.onAllNodesWithText("teemoon_verify.py", substring = true).onFirst().performScrollTo()
    }

    /** (a): during its everyday warning, the incident is a card between the chain and known code, with both links. */
    @Test fun theIncidentDuringTheWarning() {
        var shown = 0
        val s = f.snapshot()
        expert(s) { shown++ }
        rule.onNodeWithTag("expert.incidents").performScrollTo()
        rule.onNodeWithText(IncidentNoticeCopy.title(s.incidents.single())).performScrollTo()
        val card = rule.onNodeWithTag("expert.incidents").fetchSemanticsNode().positionInRoot.y
        assertTrue("after the chain", card > top("how your words reach ${s.modelName}, sealed to its enclave key"))
        assertTrue("before known code", card < top("known code"))
        rule.onNodeWithTag("incident.showExposed").performScrollTo().performClick()
        assertEquals(1, shown)
    }

    /** (a): after window.to + 30 days the incident is expert-only, and still here. */
    @Test fun theIncidentAfterTheWarningIsExpertOnly() {
        val s = f.snapshot(now = TrustUi112Fixtures.AFTER)
        assertEquals(null, s.everydayIncident)
        expert(s)
        rule.onNodeWithTag("incident." + TrustUi112Fixtures.PAGE).performScrollTo()
    }

    @Test fun noIncidentNoCard() {
        expert(f.snapshot(incidents = false))
        assertEquals(0, rule.onAllNodesWithTag("expert.incidents").fetchSemanticsNodes().size)
    }
}
