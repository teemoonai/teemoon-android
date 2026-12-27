// protects: a key goes only to its own provider. A field for one provider's key takes that one key or nothing, whatever is pasted or typed, and a stored
// text that is not one key is never sent (2026-12-27: two keys on one line were saved in one provider's form, and both went to it).
package ai.teemoon.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyEntryKitTest {
    private val bytes by lazy { KeyEntryKitTest::class.java.getResourceAsStream("/keyentry.json")!!.readBytes() }
    private val kit by lazy { Json.parseToJsonElement(bytes.decodeToString()).jsonObject }
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    private fun place(word: String): KeyEntry.Place = KeyService.forWord(word)?.let { s -> if (s.preset != null) KeyEntry.Place.at(s.preset!!.endpoint) else KeyEntry.Place.webSearch }
        ?: if (word == "custom" || word == "home") KeyEntry.Place.at(address(word)) else KeyEntry.Place.at(ServerApi.endpoint(KeyProviderTable.servers.single { it.label == word }.addresses[0].base, Provider.WireFormat.OPENAI_CHAT))

    @Test fun theFixtureIsTheIPhones() = assertEquals("5f56b6614d67542b900f921e02296dec0cb30939caedd3d7721d40272ce2c285", java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })

    @Test fun everyCaseGivesItsKeyOrItsReason() {
        val cases = kit["cases"]!!.jsonArray.map { it.jsonObject }; assertEquals(115, cases.size)
        val wrong = cases.mapNotNull { c ->
            val got = when (val r = KeyEntry.read(c.s("input"), place(c.s("place")))) { is KeyEntry.Read.Key -> r.key; is KeyEntry.Read.Refused -> r.why.word; KeyEntry.Read.Empty -> "empty" }
            val want = c["expect"]!!.let { (it as? JsonObject)?.s("key") ?: it.jsonPrimitive.content }
            if (got == want) null else "${c.s("note")}: $got, not $want" }
        assertEquals(emptyList<String>(), wrong)
    }

    /** One of the user's own machines takes a line with spaces, as llama.cpp's --api-key does; a server on the internet one word (2026-12-27). */
    @Test fun onlyAnOwnMachinesKeyMayHoldSpaces() {
        for (own in listOf("http://192.168.1.20:8000/v1", "http://10.0.0.7/v1", "http://box.local:1234/v1", "https://box.tail1234.ts.net/v1", "http://127.0.0.1:8080/v1")) {
            assertEquals(own, KeyEntry.Read.Key("my secret"), KeyEntry.read("my secret", KeyEntry.Place.at(own))); assertEquals(own, KeyEntry.Read.Key("my secret"), KeyEntry.read("KEY=\"my secret\"", KeyEntry.Place.at(own))) }
        val public = KeyEntry.Place.at("https://llm.example.org/v1"); for (t in listOf("my secret", "KEY=\"my secret\"")) assertEquals(KeyEntry.Why.NO_KEY, (KeyEntry.read(t, public) as KeyEntry.Read.Refused).why)
        for ((t, k) in listOf("changeme" to "changeme", "user_1:pass" to "user_1:pass", "tok_live=abc" to "tok_live=abc", "KEY=hunter2" to "hunter2", "token=hunter2" to "hunter2", "ApiKey=hunter2" to "hunter2")) assertEquals(t, KeyEntry.Read.Key(k), KeyEntry.read(t, public))
        // one stored for it by an earlier version is sent as it was, unless a known provider's key is in it
        assertTrue(CredentialHeaders.isSendable("my secret", "https://llm.example.org/v1")); assertTrue(!CredentialHeaders.isSendable("my ${HostKeyWire.XAI}", "https://llm.example.org/v1"))
    }

    @Test fun placeholders() {
        for (p in kit["placeholders"]!!.jsonArray) assertTrue(p.toString(), KeyPaste.isPlaceholder(p.jsonPrimitive.content))
        for (p in kit["notPlaceholders"]!!.jsonArray) assertTrue(p.toString(), !KeyPaste.isPlaceholder(p.jsonPrimitive.content))
    }

    /** protects: autodetect offers no example value as a key, also for a provider with no key check (2026-12-27). */
    @Test fun autodetectOffersNoPlaceholder() {
        for (p in kit["placeholders"]!!.jsonArray.map { it.jsonPrimitive.content }) for (text in listOf("NVIDIA_API_KEY=$p", "export OPENAI_API_KEY=\"$p\"", p, "my key: $p"))
            assertEquals(text, emptyList<KeyPaste.Found>(), KeyPaste.parse(text).found)
        for (k in kit["notPlaceholders"]!!.jsonArray.map { it.jsonPrimitive.content }) assertEquals(k, 1, KeyPaste.parse("MY_LLM_API_KEY=$k").found.size)
    }

    /** By every way a key gets into a header, and into the store. */
    @Test fun aStoredTextThatIsNotOneKeyGoesNowhere() {
        for (c in kit["stored"]!!.jsonArray.map { it.jsonObject }) { val stored = c.s("stored"); val sends = (c["sends"] as JsonPrimitive).takeIf { it !is JsonNull }?.content
            // without an address: any known provider's
            val urls = c["at"]?.jsonPrimitive?.content?.let { listOf(address(it)) } ?: listOf(Provider.fireworks.endpoint, Provider.nearAI.endpoint, Provider.anthropic.endpoint)
            for (url in urls) { val into = mapOf<String, () -> String?>("bearer" to { LinkedHashMap<String, String>().also { CredentialHeaders.attach(it, stored, null, url) }["Authorization"]?.removePrefix("Bearer ") },
                "own header" to { LinkedHashMap<String, String>().also { CredentialHeaders.attach(it, stored, "X-Key", url) }["X-Key"] }, "messages" to { AnthropicAdapter.headers(stored, url)["x-api-key"] })
                for ((how, ask) in into) assertEquals("$how at $url: $stored", sends, try { ask() } catch (_: UnsendableKey) { null }) }
        }
    }

    /** What the store takes; one an earlier version left there may be written again, and is still sent. */
    @Test fun whatTheStoreTakes() {
        fun put(k: Keystore, key: String, url: String) = try { ProviderCredentials(k, { emptyList() }).setCredential(key, url, null); true } catch (_: KeystoreException) { false }
        for (c in kit["storable"]!!.jsonArray.map { it.jsonObject }) assertEquals("$c", c.s("may"), put(keystore(), c.s("key"), address(c.s("at"))).toString())
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "keyentry-${System.nanoTime()}"); val public = address("custom"); val account = ProviderAccounts.keyAccount(public)!!
        val k = Keystore(dir, plain); k.save("x", account); dir.listFiles()!!.single().writeText("my secret"); assertEquals("my secret", k.load(account))
        assertTrue(put(k, "my secret", public)); assertTrue(!put(k, "other secret", public)); assertEquals("my secret", k.load(account))
    }

    private fun address(word: String) = if (word == "home") "http://192.168.1.20:8000/v1/chat/completions" else if (word == "custom") "https://llm.example.org/v1/chat/completions" else KeyService.forWord(word)!!.preset!!.endpoint
    private fun keystore() = Keystore(java.io.File(System.getProperty("java.io.tmpdir"), "keyentry-${System.nanoTime()}"), plain)
    private val plain = object : SecretCipher { override fun encrypt(plain: ByteArray) = plain; override fun decrypt(blob: ByteArray) = blob }
}
