// The incident's scope reaches every near.ai chat (the maintainer 2026-11-27, relayed: "it doesn't appear when model is near kimi k3").
// The 6–8 november record is scoped provider:nearai, so a plain near.ai chat (an attested-3p model such as Kimi K3, with no
// confidential endpoint) is in it as much as a sealed one. The snapshot dropped every incident for a chat with nothing to attest
// (AttestationState.NONE), so the chat's band (MainActivity reads trust.everydayIncident) and the trust sheet's card never showed.
// Robolectric (the trust sheet's card): in the motion package, so it runs in testDebugMotionCheck's JVM, never beside Paparazzi.
package ai.teemoon.app.motion

import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustScreen
import ai.teemoon.app.TrustSnapshot
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.app.trustSnapshot

import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class IncidentScopeTest {
    @get:Rule val rule = createComposeRule()
    private val f = TrustUi112Fixtures

    @Before fun setUp() {
        // offline tiers only: kimi k3 reads attested 3p from the shipped id set, the preview model own fleet
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    /** A chat on [p] with nothing attested: what a plain near.ai model (or any other provider) has. */
    private fun plain(p: Provider): TrustSnapshot {
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { f.NOW }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        return trustSnapshot(s, p, audit = f.audit())
    }

    private val kimiOnNear = Provider.nearAI.copy(model = "moonshotai/kimi-k3")

    @Test fun aSealedNearChatWarns() {
        val snap = f.snapshot()
        assertNotNull("sealed near.ai chat: the band and the card", snap.everydayIncident)
        assertEquals(f.PAGE, snap.everydayIncident!!.page)
    }

    @Test fun aPlainNearChatWarnsToo() {
        val snap = plain(kimiOnNear)
        assertEquals("kimi k3 on near.ai has nothing to attest", AttestationState.NONE, snap.state)
        assertNotNull("provider:nearai covers kimi k3: the band and the card", snap.everydayIncident)
        assertEquals(f.PAGE, snap.everydayIncident!!.page)
    }

    @Test fun anotherProviderDoesNot() {
        assertNull(plain(Provider.fireworks).everydayIncident)
        assertNull(plain(Provider.openRouter).everydayIncident)   // the same kimi k3, not on near.ai
    }

    @Test fun thePlainNearTrustSheetShowsTheCard() {
        val snap = plain(kimiOnNear)
        rule.setContent { TeemoonTheme { TrustScreen(snap, onBack = {}, onReverify = {}) } }
        rule.onNodeWithTag("trust.incidentCard").assertIsDisplayed()
    }
}
