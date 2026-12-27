package ai.teemoon.nearai

import ai.teemoon.nearai.testing.BlockingTransport
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue

class SigstoreLiveTest {
    private val digest = "sha256:91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"
    private val policy = ImageProvenancePolicy("nearai/compose-manager", ".github/workflows/build.yml")
    private val bundle = TestFiles.file("test-fixtures/provenance/compose-manager-launcher.bundle.json").readBytes()
    private val nobody = BlockingTransport()

    @Test fun liveAnUpdateFromSigstore() = runBlocking<Unit> {
        assumeTrue(!System.getenv("SIGSTORE_LIVE").isNullOrEmpty(), "SIGSTORE_LIVE is not set")
        val file = File.createTempFile("sigstore-root", null).apply { delete() }
        val store = object : SigstoreRootStore {
            override val name = file.path
            override suspend fun load() = if (file.exists()) file.readBytes() else null
            override suspend fun save(state: ByteArray) = file.writeBytes(state)
        }
        try {
            for (transport in listOf(UrlConnectionTransport(), nobody)) {
                val environment = SdkEnvironment(sigstoreRootUpdates = SigstoreRootUpdates(store, transport))
                val verified = ImageProvenanceVerifier(environment = environment).verifyImageProvenance(listOf(bundle), digest, policy)
                assertEquals(SigstoreRootSource.UPDATED to false, verified.trustedRootSource to verified.isTrustedRootStale)
            }
            assertTrue(nobody.attempts.isEmpty())
            println("live: ${file.length()} bytes kept")
        } finally {
            file.delete()
        }
    }
}
