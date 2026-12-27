package ai.teemoon.app

import ai.teemoon.confidential.CurrentSigstoreKeys
import ai.teemoon.confidential.ImageProvenance
import ai.teemoon.confidential.NearSdk
import ai.teemoon.confidential.ProvenanceVerifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

/**
 * Sigstore's current keys on Android itself: the app's own connection to tuf-repo-cdn.sigstore.dev, the signatures by the phone's own code, and the file in
 * noBackupFilesDir. LIVE: it runs only with `-e teemoon_live true` (the runner lets no other run reach a real host) and needs the network. It asks as the app does, a handful of
 * public files, and leaves nothing behind.
 */
@RunWith(AndroidJUnit4::class)
class SigstoreKeysDeviceTest {
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "sigstore-keys-test")
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sigstore.json")!!.readBytes().decodeToString())
        .jsonObject.getValue("vectors").jsonObject.getValue("positives").jsonArray[0].jsonObject
    private fun text(name: String) = kit.getValue(name).jsonPrimitive.content
    private fun check() = runBlocking { ProvenanceVerifier(keys = CurrentSigstoreKeys(file, NearSdk.transport())).verify(Base64.getDecoder().decode(text("attestationJSONB64")), text("expectedDigest")) }

    @Before fun liveOnly() = assumeTrue("asks Sigstore's own server: run with -e teemoon_live true", InstrumentationRegistry.getArguments().getString("teemoon_live") == "true")
    @Before @After fun clean() { file.delete() }

    @Test fun aRealProofIsCheckedWithTheKeysSigstoreServesNow() {
        val first = check()
        assertTrue("$first", first is ImageProvenance.Verified)
        // written before the question and again with the answer, which a slow network brings after the proof was checked
        runBlocking { withTimeout(60_000) { while ("\"succeeded\":" !in file.readText()) delay(100) } }
        assertFalse("Sigstore's own keys of this week were called old", (first as ImageProvenance.Verified).usedOlderKeys)
        val kept = file.readBytes()
        assertEquals("the next launch", first, check())
        assertTrue("asked again within the week", kept.contentEquals(file.readBytes()))
    }
}
