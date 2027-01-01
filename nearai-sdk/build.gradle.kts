// near.ai's shared SDK, the high-level layer (ai.near.inference): the vendored vendor/nearai-inference-sdk-mobile/kotlin/sdk, compiled
// here as it is, against this app's versions. It carries no module and no engine of its own (:nearai-verifier does), touches the network
// only through the transport it is given. In the app one file of :confidential
// (NearSdk.kt) and, from the seal's step on, OpenAiTransport name it. docs/SDK_ADOPTION.md.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

val sdk = rootProject.file("vendor/nearai-inference-sdk-mobile")

dependencies {
    api(project(":nearai-verifier"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.bouncycastle)
    // the Compose files' reader (ComposeYaml.kt), at the version the SDK's refusals in front of it were tried against: a bump is a re-vendoring
    implementation(libs.snakeyaml.engine)
    // NVIDIA's token (NvidiaNras.kt), at the version the SDK's refusals in front of it were tried against: a bump is a re-vendoring
    implementation(libs.nimbus.jose.jwt)
    // near.ai's own image check (Provenance.kt); no type of it is in the SDK's API. The app asks the module itself (docs/SDK_ADOPTION.md section 16)
    implementation(project(":sigstore"))
    testImplementation(project(":nearai-sdk-testing"))
    testImplementation(testFixtures(project(":nearai-verifier")))
    testImplementation(kotlin("test"))
    testImplementation(kotlin("reflect"))
    testImplementation(libs.kotlinx.serialization.json)
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

kotlin {
    compilerOptions { optIn.add("ai.near.inference.SdkClockApi") }
    sourceSets.named("main") { kotlin.srcDir(sdk.resolve("kotlin/sdk/src/main/kotlin")) }
    sourceSets.named("test") { kotlin.srcDir(sdk.resolve("kotlin/sdk/src/test/kotlin")) }
}
sourceSets.test { resources.srcDir(sdk.resolve("test-fixtures/mobile/vectors")) }

tasks.test {
    useJUnitPlatform()
    systemProperty("repo.root", sdk.absolutePath)
    // the fixtures and cases the SDK's tests read, so a re-vendoring runs them again
    for (path in listOf("test-fixtures", "go", "rs", "kotlin/docs", "examples")) inputs.dir(sdk.resolve(path))
    inputs.file(sdk.resolve("kotlin/README.md"))
}
// The SDK's Android API scan on this library's jar and the classes it reaches of :sigstore, Bouncy Castle, Nimbus JOSE+JWT and snakeyaml-engine, against the app's minSdk, as :nearai-verifier
// scans its own (kotlin/android/build.gradle.kts, sdkApiScan): a class that references an API above minSdk fails to link on an older
// phone, and every check there with it. Before this module's tests, so `./gradlew test` holds it.
val androidApiScan = tasks.register<Exec>("androidApiScan") {
    val script = sdk.resolve("kotlin/scripts/android-api-scan.py")
    val jar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val libs: FileCollection = configurations.getByName("runtimeClasspath").filter { listOf("bcprov-", "snakeyaml-engine-", "nimbus-jose-jwt-", "sigstore").any(it.name::startsWith) }
    val appMinSdk = Regex("""minSdk = (\d+)""").find(rootProject.file("app/build.gradle.kts").readText())!!.groupValues[1]
    val sdkDir = (rootProject.file("local.properties").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith("sdk.dir=") }?.removePrefix("sdk.dir=")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT"))?.let(::File)
    val apiVersions = sdkDir?.resolve("platforms")?.listFiles()?.sortedBy { it.name }?.map { it.resolve("data/api-versions.xml") }?.lastOrNull { it.exists() }
    inputs.file(jar); inputs.files(libs); inputs.file(script); inputs.property("minSdk", appMinSdk)
    apiVersions?.let { inputs.file(it) }
    val done = layout.buildDirectory.file("api-scan/done")
    outputs.file(done)
    val onCi = providers.environmentVariable("CI").orNull == "true"
    onlyIf("an Android SDK with api-versions.xml (required on CI)") { apiVersions != null || onCi }
    doFirst {
        if (apiVersions == null) throw GradleException("no platforms/*/data/api-versions.xml under the Android SDK: the API scan cannot run on CI")
        check(libs.files.size == 4) { "Bouncy Castle, snakeyaml-engine, Nimbus JOSE+JWT and :sigstore are not on the SDK's runtime classpath: update this task" }
        commandLine(listOf("python3", "-I", script.path, "--min-sdk", appMinSdk, "--api-versions", apiVersions.path, "--jar", jar.get().asFile.path) + libs.flatMap { listOf("--lib", it.path) })
    }
    doLast { done.get().asFile.writeText("") }
}
tasks.named("test") { dependsOn(androidApiScan) }

// Vendored sources, compiled as they are: the SDK's own build (Kotlin 2.5) holds them to its rules, and this build's compiler warns about
// other things.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { compilerOptions { allWarningsAsErrors.set(false) } }
