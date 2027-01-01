package ai.near.sigstore

import ai.near.sigstore.shared.Bytes
import ai.near.sigstore.shared.Hex
import ai.near.sigstore.shared.JsonValue
import ai.near.sigstore.shared.Utf8
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

internal class UpdateRefusal(val reason: TrustedRootUpdateFailure) : Exception(reason.code)

private fun refuse(reason: TrustedRootUpdateFailure): Nothing = throw UpdateRefusal(reason)
private fun invalid(): Nothing = refuse(TrustedRootUpdateFailure.METADATA_INVALID)

internal class TufFile private constructor(
    val role: Role,
    val bytes: ByteArray,
    val version: Long,
    val expires: Long,
    val signed: JsonValue.Obj,
    private val payload: ByteArray,
    private val signatures: Map<String, ByteArray>,
) {
    enum class Role(val text: String) { ROOT("root"), TIMESTAMP("timestamp"), SNAPSHOT("snapshot"), TARGETS("targets") }

    class Entry(val version: Long, val length: Long?, val hashes: Map<String, ByteArray>) {
        fun fits(bytes: ByteArray): Boolean = (length == null || length == bytes.size.toLong()) && hashes.all { (name, hash) ->
            when (name) {
                "sha256" -> Bytes.sha256(bytes).contentEquals(hash)
                "sha512" -> Bytes.sha512(bytes).contentEquals(hash)
                else -> false
            }
        }
    }

    fun isExpired(now: Long): Boolean = now > expires

    val isConsistentSnapshot: Boolean get() = (signed["consistent_snapshot"] as? JsonValue.Bool)?.value == true

    fun meta(name: String): Entry? {
        return metaEntry((signed["meta"] as? JsonValue.Obj)?.get(name) ?: return null)
    }

    fun versions(): Map<String, Long> = (signed["meta"] as? JsonValue.Obj ?: invalid()).fields.mapValues { metaEntry(it.value).version }

    fun target(path: String): Entry? = (signed["targets"] as? JsonValue.Obj)?.get(path)?.let(::targetEntry)

    fun verifySignatures(file: TufFile) {
        if (role != Role.ROOT) invalid()
        val keys = signed["keys"] as? JsonValue.Obj ?: invalid()
        val named = (signed["roles"] as? JsonValue.Obj)?.get(file.role.text) as? JsonValue.Obj ?: invalid()
        val threshold = integer(named["threshold"]) ?: invalid()
        val ids = (named["keyids"] as? JsonValue.Arr)?.items ?: invalid()
        if (threshold < 1 || ids.isEmpty()) invalid()
        val signers = HashSet<String>()
        for (item in ids) {
            val id = StrictJson.string(item) ?: invalid()
            val value = keys[id] as? JsonValue.Obj ?: invalid()
            val signature = file.signatures[id]?.takeIf { it.isNotEmpty() } ?: continue
            val key = key(value) ?: invalid()
            if (key.verifies(signature, file.payload)) signers.add(key.identity)
        }
        if (signers.size < threshold) refuse(TrustedRootUpdateFailure.SIGNATURES_INSUFFICIENT)
    }

    private class Key(val identity: String, val verifies: (signature: ByteArray, message: ByteArray) -> Boolean)

    private fun key(fields: JsonValue.Obj): Key? {
        val type = StrictJson.string(fields["keytype"])
        val scheme = StrictJson.string(fields["scheme"])
        val text = StrictJson.string((fields["keyval"] as? JsonValue.Obj)?.get("public")) ?: return null
        val curve = when {
            scheme == "ecdsa-sha2-nistp256" && (type == "ecdsa" || type == "ecdsa-sha2-nistp256") -> Ecdsa.Curve.P256
            scheme == "ecdsa-sha2-nistp384" && type == "ecdsa" -> Ecdsa.Curve.P384
            scheme == "ed25519" && type == "ed25519" -> {
                val raw = Hex.decodePlain(text)?.takeIf { it.size == Ed25519PublicKeyParameters.KEY_SIZE } ?: return null
                val key = try {
                    Ed25519PublicKeyParameters(raw)
                } catch (e: IllegalArgumentException) {
                    return null
                }
                return Key(Hex.encode(raw)) { signature, message ->
                    val signer = Ed25519Signer()
                    signer.init(false, key)
                    signer.update(message, 0, message.size)
                    signer.verifySignature(signature)
                }
            }
            else -> return null
        }
        val spki = Pem.publicKey(Utf8.encode(text)) ?: return null
        val key = Ecdsa.publicKey(spki)?.takeIf { it.curve == curve } ?: return null
        return Key(Hex.encode(spki)) { signature, message -> Ecdsa.verify(key, message, signature) }
    }

    companion object {
        private fun integer(value: JsonValue?): Long? = (value as? JsonValue.Number)?.let { StrictJson.int64(it) }

        private fun metaEntry(value: JsonValue): Entry {
            val fields = value as? JsonValue.Obj ?: invalid()
            val version = integer(fields["version"])?.takeIf { it >= 1 } ?: invalid()
            return Entry(version, if (fields["length"] == null) null else length(fields, 1), if (fields["hashes"] == null) emptyMap() else hashes(fields))
        }

        private fun targetEntry(value: JsonValue): Entry {
            val fields = value as? JsonValue.Obj ?: invalid()
            return Entry(0, length(fields, 0), hashes(fields))
        }

        private fun length(fields: JsonValue.Obj, least: Long): Long = integer(fields["length"])?.takeIf { it >= least } ?: invalid()

        private fun hashes(fields: JsonValue.Obj): Map<String, ByteArray> {
            val all = (fields["hashes"] as? JsonValue.Obj)?.fields
            if (all.isNullOrEmpty()) invalid()
            return all.mapValues { (_, value) ->
                val text = StrictJson.string(value) ?: invalid()
                Hex.decodePlain(text)?.takeIf { Hex.encode(it) == text } ?: invalid()
            }
        }

        private fun checkForm(signed: JsonValue.Obj, role: Role) {
            when (role) {
                Role.ROOT -> {
                    if (signed["consistent_snapshot"] !is JsonValue.Bool) invalid()
                    checkKeys(signed["keys"])
                    val roles = members(signed["roles"])
                    if (Role.entries.any { it.text !in roles }) invalid()
                    roles.values.forEach(::checkRole)
                }
                Role.TIMESTAMP, Role.SNAPSHOT -> members(signed["meta"]).values.forEach { metaEntry(it) }
                Role.TARGETS -> {
                    members(signed["targets"]).values.forEach { targetEntry(it) }
                    signed["delegations"]?.let(::members)?.let { delegations ->
                        checkKeys(delegations["keys"])
                        for (named in (delegations["roles"] as? JsonValue.Arr)?.items ?: invalid()) {
                            checkRole(named)
                            if (members(named)["name"] !is JsonValue.Str) invalid()
                        }
                    }
                }
            }
        }

        private fun members(value: JsonValue?): Map<String, JsonValue> = (value as? JsonValue.Obj)?.fields ?: invalid()

        private fun checkKeys(value: JsonValue?) {
            for (key in members(value).values.map(::members)) {
                for (text in listOf(key["keytype"], key["scheme"], members(key["keyval"])["public"])) if (text !is JsonValue.Str) invalid()
            }
        }

        private fun checkRole(value: JsonValue) {
            val named = members(value)
            integer(named["threshold"]) ?: invalid()
            if ((named["keyids"] as? JsonValue.Arr)?.items?.all { it is JsonValue.Str } != true) invalid()
        }

        private fun isKnownSpecVersion(text: String): Boolean {
            val parts = text.split('.')
            return parts.size in 2..3 && parts[0] == "1" && parts.all { part -> part.isNotEmpty() && part.all { it in '0'..'9' } }
        }

        fun read(bytes: ByteArray, role: Role): TufFile {
            val top = StrictJson.parse(bytes) as? JsonValue.Obj ?: invalid()
            val signed = top["signed"] as? JsonValue.Obj ?: invalid()
            val list = (top["signatures"] as? JsonValue.Arr)?.items ?: invalid()
            if (StrictJson.string(signed["_type"]) != role.text) invalid()
            val spec = StrictJson.string(signed["spec_version"]) ?: invalid()
            if (!isKnownSpecVersion(spec)) invalid()
            val version = integer(signed["version"])?.takeIf { it >= 1 } ?: invalid()
            val expires = StrictJson.string(signed["expires"])?.takeIf { it.length == 20 }?.let(Rfc3339::nanoseconds) ?: invalid()
            val payload = CanonicalJson.encode(signed) ?: invalid()
            val signatures = LinkedHashMap<String, ByteArray>()
            for (item in list) {
                val fields = item as? JsonValue.Obj ?: invalid()
                val id = StrictJson.string(fields["keyid"]) ?: invalid()
                if (signatures.put(id, StrictJson.string(fields["sig"])?.let(Hex::decodePlain) ?: invalid()) != null) invalid()
            }
            checkForm(signed, role)
            return TufFile(role, bytes, version, expires, signed, payload, signatures)
        }
    }
}

