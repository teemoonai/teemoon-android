// Android-first (#68, onboarding map 2026-12-14). Not a port: iOS has no free-space gate before its download either.
package ai.teemoon.providers

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The on-device model is 2.4–3.1 GB. Started on a phone without the room, it ran for minutes and then failed with
 * ENOSPC — after it had filled the disk. A start that can't fit now refuses up front, says so on the row, and moves
 * no bytes.
 */
class LocalModelSpaceCheckTest {

    @get:Rule val tmp = TemporaryFolder()

    private val model = LocalModelCatalog.all.first { it.id == "litert-community/gemma-4-E2B-it-litert-lm" }
    private val mb = 1L shl 20

    @Test fun tooLittleSpaceRefusesTheStartAndSaysSo() = runTest {
        val s = LocalModelStorage(tmp.newFolder(), LocalModelCatalog.all)
        var fetched = false
        val d = LocalModelDownloader(this, s, fetch = { _, _, _ -> fetched = true; 200 }, freeBytes = { 1024 * mb })
        assertFalse(d.start(model))
        advanceUntilIdle()
        assertFalse("no bytes move", fetched)
        assertFalse(d.isDownloading(model.id))
        val message = d.failure(model.id)!!
        assertEquals(LocalDownloadCopy.notEnoughSpace(model.sizeMB * mb + LocalModelDownloader.SPACE_HEADROOM_BYTES, 1024 * mb), message)
        assertTrue(message, message.contains("1.0 gb free"))
        // the row's failure survives the process like any other (LocalModelStorage.failureFile)
        assertEquals(message, s.failure(model.id))
    }

    @Test fun enoughSpaceStarts() = runTest {
        val s = LocalModelStorage(tmp.newFolder(), LocalModelCatalog.all)
        var fetched = false
        val d = LocalModelDownloader(this, s, fetch = { _, _, _ -> fetched = true; 500 }, freeBytes = { 64L * 1024 * mb })
        assertTrue(d.start(model))
        advanceUntilIdle()
        assertTrue(fetched)
    }

    /** A resumed download needs only what is left: the partial's bytes are already on disk. */
    @Test fun thePartialCountsTowardsWhatIsNeeded() = runTest {
        val s = LocalModelStorage(tmp.newFolder(), LocalModelCatalog.all)
        val part = File(s.directory(model.id), "${model.fileName}.part").also { it.parentFile!!.mkdirs() }
        val d = LocalModelDownloader(this, s, fetch = { _, _, _ -> 500 }, freeBytes = { 600 * mb }, partialBytes = { f -> if (f == part) (model.sizeMB - 100) * mb else 0L })
        assertNull(d.spaceShortfall(model))
        val tight = LocalModelDownloader(this, s, fetch = { _, _, _ -> 500 }, freeBytes = { 100 * mb }, partialBytes = { f -> if (f == part) (model.sizeMB - 100) * mb else 0L })
        assertTrue(tight.spaceShortfall(model)!!.startsWith("not enough free space"))
    }

    /** A retry that now fits clears the old refusal; one already running is not re-checked. */
    @Test fun aRetryThatFitsClearsTheRefusal() = runTest {
        val s = LocalModelStorage(tmp.newFolder(), LocalModelCatalog.all)
        var free = 10 * mb
        val d = LocalModelDownloader(this, s, fetch = { _, _, _ -> 500 }, freeBytes = { free })
        assertFalse(d.start(model))
        free = 64L * 1024 * mb
        assertTrue(d.start(model))
        assertNull(d.failure(model.id))
    }

    @Test fun theDefaultMeasuresTheNearestExistingFolder() {
        val base = tmp.newFolder()
        assertTrue(LocalModelDownloader.usableBytes(File(base, "litert/not/yet/made")) > 0)
    }

    /** Final wording (the maintainer 2026-12-16; iOS DownloadSpaceCheckTests.theMessageFillsInBothFiguresToOneDecimal (iOS v1.2.1)), letter for letter. */
    @Test fun theMessageFillsInBothFiguresToOneDecimal() {
        val mib = 1024L * 1024; val gib = 1024 * mib
        assertEquals("not enough free space. this download needs about 2.9 gb free and the phone has 1.5 gb free. free up some space, then tap download again.",
            LocalDownloadCopy.notEnoughSpace(2_968 * mib, gib + gib / 2))
        assertEquals("not enough free space. this download needs about 3.0 gb free and the phone has 1.0 gb free. free up some space, then tap download again.",
            LocalDownloadCopy.notEnoughSpace(3 * gib, gib))
    }
}
