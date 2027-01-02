import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Field
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Collections
import java.util.Properties
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // JVM snapshots of the screens with layout risk (test-only; allowlisted in CONTRIBUTING.md). Needs JDK 21+.
    alias(libs.plugins.paparazzi)
    // Consumes the Baseline Profile :macrobenchmark generates (androidx.benchmark; AndroidX, allowlisted).
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    // LiteRT-LM finds a vendor NPU dispatch library by LISTING the directory it is handed
    // (litert_dispatch.cc: "No dispatch library found in <nativeLibraryDir>"), not by dlopen-by-name.
    // Modern packaging leaves .so files inside the APK and that directory EMPTY, so the Tensor
    // dispatcher was present in the APK and never found (Pixel 10 Pro, 2026-09-16). Legacy packaging
    // extracts them at install, which is the only way that directory is populated on API 34+. (Loading
    // from the app's own data directory does work — measured on API 35 — but would mean copying them
    // there on every update; NpuDispatch links to this directory instead.)
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Never strip the prebuilt native libraries. AGP strips them with whatever NDK the build machine happens to
            // have — and skips the step, silently, on a machine without one — so two clean builds of the same tag
            // packed different bytes (release-verify of 1.0.4 (3909): five .so files differed, 4.8 MB of dcap-qvl
            // debug symbols among them). Keeping the symbols costs a few MB and makes the APK a function of the source
            // alone, which is what docs/REPRODUCIBLE.md promises. The upstream releases are already stripped where it
            // matters; the 8-byte deltas on the LiteRT libraries were llvm-strip rewriting section headers.
            keepDebugSymbols += "**/*.so"
        }
    }
    namespace = "ai.teemoon.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "ai.teemoon"
        manifestPlaceholders["appLabel"] = "teemoon"
        minSdk = 34
        targetSdk = 37
        // Versions follow iOS: versionName is the iOS release this build is ported
        // from — "-beta.N" until every port has caught up with that release's tag (the 1.0.4 tree is
        // teemoon-ios a411f18; drift 0 since 2026-10-02, kit 0.5.0) — and versionCode is that release's iOS build
        // number × 100 + the beta number, 99 for the release itself. 1.0.4 is iOS build 38: 1.0.4-beta.1 → 3801, beta.2 → 3802,
        // 1.0.4 → 3899, and iOS's next build starts above both, so Play's codes only ever rise.
        versionCode = 3925   // 1.3.3 (3925); 1.3.2 (3924); 1.3.1 (3923); 1.3.0 (3922); 1.2.1 (3921); 1.2.0 (renamed from 1.1.2): light mode that follows the phone (Lift), jump to the latest message, the key-rejected and stale-answer send asks, near.ai's 6–8 nov incident warning and the exposed-chats filter (3920); 1.1.1: every enclave near.ai lists is checked and the trust screens say who holds the key (key-custody copy v2), a model key with no quote blocks (iOS 1.1.1 quick patch) (3919); 1.1.0: import chats from near.ai private chat (IMPORT_NEAR.md draft 8), a chat named once by its first question, the sources chip under a reply that thinks (iOS) (3918); 1.0.6 (internal track, then production): the near.ai signature verifier (ed25519 against the quote-bound key, gateway at most GatewayTrustOnly, NRAS JWT checked, TCB allow-list) and the 1.0.6 performance work — kept on-device conversation, shared connection pool, late reply-signature check, day-resolved {{datetime}} with the minute on the turn, Fireworks session affinity, streamed markdown recomposing only the typed block, Think Harder on the newest reply (high effort, 8192 out), low effort by default, per-turn "[Sent at …]" notes and {{date}}, a 600 s header wait (iOS 1.0.6 build 45) (3917); 1.0.5: saved Fireworks setups on kimi-k2p6 move to kimi-k3 with a notice (3916, iOS); the developer card shows decode and prefill for on-device turns, no drafter asked of the 8 Elite NPU (3914); 1.0.4 on LiteRT-LM 0.18.0 / LiteRT 2.3.0 (3913); 1.0.4 with the 2026-10-13/14 audit fixes: key hygiene, notification channels, clipboard expiry, seeding gate (3912); 3911 1.0.4 pinned dark and running LiteRT as iOS does (thinking off, 4800 cap), search payload sized to the bundle's window (3911); 3910 the first verified rebuild; 3908 the Play review build; 3899 the first 1.0.4
        // 1.3.0: the version this line ships (called 1.2.2 until 2026-12-27; the dev app's version line reads "1.3.0 beta"). versionCode
        // is set at the cut, and it only counts up.
        versionName = "1.3.3"
        testInstrumentationRunner = "ai.teemoon.app.TeemoonTestRunner"   // arms UiTestSeeding (UiTestSeeding.armed)
    }
    // The one emulator job (CONTRIBUTING.md): `./gradlew pixelDebugAndroidTest` runs the device suites on a
    // managed AOSP ATD image — no device on the desk, no laptop-side script. (SmokeTest, its first test, was removed
    // 2026-10-14: every label it tapped was gone, and its search assertion is journey F3.)
    // `-Pteemoon.testRelease=true` (a measuring flag, fix/120-release-measure): the device suites run against `benchmark`, the
    // shipping release's configuration (not debuggable, the same minify setting as release: none, signed with the debug key so
    // the test APK can instrument it, seeding armed by its build type), with `-Pteemoon.e2eId=true` installed as ai.teemoon.e2e.
    // A debuggable build runs the UI thread far slower than the release that ships (2026-10-12: p99 101 ms against 15 ms), so a
    // frame budget is judged on this one. `tools/device.sh --release` passes the flag and runs connectedBenchmarkAndroidTest
    // (the Pixel, 2026-12-04: the jump's worst UI frame 64-84 ms debug, 23-30 ms here, pooled over 5 jumps).
    if (project.findProperty("teemoon.testRelease") == "true") testBuildType = "benchmark"
    testOptions {
        // Steady frames for the screen crawl and the capture suites: a screenshot taken mid-transition is a
        // screenshot of nothing in particular, and a golden recorded from one is worse.
        animationsDisabled = true
        // Robolectric reads the merged manifest (the compose test rule's ComponentActivity, debug only) and resources
        unitTests.isIncludeAndroidResources = true
        managedDevices {
            localDevices {
                create("pixel") {
                    device = "Pixel 6"
                    apiLevel = 34
                    systemImageSource = "aosp-atd"
                }
                // JsEngineDriftDeviceTest per WebView version (.github/workflows/device-drift.yml): a Google APIs image, which
                // carries a WebView provider and its JavaScript sandbox service; the ATD image is trimmed for UI tests
                create("drift") {
                    device = "Pixel 6"
                    apiLevel = 35
                    systemImageSource = "google"
                }
            }
        }
    }
    // Release signing (the developer key is ENROLLED in Play App Signing, so Play and the
    // GitHub APK carry one signature). The keys and their passwords live OUTSIDE the repo, in
    // ~/.teemoon-release/keystore.properties (or $TEEMOON_RELEASE_PROPS); without that file a release build is simply
    // unsigned, so every other machine and CI still builds. Play bundles are signed with the UPLOAD key; the GitHub APK
    // with the app-signing key itself: `-Pteemoon.signWith=app`.
    val releaseProps = Properties().apply {
        val f = file(System.getenv("TEEMOON_RELEASE_PROPS") ?: "${System.getProperty("user.home")}/.teemoon-release/keystore.properties")
        if (f.isFile) f.inputStream().use { load(it) }
    }
    // The dev key's three entries. Each from the environment first, then a dev-only properties file, then the release
    // properties file (so a machine that holds only the dev key needs no release file at all).
    val devProps = Properties().apply {
        val f = file(System.getenv("TEEMOON_DEV_PROPS") ?: "${System.getProperty("user.home")}/.teemoon-dev/keystore.properties")
        if (f.isFile) f.inputStream().use { load(it) }
    }
    fun devEntry(env: String, key: String): String? = System.getenv(env) ?: devProps.getProperty(key) ?: releaseProps.getProperty(key)
    val devKey = devEntry("TEEMOON_DEV_KEYSTORE", "devStoreFile")?.let { store ->
        val inRepo = file(store).canonicalFile.startsWith(rootDir.canonicalFile)
        if (inRepo) throw GradleException("the dev keystore is inside the repository ($store): keep it outside, as docs/DEV_BACKUP.md says; no keystore is ever committed")
        val password = devEntry("TEEMOON_DEV_KEYSTORE_PASSWORD", "devPassword")
            ?: throw GradleException("a dev keystore is named but no password is (\$TEEMOON_DEV_KEYSTORE_PASSWORD or devPassword)")
        DevKey(store, password, devEntry("TEEMOON_DEV_KEY_ALIAS", "devKeyAlias") ?: "teemoon-dev")
    }
    signingConfigs {
        if (releaseProps.getProperty("uploadStoreFile") != null) create("upload") {
            storeFile = file(releaseProps.getProperty("uploadStoreFile")); storePassword = releaseProps.getProperty("uploadPassword")
            keyAlias = releaseProps.getProperty("uploadKeyAlias"); keyPassword = releaseProps.getProperty("uploadPassword")
        }
        if (releaseProps.getProperty("appSigningStoreFile") != null) create("appSigning") {
            storeFile = file(releaseProps.getProperty("appSigningStoreFile")); storePassword = releaseProps.getProperty("appSigningPassword")
            keyAlias = releaseProps.getProperty("appSigningKeyAlias"); keyPassword = releaseProps.getProperty("appSigningPassword")
        }
        // The dev app's OWN key: ai.teemoon.dev stops carrying the
        // app-signing key, so the key that signs what users install is no longer needed to put a build on the dev phone.
        // `-Pteemoon.signWith=dev`, with `-Pteemoon.devId=true`. Path, password and alias come from OUTSIDE the repo
        // (devKey above: $TEEMOON_DEV_KEYSTORE / _PASSWORD / _ALIAS, else ~/.teemoon-dev/keystore.properties or
        // $TEEMOON_DEV_PROPS, else the release properties file's devStoreFile / devPassword / devKeyAlias). No key and no
        // keystore is ever in this repository, and a dev keystore path inside it is refused. docs/DEV_BACKUP.md makes the key.
        devKey?.let { k -> create("dev") {
            storeFile = file(k.store); storePassword = k.password; keyAlias = k.alias; keyPassword = k.password
        } }
    }
    buildTypes {
        // `-Pteemoon.devId=true`: the build installs as ai.teemoon.dev, BESIDE the store build. The dev phone runs
        // the Play build with its owner's data; installing a build over it means an uninstall, which wipes it
        // (2026-09-17). With its own id the test app has its own data and the owner's app is never touched. Off by
        // default, so the AVD's ai.teemoon (and the weights pushed into it) stay where every script expects them.
        // Both build types take it: a DEBUG dev build misses a frame in four on the Pixel (99th percentile 101 ms vs
        // 15 ms for the release build, 2026-10-12), so motion and feel are judged on a RELEASE dev build —
        // `assembleRelease -Pteemoon.devId=true -Pteemoon.signWith=app -Pteemoon.abi=arm64`.
        val devId = project.findProperty("teemoon.devId") == "true"
        if (devId && !file("src/devTools").isDirectory)
            throw GradleException("-Pteemoon.devId=true: this source tree has no dev build (app/src/devTools is not in it): build without the property")
        // `-Pteemoon.e2eId=true`: a THIRD app, ai.teemoon.e2e, for device suites on the dev phone. The release dev build
        // there carries the owner's keys and chats and is signed with the app key, so a debug build cannot replace it
        // without an uninstall, which wipes it — and the suites' seeding would replace its places anyway (2026-10-13).
        // The e2e app has its own data and is uninstalled after the run. iOS does the same (ai.teemoon.app.e2e).
        val e2eId = project.findProperty("teemoon.e2eId") == "true"
        getByName("debug") {
            if (devId) { applicationIdSuffix = ".dev"; manifestPlaceholders["appLabel"] = "teemoon dev" }
            if (e2eId) { applicationIdSuffix = ".e2e"; manifestPlaceholders["appLabel"] = "teemoon e2e" }
            // A DEBUG dev build is signed with the dev key when asked (`-Pteemoon.devId=true -Pteemoon.signWith=dev`):
            // the phone's dev app carries the dev key, and a debug-key build of its id can only
            // replace it through an uninstall, which loses its data, so checkSigningDebugApk refuses one. The androidTest APK
            // takes the same key. The checks on signWith=dev (a dev id, a dev keystore named) are the release block's, below.
            if (devId && project.findProperty("teemoon.signWith") == "dev") signingConfigs.findByName("dev")?.let { signingConfig = it }
        }
        getByName("release") {
            if (devId) { applicationIdSuffix = ".dev"; manifestPlaceholders["appLabel"] = "teemoon dev" }
            // nothing is minified today; the rules are here so that turning R8 on later cannot strip the verifier's engine
            proguardFiles("proguard-rules.pro")
            val signWith = project.findProperty("teemoon.signWith")
            // The two keys never cross, refused here at configuration and checked again on
            // the packaged file (checkSigning<Variant>Apk/Bundle below, tools/check_signing.py):
            //  - the dev key signs the dev app and nothing else, and a build asked for under it is never handed over unsigned;
            //  - the app key (and the upload key) never signs ai.teemoon.dev. The one-build exception that moved the old dev
            //    app to the dev key is gone: the move was made on 2026-12-19 (docs/DEV_BACKUP.md), and no flag says otherwise;
            //  - a dev release with no signWith is left unsigned, never signed with the upload key by default.
            if (signWith == "dev" && !devId) throw GradleException("-Pteemoon.signWith=dev is for the dev app only: add -Pteemoon.devId=true")
            if (signWith == "dev" && signingConfigs.findByName("dev") == null)
                throw GradleException("-Pteemoon.signWith=dev: no dev keystore named (TEEMOON_DEV_KEYSTORE, or devStoreFile in ~/.teemoon-dev/keystore.properties; docs/DEV_BACKUP.md)")
            if (devId && signWith == "app")
                throw GradleException("the app key never signs ai.teemoon.dev: build the dev app with -Pteemoon.signWith=dev (docs/DEV_BACKUP.md)")
            val which = when (signWith) { "app" -> "appSigning"; "dev" -> "dev"; else -> if (devId) null else "upload" }
            which?.let { signingConfigs.findByName(it) }?.let { signingConfig = it }
            // ABIs. LiteRT-LM ships arm64-v8a and x86_64 only; the 32-bit armeabi-v7a and x86 libraries in the
            // dependency set (bundled SQLite; until also dcap-qvl and JNA) would let a 32-bit-only phone install an app whose
            // on-device model then fails to load. Dropping them makes Play refuse those devices instead. x86_64 stays
            // for the Play bundle (Play serves one ABI per device, so phones never download it; Intel Chromebooks need
            // it). `-Pteemoon.abi=arm64` is the GitHub door: a universal APK has no per-device split, and x86_64 is
            // 33 MB nobody with a phone can use.
            ndk { abiFilters += if (project.findProperty("teemoon.abi") == "arm64") setOf("arm64-v8a") else setOf("arm64-v8a", "x86_64") }
        }
        // `benchmark`: what :macrobenchmark measures. A release build (a debuggable one measures the interpreter, not the
        // app), profileable so the shell can trace it, signed with the debug key so any machine can build and install it,
        // and installed as ai.teemoon.benchmark — beside the AVD's ai.teemoon and its pushed weights, never over a store
        // build. Its seeding arm is the build type itself (BENCHMARK_SEEDING below, UiTestSeeding.consumeArm). Never shipped.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isDebuggable = false
            isProfileable = true
            // the measuring flag's runs (teemoon.testRelease, with teemoon.e2eId) install as the e2e app, uninstalled after the run
            applicationIdSuffix = if (e2eId) ".e2e" else ".benchmark"
            if (e2eId) manifestPlaceholders["appLabel"] = "teemoon e2e"
        }
    }
    // buildConfig: BuildConfig.DEBUG gates DebugDiagnostics (StrictMode, JankStats) to debug builds.
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    // The isolated image decoder's Wuffs (IMAGES.md §2). Both versions pinned: the reproducible build
    // depends on the same NDK and CMake on every machine that builds a release.
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // AGP 9 removed kotlinOptions; the bytecode target stays 17 (Android), the build JDK is whatever runs Gradle.
}

