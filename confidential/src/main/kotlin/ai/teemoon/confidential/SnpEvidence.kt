// android leads (1.2.2, the maintainer's call 2026-12-17): AMD SEV-SNP evidence beside Intel TDX. iOS port pending (1.2.2).
//
// References, read and cross-checked, not dependencies:
//  - near.ai inference-sdk v0.5.0 rs/src/dstack/mod.rs, rs/src/dstack/snp.rs, rs/src/snp/report.rs (the envelope, the report's
//    fields and policy, HOST_DATA);
//  - dstack dstack-mr/src/sev.rs and dstack-types (the launch measurement, `measurement.snp.cbor`, `sha256sum.txt`, MrConfigV3);
//  - AMD SEV-SNP Firmware ABI (56860) rev 1.58, ATTESTATION_REPORT v5.
//
// What this file does NOT do: authenticate. Every field read here is the report's own claim until near.ai's verifier (the SDK's
// verify_snp_report, NearSdkSnp; #137) checks the report's signature under a VCEK that chains to AMD's pinned root, and its claims are
// held to the fields read here. The signature covers every report byte read here
// (0x000..0x2a0), so a caller holding both answers holds authenticated values; a caller holding only this one holds nothing.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import java.util.Base64

/** Why SNP evidence was refused. The message is for logs and the DCAP row; no gate matches on it. */
class SnpException(message: String) : Exception(message)

private fun snpRequire(ok: Boolean, message: () -> String) { if (!ok) throw SnpException(message()) }

/** dstack's `Attest` answer for an SEV-SNP guest: the SCALE envelope near.ai serves as `dstack_attestation`. */
class SnpEvidence(
    /** The 1184-byte ATTESTATION_REPORT. */
    val reportBytes: ByteArray,
    /** Certificates the guest attached: none (teemoon fetches the VCEK from AMD), or exactly ASK then VCEK. */
    val certChain: List<ByteArray>,
    /** The MrConfigV3 document HOST_DATA commits to, byte for byte. */
    val mrConfig: String,
    /** The report_data dstack says it asked the hardware to sign; it must be the report's own. */
    val stackReportData: ByteArray,
    /** The VMM's `vm_config`: the launch inputs. Unsigned; trusted only as far as they recompute to the signed MEASUREMENT. */
    val vmConfig: String,
    /**
     * The attestation as served, the hex every field above was decoded from: what near.ai's verifier is handed (#137), so its claims
     * are about these bytes. Empty for evidence built field by field (tests): the verifier refuses it, so such evidence never verifies.
     */
    val attestationHex: String = "",
) {
    val report: SnpReport by lazy { SnpReport.parse(reportBytes) }

    companion object {
        /** A list answer is capped at 4 MB ([AttestationService.MAX_LIST_BYTES]); one envelope is ~4 KB today. */
        const val MAX_BYTES = 1 shl 20

        /**
         * The SCALE envelope, platform tag 3 (SEV-SNP). The MessagePack envelope and the TDX platform are not read here: a TDX guest's
         * quote is `intel_quote`, verified as it always was. Trailing bytes are refused: one byte string, one meaning.
         */
        fun decode(hex: String): SnpEvidence {
            snpRequire(hex.length <= MAX_BYTES * 2) { "oversized dstack attestation" }
            val b = hex.removePrefix("0x").hexToBytesOrNull() ?: throw SnpException("dstack attestation is not hex")
            snpRequire(b.size >= 2 && b[0].toInt() == 0) { "unsupported dstack attestation encoding" }
            snpRequire(b[1].toInt() == 3) { "dstack attestation is not sev-snp (platform ${b[1].toInt() and 0xff})" }
            val r = ScaleReader(b, 2)
            val report = r.bytes()
            val chain = List(r.count(8)) { r.bytes() }
            val mrConfig = r.string()
            repeat(r.count(4096)) { r.bytes(); r.bytes() }   // runtime events: nothing on SNP measures them, so nothing reads them
            val reportData = r.fixed(64)
            val vmConfig = r.string()
            snpRequire(r.atEnd) { "trailing bytes after the dstack attestation" }
            return SnpEvidence(report, chain, mrConfig, reportData, vmConfig, hex.removePrefix("0x").lowercase())
        }
    }

    private class ScaleReader(val b: ByteArray, var p: Int) {
        val atEnd: Boolean get() = p == b.size
        fun fixed(n: Int): ByteArray { snpRequire(n >= 0 && p + n <= b.size) { "truncated dstack attestation" }; return b.copyOfRange(p, p + n).also { p += n } }
        /** SCALE compact length: one, two or four bytes; the big-integer mode never describes something that fits here. */
        fun compact(): Int {
            val first = fixed(1)[0].toInt() and 0xff
            return when (first and 3) {
                0 -> first shr 2
                1 -> { val n = first or ((fixed(1)[0].toInt() and 0xff) shl 8); n shr 2 }
                2 -> { val t = fixed(3); val n = first.toLong() or ((t[0].toLong() and 0xff) shl 8) or ((t[1].toLong() and 0xff) shl 16) or ((t[2].toLong() and 0xff) shl 24); (n ushr 2).toInt() }
                else -> throw SnpException("oversized length in the dstack attestation")
            }
        }
        fun count(max: Int): Int = compact().also { snpRequire(it <= max) { "too many items in the dstack attestation" } }
        fun bytes(): ByteArray = fixed(compact())
        fun string(): String = bytes().let { raw -> raw.toString(Charsets.UTF_8).also { snpRequire(it.toByteArray(Charsets.UTF_8).contentEquals(raw)) { "dstack attestation text is not utf-8" } } }
    }
}