internal object CanonicalJson {
    fun encode(value: JsonValue): ByteArray? {
        val out = StringBuilder()
        return if (write(value, out)) Utf8.encode(out.toString()) else null
    }

    private fun write(value: JsonValue, out: StringBuilder): Boolean {
        when (value) {
            is JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(value.value)
            is JsonValue.Number -> {
                if (value.text.toLongOrNull()?.toString() != value.text) return false
                out.append(value.text)
            }
            is JsonValue.Str -> writeString(value.value, out)
            is JsonValue.Arr -> {
                out.append('[')
                for ((i, item) in value.items.withIndex()) {
                    if (i > 0) out.append(',')
                    if (!write(item, out)) return false
                }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                for ((i, name) in value.fields.keys.sortedWith(Utf8.byteOrder).withIndex()) {
                    if (i > 0) out.append(',')
                    writeString(name, out)
                    out.append(':')
                    if (!write(value.fields.getValue(name), out)) return false
                }
                out.append('}')
            }
        }
        return true
    }

    private fun writeString(text: String, out: StringBuilder) {
        out.append('"')
        for (c in text) {
            if (c == '"' || c == '\\') out.append('\\')
            out.append(c)
        }
        out.append('"')
    }
}

internal class TrustedMetadata private constructor(private val now: Long, root: TufFile) {
    constructor(starting: ByteArray, now: Long) : this(now, TufFile.read(starting, TufFile.Role.ROOT).also { it.verifySignatures(it) })