// BuildConfig.BENCHMARK_SEEDING: true only for the measured build types, where seeding cannot be armed the debuggable
// way (UiTestSeeding.consumeArm). Set per variant rather than per build type so the Baseline Profile plugin's own
// build types, which it creates from `release`, get it too. Every shipped variant reads false.
/*
 * The store build cannot be seeded, checked INSIDE the build (1.2.0 audit, 2026-12-08). tools/check_release_seeds.py reads a
 * packaged APK / AAB for the seeding hooks and the removed trust overrides ((a)-(e) in its docstring). It ran in the release
 * workflow and merge_on_green only, so a hand-run `bundleRelease` / `assembleRelease` could hand over a seeded artifact. Now
 * every variant that compiles src/seedingOff (the store's `release`, and the dev build made from it) registers one task per
 * artifact that reads the FINAL file (SingleArtifact.BUNDLE, SingleArtifact.APK) and the lifecycle task depends on it, so a
 * finding makes the gradle invocation exit non-zero. It only reads: it declares no outputs and writes nothing, so the
 * artifact's bytes are what they were without it (sha256-identical, measured on fix/120-seed-hook). It needs python3 and
 * dexdump from the build-tools this build resolves (android.buildToolsVersion in the SDK the build uses, never PATH's); if
 * either is missing it fails and says which, never skips.
 */