/**
 * ATTESTATION_REPORT v5 from an AMD Turin (Zen 5) host, with the policy near.ai's SDK applies (rs/src/snp/report.rs), every
 * check kept:
 *  - version 5, VMPL 0, ECDSA P-384 with SHA-384, an unmasked VCEK report (no VLEK: a cloud provider's key is not accepted);
 *  - Turin family/model/stepping, a chip id of 8 bytes and nothing after it, every reserved range zero;
 *  - guest policy: bit 17 set (required), MIGRATE_MA (18) and DEBUG (19) clear, nothing above bit 25;
 *  - platform info agrees with the policy (SMT, RAPL disabled, ciphertext hiding);
 *  - the current, reported, committed and launch TCB each at or above [MIN_TCB], component by component.
 */
class SnpReport private constructor(private val r: ByteArray, val reportedTcb: ByteArray) {
    /** The 64 bytes the guest asked the firmware to sign: the signing key, then the nonce. */
    val reportData: ByteArray get() = r.copyOfRange(0x50, 0x90)
    /** The launch digest: what the firmware measured into the guest before it ran. */
    val measurement: ByteArray get() = r.copyOfRange(0x90, 0xc0)
    /** 32 bytes the host supplied at launch and cannot change after: dstack puts the MrConfigV3 hash here. */
    val hostData: ByteArray get() = r.copyOfRange(0xc0, 0xe0)
    val chipId: ByteArray get() = r.copyOfRange(0x1a0, 0x1a8)
    /** The bytes the VCEK signs. */
    val signedBytes: ByteArray get() = r.copyOfRange(0, SIGNED_SIZE)
    /** R and S as AMD stores them: little-endian, each in the first 48 bytes of a 72-byte slot (the rest is reserved, checked zero). */
    val signatureR: ByteArray get() = r.copyOfRange(0x2a0, 0x2d0).reversedArray()
    val signatureS: ByteArray get() = r.copyOfRange(0x2e8, 0x318).reversedArray()

    /** AMD KDS's path for this chip's VCEK at the TCB the report was signed under. */
    val vcekPath: String
        get() {
            val (fmc, bl, tee, snp) = reportedTcb.take(4).map { it.toInt() and 0xff }
            snpRequire(listOf(fmc, bl, tee, snp).all { it <= 127 }) { "invalid KDS patch level" }
            return "/vcek/v1/Turin/${chipId.toHex()}?fmcSPL=$fmc&blSPL=$bl&teeSPL=$tee&snpSPL=$snp&ucodeSPL=${reportedTcb[7].toInt() and 0xff}"
        }

