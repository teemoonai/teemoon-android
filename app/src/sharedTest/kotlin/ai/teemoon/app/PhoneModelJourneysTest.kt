package ai.teemoon.app

import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.LocalModelDownloader
import ai.teemoon.providers.Provider
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneModelJourneysTest : Journey() {
    /** G5: delete a phone model's weights (asked first) → the row goes back to get and offers the download again. */
    @Test fun deletingAModelsWeightsOffersTheDownloadAgain() {
        val app = (ctx.applicationContext as TeemoonApplication)
        launch(*local())
        val m = app.state!!.localCatalog.firstOrNull { app.state!!.localStorage.isInstalled(it) }
        org.junit.Assume.assumeTrue("no installed phone model on this device", m != null)
        // The REAL file is set aside and a stand-in takes its place: the app deletes what it believes is the model, and
        // the 2.4 GB the other journeys need comes back after (a rename on the same disk, not a copy).
        val file = app.state!!.localStorage.file(m!!); val aside = File(ctx.filesDir, "uitest-weights-aside.litertlm")
        assertTrue("could not set the weights aside", file.renameTo(aside)); file.writeText("stand-in")
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.state!!.startAndSelect(m) }   // equipped as a place
            tapTag("chat.whereChip"); tap("phone")
            val rows = countOf(m.displayName.lowercase())
            compose.onAllNodes(hasText(m.displayName.lowercase(), substring = true))[rows - 1].performTouchInput { longClick() }; settle(600)
            tapLast("delete")
            waitUntil(5_000) { exists("delete ${m.displayName}?") }
            tapLast("delete")
            waitUntil(10_000) { !app.state!!.localStorage.isInstalled(m) }
            waitUntil(10_000) { compose.onAllNodes(hasContentDescription("download")).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            file.parentFile?.mkdirs(); file.delete(); aside.renameTo(file)
        }
        assertTrue("the weights were not put back", app.state!!.localStorage.isInstalled(m))
    }
    /**
     * G3 (docs/JOURNEYS.md; iOS DownloadLifecycleUITests.testMobileDataPromptAndWaitingForWifi). On mobile data a phone
     * download ASKS; "wait for wi-fi" parks it — the row says so and no byte is fetched — and wi-fi coming back starts
     * it. Until 2026-09-24 the question was resolved and never drawn, so a download tapped on mobile data never
     * started, and the answer was dropped anyway. Gemma 4 E4B, never E2B: a phone that has E2B keeps it untouched.
     */
    /** G4 (testIntegrityFailureIsShownOnTheRow): a download whose bytes fail the pinned checksum is discarded, the row says so, and retry starts over. */
    @Test fun aDownloadThatFailsItsChecksumSaysSoAndRetryStartsOver() {
        server.close(); server = FakeSseServer(modelBytes = 4096)
        val app = (ctx.applicationContext as TeemoonApplication)
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model",
            UiTestSeeding.EXTRA_MODEL_HOST to server.rootUrl, UiTestSeeding.EXTRA_MOBILE_DATA to false)
        val e4b = LocalModelCatalog.all.first { it.displayName == "Gemma 4 E4B" }
        try {
            tapTag("chat.whereChip"); tap("phone")
            tap(e4b.displayName.lowercase())   // starting a download closes the sheet, as on iOS
            waitUntil(30_000) { server.modelRequests.get() >= 1 && app.state!!.localDownloads.jobs.value[e4b.id] == null }
            settle(1_000)
            if (!exists("phone")) tapTag("chat.whereChip")
            tap("phone")
            waitUntil(10_000) { exists("integrity check") }
            assertFalse("a file that failed its checksum was kept", app.state!!.localStorage.isInstalled(e4b))
            val before = server.modelRequests.get()
            // the place is under "ready now" with the failure as its caption; a tap on it downloads again (the chip under
            // the sheet names the same model, so the row is the LAST match)
            tapLast(e4b.displayName.lowercase())
            waitUntil(20_000) { server.modelRequests.get() > before }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.state?.network?.uiTestOverrideMobileData(null); app.state?.deleteWeights(e4b) }
            LocalModelDownloader.hostOverride = null
        }
    }
    /** G1: download a phone model from where — it finishes (the fake host's bytes, their checksum pinned for the run), and is the chat's model. */
    @Test fun aPhoneModelDownloadFinishesAndIsSelected() {
        val bytes = 64 * 1024
        server.close(); server = FakeSseServer(modelBytes = bytes)
        val app = (ctx.applicationContext as TeemoonApplication)
        val e4b = LocalModelCatalog.all.first { it.displayName == "Gemma 4 E4B" }
        val sha = MessageDigest.getInstance("SHA-256").digest(ByteArray(bytes) { 7 }).joinToString("") { "%02x".format(it) }
        LocalModelDownloader.shaOverride = mapOf(e4b.id to sha)
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model",
            UiTestSeeding.EXTRA_MODEL_HOST to server.rootUrl, UiTestSeeding.EXTRA_MOBILE_DATA to false)
        try {
            val asked = DownloadService.startRequests
            tapTag("chat.whereChip"); tap("phone")
            tap(e4b.displayName.lowercase())
            waitUntil(30_000) { app.state!!.localStorage.isInstalled(e4b) }
            assertTrue("nothing asked Android to keep the download going", DownloadService.startRequests > asked)
            waitUntil(10_000) { app.state!!.providers.value.any { it.localModelID == e4b.id && it.id == app.state!!.selectedId.value } }
            waitUntil(10_000) { exists("gemma 4 e4b") }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.state?.network?.uiTestOverrideMobileData(null); app.state?.deleteWeights(e4b) }
            LocalModelDownloader.hostOverride = null
            LocalModelDownloader.shaOverride = emptyMap()
        }
    }
    /** G2 (part): a download keeps going while the app is in the background (a foreground service holds it), and is still going on return. */
    @Test fun aDownloadKeepsGoingWhileTheAppIsAway() {
        assumeEmulator("home sends the app to the background")
        onlyOnADevice("a home press")
        val app = (ctx.applicationContext as TeemoonApplication)
        val e4b = LocalModelCatalog.all.first { it.displayName == "Gemma 4 E4B" }
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model",
            UiTestSeeding.EXTRA_MODEL_HOST to server.rootUrl, UiTestSeeding.EXTRA_MOBILE_DATA to false)
        try {
            tapTag("chat.whereChip"); tap("phone")
            tap(e4b.displayName.lowercase())
            waitUntil(20_000) { (app.state!!.localDownloads.jobs.value[e4b.id]?.fraction ?: 0.0) > 0.0 }
            val before = app.state!!.localDownloads.jobs.value[e4b.id]!!.fraction
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            settle(8_000)
            val away = app.state!!.localDownloads.jobs.value[e4b.id]?.fraction ?: 0.0
            assertTrue("the download stopped while the app was away ($before → $away)", away > before)
            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            waitUntil(10_000) { tagExists("chat.composer") }
            assertTrue("the download did not survive the trip", app.state!!.localDownloads.jobs.value[e4b.id] != null)
            assertEquals("the trip restarted the download", 1, server.modelRequests.get())
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.state?.localDownloads?.cancel(e4b.id); app.state?.network?.uiTestOverrideMobileData(null); app.state?.deleteWeights(e4b) }
            LocalModelDownloader.hostOverride = null
        }
    }
    /**
     * G1: with another phone model already a place, downloading a second one selects IT while it arrives — the chip
     * names it with its progress — and the first keeps its place. Every phone model shares the endpoint "on-device";
     * the store folded on it, overwrote the first and selected an id no list held: "choose where" (Pixel, 2026-10-05).
     */
    @Test fun aSecondPhoneModelDownloadIsSelectedAndTheFirstKeepsItsPlace() {
        val app = (ctx.applicationContext as TeemoonApplication)
        val e2b = LocalModelCatalog.all.first { it.displayName == "Gemma 4 E2B" }
        val e4b = LocalModelCatalog.all.first { it.displayName == "Gemma 4 E4B" }
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model",
            UiTestSeeding.EXTRA_MODEL_HOST to server.rootUrl, UiTestSeeding.EXTRA_MOBILE_DATA to false)
        var first: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { first = app.state!!.providerStore.addProvider(Provider.local(e2b)) }
        try {
            // the filter by its whole label: near.ai's row says "checked on your phone"
            tapTag("chat.whereChip"); waitUntil(10_000) { compose.onAllNodes(hasText("phone")).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(hasText("phone"))[0].performClick(); compose.waitForIdle(); settle(600)
            tap(e4b.displayName.lowercase())
            waitUntil(20_000) { (app.state!!.localDownloads.jobs.value[e4b.id]?.fraction ?: 0.0) > 0.0 }
            val providers = app.state!!.providers.value
            assertTrue("the first phone model lost its place: ${providers.map { it.name }}", providers.any { it.id == first && it.localModelID == e2b.id })
            assertTrue("the arriving model is not the selected place", providers.any { it.id == app.state!!.selectedId.value && it.localModelID == e4b.id })
            waitUntil(10_000) { exists("gemma 4 e4b") }
            assertFalse("the chip says choose where while the model arrives", exists("choose where"))
        } finally {
            // the E2B PLACE this test added goes, never its weights: the dev app's real bundle is what the goldens and
            // the weight journeys run on (deleting it here broke six of them on the next run, 2026-10-05)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.state?.localDownloads?.cancel(e4b.id); app.state?.network?.uiTestOverrideMobileData(null); app.state?.deleteWeights(e4b); first?.let { app.state?.remove(it) } }
            LocalModelDownloader.hostOverride = null
        }
    }
    @Test fun onMobileDataADownloadAsksAndWaitingForWifiParksIt() {
        val app = (ctx.applicationContext as TeemoonApplication)
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model",
            UiTestSeeding.EXTRA_MODEL_HOST to server.rootUrl, UiTestSeeding.EXTRA_MOBILE_DATA to true)
        val e4b = LocalModelCatalog.all.first { it.displayName == "Gemma 4 E4B" }
        try {
            tapTag("chat.whereChip"); tap("phone")
            tap(e4b.displayName.lowercase())
            waitUntil(10_000) { exists("download over mobile data?") }
            tap("wait for wi-fi")
            waitUntil(10_000) { app.state!!.localDownloads.jobs.value[e4b.id]?.parked == true }
            settle(1_500)
            assertEquals("no bytes on mobile data", 0, server.modelRequests.get())
            tapTag("chat.whereChip")
            waitUntil(10_000) { exists("waiting for wi-fi") }
            // Wi-fi back: the parked job starts fetching.
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.state!!.network.uiTestOverrideMobileData(false) }
            waitUntil(20_000) { server.modelRequests.get() >= 1 }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                app.state?.network?.uiTestOverrideMobileData(null)
                app.state?.deleteWeights(e4b)
            }
            LocalModelDownloader.hostOverride = null
        }
    }
}
