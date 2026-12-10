// ports: teemoonTests/ConformanceRequestVectors.swift (iOS v1.2.0; 1.1.2: attestationListRequest and theEnclaveListRequestAsksNearAINotToAlias, the consuming half against conformance/requests.json)
//
// The SDK's enclave-list request (near.ai inference-sdk cloud_api.rs) carries x-no-aliasing: true, so the gateway answers for the model
// asked, never an alias of it. Mutant: drop the header and this test (and requests.json's attestationListRequest) goes red.
package ai.teemoon.confidential

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.net.URI

class AttestationListRequestKitTest {
    private val vector = Json.parseToJsonElement(javaClass.getResourceAsStream("/requests.json")!!.reader().readText())
        .jsonObject["vectors"]!!.jsonObject["attestationListRequest"]

    /** The enclave-list request exactly as production builds it, captured before the wire; the 404 stops the fetch after one request. */
    private fun captured(): Pair<String, Map<String, String>> {
        var seen: Pair<String, Map<String, String>>? = null
        runBlocking { AttestationService.fetchCandidateList("https://cloud-api.near.ai/v1", "zai-org/GLM-5.3-flash", "k", { url, headers -> seen = url to headers; 404 to ByteArray(0) }) }
        return seen!!
    }

    @Test fun theEnclaveListRequestAsksNearAINotToAlias() {
        val (url, headers) = captured()
        assertEquals("true", headers["x-no-aliasing"])
        assertEquals("/v1/attestation/report", URI(url).path)
        assertEquals(listOf("model", "nonce", "signing_algo"), URI(url).query.split("&").map { it.substringBefore("=") }.sorted())
    }

    @Test fun theRequestIsTheKitsRequest() {
        assertNotNull("requests.json has no attestationListRequest", vector)
        val (url, headers) = captured()
        val v = vector!!.jsonObject
        assertEquals(v.getValue("headers").jsonObject.mapValues { it.value.jsonPrimitive.content }, headers - "Authorization")
        assertEquals(v.getValue("query").jsonArray.map { it.jsonPrimitive.content }, URI(url).query.split("&").map { it.substringBefore("=") }.sorted())
        assertEquals(v.getValue("path").jsonPrimitive.content, URI(url).path)
    }
}