    companion object {
        const val REPORT_SIZE = 0x4a0
        /** [parse]'s refusal of a report from anything but Turin: the one refusal a caller names ([ModelCandidates.Why.UNKNOWN_CPU]). */
        const val UNKNOWN_CPU = "unsupported SNP CPU stepping"
        const val SIGNED_SIZE = 0x2a0
        private val TURIN_CPUID = byteArrayOf(0x1a, 0x02, 0x01)
        /**
         * The floor: FMC, bootloader, TEE, SNP, three reserved bytes, microcode. A lower component anywhere fails the report.
         *  - SNP 8: AMD-SB-3059 (CVE-2026-0462), whose mitigation for Turin is SEV firmware reporting TCB[SNP]=0x8.
         *  - microcode 118 (0x76): AMD-SB-3061 (CVE-2026-40671), whose mitigation for Turin Classic C1 is microcode 0x0B002176.
         *    Both read on www.amd.com 2026-12-17.
         *  - FMC 1, bootloader 3, TEE 3: no bulletin sets them; fleet level / SDK policy 2026-12-17 (what near.ai's inference SDK ships
         *    and the captured 1214 fleet reports).
         */
        val MIN_TCB = byteArrayOf(1, 3, 3, 8, 0, 0, 0, 118)
        private val RESERVED = listOf(0x4c until 0x50, 0x18b until 0x1a0, 0x1eb until 0x1ec, 0x1ef until 0x1f0, 0x208 until SIGNED_SIZE, 0x2d0 until 0x2e8, 0x318 until REPORT_SIZE)

        private fun u32(b: ByteArray, o: Int): Long = (0 until 4).fold(0L) { acc, i -> acc or ((b[o + i].toLong() and 0xff) shl (8 * i)) }
        private fun u64(b: ByteArray, o: Int): Long = (0 until 8).fold(0L) { acc, i -> acc or ((b[o + i].toLong() and 0xff) shl (8 * i)) }

        /** A Turin TCB_VERSION: its three reserved bytes are zero and each component meets the floor. */
        private fun tcb(b: ByteArray, o: Int): ByteArray {
            val t = b.copyOfRange(o, o + 8)
            snpRequire(t[4].toInt() == 0 && t[5].toInt() == 0 && t[6].toInt() == 0) { "invalid Turin TCB" }
            return t
        }
        private fun atLeast(t: ByteArray, floor: ByteArray) = listOf(0, 1, 2, 3, 7).all { (t[it].toInt() and 0xff) >= (floor[it].toInt() and 0xff) }

        fun parse(input: ByteArray): SnpReport {
            snpRequire(input.size == REPORT_SIZE) { "invalid SNP report length ${input.size}" }
            val r = input.copyOf()
            snpRequire(u32(r, 0) == 5L) { "expected SNP report v5, got v${u32(r, 0)}" }
            snpRequire(r.copyOfRange(0x188, 0x18b).contentEquals(TURIN_CPUID)) { UNKNOWN_CPU }
            snpRequire(u32(r, 0x30) == 0L) { "expected VMPL 0" }
            snpRequire(u32(r, 0x34) == 1L) { "invalid SNP signature algorithm" }
            // Only AUTHOR_KEY_EN may vary; the signing-key field must say VCEK, unmasked.
            snpRequire(u32(r, 0x48) <= 1L) { "expected an unmasked SNP VCEK report" }
            snpRequire(r.copyOfRange(0x1a0, 0x1a8).any { it.toInt() != 0 } && r.copyOfRange(0x1a8, 0x1e0).all { it.toInt() == 0 }) { "invalid Turin chip ID" }
            for (range in RESERVED) snpRequire(range.all { r[it].toInt() == 0 }) { "nonzero reserved SNP bytes" }
            val policy = u64(r, 8)
            val platform = u64(r, 0x40)
            // Bit 17 is required. A migration agent (18) or a debuggable guest (19) is refused; so is anything above bit 25.
            snpRequire(policy ushr 26 == 0L && policy and (0b111L shl 17) == 1L shl 17) { "invalid SNP guest policy" }
            snpRequire((policy and (1L shl 16) != 0L || platform and 1L == 0L) &&
                (policy and (1L shl 23) == 0L || platform and (1L shl 3) != 0L) &&
                (policy and (1L shl 24) == 0L || platform and (1L shl 4) != 0L)) { "SNP platform policy mismatch" }
            val current = tcb(r, 0x38); val reported = tcb(r, 0x180); val committed = tcb(r, 0x1e0); val launch = tcb(r, 0x1f0)
            snpRequire(listOf(current, reported, committed, launch).all { atLeast(it, MIN_TCB) }) { "SNP firmware below minimum TCB" }
            return SnpReport(r, reported)
        }
    }
}

