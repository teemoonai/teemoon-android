package ai.teemoon.app

// Android-only (no Swift source;, design docs/JSENGINE_VERIFIER_DESIGN.md §8 "Needs the Pixel"): near.ai's modules in Jetpack
// JavaScriptEngine on a real WebView sandbox, through the engine alone (AndroidVerifierEngine.create, the app's only way in): rows 2
// and 14 on the device, and the measurements P1 and P5. One class, for tools/device.sh. The AVD runs it too, to set
// JsSandboxEngine.MIN_WEBVIEW_MAJOR (the lower of the AVD image's and the Pixel's). The glue driven through the raw seam (rows 2, 9,
// 12, P2) is the adapter module's SandboxSeamDeviceTest: the seam is internal to the SDK (security review of, round 3).
//
// One engine per process: Jetpack JavaScriptEngine allows one connection per process, and once the app's engine had connected, every
// test after the first that made its own engine failed "Binding to already bound service" (the device run, 2026-12-20). Every
// AndroidVerifierEngine.create here returns the process's one engine, the one AppState installs, and its one connection serves all.

import ai.teemoon.nearai.verifier.JsSandboxEngine
import ai.teemoon.nearai.verifier.VerifierEngine
import ai.teemoon.nearai.verifier.VerifierException
import ai.teemoon.nearai.verifier.VerifierLimits
import ai.teemoon.nearai.verifier.VerifierModule
import ai.teemoon.nearai.verifier.android.AndroidVerifierEngine
import ai.teemoon.nearai.verifier.callIn
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import kotlin.time.Duration.Companion.milliseconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One raw request through the process's engine. The SDK keeps this internal (an app gets typed answers only); the app's instrumented
 * tests compile as the core's friend for it (app/build.gradle.kts), to hold each raw reply to its pinned hash.
 */
internal fun VerifierEngine.raw(module: VerifierModule, request: ByteArray, limits: VerifierLimits): ByteArray =
    wasm.load(module).use { it.callIn(module.shape, request, limits) }

@RunWith(AndroidJUnit4::class)
class JsEngineVerifierDeviceTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private fun asset(name: String) = assets.open(name).use { it.readBytes() }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun log(line: String) = Log.w("teemoon", "[jsengine] $line")

    // MARK: - what the engine reaches on this phone, with its typed reason (P5: run once with WebView JIT on, once off, on GrapheneOS)

    @Test fun reportWhatTheEngineReaches() {
        val reached = runCatching { AndroidVerifierEngine.create(target).raw(VerifierModule.DCAP, cross("parse-quote.dcap"), VerifierLimits.MOBILE) }
        log("floor ${JsSandboxEngine.MIN_WEBVIEW_MAJOR}; engine: ${reached.exceptionOrNull()?.let { "$it" } ?: "ran"}")
    }

    /** D2: every caller gets the same engine, so the process holds one sandbox connection and nothing else connects. */
    @Test fun everyCallerGetsTheProcesssOneEngine() {
        val engine = AndroidVerifierEngine.create(target)
        assertSame(engine, AndroidVerifierEngine.create(target.applicationContext))
        assertSame(engine, AndroidVerifierEngine.create(InstrumentationRegistry.getInstrumentation().context))
        ai.teemoon.confidential.NearSdkVerifiers.engine?.let { assertSame("AppState's engine is another one", engine, it) }
    }

    // MARK: - row 14: the 40 cross-check requests, against the pinned reply hashes

    private fun cross(name: String) = asset("$name.json")

    @Test fun theCrossCheckRequestsReplyWithThePinnedHashes() {
        val pins = String(asset("replies.sha256")).lines().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        assertEquals(40, pins.size)
        val engine = AndroidVerifierEngine.create(target)
        for ((name, pin) in pins.toSortedMap()) {
            val module = if (name.endsWith(".snp")) VerifierModule.SNP_TDX_VERIFIER else VerifierModule.DCAP
            assertEquals(name, pin, sha256(engine.raw(module, cross(name), VerifierLimits.MOBILE)))
        }
    }

    /** Row 2 through the engine: a real verification past its deadline, then the next call verifies. */
    @Test fun aDeadlineFailsTheCallAndTheNextCallVerifies() {
        val engine = AndroidVerifierEngine.create(target)
        val hurried = runCatching { engine.raw(VerifierModule.DCAP, cross("verify.dcap"), VerifierLimits(deadline = 1.milliseconds)) }
        assertTrue("${hurried.exceptionOrNull()}", hurried.exceptionOrNull() is VerifierException.DeadlineExceeded)
        assertEquals("1460b78ed91fac078202c14a22fdb93e7bb870926ed141a6c7a0a2f065f3a6c9", sha256(engine.raw(VerifierModule.DCAP, cross("verify.dcap"), VerifierLimits.MOBILE)))
    }

    // MARK: - P1: first call (sandbox connect, isolate, glue, probe, compile, self-test) and warm calls, per module

    @Test fun timeTheFirstAndWarmCalls() {
        val engine = AndroidVerifierEngine.create(target)
        for ((label, module, request) in listOf(
            Triple("snp verify_snp_report", VerifierModule.SNP_TDX_VERIFIER, cross("verify-turin-embedded.snp")),
            Triple("dcap verify", VerifierModule.DCAP, cross("verify.dcap")),
        )) {
            val ms = (1..21).map {
                val t0 = System.nanoTime()
                engine.raw(module, request, VerifierLimits.MOBILE)
                (System.nanoTime() - t0) / 1_000_000
            }
            val warm = ms.drop(1).sorted()
            log("P1 $label: first ${ms.first()} ms (self-test included), warm median ${warm[warm.size / 2]} ms, min ${warm.first()}, max ${warm.last()}")
        }
    }
}
