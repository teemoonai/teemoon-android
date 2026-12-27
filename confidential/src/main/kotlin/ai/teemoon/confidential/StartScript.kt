// android leads (the maintainer's call, 2026-12-23: 1.2.2 says so on the trust screen; pinning the known scripts is a later version's); iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Whether a dstack manifest (`app_compose`) runs something of its own before Docker Compose does. The image list is read from the
 * manifest's Compose file alone, so a script beside that file could start a container the list doesn't name, or change the file: dstack
 * writes the Compose file first and runs the script in the same shell after. The script is part of the measured manifest, so its text is
 * attested; teemoon doesn't read what it does, and says so where the list stands.
 *
 * Information only: no verdict, no colour, no send gate and no cache key reads it.
 *
 * dstack's fields that run text (its public source, `AppCompose` and `app-compose.sh`, 2026-12-23): `pre_launch_script`, sourced just before
 * Compose starts, and `init_script`, one or several, run at boot. `bash_script` runs only in place of Compose, under `runner: bash`, and
 * [ComposeFile] refuses such a manifest whole.
 */
object StartScript {
    private val FIELDS = listOf("pre_launch_script", "init_script")

    /** [manifest] has a start script that isn't blank. A raw Compose file has none. */
    fun runsIn(manifest: String?): Boolean = manifest != null && memo.get(manifest) { read(manifest) }
    /** By text ([TextMemo]): the snapshot asks on every change of the session, on the main thread. */
    private val memo = TextMemo<String, Boolean>()

    private fun read(manifest: String): Boolean {
        val text = manifest.removePrefix("\uFEFF").trimStart()
        if (!text.startsWith("{")) return false
        // names as they are after JSON's escapes, read naively: a name counted once too often only adds the row
        val names = unescaped(text)
        // a manifest that doesn't parse can't be shown to have none: one that names a field is said to have it
        val fields = StrictJson.parse(text) as? JsonObject ?: return FIELDS.any { "\"$it\"" in names }
        // (one with a field written twice is among them: which one dstack runs is not teemoon's to guess)
        return FIELDS.any { hasText(fields[it]) }
    }

    /** [text] with each `\uXXXX` as its character. For counting names only, never for reading a value. */
    private fun unescaped(text: String): String {
        if ("\\u" !in text) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val code = if (text.startsWith("\\u", i) && i + 6 <= text.length) text.substring(i + 2, i + 6).toIntOrNull(16) else null
            if (code != null) { out.append(code.toChar()); i += 6 } else { out.append(text[i]); i++ }
        }
        return out.toString()
    }

    /**
     * dstack hands the shell whatever stands there, so a value that is no string counts too, and so does a text of characters only Unicode
     * calls space: to bash U+00A0 is a command's name. The self-verify script reads it the same way (`start_scripts`).
     */
    private fun hasText(value: JsonElement?): Boolean = when (value) {
        null, JsonNull -> false
        is JsonPrimitive -> value.content.any { it !in " \t\r\n" }
        is JsonArray -> value.any(::hasText)
        is JsonObject -> true
    }
}

/** What the trust screen and the copied report say beside a start script ([StartScript]). DRAFT words (2026-12-23), one place. */
object StartScriptCopy {
    /** Under the images the manifest names. [attested]: this machine's verified quote commits to the manifest; without that the row doesn't say it. */
    fun row(attested: Boolean): String =
        if (attested) "near.ai also runs a start script on this machine. its text is part of what was attested, but teemoon doesn't check what it does."
        else "near.ai also runs a start script on this machine. teemoon doesn't check what it does."
    /** After a sentence that is true of the Compose file and says nothing of the script beside it. */
    const val NOT_COVERED = "this doesn't cover the start script."
    /** On the row of an image that the Compose file doesn't name. DRAFT (2026-12-24). */
    const val NAMED = "named in the start script."
    /** The copied report's line. */
    fun report(model: Boolean, gateway: Boolean): String? = when {
        model && gateway -> "model and gateway"
        model -> "model"
        gateway -> "gateway"
        else -> null
    }?.let { "Start script ($it): present, not checked by teemoon" }
}
