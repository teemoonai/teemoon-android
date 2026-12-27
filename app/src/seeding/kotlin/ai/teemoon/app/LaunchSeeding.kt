package ai.teemoon.app

// Android-only (no Swift source): MainActivity.onCreate's two seeding blocks, moved here verbatim (2026-12-06) so a store
// build compiles none of them. iOS compiles its --uitesting hooks out under DEBUG; this source set is Android's DEBUG.

import ai.teemoon.chat.ChatRepository
import ai.teemoon.inference.BraveWebSearchTool
import ai.teemoon.providers.LocalModelDownloader
import android.content.Intent
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The launch seeding (UiTestSeeding) as MainActivity calls it. This copy lives in `src/seeding`, compiled into the debug
 * build and the measured build types (benchmark, and the Baseline Profile plugin's nonMinifiedRelease / benchmarkRelease,
 * where BuildConfig.BENCHMARK_SEEDING arms it); every other variant, the store's `release` among them, compiles the no-op
 * in `src/seedingOff` (app/build.gradle.kts). So a store launch never reads the extras, and its dex holds neither their
 * keys nor UiTestSeeding — tools/check_release_seeds.py reads that from the APK / AAB.
 */
internal object LaunchSeeding {
    /** Once per launch (UiTestSeeding.consumeArm): the scripts' marker is spent by the launch it arms. */
    fun armed(activity: MainActivity, intent: Intent?): Boolean = UiTestSeeding.consumeArm(activity, intent)

    /** Whether the armed launch also carries the `uitesting` flag (MainActivity skips the live near.ai heal then). */
    fun uiTestingFlag(intent: Intent?): Boolean = intent?.extras?.getBoolean(UiTestSeeding.EXTRA_FLAG) == true

    /** AppState's session reads its trust seeds here: the seeding build's writable ones (UiTestTrustSeeds). */
    val trustSeeds: ai.teemoon.confidential.TrustSeedSource get() = UiTestTrustSeeds

    /** AppState.transportFor's seam for `seed_stream_reply`: the scripted reply that plays [text] back, no wire. */
    fun scriptedTransport(text: String): ai.teemoon.inference.GenerationTransport? = ScriptedReplyTransport(text)

    /** The seeding that runs before the chat repository exists: places, keys, network pins, a planted config. */
    fun beforeRepo(activity: MainActivity, app: AppState, intent: Intent?) {
        val extras = intent?.extras?.let { b -> b.keySet().associateWith { k -> @Suppress("DEPRECATION") b.get(k) } }.orEmpty()
        // near.ai's verifiers timed in this process (#137): on a thread of its own, whatever else the launch seeds
        (extras[UiTestSeeding.EXTRA_VERIFIER_TIMING] as? Int)?.let { VerifierTiming.start(activity, it) }
        // near.ai's /v1/models is a fixed body under ui-testing, never near.ai's real one (#100); the live suite keeps the real list
        UiTestModelsFixture.install(app.catalogStore, on = extras[UiTestSeeding.EXTRA_FLAG] == true && !UiTestSeeding.liveRun)
        UiTestSeeding.plan(extras)?.let { plan ->
            // Off the main thread, as iOS's `.task` is: five Keystore writes and the attestation refreshes they
            // trigger took the emulator past the input-dispatch deadline when run inline (ANR at launch, 2026-09-04).
            // The harness waits for the "[uitest] seeded" line before it drives the screen.
            val dir = File(activity.filesDir, UiTestSeeding.KEY_DIR)
            // A seeded launch starts the session from nothing: the AppState is the process's now, so the last
            // journey's verdicts, flags and attested context would otherwise carry into this one.
            UiTestTrustSeeds.clear()
            app.session.uiTestReset()
            // the session reads these through its TrustSeedSource (trustSeeds below); it has no settable seed (1.2.0 audit)
            UiTestTrustSeeds.seededDegraded = plan.attestation == "degraded"
            UiTestTrustSeeds.plantsPendingVerifier = plan.attestation == "verifyingPending"
            UiTestTrustSeeds.verdict = UiTestTrustSeeds.verdictOf(plan.attestation)
            // before the seeded places refresh: the recorded near.ai record, or (absent) the app's own seams again
            TrustReplaySeeding.apply(extras[UiTestSeeding.EXTRA_TRUST_REPLAY] as? String)
            app.session.trustSeedsChanged()
            (extras[UiTestSeeding.EXTRA_MODEL_HOST] as? String)?.takeIf { it.isNotBlank() }?.let { LocalModelDownloader.hostOverride = it }
            (extras[UiTestSeeding.EXTRA_MOBILE_DATA] as? Boolean)?.let { app.network.uiTestOverrideMobileData(it) }   // before any place is selected, so the first refresh sees it
            // every seeded launch sets it, so one journey's offline path never carries into the next in this process
            app.network.uiTestOverrideSatisfied(if (extras[UiTestSeeding.EXTRA_OFFLINE] == true) false else null)
            // seed_config: the planted file is the whole world — synchronous, so the first frame already shows the problem
            val planted = (extras[UiTestSeeding.EXTRA_CONFIG] as? String)?.takeIf { it.isNotBlank() }
            if (planted != null) {
                app.uiTestReloadConfig { f -> Log.w("teemoon", "[uitest] seeded: config $planted " + (if (UiTestSeeding.plantConfig(planted, f)) "planted" else "unknown")) }
            } else app.uiTestClearConfigNotices()
            if (planted == null) CoroutineScope(Dispatchers.IO).launch {
                val log = UiTestSeeding.apply(plan, app.providerStore, key = { UiTestSeeding.readKey(dir, it) }, setBraveKey = app::setBraveKey, setGroundingEnabled = app::setGroundingEnabled,
                    installedLocal = { app.localCatalog.firstOrNull(app.localStorage::isInstalled) }) +
                    // seed_download: the general bundle through the app's own downloader (onInstalled then equips it)
                    (if (plan.download) { val m = app.localCatalog.first(); if (app.localStorage.isInstalled(m)) listOf("download: ${m.id} already installed") else { app.localDownloads.start(m); listOf("download started: ${m.id}") } } else emptyList()) + listOfNotNull(plan.attestation?.let { "attestation $it" })
                if (plan.localKind == "ollama" && plan.localEndpoint != null) app.seedServerKind("uitest-local", ai.teemoon.providers.ServerKind.OLLAMA)
                Log.w("teemoon", "[uitest] seeded: " + log.joinToString("; ") + (plan.localKind?.let { "; local kind $it" } ?: ""))
            }
        }
    }