abstract class CheckReleaseSeeds : DefaultTask() {
    /** The packaged artifact: the .aab, or the APK directory (its .apk files; output-metadata.json is ignored). */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val packaged: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val script: RegularFileProperty
    @get:Input abstract val dexdump: Property<String>
    /** The dev app's build (`-Pteemoon.devId=true`): it may carry DEV_BUILD_TIME, finding (f), and nothing else changes.
     *  tools/check_release_seeds.py only: the dev-tools check (checkReleaseDevTools…) takes no such flag and sets false. */
    @get:Input abstract val devApp: Property<Boolean>
    /** What a finding means, for the failure line (this task also runs tools/check_release_devtools.py). */
    @get:Input abstract val finding: Property<String>
    /** Delete the checked artifact when the check fails, so no file that failed is left in build/outputs to be handed on. */
    @get:Input abstract val deleteOnFailure: Property<Boolean>
    @get:Inject abstract val execOps: ExecOperations

    @TaskAction fun run() {
        val dd = File(dexdump.get())
        val check = script.get().asFile.nameWithoutExtension
        if (!dd.canExecute()) throw GradleException("$check: no dexdump at $dd (the build's own build-tools). " +
            "Install that build-tools version (sdkmanager \"build-tools;${dd.parentFile.name}\"); the store build is not handed over unchecked.")
        try { execOps.exec { commandLine("python3", "--version"); standardOutput = ByteArrayOutputStream() } }
        catch (e: Exception) { throw GradleException("$check: python3 is not on PATH; it runs tools/$check.py on the store build.", e) }
        val files = packaged.asFileTree.files.filter { it.name.endsWith(".apk") || it.name.endsWith(".aab") }.sorted()
        if (files.isEmpty()) throw GradleException("$check: no .apk or .aab in ${packaged.files}: nothing was checked")
        for (f in files) {
            val rc = execOps.exec {
                commandLine(listOf("python3", "-I", script.get().asFile.path) + (if (devApp.get()) listOf("--dev-app") else emptyList()) + f.path)
                environment("DEXDUMP", dd.path)
                isIgnoreExitValue = true
            }.exitValue
            if (rc != 0) {
                val gone = deleteOnFailure.getOrElse(false) && f.delete()
                throw GradleException("$check FAILED on ${f.name} (exit $rc): ${finding.get()}; see the findings above" +
                    if (gone) ". The artifact was deleted." else "")
            }
        }
    }
}

/**
 * VerifierTiming's fixtures: upstream's offline SNP report and CRL and TDX quote and collateral, copied from the
 * vendored SDK (unedited) into assets/verifier-timing/ of the seeding variants (debug and the measured build types) only.
 */
abstract class VerifierTimingFixtures : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val files: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun copy() {
        val dir = outputDir.get().asFile.resolve("verifier-timing")
        outputDir.get().asFile.deleteRecursively()
        dir.mkdirs()
        for (f in files.files) f.copyTo(dir.resolve(f.name))
    }
}

/*
 * near.ai's verifier assets are in the packaged app, at their pins (design docs/JSENGINE_VERIFIER_DESIGN.md §6). The modules run
 * in Jetpack JavaScriptEngine; what the app must carry is data: the two pinned modules, the pinned glue (verifier-glue.js) and the
 * six self-test requests, as Java resources under ai/near/inference/verifier/. A build missing one, or carrying one off its pin,
 * would be couldn't-check on every phone, so it does not ship. tools/check_verifier_assets.py reads the FINAL APK / AAB of EVERY
 * variant and reads the pins from the SDK's own sources (VerifierModule.kt, VerifierGlue.kt): one source. Like CheckReleaseSeeds it
 * only reads and declares no outputs; python3 is all it needs. (Until the engine change this place held check_verifier_classes
 * and check_verifier_profile, for the bytecode Chicory generated; no code is generated now.)
 */
abstract class CheckVerifierAssets : DefaultTask() {
    /** The packaged artifact: the .aab, or the APK directory (its .apk files). */
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val packaged: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val script: RegularFileProperty
    /** The SDK's sources the pins are read from. */
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sdkSources: DirectoryProperty
    @get:Inject abstract val execOps: ExecOperations

    @TaskAction fun run() {
        try { execOps.exec { commandLine("python3", "--version"); standardOutput = ByteArrayOutputStream() } }
        catch (e: Exception) { throw GradleException("check_verifier_assets: python3 is not on PATH; it runs tools/check_verifier_assets.py on the packaged app.", e) }
        val files = packaged.asFileTree.files.filter { it.name.endsWith(".apk") || it.name.endsWith(".aab") }.sorted()
        if (files.isEmpty()) throw GradleException("check_verifier_assets: no .apk or .aab in ${packaged.files}: nothing was checked")
        for (f in files) {
            val rc = execOps.exec {
                commandLine("python3", "-I", script.get().asFile.path, "--sdk", sdkSources.get().asFile.path, f.path)
                isIgnoreExitValue = true
            }.exitValue
            if (rc != 0) throw GradleException("check_verifier_assets FAILED on ${f.name} (exit $rc): near.ai's verifier assets are missing or off their pins, so every near.ai verify would be couldn't-check; see the findings above")
        }
    }
}

// The dev app's build minute (DEV_BUILD_TIME below). A ValueSource so the configuration cache re-reads it on every build.
abstract class BuildMinute : ValueSource<Long, ValueSourceParameters.None> {
    override fun obtain(): Long = System.currentTimeMillis() / 60_000 * 60_000
}

/** The packaging tasks that write [kind]'s final file: `package<Variant>` for the APK, `sign<Variant>Bundle` for the bundle. */
fun packagingTask(kind: String, cap: String) = if (kind == "Bundle") "sign${cap}Bundle" else "package$cap"

/**
 * Runs [check] right after [packaging] has written its file (the check deletes a file that fails). Gradle does not see
 * that deletion as a change to the packaging task's outputs, so without the second line the next build would call the
 * task up to date and hand over nothing: it reruns whenever its .apk / .aab is missing.
 */
fun Task.checkedBy(check: TaskProvider<*>) {
    finalizedBy(check)
    outputs.upToDateWhen { t -> t.outputs.files.asFileTree.files.any { it.name.endsWith(".apk") || it.name.endsWith(".aab") } }
}

val benchmarkBuildTypes = setOf("benchmark", "nonMinifiedRelease", "benchmarkRelease")
// `-Pteemoon.devVersionCode=<n>`: the dev app's own build number, one higher for every dev build that is handed out (2026-12-27): Android refuses the
// same or a lower one as an update. The dev app only, and above the last one handed out before this switch; the store's stays the one above.
val lastDevVersionCode = 392401
val devVersionCode: Int? = (project.findProperty("teemoon.devVersionCode") as String?)?.let { given ->
    if (project.findProperty("teemoon.devId") != "true") throw GradleException("-Pteemoon.devVersionCode is for the dev app only: add -Pteemoon.devId=true")
    given.toIntOrNull()?.takeIf { it > lastDevVersionCode && it <= 2_100_000_000 }
        ?: throw GradleException("-Pteemoon.devVersionCode=$given: the dev app's build number is a whole number above $lastDevVersionCode")
}

// `-Pteemoon.playId=true`: teemoon play (an empty build, separate from the dev one, for trying
// onboarding), a FOURTH app, ai.teemoon.app.play, labelled teemoon play with its own icon, beside the store
// app (ai.teemoon) and the dev one. Its own id is its own data: its own data directory, keystore entries and FileProvider
// authority (`${applicationId}.files`); the app declares no other authority or account type. It alone compiles settings › start
// over (src/playOnly, behind the seam in src/playOn); every other build compiles src/playOff's no-op instead, so the store's
// dex holds none of it (PlayBuildGuardTest; tools/check_play_build.py on the APK). iOS makes it a build configuration that
// defines PLAY; a property, as for the store and the dev id, keeps every task name and REPRODUCIBLE.md's recipe as they are
// (docs/ANDROID_NATIVE.md). Debug and release take it, as the dev id: the id is the whole one, not a suffix of ai.teemoon.
val playId = project.findProperty("teemoon.playId") == "true"
val playBuildTypes = setOf("debug", "release")
if (playId && (project.findProperty("teemoon.devId") == "true" || project.findProperty("teemoon.e2eId") == "true"))
    throw GradleException("teemoon.playId cannot be combined with teemoon.devId or teemoon.e2eId: each names its own app")
// The settings version line's sha (VersionLine): `git rev-parse --short HEAD` at configure time, "unknown" when
// git is absent or this is not a checkout. Lazy: read only if a variant shows it (configuration still sees the debug variant on
// a release build, so git may run then, but no release variant's value depends on what it answers).
/** The dev key's entry, read from outside the repo (android.signingConfigs, "dev"). Never printed. */
data class DevKey(val store: String, val password: String, val alias: String)

/*
 * Which key signed the packaged release, against the id it installs as: the app key
 * and the upload key never sign ai.teemoon.dev, the dev key never signs anything else. The configuration already refuses
 * the flags that would ask for that (buildTypes.release above); this reads the FINAL file, as the seed check does, so a
 * dev keystore that is secretly the app keystore, or a signing config set some other way, is caught too. The keystores'
 * certificate AND public-key digests are read here, at execution (passwords stay out of the log and out of every message),
 * and tools/check_signing.py compares them with the artifact's signers (apksigner for an APK, keytool for a bundle). The
 * release keys are also always pinned (tools/signing_pins.json, passed as [pins]), so a machine without the release
 * properties still knows the app key. The check runs as soon as the package or sign task has written the file
 * (finalizedBy, below), and a file that fails it is deleted.
 */
