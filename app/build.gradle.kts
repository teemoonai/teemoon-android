import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Field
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
    // extracts them at install, which is the only way that directory is populated on API 29+. (Loading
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
        minSdk = 29
        targetSdk = 37
        // Versions follow iOS: versionName is the iOS release this build is ported
        // from — "-beta.N" until every port has caught up with that release's tag (the 1.0.4 tree is
        // teemoon-ios a411f18; drift 0 since 2026-10-02, kit 0.5.0) — and versionCode is that release's iOS build
        // number × 100 + the beta number, 99 for the release itself. 1.0.4 is iOS build 38: 1.0.4-beta.1 → 3801, beta.2 → 3802,
        // 1.0.4 → 3899, and iOS's next build starts above both, so Play's codes only ever rise.
        versionCode = 3921   // 1.2.1 (3921); 1.2.0 (renamed from 1.1.2, the maintainer in pm 2026-11-29: "Yes, 1.2.0 (Recommended)"): light mode that follows the phone (Lift), jump to the latest message, the key-rejected and stale-answer send asks, near.ai's 6–8 nov incident warning and the exposed-chats filter (3920); 1.1.1: every enclave near.ai lists is checked (C3a) and the trust screens say who holds the key (key-custody copy v2), a model key with no quote blocks (iOS 1.1.1 quick patch) (3919); 1.1.0: import chats from near.ai private chat (IMPORT_NEAR.md draft 8), a chat named once by its first question, the sources chip under a reply that thinks (iOS) (3918); 1.0.6 (internal track, then production): the near.ai signature verifier (ed25519 against the quote-bound key, gateway at most GatewayTrustOnly, NRAS JWT checked, TCB allow-list) and the 1.0.6 performance work — kept on-device conversation, shared connection pool, late reply-signature check, day-resolved {{datetime}} with the minute on the turn, Fireworks session affinity, streamed markdown recomposing only the typed block, Think Harder on the newest reply (high effort, 8192 out), low effort by default, per-turn "[Sent at …]" notes and {{date}}, a 600 s header wait (iOS 1.0.6 build 45) (3917); 1.0.5: saved Fireworks setups on kimi-k2p6 move to kimi-k3 with a notice (3916, iOS); the developer card shows decode and prefill for on-device turns, no drafter asked of the 8 Elite NPU (3914); 1.0.4 on LiteRT-LM 0.18.0 / LiteRT 2.3.0 (3913); 1.0.4 with the 2026-10-13/14 audit fixes: key hygiene, notification channels, clipboard expiry, seeding gate (3912); 3911 1.0.4 pinned dark and running LiteRT as iOS does (thinking off, 4800 cap), search payload sized to the bundle's window (3911); 3910 the first verified rebuild; 3908 the Play review build; 3899 the first 1.0.4
        versionName = "1.2.1"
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
    signingConfigs {
        if (releaseProps.getProperty("uploadStoreFile") != null) create("upload") {
            storeFile = file(releaseProps.getProperty("uploadStoreFile")); storePassword = releaseProps.getProperty("uploadPassword")
            keyAlias = releaseProps.getProperty("uploadKeyAlias"); keyPassword = releaseProps.getProperty("uploadPassword")
        }
        if (releaseProps.getProperty("appSigningStoreFile") != null) create("appSigning") {
            storeFile = file(releaseProps.getProperty("appSigningStoreFile")); storePassword = releaseProps.getProperty("appSigningPassword")
            keyAlias = releaseProps.getProperty("appSigningKeyAlias"); keyPassword = releaseProps.getProperty("appSigningPassword")
        }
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
        // `-Pteemoon.e2eId=true`: a THIRD app, ai.teemoon.e2e, for device suites on the dev phone. The release dev build
        // there carries the owner's keys and chats and is signed with the app key, so a debug build cannot replace it
        // without an uninstall, which wipes it — and the suites' seeding would replace its places anyway (2026-10-13).
        // The e2e app has its own data and is uninstalled after the run. iOS does the same (ai.teemoon.app.e2e).
        val e2eId = project.findProperty("teemoon.e2eId") == "true"
        getByName("debug") {
            if (devId) { applicationIdSuffix = ".dev"; manifestPlaceholders["appLabel"] = "teemoon dev" }
            if (e2eId) { applicationIdSuffix = ".e2e"; manifestPlaceholders["appLabel"] = "teemoon e2e" }
        }
        getByName("release") {
            if (devId) { applicationIdSuffix = ".dev"; manifestPlaceholders["appLabel"] = "teemoon dev" }
            val which = if (project.findProperty("teemoon.signWith") == "app") "appSigning" else "upload"
            signingConfigs.findByName(which)?.let { signingConfig = it }
            // ABIs. LiteRT-LM ships arm64-v8a and x86_64 only; the 32-bit armeabi-v7a and x86 libraries in the
            // dependency set (dcap-qvl, bundled SQLite, JNA) would let a 32-bit-only phone install an app whose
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
    // The isolated image decoder's Wuffs (IMAGES.md §2, the maintainer 2026-10-25). Both versions pinned: the reproducible build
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
    @get:Inject abstract val execOps: ExecOperations

    @TaskAction fun run() {
        val dd = File(dexdump.get())
        if (!dd.canExecute()) throw GradleException("check_release_seeds: no dexdump at $dd (the build's own build-tools). " +
            "Install that build-tools version (sdkmanager \"build-tools;${dd.parentFile.name}\"); the store build is not handed over unchecked.")
        try { execOps.exec { commandLine("python3", "--version"); standardOutput = ByteArrayOutputStream() } }
        catch (e: Exception) { throw GradleException("check_release_seeds: python3 is not on PATH; it runs tools/check_release_seeds.py on the store build.", e) }
        val files = packaged.asFileTree.files.filter { it.name.endsWith(".apk") || it.name.endsWith(".aab") }.sorted()
        if (files.isEmpty()) throw GradleException("check_release_seeds: no .apk or .aab in ${packaged.files}: nothing was checked")
        for (f in files) {
            val rc = execOps.exec {
                commandLine("python3", "-I", script.get().asFile.path, f.path)
                environment("DEXDUMP", dd.path)
                isIgnoreExitValue = true
            }.exitValue
            if (rc != 0) throw GradleException("check_release_seeds FAILED on ${f.name} (exit $rc): this artifact can be seeded or carries a removed trust override; see the findings above")
        }
    }
}

val benchmarkBuildTypes = setOf("benchmark", "nonMinifiedRelease", "benchmarkRelease")
// The settings version line's sha (VersionLine, backlog #64): `git rev-parse --short HEAD` at configure time, "unknown" when
// git is absent or this is not a checkout. Lazy: read only if a variant shows it (configuration still sees the debug variant on
// a release build, so git may run then, but no release variant's value depends on what it answers).
val devSha: String by lazy {
    try {
        providers.exec { commandLine("git", "rev-parse", "--short", "HEAD"); isIgnoreExitValue = true }
            .standardOutput.asText.get().trim().ifEmpty { "unknown" }
    } catch (e: Exception) { "unknown" }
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
        val showsSha = variant.buildType == "debug" || project.findProperty("teemoon.devId") == "true"
        variant.buildConfigFields?.put("DEV_SHA", com.android.build.api.variant.BuildConfigField("String",
            if (showsSha) "\"$devSha\"" else "null", "the settings version line's sha; null in a store build"))
        // UI-test seeding (UiTestSeeding, LaunchSeeding) compiles only into the variants that can arm it: debug, and the
        // measured build types above. Every other one — the store's `release` — takes the no-op LaunchSeeding, so a store
        // launch never reads a seed extra and its dex holds none of their keys (pm 2026-12-06, after seed_near_key_check
        // made seeding a trust surface; tools/check_release_seeds.py reads it from the APK / AAB). iOS compiles its
        // --uitesting hooks out under DEBUG the same way. A source directory per variant, not per build type, so the
        // Baseline Profile plugin's build types get the real one too (they have no source set of their own here).
        val seeding = variant.buildType == "debug" || on
        variant.sources.kotlin?.addStaticSourceDirectory(if (seeding) "src/seeding/kotlin" else "src/seedingOff/kotlin")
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
                }
                val lifecycle = if (kind == "Bundle") "bundle$cap" else "assemble$cap"
                tasks.matching { it.name == lifecycle }.configureEach { dependsOn(check) }
            }
        }
    }
}

