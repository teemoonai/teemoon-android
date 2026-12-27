// ports: teemoon/Confidential/ConfidentialSession+Refresh.swift (iOS port pending (1.2.2); backlog #78 cause 2: Services.reloadDirectory is the shared EndpointDirectory.reload; re-verify is session.reverify())
// ports: teemoon/Providers/ProviderStore.swift (iOS v1.3.0; backlog #10 part 2: the last-passing store, dropped with its provider's host; the typed verifier seams)
// ports: teemoon/Views/Chat/ChatView.swift (iOS v1.3.0; 1.1.2: retryVerification, the send ask's retry rides a refetch already in flight)
package ai.teemoon.app

import android.content.Context
import ai.teemoon.chat.ChatDao
import ai.teemoon.chat.search.ChatSearchResult
import ai.teemoon.chat.search.ChatSearchService
import ai.teemoon.chat.search.RoomChatSearchSource
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapService
import ai.teemoon.confidential.FileProvenanceCacheStore
import ai.teemoon.confidential.IncidentFirstSeen
import ai.teemoon.confidential.TlsAttestationVerifier
import ai.teemoon.confidential.ProvenanceService
import ai.teemoon.providers.ConfigLoad
import ai.teemoon.providers.ConfigStore
import ai.teemoon.providers.DiskLane
import ai.teemoon.providers.AndroidKeystoreCipher
import ai.teemoon.providers.Keystore
import ai.teemoon.providers.OllamaDownloadCenter
import ai.teemoon.providers.Provider
import ai.teemoon.providers.LocalMemory
import ai.teemoon.providers.LocalModelStorage
import ai.teemoon.providers.LocalModelDownloader
import ai.teemoon.providers.LocalModel
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.ModelCatalog
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.LiveCatalogStore
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.WhereProviderPresentation
import ai.teemoon.providers.WhereLocality
import ai.teemoon.providers.WhereGetPolicy
import ai.teemoon.providers.ServerKind
import ai.teemoon.providers.FirstSendKindProbe
import ai.teemoon.providers.OllamaAdapter
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.HomeServerProbe
import ai.teemoon.providers.Equipped
import ai.teemoon.providers.ProviderCredentials
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.ProviderHealing
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.ModelCapabilities
import ai.teemoon.providers.ProviderRecents
import ai.teemoon.providers.unequipping
import ai.teemoon.providers.WhereRecentEntry
import ai.teemoon.providers.fromCapabilitySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import ai.teemoon.chat.search.ChatListSearchMemory
import ai.teemoon.chat.search.TranscriptDeepLink
import ai.teemoon.confidential.AttestationService
import ai.teemoon.confidential.TeeContext
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LiteRTTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.LocalEngineCache
import ai.teemoon.inference.LocalEngineResidency
import ai.teemoon.inference.LocalGenerationGate
import ai.teemoon.inference.LocalInferenceError
import ai.teemoon.inference.OpenAiTransport
import ai.teemoon.inference.ReasoningControl
import ai.teemoon.inference.ReasoningEffort
import ai.teemoon.inference.StreamCallbacks
import ai.teemoon.ondevice.LiteRtLmEngineFactory
import ai.teemoon.ondevice.NpuDispatch
import ai.teemoon.providers.CellularDownloadRequest
import ai.teemoon.providers.DownloadNetwork
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalWarmUpPolicy
import ai.teemoon.providers.ModelBrowserDoor
import android.app.ActivityManager
import android.os.Build
import android.util.Log
import ai.teemoon.chat.ThreadActivity

/**
 * The five roots iOS builds in teemoonApp and passes with .environment(...) are
 * built here instead and passed through CompositionLocals. No DI framework: the
 * object graph is small and a framework adds audit surface for nothing (§3).
 */
/**
 * Whether this app's last process ended to the OS's low-memory killer (ApplicationExitInfo.REASON_LOW_MEMORY;
 * PhoneImageLedger.onLaunch).
 */
