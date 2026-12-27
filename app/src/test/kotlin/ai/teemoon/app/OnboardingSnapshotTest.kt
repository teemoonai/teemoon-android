// android-only: Paparazzi renders of 's larger first-run redesign (off since 1.2.2: FirstRunRedesign), the fix-it card and the stars (iOS records SwiftUI previews of the same moments, iOS port pending (1.3)).
// Each is a resting state; the motion is OnboardingMotionTest's. Copies of the PNGs live in docs/flows/65-onboarding-android/.
package ai.teemoon.app

import ai.teemoon.providers.CellularDownloadGate
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KeyFixModel
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.ModelStars
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

abstract class OnboardingLooks(private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 360, screenHeight = 800, density = com.android.resources.Density.MEDIUM), light, null),
        theme = paparazziTheme(light))

    @org.junit.Before fun offline() { ai.teemoon.providers.NearAIModelCatalog.resetTierCache(); ai.teemoon.providers.NearAIModelCatalog.endpointDirectory = ai.teemoon.providers.EndpointDirectory(fetch = { null }) }

    private val e2b = LocalModelCatalog.forDevice("Tensor G5")[0]
    private val offline = EndpointProbe.Catalog(
        checkWireKey = { _, _ -> 400 to ByteArray(0) },
        detectKind = { LocalServerKind.UNKNOWN }, listOllama = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
        listLMStudio = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
        liveCatalog = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
        loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.OTHER_FAILURE })

    private fun shot(content: @Composable () -> Unit) = paparazzi.snapshot {
        TeemoonTheme(dark = !light) { androidx.compose.runtime.CompositionLocalProvider(LocalOnboardingStill provides true, LocalMoonDate provides java.time.LocalDate.of(2026, 12, 18)) { Surface { content() } } } }
    private fun centred(content: @Composable () -> Unit) = shot {
        Box(Modifier.fillMaxSize().background(TeemoonColors.background), contentAlignment = Alignment.Center) { content() }
    }
    private fun bottom(content: @Composable () -> Unit) = shot {
        Box(Modifier.fillMaxSize().background(TeemoonColors.background).padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }

    // 1a / 4a — the empty chat's card
    @Test fun firstRun1aSetUp() = centred { FirstRunCardView(FirstRunCard.State.SetUp(FirstRunCard.Phone(e2b, alreadyHere = false, mayNotFit = false)), FirstRunActions()) }
    @Test fun firstRun1aBelowTheRamFloor() = centred { FirstRunCardView(FirstRunCard.State.SetUp(FirstRunCard.Phone(e2b, alreadyHere = false, mayNotFit = true)), FirstRunActions()) }
    @Test fun firstRun1aMobileDataAsk() = centred {
        FirstRunCardView(FirstRunCard.State.SetUp(FirstRunCard.Phone(e2b, false, false)), FirstRunActions(), ask = FirstRunCard.inlineAsk(CellularDownloadGate.Reason.MOBILE_DATA, e2b))
    }
    @Test fun firstRun1aAlreadyOnThePhone() = centred { FirstRunCardView(FirstRunCard.State.SetUp(FirstRunCard.Phone(e2b, alreadyHere = true, mayNotFit = false)), FirstRunActions()) }
    @Test fun firstRun4aDownloading37() = centred { FirstRunCardView(FirstRunCard.State.Downloading(FirstRunCard.Download(e2b, 0.37, null)), FirstRunActions()) }
    @Test fun firstRun4aWaitingForWiFi() = centred { FirstRunCardView(FirstRunCard.State.Downloading(FirstRunCard.Download(e2b, 0.37, "waiting for wi-fi")), FirstRunActions()) }
    @Test fun firstRun4aDownloadStopped() = centred { FirstRunCardView(FirstRunCard.State.Downloading(FirstRunCard.Download(e2b, null, null)), FirstRunActions()) }

    // 4a — the held line above the composer
    @Test fun heldLineWaitingAndSending() = bottom {
        HeldSendLine("sends when gemma is ready · 37%", sending = false)
        HeldSendLine("gemma is ready — sending", sending = true)
    }

    // F1 / F2 — the fix-it card
    private val store = object : KeyFixModel.Store {
        override fun setCredential(apiKey: String, providerID: String) {}
        override val currentProviderID: String? = null
        override fun activeKeyChanged() {}
        override fun stands(provider: Provider) = true
    }
    @Test fun keyFixF2Missing() = bottom { KeyFixCard(KeyFixModel(KeyFixModel.Kind.MISSING, Provider.fireworks, offline), store, false, {}, {}, {}, {}) }
    @Test fun keyFixF1Rejected() = bottom { KeyFixCard(KeyFixModel(KeyFixModel.Kind.REJECTED, Provider.openRouter, offline), store, false, {}, {}, {}, {}) }

    // The provider list, the keys pages, the key form and the computer form are 1.2.2's: FirstRunScreensSnapshotTest.

    // E2 — the browser's star
    @Test fun browserStars() = shot {
        var p = Provider.fireworks.copy(id = "fw", model = "glm-5", equippedModels = listOf("glm-5", "kimi-k3"))
        val models = listOf("glm-5", "kimi-k3", "qwen3-235b", "deepseek-v4").map { KnownModel(it, it, "fireworks", "$0.50 / $2.00") }
        val door = ModelBrowserDoor(models = models, stars = ModelStars.hooks("fw", { listOf(p) }, { p = it }))
        ModelBrowserScreen(door, onSelect = {}, onCancel = {}, selectedModel = "glm-5")
    }
}

class OnboardingSnapshotTest : OnboardingLooks(light = false)
class OnboardingLightSnapshotTest : OnboardingLooks(light = true)
