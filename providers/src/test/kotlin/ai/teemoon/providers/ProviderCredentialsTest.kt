// ports: teemoonTests/ProviderCredentialTests.swift (iOS v1.3.0; "Provider credentials" 8 of 16 — the upsert, heal and
//        connect tests exercise ProviderStore, a human row; "Keys are per server" all 8; "Auto-label healing" is ProviderStore's)
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** The provider API-key lifecycle — the behavior that made keys look lost. */
class ProviderCredentialsTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Store(val keystore: Keystore) {
        val providers = ArrayList<Provider>()
        val credentials = ProviderCredentials(keystore, { providers })
        fun add(p: Provider) { providers.removeAll { it.id == p.id }; providers.add(p) }
        fun remove(p: Provider) { providers.removeAll { it.id == p.id }; credentials.removeSecrets(p) }
    }
    private fun store() = Store(Keystore(File(tmp.root, "keys-${UUID.randomUUID()}"), InMemoryAesCipher()))
    private fun provider(endpoint: String = "https://api.example.com/v1") = Provider(id = UUID.randomUUID().toString(), name = "test", endpoint = endpoint, model = "m")
    private fun endpoint(suffix: String) = "https://api.example-$suffix-${UUID.randomUUID().toString().take(8)}.com/v1"

    // MARK: - Provider credentials

    @Test fun setCredentialRoundTripsThroughTheKeystore() {
        val s = store(); val p = provider(); s.add(p)
        s.credentials.setCredential("sk-secret-1", p.id); assertEquals("sk-secret-1", s.credentials.credential(p))
    }

    /**
     * Android-first (security review, 2026-12-22; iOS port pending (1.2.2)): a setup moved to another address leaves no key
     * under the old one, unless another setup still answers there; a respelling of the same address moves nothing.
     */
    @Test fun aMovedSetupTakesItsKeyOffTheOldAddress() {
        val s = store(); val a = endpoint("a"); val b = endpoint("b")
        val p = provider(a); s.add(p); s.credentials.setCredential("sk-moved", p.id)
        val moved = p.copy(endpoint = b); s.add(moved)
        s.credentials.setupMoved(p, moved, s.providers); s.credentials.setCredential("sk-moved", p.id)
        assertEquals("sk-moved", s.credentials.credential(moved))
        val again = provider(a); s.add(again)
        assertEquals("the old address kept a copy", "", s.credentials.credential(again))
        // a twin on the old address keeps the key they share
        val t = store(); val one = provider(a); val twin = provider(a); t.add(one); t.add(twin); t.credentials.setCredential("sk-shared", one.id)
        val gone = one.copy(endpoint = b); t.add(gone); t.credentials.setupMoved(one, gone, t.providers)
        assertEquals("sk-shared", t.credentials.credential(twin))
        // the same address in another spelling
        val u = store(); val q = provider(a); u.add(q); u.credentials.setCredential("sk-same", q.id)
        val respelled = q.copy(endpoint = a.uppercase() + "/"); u.add(respelled); u.credentials.setupMoved(q, respelled, u.providers)
        assertEquals("sk-same", u.credentials.credential(respelled))
    }

    /** protects: a send that waited is not sent with another key than its tap's (2026-12-22): every write and removal of the address's key moves the revision, a read never does. */
    @Test fun aKeysRevisionMovesWithEveryWriteAndNoRead() {
        val s = store(); val p = provider(endpoint("a")); val twin = provider(p.endpoint); val other = provider(endpoint("b"))
        s.add(p); s.add(other); s.keystore.save("sk-legacy", p.id)
        val before = s.credentials.keyRevision(p)
        assertEquals("sk-legacy", s.credentials.credential(p)); assertTrue(s.credentials.hasCredential(p))
        assertEquals("a key moved to its endpoint account by a read is the same key", before, s.credentials.keyRevision(p))
        val seen = mutableListOf(before)
        fun moved(what: String) { val now = s.credentials.keyRevision(p); assertFalse(what, now in seen); seen += now }
        s.credentials.setCredential("sk-new", p.id); moved("written")
        assertEquals("one key per address", s.credentials.keyRevision(p), s.credentials.keyRevision(twin))
        s.credentials.setCredential("", p.id); moved("cleared")
        s.credentials.setupMoved(p, p.copy(endpoint = endpoint("c")), listOf(other)); moved("moved away")
        s.remove(p); moved("removed")
        assertEquals("another address's key is untouched", 0, s.credentials.keyRevision(other))
    }

    /** The clear path: an emptied field must DELETE, not no-op. Whitespace is not a key either. */
    @Test fun emptyCredentialDeletesTheStoredKey() {
        val s = store(); val p = provider(); s.add(p)
        s.credentials.setCredential("sk-secret-2", p.id); s.credentials.setCredential("", p.id); assertEquals("", s.credentials.credential(p))
        s.credentials.setCredential("sk-secret-2", p.id); s.credentials.setCredential("   ", p.id); assertEquals("", s.credentials.credential(p))
    }

    /** hasCredentialFollowsTheStoredKeyAndTheRequiresFlag (ProviderCredentialTests (iOS v1.3.0)). */
    @Test fun hasCredentialFollowsTheStoredKeyAndTheRequiresFlag() {
        val s = store(); val p = provider(); s.add(p)
        assertFalse(s.credentials.hasCredential(p))
        s.credentials.setCredential("sk-secret-5", p.id); assertTrue(s.credentials.hasCredential(p))
        s.credentials.setCredential("", p.id); assertFalse(s.credentials.hasCredential(p))
        val keyless = provider("http://home-box.local:11434/v1").copy(requiresAPIKey = false)
        assertTrue(s.credentials.hasCredential(keyless))
    }

    @Test fun credentialsAreTrimmedOnWrite() {
        val s = store(); val p = provider(); s.add(p)
        s.credentials.setCredential("  sk-padded  ", p.id); assertEquals("sk-padded", s.credentials.credential(p))
    }

    /** THE fix for "the add screen forgot my key": found by endpoint, wherever it was saved from. */
    @Test fun credentialIsFoundByEndpointAcrossInstances() {
        val s = store(); val instance = Provider.nearAI.copy(id = UUID.randomUUID().toString()); s.add(instance)
        s.credentials.setCredential("sk-near-ai", instance.id)
        val unwritten = Provider.nearAI.copy(id = UUID.randomUUID().toString())
        assertEquals("sk-near-ai", s.credentials.credential(unwritten))   // the key is the SERVER's now
        assertEquals("sk-near-ai", s.credentials.credential(endpoint = Provider.nearAI.endpoint))
        assertEquals("sk-near-ai", s.credentials.credential(endpoint = "  " + Provider.nearAI.endpoint.uppercase() + " "))
    }

    @Test fun credentialByEndpointIsNullWhenNothingMatches() {
        val s = store(); val p = provider("https://api.example.com/v1"); s.add(p); s.credentials.setCredential("sk-a", p.id)
        assertNull(s.credentials.credential(endpoint = "https://other.example.com/v1")); assertNull(s.credentials.credential(endpoint = ""))
    }

    /** A provider with no key stored must not shadow one that has it — the legacy two-records shape. */
    @Test fun credentialByEndpointSkipsKeylessDuplicates() {
        val s = store(); val keyless = provider(); val withKey = provider()
        s.providers.add(keyless); s.providers.add(withKey)
        s.credentials.setCredential("sk-the-real-one", withKey.id)
        assertEquals(2, s.providers.size); assertEquals("sk-the-real-one", s.credentials.credential(endpoint = keyless.endpoint))
    }

    /** Deleting a provider must take its secret with it — the id is gone, so a key left behind is unreachable and unremovable. */
    @Test fun removingAProviderDeletesItsKey() {
        val s = store(); val p = provider(); s.add(p); s.credentials.setCredential("sk-doomed", p.id)
        assertEquals("sk-doomed", s.credentials.credential(p))
        s.remove(p)
        assertEquals("", s.credentials.credential(p)); assertNull(s.keystore.load(p.id))
    }

    /** A failed write must be reportable, not swallowed. */
    @Test fun setCredentialThrowsOnAnInvalidWrite() {
        val s = store()
        assertTrue(runCatching { s.keystore.save("", UUID.randomUUID().toString()) }.exceptionOrNull() is KeystoreException)
        assertEquals("", s.credentials.credential(provider()))
    }

    // MARK: - Keys are per server

    /** The account is the endpoint, normalized the same way records are deduplicated. */
    @Test fun theAccountIsTheNormalizedEndpoint() {
        val a = provider("https://API.Example.com/v1"); val b = provider("https://api.example.com/v1/")
        assertEquals(ProviderAccounts.keyAccount(a), ProviderAccounts.keyAccount(b)); assertTrue(ProviderAccounts.keyAccount(a)!!.startsWith("endpoint:"))
    }

    /** On-device providers all share the literal endpoint "on-device" and hold no key. */
    @Test fun onDeviceHasNoKeyAccount() {
        assertNull(ProviderAccounts.keyAccount(Provider.local(LocalModelCatalog.all[0]))); assertNull(ProviderAccounts.keyAccount("on-device"))
    }

    /** A key written under the old id account is found, moved, and the old copy removed — once, on first read. */
    @Test fun aLegacyKeyIsMigratedOnRead() {
        val s = store(); val p = provider(endpoint("legacy")); s.add(p)
        s.keystore.save("sk-legacy-value", p.id)   // exactly what an old build wrote
        assertEquals("sk-legacy-value", s.credentials.credential(p))
        assertEquals("sk-legacy-value", s.keystore.load(ProviderAccounts.keyAccount(p)!!)); assertNull("the id copy outlived the move", s.keystore.load(p.id))
    }

    @Test fun theInstanceLookupSeesTheSavedKey() {
        val s = store(); val p = provider(endpoint("send")).copy(requiresAPIKey = true); s.add(p)
        s.credentials.setCredential("sk-send-path", p.id); assertEquals("sk-send-path", s.credentials.credential(p))
    }

    /** A second record for the same endpoint reads the SAME key: the record id no longer decides whether a key is found. */
    @Test fun aRecreatedRecordFindsTheKey() {
        val s = store(); val shared = endpoint("recreated"); val first = provider(shared); s.add(first)
        s.credentials.setCredential("sk-shared", first.id)
        assertEquals("sk-shared", s.credentials.credential(provider(shared)))
    }

    /** Clearing the field removes BOTH accounts, so a stale id copy can't keep answering with a key the user just revoked. */
    @Test fun removingAKeyClearsTheLegacyCopyToo() {
        val s = store(); val p = provider(endpoint("revoke")); s.add(p)
        s.credentials.setCredential("sk-revoked", p.id); s.keystore.save("sk-stale-id-copy", p.id)   // an unmigrated leftover
        s.credentials.setCredential("", p.id)
        assertTrue(s.credentials.credential(p).isEmpty()); assertNull(s.keystore.load(p.id))
    }

    /** Deleting the setup takes the secret with it, under either account. */
    @Test fun deletingTheProviderLeavesNoSecret() {
        val s = store(); val p = provider(endpoint("gone")); s.add(p)
        s.credentials.setCredential("sk-doomed", p.id); s.keystore.save("sk-doomed-legacy", p.id)
        s.remove(p)
        assertNull(s.keystore.load(ProviderAccounts.keyAccount(p)!!)); assertNull(s.keystore.load(p.id))
    }

    /** A key can never be written to an account nothing will read. */
    @Test fun writingWithNoEndpointIsRefused() {
        assertTrue(runCatching { store().credentials.setCredential("sk-nowhere", "on-device", legacyID = null) }.exceptionOrNull() is KeystoreException.InvalidInput)
    }

    /** A failed migration keeps the legacy copy and keeps working from it — never a missing key. */
    @Test fun aFailedMoveStillAnswersFromTheLegacyCopy() {
        val dir = File(tmp.root, "keys-flaky"); val good = InMemoryAesCipher(); var fail = false
        val flaky = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = if (fail) throw IllegalStateException("no") else good.encrypt(plain)
            override fun decrypt(blob: ByteArray) = good.decrypt(blob)
        }
        val ks = Keystore(dir, flaky); val p = provider(endpoint("flaky")); val c = ProviderCredentials(ks, { listOf(p) })
        ks.save("sk-legacy", p.id); fail = true
        assertEquals("sk-legacy", c.credential(p)); assertEquals("sk-legacy", ks.load(p.id))
    }


    // MARK: - presetsWithoutKey (the "add cloud key" picker's offer)

    /** Nothing configured: every preset is on offer. */
    @Test fun withNoKeysEveryPresetIsOffered() {
        val s = store()
        assertEquals(Provider.presets.map { it.name }, s.credentials.presetsWithoutKey().map { it.name })
    }

    /**
     * A key saved against a preset's ENDPOINT takes it off the offer — even though the record carrying that key has
     * a fresh id and not the preset's fixed one. Matching by id would offer near.ai to somebody who had just set
     * near.ai up, which is the bug `credential(endpoint)` exists to prevent.
     */
    @Test fun aKeySavedUnderAFreshIdStillTakesItsPresetOffTheOffer() {
        val s = store()
        val saved = Provider.nearAI.copy(id = UUID.randomUUID().toString())   // as the add form writes it
        s.add(saved)
        s.credentials.setCredential("sk-near", saved.id)

        val offered = s.credentials.presetsWithoutKey()
        assertTrue("near.ai is set up and must not be offered", offered.none { it.id == Provider.nearAI.id })
        assertEquals(Provider.presets.size - 1, offered.size)
    }

    /** A configured record with NO key does not count as set up — that is exactly who needs this screen. */
    @Test fun aKeylessRecordIsStillOffered() {
        val s = store()
        s.add(Provider.grok.copy(id = UUID.randomUUID().toString()))
        assertTrue(s.credentials.presetsWithoutKey().any { it.id == Provider.grok.id })
    }

    /** Clearing the key puts the preset back on offer, so the screen can be used to re-key after a revoke. */
    @Test fun clearingAKeyPutsThePresetBack() {
        val s = store()
        val saved = Provider.fireworks.copy(id = UUID.randomUUID().toString())
        s.add(saved)
        s.credentials.setCredential("sk-fw", saved.id)
        assertTrue(s.credentials.presetsWithoutKey().none { it.id == Provider.fireworks.id })
        s.credentials.setCredential("", saved.id)
        assertTrue(s.credentials.presetsWithoutKey().any { it.id == Provider.fireworks.id })
    }

    /**
     * The maintainer's Pixel, 2026-11-11 (the image flow's "around 600ms lag on every click"): Perfetto put 213
     * main-thread binder calls to keystore2 in 9 s — the where sheet read every provider's key as it drew (whether there is
     * one, and the key itself to find its saved list). What drawing needs is kept per provider — yes/no and the list's
     * scope, never the key (as KeyPresence, 2026-11-07) — read once, and moved by a save or a delete.
     */
    @Test fun drawingReadsKeyFactsOnceAndNeverHoldsTheKey() {
        var decrypts = 0
        val inner = InMemoryAesCipher()
        val counting = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = inner.encrypt(plain)
            override fun decrypt(blob: ByteArray): ByteArray { decrypts++; return inner.decrypt(blob) }
        }
        val keystore = Keystore(File(tmp.root, "keys-${UUID.randomUUID()}"), counting)
        val p = provider(endpoint("facts"))
        val creds = ProviderCredentials(keystore, { listOf(p) })
        creds.scopeOf = { LiveCatalogStore.KeyScope("scope-of-" + it.length) }
        creds.setCredential("sk-secret-1", p.id)
        val first = creds.facts(p)
        assertTrue(first.byID && first.forBrowsing)
        assertEquals(LiveCatalogStore.KeyScope("scope-of-11"), first.browseScope)
        val afterFill = decrypts
        repeat(10) { creds.facts(p) }
        // the composer's gate asks on every return to the chat: the same sealed answer, no Keystore round trip
        repeat(5) { assertTrue(creds.hasCredential(p)) }
        assertEquals("the Keystore was asked again", afterFill, decrypts)
        assertFalse("the key is held", first.toString().contains("sk-secret"))
        creds.setCredential("sk-longer-secret-2", p.id)
        assertEquals("a save moves the facts", LiveCatalogStore.KeyScope("scope-of-18"), creds.facts(p).browseScope)
        creds.setCredential("", p.id)
        assertFalse("a delete moves the facts", creds.facts(p).byID)
    }
    @Test fun warmingAtStartLeavesTheFirstDrawNoKeystoreRead() {
        var decrypts = 0
        val inner = InMemoryAesCipher()
        val counting = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = inner.encrypt(plain)
            override fun decrypt(blob: ByteArray): ByteArray { decrypts++; return inner.decrypt(blob) }
        }
        val a = provider(endpoint("warm-a"))
        val b = provider(endpoint("warm-b"))
        val creds = ProviderCredentials(Keystore(File(tmp.root, "keys-${UUID.randomUUID()}"), counting), { listOf(a, b) })
        creds.setCredential("sk-a", a.id)
        creds.warm(listOf(a, b))
        val afterWarm = decrypts
        // the first where open after a launch draws every row: the facts are already there
        assertTrue(creds.facts(a).byID)
        assertFalse(creds.facts(b).byID)
        assertEquals("the first draw asked the Keystore", afterWarm, decrypts)
    }

    @Test fun aKeyWrittenWhileTheWarmReadsIsNotLostToIt() {
        val p = provider(endpoint("warm-race"))
        lateinit var creds: ProviderCredentials
        var deleteMidRead = false
        val inner = InMemoryAesCipher()
        val racing = object : SecretCipher {
            override fun encrypt(plain: ByteArray) = inner.encrypt(plain)
            override fun decrypt(blob: ByteArray): ByteArray {
                val plain = inner.decrypt(blob)
                // the user deletes the key on the main thread while the start-up warm is mid-read
                if (deleteMidRead) { deleteMidRead = false; creds.setCredential("", p.id) }
                return plain
            }
        }
        creds = ProviderCredentials(Keystore(File(tmp.root, "keys-${UUID.randomUUID()}"), racing), { listOf(p) })
        creds.scopeOf = { LiveCatalogStore.KeyScope("scope-of-" + it.length) }
        creds.setCredential("sk-gone", p.id)
        deleteMidRead = true
        creds.warm(listOf(p))
        val after = creds.facts(p)
        assertFalse("the warm kept what it read before the delete", after.byID || after.forBrowsing || after.browseScope == LiveCatalogStore.KeyScope("scope-of-7"))
    }
}
