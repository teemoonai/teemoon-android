package ai.near.inference

import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import java.util.Collections

/** A JSON value for request and reply members the typed API does not name. */
public sealed class JsonNode {
    public object Null : JsonNode()

    public class Bool(public val value: Boolean) : JsonNode()

    public class Number(public val value: JsonNumber) : JsonNode()

    public class Str(public val value: String) : JsonNode()

    public class Arr(items: List<JsonNode>) : JsonNode() {
        public val items: List<JsonNode> = Collections.unmodifiableList(ArrayList(items))
    }

    public class Obj(members: Map<String, JsonNode>) : JsonNode() {
        public val members: Map<String, JsonNode> = Collections.unmodifiableMap(LinkedHashMap(members))
    }

    public fun toBytes(): ByteArray = GoJson.encode(goValue())

    public val stringValue: String? get() = (this as? Str)?.value
    public val boolValue: Boolean? get() = (this as? Bool)?.value
    public val intValue: Int? get() = (this as? Number)?.value?.intValue
    public val longValue: Long? get() = (this as? Number)?.value?.longValue
    public val doubleValue: Double? get() = (this as? Number)?.value?.doubleValue
    public val arrayValue: List<JsonNode>? get() = (this as? Arr)?.items
    public val objectValue: Map<String, JsonNode>? get() = (this as? Obj)?.members
    public val isNull: Boolean get() = this === Null

    public operator fun get(name: String): JsonNode? = objectValue?.get(name)

    public operator fun get(index: Int): JsonNode? = arrayValue?.getOrNull(index)

    override fun equals(other: Any?): Boolean = when (this) {
        is Null -> other === Null
        is Bool -> other is Bool && value == other.value
        is Number -> other is Number && value == other.value
        is Str -> other is Str && value == other.value
        is Arr -> other is Arr && items == other.items
        is Obj -> other is Obj && members == other.members
    }

    override fun hashCode(): Int = when (this) {
        is Null -> 0
        is Bool -> value.hashCode()
        is Number -> value.hashCode()
        is Str -> value.hashCode()
        is Arr -> items.hashCode()
        is Obj -> members.hashCode()
    }

    override fun toString(): String = String(toBytes(), Charsets.UTF_8)

    @JvmSynthetic
    internal fun goValue(): JsonValue = when (this) {
        is Null -> JsonValue.Null
        is Bool -> JsonValue.Bool(value)
        is Number -> JsonValue.Number(value.text)
        is Str -> JsonValue.Str(value)
        is Arr -> JsonValue.Arr(items.mapTo(ArrayList()) { it.goValue() })
        is Obj -> JsonValue.Obj(members.mapValuesTo(LinkedHashMap()) { it.value.goValue() })
    }

    @JvmSynthetic internal fun string(name: String): String? = this[name]?.stringValue
    @JvmSynthetic internal fun int(name: String): Int? = this[name]?.intValue
    @JvmSynthetic internal fun long(name: String): Long? = this[name]?.longValue
    @JvmSynthetic internal fun list(name: String): List<JsonNode> = this[name]?.arrayValue ?: emptyList()

    @JvmSynthetic internal fun objectMember(name: String): JsonNode? = this[name]?.takeIf { it is Obj }

