package ai.teemoon.nearai.verifier.android

// Android-only (no Swift source;, design docs/JSENGINE_VERIFIER_DESIGN.md §8 "Needs the Pixel"): the glue on a real WebView
// sandbox, driven through the engine's seam, for what the engine cannot be asked (the test modules have no pin, so the engine does
// not run them): rows 2, 9 and 12, and the measurements P2 and P5. The seam is internal to the SDK (security review of, round
// 3): only the engine package names it, so these tests live in the adapter module, as its friend, not in the app. The app's
// JsEngineVerifierDeviceTest drives the engine itself.
//
// Run: ./gradlew :nearai-verifier-android:connectedDebugAndroidTest (the AVD, or ANDROID_SERIAL for the Pixel). The test APK is its
// own app: its context connects the sandbox.
//
// One connection per process (Jetpack JavaScriptEngine): while one sandbox is bound, any other connect fails "Binding to already
// bound service" (the device run, 2026-12-20). So every test here closes each sandbox it connects, in a finally, before the next
// connect; and none makes the engine (AndroidVerifierEngine), whose one connection would hold the process for the rest of the run.

import ai.teemoon.nearai.verifier.EngineSupport
import ai.teemoon.nearai.verifier.JsSandboxEngine
import ai.teemoon.nearai.verifier.Sandbox
import ai.teemoon.nearai.verifier.SandboxFacts
import ai.teemoon.nearai.verifier.SandboxIsolate
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SandboxSeamDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = context.assets.open(name).use { it.readBytes() }
    private fun log(line: String) = Log.w("teemoon", "[jsengine] $line")
    private fun le(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()

    /**
     * A sandbox, waited for up to [timeoutMillis]. A connect that does not arrive in time is held, not dropped: a daemon thread keeps
     * waiting on it and closes the sandbox it delivers late. An unheld connect that arrived after the test gave up bound the process's
     * one connection for the rest of the run, and every later test's connect failed "already bound" (security review of,
     * round 4 re-review, F4). The test still fails at its own timeout.
     */
    private fun connectHeld(connector: AndroidSandboxConnector = AndroidSandboxConnector.of(context), timeoutMillis: Long = 30_000): Sandbox {
        val pending = connector.connect()
        try {
            return pending.await(timeoutMillis)
        } catch (e: TimeoutException) {
            val late = Thread({
                runCatching { pending.await(LATE_ARRIVAL_MILLIS) }.onSuccess { sandbox ->
                    log("a connect that arrived after its $timeoutMillis ms timeout: closed")
                    runCatching { sandbox.close() }
                }
            }, "seam-test-late-connect")
            late.isDaemon = true
            late.start()
            throw AssertionError("the sandbox did not connect in $timeoutMillis ms (the connect is held and closed when it arrives)", e)
        }
    }

    // MARK: - the platform as reported (P5: run once with WebView JIT on, once off, on GrapheneOS)

    @Test fun reportTheFeaturesAndTheProbe() {
        val connector = AndroidSandboxConnector.of(context)
        val facts = connector.facts()
        log("webview ${facts.webViewPackage} ${facts.webViewVersion}; sandbox supported ${facts.sandboxSupported}; floor ${JsSandboxEngine.MIN_WEBVIEW_MAJOR}")
        if (!facts.sandboxSupported) return
        val sandbox = connectHeld(connector)
        try {
            log("features ${sandbox.features.sorted()}")
            log("check ${EngineSupport.check(SandboxFacts(facts.sandboxSupported, facts.webViewPackage, facts.webViewVersion, sandbox.features), JsSandboxEngine.MIN_WEBVIEW_MAJOR)}")
            val isolate = sandbox.createIsolate(JsSandboxEngine.MAX_HEAP_BYTES, 1 shl 20)
            try {
                log("glue ${isolate.evaluate(glue()).get(10, TimeUnit.SECONDS)}; probe ${isolate.evaluate("__verifier.probe()").get(10, TimeUnit.SECONDS)}")
            } finally {
                isolate.close()
            }
        } finally {
            sandbox.close()
        }
    }

    // MARK: - the glue on the real sandbox, driven through the seam

    private fun glue() = javaClass.getResourceAsStream("/ai/teemoon/nearai/verifier/verifier-glue.js")!!.use { String(it.readBytes()) }

    private class Glued(val isolate: SandboxIsolate) {
        var n = 0
    }

    private fun <T> withModule(module: String, kind: String, body: (Glued) -> T): T {
        val sandbox = connectHeld()
        try {
            val isolate = sandbox.createIsolate(JsSandboxEngine.MAX_HEAP_BYTES, 1 shl 20)
            assertEquals("verifier-glue-ready", isolate.evaluate(glue()).get(10, TimeUnit.SECONDS))
            assertEquals("ok", isolate.evaluate("__verifier.probe()").get(10, TimeUnit.SECONDS))
            isolate.provide("module:$kind", asset(module))
            assertEquals("""{"ok":""}""", isolate.evaluate("""__verifier.load("$kind", android.consumeNamedDataAsArrayBuffer("module:$kind"))""").get(10, TimeUnit.SECONDS))
            return body(Glued(isolate))
        } finally {
            sandbox.close()
        }
    }

    private fun Glued.call(kind: String, request: ByteArray, maxPages: Int = 512): java.util.concurrent.Future<String> {
        n++
        isolate.provide("request:$n", request)
        if (kind == "dcap") isolate.provide("entropy:$n", ByteArray(64))
        val entropy = if (kind == "dcap") """android.consumeNamedDataAsArrayBuffer("entropy:$n")""" else "null"
        return isolate.evaluate("""__verifier.call("$kind", android.consumeNamedDataAsArrayBuffer("request:$n"), $entropy, 4194304, $maxPages)""")
    }

    private fun ok(envelope: String): String = Json.parseToJsonElement(envelope).jsonObject["ok"]!!.jsonPrimitive.content
    private fun fail(envelope: String): String? = Json.parseToJsonElement(envelope).jsonObject["fail"]?.jsonPrimitive?.content

    /** Row 12: a fresh instance per call. */
    @Test fun everyCallGetsAFreshInstance(): Unit = withModule("counter.wasm", "snp") { g ->
        repeat(3) { assertEquals("MQ==", ok(g.call("snp", ByteArray(0)).get(10, TimeUnit.SECONDS))) }   // "1", base64
    }

    /**
     * Row 9 and P2: guest memory past the limit is the glue's memory_limit; and what a guest near the isolate heap does to it. `: Unit`:
     * expression-bodied, it returned log()'s Int, and JUnit refused the class ("should be void"; the device run, 2026-12-20).
     */
    @Test fun memoryPastTheLimitAndTheIsolateHeap(): Unit = withModule("grow.wasm", "snp") { g ->
        assertEquals("memory_limit", fail(g.call("snp", le(600)).get(10, TimeUnit.SECONDS)))
        // P2: 4,000 pages (250 MiB) against a 128 MiB isolate heap, with the page limit lifted: does it count, and what dies?
        val p2 = runCatching { g.call("snp", le(4000), maxPages = 65536).get(30, TimeUnit.SECONDS) }
        log("P2 grow 4000 pages, heap ${JsSandboxEngine.MAX_HEAP_BYTES shr 20} MiB: ${p2.getOrNull() ?: p2.exceptionOrNull()}")
    }

    /**
     * Row 2, as the engine now does it (security review of, round 3): isolate.close() fails the pending evaluation on the client
     * side at once, whether or not the guest stopped, so it proves nothing about the runaway; the engine drops the whole sandbox
     * (JavaScriptSandbox.close() ends the process) and the next connect works. Logged: how long each close takes (informational: the
     * engine no longer waits for them, design §3), and whether the old sandbox still answered after the isolate's close (also
     * informational).
     */
    @Test fun aDeadlineDropsTheSandboxAndTheNextConnectWorks() {
        for ((module, kind) in listOf("loop.wasm" to "snp", "wasi-loop.wasm" to "dcap")) {
            val sandbox = connectHeld()
            var closed = false
            try {
                val isolate = sandbox.createIsolate(JsSandboxEngine.MAX_HEAP_BYTES, 1 shl 20)
                isolate.evaluate(glue()).get(10, TimeUnit.SECONDS)
                isolate.provide("module:$kind", asset(module))
                isolate.evaluate("""__verifier.load("$kind", android.consumeNamedDataAsArrayBuffer("module:$kind"))""").get(10, TimeUnit.SECONDS)
                val running = Glued(isolate).call(kind, ByteArray(0))
                Thread.sleep(200)
                val t0 = System.nanoTime()
                isolate.close()
                val failed = runCatching { running.get(5, TimeUnit.SECONDS) }
                val isolateClose = (System.nanoTime() - t0) / 1_000_000
                assertTrue("$module: the evaluation did not fail after isolate.close()", failed.isFailure)
                val stillAnswers = runCatching {
                    sandbox.createIsolate(JsSandboxEngine.MAX_HEAP_BYTES, 1 shl 20).let { probe -> probe.evaluate("String(1 + 1)").get(2, TimeUnit.SECONDS).also { probe.close() } }
                }
                val t1 = System.nanoTime()
                closed = true
                sandbox.close()
                val sandboxClose = (System.nanoTime() - t1) / 1_000_000
                log("row 2 $module: isolate.close() -> ${failed.exceptionOrNull()?.cause ?: failed.exceptionOrNull()} in $isolateClose ms; " +
                    "old sandbox after it: ${stillAnswers.getOrNull() ?: stillAnswers.exceptionOrNull()}; sandbox.close() $sandboxClose ms")
            } finally {
                if (!closed) sandbox.close()
            }
            // the engine's next call: a new connect, a new isolate, a working evaluation
            val next = connectHeld()
            try {
                val alive = next.createIsolate(JsSandboxEngine.MAX_HEAP_BYTES, 1 shl 20)
                assertEquals("2", alive.evaluate("String(1 + 1)").get(10, TimeUnit.SECONDS))
                alive.close()
            } finally {
                next.close()
            }
        }
    }

    private companion object {
        /** How long a held connect is waited for after its test gave up: longer than any run of this class. */
        const val LATE_ARRIVAL_MILLIS = 10 * 60_000L
    }
}
