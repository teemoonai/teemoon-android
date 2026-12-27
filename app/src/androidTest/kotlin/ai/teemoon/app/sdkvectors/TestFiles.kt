package ai.teemoon.app.sdkvectors

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The SDK's vectors, from the test APK's assets (vendor/.../verifier-fixtures/high-level is their root there). */
object TestFiles {
    fun json(path: String): JsonElement = Json.parseToJsonElement(
        InstrumentationRegistry.getInstrumentation().context.assets.open(path.removePrefix("verifier-fixtures/high-level/")).use { it.reader().readText() })
}
