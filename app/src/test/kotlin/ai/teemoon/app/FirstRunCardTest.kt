// ports: teemoonTests/FirstRunCardTests.swift @ iOS port pending (1.3)
//
//  picks 1a and 4a: the empty chat says "nothing is set up yet" with phone / computer / cloud rows and their facts,
// and while gemma downloads it shows the download with figures (no "time left": nothing measures a rate). The phone
// row's one tap downloads on wi-fi only; on mobile data or with data saver on the card asks inline with the shipped
// gate's sentence. Under the model's RAM floor the shipped policy holds: no guided start, the get row's caption in the
// warning colour. Sizes are Android's own catalogue's (the design drew 2.9 gb for a Tensor phone's bundle).
package ai.teemoon.app

import ai.teemoon.providers.CellularDownloadGate
import ai.teemoon.providers.DownloadNetwork
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.WhereGetPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstRunCardTest {
    private val catalog = LocalModelCatalog.forDevice("Tensor G5")
    private val e2b = catalog[0]
    private fun gib(g: Double) = (g * 1_073_741_824).toLong()
    private val size = e2b.sizeLabel.lowercase()

    private fun state(hasSetups: Boolean = false, loadFailed: Boolean = false, arriving: FirstRunCard.Arriving? = null,
                      ram: Double = 11.5, installed: Boolean = false) =
        FirstRunCard.state(hasSetups, loadFailed, arriving, catalog, gib(ram), enabled = true) { installed }

    /** 1.2.2 (the maintainer's call, 2026-12-22): the 1.2.1 first open. The redesign ships off, and off nothing of it can be reached. */
    @Test fun theRedesignIsOffAndThenNoCardIsEverShown() {
        assertFalse(FirstRunRedesign.ON)
        fun off(hasSetups: Boolean, arriving: FirstRunCard.Arriving?) = FirstRunCard.state(hasSetups, false, arriving, catalog, gib(11.5), enabled = FirstRunRedesign.ON) { false }
        assertEquals("first open: the moon and \"choose where\"", FirstRunCard.State.Hidden, off(false, null))
        assertEquals("downloading: no card in the chat", FirstRunCard.State.Hidden, off(true, FirstRunCard.Arriving(e2b, 0.37)))
        assertEquals("a stopped download: the same", FirstRunCard.State.Hidden, off(true, FirstRunCard.Arriving(e2b, null)))
    }

    private fun setUp(s: FirstRunCard.State) = (s as FirstRunCard.State.SetUp).phone
    private fun downloading(s: FirstRunCard.State) = (s as FirstRunCard.State.Downloading).download

    @Test fun noSetupsShowsTheThreeRowsWithTheirFacts() {
        val phone = setUp(state())
        assertEquals(e2b, phone.model)
        assertFalse(phone.alreadyHere)
        assertFalse(phone.mayNotFit)
        assertEquals(listOf("free", "$size download", "the model runs on this phone, even offline"), phone.facts)
        assertFalse(phone.captionWarns)
        assertEquals("nothing is set up yet", FirstRunCopy.TITLE)
        assertEquals(listOf("needs Ollama, LM Studio, or llama.cpp", "teemoon sends messages only to that computer"), FirstRunCopy.COMPUTER_FACTS)
        assertEquals(listOf("needs a provider account and API key", 
            "the provider bills you and can read your messages, except with near.ai's secure models, which are end-to-end encrypted"), FirstRunCopy.CLOUD_FACTS)
    }

    /** End-to-end encrypted is said of near.ai only. */
    @Test fun onlyNearAIIsCalledEndToEndEncrypted() {
        val all = listOf(FirstRunCopy.TITLE, FirstRunCopy.BODY) + FirstRunCopy.COMPUTER_FACTS + FirstRunCopy.CLOUD_FACTS + FirstRunCard.Phone.facts("2.4 gb")
        for (line in all.filter { it.contains("end-to-end") }) assertTrue(line, line.contains("near.ai's secure models, which are end-to-end encrypted"))
    }

    @Test fun belowTheFloorTheRowKeepsTheShippedWarning() {
        assertEquals("the shipped policy drops the guided start", null, WhereGetPolicy.recommendedPhoneModel(catalog, gib(3.7)))
        val phone = setUp(state(ram = 3.7))
        assertTrue(phone.mayNotFit)
        assertEquals("${e2b.blurb.lowercase()} · may not fit in memory on this device", phone.caption)
        assertTrue(phone.captionWarns)
    }

    @Test fun weightsAlreadyOnThePhoneAreOfferedNotFetched() {
        val phone = setUp(state(installed = true))
        assertTrue(phone.alreadyHere)
        assertEquals(FirstRunCard.Tap.Use, FirstRunCard.tap(phone, pathIsExpensive = true, pathIsConstrained = true))
        assertEquals("use gemma 4 e2b — it's already on this phone", FirstRunCopy.use("gemma 4 e2b"))
    }

    @Test fun aSetupOrADecodeFailureShowsNoCard() {
        assertEquals(FirstRunCard.State.Hidden, state(hasSetups = true))
        assertEquals("a config that can't be read is not 'nothing is set up'", FirstRunCard.State.Hidden, state(loadFailed = true))
    }

    /** The setup card wins an empty chat with nothing set up; F2's key panel is for a cloud setup chosen without a key. */
    @Test fun theSetupCardWinsOverTheKeyPanelInAnEmptyChat() {
        assertFalse(FirstRunCard.keyPanelShows(state(), inThread = false))
        assertTrue(FirstRunCard.keyPanelShows(state(hasSetups = true), inThread = false))
        assertTrue("in a thread the card is not drawn", FirstRunCard.keyPanelShows(state(), inThread = true))
    }

    @Test fun whileGemmaDownloadsTheCardShowsFiguresAndNoTimeLeft() {
        val d = downloading(state(hasSetups = true, arriving = FirstRunCard.Arriving(e2b, 0.37)))
        assertEquals("no engine suffix", "gemma 4 e2b", d.name)
        val done = String.format(java.util.Locale.US, "%.1f", e2b.sizeMB * 0.37 / 1024)
        assertEquals("37% · $done of $size", d.figures)
        assertFalse(d.figures.contains("left") || d.figures.contains("min"))
        assertEquals("downloading gemma 4 e2b", FirstRunCopy.downloadingTitle("gemma 4 e2b"))
        assertEquals("gemma 4 e2b is still downloading. send now and teemoon sends your message once the download finishes.", FirstRunCopy.queueLine("gemma 4 e2b"))
    }

    @Test fun theFiguresAreIosForTheSameFile() {
        // iOS's FirstRunCardTests: gemma 4 e2b, 2468 MB, at 37% reads "37% · 0.9 of 2.4 gb".
        val general = LocalModelCatalog.all[0]
        if (general.sizeMB == 2468) assertEquals("37% · 0.9 of 2.4 gb", FirstRunCard.Download(general, 0.37, null).figures)
    }

    @Test fun aParkedDownloadSaysWaitingForWiFi() {
        val d = downloading(state(hasSetups = true, arriving = FirstRunCard.Arriving(e2b, 0.37, "waiting for wi-fi")))
        assertTrue(d.figures.startsWith("waiting for wi-fi · "))
    }

    @Test fun aStoppedDownloadOffersRestart() {
        val d = downloading(state(hasSetups = true, arriving = FirstRunCard.Arriving(e2b, null)))
        assertTrue(d.stopped)
        assertEquals("restart download", FirstRunCopy.RESTART)
    }

    @Test fun oneTapDownloadsOnWiFiOnly() {
        val phone = setUp(state())
        assertEquals(FirstRunCard.Tap.Start(DownloadNetwork.WIFI_ONLY), FirstRunCard.tap(phone, pathIsExpensive = false, pathIsConstrained = false))
        assertEquals(FirstRunCard.Tap.Ask(CellularDownloadGate.Reason.MOBILE_DATA), FirstRunCard.tap(phone, pathIsExpensive = true, pathIsConstrained = false))
        assertEquals(FirstRunCard.Tap.Ask(CellularDownloadGate.Reason.LOW_DATA_MODE), FirstRunCard.tap(phone, pathIsExpensive = false, pathIsConstrained = true))
    }

    /** The inline question reuses the shipped gate's sentence and "wait for wi-fi". */
    @Test fun onMobileDataTheCardAsksInline() {
        val ask = FirstRunCard.inlineAsk(CellularDownloadGate.Reason.MOBILE_DATA, e2b)
        assertEquals(CellularDownloadGate.message(CellularDownloadGate.Reason.MOBILE_DATA, e2b), ask.message)
        assertEquals("download on mobile data ($size)", ask.downloadLabel)
        assertEquals("wait for wi-fi", ask.waitLabel)
        assertEquals(CellularDownloadChoice.WAIT_FOR_WIFI.label, ask.waitLabel)
        assertEquals(DownloadNetwork.ANY, ask.downloadNetwork)
        assertEquals(DownloadNetwork.WIFI_ONLY, ask.waitNetwork)
        val lowData = FirstRunCard.inlineAsk(CellularDownloadGate.Reason.LOW_DATA_MODE, e2b)
        assertEquals(CellularDownloadGate.message(CellularDownloadGate.Reason.LOW_DATA_MODE, e2b), lowData.message)
        assertEquals("not 'mobile data' on a constrained wi-fi", CellularDownloadChoice.DOWNLOAD_NOW.label, lowData.downloadLabel)
    }
}