/**
 * What an SNP guest's launch commits to, read from the report's MEASUREMENT and HOST_DATA (dstack-mr `verify_sev_launch`,
 * every step kept). Unauthenticated until the report's signature is checked: see the note at the top of this file.
 *
 * What the SNP MEASUREMENT covers, against the TDX registers teemoon reads on an Intel guest:
 *  - the firmware (OVMF): TDX's MRTD. Here it is `ovmf_hash`, the launch digest after the firmware's pages.
 *  - the kernel, the initrd and the kernel command line: TDX's RTMR1 and RTMR2. Here they are the three SHA-256 hashes in
 *    the SEV hash-table page, which the firmware checks before it boots them. The command line carries
 *    `dstack.rootfs_hash`, so the root filesystem is covered through it, as on TDX.
 *  - the vCPU count, the vCPU model and the SEV features: one VMSA page per vCPU. TDX has no equal (its attributes are in the
 *    quote body instead).
 *  - NOT covered: memory size, the ACPI tables and the device layout (TDX's RTMR0), the GPU count.
 *  - NOT there at all: a runtime event log. TDX's RTMR3 carries app-id, compose-hash, instance-id, key-provider, mr-kms and
 *    os-image-hash as replayable events. SNP has no register a guest can extend, so dstack moves app id, compose hash,
 *    instance id and the key provider's KIND into the MrConfigV3 document HOST_DATA commits to, and the OS image into
 *    MEASUREMENT. The key service's identity (`key-provider` id, `mr-kms`) is measured nowhere on SNP.
 */