abstract class CheckSigning : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val packaged: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val script: RegularFileProperty
    @get:Input abstract val apksigner: Property<String>
    @get:Input abstract val applicationId: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    /** tools/signing_pins.json: the release keys' and the dev key's public digests; read by check_signing.py on every run. */
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val pins: RegularFileProperty
    /** role, store, alias, password; NUL-separated. Internal: a password is never an input that is printed or hashed into a cache key. */
    @get:Internal abstract val keys: ListProperty<String>
    @get:Inject abstract val execOps: ExecOperations

    /** The certificate's and the public key's SHA-256: one key under a fresh certificate is still that key. Null when the
     *  keystore's password is not on this machine (the caller then has the key checked by its committed pin). */
    private fun fingerprints(role: String, store: String, alias: String, password: String): Pair<String, String>? = if (password.isEmpty()) null else try {
        val ks = KeyStore.getInstance(File(store), password.toCharArray())
        val cert = ks.getCertificate(alias) ?: throw GradleException("checkSigning: the $role keystore at $store has no entry $alias")
        fun hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
        hex(cert.encoded) to hex(cert.publicKey.encoded)
    } catch (e: GradleException) { throw e } catch (e: Exception) {
        throw GradleException("checkSigning: the $role keystore at $store could not be read (${e.javaClass.simpleName}); its signature is not checked blind")
    }

    @TaskAction fun run() {
        val tool = File(apksigner.get())
        if (!tool.canExecute()) throw GradleException("checkSigning: no apksigner at $tool (the build's own build-tools); a release is not handed over with its signer unchecked")
        val args = ArrayList<String>()
        for (k in keys.get()) {
            val (role, store, alias, password) = k.split("\u0000")
            // Headless builds: the app keystore's password lives in the OS keychain and
            // needs a person, so a dev-key build with no one at the desk cannot open it. A named keystore whose password is
            // not here is checked by its role's COMMITTED pin (check_signing.py --pin-checked, which fails a role with no
            // pin and prints which key it pin-checked); never skipped silently. A keystore with a password is still read,
            // and a read that fails (a wrong password, a damaged file) still fails the build.
            val read = fingerprints(role, store, alias, password)
            if (read == null) {
                val pinRole = if (role == "app") "app-signing" else role
                logger.lifecycle("checkSigning: the $pinRole keystore at $store has no password on this machine: its key is checked by the committed $pinRole pin in tools/signing_pins.json")
                args += listOf("--pin-checked", pinRole)
                continue
            }
            val (cert, key) = read
            // the upload key is an app key: it never signs the dev id either
            args += when (role) { "dev" -> listOf("--dev-cert", cert, "--dev-pubkey", key); "upload" -> listOf("--upload-cert", cert, "--upload-pubkey", key)
                else -> listOf("--app-cert", cert, "--app-pubkey", key) }
        }
        args += listOf("--pins", pins.get().asFile.path)
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val files = packaged.asFileTree.files.filter { it.name.endsWith(".apk") || it.name.endsWith(".aab") }.sorted()
        if (files.isEmpty()) throw GradleException("checkSigning: no .apk or .aab in ${packaged.files}: nothing was checked")
        for (f in files) {
            val rc = execOps.exec {
                commandLine(listOf("python3", "-I", script.get().asFile.path, f.path, "--app-id", applicationId.get(), "--min-sdk", minSdk.get().toString()) +
                    args)
                environment("APKSIGNER", tool.path); environment("KEYTOOL", keytool)
                isIgnoreExitValue = true
            }.exitValue
            if (rc != 0) {
                val gone = f.delete()
                throw GradleException("check_signing FAILED on ${f.name} (exit $rc): the app key and the dev key crossed; see the findings above" +
                    if (gone) ". The artifact was deleted." else "")
            }
        }
    }
}

val devSha: String by lazy {
    try {
        providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD"); isIgnoreExitValue = true }
            .standardOutput.asText.get().trim().ifEmpty { "unknown" }
    } catch (e: Exception) { "unknown" }
}
val checkSdkImport = tasks.register<Exec>("checkSdkImport") {
    group = "verification"
    description = "near.ai's SDK is checked out at the commit this one names"
    workingDir = rootDir
    commandLine("python3", "-I", "tools/sdk_import.py")
}