// The generated profile lives in src/main (merged, committed), so every variant — release and `benchmark` — ships it.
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
android.sourceSets.getByName("benchmark").baselineProfiles.directories.add("src/main/generated/baselineProfiles")
// The store this build is for (the maintainer 2026-11-01: the rating prompt in 1.1, the APK free of Google Play libraries). `-Pteemoon.store=play`
// is the Play bundle, with Play In-App Review (src/store-play + src/play-review). Anything else, the default, is the
// GitHub APK and every local build: src/store-github's no-op and no Google Play library on the classpath at all. A
// property, not product flavours, so every task name, output path and REPRODUCIBLE.md's recipe stay as they were.
val playStore = project.findProperty("teemoon.store") == "play"
android.sourceSets.getByName("main").kotlin.directories.addAll(
    if (playStore) listOf("src/store-play/kotlin", "src/play-review/kotlin") else listOf("src/store-github/kotlin"))
// the Play half is tested on every run (JVM: the rule and a refused request; device: FakeReviewManager), whichever
// store the build is for
android.sourceSets.getByName("test").kotlin.directories.add("src/play-review/kotlin")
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
    implementation(project(":ondevice"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)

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
    implementation(libs.androidx.profileinstaller)   // installs the Baseline Profile where Play does not
    "baselineProfile"(project(":macrobenchmark"))
    implementation(libs.androidx.metrics.performance)   // JankStats; debug builds only at runtime (DebugDiagnostics)
    implementation(libs.markdown.renderer.m3)   // the markdown renderer (CONTRIBUTING.md allowlist): lists, tables, code, quotes — Textual's role on iOS   // list.bullet / gear / plus / xmark / lock / search / check

    if (playStore) implementation(libs.play.review)
    testImplementation(libs.play.review)
    androidTestImplementation(libs.play.review)
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":confidential")))
    testImplementation(libs.kotlinx.coroutines.test)
    // The motion check (MotionCheck*): Compose UI tests on the JVM, stepped a frame at a time. Test scope only; the
    // release runtime classpath is unchanged (proved by a dependency report diff in the commit that added it).
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    "robolectricRuntime"(libs.robolectric.android.all)
    androidTestImplementation(libs.androidx.test.runner)
    // The kit's quotes/collateral classes, proved against the real dcap-qvl engine on the device.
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
 * ROBOLECTRIC, offline and pinned (approved via pm, 2026-11-14; pins are option B until full dependency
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
 * THE MOTION CHECK RUNS IN ITS OWN JVM. Robolectric and Paparazzi each swap in their own Android, and once a Robolectric
 * test had run in a test JVM every Paparazzi test after it failed ("Failed to init Bridge"): the unit gate stayed green
 * only by the order the classes happened to run in. The unit tasks leave ai.teemoon.app.motion out; this task runs it,
 * from the debug unit test's classes, and `test` (what merge_on_green and CONTRIBUTING.md run) depends on it.
 *
 * It shares the unit task's compiled classes and classpath, NOT the unit task: run it on its own filter with
 *   ./gradlew --no-daemon --max-workers=4 :app:testDebugMotionCheck --tests 'ai.teemoon.app.motion.ThemeRowTest'
 * and no unit test runs. (Until fix/120-test-order the inputs were `files(unit.map { … })`: a value mapped from a task
 * provider carries that task as its producer, so every motion run, filtered or not, first ran the whole unfiltered
 * testDebugUnitTest, 1,800+ tests. The unit task's FileCollections, read here off the realised task, carry only what
 * builds them: the Kotlin/Java test compiles, the resources, the R jar.)
 */
val motionCheck = tasks.register<Test>("testDebugMotionCheck") {
    group = "verification"
    description = "The motion check (Robolectric), apart from Paparazzi's JVM"
    val unit = tasks.named<Test>("testDebugUnitTest").get()   // this block runs only when the motion task is realised
    testClassesDirs = unit.testClassesDirs
    classpath = unit.classpath
    include("ai/teemoon/app/motion/**")
    dependsOn(unit.dependsOn)
    useJUnit()
}
tasks.withType<Test>().matching { it.name.endsWith("UnitTest") }.configureEach { exclude("ai/teemoon/app/motion/**") }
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
