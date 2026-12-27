// protects: "it must stay easy to read with 12 rows" and "draw row.preselected as suggested, not chosen" (the maintainer's call for
// autodetect keys, 2026-12-22): stills of every kind of row, at the sizes the first-run pages are held to.
package ai.teemoon.app

import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ServerApi
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Paparazzi scales a still to 1,000 px, so the twelve keys are two pastes. */
abstract class AutodetectRows(light: Boolean, width: Int, height: Int, fontScale: Float = 1f) : FirstRunPages(light, width, height, fontScale) {
    private val k = "TESTtest01abcdef0123456789"

    private fun rows(paste: String, tall: Int, list: List<String> = listOf("its-model")) = shot(tall) {
        val model = androidx.compose.runtime.remember {
            // hugging face lists for anyone; groq refuses the key
            AddKeysModel(catalog().copy(askServer = { base, key, known, header -> ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header,
                if ("huggingface" in base || (key.isNotEmpty() && "groq" !in base)) models(*list.toTypedArray()) else failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)) })).also { m ->
                m.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} }
                m.paste(paste); runBlocking { m.checkAll() }
            }
        }
        AddKeysScreen(model, {}, {}, snapshotPaste = paste)
    }

    /** A provider named in Chinese, a region the text suggests, a brave key, and a bare sk- nothing speaks for. */
    @Test fun rowsThatAsk() = rows("深度求索 密钥：sk-${k}bb\n# 月之暗面\nMOONSHOT_API_KEY：${k}cc\n智谱 key: ${k}dd\nBSATESTtestTESTtest0123456789a\nsk-${k}gg\n", tall = 2100)

    /** Works, an address from the text, one that can't be used, a key that can't chat, an open list, refused, unknown. */
    @Test fun rowsThatSay() = rows("MISTRAL_API_KEY=${k}aa\nACME_API_KEY=${k}ee\nACME_BASE_URL=https://llm.acme.example/v1\nOPENAI_API_KEY=${k}ff\nOPENAI_BASE_URL=http://proxy.example.com/v1\n" +
        "GITHUB_TOKEN=ghp_EXAMPLEexampleEXAMPLEexample012345\nHF_TOKEN=hf_TESTtestTESTabcdefghijklmnop\nGROQ_API_KEY=${k}ii\n${k}hh\nPATH=/usr/bin\n", tall = 2100)

    /** Two providers with no rule wait for the user's model; a third, that couldn't be checked, waits for nothing. Save is off, and nothing under the card says why. */
    @Test fun rowsThatChoose() = rows("OPENAI_API_KEY=${k}aa\nMISTRAL_API_KEY=${k}bb\nXAI_API_KEY=xai-TESTtestTESTtest0123456789\n", tall = 1500, list = listOf("its-model", "another-model"))
}

class AutodetectRowsLightTest : AutodetectRows(light = true, width = 412, height = 892)
class AutodetectRowsDarkTest : AutodetectRows(light = false, width = 412, height = 892)
class AutodetectRowsSmallLightTest : AutodetectRows(light = true, width = 320, height = 960)
class AutodetectRowsSmallDarkTest : AutodetectRows(light = false, width = 320, height = 960)
class AutodetectRowsLargestTextLightTest : AutodetectRows(light = true, width = 320, height = 640, fontScale = 2f)
class AutodetectRowsLargestTextDarkTest : AutodetectRows(light = false, width = 320, height = 640, fontScale = 2f)