androidComponents {
    // The Baseline Profile plugin's own build types (copies of `release`, which the plugin creates in ITS finalizeDsl, so a
    // buildTypes block never sees them): the same id and key as `benchmark`. Without this, generating a profile on the
    // AVD tried to install a release-keyed ai.teemoon over its debug-keyed one — refused, here; an uninstall would wipe it.
    finalizeDsl { ext ->
        ext.buildTypes.matching { it.name == "nonMinifiedRelease" || it.name == "benchmarkRelease" }.configureEach {
            signingConfig = ext.signingConfigs.getByName("debug")
            applicationIdSuffix = ".benchmark"
        }
    }
    onVariants { variant ->
        val on = variant.buildType in benchmarkBuildTypes
        variant.buildConfigFields?.put("BENCHMARK_SEEDING", com.android.build.api.variant.BuildConfigField("boolean", on.toString(), "measured build: the build type arms seeding"))
        // DEV_SHA: the commit a debug or dev build was made from, for the settings version line (VersionLine). Every other
        // variant, the store's `release` above all, gets the constant null, whatever git says. release-verify.yml rebuilds a
        // tag and compares the APK byte for byte, so the release variant may embed nothing that varies (no timestamp, no sha).
        // Even the tag's own sha is left out: a fresh clone and a dirty or detached checkout would disagree, and a dev build
        // made with `-Pteemoon.devId=true` (the Pixel's release dev build, ai.teemoon.dev) is not a verified build anyway.
        val showsSha = variant.buildType == "debug" || project.findProperty("teemoon.devId") == "true" || playId
        variant.buildConfigFields?.put("DEV_SHA", com.android.build.api.variant.BuildConfigField("String",
            if (showsSha) "\"$devSha\"" else "null", "the settings version line's sha; null in a store build"))
        // DEV_BUILD_TIME: when the dev app (`-Pteemoon.devId=true`, ai.teemoon.dev) was built, for its version line's date.
        // ONLY there: no other variant has the field at all — the store's
        // release must stay byte-identical across rebuilds of a tag, and a plain debug build stays up to date between runs of
        // the test loop. VersionLine reads it through DevBuildStamp, which src/buildStampOff makes null everywhere else.
        // The value is a ValueSource wired lazily into the field, so it is read when BuildConfig is generated, not frozen in a
        // reused configuration cache; it is the build's minute (the line shows no seconds), so two builds in one minute
        // share their outputs.
        val stamped = project.findProperty("teemoon.devId") == "true"
        if (stamped) variant.buildConfigFields?.put("DEV_BUILD_TIME", providers.of(BuildMinute::class.java) {}.map {
            com.android.build.api.variant.BuildConfigField("long", "${it}L", "the dev app's build minute, epoch millis") })
        variant.sources.kotlin?.addStaticSourceDirectory(if (stamped) "src/buildStamp/kotlin" else "src/buildStampOff/kotlin")
        // UI-test seeding (UiTestSeeding, LaunchSeeding) compiles only into the variants that can arm it: debug, and the
        // measured build types above. Every other one — the store's `release` — takes the no-op LaunchSeeding, so a store
        // launch never reads a seed extra and its dex holds none of their keys (since seed_near_key_check
        // made seeding a trust surface; tools/check_release_seeds.py reads it from the APK / AAB). iOS compiles its
        // --uitesting hooks out under DEBUG the same way. A source directory per variant, not per build type, so the
        // Baseline Profile plugin's build types get the real one too (they have no source set of their own here).
        // teemoon play (playId above): the seam's half per variant, and everything play-only in this one block
        val play = playId && variant.buildType in playBuildTypes
        variant.sources.kotlin?.addStaticSourceDirectory(if (play) "src/playOn/kotlin" else "src/playOff/kotlin")
        if (play) {
            variant.sources.kotlin?.addStaticSourceDirectory("src/playOnly/kotlin")
            variant.sources.res?.addStaticSourceDirectory("src/playOnly/res")   // the launcher icon with its "play" ribbon
            variant.applicationId.set("ai.teemoon.app.play")
            variant.manifestPlaceholders.put("appLabel", "teemoon play")
        }
        if (variant.buildType == "release") {
            val cap = variant.name.replaceFirstChar { it.uppercase() }
            tasks.matching { it.name == "pre${cap}Build" }.configureEach { dependsOn(checkSdkImport) }
        }
        // near.ai's verifier assets in the packaged app (CheckVerifierAssets above): every variant, one task per artifact, each a
        // dependency of its lifecycle task
        run {
            val cap = variant.name.replaceFirstChar { it.uppercase() }
            for ((kind, artifact) in listOf("Bundle" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE),
                                           "Apk" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))) {
                val check = tasks.register<CheckVerifierAssets>("checkVerifierAssets$cap$kind") {
                    group = "verification"
                    description = "tools/check_verifier_assets.py on the packaged ${variant.name} ${kind.lowercase()}"
                    packaged.from(artifact)
                    script.set(rootProject.layout.projectDirectory.file("tools/check_verifier_assets.py"))
                    sdkSources.set(rootProject.layout.projectDirectory.dir("vendor/inference-sdk/kotlin/verifier/src/main/kotlin"))
                }
                val lifecycle = if (kind == "Bundle") "bundle$cap" else "assemble$cap"
                tasks.matching { it.name == lifecycle }.configureEach { dependsOn(check) }
                // Every path that installs the APK runs the check first (second security review, 2026-12-19): installDebug,
                // the connected and managed-device test tasks (tools/device.sh, tools/live_cloud_suite.sh
                // install that way) never ran assemble. package<Variant> makes the APK the check reads, so it cannot depend on it:
                // it is finalized by it, which fails the build on a finding whenever the APK is packed.
                if (kind == "Apk") {
                    tasks.matching { it.name == "package$cap" }.configureEach { finalizedBy(check) }
                    // By name, the tasks that put the app on a device (security review of d2e4f445, 2026-12-19). The managed devices
                    // and groups are read from testOptions, so a new one is covered the day it is added.
                    val managed = android.testOptions.managedDevices
                    val installs = setOf("install$cap", "install${cap}AndroidTest", "connected${cap}AndroidTest", "allDevices${cap}AndroidTest") +
                        managed.allDevices.names.map { "$it${cap}AndroidTest" } + managed.groups.names.map { "${it}Group${cap}AndroidTest" }
                    tasks.matching { it.name in installs }.configureEach { dependsOn(check) }
                }
            }
        }
        val seeding = variant.buildType == "debug" || on
        variant.sources.kotlin?.addStaticSourceDirectory(if (seeding) "src/seeding/kotlin" else "src/seedingOff/kotlin")
        if (seeding) {
            // VerifierTiming's offline fixtures, in the seeding variants' assets only: copied from the vendored SDK at build time
            val cap = variant.name.replaceFirstChar { it.uppercase() }
            val fixtures = tasks.register<VerifierTimingFixtures>("verifierTimingFixtures$cap") {
                val sdk = rootProject.layout.projectDirectory.dir("vendor/inference-sdk")
                files.from(sdk.file("test-fixtures/turin-with-chain.scale"), sdk.file("rs/src/dstack/fixtures/turin.crl"),
                    sdk.file("go/internal/dcap/testdata/tdx_quote"), sdk.file("go/internal/dcap/testdata/tdx_quote_collateral.json"))
                outputDir.set(layout.buildDirectory.dir("generated/verifierTiming/${variant.name}"))
            }
            variant.sources.assets?.addGeneratedSourceDirectory(fixtures, VerifierTimingFixtures::outputDir)
        }
        if (!seeding) {
            // the in-build seed check (CheckReleaseSeeds above): one task per artifact, each a dependency of its lifecycle task
            val cap = variant.name.replaceFirstChar { it.uppercase() }
            val buildTools = android.buildToolsVersion   // read here: the provider below must not capture the extension
            val dexdumpPath = androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/$buildTools").file("dexdump").asFile.path }
            for ((kind, artifact) in listOf("Bundle" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE),
                                           "Apk" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))) {
                val check = tasks.register<CheckReleaseSeeds>("checkReleaseSeeds$cap$kind") {
                    group = "verification"
                    description = "tools/check_release_seeds.py on the packaged ${variant.name} ${kind.lowercase()}"
                    packaged.from(artifact)
                    script.set(rootProject.layout.projectDirectory.file("tools/check_release_seeds.py"))
                    dexdump.set(dexdumpPath)
                    devApp.set(stamped)
                    finding.set("this artifact can be seeded or carries a removed trust override")
                    deleteOnFailure.set(false)
                }
                val lifecycle = if (kind == "Bundle") "bundle$cap" else "assemble$cap"
                tasks.matching { it.name == lifecycle }.configureEach { dependsOn(check) }
            }
        }
        // The dev build's own pages (src/devTools: the dev backup and restore) compile only
        // into debug and into a release made with `-Pteemoon.devId=true` — the dev phone's build. Every other variant, the
        // store's `release` (Play bundle and GitHub APK alike) and the measured build types, takes src/devToolsOff's empty
        // list: "no conversation export" stays true of everything that ships. A source tree without src/devTools (the public
        // one) takes the empty list in every variant. As with seeding, the split is checked INSIDE
        // the build: each variant without the dev pages registers one task per artifact that reads the final APK / AAB
        // with tools/check_release_devtools.py, and its lifecycle task depends on it.
        val devTools = variant.buildType == "debug" || (project.findProperty("teemoon.devId") == "true" && variant.buildType == "release")
        // the dev app's launcher icon with its orange "dev" ribbon: under its own id only. No store build has it (tools/check_release_devtools.py, below)
        if (devTools && project.findProperty("teemoon.devId") == "true") variant.sources.res?.addStaticSourceDirectory("src/devIcon/res")
        devVersionCode?.let { code -> variant.outputs.forEach { it.versionCode.set(code) } }
        // a dev build of the release type is one that is handed out: it needs a number of its own. Checked as the build starts, so a debug one goes on
        if (devTools && variant.buildType == "release" && devVersionCode == null) {
            val said = "a dev release needs its own build number: add -Pteemoon.devVersionCode=<n>, higher than the last dev build's (above $lastDevVersionCode)"
            tasks.matching { it.name == "preReleaseBuild" }.configureEach { doFirst { throw GradleException(said) } }
        }
        variant.sources.kotlin?.addStaticSourceDirectory(if (devTools && file("src/devTools").isDirectory) "src/devTools/kotlin" else "src/devToolsOff/kotlin")
        if (!devTools) {
            val cap = variant.name.replaceFirstChar { it.uppercase() }
            val buildTools = android.buildToolsVersion
            val dexdumpPath = androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/$buildTools").file("dexdump").asFile.path }
            for ((kind, artifact) in listOf("Bundle" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE),
                                           "Apk" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))) {
                val check = tasks.register<CheckReleaseSeeds>("checkReleaseDevTools$cap$kind") {
                    group = "verification"
                    description = "tools/check_release_devtools.py on the packaged ${variant.name} ${kind.lowercase()}"
                    packaged.from(artifact)
                    script.set(rootProject.layout.projectDirectory.file("tools/check_release_devtools.py"))
                    dexdump.set(dexdumpPath)
                    devApp.set(false)
                    finding.set("this artifact carries the dev backup, which no store build may")
                    deleteOnFailure.set(true)
                }
                val lifecycle = if (kind == "Bundle") "bundle$cap" else "assemble$cap"
                tasks.matching { it.name == lifecycle }.configureEach { dependsOn(check) }
                // and right after the file is written, whichever task asked for it: a failing file is deleted, not left behind
                tasks.matching { it.name == packagingTask(kind, cap) }.configureEach { checkedBy(check) }
            }
        }
        // Which key signed it (CheckSigning above): every packaged `release`, store and dev alike, and every variant that
        // installs as ai.teemoon.dev whatever its build type (a debug dev build too: a signing config set on it some other way
        // must not put the app key on the dev id unchecked). One task per artifact.
        val installsAsDev = variant.applicationId.get().endsWith(".dev")
        if (variant.buildType == "release" || installsAsDev) {
            val cap = variant.name.replaceFirstChar { it.uppercase() }
            val buildTools = android.buildToolsVersion
            val apksignerPath = androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/$buildTools").file("apksigner").asFile.path }
            val keyEntries = listOf("appSigning" to "app", "upload" to "upload", "dev" to "dev").mapNotNull { (name, role) ->
                android.signingConfigs.findByName(name)?.takeIf { it.storeFile != null }?.let { c ->
                    listOf(role, c.storeFile!!.path, c.keyAlias ?: "", c.storePassword ?: "").joinToString("\u0000") }
            }
            for ((kind, artifact) in listOf("Bundle" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE),
                                           "Apk" to variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))) {
                val check = tasks.register<CheckSigning>("checkSigning$cap$kind") {
                    group = "verification"
                    description = "tools/check_signing.py on the packaged ${variant.name} ${kind.lowercase()}: the app key and the dev key never cross"
                    packaged.from(artifact)
                    script.set(rootProject.layout.projectDirectory.file("tools/check_signing.py"))
                    apksigner.set(apksignerPath)
                    applicationId.set(variant.applicationId)
                    minSdk.set(variant.minSdk.apiLevel)
                    pins.set(rootProject.layout.projectDirectory.file("tools/signing_pins.json"))
                    keys.set(keyEntries)
                }
                val lifecycle = if (kind == "Bundle") "bundle$cap" else "assemble$cap"
                tasks.matching { it.name == lifecycle }.configureEach { dependsOn(check) }
                tasks.matching { it.name == packagingTask(kind, cap) }.configureEach { checkedBy(check) }
            }
        }
    }
}

