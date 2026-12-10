package ai.teemoon.app

// android-only: the send glide (2026-12-06). The maintainer saw a stutter on iOS as a send's scroll glide (ChatScreen's pin: the prompt
// travels to the top, animateScrollBy over 0.40 s) overlapped the near.ai trust work the send starts (prepareTurn →
// refreshAttestationIfStale → the record, DCAP, (a)/(b)/(c)'s compose files, the model layer's parse). On Android the session's
// scope is the main thread: the scopes' derivation (fromDcap: tcb_info, the boot-log replay, the binding check, per enclave) ran
// on it at each read after a change, each of (c)'s ~99 files was its own change, and the model layer's ~50 KB YAML was parsed on
// it. ConfidentialSessionTest holds the mechanism on the JVM (aComposeFilePassIsAFewChangesAndNoReadDerivesTheScopes,
// theScopesAndTheModelLayerParseRunOffTheMainThread); this measures the frames on a device.
//
// Two arms, five sends each, one near.ai thread seeded with a stand-in key, the scripted reply (seed_stream_reply) and the
// verdict forced OK (seed_attestation=ok), so nothing reaches a network host and nothing asks:
// - stubbed: seed_trust_replay=stub — each send refetches a record with no GPU node report: no trust scope, no compose files;
// - active: seed_trust_replay=active — each send refetches the recorded gpu04 report (fixtures/nearai-trust), the manager's DCAP
//   pass binds its log, and (c) fetches the recorded compose files (8 ms each) while the glide runs.
// Gate: pooled over the five sends, the active arm's slow UI-thread frames at most the stubbed arm's + [SLOW_UI_MARGIN], and its
// janky share within [JANKY_MARGIN_POINTS] points of the stubbed arm's. Numbers in logcat (tag teemoon, "[sendglide]") and in the
// e2e app's files dir (sendglide/).
//
// Phone-safe: the e2e app only (the instrumentation's own package), every input after a check that it is in front, no system
// back or home, no links, and no settings changes: with the window animations off (Gradle's animationsDisabled, or the phone's
// own setting) the glide is one frame and nothing is measured, so the test is skipped then rather than turning them on.
//
// Run (the Pixel's e2e app, or the AVD):
//   ./gradlew --no-daemon :app:connectedDebugAndroidTest -Pteemoon.e2eId=true \
//     -Pandroid.testInstrumentationRunnerArguments.class=ai.teemoon.app.SendGlideJankTest
// connectedAndroidTest turns animations off only with testOptions.animationsDisabled; with it on, run the installed APKs through
//   adb shell am instrument -w -e class ai.teemoon.app.SendGlideJankTest ai.teemoon.e2e.test/ai.teemoon.app.TeemoonTestRunner
// (no --no-window-animation).
// The release-like build (not debuggable, as the store build; its build type arms the seeding, BENCHMARK_SEEDING): build with
//   ./gradlew --no-daemon :app:assembleBenchmark :app:assembleBenchmarkAndroidTest -Pteemoon.testRelease=true -Pteemoon.e2eId=true
// (app/build/outputs/apk/benchmark and androidTest/benchmark, installed as ai.teemoon.e2e / ai.teemoon.e2e.test) and run the same
// `am instrument` line. Timings come from that build; `-e stallwatch true` adds the main-thread watch (MainStallWatch), which
// costs frames itself.

