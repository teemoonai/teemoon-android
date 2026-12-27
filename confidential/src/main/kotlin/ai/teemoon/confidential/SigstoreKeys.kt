// android leads (docs/SDK_ADOPTION.md section 18, 2026-12-24); iOS has the same rule in its own BuildProof.
//
// Whose keys a build proof is checked with: the certificate authorities (Fulcio) and the logs (Rekor, certificate
// transparency, timestamps) of Sigstore's published trusted root. The SDK's Sigstore module carries one, and
// keeps a newer one up to date ([CurrentSigstoreKeys]). When it asks, how long it waits and which root counts are the module's
// rules (TrustedRootKeeper); what is the app's is the file and the connection.
package ai.teemoon.confidential

import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.SigstoreRootDownload
import ai.teemoon.nearai.SigstoreRootStore
import ai.teemoon.nearai.SigstoreRootUpdates
import ai.teemoon.sigstore.TrustedRoot
import ai.teemoon.sigstore.TrustedRootKeeper
import ai.teemoon.sigstore.TrustedRootStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant

interface SigstoreKeys {
    /**
     * Runs [check] with the keys to use now, and what it gives. It may run twice: again under newer keys, when it threw a refusal that a missing key explains.
     * `usedOlder`: Sigstore's newest couldn't be fetched for a week or more, or were withdrawn. It is a word for the reader and no failure.
     */
    suspend fun <T> withKeys(check: (root: TrustedRoot, usedOlder: Boolean) -> T): T

    /** The keys the module carries, and nothing asked. */
    object BuiltIn : SigstoreKeys {
        private val root by lazy { TrustedRoot.fromJson(TrustedRoot.builtInJson) }
        override suspend fun <T> withKeys(check: (TrustedRoot, Boolean) -> T): T = check(root, false)
    }
}

/**
 * Sigstore's current keys, asked for at tuf-repo-cdn.sigstore.dev only when a build proof is about to be checked: once a week, once a day while that fails, and once more, at most
 * once a day, for a proof whose key is unknown. AppState makes one for the process, over one [file]. A proof waits eight seconds for it at most, and nothing waits for a proof: no
 * send, no verdict ([ConfidentialSession.verifyImageProvenance]).
 */
class CurrentSigstoreKeys(file: File, transport: HttpTransport, private val log: (String) -> Unit = {}, private val now: () -> Instant = Instant::now) : SigstoreKeys {
    private val store = SigstoreKeysFile(file)
    private val download = SigstoreRootDownload(transport)
    private val keeper = TrustedRootKeeper({ url, limit -> download.contents(url, limit) }, store)

    /** The same for the SDK's own check of build proofs. Over the same file, by the same name, so the two ask as one. */
    val updates = SigstoreRootUpdates(store, transport)

    override suspend fun <T> withKeys(check: (TrustedRoot, Boolean) -> T): T = keeper.withRoot(now()) {
        note(it.isStoreFailing)
        check(it.trustedRoot, it.isStale)
    }

    /** The file can't be read, written or trusted to keep: Sigstore isn't asked then. For the local log alone, once until it works again; no check, word or colour reads it. */
    @Volatile private var saidFailing = false
    private fun note(isFailing: Boolean) {
        if (isFailing && !saidFailing) log("[provenance] the file for sigstore's keys can't be read, written or kept: they aren't updated")
        saidFailing = isFailing
    }

    companion object {
        /** Under noBackupFilesDir: public, signed data and the times it was asked for. */
        const val FILE = "sigstore-keys"
    }
}

/** One file, replaced whole. Nothing in it is believed: every signature is walked again when it is read. */
internal class SigstoreKeysFile(private val file: File) : TrustedRootStore, SigstoreRootStore {
    override val name: String = file.absolutePath

    override suspend fun load(): ByteArray? = withContext(Dispatchers.IO) {
        // far longer than anything the module writes: not its file, and the next question replaces it
        if (!file.exists() || file.length() > MAX_BYTES) null else file.readBytes()
    }

    /** Throws when it can't be kept: what can't be kept is not asked for. */
    override suspend fun save(state: ByteArray): Unit = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { it.write(state); it.fd.sync() }
        if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("not kept") }
    }

    private companion object { const val MAX_BYTES = 16L * 1024 * 1024 }
}

/** DRAFT (2026-12-24; final wording is the maintainer's), the iPhone's words. */
object SigstoreKeysDraftCopy {
    const val OLDER = "checked with older sigstore keys; the newest couldn't be fetched."
}
