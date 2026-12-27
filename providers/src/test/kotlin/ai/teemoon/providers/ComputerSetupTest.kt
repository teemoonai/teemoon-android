// ports: teemoonTests/ComputerSetupTests.swift @ iOS port pending (1.3)
//
//  2a + 2c + 3a, as 1.2.2 draws them (the maintainer's call, 2026-12-22; the words DRAFT): connect a computer asks what's
// running on it and the pick fills the port, which is shown and used; when nothing answers, the title names the address asked
// and three short tips say what to check; a server with no models says so, offers ollama's pull, and says why save is grey. No network
// scan: teemoon only asks the address typed.
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerSetupTest {
    private fun computerForm() = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.COMPUTER).apply { loadInitialValues() }

    // 2a

    @Test fun theEnginesAndTheirPorts() {
        assertEquals(listOf(ComputerEngine.OLLAMA, ComputerEngine.LM_STUDIO, ComputerEngine.LLAMA_CPP, ComputerEngine.OTHER), ComputerEngine.entries)
        assertEquals(listOf("ollama", "lm studio", "llama.cpp", "other"), ComputerEngine.entries.map { it.label })
        assertEquals(listOf(11434, 1234, 8080, null), ComputerEngine.entries.map { it.port })
    }

    @Test fun pickingAnEngineFillsThePort() {
        assertEquals("192.168.1.20:11434", ComputerEngine.OLLAMA.withPort("192.168.1.20"))
        assertEquals("192.168.1.20:11434", ComputerEngine.OLLAMA.withPort("192.168.1.20:1234"))
        assertEquals("192.168.1.20:1234/v1", ComputerEngine.LM_STUDIO.withPort("192.168.1.20:11434/v1"))
        assertEquals("mac-mini.local:8080", ComputerEngine.LLAMA_CPP.withPort("mac-mini.local"))
        assertEquals("other keeps what was typed", "192.168.1.20:5000", ComputerEngine.OTHER.withPort("192.168.1.20:5000"))
        assertEquals("nothing typed: the placeholder carries the port", "", ComputerEngine.OLLAMA.withPort(""))
        assertEquals("  ", ComputerEngine.OLLAMA.withPort("  "))
    }

    @Test fun theComputerFormAsksWhatIsRunning() {
        val form = computerForm()
        assertTrue(form.showsEnginePicker)
        assertEquals("the common case, and the one whose trap is said up front", ComputerEngine.OLLAMA, form.engine)
        assertEquals("192.168.1.20:11434", form.endpointPlaceholder)
        form.endpointEdited("192.168.1.20")
        form.pickEngine(ComputerEngine.LM_STUDIO)
        assertEquals("192.168.1.20", form.endpointHost); assertEquals(1234, form.filledPort)
        assertEquals("192.168.1.20:1234", form.endpointPlaceholder)
        form.pickEngine(ComputerEngine.OTHER)
        assertEquals("other has no port of its own: the last one stays, and can be changed", "192.168.1.20:1234", form.endpointHost)
        assertNull(form.filledPort)
        form.pickEngine(ComputerEngine.LLAMA_CPP)
        assertEquals("a pick fills the port over a typed one", 8080, form.filledPort)
        assertEquals("http://192.168.1.20:8080", form.fullEndpoint)
    }

    @Test fun cloudAndEditFormsAreUnchanged() {
        val cloud = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.CLOUD_KEY)
        assertFalse(cloud.showsEnginePicker)
        assertEquals("api.example.com/v1", cloud.endpointPlaceholder)
        cloud.endpointEdited("api.example.com"); assertNull(cloud.filledPort)
        val edit = AddEditProviderModel(AddEditProviderModel.Mode.Edit(Provider(id = "box", name = "box", endpoint = "http://192.168.1.20:11434/v1", model = "m", requiresAPIKey = false)))
        assertFalse(edit.showsEnginePicker)
    }

    // 2c

    @Test fun whenNothingAnswersTheChecklistNamesTheAddress() {
        val form = computerForm()
        form.endpointHost = "192.168.1.20:11434"
        form.conn = AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)
        val help = form.nothingAnswered!!
        assertEquals("no reply from 192.168.1.20:11434", help.title)
        assertEquals(listOf("is Ollama running?", "is this phone on the same Wi-Fi?", "Ollama needs OLLAMA_HOST=0.0.0.0 to answer other devices."), help.steps)
        form.pickEngine(ComputerEngine.LM_STUDIO); form.conn = AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)
        assertEquals("no reply from 192.168.1.20:1234", form.nothingAnswered!!.title)
        assertEquals("lm studio also needs \"serve on local network\" on.", form.nothingAnswered!!.steps[2])
        form.pickEngine(ComputerEngine.LLAMA_CPP); form.conn = AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)
        assertEquals(listOf("is llama.cpp running?", "is this phone on the same Wi-Fi?"), form.nothingAnswered!!.steps)
        form.conn = AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.OFFLINE)
        assertNotNull(form.nothingAnswered)
    }

    @Test fun otherFailuresKeepTheirOwnLine() {
        val form = computerForm()
        form.endpointHost = "192.168.1.20:11434"
        for (kind in listOf(EndpointModelCatalog.FailureKind.UNAUTHORIZED, EndpointModelCatalog.FailureKind.HTTP_BLOCKED,
            EndpointModelCatalog.FailureKind.NO_MODELS_ENDPOINT, EndpointModelCatalog.FailureKind.FORBIDDEN)) {
            form.conn = AddEditProviderModel.ConnState.Failed(kind)
            assertNull(kind.name, form.nothingAnswered)
        }
        form.conn = AddEditProviderModel.ConnState.Connected
        assertNull(form.nothingAnswered)
        val cloud = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.CLOUD_KEY)
        cloud.endpointHost = "api.example.com/v1"
        cloud.conn = AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)
        assertNull("a cloud endpoint is not a computer on your wi-fi", cloud.nothingAnswered)
    }

    // 3a

    private fun connectedEmpty(kind: LocalServerKind) = computerForm().apply {
        name = "box"; endpointHost = "192.168.1.20:11434"; localKind = kind; fetchedModels = emptyList(); model = ""
        conn = AddEditProviderModel.ConnState.Connected
    }

    @Test fun anOllamaWithNoModelsSaysSoAndWhySaveIsGrey() {
        val form = connectedEmpty(LocalServerKind.OLLAMA)
        assertEquals("connected to ollama. no models found yet.", form.emptyServerLine)
        assertTrue(form.offersServerDownload)
        assertEquals("download a model to this computer", form.serverDownloadLabel)
        assertFalse("save is grey", form.isValid)
        assertEquals("add a model first, then save.", form.whySaveIsGrey)
    }

    @Test fun onceAModelIsPickedSaveIsExplainedNoMore() {
        val form = connectedEmpty(LocalServerKind.OLLAMA)
        form.fetchedModels = listOf(KnownModel("gemma4:e4b", "gemma4:e4b", "", ""))
        form.model = "gemma4:e4b"
        assertNull(form.emptyServerLine)
        assertNull(form.whySaveIsGrey)
        assertTrue(form.isValid)
    }

    /** Pulling onto the computer is ollama's /api/pull; lm studio has none, so no row is offered for it. */
    @Test fun lmStudioWithNoModelsIsNamedButOffersNoPull() {
        val form = connectedEmpty(LocalServerKind.LM_STUDIO)
        assertEquals("connected to lm studio. no models found yet.", form.emptyServerLine)
        assertFalse(form.offersServerDownload)
        assertEquals("add a model first, then save.", form.whySaveIsGrey)
        assertEquals("connected. no models found yet.", connectedEmpty(LocalServerKind.UNKNOWN).emptyServerLine)
    }

    /** The download row lives in the model section, which the add-a-computer form shows (scope FULL). */
    @Test fun theAddFlowHasTheDownloadRow() {
        assertEquals(AddEditProviderModel.Scope.FULL, computerForm().scope)
        val keyOnly = AddEditProviderModel(AddEditProviderModel.Mode.Add, scope = AddEditProviderModel.Scope.SERVER_AND_KEY, startsCustom = true,
            customStart = AddEditProviderModel.CustomStart.CLOUD_KEY)
        keyOnly.localKind = LocalServerKind.OLLAMA
        keyOnly.conn = AddEditProviderModel.ConnState.Connected
        assertFalse("a key-only screen shows no model section", keyOnly.offersServerDownload)
    }

    /** MOTION-first-run 4c/4d: only a probe the user asked for is felt; the save check's own probe never is. */
    @Test fun onlyAnAskedProbeIsFelt() = kotlinx.coroutines.runBlocking {
        val form = computerForm()
        form.probeCatalog = HostKeyWire(emptyMap()).catalog.copy(liveCatalog = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) })
        form.endpointHost = "192.168.1.20:11434"
        form.probe(userInitiated = true)
        assertTrue(form.lastProbeWasAsked)
        form.probe()
        assertFalse(form.lastProbeWasAsked)
    }
}