private fun lastExitWasLowMemory(context: Context): Boolean =
    runCatching {
        context.getSystemService(android.app.ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()?.reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY
    }.getOrDefault(false)

/**
 * [keyCipher] is the Keystore's master cipher; a Robolectric test passes its own (the JVM has no AndroidKeyStore).
 * [scope] runs AppState's own coroutines, on Main: the app's lives as long as the process (one AppState per process); a
 * test that builds one passes a scope it ends and drains itself, so no coroutine of it resumes on Main inside a later test.
 */
class AppState(context: Context, dao: ChatDao? = null, keyCipher: ai.teemoon.providers.SecretCipher = AndroidKeystoreCipher(),
               private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
               /** Whether a message may wait for its download: the switch, always, in the app; the held send's own tests turn it on. */
               mayHoldSends: Boolean = FirstRunRedesign.ON) {

    init { if (isDebugBuild) DiskLane.log = { Log.w("teemoon", it) } }
    private val configFile = File(context.filesDir, "providers.json")
    /**
     * The stores' file work, off the main thread (1.2.2, DiskLane; the device tests' MainThreadDiskGuard fails a run on any
     * of it): one ordered thread each for the launch's reads, the config, the model lists, the keys and the model files.
     */
    private val launchDisk = DiskLane.ordered("teemoon-launch")
    // What the launch needs from the framework's own directories, asked OFF the main thread before anything below uses it.
    // The first getSharedPreferences of a name, and every noBackupFilesDir or getDatabasePath, checks a directory on the
    // caller's thread: the disk work that failed every device test from Clipboard.onProcessStart. The launch waits for
    // these (they are over in a few file checks), then opens both preference files by name from memory and builds its
    // paths from the directories kept here.
    private class LaunchDirs(val noBackup: File, val searchDb: File)
    private val dirs = launchDisk.start {
        context.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE); context.getSharedPreferences("incident-first-seen", Context.MODE_PRIVATE)
        LaunchDirs(context.noBackupFilesDir, context.getDatabasePath("teemoon-chat.db"))
    }.get()
    private val configDisk = DiskLane.ordered("teemoon-config")
    private val catalogDisk = DiskLane.ordered("teemoon-lists")
    private val store = ConfigStore(configFile, disk = configDisk)
    /** The config and the lists are on disk when this returns: MainActivity.onStop calls it, so a save made just before the app was left is not lost with the process. */
    fun flushStores() { configDisk.flush(); catalogDisk.flush() }

    /** Provider API keys: AES-GCM under an Android Keystore master key, one file per endpoint account. */
    private val keyDisk = DiskLane.ordered("teemoon-keys")
    private val keystore = Keystore(File(context.filesDir, "keys"), keyCipher, disk = keyDisk)
    val credentials = ProviderCredentials(keystore, { _providers.value }, disk = keyDisk)
        // the where sheet finds saved lists by scope, keys unopened; read when called (catalogStore is declared below)
        .also { it.scopeOf = { key -> catalogStore.scopeOf(key) } }
    // every key the app holds, for the debug copy path: a header carrying one is masked whatever its name
    // each chat's provider routing id: HMAC under a per-install Keystore key, stable across relaunches (iOS)
    init { ai.teemoon.inference.SessionAffinity.keyedMac = ai.teemoon.providers.androidKeystoreHmac() }
    init { DebugHeaderRedaction.storedSecrets = { _providers.value.map { credentials.credential(it) }.filter { it.isNotBlank() } + listOfNotNull(braveKey()) } }

    /**
     * Chat search: the FTS5 sidecar beside the Room database. Hardening on
     * Android is the manifest's allowBackup=false + data_extraction_rules, which
     * cover the whole app-private data dir; the callback is where a per-file
     * step would go if one were ever needed.
     */
    val search = ChatSearchService(scope, log = { Log.w("teemoon", it) })

    /** Importing another app's chats (Settings → chats): app-level so an import outlives the screen and a rotation. */
    val chatImport = ChatImportRunner()

    /** The chat list's single delete (ChatDeletion): app-level so a delete under way outlives the screen and a rotation. */
    private val pendingDeletes = PendingDeletes(File(context.filesDir, "pending-deletes"), disk = launchDisk)
    val chatDeletion = ChatDeletion(scope, pending = pendingDeletes)

    /** In-flight server-side Ollama pulls; app-level so a download outlives the sheet. Mutates on Main, as iOS does. */
    val downloads = OllamaDownloadCenter(scope)

    /** Delete all, new chat and a search hit's landing, off the main thread (ChatStoreWork, 1.2.2): app-level so the work outlives a rotation. */
    val chatStoreWork = ChatStoreWork(scope, pending = pendingDeletes)

    private val _providers = MutableStateFlow<List<Provider>>(emptyList())
    val providers: StateFlow<List<Provider>> = _providers.asStateFlow()

    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId.asStateFlow()

    /** Non-null when the config was unreadable — surfaced, never swallowed. */
    private val _configProblem = MutableStateFlow<String?>(null)
    val configProblem: StateFlow<String?> = _configProblem.asStateFlow()

    val selected: Provider? get() = _providers.value.firstOrNull { it.id == _selectedId.value }

    private val log: (String) -> Unit = { Log.w("teemoon", it) }

    /** User preferences (iOS AppSettings) over SharedPreferences. */
    private val settingsPrefs: Prefs = object : Prefs {
        private val sp = context.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE)
        override fun getString(key: String) = sp.getString(key, null)
        override fun putString(key: String, value: String) { sp.edit().putString(key, value).apply() }
        override fun getBoolean(key: String) = if (sp.contains(key)) sp.getBoolean(key, false) else null
        override fun putBoolean(key: String, value: Boolean) { sp.edit().putBoolean(key, value).apply() }
        override fun getInt(key: String) = if (sp.contains(key)) sp.getInt(key, 0) else null
        override fun putInt(key: String, value: Int) { sp.edit().putInt(key, value).apply() }
    }
    val settings = AppSettings(settingsPrefs, log)

    /**
     * #65 4a: the app's one held-send machine (chat's HeldSendMachine). A question sent while its phone model downloads
     * waits in its chat. HELD is kept under the settings key [HeldSendMachine.KEY], but a relaunch mid-download does not
     * keep the download (DownloadService is NOT_STICKY): the new process finds no job and no file and ENDS the hold. Only a
     * hold whose file landed before the process went is released after a relaunch.
     * Read once, off the main thread, from here on (HeldSendDisk, its own lane); a look before that read lands waits for it.
     */
    val heldSends = ai.teemoon.chat.HeldSendMachine(
        HeldSendDisk(context.filesDir, context.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE), DiskLane.ordered("teemoon-held"), log), mayHold = mayHoldSends
    ).also { machine ->
        // I3 (the write-id round): the latch writes a look may make (a roll-forward) are confined to Main in every build
        machine.onMain = { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() }
        // I3: every read and write of the held-send key is on Main; one that is not is refused, the store reads unreadable for
        // this process, and it is logged once (HeldSendMachine.confined) — the same in every build
        machine.log = { line -> log(line) }
    }

    /**
     * Chats whose delete was TAPPED, landed or not (pm's parity round, 2026-12-18): every send guard of a chat reads it
     * (ChatViewModel.isDeleted), so a view model built after the tap sends nothing either. A failed delete takes its id out.
     */
    val deletingThreads: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * The "tidied up" notice for the Where sheet ("teemoon merged one duplicate setup — …", a retired model's move). It waits on disk
     * until dismissed (iOS keeps it in teemoon-pending-notice.txt), so a heal at launch is not lost to a kill before the sheet opens.
     * Declared here, before the init block's heal(): a property below it was still null when the launch heal wrote it, and the
     * launch crashed on the first notice.
     */
    private val pendingNotice = PendingNotice(settingsPrefs)
    private val _mergeNotice = MutableStateFlow(pendingNotice.read())
    val mergeNotice: StateFlow<String?> = _mergeNotice.asStateFlow()
    private fun addMergeNotice(text: String?) { if (!text.isNullOrEmpty()) setMergeNotice(listOfNotNull(_mergeNotice.value, text).joinToString(" ")) }
    private fun setMergeNotice(text: String?) { _mergeNotice.value = text; pendingNotice.write(text) }
    // Developer mode's reasoning level per model, read by the transport per request (ReasoningLevel.chooser).
    init { ai.teemoon.inference.ReasoningLevel.chooser = settings::chosenReasoningLevel }
    /**
     * IMAGES.md §4b (the maintainer 2026-11-12, run time): the most memory this app has seen free here, and the phone models
     * whose image turn the OS killed — read at launch, where a turn still marked in flight is a kill.
     */
    /** Which near.ai incidents' one-time sheet this device has seen (1.1.2, the maintainer's pick "B + lock tweak"): a settings key per incident. */
    val incidentSheets = IncidentSheetSeen(settingsPrefs)
    /** Which near.ai incident cards' X this device has tapped (backlog #60): a settings key per record revision; the card alone reads it. */
    val incidentCards = IncidentCardDismissal(settingsPrefs)
    val phoneImages = ai.teemoon.app.imaging.PhoneImageLedger(settingsPrefs).also { it.onLaunch(lowMemoryKill = lastExitWasLowMemory(context)) }
    private val _developerMode = MutableStateFlow(false)
    val developerMode: StateFlow<Boolean> = _developerMode.asStateFlow()
    fun setDeveloperMode(on: Boolean) { settings.developerModeEnabled = on; _developerMode.value = on }
    private val _groundingEnabled = MutableStateFlow(false)
    val groundingEnabled: StateFlow<Boolean> = _groundingEnabled.asStateFlow()
    fun setGroundingEnabled(on: Boolean) { settings.braveGroundingEnabled = on; _groundingEnabled.value = on }

    init {
        // near.ai's modules run in V8 in Android's JavaScript sandbox (Jetpack JavaScriptEngine, WebView's isolated process; #137, the
        // maintainer's call 2026-12-20). Set once per process beside warmVerifiers; making it connects nothing (the first verify, or the
        // warm-up when a near.ai setup becomes active, does). A phone whose WebView cannot run it fails closed, under its own line.
        if (ai.teemoon.confidential.NearSdkVerifiers.engine == null)
            ai.teemoon.confidential.NearSdkVerifiers.engine = ai.teemoon.nearai.verifier.android.AndroidVerifierEngine.create(context)
    }

    init {
        // where a check's seconds go, in debug builds alone: hosts and durations (CheckTimes)
        if (isDebugBuild) with(ai.teemoon.confidential.CheckTimes) { log = this@AppState.log; clockMs = { android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime() } }
    }

    /**
     * near.ai's shared SDK (docs/SDK_ADOPTION.md): one environment per process over teemoon's own HTTP client, what it verified with kept in
     * noBackupFilesDir. The gateway's report, near.ai's list, the direct node's hardware and NVIDIA all go through it. AMD's key server for
     * SEV-SNP enclaves is switched on (1.2.2, the maintainer's call 2026-12-17). iOS port pending (1.2.2).
     */
    private val hardware = ai.teemoon.confidential.NearSdkHardware.at(dirs.noBackup, log) { android.os.SystemClock.elapsedRealtime() }
    init {
        ai.teemoon.confidential.AttestationService.snpHardware = hardware.amd
        ai.teemoon.confidential.AttestationService.reports = hardware.reports
        // a near.ai key is asked about on save only by a gateway these reports verified
        ai.teemoon.providers.NearKeyWire.planted = ai.teemoon.confidential.NearKeyCheck({ hardware.reports })
        // what 1.2.1 kept for these checks, never read again
        launchDisk.start { ai.teemoon.confidential.NearSdk.dropRetired(dirs.noBackup) }
    }

    /**
     * Real DCAP over Intel's own collateral, fetched and checked by near.ai's shared SDK ([hardware]);
     * NRAS and TLS attestation below complete the verifier fan-out.
     */
    private val dcap = DcapService(hardware.tdx, log)

    /**
     * The attestation session: the read gate, the verdict and THE send gate.
     * Re-attests whenever the active provider changes, as teemoonApp wires
     * `onActiveProviderChanged`.
     */
    /**
     * Item 1 (iOS, the maintainer approved 2026-11-18): the near.ai model ids a request went out sealed to, in the same
     * preferences file as the settings (iOS UserDefaults `nearai.sealedModels`) — ids only, and no Room change.
     */
    private val sealedModelStore = object : ai.teemoon.confidential.SealedModelStore {
        private val sp = context.getSharedPreferences(AppSettings.FILE, Context.MODE_PRIVATE)
        override fun read(): Set<String>? = sp.getStringSet(ai.teemoon.confidential.SealedModels.KEY, null)?.toSet()
        override fun write(ids: Set<String>?) { sp.edit().apply { if (ids == null) remove(ai.teemoon.confidential.SealedModels.KEY) else putStringSet(ai.teemoon.confidential.SealedModels.KEY, ids) }.apply() }
        // which setup each sealed request went through: "<setup id> <model id>" (1.2.2), same file, ids only
        override fun readSetups(): Set<String>? = sp.getStringSet(ai.teemoon.confidential.SealedModels.SETUPS_KEY, null)?.toSet()
        override fun writeSetups(entries: Set<String>?) { sp.edit().apply { if (entries == null) remove(ai.teemoon.confidential.SealedModels.SETUPS_KEY) else putStringSet(ai.teemoon.confidential.SealedModels.SETUPS_KEY, entries) }.apply() }
        // "send without encryption" answered on a near.ai Messages setup: "<setup id> <model id>" (R1, 2026-12-18), same file, ids only
        override fun readAccepted(): Set<String>? = sp.getStringSet(ai.teemoon.confidential.SealedModels.ACCEPTED_KEY, null)?.toSet()
        override fun writeAccepted(entries: Set<String>?) { sp.edit().apply { if (entries == null) remove(ai.teemoon.confidential.SealedModels.ACCEPTED_KEY) else putStringSet(ai.teemoon.confidential.SealedModels.ACCEPTED_KEY, entries) }.apply() }
    }
    /** The re-verify card's last passing records (iOS ProviderStore.lastPassing, 684ef588): written by the session, dropped with a provider. */
    private val lastPassing = ai.teemoon.confidential.LastPassingStore(
        ai.teemoon.confidential.LastPassingFile.OnDisk(File(dirs.noBackup, ai.teemoon.confidential.LastPassingStore.FILE_NAME)))
    val session = ConfidentialSession(scope, { selected }, credentialFor = ::credentialFor, sealedModels = ai.teemoon.confidential.SealedModels(sealedModelStore),
        // The fetcher logs through the app log (iOS: its os.Logger lines) — silent, a gateway leg that answered nothing
        // usable left no trace on a device where the same fetch worked from the JVM (2026-09-24).
        services = ConfidentialSession.Services(fetchRecord = AttestationService.recordFetcher(log = log),
            // backlog #78: a user re-verify, or a refetch of a record with no GPU-node report, asks near.ai's directory again first
            // near.ai's saved directory starts a check without waiting; read off the main thread (a fresh start reads the file)
            savedDirectBase = { model -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ai.teemoon.providers.EndpointDirectory.persistedBase(model) } },
            reloadDirectory = { ai.teemoon.providers.NearAIModelCatalog.endpointDirectory.reload() },
            directoryUnreached = { ai.teemoon.providers.NearAIModelCatalog.endpointDirectory.unreached },
            askDirectoryNow = { ai.teemoon.providers.NearAIModelCatalog.endpointDirectory.reload(now = true) },
            // near.ai's PUBLIC tier list, never with a key (iOS VerdictDeadline.publicTierList (iOS v1.3.0)): the verdict
            // waits on the tier, and a keyless or failed launch fetch left it unknown for 24 h
            fetchTiers = { selected?.let { catalogStore.refresh(it, apiKey = "", maxAgeMs = 0) != null } ?: false },
            // the typed verifiers (backlog #10 part 2): the session reads each one's `verification`, the verdict verify() gives, and keeps the
            // outcome for the re-verify card only
            checkDcap = { dcap.check(it) }, checkNras = { payload, nonce -> hardware.nvidia.check(payload, nonce) }, checkTls = { url -> tls.check(url) },
            nearFailures = hardware.failures,
            // the trust scopes' derivation and the model layer's parse, off the main thread (the send glide, 2026-12-06)
            offMainWork = kotlinx.coroutines.Dispatchers.Default,
            // near.ai's verifier modules loaded beside a near.ai setup's first fetch, not inside its first verify (#137): decides nothing
            // and NVIDIA's connection beside it, so the evidence can leave when near.ai's list lands
            warmVerifiers = { ai.teemoon.confidential.NearSdkVerifiers.warmUp(); hardware.nvidiaAhead() },
            // a record's age is read on this clock too: a wall clock set back does not make an old record young (docs/SDK_ADOPTION.md, N1)
            bootClockMs = { android.os.SystemClock.elapsedRealtime() },
            // backlog #108 round 4 (Android audit round 3, M1): a mismatch already found outlives the process. A small file of its own,
            // not Room and not in backups (as nearai-last-passing.json): per provider id and model, read before the first gate read
            knownMismatches = ai.teemoon.confidential.FileKnownMismatchStore(File(dirs.noBackup, ai.teemoon.confidential.FileKnownMismatchStore.FILE_NAME), log = log, disk = launchDisk)), warn = log,
        // the seeded verdict's only door: the seeding build's writable seeds, the store build's TrustSeedSource.None (1.2.0 audit)
        trustSeeds = LaunchSeeding.trustSeeds,
        // nearai-last-passing.json (pm approved): out of backups, as iOS's Application Support ProtectedFile; display only
        lastPassingStore = lastPassing)
    private val tls = TlsAttestationVerifier(log = log, failures = hardware.failures, quotes = hardware.tdx)

    /**
     * The one saved copy of every server's model list (iOS: `LiveCatalogStore.shared`,
     * under Application Support/ModelLists, excluded from backup — here
     * `noBackupFilesDir`, which is Android's name for the same promise). Counts,
     * browse rows, healing's model words and the trust ladder's encrypted picker all
     * read THIS, so they cannot disagree. teemoon ships no catalogue to fall back to.
     */
    val catalogStore = LiveCatalogStore(File(dirs.noBackup, "ModelLists"),
        list = { s, b, k, h -> ModelCatalog.liveCatalog(s, b, k, h, warn = { log("[catalog] $it") }) }, disk = catalogDisk)

    init {
        // near.ai's /endpoints, saved: the send path reads a model's direct host
        // synchronously (Provider.inferenceBaseUrl) before anything in this process
        // has fetched, so a cold launch must answer from disk — iOS keeps it in
        // UserDefaults. FIRST, before the session below attests anything.
        val directoryFile = EndpointDirectory.FileStore(File(context.filesDir, "endpoint-directory.json"), disk = launchDisk)
        EndpointDirectory.configurePersistence(directoryFile)
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(store = directoryFile)
        // Tiers next, and synchronously cheap: what a near.ai model is decides
        // whether the row claims encryption, and the id guess answers "own fleet"
        // for anything it has not seen (ContentView's .task, c3fb76d).
        catalogStore.seedNearAITiers()
        // The published source reviews ("fable miniaudit"): persisted so an offline launch still shows the last index
        // (iOS: UserDefaults), fetched when the trust sheet opens (TrustLadderView's .task). Never installed until
        // 2026-09-23 — every audit accessor answered null, so no miniaudit and no everyday audit line ever rendered.
        // Each incident's first load on this device starts its everyday month (the maintainer 2026-12-08, IncidentFirstSeen): installed before
        // the index loads, so the snapshot load of this launch records too. Prefs, never Room.
        IncidentFirstSeen.store = PrefsIncidentFirstSeenStore(context.getSharedPreferences("incident-first-seen", Context.MODE_PRIVATE))
        AuditIndex.shared = AuditIndex(store = FileAuditIndexStore(File(context.filesDir, "audit-index"), disk = launchDisk))
        // A digest's provenance is immutable: the attestation that verified is kept, out of backups, and verified again on each launch, so
        // GitHub's anonymous limit can't flip a verified image back to unknown and a changed file can't make one verified.
        ProvenanceService.default = ProvenanceService(ai.teemoon.confidential.ProvenanceVerifier(keys = hardware.sigstoreKeys), cache = FileProvenanceCacheStore(File(context.filesDir, "provenance-cache.json")),
            proofs = ai.teemoon.confidential.FileProvenanceProofStore(File(dirs.noBackup, ai.teemoon.confidential.FileProvenanceProofStore.DIRECTORY)), log = log)
        loadConfig()
        if (dao != null) {
            // #65 4a, the launch sweep (the maintainer's design call, 2026-12-19): the ONE place a held-send mark goes for its
            // row's absence — once, before any chat is open, so no store write of this process is queued. The ids are
            // captured first and the store read after: only a captured id the store doesn't have goes (a kill between a
            // row's delete and its forget). markedRows waits for the held-send state if it is still loading (HeldSendDisk),
            // it never suspends for it: a suspension here would let a question be marked before the capture, its row still queued.
            scope.launch(Dispatchers.Main) {
                val captured = heldSends.markedRows()
                if (captured.isEmpty()) return@launch
                val existing = runCatching {
                    kotlinx.coroutines.withContext(Dispatchers.IO) { captured.keys.associateWith { t -> dao.messages(t).mapTo(HashSet()) { it.id } } }
                }.getOrElse { log("[held] the launch sweep could not read the store: $it"); return@launch }   // nothing goes
                heldSends.dropOrphans(captured, existing)
            }
            search.configure(dirs.searchDb, isStoredInMemoryOnly = false) { }
            // The chats list sorts by last activity (1.2.2): a store written before puts each chat at its newest message's
            // time, once. A failure is logged and leaves the flag unset, so the next launch runs it again; the list keeps
            // its old order meanwhile, and no message is touched either way (ThreadActivity.BACKFILL_SQL).
            scope.launch(Dispatchers.IO) {
                runCatching { ThreadActivity.backfillOnce(dao, settings.threadActivityBackfill) }
                    .onFailure { log("[chats] last-activity pass failed, will run again next launch: $it") }
            }
            scope.launch {
                search.reconcile(RoomChatSearchSource(dao))
                kotlinx.coroutines.withContext(Dispatchers.IO) { search.rehardenIfNeeded { } }
            }
        }
        // No seed: an empty list is first run (iOS has no fixture either). The device scripts add the fixture server by url.
        heal()
        followCapabilities()
        _developerMode.value = settings.developerModeEnabled
        _groundingEnabled.value = settings.braveGroundingEnabled
        // Before this launch counts: a phone that has opened teemoon before is an upgrade from the dark-only builds and
        // keeps dark (AppSettings.settleAppearanceDefault); then the visit is counted.
        settings.recordLaunch()
        session.refreshAttestation()
        // the where sheet's key facts, read now and off the main thread rather than in its first frame, and again
        // whenever the list of places changes (a place added, seeded or healed): the next draw asks for the new row's
        scope.launch(Dispatchers.IO) { credentials.warm(_providers.value) }
        scope.launch { _providers.collect { credentials.refill() } }
        // free memory at launch counts toward this phone's image ceiling (PhoneImageLedger: the most seen)
        scope.launch(Dispatchers.IO) { availableMB() }
    }

    /**
     * Equipped capabilities follow each server's saved list (iOS, followCapabilities): once now — a list saved
     * before this ran is already newer than the rows — then on every list recorded.
     */
    private fun followCapabilities() {
        catalogStore.onRecorded = { provider, models -> scope.launch(Dispatchers.Main) { adoptCapabilities(models, provider.id) } }
        for (p in _providers.value) adoptCapabilities(catalogStore.models(p, browseCredential(p)), p.id)
    }

    /** [ConfigStore.adoptCapabilities], and the active model of that server: a fresh list rewrites what it can do. */
    internal fun adoptCapabilities(models: List<KnownModel>, serverID: String) {
        val fresh = store.adoptCapabilities(models, serverID)
        val p = _providers.value.firstOrNull { it.id == serverID } ?: return
        val caps = fresh[p.model] ?: return
        if (p.modelCapabilities != caps) { _providers.value = _providers.value.map { if (it.id == serverID) it.copy(modelCapabilities = caps) else it }; persist() }
    }

    /** The launch read of providers.json: a problem the user must SEE, never an empty list that looks like a first run. */
    private fun loadConfig() {
        // read on the config's own thread while the launch waits for it: the first frame still starts from what is on disk
        when (val loaded = configDisk.start { store.load() }.get()) {
            is ConfigLoad.Ok -> {
                _providers.value = loaded.snapshot.providers
                _selectedId.value = loaded.snapshot.selectedProviderId
                    ?: loaded.snapshot.providers.firstOrNull()?.id
                if (loaded.repaired) _configProblem.value = "config had unusable records; they were dropped"
            }
            is ConfigLoad.Quarantined ->
                _configProblem.value =
                    "config was unreadable (${loaded.reason}). It was moved to ${loaded.quarantinePath} — not deleted."
            ConfigLoad.Empty -> Unit   // nothing configured is a real state: the Where sheet's first-run hero owns it
        }
        // A corrupt file that fell back to the legacy blob is still a problem the user must SEE.
        store.loadFailure?.let { _configProblem.value = it }
    }

    /** Debug-only: a seeded launch that plants no config starts with none of the last journey's notices — the AppState is the process's. */
    fun uiTestClearConfigNotices() { _configProblem.value = null; setMergeNotice(null) }

    /**
     * Debug-only (journeys, C9): re-read providers.json after [write] replaced it, then run the launch heal — the app's
     * own load path, which a test cannot otherwise reach because the AppState read the file before the activity started.
     */
    fun uiTestReloadConfig(write: (File) -> Unit) {
        store.flush()   // the app's own queued writes land first: they must not replace what the test is about to plant
        write(configFile)
        _configProblem.value = null; setMergeNotice(null)
        _providers.value = emptyList(); _selectedId.value = null
        loadConfig()
        heal()
    }


    /**
     * Launch-time repairs iOS runs in ProviderStore: auto-labels off teemoon's own
     * "place model" shape, keyless self-hosted flags, duplicate endpoints, duplicate
     * machines. Each is a pure function; this applies the results and the log lines.
     */
    private fun heal() {
        var list = _providers.value
        // Order matters, and each step runs on the list the step before left (iOS ProviderStore.swift init, same at the ports.json
        // baseline). Computing both merges on one list let the second overwrite the first and said one duplicate twice.
        // The flag is what makes a machine recognisable, so it has to be right before anything tries to match on it.
        ProviderHealing.healSelfHostedKeyFlags(list) { credentials.migratedCredential(it) }.let { if (it.renamed.isNotEmpty()) { log("[providers] cleared requiresAPIKey on keyless self-hosted: ${it.renamed.joinToString()}"); list = it.providers } }
        // Before the merges, so two records of one machine are compared by the names they will keep.
        ProviderHealing.healAutoLabels(list, catalogStore::allModels).let { if (it.renamed.isNotEmpty()) { log("[providers] renamed ${it.renamed.size} record(s) off teemoon's own label: ${it.renamed.joinToString()}"); list = it.providers } }
        val hasKey: (Provider) -> Boolean = { credentials.migratedCredential(it).isNotEmpty() }
        // Heals a store that already has duplicates: machines first, then, on what is left, the records a re-entered key used to create.
        val merges = listOf<(List<Provider>) -> ProviderHealing.Merge>(
            { ProviderHealing.mergeDuplicateMachines(it, _selectedId.value) },
            { ProviderHealing.mergeDuplicateEndpoints(it, _selectedId.value, hasKey) },
        )
        for (step in merges) {
            val merge = step(list)
            if (merge.dropped.isEmpty()) continue
            list = merge.providers; merge.newCurrentProviderID?.let { _selectedId.value = it }; addMergeNotice(merge.notice)
            // The survivor has its own key: the loser's may go. Otherwise the last copy stays — discarding it is not recoverable.
            merge.keysSafeToDelete.forEach { loser -> runCatching { credentials.removeSecrets(loser) } }
            log("[providers] ${merge.notice}")
        }
        // A Fireworks model that left serverless fails every send until moved (iOS): move it, and say so once.
        ProviderHealing.healRetiredFireworksModels(list).let { heal ->
            if (heal.moved.isEmpty()) return@let
            list = heal.providers
            addMergeNotice(heal.notices.joinToString(" "))
            log("[providers] moved ${heal.moved.size} fireworks setup(s) off a retired model")
        }
        if (list != _providers.value) { _providers.value = list; persist() }
    }

    /** Equips [modelID] on [provider] and makes it current (iOS ProviderStore.activate). */
    fun activate(modelID: String, provider: Provider) {
        val updated = refillCapabilities(provider.equipping(modelID))
        _providers.value = _providers.value.map { if (it.id == updated.id) updated else it }
        select(updated.id)
    }

    /** Removes a model from a setup; the server stays even when it is the last one. Returns whether it is now empty. */
    fun unequip(modelID: String, provider: Provider): Boolean {
        val updated = provider.unequipping(modelID)
        _providers.value = _providers.value.map { if (it.id == updated.id) updated else it }
        persist(); if (_selectedId.value == updated.id) session.refreshAttestation()
        return updated.equipped.isEmpty()
    }

    /**
     * Registers a provider and, when given, its key. Keyed by ENDPOINT, so it
     * does not matter which record id ends up holding the setup. Returns the
     * Keystore failure message, or null.
     */
    fun addProvider(p: Provider, apiKey: String = ""): String? {
        _providers.value = _providers.value.filterNot { it.id == p.id } + p
        if (_selectedId.value == null) _selectedId.value = p.id
        persist()
        val failure = setKey(p.id, apiKey)
        if (_selectedId.value == p.id) session.refreshAttestation()   // the active record or its credential may have changed
        return failure
    }

    /** Stores (or clears, when blank) the key for a provider id. Returns the failure message, or null. */
    fun setKey(id: String, apiKey: String): String? = runCatching { storeCredential(apiKey, id) }.exceptionOrNull()?.message

    /**
     * The one way a key is written — setKey and the add/edit screen's store both come here. A changed or cleared key drops
     * the server's saved lists: they were the old account's, scoped by its key. The cleanup sat in setKey alone at first,
     * which the screen never calls (it saves through providerStore.setCredential), so the UI's key edits left the old
     * list on disk (the local audit of c0ed24c, 2026-10-13). Throws what the Keystore throws.
     */
    private fun storeCredential(apiKey: String, id: String) {
        val p = _providers.value.firstOrNull { it.id == id }
        val before = p?.let { credentials.credential(it) }.orEmpty()
        credentials.setCredential(apiKey, id)
        if (p != null && before.isNotEmpty() && before != apiKey.trim()) catalogStore.forget(p.endpoint)
    }

    /** Drawn per row: a yes/no kept by ProviderCredentials.facts, never a Keystore read per frame. */
    fun hasKey(p: Provider): Boolean = credentials.facts(p).byID
    fun credentialFor(p: Provider): String = credentials.credential(p)

    /** The stored Brave key, or null when unset. */
    fun braveKey(): String? = keystore.load(BRAVE_ACCOUNT)?.trim()?.takeIf { it.isNotEmpty() }
    /** The key a turn may ground with: the toggle AND a key, as iOS's AppSettings.groundingAPIKey. */
    fun groundingKey(): String? = settings.groundingAPIKey(braveKey())
    /** Asked by the web chip on every recomposition: a yes/no kept by KeyPresence, never a Keystore decrypt on the main thread. */
    private val braveKeyPresence = ai.teemoon.providers.KeyPresence(keystore, BRAVE_ACCOUNT, disk = keyDisk)
    fun hasBraveKey(): Boolean = braveKeyPresence.has()
    /** A Brave key is stored and the web chip is off: an on-device turn then sends no search tool (iOS). */
    fun searchKeyTurnedOff(): Boolean = settings.searchKeyTurnedOff(hasBraveKey())
    /** Stores (or clears, when blank) the Brave Search key and turns grounding on with it (iOS connectBraveGrounding). Returns the failure message, or null. */
    fun setBraveKey(apiKey: String): String? = runCatching {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) braveKeyPresence.delete() else braveKeyPresence.save(trimmed)
        setGroundingEnabled(trimmed.isNotEmpty())
    }.exceptionOrNull()?.message

    /**
     * The question a keyless reply offered web search for, re-asked once when a key Brave accepted arrives (issue #67).
     * The offer card re-asks on its own; Settings › search calls [braveKeyAccepted] on Brave's VALID, and the chat
     * re-asks when it is back on screen ([returnedToChat]). [setBraveKey] itself never re-asks: it also stores keys
     * Brave rejected or could not check.
     */
    val searchRetry = SearchKeyRetry()
    fun braveKeyAccepted(key: String) = searchRetry.keyAccepted(key)
    /** The chat is on screen again (a settings page closed): the pending question goes to its own chat, if still open. */
    fun returnedToChat() {
        if (!searchRetry.armed) return
        searchRetry.returnedToChat(currentKey = groundingKey()) { p -> openChats[p.threadID]?.retryPendingSearch(p) ?: false }
    }

    /** Ranked thread hits, or null when the index cannot answer (the caller falls back to the in-memory filter). */
    suspend fun searchThreads(query: String): List<ChatSearchResult>? = search.search(query)
    /** ChatListSearchMemory / TranscriptDeepLink — app-lifetime, as iOS's shared instances. */
    val listSearchMemory = ChatListSearchMemory()
    val deepLink = TranscriptDeepLink()

    fun select(id: String) {
        _selectedId.value = id; persist(); session.refreshAttestation()
        // Picking a model is the earliest honest signal it is about to be used: load it now, so the load overlaps the
        // user typing instead of landing on the first token (teemoonApp's onActiveProviderChanged, 56d51d7).
        warmUp(selected)
    }

    /**
     * What an add flow left behind, made the one in use: of the setups that were not there [before], the first that has a model. One without
     * a model (its list couldn't be read) only when nothing else was added: a send there has to ask for one (iOS ProviderStore.selectAdded).
     */
    fun selectAdded(before: Set<String>) {
        val added = _providers.value.filter { it.id !in before }
        (added.firstOrNull { it.model.isNotBlank() } ?: added.firstOrNull())?.let { if (it.id != _selectedId.value) select(it.id) }
    }

    /** What the add/edit screen needs — iOS's ProviderStore surface, over this state. */
    val providerStore: AddEditProviderModel.Store = object : AddEditProviderModel.Store {
        override val providers: List<Provider> get() = _providers.value
        override var currentProviderID: String?
            get() = _selectedId.value
            set(value) { if (value != null) select(value) }
        override fun credential(provider: Provider): String = credentials.credential(provider)
        override fun credential(endpoint: String): String? = credentials.credential(endpoint)
        /** An endpoint already configured folds into that record (iOS ProviderStore.addProvider): one place, never two rows for one server. */
        override fun addProvider(provider: Provider): String {
            val added = ProviderHealing.addProvider(_providers.value, provider, _selectedId.value)
            _providers.value = added.providers
            added.newCurrentProviderID?.let { _selectedId.value = it }
            if (_selectedId.value == null) _selectedId.value = added.id
            persist(); if (_selectedId.value == added.id) session.refreshAttestation()   // its key is stored already
            return added.id
        }
        override fun updateProvider(provider: Provider) {
            val old = _providers.value.firstOrNull { it.id == provider.id }
            _providers.value = _providers.value.map { if (it.id == provider.id) provider else it }; persist()
            // moved to another server: the old one's saved lists go, unless another setup still talks to it. The screen
            // saves the endpoint before the key, so the key-change cleanup in storeCredential sees only the new endpoint
            // (the local audit of 15df68e, 2026-10-13).
            if (old != null && old.presetMatchKey != provider.presetMatchKey && _providers.value.none { it.presetMatchKey == old.presetMatchKey })
                catalogStore.forget(old.endpoint)
            if (_selectedId.value == provider.id) session.refreshAttestation()
        }
        override fun removeProvider(provider: Provider) = remove(provider.id)
        override fun setCredential(apiKey: String, endpoint: String, landsOn: String) {
            val there = _providers.value.firstOrNull { ai.teemoon.providers.ProviderAccounts.endpointKey(it.endpoint) == ai.teemoon.providers.ProviderAccounts.endpointKey(endpoint) }
            val before = there?.let(credentials::credential).orEmpty()
            credentials.setCredential(apiKey, endpoint, legacyID = there?.id?.takeIf { it == landsOn })
            if (before.isNotEmpty() && before != apiKey.trim()) catalogStore.forget(endpoint)   // the old account's lists (storeCredential)
        }
        override fun leftAddress(old: Provider) { _providers.value.firstOrNull { it.id == old.id }?.let { credentials.setupMoved(old, it, _providers.value) } }
        override fun setCredential(apiKey: String, providerID: String) { storeCredential(apiKey, providerID); if (_selectedId.value == providerID) session.refreshAttestation() }
    }

    /**
     * #65 D1: "add several keys" saves each chosen key under its own preset (iOS ProviderStore.connectProvider): an endpoint
     * already configured folds into that record (ProviderHealing), so a replaced key lands on the existing setup.
     */
    val addKeysStore: ai.teemoon.providers.AddKeysModel.Store = object : ai.teemoon.providers.AddKeysModel.Store {
        override fun credential(endpoint: String): String? = credentials.savedAtPlace(endpoint)
        override fun setup(endpoint: String): Provider? = credentials.setupAtPlace(endpoint)
        override fun connect(preset: Provider, apiKey: String) = connect(preset, apiKey, pickedModel = false)
        override fun connect(preset: Provider, apiKey: String, pickedModel: Boolean) {
            // THE KEY FIRST: a keystore that refuses it throws here, and no setup without a key is left behind (2026-12-27)
            val mine = credentials.setupAtPlace(preset.endpoint)
            if (mine != null) {
                storeCredential(apiKey, mine.id); providerStore.updateProvider(ProviderHealing.rekeyed(mine, preset, pickedModel))
                // with nothing selected the keyed setup is the place, as an added one is (addProvider)
                if (_selectedId.value == null) { _selectedId.value = mine.id; persist() }
            } else {
                credentials.setCredential(apiKey, preset.endpoint, legacyID = null)
                val id = providerStore.addProvider(preset.copy(id = java.util.UUID.randomUUID().toString()))
                if (_selectedId.value == id) session.refreshAttestation()
            }
        }
        override fun listed(models: List<KnownModel>, at: Provider, apiKey: String) { credentials.setupAtPlace(at.endpoint)?.let { catalogStore.record(models, it, apiKey) } }
    }

    /** #65 F1/F2: the fix-it card stores the key on the setup that failed; the active one re-attests in setCredential. */
    val keyFixStore: ai.teemoon.providers.KeyFixModel.Store = object : ai.teemoon.providers.KeyFixModel.Store {
        override fun setCredential(apiKey: String, providerID: String) = providerStore.setCredential(apiKey, providerID)
        override val currentProviderID: String? get() = _selectedId.value
        override fun stands(provider: Provider) = _providers.value.any { it.id == provider.id && ai.teemoon.providers.ProviderAccounts.endpointKey(it.endpoint) == ai.teemoon.providers.ProviderAccounts.endpointKey(provider.endpoint) }
        override fun activeKeyChanged() = Unit   // providerStore.setCredential already asked the session again
    }

    // MARK: - The Where sheet (iOS WhereSheetView+Actions / HomeServerProbe)

    val network = NetworkPathObserver(context)
    /** The network came back: a near.ai record that failed as unavailable is asked for again (ConfidentialSession.refetchUnavailable). */
    private val refetchOnNetworkReturn = scope.launch { network.returns.collect { if (it > 0) session.refetchUnavailable() } }
    val homeProbe = HomeServerProbe()

    /**
     * How hard this provider's model can be asked to think (iOS ReasoningControl.resolve(provider:store:), 7cd8c10):
     * its stored server kind and the saved /models row's supported_parameters.
     */
    fun reasoningControl(p: Provider): ReasoningControl = ReasoningControl.resolve(p, firstSendKind.kind(p),
        catalogStore.allModels(p.endpoint).firstOrNull { it.id == p.model }?.samplingParameters)

    /** A model on a setup, for the model page's reasoning menu (iOS ReasoningLevel.Setup): the setup moved to that model. */
    fun reasoningSetup(p: Provider, model: String = p.model): ai.teemoon.inference.ReasoningLevel.Setup =
        p.withModel(model).let { ai.teemoon.inference.ReasoningLevel.Setup(it, reasoningControl(it)) }

    /** The levels page's model: its setup, and the pick stored under it. A pick bumps [reasoningPicks]. */
    fun reasoningChoice(p: Provider, model: String = p.model): ReasoningChoice = reasoningSetup(p, model).let { setup ->
        ReasoningChoice(setup, stored = { settings.storedReasoningLevel(setup.provider) }, pick = { settings.setReasoningLevel(it, setup.provider); _reasoningPicks.value += 1 })
    }

    /** Bumped on every pick, so the chip, the bar and the levels page re-read the stored level. */
    private val _reasoningPicks = MutableStateFlow(0)
    val reasoningPicks: StateFlow<Int> = _reasoningPicks.asStateFlow()

    /** The chip's level, the where sheet's bar and the levels page for [p] (ReasoningUi); nothing with developer mode off. */
    fun reasoningUi(p: Provider?, developerMode: Boolean): ReasoningUi {
        if (p == null || p.model.isEmpty() || !developerMode) return ReasoningUi.NONE
        val setup = reasoningSetup(p)
        val offered = catalogStore.allModels(p.endpoint).firstOrNull { it.id == p.model }?.reasoningEfforts.orEmpty()
        return ReasoningUi.of(setup, developerMode, settings.storedReasoningLevel(setup.provider), offered, WhereProviderPresentation.modelLabel(p))
    }

    /**
     * IMAGES.md §4: whether this provider's model takes images — its saved catalogue row says so (near.ai/xAI
     * input_modalities, OpenRouter architecture, Ollama capabilities, Fireworks supports_image_input). Unknown is no.
     * The on-device model: E2B, where its vision file is on the phone.
     */
    fun canSeeImages(p: Provider): Boolean =
        if (p.isLocal) {
            // IMAGES.md §4b: the general Gemma 4 bundles carry the vision encoder; an NPU-only bundle does not, so a Tensor
            // phone's image turns run the general file when it is downloaded too (the maintainer 2026-10-26, (a)). E2B only, on in
            // 1.1.0 (LocalModelCatalog.readsImages); each image turn then checks memory (LiteRTTransport visionLoadMB, LocalModel.imageNeedMB on its path).
            LocalModelCatalog.readsImages(p.localModelID) && p.localModelID?.let { localStorage.ref(it, socModel) }?.seesImages == true &&
                localModelOf(p)?.let(::phoneImagesFit) == true
        } else ai.teemoon.app.imaging.ImageModelChoice.serverReads(
            catalogStore.allModels(p.endpoint).firstOrNull { it.id == p.model }?.capabilities,
            p.modelCapabilities ?: store.capabilities(p.id, p.model))

    /**
     * the maintainer 2026-10-26 (a): the equipped on-device model is an NPU bundle alone, so images need the general file as a
     * second download — the composer offers it ("use images on this phone?", wording on the review page, held).
     */
    fun localImagesNeedSecondDownload(p: Provider): Boolean =
        p.isLocal && LocalModelCatalog.readsImages(p.localModelID) && p.localModelID?.let { localStorage.ref(it, socModel) }?.imagesNeedSecondDownload == true

    /**
     * The second download: the general file of the equipped model, beside its NPU bundle — through the same download
     * flow and mobile-data question as any model. Nothing is re-selected; text stays on the NPU.
     */
    fun startImageModelDownload(p: Provider) {
        val general = p.localModelID?.let { id -> LocalModelCatalog.all.firstOrNull { it.id == id } } ?: return
        if (localStorage.isInstalled(general)) return
        _pendingCellularDownload.value = CellularDownloadRequest.resolve(
            general, pathIsExpensive = network.isMobileData, pathIsConstrained = network.isConstrained,
        ) { m, net -> localDownloads.start(m, network = net) }
    }

    /** The first send to an unclassified self-hosted server asks once whether it is Ollama (iOS). */
    val firstSendKind = FirstSendKindProbe(storedKind = ::storedKind,
        isOllama = { base -> OllamaAdapter.isOllama(base, timeoutMs = FirstSendKindProbe.TIMEOUT_MS) },
        recordOllama = { p -> store.recordProbe(p.id, ServerKind.OLLAMA, null); log("[kind] ${p.name}: ollama, learned on first send") })

    /** Seeded launches only (UiTestSeeding.EXTRA_LOCAL_KIND): what a probe would have recorded for the seeded server. */
    fun seedServerKind(serverID: String, kind: ServerKind) = store.recordProbe(serverID, kind, null)

    fun storedKind(p: Provider): LocalServerKind? = when (store.kind(p.id)) {
        ServerKind.OLLAMA -> LocalServerKind.OLLAMA
        ServerKind.LM_STUDIO -> LocalServerKind.LM_STUDIO
        else -> null
    }
    fun servedModels(p: Provider): List<String>? = store.servedModels(p.id)
    fun credentialForEndpoint(endpoint: String): String = credentials.credential(endpoint) ?: ""
    fun dismissMergeNotice() { setMergeNotice(null) }

    fun getPolicy(filter: WhereLocality?): WhereGetPolicy {
        val home = HashMap<String, WhereGetPolicy.HomeInfo>()
        for (p in _providers.value) homeProbe.info(p)?.let { home[p.id] = WhereGetPolicy.HomeInfo(it.kind, it.modelCount, it.warm) }
        return WhereGetPolicy(filter, _providers.value, network.isSatisfied.value, home, ::credentialFor, ::credentialForEndpoint,
            catalogCount = { p -> credentials.facts(p).browseScope?.let { catalogStore.count(p, it) } }, catalog = localCatalog,
            keyPresent = { credentials.facts(it).forBrowsing },
            deviceFileMissing = { m -> m.fileName != m.generalFileName && !localStorage.isInstalled(m) })
    }

    /** The key a catalogue is fetched with — by record, then by endpoint (ProviderStore.browseCredential). */
    fun browseCredential(p: Provider): String = credentials.browseCredential(p)

    /**
     * ChatView.activeKnownModel + its loaders (iOS): the catalogue entry for the model answering now,
     * through the SAME door the model browser opens — the saved live list first, the live fetch and OpenRouter's routes
     * behind it. NEVER NULL FOR A REAL PROVIDER, or the chip's menu renders empty and the long press looks broken: the
     * saved list can be behind (or absent), and identity needs no catalogue — the card opens with what is certain and
     * fills in from the live loader.
     */
    fun activeModelCard(): Pair<KnownModel, ModelBrowserDoor>? {
        val p = selected ?: return null
        if (p.model.isEmpty()) return null
        val door = ModelBrowserDoor.browsing(p, browseCredential(p), storedKind(p), catalogStore)
        val local = p.localModelID?.let { id -> LocalModelCatalog.all.firstOrNull { it.id == id } }
        val known = door.models.firstOrNull { it.id == p.model }
            ?: KnownModel(
                id = p.model,
                displayName = local?.displayName ?: ModelCatalog.compactName(p.model),
                vendor = WhereProviderPresentation.canonicalName(p), price = "",
                summary = local?.blurb,
                confidentialityNote = WhereProviderPresentation.placeCaption(p))
        return known to door
    }

    /**
     * Where's daily catalogue refresh, for setups the user actually has — never a
     * vendor they did not choose. Runs beside the home probe, not behind it: that
     * waits on a LAN box that may be asleep, and the counts should not queue behind it.
     */
    fun refreshCatalogues() {
        scope.launch {
            val providers = _providers.value
            catalogStore.refreshAll(providers, maxAgeMs = 86_400_000L, credential = ai.teemoon.providers.refreshKeys(providers, Dispatchers.IO, ::browseCredential))
        }
    }

    private var retiredHealStarted = false

    /**
     * Launch-time version of [ProviderHealing.healRetiredNearAIModels]: asks near.ai what it serves (through the one
     * store, so Where's count and the browser's first frame get the same fresh list) and heals from that; a moved
     * ACTIVE setup re-verifies. Offline or keyless it moves nothing — a send would fail either way, and the next launch
     * tries again. Once per process: an activity recreated by a rotation is not a launch (iOS ContentView's .task).
     */
    fun healRetiredNearAIModelsFromLive() {
        if (retiredHealStarted) return
        retiredHealStarted = true
        val p = _providers.value.firstOrNull { WhereProviderPresentation.liveCatalogSource(it) == EndpointModelCatalog.Source.NEAR_AI } ?: return
        val key = browseCredential(p).takeIf { it.isNotEmpty() } ?: return
        scope.launch {
            // Read before the refresh: the saved list is the last place a retired model's name is (iOS).
            val before = catalogStore.models(p, key)
            val served = catalogStore.refresh(p, key, maxAgeMs = 0) ?: return@launch
            val names = (before + served).associate { it.id.lowercase() to it.displayName }
            val heal = ProviderHealing.healRetiredNearAIModels(_providers.value, served.map { it.id }, names)
            if (heal.moved.isEmpty()) return@launch
            log("[providers] moved ${heal.moved.size} near.ai setup(s) off a retired model: ${heal.moved.joinToString { it.model }}")
            // The "was sent sealed" mark moves with the setup BEFORE the list does, so no send between the two reads the new
            // id unmarked (audit 1.2.0 whole-cut LOW, 2026-12-09; iOS fix/120-heal-keeps-sealed d528eb33).
            session.sealedModels.carry(heal.replaced)
            _providers.value = heal.providers; persist()
            // Said through the "tidied up" banner, as the Fireworks retirements are (the heal ran after load, so it joins what is up).
            addMergeNotice(heal.notices.joinToString(" "))
            if (heal.moved.any { it.id == _selectedId.value }) session.refreshAttestation()
        }
    }

    private val homeCapabilities = ai.teemoon.providers.HomeCapabilityRefresh()

    /** Before a photo to [p] is refused: its home Ollama machine asked about that one model, unless read this hour (iOS). */
    suspend fun recheckHomeImages(p: Provider): Boolean =
        homeCapabilities.recheckBeforeRefusing(p, kind = homeProbe.info(p)?.kind ?: storedKind(p), adopt = { m, id -> adoptCapabilities(m, id) })

    /** Seed from the persisted probe, probe each machine once, then fold what they serve into the equipped lists. */
    fun refreshHome() {
        homeProbe.seed(_providers.value, ::servedModels, ::storedKind)
        scope.launch {
            val home = _providers.value.filter { WhereLocality.of(it) == WhereLocality.HOME }
            homeProbe.refresh(home, ai.teemoon.providers.refreshKeys(home, Dispatchers.IO, ::credentialFor)); syncHomeEquipped()
            // what each Ollama model can do, kept on its row (iOS): the "· images" marker and the paperclip's offer
            homeCapabilities.refresh(_providers.value, kind = { homeProbe.info(it)?.kind ?: storedKind(it) }, adopt = { m, id -> adoptCapabilities(m, id) })
        }
        refreshCatalogues()
    }

    /**
     * A machine's equipped list IS what it serves (plus what is still arriving).
     * A probe records server facts; only here does the selection follow them.
     */
    fun syncHomeEquipped() {
        for (provider in _providers.value) {
            if (WhereLocality.of(provider) != WhereLocality.HOME) continue
            val info = homeProbe.info(provider) ?: continue
            val served = info.models?.takeIf { it.isNotEmpty() } ?: continue
            store.recordProbe(provider.id, info.kind.stored, served)
            val arriving = downloads.downloads.value.filter { it.baseUrl == provider.openAIBaseUrl && !it.isFinished }.map { it.id }
            val target = served + arriving.filter { it !in served }
            if (target.toSet() == provider.equipped.toSet()) continue
            var updated = provider.copy(equippedModels = target)
            if (updated.model.isEmpty() || updated.model !in target) updated = updated.withModel(target[0])
            providerStore.updateProvider(updated)
        }
    }

    /** Ollama only. The row goes at once; if the server refuses, the row comes back and the failure is reported. */
    fun deleteFromServer(row: Equipped, onFailed: (String) -> Unit) {
        val base = row.provider.openAIBaseUrl ?: return
        var updated = row.provider.copy(equippedModels = row.provider.equipped.filter { it != row.modelID })
        if (updated.model == row.modelID) updated = updated.withModel(updated.equippedModels?.firstOrNull() ?: "")
        providerStore.updateProvider(updated)
        scope.launch {
            try {
                OllamaAdapter.deleteModel(row.modelID, base)
                homeProbe.forget(row.modelID, row.provider)
                // a probe that landed between the row going and the server's answer re-equipped it from the pre-delete list
                syncHomeEquipped()
                ProviderRecents.forgetModel(store, row.modelID, row.provider)
            } catch (e: Exception) {
                providerStore.updateProvider(row.provider)
                onFailed("${row.modelID} is still on ${WhereProviderPresentation.canonicalName(row.provider)} — ${e.message}")
            }
        }
    }

    /** WhereSheetView.applyBrowseSelection: equip the pick (with its capabilities when the catalogue stated them) and make it current. */
    fun applyBrowseSelection(provider: Provider, model: KnownModel) {
        if (model.id.isBlank()) return
        // The setup as it is stored now, not as it was when its list opened. One deleted meanwhile is not brought back; a known
        // provider never saved is added, as ever (iOS ProviderStore.pick).
        val stored = _providers.value.firstOrNull { it.id == provider.id } ?: provider.takeIf { p -> Provider.presets.any { it.id == p.id } } ?: return
        var updated = stored.equipping(model.id)
        ModelCapabilities.fromCapabilitySet(model.capabilities)?.let { updated = updated.copy(modelCapabilities = it) }
        val id = if (_providers.value.any { it.id == updated.id }) { providerStore.updateProvider(updated); updated.id } else providerStore.addProvider(updated)
        select(id)
    }

    /**
     * The where filter's number (IMAGES.md §4e): how many of this setup's saved models pass [filters] by the browser's
     * own predicate, over the same saved list and tier the browser reads — so the "k of n" on a row is what the browser
     * shows when the row opens it. null with no saved list, never 0, as the policy's catalogCount.
     */
    fun listCount(p: Provider, filters: Set<ai.teemoon.providers.ModelBrowserQuery.Filter>): Int? {
        val scope = credentials.facts(p).browseScope ?: return null
        val models = catalogStore.models(p, scope).takeIf { it.isNotEmpty() } ?: return null
        val tiered = WhereProviderPresentation.showsConfidentialityTags(p)
        return models.count { m -> ai.teemoon.providers.ModelBrowserListing.satisfies(m, filters) { if (tiered) NearAIModelCatalog.confidentiality(it.id) else null } }
    }

    /**
     * The Where sheet's browser door for a setup (ModelBrowserDoor.browsing): the saved list first, the live one
     * behind it, keyed with the browse credential and the machine's stored kind. The browse credential, not the
     * record's alone: the store scopes a keyed list by a hash of the key, so the count and the browser must ask
     * with the same one.
     */
    fun browseDoor(provider: Provider): ModelBrowserDoor {
        val key = browseCredential(provider)
        val door = ModelBrowserDoor.browsing(provider, key, storedKind(provider), catalogStore,
            onFailure = { log("[browse] live catalog failed: $it") })
        val inner = door.liveLoader ?: run { log("[browse] no live source for ${provider.endpoint}"); return door }
        // #65 E2: a saved setup's equipped set as a star per row (iOS ModelBrowserDoor.stars); a preset not yet set up has none
        val stars = if (_providers.value.any { it.id == provider.id })
            ai.teemoon.providers.ModelStars.hooks(provider.id, { _providers.value }, { providerStore.updateProvider(it) }) else null
        return door.copy(stars = stars, liveLoader = {
            val list = inner()
            log("[browse] ${provider.name}: key=${if (key.isBlank()) "none" else "present"} live=${list?.size ?: "failed"}")
            list
        })
    }

    // MARK: - On-device inference (LocalRuntime / LocalModelCatalog / ChatGeneration+Stream.resolveLanguageModel)

    /** "Tensor G5" on a Pixel 10 Pro; empty where the device will not say. */
    private val socModel = Build.SOC_MODEL.orEmpty()
    /** The chip asks whether the equipped local model can answer: `localStorage.ref(id, socModelForUi) == null` is "not downloaded". */
    val socModelForUi: String get() = socModel
    val localStorage = LocalModelStorage(File(context.filesDir, "LocalModels"), LocalModelCatalog.forDevice(socModel), disk = DiskLane.ordered("teemoon-models"))

    /** The engine files loaded right now — the Where sheet's phone rows read warm/cold from it (iOS). */
    val residentEngines = LocalEngineResidency.shared.resident
    /** Phone warmth: this device's bundle for [p] is a resident engine. Null when [p] is not on-device or not downloaded. */
    fun isPhoneWarm(p: Provider): Boolean? = p.localModelID?.let { id ->
        localStorage.ref(id, socModel)?.bundleFile?.let(LocalEngineResidency.shared::isResident)
    }
    /**
     * The local models that can answer right now, by id — STATE, so the chip and the where sheet redraw when a file
     * lands or goes. They used to ask the disk during composition, which nothing re-ran when the download finished:
     * the chip could say "not downloaded" over a file that was there and answering (Pixel, 2026-09-18). Refreshed on
     * every path that changes the disk: a finished download, a delete, a failure, and at launch.
     */
    private val _localRunnable = MutableStateFlow<Set<String>>(emptySet())
    val localRunnable: StateFlow<Set<String>> = _localRunnable.asStateFlow()
    fun refreshLocalRunnable() { _localRunnable.value = LocalModelCatalog.all.map { it.id }.filter { localStorage.ref(it, socModel) != null }.toSet() }
    /**
     * The catalog as this phone downloads it (LocalModel.forDevice): on Tensor the E2B row IS the Tensor bundle —
     * unless that file has refused to start here, when the row is the general one again. Read fresh: the marker
     * appears mid-session.
     */
    val localCatalog: List<LocalModel> get() = LocalModelCatalog.forDevice(socModel) { localStorage.npuUnusable(it) }
    val localDownloads = LocalModelDownloader(scope, localStorage, log = log, onMobileData = network.mobileData, io = Dispatchers.IO).also { d ->
        // A finished, verified download registers the model as a provider, so it shows up runnable without a second tap.
        d.onInstalled = { model -> refreshLocalRunnable(); val p = (_providers.value.firstOrNull { it.localModelID == model.id }?.let { existing -> if (existing.name == model.displayName) existing else existing.copy(name = model.displayName).also { providerStore.updateProvider(it) } }) ?: Provider.local(model).let { minted -> providerStore.addProvider(minted).let { id -> _providers.value.first { it.id == id } } }; activate(model.id, p) }
    }
    init {
        // A download keeps the network only from inside a foreground service (DownloadService): every change to the
        // jobs starts it, moves its progress bar, or stops it. Collected on Main, which DownloadService requires.
        val appContext = context.applicationContext
        scope.launch { localDownloads.jobs.collect { jobs -> DownloadService.reflect(appContext, jobs.values) } }
        // #65 4a rule 3: a held question waits for a RUNNING download. One that stops — cancelled, failed, its file deleted
        // (deleteWeights cancels first), or gone with a process the system killed (DownloadService is NOT_STICKY and nothing
        // restarts it) — ends its model's holds: never sent by a later download, shown in the chat as not sent. A job that
        // lands is installed before it leaves the jobs (onInstalled runs before finish), so a landed file keeps its hold.
        scope.launch { localDownloads.jobs.collect { recheckHeldDownloads() } }
        // LiteRT's caches moved beside the model in 1.1.0 (EngineCache): the ones 1.0.6 left in the app's cache
        // directory are orphans now — up to ~1.7 GB that no delete would ever reach. Swept once per launch; cheap.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            context.cacheDir.listFiles()?.filter { it.isFile && ai.teemoon.ondevice.EngineCache.isStaleAppCacheFile(it.name) }?.forEach { it.delete() }
        }
    }
    // The factory picks the accelerator and PROVES it decodes before accepting it (BackendLadder / BackendMemo).
    // Device facts are read here, not there, so the ladder stays testable off-device. The directory Backend.NPU lists
    // for a vendor dispatch library is the APK's own .so directory on a Tensor phone, and a directory of links to the
    // Qualcomm dispatcher and its QNN runtime on a Snapdragon 8 Elite (NpuDispatch says why).
    private val engineFactory = LiteRtLmEngineFactory(
        context.cacheDir.path, log,
        nativeLibraryDir = NpuDispatch.directory(context.applicationInfo.nativeLibraryDir, socModel, dirs.noBackup, log),
        socModel = socModel,
        hardware = Build.HARDWARE.orEmpty(),
        onNpuUnusable = { path, reason ->
            // The Tensor file refused on this phone: remember it against the file, so the next message runs the general
            // one (or the where sheet offers its download). A delete of the weights clears it.
            val id = LocalModelCatalog.all.firstOrNull { m -> LocalModelCatalog.npuBundle(m, socModel)?.let { localStorage.npuFile(m, it).path == path } == true }?.id
            if (id != null) { localStorage.markNpuUnusable(id, reason); refreshLocalRunnable(); log("[litert] NPU bundle marked unusable for $id: $reason") }
            else log("[litert] NPU bundle refused at $path and no catalog model owns it: $reason")
        },
        loadEvents = EngineLoadObserver.shared,
    )
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    /** Debug-only (UiTestSeeding.EXTRA_AVAILABLE_MB): what the get section is told is free; null reads the device. */
    @Volatile var uiTestAvailableMB: Int? = null
    /**
     * Seeded launches only (LaunchSeeding, UiTestKeyWire in src/seeding): what the key forms, the send-time key card and
     * "autodetect keys" ask in place of the live wire, so a journey's stand-in key never reaches a provider; null always otherwise.
     */
    @Volatile var uiTestProbeCatalog: ai.teemoon.providers.EndpointProbe.Catalog? = null
    /** The wire every screen that checks a key or lists a server's models asks: the live one, or a seeded launch's own (KeyCheckWireTest). */
    fun probeCatalog(): ai.teemoon.providers.EndpointProbe.Catalog = uiTestProbeCatalog ?: AddEditProviderModel.liveCatalog()
    /** Seeded launches only (UiTestSeeding.EXTRA_STREAM_REPLY): every turn plays this text back through LaunchSeeding.scriptedTransport (ScriptedReplyTransport, src/seeding); null always otherwise. */
    @Volatile var uiTestScriptedReply: String? = null
    /** The get section's figure — the device's, unless a journey pinned it. The load gate always reads the device. */
    fun availableMBForUi(): Int = uiTestAvailableMB ?: availableMB()
    /**
     * What the load gate compares with peak + headroom, in MB: `availMem`, the system's available memory, NOT less the
     * low-memory threshold. The threshold is where lmkd starts killing CACHED background apps — a load that crosses it
     * makes the system do exactly that, which is how it is meant to free memory — and on recent Pixels it is large, so
     * subtracting it refused phones that run the model (docs/ANDROID_NATIVE.md, 2026-10-30). 0 when the API is silent.
     */
    fun availableMB(): Int = runCatching { val info = ActivityManager.MemoryInfo(); activityManager.getMemoryInfo(info); (info.availMem / (1024 * 1024)).toInt().coerceAtLeast(0) }.getOrDefault(0)
        .also { phoneImages.sawAvailable(it) }   // the ceiling counts the most this app has seen free here

    /** This phone's ceiling for images on a phone model (PhoneImageMemory.ceilingMB): totalMem less the reserve, or the most seen free. */
    fun phoneCeilingMB(): Int = ai.teemoon.providers.PhoneImageMemory.ceilingMB((totalMemBytes() / (1024 * 1024)).toInt(), phoneImages.highestAvailMB)

    /** Whether a phone model's images can ever fit this phone: its need within the ceiling, and no kill remembered here. */
    fun phoneImagesFit(m: ai.teemoon.providers.LocalModel): Boolean =
        m.imageNeedMB(imagePathFor(m))?.let { need -> ai.teemoon.providers.PhoneImageMemory.fits(need, loadHeadroomMB(m.id), phoneCeilingMB()) && !phoneImages.killed(m.id) } ?: false

    /**
     * The path [m]'s image turns take on this phone (ImagePath): its NPU bundle when that reads images and is (or would be)
     * the download here, else the GPU where it reads images right (BackendLadder.readsImagesOnGpu), else the CPU.
     */
    fun imagePathFor(m: ai.teemoon.providers.LocalModel, ref: ai.teemoon.providers.LocalModelStorage.LocalRef? = null): ai.teemoon.providers.ImagePath =
        ai.teemoon.providers.ImagePath.of(
            npuReadsImages = ref?.let { it.requiresNpu && it.npuSeesImages } ?: (LocalModelCatalog.npuBundle(m, socModel)?.seesImages == true),
            gpuReadsImages = ai.teemoon.ondevice.BackendLadder.readsImagesOnGpu(socModel))

    private fun localModelOf(p: Provider) = p.localModelID?.let { id -> LocalModelCatalog.all.firstOrNull { it.id == id } }

    /**
     * IMAGES.md §4b: a phone model this phone can never give the memory images need, or whose image turn the OS killed
     * here — listed under reads images with the permanent caption, refused at send with the permanent line.
     */
    fun imagesRefused(p: Provider): Boolean =
        p.isLocal && LocalModelCatalog.imagesOnDevice && localModelOf(p)?.let { it.readsImages && !phoneImagesFit(it) } == true
    /** Debug-only (UiTestSeeding.EXTRA_RAM_GB): the phone's RAM a journey says it has; null reads the device. */
    @Volatile var uiTestTotalBytes: Long? = null
    /** The phone's total RAM in bytes (MemoryInfo.totalMem), which the "may not fit" floor reads. 0 when silent. */
    fun totalMemBytes(): Long = uiTestTotalBytes ?: runCatching { val info = ActivityManager.MemoryInfo(); activityManager.getMemoryInfo(info); info.totalMem }.getOrDefault(0L)
    val engineCache = LocalEngineCache(engineFactory, memoryCheck = { need ->
        // Decline-to-start beats dying mid-answer, with one second look after ~2 s (LoadMemoryGate). 0 means the API is
        // unavailable — don't block on a number we couldn't read.
        LoadMemoryGate.check(need, read = ::availableMB)
    }, log = log)
    /** The load gate's headroom for [modelID] on this phone: none at or above its RAM floor (LocalMemory.androidHeadroomMB). */
    fun loadHeadroomMB(modelID: String): Int =
        LocalModelCatalog.all.firstOrNull { it.id == modelID }?.let { LocalMemory.androidHeadroomMB(it, totalMemBytes()) } ?: LocalMemory.headroomMB
    /** Releases loaded weights when the system asks for memory back (TeemoonApplication.onTrimMemory). */
    /** Deleting a chat, or all of them, drops every kept on-device conversation (LocalEngineCache.forgetKeptConversations). */
    fun forgetKeptConversations() = engineCache.forgetKeptConversations()

    /**
     * The chats with a live view model, by thread: a turn outlives its screen, so deleting a chat from the list must
     * reach the one still answering (A4, pm sweep 2026-11-06). Filled at creation, emptied by onCleared.
     */
    val openChats = java.util.concurrent.ConcurrentHashMap<String, ChatViewModel>()

    fun evictEngines(trimLevel: Int? = null) { trimLevel?.let { log("[litert] trim memory level $it") }; engineCache.evictAll() }

    /**
     * Builds the engine for an on-device provider ahead of its first turn — on selection and at launch, per LiteRT-LM's
     * guidance to create the engine once, early and off the main thread (LiteRTTransport.warmUp, 56d51d7). A turn that
     * arrives while this runs SHARES the build (LocalEngineCache.building). Skipped while a generation is in flight: that
     * turn is loading it anyway. The memory gate inside `engine()` still decides; a refusal is quiet.
     *
     * The key is the one [transportFor] will ask for — this phone's bundle and its context — or the turn would find no
     * engine under its key and build a second one.
     */
    fun warmUp(provider: Provider?) {
        val ref = LocalWarmUpPolicy.target(provider) { localStorage.ref(it, socModel) } ?: return
        scope.launch(Dispatchers.IO) {
            // Not behind the user's back (BackgroundWarmUp): a download finishing while the app is away selects its
            // model, and iOS's warm-up needs no such check only because iOS suspends a backgrounded app.
            if (!BackgroundWarmUp.shouldStart(BackgroundWarmUp.isForeground(), LocalGenerationGate.shared.isBusy)) {
                log("[litert] warm-up skipped: ${if (ai.teemoon.inference.LocalGenerationGate.shared.isBusy) "a turn is loading it" else "the app is in the background"}"); return@launch
            }
            log("[litert] warm-up: ${java.io.File(ref.bundleFile).name}")
            // an NPU bundle that reads images warms with its reader, so the first picture needs no rebuild (LocalWarmUpPolicy)
            val vision = LocalWarmUpPolicy.withImageReader(ref) && LocalModelCatalog.readsImages(ref.id)
            runCatching { engineCache.engine(ref.bundleFile, ref.contextTokens ?: LiteRTTransport.DEFAULT_CONTEXT_TOKENS,
                ref.sizeMB, loadHeadroomMB(ref.id), ref.requiresNpu, vision = vision) }
                .onFailure { log("[litert] warm-up declined: ${it.message}") }
            // the app left while it built: the trim that evicts engines has already fired, so this load gives it back
            if (BackgroundWarmUp.shouldEvictAfterBuild(BackgroundWarmUp.isForeground(), LocalGenerationGate.shared.isBusy)) {
                log("[litert] warm-up finished after the app left — evicting"); engineCache.evictAll()
            }
        }
    }

    // The launch warm-up is MainActivity.onStart's (iOS): it runs at launch AND on every return, because
    // backgrounding evicts (TeemoonApplication.onTrimMemory) and a returning user's first message paid the engine load.

    /**
     * android-only: the equipped local model's KV window AS THIS DEVICE RUNS IT — an NPU bundle's is compiled in
     * (4096 on Tensor), the general bundle takes the transport's default — 4096 on the CPU rung, which the factory reads
     * from the ladder and its memo (BackendLadder.contextTokens). Sizes the search payload; null for a cloud model.
     */
    fun localContextTokens(provider: Provider): Int? =
        provider.localModelID?.let { id ->
            val ref = localStorage.ref(id, socModel) ?: return@let LiteRTTransport.DEFAULT_CONTEXT_TOKENS
            // the remembered accelerator is a file (BackendMemo): a phone turn's send, a held release included, read it on the main thread
            launchDisk.start { engineFactory.contextTokensFor(ref.bundleFile, ref.contextTokens ?: LiteRTTransport.DEFAULT_CONTEXT_TOKENS, ref.requiresNpu) }.get()
        }

    /**
     * ChatGeneration+Stream.resolveLanguageModel: a local place runs LiteRT, anything else the HTTP transport.
     *
     * [place] is the TURN'S place — the provider the chat read when the send started — and everything the request carries
     * comes from it: endpoint, model, key, auth header, params, effort, local-or-not. Never `selected`: a self-hosted
     * server's first send awaits its kind probe (FirstSendKindProbe, up to ~2 s) before this is built, and a switch in that
     * window sent the NEW provider's key to the FIRST provider's server, possibly over plain http (1.2.0 whole review,
     * area 1, relayed 2026-12-09; also in 1.1.1). TurnPlaceTransportTest holds it.
     */
    fun transportFor(place: Provider, endpoint: String, model: String, context: TeeContext?, events: StreamCallbacks, effort: ReasoningEffort? = null, affinityID: String? = null): GenerationTransport {
        // Seeded launches only (UiTestSeeding.EXTRA_STREAM_REPLY, set behind consumeArm): the streaming fixture, no wire.
        // Through LaunchSeeding: the store build's no-op answers null, and holds no scripted transport (src/seedingOff).
        uiTestScriptedReply?.let { text -> LaunchSeeding.scriptedTransport(text)?.let { return it } }
        if (place.localModelID != null) {
            // Think Harder on device: LiteRT's thinking on (ReasoningControl.OnDevice, iOS)
            return liteRtFor(place, events, thinking = effort?.let { ai.teemoon.inference.ReasoningLevel.thinksOnDevice(it, settings.chosenReasoningLevel(place)) } ?: false)
        }
        return OpenAiTransport(endpoint, model, apiKey = credentialFor(place), authHeaderName = place.authHeaderName,
            teeContext = context, extraParams = place.extraParams, providerName = place.name,
            // ReasoningControl decides the field, if any; null is the provider's default.
            effort = effort?.let { ReasoningEffort.For(it, place) }, affinityID = affinityID,
            anthropicThinking = ai.teemoon.inference.AnthropicMessagesRequest.thinking(place), onReasoningStarted = events::onModelStarted)
    }

    /** LiteRT for an on-device [place] (the one body of transportFor's local branch). */
    private fun liteRtFor(place: Provider, events: StreamCallbacks?, thinking: Boolean): GenerationTransport {
        // Build.SOC_MODEL picks this chip's NPU bundle when one is downloaded; the general bundle otherwise.
        val ref = localStorage.ref(place.localModelID!!, socModel) ?: throw LlmError(LlmError.Source.Provider(place.name),
            "${place.name} isn't downloaded on this phone. download it from where.")
        return LiteRTTransport(ref.bundleFile, ref.sizeMB, cache = engineCache, events = events, headroomMB = loadHeadroomMB(ref.id), backendLabel = engineFactory.backendLabel, requireNpu = ref.requiresNpu,
            // a Tensor phone's image turns: the general file beside the NPU bundle, when downloaded (the maintainer 2026-10-26, (a))
            imageModelPath = ref.imageBundleFile, imageSizeMB = ref.imageSizeMB ?: ref.sizeMB,
            // the memory check before an image turn (option c): what a vision load takes from availMem + this headroom
            visionLoadMB = LocalModelCatalog.all.firstOrNull { it.id == ref.id }?.let { m -> m.imageNeedMB(imagePathFor(m, ref)) },
            modelName = LocalModelCatalog.all.firstOrNull { it.id == ref.id }?.displayName?.lowercase() ?: "this model",
            // the in-flight mark: a kill mid image turn is found at the next launch and refused from then on
            onImageTurn = { begins -> if (begins) phoneImages.beginImageTurn(ref.id) else phoneImages.endImageTurn() },
            // an NPU bundle's window is compiled in; the general bundle takes the transport's default
            contextTokens = ref.contextTokens ?: LiteRTTransport.DEFAULT_CONTEXT_TOKENS, log = log,
            thinking = thinking,
            maxTokens = ai.teemoon.inference.LocalDefaults.MAX_TOKENS)
    }

    /**
     * The chat title's request (CHAT_TITLES.md, iOS ChatTitleRequest.liveTransport): the CHAT'S OWN [place] (not the one
     * selected now), HTTP with the place's own endpoint, key and E2EE context; no tools, the lowest level, ChatTitlePrompt.maxTokens. Null sends
     * nothing: an on-device place has no title in 1.2.0 (ChatViewModel.requestTitleIfDue). It opens no turn and books no outcome.
     */
    fun titleTransportFor(place: Provider, context: TeeContext?): GenerationTransport? = ChatTitleRequest.liveTransport(place, credentialFor(place), context)


    /**
     * A multi-gigabyte download waiting on the user's answer, or null. The Where
     * sheet renders the question; [answerCellularDownload] carries the answer back.
     */
    private val _pendingCellularDownload = MutableStateFlow<CellularDownloadRequest?>(null)
    val pendingCellularDownload: StateFlow<CellularDownloadRequest?> = _pendingCellularDownload

    /**
     * WhereSheetView.startAndSelect: register the model as a place, make it
     * current, start the download.
     *
     * The place is activated either way. The gate decides only whether the BYTES
     * move now — a user who picks a model and then says "wait for wi-fi" has
     * still chosen that model, and making them choose it twice would be the
     * wrong reading of a question about data.
     */
    fun startAndSelect(model: LocalModel): Boolean {
        // #68: a download that can't fit is refused before anything is selected or asked — the failure names itself on the
        // row (LocalModelDownloader.spaceShortfall) and the sheet stays up, rather than closing onto a chat with nothing coming.
        if (!localStorage.isInstalled(model) && !localDownloads.isDownloading(model.id) && localDownloads.spaceShortfall(model) != null)
            return localDownloads.start(model)   // refuses again and records why on the row: false
        // the record that LANDED, by the id addProvider returns — never the one minted here (a fold keeps another id)
        val provider = _providers.value.firstOrNull { it.localModelID == model.id }
            ?: Provider.local(model).let { minted -> providerStore.addProvider(minted).let { id -> _providers.value.first { it.id == id } } }
        activate(provider.model, provider)
        if (localStorage.isInstalled(model)) return true
        _pendingCellularDownload.value = CellularDownloadRequest.resolve(
            model, pathIsExpensive = network.isMobileData, pathIsConstrained = network.isConstrained,
        ) { m, net -> localDownloads.start(m, network = net) }
        return true
    }

    /**
     * The user's answer. A null [network] is a dismissal and starts nothing —
     * closing the question is not consent to spend the data.
     */
    fun answerCellularDownload(network: DownloadNetwork?) {
        val pending = _pendingCellularDownload.value ?: return
        _pendingCellularDownload.value = null
        // The answer IS the allowance: "wait for wi-fi" is a WIFI_ONLY job that parks on mobile data, "download now"
        // is ANY. This dropped the choice and started every download the same way until 2026-09-24.
        if (network != null) localDownloads.start(pending.model, network = network)
    }

    /**
     * #65 4a: the ONE "installed" of the held send — the model RUNS on this phone (whichever bundle [LocalModelStorage.ref]
     * resolves). The composer's may-this-hold, the release's may-this-go and the stopped check all ask this; three
     * different ones let the image model's second download (same id, NPU bundle there) hold a question and eat it.
     */
    fun heldModelRunnable(id: String): Boolean = localStorage.ref(id, socModel) != null

    /** #65 4a rule 3: the downloads as they are now, into the holds: a model with no running job and no file ends its holds. */
    fun recheckHeldDownloads() = heldSends.downloadsChanged(localDownloads.jobs.value.keys, ::heldModelRunnable)

    /** WhereSheetView.deleteWeights: the download stops, the failure clears, the bundle goes, the place goes with it. */
    fun deleteWeights(model: LocalModel) {
        localDownloads.cancel(model.id); localDownloads.clearFailure(model.id)
        localStorage.delete(model); refreshLocalRunnable()
        // #65 4a rule 3: a delete of a landed file starts and stops no job, so the jobs never emit: re-check the holds here,
        // or a hold on the deleted file survives and a later download sends it.
        recheckHeldDownloads()
        _providers.value.filter { it.localModelID == model.id }.forEach { remove(it.id) }
    }

    /** Stamps a model as used and re-reads the list so the section reflects it. */
    fun recordUse(provider: Provider) { ProviderRecents.recordUse(store, provider) }

    /** What has answered lately, newest first — the Where sheet's "recently used" rows. */
    fun recentlyUsed(limit: Int = 3): List<WhereRecentEntry> = ProviderRecents.recentlyUsed(store, _providers.value, limit)

    /** Tapping a recent: re-equip the model on its provider and make it active. */
    fun activateRecent(entry: WhereRecentEntry) {
        val live = _providers.value.firstOrNull { it.id == entry.providerID } ?: return
        _providers.value = _providers.value.map { if (it.id == live.id) it.equipping(entry.modelID) else it }
        select(live.id)
    }

    /** The trust sheet's "re-verify": keep the record on screen while the fresh one loads. */
    fun reverify() = session.reverify()
    /** The send ask's "retry check" (iOS ChatView, 275fc3a0): a refetch already in flight answers it, never a second on top. */
    fun retryVerification() = session.retryVerification()
    /** Bounded and TTL-gated (an hour); a failed fetch keeps whatever the persisted snapshot held. */
    fun loadAuditIndex() = AuditIndex.shared.loadIfNeeded(scope)

    /** Removes the provider AND its stored key — an add/delete cycle must not leave an orphaned secret. */
    /** Delete all chats: the last passing file goes with them (audit L4), off the main thread; no queued write lands after it. */
    fun forgetLastPassing() { scope.launch(Dispatchers.IO) { lastPassing.clear() } }

    fun remove(id: String) {
        val removed = _providers.value.firstOrNull { it.id == id }
        removed?.let { credentials.removeSecrets(it) }
        // "delete provider" for near.ai clears the sealed-model ids (iOS ProviderStore.removeProvider, d2d70d45), but only with the last
        // near.ai setup: D2 (the maintainer's process: pm's call, 2026-12-18) — a delete never wipes another setup's seal record
        removed?.let { session.sealedModels.setupRemoved(it, _providers.value) }
        // ...and its host's last passing records (iOS ProviderStore.removeProvider, 684ef588) — only with the host's last setup:
        // two setups on one near.ai host share its records, and removing one dropped the kept one's (audit L3)
        removed?.let { r -> ai.teemoon.confidential.LastPassingStore.hostReleased(r.openAIBaseUrl, _providers.value.filter { it.id != id }.map { it.openAIBaseUrl }) }
            ?.let { host -> scope.launch(Dispatchers.IO) { lastPassing.drop(host) } }
        _providers.value = _providers.value.filterNot { it.id == id }
        // the last near.ai setup gone takes Intel's collateral and NVIDIA's key set off the disk (iOS ProviderStore, 815b503f)
        if (removed?.isNearAI == true && _providers.value.none { it.isNearAI }) ai.teemoon.confidential.NearSdk.clearKept(dirs.noBackup)
        // ...and the server's saved lists, unless another setup still talks to it (LiveCatalogStore.forget had no caller,
        // so a list scoped by the key outlived both; the local audit, 2026-10-13)
        if (removed != null && _providers.value.none { it.presetMatchKey == removed.presetMatchKey }) catalogStore.forget(removed.endpoint)
        if (_selectedId.value == id) { _selectedId.value = _providers.value.firstOrNull()?.id; session.refreshAttestation() }
        persist()
    }

    fun dismissProblem() { _configProblem.value = null }

    /** Saves THROUGH the store's last snapshot, so probe facts, per-model capabilities and lastUsedAt survive. */
    private fun persist() {
        // A move left capabilities unknown (Provider.withModel); refill each from its model's own row before the
        // projection reads them, as ProviderStore.save does (iOS).
        _providers.value = _providers.value.map(::refillCapabilities)
        store.save(_providers.value, _selectedId.value)
    }

    private fun refillCapabilities(p: Provider): Provider = store.refilled(p)

    companion object {
        /** iOS: `BraveWebSearchTool.keychainKey`. */
        const val BRAVE_ACCOUNT = "brave-grounding"
    }
}

