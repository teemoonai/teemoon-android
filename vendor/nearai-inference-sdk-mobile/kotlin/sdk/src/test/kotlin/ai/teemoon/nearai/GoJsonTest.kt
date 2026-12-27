package ai.teemoon.nearai.json

import kotlin.test.*

class GoJsonTest {
    private fun roundTrip(text: String): String? = GoJson.parse(text.toByteArray())?.let { String(GoJson.encode(it)) }

    @Test fun writesWhatGoWrites() {
        assertEquals("""{"A":1.0,"a":-0,"b":1e5,"é":[],"😀":{}}""", roundTrip(""" { "b" : 1e5, "a":-0 , "😀":{}, "é":[ ], "A":1.0 } """))
        assertEquals("\"\\u003c\\u003e\\u0026\\u2028\\u2029\\\"\\\\/\\b\\f\\n\\r\\t\\u0001\u007f\"", roundTrip("\"<>&\u2028\u2029\\\"\\\\\\/\\b\\f\\n\\r\\t\\u0001\u007f\""))
        assertEquals("""{"k":2}""", roundTrip("""{"k":1,"k":2}"""))
        assertEquals("[true,false,null]", roundTrip("[true,false,null]"))
        assertEquals("{\"\uE000\":1,\"😀\":2}", roundTrip("{\"😀\":2,\"\uE000\":1}"))
    }

    @Test fun surrogateEscapesFollowGo() {
        assertEquals("\"😀\"", roundTrip("\"\\ud83d\\ude00\""))
        assertEquals("\"\uFFFD\"", roundTrip("\"\\ud83d\""))
        assertEquals("\"\uFFFDA\"", roundTrip("\"\\ud83d\\u0041\""))
        assertEquals("\"\uFFFD\"", roundTrip("\"\\ude00\""))
        assertEquals("\"\uFFFD\uFFFD\"", roundTrip("\"\\ud83d\\ud83d\""))
        assertNull(roundTrip("\"\\ud83d\\uZZZZ\""))
    }

    @Test fun refusesWhatGoRefuses() {
        for (bad in listOf(
            "", " ", "{", "}", "[1,]", "{\"a\":1,}", "{a:1}", "{'a':1}", "01", "-", "1.", ".5", "1e", "+1", "0x1", "NaN", "Infinity",
            "tru", "nul", "True", "\"a", "\"\u0001\"", "\"\\x\"", "\"\\u12\"", "{} {}", "{}x", "[1 2]", "{\"a\" 1}", "\uFEFF{}", "/**/{}",
            "{\"a\":1}\u0000", "1 2", "--1", "1e+", "\"\t\"",
        )) {
            assertNull(GoJson.parse(bad.toByteArray()), bad)
        }
        for (good in listOf("0", "-0", "1.5e-3", "1E+2", "\"\"", " \t\r\n{} \n", "[[[]]]", "\"\u007f\"")) {
            assertNotNull(GoJson.parse(good.toByteArray()), good)
        }
    }

