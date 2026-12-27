// ports: teemoon/App/StartOver.swift @ iOS port pending (1.3)
// teemoon play only (#65): settings › start over. This file is in src/playOnly, which only `-Pteemoon.playId=true` compiles
// into the app (app/build.gradle.kts); iOS keeps it behind `#if PLAY`. Never move it to src/main: it deletes every chat and
// key. The row writes a marker and quits; the wipe runs at the next launch, before any store is open (StartOverTest).
package ai.teemoon.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * What start over deletes and keeps, as files: no Context, so the JVM suite runs it against a temp directory.
 * [StartOverLaunch] binds it to this app's directories and the Android Keystore.
 *
 * @param marker the request the row leaves for the next launch; outside what [plan] walks, and deleted last.
 * @param roots directories whose CONTENTS go; the directories themselves stay (the framework expects its own to exist).
 * @param alwaysKept never deleted, with everything under them: the runtime's (code_cache, the native-library link), not the user's.
 * @param keptWhenKeepingModels kept, with everything under them, when the request keeps models ("keep downloaded gemma").
 * @param wipeKeys deletes this app's keystore keys. iOS wipes its keychain groups; Android's keystore entries are this UID's alone.
 */
class StartOver(
    val marker: File,
    val roots: List<File>,
    val alwaysKept: List<File>,
    val keptWhenKeepingModels: List<File>,
    private val wipeKeys: () -> Unit,
    private val log: (String) -> Unit = {},
) {
    /** The row: remember what was asked. Nothing is deleted while the stores are open. Throws when the marker can't be written. */
    fun request(keepModels: Boolean) {
        marker.parentFile?.mkdirs()
        val tmp = File(marker.parentFile, marker.name + ".tmp")
        tmp.writeText("""{"keepModels":$keepModels}""")
        Files.move(tmp.toPath(), marker.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Whether a request waits, and what it asked: null when there is none. A marker that can't be read keeps the models, as iOS decodes it. */
    fun pending(): Boolean? {
        if (!marker.isFile) return null
        val text = try { marker.readText() } catch (_: IOException) { return KEEP_MODELS_BY_DEFAULT }
        return runCatching { (Json.parseToJsonElement(text) as JsonObject)["keepModels"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
            ?: KEEP_MODELS_BY_DEFAULT
    }

    /**
     * At launch, before anything opens a file: wipe if a request is waiting. Returns whether it wiped. A file that will not
     * go is logged and the rest still goes (iOS does the same); the marker goes last either way, so a launch never wipes the
     * NEXT session's chats over one stubborn file.
     */
    fun runIfPending(): Boolean {
        val keep = pending() ?: return false
        val kept = alwaysKept + listOf(marker) + (if (keep) keptWhenKeepingModels else emptyList())
        for (f in plan(roots, kept)) {
            try { deleteTree(f.toPath()) } catch (e: IOException) { log("could not delete ${f.name}: $e") }
        }
        try { wipeKeys() } catch (e: Exception) { log("keystore wipe failed: $e") }
        if (!marker.delete() && marker.exists()) log("could not delete the start-over marker")
        log("started over (kept models: $keep)")
        return true
    }

    companion object {
        /** "keep downloaded gemma" starts on: the weights are gigabytes and re-downloading them tests nothing. */
        const val KEEP_MODELS_BY_DEFAULT = true
        const val MARKER_NAME = "teemoon-start-over.json"

        /** Everything under [roots] except [keep] and the directories on the way to it. Links are listed, never walked. */
        fun plan(roots: List<File>, keep: List<File>): List<File> {
            val kept = keep.map { it.absoluteFile.normalize().path }
            fun walk(dir: File): List<File> = (dir.listFiles()?.sortedBy { it.name } ?: emptyList()).flatMap { child ->
                val path = child.absoluteFile.normalize().path
                when {
                    kept.any { path == it || path.startsWith("$it/") } -> emptyList()
                    kept.any { it.startsWith("$path/") } && !Files.isSymbolicLink(child.toPath()) -> walk(child)
                    else -> listOf(child)
                }
            }
            return roots.flatMap(::walk)
        }

        /** Deletes [path] and everything under it without following a link out of it (a link is deleted, not its target). */
        private fun deleteTree(path: Path) {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) { Files.delete(path); return }
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult { Files.delete(file); return FileVisitResult.CONTINUE }
                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir); return FileVisitResult.CONTINUE
                }
            })
        }
    }
}