/** [IncidentFirstSeen.Store] over SharedPreferences (iOS: UserDefaults), iOS's keys; a key once written is never overwritten. */
private class PrefsIncidentFirstSeenStore(private val prefs: android.content.SharedPreferences) : IncidentFirstSeen.Store {
    override fun get(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0L) else null
    @Synchronized override fun putIfAbsent(key: String, ms: Long) { if (!prefs.contains(key)) prefs.edit().putLong(key, ms).apply() }
}

/**
 * [AuditIndex.Store] over two files: the index bytes exactly as fetched, and the fetch time. Written atomically.
 *
 * [disk] (1.2.2, DiskLane): AuditIndex.loadIfNeeded is called from the chat's composition on the main thread and asks for
 * the snapshot there; its refresh resumes on the main scope and saves there. On the app's lane the three files are read
 * once, starting at construction, and a caller that asks first waits for that read; a write changes what the store
 * answers at once and its file work is queued behind the read, in the order asked. The default reads at every ask, as before.
 */
internal class FileAuditIndexStore(private val dir: File, private val disk: DiskLane = DiskLane.Inline) : AuditIndex.Store {
    private val indexFile get() = File(dir, "index.json")
    private val stampFile get() = File(dir, "fetched-at")
    private val etagFile get() = File(dir, "etag")
    private class Snapshot(val index: ByteArray?, val fetchedAtMs: Long?, val etag: String?)
    private class Held(val value: Snapshot) : DiskLane.Loaded<Snapshot> { override fun get() = value }
    @Volatile private var held: DiskLane.Loaded<Snapshot>? = if (disk.background) disk.start(::read) else null
    private fun read() = Snapshot(readIndex(), readFetchedAtMs(), readETag())
    private fun snapshot(): Snapshot = held?.get() ?: read()
    /** Memory first (on the lane only), then the file work queued. */
    @Synchronized private fun change(next: (Snapshot) -> Snapshot, files: () -> Unit) {
        held?.let { held = Held(next(it.get())) }
        disk.run { runCatching(files) }
    }