    public companion object {
        public const val MAX_DEPTH: Int = 64

        @JvmStatic
        public fun parse(bytes: ByteArray): JsonNode = checked(GoJson.parse(bytes) ?: throw NearAIException(ErrorCode.API_INVALID_JSON))

        @JvmSynthetic
        internal fun checked(value: JsonValue): JsonNode {
            if (!fits(value)) throw NearAIException(ErrorCode.API_INVALID_JSON, mapOf("reason" to "nested deeper than $MAX_DEPTH"))
            return from(value)
        }

        @JvmSynthetic
        internal fun fits(value: JsonValue, levels: Int = MAX_DEPTH): Boolean {
            var level = listOf(value)
            var depth = 0
            while (true) {
                val next = ArrayList<JsonValue>()
                var containers = false
                for (item in level) {
                    when (item) {
                        is JsonValue.Arr -> { containers = true; next.addAll(item.items) }
                        is JsonValue.Obj -> { containers = true; next.addAll(item.fields.values) }
                        else -> {}
                    }
                }
                if (!containers) return true
                depth += 1
                if (depth > levels) return false
                level = next
            }
        }

        @JvmStatic public fun of(value: String): JsonNode = Str(value)
        @JvmStatic public fun of(value: Long): JsonNode = Number(JsonNumber.of(value))
        @JvmStatic public fun of(value: Int): JsonNode = Number(JsonNumber.of(value.toLong()))
        @JvmStatic public fun of(value: Double): JsonNode = Number(JsonNumber.of(value))
        @JvmStatic public fun of(value: Boolean): JsonNode = Bool(value)

        @JvmStatic public fun obj(vararg members: Pair<String, JsonNode>): JsonNode = Obj(members.toMap())

        @JvmStatic public fun obj(members: Map<String, JsonNode>): JsonNode = Obj(members)

        @JvmStatic public fun arr(vararg items: JsonNode): JsonNode = Arr(items.asList())

        @JvmStatic public fun arr(items: List<JsonNode>): JsonNode = Arr(items)

        @JvmSynthetic
        internal fun from(value: JsonValue): JsonNode = when (value) {
            JsonValue.Null -> Null
            is JsonValue.Bool -> Bool(value.value)
            is JsonValue.Number -> Number(JsonNumber.unchecked(value.text))
            is JsonValue.Str -> Str(value.value)
            is JsonValue.Arr -> Arr(value.items.map(::from))
            is JsonValue.Obj -> Obj(value.fields.mapValues { from(it.value) })
        }
    }
}

/** A JSON number, kept as its text. */
public class JsonNumber private constructor(
    public val text: String,
) {
    public val intValue: Int? get() = text.toIntOrNull()
    public val longValue: Long? get() = text.toLongOrNull()
    public val doubleValue: Double? get() = text.toDoubleOrNull()

    override fun equals(other: Any?): Boolean = other is JsonNumber && text == other.text
    override fun hashCode(): Int = text.hashCode()
    override fun toString(): String = text

    public companion object {
        @JvmStatic
        public fun parse(text: String): JsonNumber? =
            if (GoJson.parse(text.toByteArray(Charsets.UTF_8)) is JsonValue.Number) JsonNumber(text) else null

        @JvmStatic public fun of(value: Long): JsonNumber = JsonNumber(value.toString())

        @JvmStatic
        public fun of(value: Double): JsonNumber = when {
            value.isNaN() || value.isInfinite() -> JsonNumber("0")
            value == Math.rint(value) && Math.abs(value) < 1e15 -> JsonNumber(value.toLong().toString())
            else -> JsonNumber(value.toString())
        }

        @JvmSynthetic
        internal fun unchecked(text: String): JsonNumber = JsonNumber(text)
    }
}

internal class RequestBody {
    private val members = LinkedHashMap<String, JsonNode>()

    fun set(name: String, value: JsonNode?) {
        if (value != null) members[name] = value
    }
    fun set(name: String, value: String?) = set(name, value?.let(JsonNode::of))
    fun set(name: String, value: Int?) = set(name, value?.let(JsonNode::of))
    fun set(name: String, value: Long?) = set(name, value?.let(JsonNode::of))
    fun set(name: String, value: Double?) = set(name, value?.let(JsonNode::of))
    fun set(name: String, value: Boolean?) = set(name, value?.let(JsonNode::of))
    fun setList(name: String, value: List<JsonNode>?) = set(name, value?.let { JsonNode.arr(it) })
    fun setStrings(name: String, value: List<String>?) = set(name, value?.let { list -> JsonNode.arr(list.map(JsonNode::of)) })

    fun bytes(extra: Map<String, JsonNode>): ByteArray = JsonNode.obj(members + extra).toBytes()
}
