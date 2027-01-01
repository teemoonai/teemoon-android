package ai.teemoon.app

import ai.teemoon.confidential.CollateralHttpClient
import ai.teemoon.confidential.NrasOutcome
import ai.teemoon.confidential.nvidiaAt
import ai.near.inference.NvidiaGpuVerifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * NVIDIA's signed answer, checked on Android itself: Nimbus JOSE+JWT asks the phone's own provider for ES384, which the JVM suites
 * (the SDK's `nvidias-real-verdict`, NrasServiceTest) can't show. The answer and the keys are NVIDIA's of 2026-12-24
 * (test-fixtures/mobile/recorded/nvidia-nras in the vendored SDK), at a time the token is good. Nothing leaves the device.
 */
@RunWith(AndroidJUnit4::class)
class NvidiaTokenDeviceTest {
    private fun text(name: String) = InstrumentationRegistry.getInstrumentation().context.assets.open("nvidia-nras/$name").use { it.readBytes().decodeToString() }
    private val recorded = Regex("""\["JWT","([^"]+)"]""").find(text("verdict.json"))!!.groupValues[1]
    private val nonce = "1379ac9253311358bad8b613fb92051d78b6f015ff949ccf47267c470823dc70"

    private fun check(token: String): NrasOutcome = runBlocking {
        val nvidia = nvidiaAt(CollateralHttpClient { url ->
            (if (url == NvidiaGpuVerifier.DEFAULT_JWKS_URL) text("jwks.json") else """[["JWT","$token"]]""").toByteArray() to emptyMap()
        }, atSeconds = 1_798_112_031)
        nvidia.check("""{"nonce": "$nonce", "arch": "HOPPER"}""", nonce)
    }

    private val parts = recorded.split(".")
    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun raw(text: String) = Base64.getUrlDecoder().decode(text)

    @Test fun nvidiasOwnTokenIsAccepted() = assertEquals(NrasOutcome.Verified, check(recorded))

    /** protects: a changed answer, a changed signature, and one of zeros, which some ECDSA code takes for any message. */
    @Test fun aChangedTokenIsRefused() {
        val claims = raw(parts[1]).decodeToString(); val other = claims.replace("\"x-nvidia-ver\":\"2.0\"", "\"x-nvidia-ver\":\"2.1\"")
        assertNotEquals("the claims have what is changed here", claims, other)
        val signature = raw(parts[2]).also { it[40] = (it[40].toInt() xor 1).toByte() }
        for ((what, token) in mapOf("claims" to "${parts[0]}.${b64(other.toByteArray())}.${parts[2]}", "signature" to "${parts[0]}.${parts[1]}.${b64(signature)}",
            "zeros" to "${parts[0]}.${parts[1]}.${b64(ByteArray(96))}")) assertEquals(what, NrasOutcome.Signature, check(token))
    }

    /** protects: a token signed well, by a key that is not NVIDIA's, under the name of NVIDIA's key. */
    @Test fun aTokenAnotherKeySignedIsRefused() {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
        val der = Signature.getInstance("SHA384withECDSA").run { initSign(pair.private); update("${parts[0]}.${parts[1]}".toByteArray()); sign() }
        var at = 2
        fun number(): ByteArray { val n = der[at + 1].toInt(); val v = der.copyOfRange(at + 2, at + 2 + n); at += 2 + n; return (ByteArray(48) + v.dropWhile { it == 0.toByte() }).let { it.copyOfRange(it.size - 48, it.size) } }
        assertEquals(NrasOutcome.Signature, check("${parts[0]}.${parts[1]}.${b64(number() + number())}"))
    }
}