// The generated profile lives in src/main (merged, committed), so every variant — release and `benchmark` — ships it.
// Beside it, src/main/baselineProfiles/verifier-baseline-prof.txt (hand-written; main's own profile folder, so every variant,
// `benchmark` included, merges it): the vendored SDK's engine and verifiers, its Android adapter, teemoon's NearSdk* glue and
// kotlinx.serialization's JSON (each call's request and reply), by wildcard rules. The journeys that record the generated profile
// never run a verify. Since the JavaScriptEngine change the modules' hot code is V8's, in WebView's sandbox process, and needs no
// rule here: the Chicory runtime, parser and translated-class rules went with Chicory, and with them CheckVerifierProfile. The Pixel
// timing (VerifierTiming, P1) is the proof that the Kotlin side is not the cost.
baselineProfile {
    mergeIntoMain = true
    saveInSrc = true
    automaticGenerationDuringBuild = false   // a release build never needs a device
}
// The plugin wires that directory into `release` only; `benchmark` must carry the same profile or StartupBenchmark's
// Partial run measures a build users never get. (nonMinifiedRelease stays without it: generation starts from nothing.)
// MigrationTestHelper reads the exported Room schemas as assets (ChatMigrationTest).
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/chat/schemas")
// SendGlideJankTest replays the recorded near.ai record and compose files (fixtures/nearai-trust/, the confidential JVM suite's own)
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/confidential/src/test/resources")
// JsEngineVerifierDeviceTest: the SDK's test modules, the 40 cross-check requests (written by :nearai-verifier) and their
// pinned reply hashes, for the glue and the engine on the real WebView sandbox
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/vendor/inference-sdk/test-fixtures/mobile/wasm-modules")
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/nearai-verifier/cross-check")
// NvidiaTokenDeviceTest: NVIDIA's own answer and keys, as the SDK recorded them (nvidia-nras/)
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/vendor/inference-sdk/test-fixtures/mobile/recorded")
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/nearai-verifier/build/cross-check/requests")
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("AndroidTestAssets") }.configureEach { dependsOn(":nearai-verifier:crossCheckRequests") }
// ...and their raw replies: the SDK's engine is opaque to the app, so the instrumented tests (and nothing else here) compile as the
// core's friend, as :nearai-verifier-android does
evaluationDependsOn(":nearai-verifier")
val verifierCoreJar = project(":nearai-verifier").tasks.named<Jar>("jar").flatMap { it.archiveFile }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().matching { it.name.endsWith("AndroidTestKotlin") }.configureEach { friendPaths.from(verifierCoreJar) }
// E2eeDeviceTest (docs/SDK_ADOPTION.md, step 7): the SDK's own vector tests of its primitives, run on the phone as the SDK wrote them. They
// read its internals, so the instrumented tests are its friend too; only their test library's imports are pointed at ours.
val copySdkVectorTests = tasks.register<Sync>("copySdkVectorTests") {
    from("$rootDir/vendor/inference-sdk/kotlin/sdk/src/test/kotlin/ai/near/inference") { include("CryptoTest.kt") }
    filter { it.replace("import kotlin.test.", "import ai.teemoon.app.sdkvectors.") }
    into(layout.buildDirectory.dir("generated/sdkVectorTests"))
}
android.sourceSets.getByName("androidTest").kotlin.directories.add("build/generated/sdkVectorTests")
android.sourceSets.getByName("androidTest").resources.directories.add("$rootDir/vendor/inference-sdk/test-fixtures/mobile/vectors")
// PinnedSendDeviceTest (docs/SDK_ADOPTION.md, step 8): the keys of its TLS server. Android has no keytool, so this machine makes them, as the
// SDK's kotlin/scripts/make-conformance-keys.sh does: valid two days, so made for every build of the test APK, and never committed.
val pinnedSendKeys = tasks.register("pinnedSendKeys") {
    val out = layout.buildDirectory.dir("generated/pinnedSendKeys/pinned-send"); val keytool = File(System.getProperty("java.home"), "bin/keytool").path
    outputs.dir(out); outputs.upToDateWhen { false }
    doLast {
        val dir = out.get().asFile.apply { deleteRecursively(); mkdirs() }
        for ((name, san) in listOf("a" to "dns:localhost,ip:127.0.0.1", "b" to "dns:localhost,ip:127.0.0.1", "c" to "dns:example.invalid")) {
            val p = ProcessBuilder(keytool, "-J-Dkeystore.pkcs12.legacy", "-genkeypair", "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=localhost", "-ext", "san=$san",
                "-validity", "2", "-keystore", File(dir, "$name.p12").path, "-storetype", "PKCS12", "-storepass", "test-only", "-keypass", "test-only").redirectErrorStream(true).start()
            val said = p.inputStream.readBytes().decodeToString(); check(p.waitFor() == 0) { "keytool: $said" }
        }
    }
}
android.sourceSets.getByName("androidTest").assets.directories.add("build/generated/pinnedSendKeys")
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("AndroidTestAssets") }.configureEach { dependsOn(pinnedSendKeys) }
evaluationDependsOn(":nearai-sdk")
val sdkJar = project(":nearai-sdk").tasks.named<Jar>("jar").flatMap { it.archiveFile }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().matching { it.name.endsWith("AndroidTestKotlin") }.configureEach { dependsOn(copySdkVectorTests); friendPaths.from(sdkJar) }
android.sourceSets.getByName("benchmark").baselineProfiles.directories.add("src/main/generated/baselineProfiles")
// A release never ships near.ai's verifier untested: its SDK suite on this build of it (the real glue and modules
// under node) and the Android API scan at this app's minSdk (:nearai-verifier:test depends on it) run before any release APK or bundle.
tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach { dependsOn(":nearai-verifier:test", ":nearai-sdk:test", ":nearai-sdk-okhttp:test") }
// The store this build is for (the rating prompt in 1.1, the APK free of Google Play libraries). `-Pteemoon.store=play`
// is the Play bundle, with Play In-App Review (src/store-play + src/play-review). Anything else, the default, is the
// GitHub APK and every local build: src/store-github's no-op and no Google Play library on the classpath at all. A
// property, not product flavours, so every task name, output path and REPRODUCIBLE.md's recipe stay as they were.
val playStore = project.findProperty("teemoon.store") == "play"
android.sourceSets.getByName("main").kotlin.directories.addAll(
    if (playStore) listOf("src/store-play/kotlin", "src/play-review/kotlin") else listOf("src/store-github/kotlin"))
// the Play half is tested on every run (JVM: the rule and a refused request; device: FakeReviewManager), whichever
// store the build is for
android.sourceSets.getByName("test").kotlin.directories.add("src/play-review/kotlin")
// start over is tested on every run too (StartOverTest, the start-over snapshots): the JVM suite compiles src/playOnly
// itself unless the build is play, whose main already has it
if (!playId) android.sourceSets.getByName("test").kotlin.directories.add("src/playOnly/kotlin")
// Every regular expression of the app, held to the classes by AppPatternsOnIcuTest and compiled on the device by AppPatternsDeviceTest
android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/app/src/sharedTest/patterns")
if (file("src/devTools/patterns").isDirectory) android.sourceSets.getByName("androidTest").assets.directories.add("$rootDir/app/src/devTools/patterns")
// The rendered-contrast measure (RenderedContrast.kt): one copy for the JVM sweep (ThemeLayoutSweepTest) and the device
// smoke tour (SmokeTourTest), so both read the pixels the same way. Pure Kotlin over ARGB ints, no Android types.
android.sourceSets.getByName("test").kotlin.directories.add("src/sharedTest/kotlin")
android.sourceSets.getByName("androidTest").kotlin.directories.add("src/sharedTest/kotlin")
if (!playStore) android.sourceSets.getByName("androidTest").kotlin.directories.add("src/play-review/kotlin")

// Robolectric's Android runtime jar, resolved here and handed to the tests offline (ROBOLECTRIC, below)
val robolectricRuntime: Configuration = configurations.create("robolectricRuntime") { isCanBeConsumed = false; isTransitive = false }

