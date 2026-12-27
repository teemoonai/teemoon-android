plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
}

// The Kotlin compiler contract, once, for every module and every source set.
// Warnings are errors so the tree never accumulates them: a deprecation or an
// unnecessary `!!` fails the build the day it appears, not after an audit.
// The coroutines-test opt-in is what every `runTest` suite needs.
subprojects {
    // One JDK for every build of this tree, declared rather than documented: a third party on another JDK gets
    // a clear toolchain error (or, with the foojay resolver in settings.gradle.kts, the right JDK downloaded)
    // instead of a bundle that differs from the released one. Bytecode still targets 17 (below).
    pluginManager.withPlugin("org.jetbrains.kotlin.android") { extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension> { jvmToolchain(25) } }
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") { extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> { jvmToolchain(25) } }
    // The unit tests run on that JDK too, not on whichever one runs Gradle: AGP's test tasks default to the daemon's JVM, and a
    // cloud session's JAVA_HOME is JDK 21 while GitHub's gate runs Temurin 25. The JDK draws the Paparazzi goldens and answers
    // the JDK's own Unicode tables, so it is part of what a test result means (parity round, the maintainer's call
    // 2026-12-17: the cloud is the reference; gradle/paparazzi-pins.txt names the exact build).
    tasks.withType<Test>().configureEach {
        javaLauncher.set(project.extensions.getByType<JavaToolchainService>().launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    }
    /*
     * NO LIVE HOST IN A JVM TEST (1.2.2, 's Android half). Every module's
     * unit tests carry :netguard, whose resolver refuses any host name that is not loopback and prints NoLiveNetGuard.MARKER
     * with the host and the stack. A ChatViewModel with an untitled row and no title transport sent its title to the place's
     * real endpoint, and the where sheet's refresh fetched near.ai's real /models: both from background coroutines whose
     * failure the app swallows, so the test stayed green. Hence the task-level check below as well as the refusal.
     * - The test JVM gets no HTTP proxy: a proxied request names its host to the proxy and is never resolved here (a cloud
     *   session sets one through JAVA_TOOL_OPTIONS), so the resolver would not see it.
     * - TEEMOON_LIVE=1 (the opt-in live tests, docs/CI.md "Real keys") lets everything through and keeps the proxy.
     */
    if (project.name != "netguard") {
        for (id in listOf("com.android.application", "com.android.library", "org.jetbrains.kotlin.jvm"))
            pluginManager.withPlugin(id) { dependencies.add("testImplementation", project(":netguard")) }
    }
    tasks.withType<Test>().configureEach {
        val live = providers.environmentVariable("TEEMOON_LIVE").orNull == "1"
        if (!live) for (p in listOf("http.proxyHost", "https.proxyHost", "socksProxyHost")) systemProperty(p, "")
        // each refusal is also a line in this folder (NoLiveNetGuard.DIR_PROPERTY), read after the run: a refusal the app caught
        // and swallowed on a background thread fails the task as surely as one the test saw; the test's output has the stack
        val refusals = layout.buildDirectory.dir("netguard/$name").get().asFile
        // an argument provider, not a systemProperty: the folder's absolute path is no input, so the build cache still relocates
        // and no negative DNS cache (netguard/no-negative-dns-cache.security): a refusal is remembered as "unknown host" for 10 s,
        // so a later lookup of the same host failed from the cache, unseen by the resolver and the gate (java.security's own
        // networkaddress.cache.negative.ttl outranks the sun.net system property, hence the file)
        val noNegativeCache = rootProject.file("netguard/no-negative-dns-cache.security")
        jvmArgumentProviders.add(object : CommandLineArgumentProvider {
            override fun asArguments() = listOf("-Dteemoon.netguard.dir=${refusals.absolutePath}", "-Djava.security.properties=${noNegativeCache.absolutePath}")
        })
        doFirst("no live host: start clean") { refusals.deleteRecursively() }
        doLast("no live host") {
            if (live) return@doLast
            val hits = refusals.listFiles().orEmpty().flatMap { it.readLines() }.filter { it.isNotBlank() }
            if (hits.isNotEmpty()) throw GradleException("a JVM test reached for a live host (NoLiveNetGuard):\n" + hits.joinToString("\n") +
                "\nServe a fixture or pass a fake transport; a test that truly needs the provider is gated on TEEMOON_LIVE=1.")
        }
    }
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            allWarningsAsErrors.set(true)
            // :conformance (fixtures) and :netguard (the test guard) have no coroutines on their classpath; an unresolved marker is itself a warning.
            if (project.name !in setOf("conformance", "netguard", "nearai-verifier", "nearai-verifier-android", "nearai-sdk", "nearai-sdk-okhttp", "nearai-sdk-testing", "sigstore")) freeCompilerArgs.add("-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi")
        }
    }
}