    /**
     * The empty store of a seeded launch, wiped as settings' "delete all chats" does it: the chats still open are told first, and
     * the held-send state goes with the chats. The process's one AppState outlives a journey, and a wipe under the last one's
     * open chat left every later journey reading "held questions can't be read on this phone", with web search off (1.2.2).
     */
    internal fun freshStore(app: AppState, repo: ChatRepository) {
        app.openChats.values.forEach { it.threadDeleted() }
        runBlocking { repo.deleteAll() }
        app.heldSends.afterDeleteAll(wiping = app.heldSends.markedRows().keys, survivors = emptySet())
    }

    /** The seeding that needs the repository: store wipes, fixtures, pinned settings. Returns the `seed_route` to open on. */
    fun afterRepo(activity: MainActivity, app: AppState, repo: ChatRepository, intent: Intent?): Route? {
        var route: Route? = null
        val extras = intent?.extras?.let { b -> b.keySet().associateWith { k -> @Suppress("DEPRECATION") b.get(k) } }.orEmpty()
        // `-scrollTrace`: the transcript's geometry trace, debuggable builds only (ScrollTrace.kt)
        if (extras["scroll_trace"] == true) ScrollTraceFile.enable(activity)
        // `--es seed_route <encoded>`: open straight onto one screen, for the crawl. Debuggable builds only,
        // and only a string RouteCodec already knows how to decode — it is the same codec the app restores
        // itself with after process death, so a route the crawl can reach is a route the app can restore.
        (extras["seed_route"] as? String)?.takeIf { it.isNotBlank() }?.let { route = RouteCodec.decode(it) }
        // A journey starts from an empty store, as a fresh install would; synchronous so the first frame never sees the old threads.
        if (extras[UiTestSeeding.EXTRA_FLAG] == true && extras[UiTestSeeding.EXTRA_NO_BRAVE_KEY] == true) { app.setBraveKey(""); app.setGroundingEnabled(false) }
        // Set either way, as every other seeded setting is: a journey on a phone whose owner keeps developer mode on
        // drew the debug card under every reply, and seven of its twelve step goldens drifted (Pixel, 2026-09-24).
        if (extras[UiTestSeeding.EXTRA_FLAG] == true) app.setDeveloperMode(extras[UiTestSeeding.EXTRA_DEVELOPER] == true)
        if (extras[UiTestSeeding.EXTRA_FLAG] == true && extras[UiTestSeeding.EXTRA_FRESH_STORE] == true) {
            freshStore(app, repo)
            // a fresh store is a fresh install: on iOS every --uitesting launch is a new process, so the session's
            // remembered list search (ChatListSearchMemory) is empty; here the journeys share one, and a search
            // journey's "lighthouse" stood in the chats sheet of every later one ("no results", 2026-10-06)
            app.listSearchMemory.query = ""
        }
        // the phone's free memory, pinned for the get section: the first-run journeys failed on the user's own phone
        // whenever its other apps left under ~4 GB free (the start-here card offers only a model that fits)
        if (extras[UiTestSeeding.EXTRA_FLAG] == true) {
            app.uiTestAvailableMB = (extras[UiTestSeeding.EXTRA_AVAILABLE_MB] as? Int)
            app.uiTestTotalBytes = (extras[UiTestSeeding.EXTRA_RAM_GB] as? Int)?.let { it * 1_073_741_824L }
            // set either way, so one journey's answer never carries into the next: no key check of this launch reaches a provider (UiTestKeyWire)
            app.uiTestProbeCatalog = UiTestKeyWire.catalog(ai.teemoon.providers.AddEditProviderModel.liveCatalog(), extras[UiTestSeeding.EXTRA_NEAR_KEY_CHECK] as? Int, liveRun = UiTestSeeding.liveRun)
        }
        // set either way, as above: one seeded launch's scripted reply must not answer the next launch's turns
        if (extras[UiTestSeeding.EXTRA_FLAG] == true) app.uiTestScriptedReply = StreamingReplyFixture.MARKDOWN.takeIf { extras[UiTestSeeding.EXTRA_STREAM_REPLY] == true }
        // Behind the uitesting flag like every other seed: it was read on the debuggable check alone, so any app could
        // point a debug build's Brave key and the model's queries at its own host (the local audit, 2026-10-13).
        // The flag is consistency, not a barrier — a caller can set it too. Debug builds live on test devices and
        // the e2e app is uninstalled after its run (tools/journey_goldens.sh); that is what keeps this off a phone.
        if (extras[UiTestSeeding.EXTRA_FLAG] == true)
            (extras[UiTestSeeding.EXTRA_BRAVE_ENDPOINT] as? String)?.takeIf { it.isNotBlank() }?.let { BraveWebSearchTool.endpoint = it }
        val seedPlan = UiTestSeeding.plan(extras)
        // seed_incident / seed_audits_index: the fixed audits index before the first frame (set either way, so one launch's incident never carries
        // into the next), its chats on IO after the fresh store's wipe above
        if (extras[UiTestSeeding.EXTRA_FLAG] == true) {
            val incident = extras[UiTestSeeding.EXTRA_INCIDENT] == true
            UiTestSeeding.seedIncidentIndex(incident, System.currentTimeMillis())
            // seed_audits_index: a committed index in place of the fetched one (no incident, or one), unless seed_incident set its own
            if (!incident) UiTestSeeding.seedAuditsIndex((extras[UiTestSeeding.EXTRA_AUDITS_INDEX] as? String)?.takeIf { it.isNotBlank() })
            (extras[UiTestSeeding.EXTRA_INCIDENT_THREADS_AT] as? String)?.takeIf { it.isNotBlank() && !incident }?.let { day ->
                val first = java.time.LocalDate.parse(day)
                CoroutineScope(Dispatchers.IO).launch { Log.w("teemoon", "[uitest] " + UiTestSeeding.seedIncidentThreads(repo, System.currentTimeMillis(), first)) }
            }
            if (incident) CoroutineScope(Dispatchers.IO).launch { Log.w("teemoon", "[uitest] " + UiTestSeeding.seedIncidentThreads(repo, System.currentTimeMillis())) }
        }
        // UITestStoreSeeding: the long thread WINS and returns — it is the scroll fixture, where the whole
        // question is how much transcript there is, and the design fixtures beside it would change the answer.
        if (seedPlan?.longThread != null) {
            CoroutineScope(Dispatchers.IO).launch { Log.w("teemoon", "[uitest] " + UiTestSeeding.seedLongThread(repo, seedPlan.longThread, seedPlan.longThreadRich, seedPlan.longThreadLinks)) }
        } else if (seedPlan?.threads == true) {
            CoroutineScope(Dispatchers.IO).launch { Log.w("teemoon", "[uitest] " + UiTestSeeding.seedFixtureThreads(repo)) }
        }
        // beside either: the macrobenchmark's list fixture (UiTestSeeding.seedManyThreads), older than the long thread
        seedPlan?.manyThreads?.let { n -> CoroutineScope(Dispatchers.IO).launch { Log.w("teemoon", "[uitest] " + UiTestSeeding.seedManyThreads(repo, n)) } }
        return route
    }
}