    private fun readIndex(): ByteArray? = runCatching { indexFile.takeIf { it.isFile }?.readBytes() }.getOrNull()
    private fun readFetchedAtMs(): Long? = runCatching { stampFile.readText().trim().toLong() }.getOrNull()
    private fun readETag(): String? = runCatching { etagFile.takeIf { it.isFile }?.readText()?.takeIf { it.isNotEmpty() } }.getOrNull()

    override fun loadIndex(): ByteArray? = snapshot().index
    override fun loadFetchedAtMs(): Long? = snapshot().fetchedAtMs
    override fun save(index: ByteArray, fetchedAtMs: Long) = change({ Snapshot(index, fetchedAtMs, it.etag) }) {
        dir.mkdirs()
        File(dir, "index.json.tmp").apply { writeBytes(index); renameTo(indexFile) }
        File(dir, "fetched-at.tmp").apply { writeText(fetchedAtMs.toString()); renameTo(stampFile) }
    }
    override fun loadETag(): String? = snapshot().etag
    override fun saveETag(etag: String?) = change({ Snapshot(it.index, it.fetchedAtMs, etag) }) {
        if (etag == null) etagFile.delete() else { dir.mkdirs(); File(dir, "etag.tmp").apply { writeText(etag); renameTo(etagFile) } }
    }
    override fun touch(fetchedAtMs: Long) = change({ Snapshot(it.index, fetchedAtMs, it.etag) }) {
        dir.mkdirs(); File(dir, "fetched-at.tmp").apply { writeText(fetchedAtMs.toString()); renameTo(stampFile) }
    }
    override fun clear() = change({ Snapshot(null, null, null) }) { indexFile.delete(); stampFile.delete(); etagFile.delete() }
}