dependencies {
    implementation(project(":chat"))
    implementation(project(":providers"))
    implementation(project(":inference"))
    implementation(project(":confidential"))
    // near.ai's SDK types (SnpCollateral) for src/seeding's VerifierTiming: the module is already in every APK through
    // :confidential, so this adds nothing to one; main code goes through NearSdkVerifiers as before
    implementation(project(":nearai-verifier"))
    // the engine on the phone: the SDK's seam over Jetpack JavaScriptEngine; AppState installs it
    implementation(project(":nearai-verifier-android"))
    implementation(project(":ondevice"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    // scrypt for the dev build's backup file (src/devTools). Already on every variant's runtime classpath through
    // :confidential; named here only so that directory compiles against it. No new artifact ships.
    if (file("src/devTools").isDirectory) implementation(libs.bouncycastle)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.material3.adaptive.layout)   // ListDetailPaneScaffold at expanded width (docs/ANDROID_NATIVE.md)
    implementation(libs.androidx.window)   // WindowInfoTracker, the FoldingFeature the split sits on
    implementation(libs.androidx.profileinstaller)   // installs the Baseline Profile where Play does not
    "baselineProfile"(project(":macrobenchmark"))
    implementation(libs.androidx.metrics.performance)   // JankStats; debug builds only at runtime (DebugDiagnostics)
    implementation(libs.markdown.renderer.m3)   // the markdown renderer (CONTRIBUTING.md allowlist): lists, tables, code, quotes — Textual's role on iOS   // list.bullet / gear / plus / xmark / lock / search / check

    if (playStore) implementation(libs.play.review)
    testImplementation(libs.play.review)
    androidTestImplementation(libs.play.review)
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":confidential")))
    testImplementation(testFixtures(project(":inference")))
    androidTestImplementation(project(":nearai-sdk-okhttp"))   // PinnedSendDeviceTest: the transport itself against its contract
    androidTestImplementation(testFixtures(project(":confidential")))   // SdkAnswers: the device suites' scripted Intel and AMD
    // :nearai-verifier-android pins JavaScriptEngine's Guava strictly (31.1-android, for what ships). The JVM unit tests' own tools
    // (Paparazzi's layoutlib and its Android tools jars) need a newer Guava than that pin, and only the unit-test classpath gets it:
    // the version that classpath resolved before the pin. A direct strict constraint here overrides the transitive one, for tests
    // only. The version asked for is 33.7.2-jre, but Guava's Gradle module metadata gives an Android consumer its Android flavour:
    // the Android unit-test variant resolves guava-33.7.2-android.jar (the one Guava 33.7.2 jar gradle/verification-metadata.xml
    // checksums), not the JRE jar.
    constraints {
        testImplementation("com.google.guava:guava") { version { strictly("33.7.2-jre") }; because("the unit tests' tools need a newer Guava than the shipped pin (resolves the -android jar)") }
        testImplementation("com.google.guava:failureaccess") { version { strictly("1.0.3") }; because("Guava 33.7.2-jre's failureaccess") }
    }
    // NodeEngine (the SDK engine over node): MemoryDeathBlocksTest drives a sandbox death through the real engine into a check
    testImplementation(testFixtures(project(":nearai-verifier")))
    testImplementation(libs.kotlinx.coroutines.test)
    // The motion check (MotionCheck*): Compose UI tests on the JVM, stepped a frame at a time. Test scope only; the
    // release runtime classpath is unchanged (proved by a dependency report diff in the commit that added it).
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    "robolectricRuntime"(libs.robolectric.android.all)
    androidTestImplementation(libs.androidx.test.runner)
    // The kit's quotes/collateral classes, proved against the real engine (near.ai's dcap.wasm) on the device.
    testImplementation(project(":conformance"))   // the import corpus (ChatImportRunnerTest)
    androidTestImplementation(project(":conformance"))
    androidTestImplementation(libs.room.testing)   // ChatMigrationTest: MigrationTestHelper over chat/schemas
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(platform(libs.compose.bom))
    // Diagnostic only (OnDeviceDecodeBenchTest): :ondevice keeps the runtime `implementation`, so the flags it exposes
    // are not on the app's compile path. A test that measures the runtime has to be able to talk to it.
    androidTestImplementation(libs.litertlm.android)
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.espresso.core)   // pins 3.7.0 over the 3.5.0 ui-test drags in; see the catalog note
    debugImplementation(libs.compose.ui.test.manifest)
}

/**
 * THE WIRING GATE. The JVM suites prove the policy functions; this proves the app
 * actually calls them. Every defect of the 2026-09-20 audit was a call site — a
 * retry that skipped the send gate, a gate argument hardcoded `false`, a computed
 * verdict with no `when` arm, and a duplicate SendPrep the app called instead of
 * the mapped one. All four passed a green suite. See tools/behavior_ledger.py.
 *
 * It hangs off `test` as well as `check` on purpose: CONTRIBUTING.md names `./gradlew test`
 * as the loop, and `test` does not run `check`. A gate that only fires in a command
 * nobody types is the failure mode this whole exercise was about — the repo's only
 * CI file still opens "# NEVER RUN". Pure Python, no device, ~100 ms.
 */
val behaviorLedger = tasks.register<Exec>("behaviorLedger") {
    group = "verification"
    description = "Wiring parity: policy call sites in app/ (tools/behavior_ledger.py)"
    workingDir = rootDir
    commandLine("python3", "tools/behavior_ledger.py", "--gate")
    // ports.json carries the rules; the Kotlin sources are what they are asserted against.
    inputs.file(rootProject.file("ports.json"))
    inputs.file(rootProject.file("tools/behavior_ledger.py"))
    inputs.files(rootProject.fileTree(".") { include("*/src/main/kotlin/**/*.kt") })
    outputs.upToDateWhen { false }
}

tasks.named("check") { dependsOn(behaviorLedger) }

/*
 * ROBOLECTRIC, offline and pinned (pins are option B until full dependency
 * verification lands after 1.1.0). Robolectric fetches its Android runtime jar from Maven at test time unless told
 * otherwise: Gradle resolves it here instead and the tests run with robolectric.offline, so `./gradlew test` makes no
 * network call. verifyRobolectricPins fails the unit run when any artifact Robolectric brings (its whole subgraph on the
 * unit-test classpath, plus the runtime jar) is missing from gradle/robolectric-pins.txt or has another sha256.
 * Re-pin after a deliberate bump: ./gradlew --no-daemon :app:verifyRobolectricPins -Pteemoon.repinRobolectric=true
 */
