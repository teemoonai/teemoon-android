// NEAR AI's examples in Kotlin. The verifier engine runs only on Android, so they are programs inside a small app.
// The app is a module of the bindings' Gradle build so that it compiles against the Android library in this tree. Nothing
// depends on it, it is not published, and it is not part of the AAR.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ai.teemoon.nearai.examples"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.teemoon.nearai.examples"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // An example is never published: the debug key makes the minified app installable.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

dependencies {
    // An app of its own depends on the published AAR instead of these two. :android packages the SDK's jar inside the AAR and
    // so does not hand it on as a dependency of the project.
    implementation(project(":android"))
    compileOnly(project(":sdk"))

    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.3")
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.compose.material3:material3")

    testImplementation(project(":sdk"))
    // The guide's OkHttp example, which is compiled and never run (ReadmeExamples.kt).
    testCompileOnly(project(":okhttp"))
    testImplementation(kotlin("test-junit"))
}
