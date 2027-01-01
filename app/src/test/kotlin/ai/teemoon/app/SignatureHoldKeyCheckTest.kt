// The key check made when a key is saved carries none of the person's words: it goes while the model is held
// (signaturehold.json `notHeld`).
package ai.teemoon.app

import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.SaveKeyProbe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SignatureHoldKeyCheckTest {
    private val row = Json.parseToJsonElement(javaClass.getResourceAsStream("/signaturehold.json")!!.reader().readText())
        .jsonObject.getValue("notHeld").jsonArray.single().jsonObject

    @After fun forget() = SignatureHolds.shared.forgetAll()

    @Test fun theKeyCheckWhenSavingAKeyIsNotHeld() = runBlocking {
        val asked = ArrayList<String>()
        val none = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)
        val catalog = EndpointProbe.Catalog(
            checkWireKey = { url, _ -> asked += url; 400 to ByteArray(0) }, detectKind = { LocalServerKind.UNKNOWN },
            listOllama = { none }, listLMStudio = { none }, liveCatalog = { _, _, _, _ -> error("not listed") },
            loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS },
            checkModels = { base, _, _ -> asked += base; none }, checkAttestation = { url, _ -> asked += url; 200 },
            checkMessagesKey = { url, _ -> asked += url; 400 })
        for (endpoint in listOf("https://cloud-api.near.ai/v1/chat/completions", "https://cloud-api.near.ai/v1/messages")) {
            val place = Provider(id = "near", name = "near.ai", endpoint = endpoint, model = "held-model")
            SignatureHolds.shared.note(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content")), place.model, 0)
            assertFalse(SignatureHolds.shared.admits(place.model, null))
            val before = asked.size
            assertEquals(endpoint, AddEditProviderModel.SaveKeyCheck.ACCEPTED, SaveKeyProbe.check(place, "k", catalog))
            assertEquals(row.getValue("name").jsonPrimitive.content, row.getValue("admitted").jsonPrimitive.boolean, asked.size > before)
        }
    }
}
