package ai.teemoon.app

import ai.teemoon.confidential.E2EEError
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.SealedChat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * protects: a near.ai message is sealed and its reply opened on the phone's own runtime (docs/SDK_ADOPTION.md, step 7). Bouncy Castle's
 * X25519, HKDF and XChaCha20-Poly1305 had run on the JVM only; Android puts its own provider and its own R8 output under them. The SDK's
 * vector tests run beside this one (PrimitivesTest, DifferentialTest: `copySdkVectorTests`). Offline, seconds.
 */
@RunWith(AndroidJUnit4::class)
class E2eeDeviceTest {
    private val url = "https://cloud-api.near.ai/v1/chat/completions"
    private fun body(text: String) = ModelEnclave.obj("model" to "m", "stream" to true, "messages" to listOf(mapOf("role" to "user", "content" to text))).toString().toByteArray()
    private fun SealedChat.open(vararg reads: String): String = runBlocking { open(reads.map { it.toByteArray() }.asFlow()).toList().joinToString("") { String(it) } }

    @Test fun aMessageIsSealedAndItsReplyOpened() {
        val model = ModelEnclave(); val peer = model.peer()
        for (text in listOf("hi", "ünïcode ✓ 漢字", "x".repeat(300_000))) {
            val sealed = peer.seal(url, body(text))
            assertFalse(String(sealed.body).contains(text))
            val opened = model.open(sealed.headers["X-Client-Pub-Key"], String(sealed.body))
            assertEquals(String(body(text)), opened.plaintext)
            val answer = opened.answer("Hel", "lo ✓")
            for (reads in listOf(listOf(answer), answer.chunked(13))) {
                val got = sealed.open(*reads.toTypedArray())
                assertTrue(got, got.contains("Hel") && got.contains("lo ✓") && got.endsWith("data: [DONE]\n\n"))
            }
        }
    }

    @Test fun aReplyToAnotherRequestDoesNotOpen() {
        val model = ModelEnclave(); val peer = model.peer()
        val a = peer.seal(url, body("one")); val b = peer.seal(url, body("one"))
        val answer = model.open(a.headers["X-Client-Pub-Key"], String(a.body)).answer("secret")
        assertSame(E2EEError.DecryptionFailed, runCatching { b.open(answer) }.exceptionOrNull())
    }
}
