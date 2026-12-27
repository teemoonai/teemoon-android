// Android-only, test-only (1.2.2): the JVM-wide "no live host in a test" guard. Every module's unit tests get it
// (root build.gradle.kts, NO LIVE HOST IN A JVM TEST); nothing ships it.
plugins { alias(libs.plugins.kotlin.jvm) }

dependencies { testImplementation(libs.junit) }

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
