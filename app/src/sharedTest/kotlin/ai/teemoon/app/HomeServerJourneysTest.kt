package ai.teemoon.app

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeServerJourneysTest : Journey() {
    /** The where sheet's home rows, opened fresh (the sheet refreshes the machine's state on appearance). */
    private fun openHome() { if (exists("ready now")) tap("close"); tapTag("chat.whereChip"); tap("home"); settle(800) }
    /**
     * The pull screen's download button, by tag. Not by its word: a sheet page's body precedes its pinned bar in the tree
     * (SheetHeaderScaffold, 1f849b08), so the first "download" is the shortlist's "… · 4.7 gb download" caption, and the tap
     * filled the field with that row's tag and started nothing (C8's two reds on the AVD, 2026-12-14).
     */
    private fun tapDownload() = tapTag("ollamaPull.download")
    /** The pull screen's link field, found by its prompt and typed into once it has focus. */
    private fun typeLink(ref: String) {
        tap("paste the link here")
        compose.onNode(isFocused()).performTextInput(ref); settle(400)
    }
    /**
     * C6: a home server's rows — warm while the model is loaded, cold once it is not (read on the sheet's refresh) — a
     * server that refuses the delete says so and keeps the model; one that accepts it takes it off the machine and the list.
     */
    @Test fun aHomeServerShowsWarmthAndDeletesAModel() {
        server.close(); server = FakeSseServer(ollama = true)
        server.ollamaModels.add("other-model")
        launch(*local())
        openHome()
        waitUntil(10_000) { exists("warm") }
        // the app warms the selected model on the sheet's appearance (as on iOS); a model the machine evicted and will not
        // reload is the cold one to watch
        server.ollamaWarmsOnGenerate = false; server.ollamaWarm.clear()
        openHome()
        waitUntil(10_000) { exists("cold") && !exists("warm") }
        // refused first, then allowed
        server.ollamaDeleteFails = true
        val rows = countOf("fake-model")
        compose.onAllNodes(hasText("fake-model", substring = true))[rows - 1].performTouchInput { longClick() }; settle(600)
        tapLast("delete from")
        waitUntil(5_000) { exists("delete fake-model from that machine?") }
        tapLast("delete")
        waitUntil(10_000) { exists("permission denied") || exists("couldn't delete") || exists("failed") }
        assertTrue("the refused delete removed the model", "fake-model" in server.ollamaModels)
        if (exists("ok")) tapLast("ok")
        waitUntil(10_000) { exists("fake-model") }
        // and a delete the machine accepts takes it off the machine and off the list
        server.ollamaDeleteFails = false
        compose.onAllNodes(hasText("fake-model", substring = true))[countOf("fake-model") - 1].performTouchInput { longClick() }; settle(600)
        tapLast("delete from")
        waitUntil(5_000) { exists("delete fake-model from that machine?") }
        tapLast("delete")
        waitUntil(10_000) { "fake-model" !in server.ollamaModels }
        waitUntil(10_000) { !exists("delete fake-model from that machine?") }
        openHome()
        runCatching { waitUntil(10_000) { exists("other-model") } }.onFailure {
            throw AssertionError("the machine's other model is not listed after the delete; places: ${appState.providers.value.map { "${it.id} model=${it.model} equipped=${it.equipped}" }}; probe: ${appState.homeProbe.infoByProvider.value}; server has ${server.ollamaModels}")
        }
        assertFalse("the deleted model is still equipped", appState.providers.value.any { it.id == "uitest-local" && "fake-model" in it.equipped })
    }
    /** C8: pull a model onto an Ollama machine from where — it shows progress, lands, and is listed; a failed pull says so and retries. */
    @Test fun pullingAModelOntoTheMachineLandsIt() {
        server.close(); server = FakeSseServer(ollama = true)
        launch(*local())
        openHome()
        tap("add a model to")
        waitUntil(10_000) { exists("download a model") }
        typeLink("tinyllama")
        tapDownload()
        waitUntil(30_000) { "tinyllama" in server.ollamaModels }
        waitUntil(15_000) { exists("installed") || !exists("downloading") }
        assertTrue("the pulled model was not equipped", appState.providers.value.any { p -> p.equipped.any { it.contains("tinyllama") } })
        // a pull that cannot succeed: after its attempts the where row says so, and a tap on it pulls again
        server.ollamaPullFails = true
        tap(if (exists("close")) "close" else "cancel"); openHome()
        tap("add a model to")
        waitUntil(10_000) { exists("download a model") }
        typeLink("smollm")
        tapDownload()
        if (exists("close")) tap("close")
        openHome()
        waitUntil(90_000) { exists("download failed — tap to retry") }
        server.ollamaPullFails = false
        tapLast("download failed — tap to retry")
        waitUntil(30_000) { "smollm" in server.ollamaModels }
    }
    /** C8: a pull shows its progress on its where row while it runs, and the row's cancel ends it — the model never lands. */
    @Test fun aPullShowsProgressAndStopEndsIt() {
        server.close(); server = FakeSseServer(ollama = true)
        server.ollamaPullSteps = pullSecondsToWatch * 5; server.ollamaPullStepMs = 200L
        launch(*local())
        openHome()
        tap("add a model to")
        waitUntil(10_000) { exists("download a model") }
        typeLink("slowmodel")
        tapDownload()
        // the sheet leaves at the start (OllamaDownloadScreen.startPull); the where row carries the pull from there —
        // "downloading N%" beside its cancel, as on iOS
        if (!exists("ready now")) openHome()
        waitUntil(10_000) { exists("downloading") }
        assertTrue("the running pull shows no percentage", Regex("downloading \\d+%").containsMatchIn(compose.onAllNodes(hasText("downloading", substring = true)).fetchSemanticsNodes().joinToString { it.config.toString() }))
        tapLast(A11yLabels.CANCEL_DOWNLOAD)
        waitUntil(10_000) { !exists("downloading") }
        never("a stopped pull landed on the machine anyway", pullSecondsToWatch * 1_000L + 1_000) { "slowmodel" in server.ollamaModels }
        // The row stays until the sheet next reads the machine (iOS: "cancel the server's pull and leave the provider
        // alone"), and that read drops it — the machine's list is the equipped list (syncHomeEquipped).
        openHome()
        waitUntil(15_000) { appState.providers.value.none { p -> p.equipped.any { it.contains("slowmodel") } } }
    }
}
