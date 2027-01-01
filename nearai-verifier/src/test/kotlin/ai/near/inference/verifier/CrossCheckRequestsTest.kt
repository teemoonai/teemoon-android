package ai.near.inference.verifier

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class CrossCheckRequestsTest {
    private val requests = File(System.getProperty("verifier.crossCheckRequests"))
    private val pins = File("cross-check/replies.sha256").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }

    // protects: near.ai's modules give their recorded replies to forty requests, sound and tampered
    @Test fun theRequestsReplyWithThePinnedHashes() {
        val files = requests.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertEquals(40, files.size)
        assertEquals(files.map { it.name.removeSuffix(".json") }.toSet(), pins.keys)
        NodeEngine().use { node ->
            for (file in files) {
                val module = if (file.name.endsWith(".snp.json")) VerifierModule.SNP_TDX_VERIFIER else VerifierModule.DCAP
                assertEquals(pins.getValue(file.name.removeSuffix(".json")), sha256(node.call(module, file.readBytes(), VerifierLimits())), file.name)
            }
        }
    }

    // protects: what the phone tests itself with at the first check is part of the same recorded set
    @Test fun theShippedSelfTestRequestsAreAmongThem() {
        for (vector in VerifierModule.entries.flatMap { it.selfTest }) {
            assertContentEquals(File(requests, "${vector.name}.json").readBytes(), vector.shippedRequest(), vector.name)
            assertEquals(vector.replySha256, pins[vector.name], vector.name)
        }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
