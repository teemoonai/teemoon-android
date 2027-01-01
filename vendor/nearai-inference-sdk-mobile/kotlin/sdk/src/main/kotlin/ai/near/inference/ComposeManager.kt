// Ported from nearai/inference-sdk go/compose_manager.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8
import ai.near.inference.verifier.RuntimeMeasurements
import ai.near.inference.verifier.TcbStatus
import java.io.ByteArrayOutputStream
import java.util.Collections

/** One entry of the Compose Manager's action log. */
public class ComposeManagerAction(fields: Map<String, Value>) {
    public sealed class Value {
        public class Text(public val value: String) : Value() {
            override fun equals(other: Any?): Boolean = other is Text && value == other.value
            override fun hashCode(): Int = value.hashCode()
            override fun toString(): String = "Text($value)"
        }

        public class TextList(values: List<String>) : Value() {
            public val values: List<String> = Collections.unmodifiableList(ArrayList(values))

            override fun equals(other: Any?): Boolean = other is TextList && values == other.values
            override fun hashCode(): Int = values.hashCode()
            override fun toString(): String = "TextList($values)"
        }
    }

    public val fields: Map<String, Value> = Collections.unmodifiableMap(LinkedHashMap(fields))

    public operator fun get(name: String): Value? = fields[name]

    private fun text(name: String): String? = (fields[name] as? Value.Text)?.value

    public val action: String? get() = text("action")
    public val timestamp: String? get() = text("timestamp")
    public val image: String? get() = text("image")
    public val commit: String? get() = text("commit")
    public val file: String? get() = text("file")
    public val fileSha256: String? get() = text("file_sha256")
    public val services: List<String>? get() = (fields["services"] as? Value.TextList)?.values

    @get:JvmSynthetic
    internal val isWellFormed: Boolean
        get() {
            for ((name, value) in fields) {
                when (value) {
                    is Value.Text -> if (name == "services") return false
                    is Value.TextList -> if (name in TEXT_MEMBERS) return false
                }
            }
            return action != null && timestamp != null
        }

    override fun equals(other: Any?): Boolean = other is ComposeManagerAction && fields == other.fields
    override fun hashCode(): Int = fields.hashCode()
    override fun toString(): String = "ComposeManagerAction(action=$action, timestamp=$timestamp)"

    internal companion object {
        private val TEXT_MEMBERS = setOf("action", "timestamp", "image", "commit", "file", "file_sha256")

        @JvmSynthetic
        internal fun decode(raw: RawJson): ComposeManagerAction? {
            val last = LinkedHashMap<String, RawJson>()
            if (!raw.isNull) {
                for ((name, value) in raw.members() ?: return null) {
                    // Go checks every member, including ones that a repeated name replaces.
                    if (value.holdsNumberOutsideFloat64) return null
                    last[name] = value
                }
            }
            val fields = LinkedHashMap<String, Value>()
            for ((name, value) in last) {
                val text = value.string
                fields[name] = if (text != null) Value.Text(text) else Value.TextList((value.elements() ?: return null).map { it.string ?: return null })
            }
            return ComposeManagerAction(fields).takeIf { it.isWellFormed }
        }

        private const val HEX = "0123456789abcdef"

        @JvmSynthetic
        internal fun canonicalString(text: String, out: ByteArrayOutputStream) {
            val plain = StringBuilder()
            for (c in text) {
                when {
                    c == '"' || c == '\\' -> plain.append('\\').append(c)
                    c == '\b' -> plain.append("\\b")
                    c == '\u000c' -> plain.append("\\f")
                    c == '\n' -> plain.append("\\n")
                    c == '\r' -> plain.append("\\r")
                    c == '\t' -> plain.append("\\t")
                    c < ' ' -> plain.append("\\u00").append(HEX[c.code shr 4]).append(HEX[c.code and 15])
                    else -> plain.append(c)
                }
            }
            out.write('"'.code)
            out.write(Utf8.encode(plain.toString()))
            out.write('"'.code)
        }

        @JvmSynthetic
        internal fun canonical(actions: List<ComposeManagerAction>): ByteArray? {
            val out = ByteArrayOutputStream()
            out.write('['.code)
            actions.forEachIndexed { i, action ->
                if (!action.isWellFormed) return null
                if (i > 0) out.write(','.code)
                out.write('{'.code)
                action.fields.keys.sortedWith(Utf8.byteOrder).forEachIndexed { j, name ->
                    if (j > 0) out.write(','.code)
                    canonicalString(name, out)
                    out.write(':'.code)
                    when (val value = action.fields.getValue(name)) {
                        is Value.Text -> canonicalString(value.value, out)
                        is Value.TextList -> {
                            out.write('['.code)
                            value.values.forEachIndexed { k, text ->
                                if (k > 0) out.write(','.code)
                                canonicalString(text, out)
                            }
                            out.write(']'.code)
                        }
                    }
                }
                out.write('}'.code)
            }
            out.write(']'.code)
            return out.toByteArray()
        }
    }
}

/** The Compose Manager's actions, authenticated by its own quote. */
public class VerifiedComposeManagerAttestation private constructor(
    actions: List<ComposeManagerAction>,
    @get:JvmName("getTcbStatus") public val tcbStatus: TcbStatus,
    advisoryIds: List<String>,
    public val runtimeMeasurements: RuntimeMeasurements,
) {
    public val actions: List<ComposeManagerAction> = Collections.unmodifiableList(ArrayList(actions))

    public val advisoryIds: List<String> = Collections.unmodifiableList(ArrayList(advisoryIds))

    private fun parts() = listOf(actions, tcbStatus, advisoryIds, runtimeMeasurements)

    override fun equals(other: Any?): Boolean = other is VerifiedComposeManagerAttestation && parts() == other.parts()
    override fun hashCode(): Int = parts().hashCode()
    override fun toString(): String = "VerifiedComposeManagerAttestation(${actions.size} actions, tcbStatus=$tcbStatus)"

    internal companion object {
        @JvmSynthetic
        internal fun of(actions: List<ComposeManagerAction>, tcbStatus: TcbStatus, advisoryIds: List<String>, runtimeMeasurements: RuntimeMeasurements) =
            VerifiedComposeManagerAttestation(actions, tcbStatus, advisoryIds, runtimeMeasurements)
    }
}
