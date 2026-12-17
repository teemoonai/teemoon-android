// ports: teemoon/Confidential/PublicAttestationCache.swift (iOS v1.2.1; backlog #52 part 2: Intel collateral and NVIDIA's key set on disk)
//
// Intel PCS collateral and NVIDIA's NRAS key set, kept across launches so a cold launch skips those fetches.
// Public, signed data only: never put a quote, nonce, key, IP or anything per-user in these files.
// CollateralDiskCacheTest and NrasKeysDiskCacheTest pin the rules.
//
// Android: the files live in noBackupFilesDir (iOS: Application Support, excluded from backup) and are written tmp + rename,
// as LiveCatalogStore writes (iOS: ProtectedFile, `.atomic`). The monotonic clock is SystemClock.elapsedRealtime(), which
// counts deep sleep; the boot is Settings.Global.BOOT_COUNT, else /proc/sys/kernel/random/boot_id (iOS: kern.bootsessionuuid,
// else kern.boottime).
package ai.teemoon.confidential

import android.content.ContentResolver
import android.os.SystemClock
import android.provider.Settings
import ai.teemoon.providers.Provider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Base64

/**
 * Wall clock, a monotonic clock that counts sleep, and which boot they belong to. Effective time is the stricter of
 * wall and monotonic, so setting the clock back never extends a stored item's use.
 */
class AttestationClock(val read: () -> Reading) {
    @Serializable
    data class Reading(
        // Declared in key order: the file is sorted-key JSON, as iOS writes it.
        /** null when the boot can't be named: then no elapsed time is carried across readings. */
        val boot: String? = null,
        val mono: Double,
        val wall: Double,
    )

    companion object {
        /** The process's clock without a Context: the boot from procfs only. Production wires [android]. */
        val system: AttestationClock by lazy { android(null) }

        /** Wall, elapsedRealtime (counts deep sleep), and the boot named once per process. */
        fun android(resolver: ContentResolver?): AttestationClock {
            val boot by lazy { bootId(resolver) }
            return AttestationClock { Reading(boot = boot, mono = SystemClock.elapsedRealtime() / 1000.0, wall = System.currentTimeMillis() / 1000.0) }
        }

        fun fixed(wall: Double, mono: Double = 1_000.0, boot: String? = "boot-1") = AttestationClock { Reading(boot = boot, mono = mono, wall = wall) }

        /** Settings.Global.BOOT_COUNT, else the kernel's boot_id; null when neither can be read (then nothing carries across readings). */
        fun bootId(resolver: ContentResolver?): String? {
            resolver?.let { r -> runCatching { Settings.Global.getInt(r, Settings.Global.BOOT_COUNT, -1) }.getOrNull()?.takeIf { it >= 0 }?.let { return "boot-count-$it" } }
            return runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { "boot-id-$it" }
        }

        fun sameBoot(stamp: Reading, now: Reading): Boolean = stamp.boot != null && stamp.boot == now.boot && now.mono >= stamp.mono

        /**
         * The latest time [now] can honestly be, given that [stamp] was read earlier. After a reboot only the stamp's
         * wall time is a floor.
         */
        fun effective(now: Reading, since: Reading): Double =
            if (sameBoot(since, now)) maxOf(now.wall, since.wall + (now.mono - since.mono)) else maxOf(now.wall, since.wall)
    }
}

