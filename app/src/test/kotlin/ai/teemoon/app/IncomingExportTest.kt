// android-only: the import redesign's (f), an export opened from Files or shared to teemoon (pm 2026-10-30).
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncomingExportTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun onlyAJsonContentURIIsAnExport() {
        for (action in listOf(IncomingExport.ACTION_VIEW, IncomingExport.ACTION_SEND)) {
            assertTrue(IncomingExport.accepts(action, "application/json", "content"))
            assertTrue(IncomingExport.accepts(action, "Application/JSON; charset=utf-8", "content"))
        }
        assertFalse("octet-stream is the picker's fallback, not an intent's", IncomingExport.accepts(IncomingExport.ACTION_VIEW, "application/octet-stream", "content"))
        assertFalse("no file: URIs", IncomingExport.accepts(IncomingExport.ACTION_VIEW, "application/json", "file"))
        assertFalse("no web links", IncomingExport.accepts(IncomingExport.ACTION_VIEW, "application/json", "https"))
        assertFalse(IncomingExport.accepts(IncomingExport.ACTION_VIEW, null, "content"))
        assertFalse(IncomingExport.accepts("android.intent.action.MAIN", "application/json", "content"))
    }

    @Test fun theCopyIsTheFileAndAnAcceptedArrivalReplacesAnEarlierOne() {
        val cache = tmp.newFolder("cache")
        val first = IncomingExport.copy({ "[1]".byteInputStream() }, cache)
        val second = IncomingExport.copy({ "[{\"id\":\"x\"}]".byteInputStream() }, cache)
        assertEquals("[{\"id\":\"x\"}]", second.readText())
        assertTrue(IncomingExport.receive(second, busy = false, cacheDir = cache))
        assertFalse("an earlier arrival's copy goes", first.exists())
        assertEquals(listOf(second.name), java.io.File(cache, IncomingExport.DIR).list()!!.toList())
        IncomingExport.discard(cache)
        assertEquals("a declined file is not kept", emptyList<String>(), java.io.File(cache, IncomingExport.DIR).list()!!.toList())
    }

    /**
     * A second "open with" or share while the first file is being checked or imported is dropped, as iOS's onOpenURL
     * drops it while ChatImportModel.isBusy — and it no longer deletes the file the running import still reads: the
     * confirm reads it a second time to write.
     */
    @Test fun aSecondArrivalDuringACheckLeavesTheFileBeingChecked() {
        val cache = tmp.newFolder("cache")
        val first = IncomingExport.copy({ "[1]".byteInputStream() }, cache)
        assertTrue(IncomingExport.receive(first, busy = false, cacheDir = cache))
        val second = IncomingExport.copy({ "[2]".byteInputStream() }, cache)
        assertTrue("the file being checked was deleted by the next arrival", first.exists())
        assertEquals("[1]", first.readText())
        assertFalse("an arrival while busy is taken", IncomingExport.receive(second, busy = true, cacheDir = cache))
        assertTrue(first.exists())
        assertFalse("the dropped arrival's copy is kept", second.exists())
    }

    /** Two arrivals in the same millisecond are two files. */
    @Test fun eachArrivalHasItsOwnCopy() {
        val cache = tmp.newFolder("cache")
        val a = IncomingExport.copy({ "[1]".byteInputStream() }, cache)
        val b = IncomingExport.copy({ "[2]".byteInputStream() }, cache)
        assertFalse(a == b)
        assertEquals("[1]", a.readText())
    }

    /**
     * 1.1.1 audit B10: any app can share a stream to teemoon, and the staging copy took all of it — an endless or huge
     * stream filled the phone's disk. Over the cap the copy stops reading, throws (the import's existing "can't open"
     * card), and leaves no partial file behind.
     */
    @Test fun anOversizeStreamStopsAndLeavesNoFile() {
        val cache = tmp.newFolder("cache")
        val cap = 100_000L
        var served = 0L
        val huge = object : java.io.InputStream() {
            val total = 50L * 1024 * 1024
            override fun read(): Int = if (served >= total) -1 else { served++; '[' .code }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served >= total) return -1
                val n = minOf(len.toLong(), total - served).toInt(); java.util.Arrays.fill(b, off, off + n, '['.code.toByte()); served += n; return n
            }
        }
        val thrown = runCatching { IncomingExport.copy({ huge }, cache, maxBytes = cap) }
        assertTrue("the oversize copy was kept: ${thrown.getOrNull()?.length()} bytes", thrown.isFailure)
        assertTrue("it read on past the cap: $served bytes", served <= cap + 64 * 1024)
        assertEquals("the partial copy is removed", emptyList<String>(), java.io.File(cache, IncomingExport.DIR).list()!!.toList())
        // a file at the cap exactly is still taken
        val atCap = IncomingExport.copy({ java.io.ByteArrayInputStream(ByteArray(cap.toInt()) { '['.code.toByte() }) }, cache, maxBytes = cap)
        assertEquals(cap, atCap.length())
    }

    /**
     * The default cap is half the free space less the import's own reserve (the import writes about as much again into
     * the store): a phone short of room takes nothing.
     */
    @Test fun theDefaultCapLeavesTheImportItsReserve() {
        val gib = 1024L * 1024 * 1024
        assertEquals((10 * gib - IncomingExport.RESERVE_BYTES) / 2, IncomingExport.stagingCap(10 * gib))
        assertEquals(0L, IncomingExport.stagingCap(IncomingExport.RESERVE_BYTES / 2))
    }
}
