package ai.teemoon.app

// Android-only (no Swift source;, security review of the engine plan, 2026-12-20). The per-isolate self-test runs the pinned
// vectors once, on a fresh isolate, before V8 has warmed up: it cannot see a miscompile in V8's optimizing tier (wasm TurboFan after
// tier-up), which only happens after warm-up (SECURITY.md, "what the self-test cannot catch"). This suite is the check for that,
// run per new WebView version by .github/workflows/device-drift.yml: every one of the 40 cross-check requests, then 200 warm
// iterations of each on the same engine (the app's reuse), every reply against its pinned hash. One class, for tools/device.sh.

import ai.teemoon.nearai.verifier.VerifierLimits
import ai.teemoon.nearai.verifier.VerifierModule
import ai.teemoon.nearai.verifier.android.AndroidVerifierEngine
import android.util.Log
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JsEngineDriftDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun log(line: String) = Log.w("teemoon", "[jsengine-drift] $line")

    @Test fun everyCrossCheckRequestGivesItsPinnedReplyAfterWarmUp() {
        val webView = WebView.getCurrentWebViewPackage()
        val version = "${webView?.packageName} ${webView?.versionName}"
        log("webview $version")
        // the run is for one WebView version: the workflow passes the one it means, and a device on another fails here, not silently
        InstrumentationRegistry.getArguments().getString("expectedWebView")?.takeIf { it.isNotBlank() }?.let { expected ->
            assertTrue("this device runs $version, not $expected", webView?.versionName?.startsWith(expected) == true)
        }
        val iterations = InstrumentationRegistry.getArguments().getString("warmIterations")?.toInt() ?: WARM_ITERATIONS
        val pins = String(asset("replies.sha256")).lines().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        assertEquals(40, pins.size)
        val engine = AndroidVerifierEngine.create(target)
        val requests = pins.keys.associateWith { asset("$it.json") }
        for ((name, pin) in pins.toSortedMap()) {
            val module = if (name.endsWith(".snp")) VerifierModule.SNP_TDX_VERIFIER else VerifierModule.DCAP
            val started = System.nanoTime()
            for (i in 0..iterations) {   // 0 is the cold call; then the warm ones
                val reply = engine.raw(module, requests.getValue(name), VerifierLimits.MOBILE)
                assertEquals("$name, iteration $i of $iterations, on $version", pin, sha256(reply))
            }
            log("$name: ${iterations + 1} replies, all the pin, ${(System.nanoTime() - started) / 1_000_000} ms")
        }
        log("all 40 requests x ${iterations + 1}: every reply its pin, on $version")
    }

    private companion object {
        const val WARM_ITERATIONS = 200
    }
}