import androidx.compose.ui.geometry.Offset
import android.content.Intent
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SendGlideJankTest : RealClockDriver() {
    private val out = File(ctx.getExternalFilesDir(null), "sendglide").apply { deleteRecursively(); mkdirs() }
    private val keyFile = File(File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }, ".NEAR_AI_API_KEY")
    private var keyWas: String? = null

    /** The recorded inputs, from the test APK's assets (the confidential JVM suite's fixtures/nearai-trust). */
    private fun fixture(): TrustReplaySeeding.Fixture {
        val assets = inst.context.assets
        fun text(path: String) = assets.open(path).bufferedReader().use { it.readText() }
        val root = "fixtures/nearai-trust"
        val report = Json.parseToJsonElement(text("$root/glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")).jsonObject
        val nonce = Json.parseToJsonElement(text("$root/expected.json")).jsonObject.getValue("request_nonce_sent").jsonPrimitive.content
        // compose-files/<commit>/<file>: keyed "<commit>/<file>", as the raw URL ends
        val files = HashMap<String, ByteArray>()
        fun walk(dir: String, rel: String) {
            val kids = assets.list(dir).orEmpty()
            if (kids.isEmpty()) { files[rel] = assets.open(dir).use { it.readBytes() }; return }
            kids.forEach { walk("$dir/$it", if (rel.isEmpty()) it else "$rel/$it") }
        }
        walk("$root/compose-files", "")
        return TrustReplaySeeding.Fixture(report, nonce, files, runCatching { text("fixtures/glm53flash_compose.yaml") }.getOrNull())
    }

    private fun intent(replay: String) = Intent(ctx, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra(UiTestSeeding.EXTRA_FLAG, true)
        putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
        putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
        putExtra(UiTestSeeding.EXTRA_PRESETS, "nearai")
        putExtra(UiTestSeeding.EXTRA_ATTESTATION, "ok")
        putExtra(UiTestSeeding.EXTRA_STREAM_REPLY, true)
        putExtra(UiTestSeeding.EXTRA_TRUST_REPLAY, replay)
    }

    private fun session() = (ctx.applicationContext as TeemoonApplication).state!!.session
    private fun <T> onMain(read: () -> T): T { var r: Result<T>? = null; inst.runOnMainSync { r = runCatching(read) }; return r!!.getOrThrow() }

    @After fun putBack() {
        // the replay's seams off the session and the app's provenance service back; the stand-in key file as found
        runCatching { onMain { TrustReplaySeeding.apply(null) } }
        TrustReplaySeeding.fixture = null
        runCatching { if (keyWas == null) keyFile.delete() else keyFile.writeText(keyWas!!) }
    }

    /** One arm: a fresh near.ai thread, [SENDS] sends, each measured from just before the tap to the reply's end. */
    private fun arm(replay: String): List<JumpCharacterJankTest.Jank> {
        scenario?.close(); scenario = null
        scenario = ActivityScenario.launch(intent(replay))
        waitFor("the chat did not open ($replay)", 30_000) { byTag("chat.composer") }
        // seed_stream_reply plays StreamingReplyFixture.MARKDOWN: ~6,000 characters, ~1,550 partials 33 ms apart, ~50 s of
        // streaming before the renderer's own time (StreamingReplyBenchmark waits 180 s for it). Each send here measures
        // MEASURE_MS and settles SETTLE_MS, so the next send met a reply still streaming ("send 3: the previous reply never
        // finished", Pixel 2026-12-07). The same transport with a short text: it ends inside the measure-and-settle window.
        onMain { (ctx.applicationContext as TeemoonApplication).state!!.uiTestScriptedReply = StreamingReplyFixture.MARKDOWN.take(REPLY_CHARS) }
        // the replayed record landed (and, active, (a) bound its log): otherwise the arm measures nothing
        val end = android.os.SystemClock.uptimeMillis() + 20_000
        while (onMain { session().attestation } == null) { assertTrue("no record was replayed ($replay)", android.os.SystemClock.uptimeMillis() < end); Thread.sleep(100) }
        Thread.sleep(1_500)
        if (replay == "active") assertTrue("the active arm's log never bound: no compose-file work to measure",
            onMain { session().nearScope?.deployLogBinding } == ai.teemoon.confidential.DeployLogBinding.Bound)
        val per = ArrayList<JumpCharacterJankTest.Jank>()
        repeat(SENDS) { i ->
            // the previous reply must be over (the composer shows stop while it streams, send only when idle)
            waitFor("send ${i + 1}: the previous reply never finished", 60_000) { if (byTag("chat.stop") == null) Offset.Zero else null }
            Thread.sleep(500)
            assertE2eInFront(); tap(waitFor("no composer") { byTag("chat.composer") }); Thread.sleep(400)
            "glide ${i + 1}".forEach { assertE2eInFront(); typeChar(it) }
            Thread.sleep(400)
            val send = waitFor("no send button (send ${i + 1}, stop=${byTag("chat.stop") != null})", 15_000) { byTag("chat.send") }
            assertE2eInFront()
            shell("dumpsys gfxinfo $pkg reset")
            Thread.sleep(200)
            // what holds the main thread, with `-e stallwatch true` only (MainStallWatch: every main message over 50 ms, its target
            // and callback, and its most common sampled stack, tag teemoon "[stall]", sendglide/<arm>-<n>-stalls.txt). Off by
            // default: the sampler stops the main thread to read its stack every 20 ms and the Looper's printer formats every
            // message, so a watched run is not a timing run (the Pixel at fe582c1d: the stub arm 0.05% janky unwatched, 8.81% watched).
            val watch = if (STALL_WATCH) MainStallWatch(File(out, "$replay-${i + 1}-stalls.txt")).also { it.start() } else null
            tap(send)
            try { Thread.sleep(MEASURE_MS) } finally { watch?.stop() }   // the refetch, the glide (0.40 s), the trust work behind it and the scripted reply
            watch?.let { Log.w(TAG, "[stall] $replay send ${i + 1}/$SENDS: ${it.stalls.size} main messages over 50 ms") }
            val stats = shell("dumpsys gfxinfo $pkg framestats")
            val jank = JumpCharacterJankTest.Jank.parse(stats); per += jank
            File(out, "$replay-${i + 1}.txt").writeText(stats)
            Log.w(TAG, "[sendglide] $replay send ${i + 1}/$SENDS: $jank")
            Thread.sleep(SETTLE_MS)
        }
        return per
    }

    private fun pooled(per: List<JumpCharacterJankTest.Jank>): Triple<Int, Int, Double> {
        val frames = per.sumOf { it.total }; val janky = per.sumOf { it.janky }
        return Triple(frames, per.sumOf { it.slowUi }, 100.0 * janky / maxOf(frames, 1))
    }

    @Test fun theNearTrustWorkDoesNotStutterTheSendGlide() {
        val scale = shell("settings get global animator_duration_scale").trim()
        assumeTrue("window animations are off (animator_duration_scale=$scale): the glide is one frame; run without --no-window-animation", scale != "0" && scale != "0.0")
        keyWas = keyFile.takeIf { it.isFile }?.readText()
        keyFile.writeText("uitest-near-key")   // a stand-in: the replay never sends it anywhere
        TrustReplaySeeding.fixture = fixture()
        val stubbed = arm("stub")
        val active = arm("active")
        val (sf, ss, sj) = pooled(stubbed); val (af, aS, aj) = pooled(active)
        fun f(d: Double) = "%.2f".format(java.util.Locale.US, d)
        val summary = "stubbed frames=$sf slowUI=$ss janky=${f(sj)}%; active frames=$af slowUI=$aS janky=${f(aj)}%"
        File(out, "summary.txt").writeText(summary)
        Log.w(TAG, "[sendglide] pooled over $SENDS sends each: $summary")
        assertTrue("too few frames to measure: $summary", sf >= SENDS * MIN_FRAMES_PER_SEND && af >= SENDS * MIN_FRAMES_PER_SEND)
        assertTrue("the trust work stuttered the send: $summary (active slow UI-thread frames at most stubbed + $SLOW_UI_MARGIN)", aS <= ss + SLOW_UI_MARGIN)
        assertTrue("the trust work stuttered the send: $summary (active janky within $JANKY_MARGIN_POINTS points of stubbed)", aj <= sj + JANKY_MARGIN_POINTS)
    }

    companion object {
        /** `-e stallwatch true`: watch the main thread (MainStallWatch) in both arms; never for the timings. */
        val STALL_WATCH: Boolean get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("stallwatch") == "true"
        const val SENDS = 5
        const val MEASURE_MS = 3_000L
        const val SETTLE_MS = 2_500L
        /** The scripted reply's length: ~93 partials, ~3 s at 33 ms apart, so it ends inside MEASURE_MS + SETTLE_MS. */
        const val REPLY_CHARS = 360
        const val SLOW_UI_MARGIN = 1
        const val JANKY_MARGIN_POINTS = 10.0
        const val MIN_FRAMES_PER_SEND = 10
    }
}
