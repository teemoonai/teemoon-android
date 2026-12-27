// android-first: iOS port pending (1.2.2)
//
// Connect a computer (1.2.2): the port shown is the port asked and saved. The form showed "192.168.1.20:11434" as its
// example, but an address typed without a port, with "what's running on it?" never touched, was asked on port 80.
package ai.teemoon.providers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComputerPortTest {
    private val asked = ArrayList<String>()
    private fun computer() = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.COMPUTER).apply {
        probeCatalog = HostKeyWire(emptyMap()).catalog.copy(
            detectKind = { base -> asked += base; LocalServerKind.OLLAMA },
            listOllama = { base -> asked += base; EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("gemma4:e4b", "gemma4:e4b", "", ""))) })
        loadInitialValues()
    }

    @Test fun theEnginesPortIsUsedWhenTheEngineWasNeverTouched() = runBlocking {
        val form = computer()
        form.endpointEdited("192.168.1.20")
        form.probe(userInitiated = true)
        assertEquals(setOf("http://192.168.1.20:11434/v1"), asked.toSet())
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", form.savedEndpoint)
    }

    @Test fun whatIsShownIsWhatIsAskedAndSaved() {
        val form = computer()
        assertNull("nothing typed: only the example", form.filledPort)
        form.endpointEdited("192.168.1.20"); assertEquals(11434, form.filledPort)
        for (typed in listOf("192.168.1.20:9000", "192.168.1.20:", "192.168.1.20/v1", "[::1]:9000")) {
            form.endpointEdited(typed)
            assertNull("$typed: the person's own", form.filledPort); assertEquals("http://$typed", form.fullEndpoint)
        }
        form.endpointEdited("mac.example.ts.net"); form.switchScheme(EndpointScheme.HTTPS)
        assertNull("https is a proxy's own port", form.filledPort); assertEquals("https://mac.example.ts.net", form.fullEndpoint)
    }

    @Test fun whenNothingAnswersTheTitleNamesThePortAsked() = runBlocking {
        val form = computer().apply { probeCatalog = probeCatalog.copy(detectKind = { LocalServerKind.UNKNOWN }, liveCatalog = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) }) }
        form.endpointEdited("192.168.1.20"); form.probe(userInitiated = true)
        assertEquals("no reply from 192.168.1.20:11434", form.nothingAnswered!!.title)
        form.endpointEdited("192.168.1.20/v1"); form.probe(userInitiated = true)
        assertEquals("no reply from 192.168.1.20:80", form.nothingAnswered!!.title)
    }

    /**
     * protects: (the 1.2.2 emulator run, 2026-12-22): the picker said "ollama" while the note said "connected to lm studio".
     * When the check finds which program answers and the person did not pick one, the picker follows it, and the address asked
     * and saved stays the one that answered. A pick of their own stands.
     */
    @Test fun thePickerFollowsTheProgramThatAnsweredUnlessThePersonPickedOne() = runBlocking {
        fun lmStudio() = computer().apply { probeCatalog = probeCatalog.copy(detectKind = { LocalServerKind.LM_STUDIO },
            listLMStudio = { EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("qwen", "qwen", "", ""))) }) }
        val typed = lmStudio(); typed.endpointEdited("10.0.2.2:8781"); typed.probe(userInitiated = true)
        assertEquals(ComputerEngine.LM_STUDIO, typed.engine); assertEquals("http://10.0.2.2:8781", typed.fullEndpoint)
        val bare = lmStudio(); bare.endpointEdited("192.168.1.20"); bare.probe(userInitiated = true)
        assertEquals(ComputerEngine.LM_STUDIO, bare.engine)
        assertEquals("the address that answered stays", "http://192.168.1.20:11434/v1/chat/completions", bare.savedEndpoint)
        val picked = lmStudio(); picked.pickEngine(ComputerEngine.LLAMA_CPP); picked.endpointEdited("10.0.2.2:8781"); picked.probe(userInitiated = true)
        assertEquals("their own pick stands", ComputerEngine.LLAMA_CPP, picked.engine)
        val ollama = computer(); ollama.pickEngine(ComputerEngine.OTHER); ollama.pickEngine(ComputerEngine.OLLAMA)
        ollama.endpointEdited("10.0.2.2:8781"); ollama.probe(userInitiated = true); assertEquals(ComputerEngine.OLLAMA, ollama.engine)
    }

    /**
     * protects: 2026-12-23: a server added by address that is no known program was saved as "ollama", the picker's first word, and the where
     * sheet said ollama. It takes its address, as "connected to 10.0.2.2:8781" says; a program that answered, or one the person named, stays.
     */
    @Test fun aServerThatIsNoKnownProgramIsNamedByItsAddress() = runBlocking {
        fun plain() = computer().apply { probeCatalog = probeCatalog.copy(detectKind = { LocalServerKind.UNKNOWN },
            liveCatalog = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("qwen", "qwen", "", ""))) }) }
        suspend fun named(typed: String, scheme: EndpointScheme? = null, pick: ComputerEngine? = null, form: AddEditProviderModel = plain()): String {
            pick?.let(form::pickEngine); form.endpointEdited(typed); scheme?.let(form::switchScheme); form.probe(userInitiated = true)
            assertEquals("precondition: $typed connected", AddEditProviderModel.ConnState.Connected, form.conn)
            return form.name
        }
        assertEquals("10.0.2.2:8781", named("10.0.2.2:8781"))
        assertEquals("the port filled in is the port asked", "192.168.1.20:11434", named("192.168.1.20"))
        assertEquals("the scheme's own port is not said", "192.168.1.20", named("192.168.1.20:80"))
        assertEquals("192.168.1.20", named("192.168.1.20", scheme = EndpointScheme.HTTPS))
        assertEquals("picked, and the check says it is not", "10.0.2.2:8781", named("10.0.2.2:8781", pick = ComputerEngine.OLLAMA, form = plain().apply { pickEngine(ComputerEngine.OTHER) }))
        assertEquals("nothing can tell it apart: the person's word", "llama.cpp", named("10.0.2.2:8781", pick = ComputerEngine.LLAMA_CPP))
        assertEquals("a computer's own name", "studio", named("studio.local:8781"))
        assertEquals("ollama", named("192.168.1.20", form = computer()))
    }
}
