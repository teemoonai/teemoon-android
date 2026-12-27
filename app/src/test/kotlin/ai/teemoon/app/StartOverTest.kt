// ports: teemoonTests/StartOverTests.swift @ iOS port pending (1.3)
//  teemoon play: settings › start over wipes this app's chats, settings, keys and setups and returns it to first launch;
// "keep downloaded gemma" (on by default) keeps the multi-gigabyte weights. The wipe runs at the next launch, before any
// store opens, from a marker the row writes. StartOver lives in src/playOnly, which the store build never compiles; the JVM
// suite compiles it on every non-play run (app/build.gradle.kts), as src/play-review is tested whichever store a build is for.
package ai.teemoon.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class StartOverTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A fake app: its data directory (files, databases, shared_prefs, no_backup, cache, code_cache, lib) and its external dirs. */
    private inner class Tree {
        val base: File = tmp.newFolder("app")
        val data = File(base, "data")
        val files = File(data, "files")
        val localModels = File(files, "LocalModels")
        val weights = File(localModels, "litert/litert-community/gemma-4-E2B-it-litert-lm/gemma-4-E2B-it.litertlm")
        val db = File(data, "databases/teemoon-chat.db")
        val wal = File(data, "databases/teemoon-chat.db-wal")
        val prefs = File(data, "shared_prefs/teemoon-settings.xml")
        val config = File(files, "providers.json")
        val key = File(files, "keys/api.openrouter.ai")
        val attachment = File(files, "attachments/a.jpg")
        val noBackup = File(data, "no_backup/nearai-last-passing.json")
        val cache = File(data, "cache/near-import/export.json")
        val codeCache = File(data, "code_cache/profile.prof")
        val lib = File(data, "lib")
        val extCache = File(base, "ext/cache/img")
        val extFiles = File(base, "ext/files/log.txt")
        val marker = File(data, StartOver.MARKER_NAME)

        init {
            for (f in listOf(weights, db, wal, prefs, config, key, attachment, noBackup, cache, codeCache, extCache, extFiles)) {
                f.parentFile!!.mkdirs(); f.writeText("x")
            }
            lib.mkdirs()
        }

        var keysWiped = 0
        fun startOver() = StartOver(marker = marker, roots = listOf(data, extCache.parentFile!!, extFiles.parentFile!!),
            alwaysKept = listOf(File(data, "code_cache"), lib), keptWhenKeepingModels = listOf(localModels), wipeKeys = { keysWiped++ })
        fun rel(f: File) = f.relativeTo(data).path
    }

    @Test fun keepingGemmaDeletesEverythingButTheWeights() {
        val t = Tree()
        val doomed = StartOver.plan(roots = listOf(t.data), keep = listOf(t.localModels, File(t.data, "code_cache"), t.lib)).map(t::rel).toSet()
        assertEquals(setOf("files/providers.json", "files/keys", "files/attachments", "databases", "shared_prefs", "no_backup", "cache"), doomed)
    }

    @Test fun notKeepingGemmaDeletesTheWeightsToo() {
        val t = Tree()
        val doomed = StartOver.plan(roots = listOf(t.data), keep = listOf(File(t.data, "code_cache"), t.lib)).map(t::rel).toSet()
        assertTrue("the whole files directory goes, LocalModels with it: $doomed", "files" in doomed)
        assertFalse("code_cache is the runtime's, never the user's", "code_cache" in doomed)
    }

    @Test fun theRowOnlyWritesAMarkerAndTheNextLaunchWipes() {
        val t = Tree()
        val so = t.startOver()
        so.request(keepModels = true)
        assertTrue(t.marker.isFile)
        assertTrue("nothing is deleted while the store is open", t.db.isFile)

        assertTrue(so.runIfPending())
        assertFalse(t.marker.exists())
        assertFalse("chats", t.db.exists()); assertFalse("chats' wal", t.wal.exists())
        assertFalse("settings and onboarding state", t.prefs.exists())
        assertFalse("setups", t.config.exists())
        assertFalse("keys", t.key.exists())
        assertFalse(t.attachment.exists()); assertFalse(t.noBackup.exists()); assertFalse(t.cache.exists())
        assertFalse(t.extCache.exists()); assertFalse(t.extFiles.exists())
        assertTrue("kept: keep downloaded gemma was on", t.weights.isFile)
        assertTrue(t.codeCache.isFile); assertTrue(t.lib.isDirectory)
        assertEquals("the keystore's keys", 1, t.keysWiped)
        assertTrue("the roots themselves stay; only their contents go", t.data.isDirectory && t.extCache.parentFile!!.isDirectory)
    }

    @Test fun withoutKeepTheWeightsGo() {
        val t = Tree()
        val so = t.startOver()
        so.request(keepModels = false)
        assertTrue(so.runIfPending())
        assertFalse(t.weights.exists()); assertFalse(t.localModels.exists())
        assertTrue(t.codeCache.isFile)
    }

    @Test fun noMarkerNoWipe() {
        val t = Tree()
        val so = t.startOver()
        assertFalse(so.runIfPending())
        assertTrue(t.db.isFile); assertTrue(t.config.isFile)
        assertEquals(0, t.keysWiped)
    }

    /** iOS decodes a bad marker to the default: the wipe still runs, and the weights stay. */
    @Test fun anUnreadableMarkerStillWipesAndKeepsTheWeights() {
        val t = Tree()
        t.marker.writeText("{not json")
        assertTrue(t.startOver().runIfPending())
        assertFalse(t.db.exists()); assertTrue(t.weights.isFile); assertFalse(t.marker.exists())
    }

    @Test fun theMarkerSaysWhatWasAsked() {
        val t = Tree()
        val so = t.startOver()
        assertNull(so.pending())
        so.request(keepModels = false); assertEquals(false, so.pending())
        so.request(keepModels = true); assertEquals(true, so.pending())
    }

    /** A link in the data directory goes; what it points at, outside this app, does not. */
    @Test fun aLinkIsDeletedNotFollowed() {
        val t = Tree()
        val outside = File(tmp.newFolder("elsewhere"), "theirs.txt").apply { writeText("x") }
        Files.createSymbolicLink(File(t.files, "link").toPath(), outside.parentFile!!.toPath())
        val so = t.startOver()
        so.request(keepModels = true)
        assertTrue(so.runIfPending())
        assertFalse(Files.exists(File(t.files, "link").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(outside.isFile)
    }

    @Test fun keepIsTheDefault() {
        assertTrue(StartOver.KEEP_MODELS_BY_DEFAULT)
        assertTrue(StartOverModel().keepGemma)
    }

    // MARK: the page's state holder

    @Test fun confirmingWritesTheRequestAndFades() = runBlocking {
        val m = StartOverModel()
        m.keepGemma = false
        m.ask(); assertTrue(m.confirming)
        var asked: Boolean? = null
        assertTrue(m.confirm { asked = it })
        assertEquals(false, asked)
        assertFalse(m.confirming); assertTrue(m.fading)
        assertEquals(StartOverCopy.FOOTER, m.footer)
    }

    @Test fun aFailedRequestSaysSoInTheFooterAndStays() = runBlocking {
        val m = StartOverModel()
        m.ask()
        assertFalse(m.confirm { throw IOException("no space left on device") })
        assertFalse(m.fading)
        assertEquals("couldn't start over: no space left on device", m.footer)
    }

    @Test fun cancelLeavesEverything() {
        val m = StartOverModel()
        m.ask(); m.cancel()
        assertFalse(m.confirming); assertFalse(m.fading)
    }

    /** DRAFT_STRINGS.md (iOS, "Play build"): every string as the table gives it, lowercase. */
    @Test fun theCopyIsTheDraft() {
        assertEquals("teemoon play", StartOverCopy.SECTION)
        assertEquals("start over", StartOverCopy.TITLE)
        assertEquals("keep downloaded gemma", StartOverCopy.KEEP_TOGGLE)
        assertEquals("the model file stays on this phone, so first run can use it without downloading it again.", StartOverCopy.KEEP_FOOTER)
        assertEquals("deletes this app's chats, settings, keys and setups, and opens it as if just installed. only in teemoon play.", StartOverCopy.FOOTER)
        assertEquals("start over?", StartOverCopy.CONFIRM_TITLE)
        assertEquals("teemoon play closes. open it again and it starts from the first launch.", StartOverCopy.CONFIRM_MESSAGE)
        assertEquals("couldn't start over: disk full", StartOverCopy.failure("disk full"))
        val all = listOf(StartOverCopy.SECTION, StartOverCopy.TITLE, StartOverCopy.KEEP_TOGGLE, StartOverCopy.KEEP_FOOTER, StartOverCopy.FOOTER,
            StartOverCopy.CONFIRM_TITLE, StartOverCopy.CONFIRM_MESSAGE, StartOverCopy.CANCEL)
        all.forEach { assertEquals(it.lowercase(), it) }
    }
}