val robolectricJars = tasks.register<Sync>("robolectricJars") {
    from(robolectricRuntime)
    into(layout.buildDirectory.dir("robolectric-jars"))
}
val verifyRobolectricPins = tasks.register("verifyRobolectricPins") {
    group = "verification"
    description = "Robolectric's artifacts against gradle/robolectric-pins.txt (sha256)"
    val cfg = configurations.named("debugUnitTestRuntimeClasspath")
    val rootComponent = cfg.flatMap { it.incoming.resolutionResult.rootComponent }
    // external modules only: a project dependency (:chat, :inference …) is this repo's own code, and selecting its artifact
    // with no artifact type is ambiguous
    val artifacts = cfg.flatMap { c -> c.incoming.artifactView { componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier } }.artifacts.resolvedArtifacts }
    val runtimeJars = robolectricRuntime.incoming.artifacts.resolvedArtifacts
    val pins = rootProject.file("gradle/robolectric-pins.txt")
    val repin = providers.gradleProperty("teemoon.repinRobolectric").map { it == "true" }.orElse(false)
    outputs.upToDateWhen { false }
    doLast {
        val reach = mutableSetOf<org.gradle.api.artifacts.component.ComponentIdentifier>()
        fun walk(c: org.gradle.api.artifacts.result.ResolvedComponentResult) {
            if (reach.add(c.id)) c.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>().forEach { walk(it.selected) }
        }
        rootComponent.get().dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>().map { it.selected }
            .filter { (it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.let { m -> m.group == "org.robolectric" && m.module == "robolectric" } == true }
            .forEach(::walk)
        check(reach.isNotEmpty()) { "org.robolectric:robolectric is not on the unit-test classpath" }
        fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { b -> "%02x".format(b) }
        val now = (artifacts.get().filter { it.id.componentIdentifier in reach } + runtimeJars.get())
            .map { "${it.id.componentIdentifier.displayName} ${it.file.name} ${sha(it.file)}" }.toSortedSet()
        if (repin.get()) { pins.writeText("# Robolectric's artifacts and their sha256 (app/build.gradle.kts: verifyRobolectricPins)\n" + now.joinToString("\n") + "\n"); return@doLast }
        val pinned = if (pins.exists()) pins.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.toSortedSet() else sortedSetOf()
        val changed = (now - pinned).map { "not pinned or changed: $it" } + (pinned - now).map { "pinned, not resolved: $it" }
        check(changed.isEmpty()) { "Robolectric pins differ (gradle/robolectric-pins.txt):\n" + changed.joinToString("\n") }
    }
}
tasks.withType<Test>().configureEach {
    dependsOn(verifyRobolectricPins, robolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric-jars").get().asFile.absolutePath)
}
// AGP registers the unit-test tasks lazily, so `tasks.named("test")` does not resolve at
// configuration time. withType catches testDebugUnitTest / testReleaseUnitTest — the tasks
// `./gradlew test` actually runs.
tasks.withType<Test>().configureEach { dependsOn(behaviorLedger) }
// Paparazzi (2.0.0-alpha05) replaces the unit-test task's HTML report with its own, which draws each failing snapshot's diff in
// <details>/<summary>. Gradle 9's SimpleHtmlWriter rejects any tag outside VALID_HTML_TAGS, so Paparazzi adds img, details and
// summary to that static set from PaparazziTestReporter's CONSTRUCTOR, which runs at configuration. When the configuration cache
// is reused in a fresh JVM (every --no-daemon run after the first), the reporter is deserialised, the constructor never runs, and a
// run with a failing snapshot dies writing the report ("Invalid HTML tag: 'details'") before it writes the XML results: the
// failures left nothing to read (fix/120-gate-red; reproduced by running one failing snapshot class twice). So the same
// allow-list is applied again at execution, in the JVM that writes the report, with Paparazzi's own helpers. Idempotent.
tasks.withType<Test>().configureEach {
    doFirst("allow Paparazzi's report tags") {
        // Paparazzi's helpers are Kotlin-internal (ReflectionsKt), so they are reached by name: a final static field needs its Unsafe path
        val helpers = Class.forName("app.cash.paparazzi.gradle.reporting.ReflectionsKt")
        val tags = helpers.getMethod("getFieldReflectively", Class::class.java, String::class.java)
            .invoke(null, Class.forName("org.gradle.internal.html.SimpleHtmlWriter"), "VALID_HTML_TAGS") as Field
        @Suppress("UNCHECKED_CAST") val now = tags.get(null) as Set<String>
        val paparazzis = setOf("img", "details", "summary")
        if (!now.containsAll(paparazzis)) {
            helpers.getMethod("setStaticValue", Field::class.java, Any::class.java).invoke(null, tags, Collections.unmodifiableSet(now + paparazzis))
        }
    }
}

/*
 * WHAT DRAWS THE GOLDENS, PINNED (the cloud records and verifies the Paparazzi goldens; the Mac
 * no longer records). Two clean cloud runs must give identical goldens, so gradle/paparazzi-pins.txt names what draws them: the
 * JDK the unit tests run on (vendor and exact runtime version), the host (Paparazzi loads layoutlib's native renderer for the
 * host's OS), and the layoutlib jars Paparazzi resolves, by sha256. The runtime jar carries the renderer and every system font a
 * snapshot draws (data/fonts); the app's own fonts are its res/font, in git.
 * - recordPaparazzi* refuses to run on anything else: a golden is only ever drawn by the pinned stack.
 * - verifyPaparazzi* and plain unit runs only report a difference (GitHub's gate runs Temurin 25; the Mac draws with its own
 *   layoutlib build): the comparison decides, and a delta that shows only off the pinned stack is investigated, not re-recorded.
 * Re-pin after a deliberate bump, in the cloud: ./gradlew --no-daemon :app:recordPaparazziDebug -Pteemoon.repinPaparazzi=true
 */
tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    val pins = rootProject.file("gradle/paparazzi-pins.txt")
    val recording = gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("recordPaparazzi") }
    val repin = providers.gradleProperty("teemoon.repinPaparazzi").map { it == "true" }.orElse(false)
    val layoutlib = configurations.named("layoutlibRuntime").zip(configurations.named("layoutlibResources")) { a, b -> listOf(a, b) }
        .flatMap { cs -> cs[0].incoming.artifacts.resolvedArtifacts.zip(cs[1].incoming.artifacts.resolvedArtifacts) { x, y -> x + y } }
    val host = "${System.getProperty("os.name")} ${System.getProperty("os.arch")}"
    doFirst("check what draws the goldens") {
        fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { b -> "%02x".format(b) }
        val jdk = (this as Test).javaLauncher.get().metadata.let { "jdk ${it.vendor} ${it.javaRuntimeVersion}" }
        val now = (listOf(jdk, "host $host") + layoutlib.get().map { "${it.id.componentIdentifier.displayName} ${it.file.name} ${sha(it.file)}" }.sorted())
        if (recording && repin.get()) {
            pins.writeText("# What draws the Paparazzi goldens (app/build.gradle.kts: WHAT DRAWS THE GOLDENS, PINNED). Recorded in the cloud.\n" + now.joinToString("\n") + "\n")
            return@doFirst
        }
        val pinned = if (pins.exists()) pins.readLines().filter { it.isNotBlank() && !it.startsWith("#") } else emptyList()
        val changed = (now - pinned.toSet()).map { "not the pinned stack: $it" } + (pinned - now.toSet()).map { "pinned, not in use: $it" }
        if (changed.isEmpty()) return@doFirst
        val report = "Paparazzi's stack differs from gradle/paparazzi-pins.txt:\n" + changed.joinToString("\n")
        check(!recording) { "$report\nrecordPaparazzi* runs only on the pinned stack (the cloud): a golden drawn elsewhere is not the reference." }
        logger.warn("$report\nThe goldens were drawn on the pinned stack; a delta that shows only here is investigated, not re-recorded.")
    }
}

/*
 * THE MOTION CHECK RUNS IN ITS OWN JVM. Robolectric and Paparazzi each swap in their own Android, and once a Robolectric
 * test had run in a test JVM every Paparazzi test after it failed ("Failed to init Bridge"): the unit gate stayed green
 * only by the order the classes happened to run in. The unit tasks leave ai.teemoon.app.motion out; this task runs it,
 * from the debug unit test's classes, and `test` (what merge_on_green and CONTRIBUTING.md run) depends on it.
 *
 * It shares the unit task's compiled classes and classpath, NOT the unit task: run it on its own filter with
 *   ./gradlew --no-daemon --max-workers=4 :app:testDebugMotionCheck --tests 'ai.teemoon.app.motion.TurnEndsScreenTest'
 * and no unit test runs. (Until fix/120-test-order the inputs were `files(unit.map { … })`: a value mapped from a task
 * provider carries that task as its producer, so every motion run, filtered or not, first ran the whole unfiltered
 * testDebugUnitTest, 1,800+ tests. The unit task's FileCollections, read here off the realised task, carry only what
 * builds them: the Kotlin/Java test compiles, the resources, the R jar.)
 */
val sqliteForJvm: Configuration = configurations.create("sqliteForJvm") { isCanBeConsumed = false; isTransitive = false }
dependencies { "sqliteForJvm"("androidx.sqlite:sqlite-bundled-jvm:${libs.androidx.sqlite.bundled.get().version}") }
val motionCheck = tasks.register<Test>("testDebugMotionCheck") {
    group = "verification"
    description = "The motion check (Robolectric), apart from Paparazzi's JVM"
    val unit = tasks.named<Test>("testDebugUnitTest").get()   // this block runs only when the motion task is realised
    testClassesDirs = unit.testClassesDirs
    classpath = sqliteForJvm + unit.classpath
    include("ai/teemoon/app/motion/**", "ai/teemoon/app/dev*/**", "ai/teemoon/app/*JourneysTest*")
    maxParallelForks = (gradle.startParameter.maxWorkerCount / 2).coerceIn(1, 2)
    setForkEvery(4)
    jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
    dependsOn(unit.dependsOn)
    useJUnit()
}
tasks.withType<Test>().matching { it.name.endsWith("UnitTest") }.configureEach { exclude("ai/teemoon/app/motion/**", "ai/teemoon/app/dev*/**", "ai/teemoon/app/*JourneysTest*") }
val besideTheSnapshots = fileTree("src") { include("test*/kotlin/**/*.kt", "sharedTest/kotlin/**/*.kt"); exclude("**/motion/**", "**/app/dev*/**", "*/kotlin/ai/teemoon/app/*JourneysTest.kt") }
val startsRobolectric = Regex("""^@.*(RobolectricTestRunner|MainThreadDiskRunner|AndroidJUnit4)|^class .*: Journey\(""")
tasks.withType<Test>().matching { it.name.endsWith("UnitTest") }.configureEach {
    val sources = besideTheSnapshots
    val starts = startsRobolectric
    doFirst("keep Robolectric out of the snapshots' process") {
        val stray = sources.files.filter { f -> f.readLines().let { lines -> lines.any { "@Test" in it } && lines.any { starts.containsMatchIn(it) } } }.map { it.name }
        check(stray.isEmpty()) { "Robolectric tests go in ai.teemoon.app.motion, or every snapshot test after them fails: $stray" }
    }
}
tasks.matching { it.name == "test" }.configureEach { dependsOn(motionCheck) }

/*
 * THE SNAPSHOT GATE, on `check` — for the reason above, found the hard way on 2026-09-21.
 *
 * `verifyPaparazziDebug` was green in nobody's build because nothing depended on it, and the
 * where sheet's four goldens had been stale since the OpenRouter and NVIDIA presets landed
 * (f198e3e): two new "browse …" rows that no one had looked at or re-recorded. CONTRIBUTING.md says
 * to record new baselines and commit them with the change, and there was no way to notice the
 * rule had been broken. Five RenderRecordTest cases were failing it too — they drive
 * composition through `paparazzi.snapshot` to collect rows, which under verify means a golden
 * they had never been given.
 *
 * On `check` rather than `test` on purpose. Verify is `testDebugUnitTest` again with a flag
 * set, so this costs a second run of the unit suite (~20 s here) — too much for the inner loop
 * CONTRIBUTING.md names, right for the command you type before committing a screen.
 */
tasks.named("check") { dependsOn("verifyPaparazziDebug") }