class SnpLaunch(
    /** sha256 of the app compose the guest was launched with (HOST_DATA → MrConfigV3). */
    val composeHash: String,
    /** The app the key service derives this guest's keys for; null when the document names none. */
    val appId: String?,
    /** This guest; null when the document names none. */
    val instanceId: String?,
    /** `sha256(sha256sum.txt)` of the OS image whose `measurement.snp.cbor` recomputes to the report's MEASUREMENT. */
    val osImageHash: String,
    /**
     * The key service the guest is pinned to (its CA public key), when the launch document names one. The dstack guest enforces the pin
     * only when it is there (dstack-util config_id_verifier.rs): with none, the host chooses the key service and nothing signed says which.
     */
    val keyProviderId: String? = null,
) {
    companion object {
        private const val MR_CONFIG_DOMAIN = "dstack-mr-config-v3:"
        private const val SNP_MEASUREMENT_FILE = "measurement.snp.cbor"
        const val MAX_VCPUS = 512L
        const val MAX_OVMF_SECTIONS = 64
        const val MAX_OVMF_METADATA_PAGES = 0x10000L
        private const val VMSA_GPA = 0x0000_FFFF_FFFF_F000L
        /** SNPActive (bit 0) and SecureTSC (bit 9): the only SEV_FEATURES dstack launches with. DebugSwap (bit 5) among the refused. */
        private const val ALLOWED_GUEST_FEATURES = 0x201L
        private val MR_CONFIG_KEYS = setOf("version", "app_id", "compose_hash", "gpu_policy_hash", "key_provider", "key_provider_id", "instance_id", "init_script_hashes", "app_epoch")
        private val MEASUREMENT_DOC_KEYS = setOf("checksum_file", "measurement", "vcpus", "vcpu_type", "guest_features")

        private fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").also { d -> parts.forEach(d::update) }.digest()
        private fun sha384(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-384").digest(b)
        private fun JsonObject.text(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonObject.number(k: String): Long? = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        private fun hexOf(name: String, value: String?, bytes: Int): String {
            val v = value ?: throw SnpException("$name is missing")
            snpRequire(v.hexToBytesOrNull()?.size == bytes) { "$name must be $bytes bytes of hex" }
            return v.lowercase()
        }
        private fun parseObject(name: String, text: String): JsonObject =
            runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: throw SnpException("$name is not a json object")

        /** HOST_DATA for an MrConfigV3 document: sha256("dstack-mr-config-v3:" ‖ 0x00 ‖ document), over the document's own bytes. */
        fun hostDataFor(mrConfig: String): ByteArray = sha256(MR_CONFIG_DOMAIN.toByteArray(), byteArrayOf(0), mrConfig.toByteArray(Charsets.UTF_8))

        /**
         * The launch [evidence]'s report commits to, or an [SnpException] naming the first step that doesn't hold:
         *  1. dstack's own report_data is the report's;
         *  2. HOST_DATA is the hash of the MrConfigV3 document, a version-3 document whose key provider is the KMS;
         *  3. the document's compose hash is sha256 of [appCompose], the compose the entry serves;
         *  4. `vm_config` carries the same document, an OS image hash that is sha256 of its `sha256sum.txt`, and a
         *     `measurement.snp.cbor` that file lists;
         *  5. the launch digest recomputed from that material and the declared vCPUs is the report's MEASUREMENT.
         */
        fun verify(evidence: SnpEvidence, appCompose: String): SnpLaunch {
            val report = evidence.report
            snpRequire(evidence.stackReportData.contentEquals(report.reportData)) { "dstack's report_data is not the SNP report's" }
            snpRequire(hostDataFor(evidence.mrConfig).contentEquals(report.hostData)) { "SNP HOST_DATA mismatch" }
            val mr = parseObject("mr_config", evidence.mrConfig)
            snpRequire(MR_CONFIG_KEYS.containsAll(mr.keys)) { "mr_config carries a field teemoon doesn't know: ${(mr.keys - MR_CONFIG_KEYS).first()}" }
            snpRequire(mr.number("version") == 3L) { "invalid SNP HOST_DATA document version" }
            snpRequire(mr.text("key_provider") == "kms") { "expected dstack KMS key provider" }
            val composeHash = hexOf("mr_config.compose_hash", mr.text("compose_hash"), 32)
            snpRequire(composeHash == sha256(appCompose.toByteArray(Charsets.UTF_8)).toHex()) { "compose does not match SNP HOST_DATA" }
            val appId = mr["app_id"]?.let { hexOf("mr_config.app_id", mr.text("app_id"), 20) }
            val instanceId = mr["instance_id"]?.let { hexOf("mr_config.instance_id", mr.text("instance_id"), 20) }
            val keyProviderId = mr["key_provider_id"]?.let { v -> mr.text("key_provider_id")?.takeIf { it.isNotEmpty() && it.hexToBytesOrNull() != null }?.lowercase() ?: throw SnpException("mr_config.key_provider_id must be hex") }

            val vm = parseObject("vm_config", evidence.vmConfig)
            snpRequire(vm.text("mr_config") == evidence.mrConfig) { "vm_config's mr_config is not the one HOST_DATA commits to" }
            val osImageHash = hexOf("vm_config.os_image_hash", vm.text("os_image_hash"), 32)
            val doc = parseObject("sev_snp_measurement", vm.text("sev_snp_measurement") ?: throw SnpException("sev_snp_measurement is required for amd sev-snp"))
            snpRequire(doc.keys == MEASUREMENT_DOC_KEYS) { "sev_snp_measurement has unexpected fields" }
            fun b64(k: String) = runCatching { Base64.getDecoder().decode(doc.text(k)) }.getOrNull() ?: throw SnpException("sev_snp_measurement.$k is not base64")
            val checksumFile = b64("checksum_file"); val cbor = b64("measurement")
            snpRequire(sha256(checksumFile).toHex() == osImageHash) { "os_image_hash is not sha256(sha256sum.txt)" }
            snpRequire(checksumEntry(checksumFile, SNP_MEASUREMENT_FILE).contentEquals(sha256(cbor))) { "$SNP_MEASUREMENT_FILE is not the one sha256sum.txt lists" }
            val expected = launchDigest(MeasurementInput.from(cbor, doc))
            snpRequire(expected.contentEquals(report.measurement)) { "amd sev-snp measurement mismatch" }
            return SnpLaunch(composeHash, appId, instanceId, osImageHash, keyProviderId)
        }

        /** `sha256sum.txt` as dstack writes it and nothing else: `<lowercase sha256>  <name>\n` per file, each name once. */
        internal fun checksumEntry(file: ByteArray, name: String): ByteArray {
            val text = file.toString(Charsets.UTF_8)
            snpRequire(text.toByteArray(Charsets.UTF_8).contentEquals(file) && text.endsWith("\n")) { "sha256sum.txt is not newline-terminated text" }
            val entries = HashMap<String, ByteArray>()
            for (line in text.removeSuffix("\n").split("\n")) {
                val parts = line.split("  ", limit = 2)
                val hash = parts[0]; val file1 = parts.getOrNull(1) ?: throw SnpException("sha256sum.txt has a malformed line")
                val nameOk = file1.isNotEmpty() && file1[0].let { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } &&
                    file1.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '_' || it == '-' } && file1 != "sha256sum.txt"
                snpRequire(hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' } && nameOk) { "sha256sum.txt has a malformed line" }
                snpRequire(entries.put(file1, hash.hexToBytes()) == null) { "sha256sum.txt repeats $file1" }
            }
            return entries[name] ?: throw SnpException("sha256sum.txt is missing $name")
        }

        internal class Section(val gpa: Long, val size: Long, val type: Int)

        internal class MeasurementInput(val cmdline: String, val ovmfHash: ByteArray, val kernelHash: ByteArray, val initrdHash: ByteArray,
                                        val hashesTableGpa: Long, val resetEip: Long, val sections: List<Section>, val vcpus: Long, val vcpuSig: Long, val guestFeatures: Long) {
            companion object {
                /** `measurement.snp.cbor` (version 3) with the VMM's per-launch values, bounded as dstack bounds them. */
                fun from(cbor: ByteArray, doc: JsonObject): MeasurementInput {
                    val m = Cbor.document(cbor) as? Map<*, *> ?: throw SnpException("$SNP_MEASUREMENT_FILE is not a map")
                    snpRequire(m["version"] == 3L) { "unsupported $SNP_MEASUREMENT_FILE version" }
                    fun bytes(k: String, n: Int) = (m[k] as? ByteArray)?.takeIf { it.size == n } ?: throw SnpException("$SNP_MEASUREMENT_FILE $k must be $n bytes")
                    fun num(v: Any?, k: String) = v as? Long ?: throw SnpException("$SNP_MEASUREMENT_FILE $k is not a number")
                    val cmdline = (m["cmdline"] as? String ?: throw SnpException("$SNP_MEASUREMENT_FILE has no cmdline")).trim()
                    // the measured command line commits the root filesystem exactly once
                    val rootfs = cmdline.split(Regex("[ \\t\\n\\x0B\\f\\r]+")).filter { it.startsWith("dstack.rootfs_hash=") }
                    snpRequire(rootfs.size == 1 && rootfs[0].removePrefix("dstack.rootfs_hash=").hexToBytesOrNull()?.size == 32) { "the measured cmdline must carry one dstack.rootfs_hash" }
                    val sections = (m["ovmf_sections"] as? List<*> ?: throw SnpException("$SNP_MEASUREMENT_FILE has no ovmf_sections")).map { s ->
                        val e = s as? Map<*, *> ?: throw SnpException("an ovmf section is not a map")
                        Section(num(e["gpa"], "gpa"), num(e["size"], "size"), num(e["type"], "type").toInt())
                    }
                    snpRequire(sections.isNotEmpty() && sections.size <= MAX_OVMF_SECTIONS) { "ovmf section count out of range" }
                    var pages = 0L
                    for (s in sections) {
                        snpRequire(s.size > 0 && s.gpa >= 0 && s.type in setOf(1, 2, 3, 4, 0x10)) { "invalid ovmf section" }
                        pages += (s.size + 4095) / 4096
                        snpRequire(pages <= MAX_OVMF_METADATA_PAGES) { "too many ovmf metadata pages" }
                    }
                    snpRequire(sections.any { it.type == 0x10 }) { "ovmf metadata does not include a snp_kernel_hashes section" }
                    val hashesGpa = num(m["hashes_table_gpa"], "hashes_table_gpa"); val resetEip = num(m["reset_eip"], "reset_eip")
                    snpRequire(hashesGpa != 0L && resetEip in 1L..0xffff_ffffL) { "invalid sev footer values" }
                    val vcpus = doc.number("vcpus") ?: throw SnpException("vcpus is required")
                    snpRequire(vcpus in 1..MAX_VCPUS) { "vcpus out of range" }
                    val features = doc.number("guest_features") ?: throw SnpException("guest_features is required")
                    snpRequire(features and 1L != 0L && features and ALLOWED_GUEST_FEATURES.inv() == 0L) { "unsupported SEV_FEATURES ${features.toString(16)}" }
                    return MeasurementInput(cmdline, bytes("ovmf_hash", 48), bytes("kernel_hash", 32), bytes("initrd_hash", 32), hashesGpa, resetEip, sections, vcpus,
                        vcpuSig(doc.text("vcpu_type") ?: throw SnpException("vcpu_type is required")), features)
                }

                /** CPUID family/model/stepping as QEMU's model presents it in the VMSA's RDX. */
                private fun vcpuSig(type: String): Long {
                    fun sig(family: Int, model: Int, stepping: Int): Long {
                        val (low, high) = if (family > 0xf) 0xf to ((family - 0xf) and 0xff) else family to 0
                        return ((high shl 20) or (((model shr 4) and 0xf) shl 16) or (low shl 8) or ((model and 0xf) shl 4) or (stepping and 0xf)).toLong()
                    }
                    return when (type.trim().lowercase()) {
                        "epyc", "epyc-v1", "epyc-v2", "epyc-ibpb", "epyc-v3", "epyc-v4" -> sig(23, 1, 2)
                        "epyc-rome", "epyc-rome-v1", "epyc-rome-v2", "epyc-rome-v3" -> sig(23, 49, 0)
                        "epyc-milan", "epyc-milan-v1", "epyc-milan-v2" -> sig(25, 1, 1)
                        "epyc-genoa", "epyc-genoa-v1" -> sig(25, 17, 0)
                        else -> throw SnpException("unknown vcpu_type $type")
                    }
                }
            }
        }

        private fun le(buf: ByteArray, off: Int, bytes: Int, value: Long) { for (i in 0 until bytes) buf[off + i] = (value ushr (8 * i)).toByte() }

        /** SNP ABI §8.17.2 PAGE_INFO: the running digest, the page's digest, the length, the page type, the GPA. */
        private fun extend(ld: ByteArray, pageType: Int, gpa: Long, contents: ByteArray): ByteArray {
            val buf = ByteArray(0x70)
            ld.copyInto(buf, 0); contents.copyInto(buf, 48)
            le(buf, 96, 2, 0x70); buf[98] = pageType.toByte(); le(buf, 104, 8, gpa)
            return sha384(buf)
        }

        private fun segment(p: ByteArray, off: Int, selector: Long, attrib: Long, base: Long) { le(p, off, 2, selector); le(p, off + 2, 2, attrib); le(p, off + 4, 4, 0xffff); le(p, off + 8, 8, base) }

        /** The initial VMSA QEMU builds for an SNP vCPU that starts at [eip]. */
        private fun vmsaPage(eip: Long, vcpuSig: Long, features: Long): ByteArray {
            val p = ByteArray(4096)
            segment(p, 0x000, 0, 0x93, 0); segment(p, 0x010, 0xf000, 0x9b, eip and 0xffff_0000L)
            for (off in listOf(0x020, 0x030, 0x040, 0x050)) segment(p, off, 0, 0x93, 0)
            segment(p, 0x060, 0, 0, 0); segment(p, 0x070, 0, 0x82, 0); segment(p, 0x080, 0, 0, 0); segment(p, 0x090, 0, 0x8b, 0)
            le(p, 0x0d0, 8, 0x1000); le(p, 0x148, 8, 0x40); le(p, 0x158, 8, 0x10); le(p, 0x160, 8, 0x400); le(p, 0x168, 8, 0xffff_0ff0L)
            le(p, 0x170, 8, 0x2); le(p, 0x178, 8, eip and 0xffffL); le(p, 0x268, 8, 0x0007_0406_0007_0406L); le(p, 0x310, 8, vcpuSig)
            le(p, 0x3b0, 8, features); le(p, 0x3e8, 8, 0x1); le(p, 0x408, 4, 0x1f80); le(p, 0x410, 2, 0x037f)
            return p
        }

        private val GUID_TABLE = "06d63894224fc94cb479a793d411fd21".hexToBytes()
        private val GUID_KERNEL = "3794e74dd2ab7f42b835d5b172d2045b".hexToBytes()
        private val GUID_INITRD = "31f7ba442f3ad74b9af141e29169781d".hexToBytes()
        private val GUID_CMDLINE = "d82dd09720bd944caa78e7714d36ab2a".hexToBytes()

        /** The page QEMU fills with the kernel, initrd and command-line hashes (`kernel-hashes=on`); OVMF refuses to boot anything else. */
        private fun hashesPage(input: MeasurementInput): ByteArray {
            fun entry(guid: ByteArray, hash: ByteArray) = guid + byteArrayOf(50, 0) + hash
            val table = GUID_TABLE + byteArrayOf(168.toByte(), 0) + entry(GUID_CMDLINE, sha256(input.cmdline.toByteArray(Charsets.UTF_8), byteArrayOf(0))) +
                entry(GUID_INITRD, input.initrdHash) + entry(GUID_KERNEL, input.kernelHash)
            val offset = (input.hashesTableGpa and 0xfff).toInt()
            snpRequire(offset + 176 <= 4096) { "sev hash table overflows its page" }
            return ByteArray(4096).also { table.copyInto(it, offset) }
        }

        /** The launch digest the firmware reaches for these inputs (dstack-mr `compute_expected_measurement`; sev-snp-measure's algorithm). */
        internal fun launchDigest(input: MeasurementInput): ByteArray {
            val zero = ByteArray(48)
            var ld = input.ovmfHash
            for (s in input.sections) when (s.type) {
                1, 4 -> { var off = 0L; while (off < s.size) { ld = extend(ld, 0x03, s.gpa + off, zero); off += 4096 } }
                2 -> ld = extend(ld, 0x05, s.gpa, zero)
                3 -> ld = extend(ld, 0x06, s.gpa, zero)
                else -> ld = extend(ld, 0x01, s.gpa, sha384(hashesPage(input)))
            }
            val bsp = sha384(vmsaPage(0xffff_fff0L, input.vcpuSig, input.guestFeatures))
            val ap = sha384(vmsaPage(input.resetEip, input.vcpuSig, input.guestFeatures))
            for (i in 0 until input.vcpus) ld = extend(ld, 0x02, VMSA_GPA, if (i == 0L) bsp else ap)
            return ld
        }
    }

    /** One definite-length CBOR document of unsigned integers, byte strings, text, arrays and text-keyed maps; anything else is refused. */
    internal object Cbor {
        fun document(b: ByteArray): Any {
            val pos = intArrayOf(0)
            val v = item(b, pos, 0)
            snpRequire(pos[0] == b.size) { "trailing bytes after the CBOR document" }
            return v
        }

        private fun item(b: ByteArray, pos: IntArray, depth: Int): Any {
            snpRequire(depth < 8) { "CBOR nested too deep" }
            fun take(n: Int): Int { snpRequire(n >= 0 && pos[0] + n <= b.size) { "truncated CBOR" }; return pos[0].also { pos[0] += n } }
            val head = b[take(1)].toInt() and 0xff
            val info = head and 31
            val n: Long = when {
                info < 24 -> info.toLong()
                info in 24..27 -> { val len = 1 shl (info - 24); val at = take(len); (0 until len).fold(0L) { acc, i -> (acc shl 8) or (b[at + i].toLong() and 0xff) } }
                else -> throw SnpException("unsupported CBOR length")
            }
            snpRequire(n >= 0) { "CBOR integer too large" }
            return when (head shr 5) {
                0 -> n
                2 -> { snpRequire(n <= b.size) { "truncated CBOR" }; val at = take(n.toInt()); b.copyOfRange(at, at + n.toInt()) }
                3 -> { snpRequire(n <= b.size) { "truncated CBOR" }; val at = take(n.toInt()); String(b, at, n.toInt(), Charsets.UTF_8) }
                4 -> { snpRequire(n <= 4096) { "CBOR array too long" }; List(n.toInt()) { item(b, pos, depth + 1) } }
                5 -> {
                    snpRequire(n <= 64) { "CBOR map too large" }
                    val map = LinkedHashMap<String, Any>()
                    repeat(n.toInt()) {
                        val k = item(b, pos, depth + 1) as? String ?: throw SnpException("CBOR map key is not text")
                        snpRequire(map.put(k, item(b, pos, depth + 1)) == null) { "CBOR map repeats $k" }
                    }
                    map
                }
                else -> throw SnpException("unsupported CBOR type")
            }
        }
    }
}
