package ai.teemoon.nearai.json

/** Reads members into fields by Go's rules for names, case and repetition. */
internal object GoStruct {
    class Mismatch(message: String = "the JSON does not have the shape of the type") : Exception(message)

    fun decode(raw: RawJson?, fields: List<String>, assign: (field: String, value: RawJson) -> Boolean): Boolean {
        if (raw == null) return false
        if (raw.isNull) return true
        for ((name, value) in raw.members() ?: return false) {
            val folded = fold(name)
            val field = fields.firstOrNull { it == name } ?: fields.firstOrNull { fold(it) == folded } ?: continue
            if (!assign(field, value)) return false
        }
        return true
    }

    fun fold(name: String): String {
        val out = StringBuilder(name.length)
        for (c in name) {
            out.append(
                when (c) {
                    in 'A'..'Z' -> c + 32
                    '\u017f' -> 's'
                    '\u212a' -> 'k'
                    else -> c
                },
            )
        }
        return out.toString()
    }

    fun string(raw: RawJson, set: (String) -> Unit): Boolean {
        val text = raw.string ?: return raw.isNull
        set(text)
        return true
    }

    fun optionalString(raw: RawJson, set: (String?) -> Unit): Boolean {
        val text = raw.string
        if (text == null && !raw.isNull) return false
        set(text)
        return true
    }

    fun optionalBool(raw: RawJson, set: (Boolean?) -> Unit): Boolean {
        val flag = raw.bool
        if (flag == null && !raw.isNull) return false
        set(flag)
        return true
    }

    const val MAX_UINT32 = 0xffff_ffffL

    private fun uint32(text: String): Long? {
        if (text.isEmpty()) return null
        var value = 0L
        for (c in text) {
            if (c !in '0'..'9') return null
            value = value * 10 + (c - '0')
            if (value > MAX_UINT32) return null
        }
        return value
    }

    fun uint32(raw: RawJson, set: (Long) -> Unit): Boolean {
        val text = raw.number ?: return raw.isNull
        set(uint32(text) ?: return false)
        return true
    }

    fun optionalUInt32(raw: RawJson, set: (Long?) -> Unit): Boolean {
        val text = raw.number
        if (text == null && !raw.isNull) return false
        set(if (text == null) null else uint32(text) ?: return false)
        return true
    }
}
