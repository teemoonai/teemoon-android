package ai.teemoon.app

// Android-only (no Swift source; #137, 2026-12-19): times near.ai's two hardware verifiers in a normally launched app process.

import ai.teemoon.confidential.NearSdkVerifiers
import ai.teemoon.nearai.verifier.SnpCollateral
import android.content.Context
import android.os.Trace
import android.util.Log

/**
 * One SNP and one DCAP verify, timed in the app's own process (#137, 2026-12-19). The instrumented suites cannot give this
 * number: under instrumentation ART refused the app's odex (a ClassLoaderContext mismatch) and ran everything interpreted. A
 * launch from the launcher, or `am start`, runs the app as a user gets it.
 *
 * Lives in src/seeding: compiled into debug and the measured build types (`benchmark`, non-debuggable, which is the build to
 * time) and into no other variant, the store's `release` among them (app/build.gradle.kts; tools/check_release_seeds.py
 * reads the class's absence from the release dex). Armed by the launch extra UiTestSeeding.EXTRA_VERIFIER_TIMING (an Int: how
 * many runs of each), through LaunchSeeding, as every other seed. The fixtures are upstream's offline ones, copied into the
 * seeding variants' assets at build time (verifierTimingFixtures in app/build.gradle.kts), verified at the time inside their
 * validity window the SDK's own suite uses. Each call is the app's: NearSdkVerifiers' verifiers and limits, the app's TCB
 * policy. A run that does not verify is logged as a failure, never timed as a pass.
 *
 * Reads its results from logcat (tag `teemoon`, lines starting `[verifier-timing]`), and, for a Macrobenchmark or Perfetto
 * trace, from the trace sections `nearai-verify-snp` / `nearai-verify-dcap` (the benchmark build is profileable). The first call of
 * each is the cold number: sandbox connect, isolate, glue, probe, compile and self-test (#137 P1).
 */
internal object VerifierTiming {
    private const val TAG = "teemoon"
    private const val DIR = "verifier-timing"

    /** turin-with-chain.scale's validity window (the SDK's Fixture.TURIN_NOW, upstream rs/src/dstack/tests.rs). */
    private const val TURIN_NOW = 1_797_292_800L
    /** One second before the end of tdx_quote_collateral.json's validity (the SDK's Fixture.TDX_NOW, upstream ffi_test.go). */
    private const val TDX_NOW = 1_752_919_234L

    /** Starts [runs] runs of each on a thread of its own, after the launch has settled. Returns at once. */
    fun start(context: Context, runs: Int) {
        val app = context.applicationContext
        Thread({ run(app, runs.coerceIn(1, 50)) }, "verifier-timing").start()
    }

    private fun run(context: Context, runs: Int) {
        Thread.sleep(3_000)   // past the launch's own work (first frame, catalog reads), which would share the CPU
        val assets = context.assets
        fun bytes(name: String) = assets.open("$DIR/$name").use { it.readBytes() }
        val snpReport = bytes("turin-with-chain.scale").joinToString("") { "%02x".format(it) }
        val snpCrl = bytes("turin.crl")
        val quote = bytes("tdx_quote")
        val collateral = String(bytes("tdx_quote_collateral.json"))
        Log.w(TAG, "[verifier-timing] start: $runs runs each, process ${android.os.Process.myPid()}")
        // Since #137's JavaScriptEngine change (design docs/JSENGINE_VERIFIER_DESIGN.md, Pixel item P1) there is no separate load: the
        // first call of each module is the cold number, and it includes everything a verify after a fresh process pays when no warm-up
        // ran: the sandbox connect (once per process), the module's isolate, the pinned glue, the wasm probe, the module's compile and
        // its two self-test vectors. Each line names the WebView that ran it.
        val webView = android.webkit.WebView.getCurrentWebViewPackage()
        val load = "in the first call (WebView ${webView?.packageName} ${webView?.versionName})"
        Log.w(TAG, "[verifier-timing] load: $load")
        val snp = time("snp", "nearai-verify-snp", runs) {
            NearSdkVerifiers.snpTdx().verifySnpReport(checkNotNull(NearSdkVerifiers.snpTdx().prepare(snpReport).snpReport), SnpCollateral(snpCrl), TURIN_NOW, ai.teemoon.confidential.NearSdk.APP_TCB)
        }
        val dcap = time("dcap", "nearai-verify-dcap", runs) {
            check(NearSdkVerifiers.dcap().verify(quote, collateral, TDX_NOW).status == ai.teemoon.nearai.verifier.TcbStatus.UP_TO_DATE)
        }
        Log.w(TAG, "[verifier-timing] done: load $load; snp $snp; dcap $dcap")
    }

    /** [runs] timed calls of [call]; the summary: first call, and the median of the rest (the warm number). */
    private fun time(label: String, section: String, runs: Int, call: () -> Unit): String {
        val ms = ArrayList<Long>()
        for (i in 1..runs) {
            val t0 = System.nanoTime()
            Trace.beginSection(section)
            try {
                call()
            } catch (e: Throwable) {
                Log.w(TAG, "[verifier-timing] $label run $i/$runs FAILED: $e")
                return "FAILED ($e)"
            } finally {
                Trace.endSection()
            }
            val took = (System.nanoTime() - t0) / 1_000_000
            ms += took
            Log.w(TAG, "[verifier-timing] $label run $i/$runs: $took ms")
        }
        val warm = ms.drop(1).sorted()
        val median = if (warm.isEmpty()) "n/a" else "${warm[warm.size / 2]} ms"
        return "first ${ms[0]} ms, warm median $median (n=${warm.size})"
    }
}