    var root: TufFile = root
        private set
    var timestamp: TufFile? = null
        private set
    var snapshot: TufFile? = null
        private set
    var targets: TufFile? = null
        private set

    fun withRootOnly(): TrustedMetadata = TrustedMetadata(now, root)

    fun updateRoot(bytes: ByteArray) {
        val next = TufFile.read(bytes, TufFile.Role.ROOT)
        root.verifySignatures(next)
        if (next.version != root.version + 1) refuse(TrustedRootUpdateFailure.VERSION_INVALID)
        next.verifySignatures(next)
        root = next
    }

    fun checkRoot() {
        if (root.isExpired(now)) refuse(TrustedRootUpdateFailure.METADATA_EXPIRED)
    }

    fun updateTimestamp(bytes: ByteArray): Boolean {
        val next = TufFile.read(bytes, TufFile.Role.TIMESTAMP)
        root.verifySignatures(next)
        val named = next.meta(SNAPSHOT) ?: invalid()
        timestamp?.let { before ->
            if (next.version < before.version) refuse(TrustedRootUpdateFailure.VERSION_INVALID)
            if (next.version == before.version) return false
            if (named.version < (before.meta(SNAPSHOT)?.version ?: 0)) refuse(TrustedRootUpdateFailure.VERSION_INVALID)
        }
        timestamp = next
        if (next.isExpired(now)) refuse(TrustedRootUpdateFailure.METADATA_EXPIRED)
        return true
    }

    fun snapshotEntry(): TufFile.Entry {
        val timestamp = timestamp ?: invalid()
        val entry = timestamp.meta(SNAPSHOT) ?: invalid()
        if (timestamp.isExpired(now)) refuse(TrustedRootUpdateFailure.METADATA_EXPIRED)
        return entry
    }

    fun updateSnapshot(bytes: ByteArray, isStored: Boolean) {
        val entry = snapshotEntry()
        if (!isStored && !entry.fits(bytes)) refuse(TrustedRootUpdateFailure.CONTENT_MISMATCH)
        val next = TufFile.read(bytes, TufFile.Role.SNAPSHOT)
        root.verifySignatures(next)
        val versions = next.versions()
        for ((name, version) in snapshot?.versions().orEmpty()) {
            // Versions never go back and files never disappear.
            if ((versions[name] ?: -1) < version) refuse(TrustedRootUpdateFailure.VERSION_INVALID)
        }
        snapshot = next
        if (next.isExpired(now)) refuse(TrustedRootUpdateFailure.METADATA_EXPIRED)
        if (next.version != entry.version) refuse(TrustedRootUpdateFailure.VERSION_INVALID)
        if (!entry.fits(bytes)) refuse(TrustedRootUpdateFailure.CONTENT_MISMATCH)
    }

    fun isSigned(targets: ByteArray): Boolean = try {
        root.verifySignatures(TufFile.read(targets, TufFile.Role.TARGETS))
        true
    } catch (e: UpdateRefusal) {
        false
    }

    fun targetsEntry(): TufFile.Entry = snapshot?.meta(TARGETS) ?: invalid()

    fun updateTargets(bytes: ByteArray) {
        val entry = targetsEntry()
        if (!entry.fits(bytes)) refuse(TrustedRootUpdateFailure.CONTENT_MISMATCH)
        val next = TufFile.read(bytes, TufFile.Role.TARGETS)
        root.verifySignatures(next)
        if (next.version != entry.version) refuse(TrustedRootUpdateFailure.VERSION_INVALID)
        if (next.isExpired(now)) refuse(TrustedRootUpdateFailure.METADATA_EXPIRED)
        targets = next
    }

    val expires: Long get() = listOfNotNull(root, timestamp, snapshot, targets).minOf { it.expires }

    private companion object {
        const val SNAPSHOT = "snapshot.json"
        const val TARGETS = "targets.json"
    }
}
