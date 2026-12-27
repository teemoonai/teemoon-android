// android-only: whether a Keystore account holds a key, for screens that ask on every recomposition.
package ai.teemoon.providers

/**
 * Whether [account] holds a key: decrypted once, then kept as a yes/no — never the key itself — and moved only by
 * [save] and [delete], the account's only writers. A screen that asked [Keystore.load] on every recomposition
 * decrypted through the Android Keystore on the main thread each time (the Brave key, 557 ms across one chat open and
 * a send on the Pixel 10 Pro, 2026-11-07).
 */
class KeyPresence(private val keystore: Keystore, private val account: String, disk: DiskLane = DiskLane.Inline) {
    @Volatile private var known: Boolean? = null
    /** The one read: started at construction on the app's lane (1.2.2), so the first screen that asks finds the answer or waits for this read; on the caller's thread at the first ask without one. */
    private val first = disk.start { keystore.load(account)?.isNotBlank() == true }

    fun has(): Boolean = known ?: first.get().let { read -> synchronized(this) { known ?: read.also { known = it } } }

    fun save(value: String) { keystore.save(value, account); synchronized(this) { known = true } }

    fun delete() { keystore.delete(account); synchronized(this) { known = false } }
}