    @Test fun invalidUtf8IsRefusedUnlessCoercedAsGoCoercesIt() {
        val bad = byteArrayOf('"'.code.toByte(), 0xe2.toByte(), 0x82.toByte(), 'x'.code.toByte(), 0xff.toByte(), '"'.code.toByte())
        assertNull(GoJson.parse(bad))
        assertEquals(JsonValue.Str("\uFFFD\uFFFDx\uFFFD"), GoJson.parse(bad, coerceInvalidUtf8 = true))
        for (sequence in listOf(
            byteArrayOf(0xc0.toByte(), 0x80.toByte()),
            byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte()),
            byteArrayOf(0xf4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xe2.toByte(), 0x82.toByte()),
        )) {
            assertFalse(Utf8.isValid(sequence))
            assertNull(GoJson.parse(byteArrayOf('"'.code.toByte()) + sequence + byteArrayOf('"'.code.toByte())))
        }
        assertTrue(Utf8.isValid("é€😀".toByteArray()))
        assertNull(GoJson.parse(byteArrayOf(0xff.toByte()), coerceInvalidUtf8 = true))
    }

    @Test fun nestingIsBounded() {
        val deepest = "[".repeat(GoJson.MAX_DEPTH) + "]".repeat(GoJson.MAX_DEPTH)
        assertNotNull(GoJson.parse(deepest.toByteArray()))
        assertNull(GoJson.parse(("[$deepest]").toByteArray()))
        assertNull(GoJson.parse(("{\"a\":".repeat(GoJson.MAX_DEPTH + 1) + "1" + "}".repeat(GoJson.MAX_DEPTH + 1)).toByteArray()))
        assertNull(GoJson.parse("[".repeat(100_000).toByteArray()))
    }

    private fun <T> onASmallStack(stackBytes: Long, body: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread(null, { result = runCatching(body) }, "small-stack", stackBytes)
        thread.start()
        thread.join()
        return result!!.getOrThrow()
    }

    @Test fun theDeepestDocumentIsReadAndWrittenOnASmallStack() {
        val arrays = "[".repeat(GoJson.MAX_DEPTH) + "]".repeat(GoJson.MAX_DEPTH)
        val objects = "{\"a\":".repeat(GoJson.MAX_DEPTH - 1) + "[1,\"x\"]" + "}".repeat(GoJson.MAX_DEPTH - 1)
        val mixed = "[{\"k\":".repeat(GoJson.MAX_DEPTH / 2) + "null" + "}]".repeat(GoJson.MAX_DEPTH / 2)
        for (text in listOf(arrays, objects, mixed)) {
            val written = onASmallStack(256 * 1024) {
                val value = assertNotNull(GoJson.parse(text.toByteArray()))
                if (text.startsWith("[")) assertEquals(1, GoJson.rawElements(text.toByteArray())?.size) else assertEquals(1, GoJson.rawMembers(text.toByteArray())?.size)
                assertEquals(text, String(GoJson.encode(assertNotNull(GoJson.read(text.toByteArray())).value())))
                String(GoJson.encode(value))
            }
            assertEquals(text, written)
        }
        assertNull(onASmallStack(256 * 1024) { GoJson.parse("[$arrays]".toByteArray()) })
        assertNull(onASmallStack(256 * 1024) { GoJson.read("[$arrays]".toByteArray()) })
        assertNull(onASmallStack(256 * 1024) { GoJson.parse("[".repeat(1_000_000).toByteArray()) })
    }

    @Test fun goSpaceIsUnicodeWhiteSpace() {
        assertTrue(Utf8.isBlank(" \t\r\n\u000b\u000c\u0085\u00a0\u1680\u2000\u200a\u2028\u2029\u202f\u205f\u3000".toByteArray()))
        assertTrue(Utf8.isBlank(ByteArray(0)))
        for (notSpace in listOf("x", "\u200b", "\u0000", "\u001f", "\ufeff", "\u180e")) assertFalse(Utf8.isBlank(notSpace.toByteArray()), notSpace)
        assertFalse(Utf8.isBlank(byteArrayOf(0x20, 0xff.toByte())))
    }

    @Test fun rawMembersAreTheExactBytesOfEachValue() {
        fun members(text: String) = GoJson.rawMembers(text.toByteArray())?.map { (name, value) -> name to String(value) }
        assertEquals(
            listOf("a" to "{ \"x\" : [ 1 , 2 ] }", "b" to "\"t\\u0041\"", "a" to "1.50", "n" to "null"),
            members(" { \"a\" : { \"x\" : [ 1 , 2 ] } ,\n\"b\":\"t\\u0041\", \"a\":1.50 ,\"n\":null } "),
        )
        assertEquals(emptyList(), members("{}"))
        assertEquals(emptyList(), members(" { } "))
        assertEquals(listOf("k\u00e9A" to "true"), members("{\"k\\u00e9\\u0041\":true}"))
        for (bad in listOf("", "null", "[]", "7", "\"a\"", "{\"a\":1} x", "{\"a\":1,}", "{\"a\"}", "{a:1}", "{\"a\":1")) {
            assertNull(members(bad), bad)
        }
        val raw = "{\"a\":\"".toByteArray() + byteArrayOf(0xff.toByte()) + "\"}".toByteArray()
        val value = assertNotNull(GoJson.rawMembers(raw)).single().second
        assertTrue(value.contentEquals(byteArrayOf('"'.code.toByte(), 0xff.toByte(), '"'.code.toByte())))
    }

    @Test fun rawElementsAreTheExactBytesOfEachElement() {
        fun elements(text: String) = GoJson.rawElements(text.toByteArray())?.map { String(it) }
        assertEquals(listOf("1", "{ \"a\" : [ ] }", "null", "\"x\"", "[ 2 ]"), elements(" [ 1 , { \"a\" : [ ] },null ,\"x\", [ 2 ] ] "))
        assertEquals(emptyList(), elements("[]"))
        for (bad in listOf("", "null", "{}", "7", "[1,]", "[1] x", "[1")) {
            assertNull(elements(bad), bad)
        }
    }

    private fun everyValue(raw: RawJson): List<RawJson> = listOf(raw) + ((raw.members()?.map { it.second } ?: raw.elements()) ?: emptyList()).flatMap(::everyValue)

    @Test fun aValueReadInPlaceIsWhatItsOwnBytesRead() {
        val text = """ { "a" : [ 1 , -0.5e+3 , [ ] , { } , "x\u0041\ud83d\ude00\ud800" , true , false , null ] ,"":{"k":[[{"d":"\"}]"}]],"k":0},"a": "last" , "é":[{},[]] } """
        for (bytes in listOf(text.toByteArray(), "[\"".toByteArray() + byteArrayOf(0xff.toByte(), 0xe2.toByte()) + "\", 7]".toByteArray(), "7".toByteArray(), "\"s\"".toByteArray())) {
            val whole = assertNotNull(GoJson.read(bytes))
            assertEquals(GoJson.parse(bytes, coerceInvalidUtf8 = true), whole.value())
            for (value in everyValue(whole)) {
                val own = value.bytes()
                val parsed = assertNotNull(GoJson.parse(own, coerceInvalidUtf8 = true), String(own))
                assertEquals(parsed, value.value(), String(own))
                assertEquals((parsed as? JsonValue.Str)?.value, value.string)
                assertEquals((parsed as? JsonValue.Number)?.text, value.number)
                assertEquals((parsed as? JsonValue.Bool)?.value, value.bool)
                assertEquals(parsed === JsonValue.Null, value.isNull)
                assertEquals(parsed is JsonValue.Obj, value.members() != null)
                assertEquals(parsed is JsonValue.Arr, value.elements() != null)
                assertEquals(GoJson.rawMembers(own)?.map { it.first to String(it.second) }, value.members()?.map { it.first to String(it.second.bytes()) })
                assertEquals(GoJson.rawElements(own)?.map { String(it) }, value.elements()?.map { String(it.bytes()) })
            }
        }
        assertEquals(listOf("a", "", "a", "é"), assertNotNull(GoJson.read(text.toByteArray())).members()?.map { it.first })
    }

    @Test fun readRefusesWhatParseRefuses() {
        for (bad in listOf("", " ", "{", "[1,]", "{\"a\":1,}", "{\"a\"}", "{\"a\":1 \"b\":2}", "01", "1.", "tru", "\"a", "\"\\x\"", "\"\t\"", "{} {}", "{}x", "[1 2]", "1 2", "}", ",")) {
            assertNull(GoJson.read(bad.toByteArray()), bad)
        }
        assertNull(GoJson.read(byteArrayOf(0xff.toByte())))
        val deepest = "[".repeat(GoJson.MAX_DEPTH) + "]".repeat(GoJson.MAX_DEPTH)
        assertNotNull(GoJson.read(deepest.toByteArray()))
        assertNull(GoJson.read("[$deepest]".toByteArray()))
        assertNull(GoJson.read("[".repeat(100_000).toByteArray()))
    }
}