/** The window dcap-qvl holds collateral to, read from the signed bytes on every load: never from a stored date. */
class CollateralWindow private constructor(
    /** Latest issueDate / thisUpdate across the four items. */
    val notBefore: Double,
    /** Earliest nextUpdate across the four items. */
    val notAfter: Double,
) {
    data class Dates(val issued: Double, val next: Double)

    override fun equals(other: Any?) = other is CollateralWindow && other.notBefore == notBefore && other.notAfter == notAfter
    override fun hashCode() = 31 * notBefore.hashCode() + notAfter.hashCode()
    override fun toString() = "CollateralWindow($notBefore..$notAfter)"

    companion object {
        /** null when any item's dates can't be read: such collateral is never kept or served from disk. */
        fun of(fields: Map<String, String>): CollateralWindow? {
            val tcb = fields["tcb_info"]?.let(::jsonDates) ?: return null
            val qe = fields["qe_identity"]?.let(::jsonDates) ?: return null
            val pck = fields["pck_crl"]?.hexToBytesOrNull()?.let(::crlDates) ?: return null
            val root = fields["root_ca_crl"]?.hexToBytesOrNull()?.let(::crlDates) ?: return null
            val all = listOf(tcb, qe, pck, root)
            val notBefore = all.maxOf { it.issued }
            val notAfter = all.minOf { it.next }
            if (notBefore >= notAfter) return null
            return CollateralWindow(notBefore, notAfter)
        }

        /** `issueDate` / `nextUpdate` of a TCB info or QE identity body. */
        fun jsonDates(raw: String): Dates? {
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
            val issued = (obj["issueDate"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::iso8601) ?: return null
            val next = (obj["nextUpdate"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::iso8601) ?: return null
            return Dates(issued, next)
        }

        /** RFC 3339 internet date-time, with or without fractional seconds (iOS: `.withInternetDateTime`, then with fractions). */
        private val internetDateTime = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})""")

        fun iso8601(s: String): Double? {
            if (!internetDateTime.matches(s)) return null
            val instant = runCatching { OffsetDateTime.parse(s).toInstant() }.getOrNull() ?: return null
            return instant.epochSecond + instant.nano / 1_000_000_000.0
        }

        /**
         * thisUpdate / nextUpdate of a DER CRL: CertificateList { TBSCertList { version?, signature, issuer, thisUpdate,
         * nextUpdate, … } … }. A CRL with no nextUpdate is never kept.
         */
        fun crlDates(der: ByteArray): Dates? {
            val list = tlv(der, 0, der.size)?.takeIf { it.tag == 0x30 } ?: return null
            val tbs = tlv(der, list.start, list.end)?.takeIf { it.tag == 0x30 } ?: return null
            var item = tlv(der, tbs.start, tbs.end) ?: return null
            if (item.tag == 0x02) item = tlv(der, item.end, tbs.end) ?: return null
            if (item.tag != 0x30) return null
            val issuer = tlv(der, item.end, tbs.end)?.takeIf { it.tag == 0x30 } ?: return null
            val thisUpdate = tlv(der, issuer.end, tbs.end) ?: return null
            val issued = derTime(der, thisUpdate) ?: return null
            val nextItem = tlv(der, thisUpdate.end, tbs.end) ?: return null
            val next = derTime(der, nextItem) ?: return null
            return Dates(issued, next)
        }

        private class Tlv(val tag: Int, val start: Int, val end: Int)

        private fun tlv(b: ByteArray, i: Int, end: Int): Tlv? {
            if (i + 1 >= end) return null
            val first = b[i + 1].toInt() and 0xff
            var start = i + 2
            var length = 0
            if (first and 0x80 == 0) {
                length = first
            } else {
                val count = first and 0x7f
                if (count == 0 || count > 4 || start + count > end) return null
                for (j in 0 until count) length = (length shl 8) or (b[start + j].toInt() and 0xff)
                start += count
            }
            if (length < 0 || start + length > end) return null
            return Tlv(b[i].toInt() and 0xff, start, start + length)
        }

        /** UTCTime (YYMMDDHHMMSSZ, RFC 5280: YY < 50 is 20YY) or GeneralizedTime (YYYYMMDDHHMMSSZ). Nothing else. */
        private fun derTime(b: ByteArray, t: Tlv): Double? {
            val s = String(b, t.start, t.end - t.start, Charsets.US_ASCII)
            if (!s.endsWith("Z")) return null
            val digits = s.dropLast(1)
            if (!digits.all { it in '0'..'9' }) return null
            fun n(from: Int, to: Int) = digits.substring(from, to).toInt()
            val (year, rest) = when {
                t.tag == 0x17 && digits.length == 12 -> (if (n(0, 2) < 50) 2000 + n(0, 2) else 1900 + n(0, 2)) to 2
                t.tag == 0x18 && digits.length == 14 -> n(0, 4) to 4
                else -> return null
            }
            return runCatching {
                OffsetDateTime.of(year, n(rest, rest + 2), n(rest + 2, rest + 4), n(rest + 4, rest + 6), n(rest + 6, rest + 8), n(rest + 8, rest + 10), 0, ZoneOffset.UTC)
                    .toEpochSecond().toDouble()
            }.getOrNull()
        }
    }
}

/** A file written whole or not at all: tmp + rename, as LiveCatalogStore writes (iOS ProtectedFile, `.atomic`). */
class AtomicFile(val file: File) {
    fun read(): ByteArray? = runCatching { file.takeIf { it.isFile }?.readBytes() }.getOrNull()

    /** Throws when the bytes can't be put down whole. */
    fun write(data: ByteArray) {
        val dir = file.parentFile
        dir?.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); throw java.io.IOException("could not replace ${file.name}") }
        }
    }

    fun remove() { file.delete(); File(file.parentFile, file.name + ".tmp").delete() }
}

private val cacheJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

private fun sha256Hex(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).toHex()

/**
 * Intel's per-FMSPC collateral on disk. A hit is only a skipped fetch: dcap-qvl still checks every signature and
 * chain on every use, and gets the same bytes a fetch would have given. Never serve an entry past its window.
 */
class CollateralDiskCache(val file: AtomicFile, val clock: AttestationClock = AttestationClock.system) {
    // Declared in key order: sorted-key JSON, as iOS writes it. `version` has no default, so a file without one is not ours.
    @Serializable
    data class Stored(
        val entries: List<Entry>,
        /** The latest clock reading any write saw: effective time never goes below it. */
        val highWater: AttestationClock.Reading,
        val version: Int,
    )

    @Serializable
    data class Entry(
        /** SHA-256 of key and fields: a torn or bit-rotted entry is skipped, so it is fetched, not failed. */
        val digest: String,
        val fetchedAt: Double,
        val fields: Map<String, String>,
        val key: String,
    )

    /** An entry read from disk, and the time it was read at: in memory it runs out on the same clocks. */
    class Kept(
        val fields: Map<String, String>,
        val notAfter: Double,
        val readAt: AttestationClock.Reading,
        /** The effective time at [readAt] (wall, monotonic, the file's floor and the items' issue dates). */
        val effective: Double,
    ) {
        fun expired(now: AttestationClock.Reading): Boolean =
            !AttestationClock.sameBoot(readAt, now) || now.wall >= notAfter || effective + (now.mono - readAt.mono) >= notAfter
    }

    /** The fields for [key], or null (fetch, exactly as with no cache). */
    fun fields(key: String): Kept? = synchronized(LOCK) {
        val now = clock.read()
        var stored = load() ?: return null
        val base = AttestationClock.effective(now, stored.highWater)
        // The floor follows every launch, so a reboot plus a clock set back can't reach behind the last one.
        if (!AttestationClock.sameBoot(stored.highWater, now) || base > stored.highWater.wall + 3600) {
            stored = stored.copy(highWater = AttestationClock.Reading(boot = now.boot, mono = now.mono, wall = base))
            write(stored)
        }
        val entry = stored.entries.lastOrNull { it.key == key } ?: return null
        if (entry.fields.keys != FIELD_NAMES || entry.digest != digest(key, entry.fields)) return null
        val window = CollateralWindow.of(entry.fields) ?: return null
        val effective = maxOf(base, entry.fetchedAt, window.notBefore)
        if (effective >= window.notAfter) return null
        Kept(entry.fields, window.notAfter, now, effective)
    }

    /** Keeps a successful fetch. Never call it for a failed or partial fetch. */
    fun store(fields: Map<String, String>, key: String) {
        if (fields.keys != FIELD_NAMES) return
        val window = CollateralWindow.of(fields) ?: return
        synchronized(LOCK) {
            val now = clock.read()
            val loaded = load() ?: Stored(entries = emptyList(), highWater = now, version = 1)
            val effective = AttestationClock.effective(now, loaded.highWater)
            if (maxOf(effective, window.notBefore) >= window.notAfter) return
            val entries = (loaded.entries.filterNot { it.key == key } + Entry(digest(key, fields), effective, fields.toSortedMap(), key))
                .sortedBy { it.fetchedAt }.takeLast(MAX_ENTRIES)
            write(Stored(entries, AttestationClock.Reading(boot = now.boot, mono = now.mono, wall = effective), version = 1))
        }
    }

    /** dcap-qvl rejected collateral for [key]: the disk copy goes with the memory one. */
    fun remove(key: String): Unit = synchronized(LOCK) {
        val stored = load() ?: run { file.remove(); return }
        val entries = stored.entries.filterNot { it.key == key }
        if (entries.isEmpty()) file.remove() else write(stored.copy(entries = entries))
    }

    fun clear(): Unit = synchronized(LOCK) { file.remove() }

    /** Oldest first out until it fits the byte cap; a write that fails leaves no file rather than a stale one. */
    private fun write(stored: Stored) {
        var entries = stored.entries
        while (entries.isNotEmpty()) {
            val data = runCatching { cacheJson.encodeToString(Stored.serializer(), stored.copy(entries = entries)).toByteArray() }.getOrNull() ?: break
            if (data.size <= MAX_BYTES) {
                if (runCatching { file.write(data) }.isFailure) file.remove()
                return
            }
            entries = entries.drop(1)
        }
        file.remove()
    }

    private fun load(): Stored? {
        val data = file.read()?.takeIf { it.size <= MAX_BYTES } ?: return null
        return runCatching { cacheJson.decodeFromString(Stored.serializer(), String(data, Charsets.UTF_8)) }.getOrNull()?.takeIf { it.version == 1 }
    }

    companion object {
        const val FILE_NAME = "intel-pcs-collateral.json"
        const val MAX_ENTRIES = 32
        const val MAX_BYTES = 4 shl 20
        val FIELD_NAMES: Set<String> = setOf(
            "pck_crl_issuer_chain", "root_ca_crl", "pck_crl", "tcb_info_issuer_chain", "tcb_info", "tcb_info_signature",
            "qe_identity_issuer_chain", "qe_identity", "qe_identity_signature",
        )

        /** One lock for every copy: reads and writes are read-modify-write of one file. */
        private val LOCK = Any()

        fun digest(key: String, fields: Map<String, String>): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(key.toByteArray(Charsets.UTF_8))
            for (name in fields.keys.sorted()) {
                md.update(0.toByte())
                md.update(name.toByteArray(Charsets.UTF_8))
                md.update(0.toByte())
                md.update(fields.getValue(name).toByteArray(Charsets.UTF_8))
            }
            return md.digest().toHex()
        }
    }
}

/**
 * NVIDIA's NRAS key set on disk, for the same hour the in-memory copy is kept, and only within the boot it was
 * fetched in. A key in it still has to verify the NRAS token's signature on every use ([NrasService.checkToken]).
 */
class NrasKeysDiskCache(val file: AtomicFile, val clock: AttestationClock = AttestationClock.system) {
    // Key order; `jwks` is base64, as Swift's JSONEncoder writes Data.
    @Serializable
    data class Stored(
        val digest: String,
        val fetched: AttestationClock.Reading,
        val jwks: String,
        val version: Int,
    )

    class Keys(val data: ByteArray, val fetched: AttestationClock.Reading)

    /** The key set and when it was fetched, or null (fetch, exactly as with no cache). */
    fun keys(): Keys? {
        val now = clock.read()
        val raw = file.read()?.takeIf { it.size <= MAX_BYTES } ?: return null
        val stored = runCatching { cacheJson.decodeFromString(Stored.serializer(), String(raw, Charsets.UTF_8)) }.getOrNull()?.takeIf { it.version == 1 } ?: return null
        val jwks = runCatching { Base64.getDecoder().decode(stored.jwks) }.getOrNull() ?: return null
        if (stored.digest != sha256Hex(jwks) || !usable(stored.fetched, now)) return null
        val obj = runCatching { Json.parseToJsonElement(String(jwks, Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: return null
        if ((obj["keys"] as? JsonArray)?.all { it is JsonObject } != true) return null
        return Keys(jwks, stored.fetched)
    }

    fun store(jwks: ByteArray, fetched: AttestationClock.Reading) {
        if (jwks.size > MAX_BYTES) return
        val data = runCatching {
            cacheJson.encodeToString(Stored.serializer(), Stored(sha256Hex(jwks), fetched, Base64.getEncoder().encodeToString(jwks), version = 1)).toByteArray()
        }.getOrNull() ?: return
        if (runCatching { file.write(data) }.isFailure) file.remove()
    }

    fun clear() = file.remove()

    companion object {
        const val FILE_NAME = "nvidia-nras-jwks.json"
        const val MAX_AGE = 3600.0
        const val MAX_BYTES = 256 shl 10

        /** The existing 1 h rule, measured on both clocks; a reboot or a clock change since the fetch ends it. */
        fun usable(fetched: AttestationClock.Reading, now: AttestationClock.Reading): Boolean =
            AttestationClock.sameBoot(fetched, now) &&
                now.wall >= fetched.wall && now.wall - fetched.wall < MAX_AGE &&
                now.mono - fetched.mono < MAX_AGE
    }
}

/** Both files. Deleting the last near.ai provider clears them. */
class PublicAttestationCache(val collateral: CollateralDiskCache, val nrasKeys: NrasKeysDiskCache) {
    fun clear() {
        collateral.clear()
        nrasKeys.clear()
    }

    /** iOS ProviderStore.removeProvider: the last near.ai provider gone takes both files. */
    fun providerRemoved(removed: Provider, remaining: List<Provider>) {
        if (removed.isNearAI && remaining.none { it.isNearAI }) clear()
    }

    companion object {
        /** The app's two files, in [directory] (noBackupFilesDir), on [clock]. */
        fun at(directory: File, clock: AttestationClock) = PublicAttestationCache(
            CollateralDiskCache(AtomicFile(File(directory, CollateralDiskCache.FILE_NAME)), clock),
            NrasKeysDiskCache(AtomicFile(File(directory, NrasKeysDiskCache.FILE_NAME)), clock),
        )
    }
}
