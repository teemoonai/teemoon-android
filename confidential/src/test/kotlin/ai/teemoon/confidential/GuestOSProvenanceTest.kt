// ports: teemoonTests/GuestOSProvenanceTests.swift (iOS v1.3.2; the hash→source map suite; the three
//        os_image_hash wire-shape extraction tests exercise AttestationService and move with that row)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestOSProvenanceTest {
    // near.ai's modules, for the recorded AMD report
    init { TestEngine.install() }
    private val modelOSHash = "9b69bb1698bacbb6985409a2c272bcb892e09cdcea63d5399c6768b67d3ff677"

    @Test fun knownHash_mapsToPublishedRelease() {
        val src = GuestOSProvenance.source(modelOSHash)!!
        assertEquals("v0.5.5", src.tag)
        assertEquals("25c25025c556ab2f797eeda3bab433f38a8ffb7a", src.commit)
        assertEquals("https://github.com/nearai/private-ml-sdk/releases/tag/v0.5.5", src.releaseURL)
    }

    @Test fun sha256PrefixAndCaseAreNormalized() {
        assertEquals("v0.5.5", GuestOSProvenance.source("sha256:$modelOSHash")?.tag)
        assertEquals("v0.5.5", GuestOSProvenance.source(modelOSHash.uppercase())?.tag)
    }

    /** The gateway node's hash is NOT a dstack-nvidia release — it must not resolve to a source link. */
    @Test fun unknownHash_yieldsNoSource() {
        assertNull(GuestOSProvenance.source("da9a3d5cc196a1a76d953fb27069be428ddf60a1ce10b0534c3cf968d3053fde"))
        assertNull(GuestOSProvenance.source("deadbeef"))
    }

    /**
     * protects: the images near.ai's Intel nodes boot lead to the dstack release whose digest.txt is their hash (matched 2026-12-24), and a release's dev image, which
     * no near.ai node may boot, to none.
     */
    @Test fun theImagesOfTheLiveFleetMapToTheirPublishedReleases() {
        for ((hash, tag, commit) in listOf(
            Triple("3bb7d262416f47db06855d7b7cf7d380538747206014b3c0adcddfef9b7c4ef2", "v0.5.15", "ee82bd6a4fb5a33cb0cfe52df54b31d665f0488a"),
            Triple("4597735f1a38ad8ec9f781356b88737fc052062deb7c9aaa4be89bf1b35643ca", "v0.5.15", "ee82bd6a4fb5a33cb0cfe52df54b31d665f0488a"),
            Triple("91fd5d69ccee3e5ea4f2aeb8c9b632c4358c4ecfc29ba1aa6fb1e402af209829", "v0.5.12", "7f7b2762d4353943eb2c004d89025977794d7d24"),
            Triple("8db40cb23008d6213668b5816702d100b37b859a8a5bfd18d938ae3a1b3715bd", "v0.5.12", "7f7b2762d4353943eb2c004d89025977794d7d24"),
        )) assertEquals(hash, GuestOSProvenance.Source(GuestOSProvenance.Maker.DSTACK, tag, commit, "https://github.com/Dstack-TEE/meta-dstack/releases/tag/$tag"), GuestOSProvenance.source(hash))
        assertEquals("dstack-nvidia-dev-0.5.15", null, GuestOSProvenance.source("8ca5a74519d2229acf7d5439cd9d5ca08e8eb89f41060e1f04ef8c8a8e0c7894"))
    }

    /**
     * The os-v0.6.8 row is an AMD guest's. Its report's own `os_image_hash` is unsigned, so the recorded release is named only once AMD's root verified a launch measurement
     * that recomputes to that hash.
     */
    @Test fun anAmdGuestsRowNamesTheReleaseOnlyOnceItsMeasurementVerified() {
        val hash = "c85866a6d545383b7dfd3d8b87196b441a6db420074e7d63ba67bf1b8025785b"
        val entry = LiveDsv41.snpAbliterated.list[0]; val evidence = AmdFixtures.evidence(entry)
        val verified = AmdFixtures.verify(evidence, AmdFixtures.CAPTURED_AT); val launch = SnpLaunch.verify(evidence, AmdFixtures.compose(entry))
        assertEquals(hash, launch.osImageHash)
        fun measured(leg: SnpLeg?, of: String = hash) = AttestationRecord.preview.copy(modelSnp = leg).osImageIsMeasured(of)
        assertEquals("a TDX record's row is unchanged", true, measured(null))
        for (leg in listOf(SnpLeg(SnpAuth.Unreachable("x"), ModelCandidates.Why.HARDWARE_UNREACHABLE, null, launch), SnpLeg(SnpAuth.Failed("x"), ModelCandidates.Why.QUOTE_INVALID, null, launch),
            SnpLeg(verified, ModelCandidates.Why.BOOT_LOG, null, launch), SnpLeg(verified, null, null, null))) {
            assertEquals("${leg.auth} ${leg.why}", false, measured(leg)); assertNull(GuestOSProvenance.source(hash, measured(leg)))
        }
        assertEquals("no maker on an unsigned word", GuestOSDraftCopy.UNMATCHED_NAME to GuestOSDraftCopy.UNMATCHED_NOTE, GuestOSProvenance.source(hash, false).let { GuestOSCopy.name(it) to GuestOSCopy.note(it, recomputed = false) })
        val good = SnpLeg(verified, null, null, launch); val served = "sha256:${hash.uppercase()}"
        assertEquals("os-v0.6.8", GuestOSProvenance.source(served, measured(good, served))?.tag)
        assertEquals("another hash than the measured one names nothing", false, measured(good, modelOSHash))
    }

    /**
     * protects: on Intel hardware nothing on the lock page says what was booted, only what the enclave reports: teemoon compares no boot register with a published
     * build (2026-12-24). AMD's launch measurement is recomputed: there it may.
     */
    @Test fun onlyAmdsRecomputedLaunchSaysWhatWasBooted() {
        val hash = "c85866a6d545383b7dfd3d8b87196b441a6db420074e7d63ba67bf1b8025785b"; val intel = "9b69bb1698bacbb6985409a2c272bcb892e09cdcea63d5399c6768b67d3ff677"
        val entry = LiveDsv41.snpAbliterated.list[0]; val evidence = AmdFixtures.evidence(entry); val launch = SnpLaunch.verify(evidence, AmdFixtures.compose(entry))
        fun said(r: AttestationRecord, of: String) = r.launchRecomputed(of) to r.modelLaunchRecomputed
        assertEquals("an Intel record", false to false, said(AttestationRecord.preview, intel))
        assertEquals("not verified", false to false, said(AttestationRecord.preview.copy(modelSnp = SnpLeg(SnpAuth.Unreachable("x"), ModelCandidates.Why.HARDWARE_UNREACHABLE, null, launch)), hash))
        val amd = AttestationRecord.preview.copy(modelSnp = SnpLeg(AmdFixtures.verify(evidence, AmdFixtures.CAPTURED_AT), null, null, launch))
        assertEquals(true to true, said(amd, hash)); assertEquals("another image", false to true, said(amd, intel))
        for (source in listOf(GuestOSProvenance.source(intel), GuestOSProvenance.source(hash), null)) {
            val reported = GuestOSCopy.note(source, recomputed = false)
            assertTrue(reported, "this enclave reports" in reported && "measured" !in reported)
            assertTrue("recomputed for this image" in GuestOSCopy.note(source, recomputed = true))
        }
        for (claim in listOf(EnclaveGrouping.binding(startScript = false, amd = false), EnclaveGrouping.binding(startScript = true, amd = true), RunningCodeDraftCopy.CLAIM, RunningCodeDraftCopy.CLAIM_WITH_SCRIPT))
            assertTrue(claim, "depends on the guest system being the one" in claim && "can't" !in claim && "booted" !in claim)
        assertEquals(RunningCodeDraftCopy.BINDING_AMD, EnclaveGrouping.binding(startScript = false, amd = true))
    }
}
