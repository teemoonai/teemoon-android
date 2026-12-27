// Android-only (1.2.2, no Swift source): a few small file reads the main thread needs the answer of, made on a lane while it waits.
package ai.teemoon.app

import ai.teemoon.providers.DiskLane

/**
 * One lane for the small reads the main thread asks for and waits on (DiskLane): the journeys' arm marker and planted config (src/seeding). Each was a file call on the main thread, which the device
 * tests' MainThreadDiskGuard fails a run on (1.2.2). The caller still gets its answer before it goes on: behaviour is
 * what it was, the disk work is the lane's.
 */
internal object SmallReads {
    private val lane by lazy { DiskLane.ordered("teemoon-small-reads") }
    fun <T> await(work: () -> T): T = lane.start(work).get()
}
