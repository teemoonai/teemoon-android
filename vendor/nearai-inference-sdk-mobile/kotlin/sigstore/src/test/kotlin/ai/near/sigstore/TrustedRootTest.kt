package ai.near.sigstore

import ai.near.sigstore.TrustedRootUpdateFailure as Failure
import ai.near.sigstore.shared.Bytes
import ai.near.sigstore.shared.Hex
import ai.near.sigstore.shared.Utf8
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class TrustedRootUpdaterTest {
    private val now = Instant.ofEpochSecond(1_798_000_000)

    @Test fun sigstoresRepositoryGivesItsTrustedRoot() = runBlocking<Unit> {
        val folder = "test-fixtures/mobile/sigstore-root-signing/"
        assertContentEquals(Fixtures.bytes(folder + "16.root.json"), StartingRoot.json)
        assertEquals(StartingRoot.SHA256, Hex.encode(Bytes.sha256(StartingRoot.json)))
        val target = "targets/6494e21ea73fa7ee769f85f57d5a3e6a08725eae1e38c755fc3517c9e6bc0b66.trusted_root.json"
        val files = listOf("13.root.json", "14.root.json", "15.root.json", "16.root.json", "timestamp.json", "166.snapshot.json", "14.targets.json", target).associateWith { Fixtures.bytes(folder + it) }
        val now = Instant.ofEpochSecond(1_798_110_000)
        val base = "https://tuf-repo-cdn.sigstore.dev/"
        for ((repository, first) in listOf(TrustedRootRepository.SIGSTORE to 17, TrustedRootRepository(TrustedRootRepository.SIGSTORE.url, files.getValue("13.root.json")) to 14)) {
            val server = Server { files }
            val updater = TrustedRootUpdater(server, Memory(), repository)
            val updated = updater.update(now)
            assertTrue(updated.json == String(files.getValue(target)) && !updated.isExpired)
            assertEquals(Instant.ofEpochSecond(1_798_615_264), updated.expiration)
            assertEquals(((first..17).map { "$it.root.json" } + listOf("timestamp.json", "166.snapshot.json", "14.targets.json", target)).map { base + it }, server.asked)
            Verifier(updated.trustedRoot).verify(
                Fixtures.bytes(Fixtures.RECORDED + "compose-manager-launcher.bundle.json"), Fixtures.hex("91fdff3cfa3543d72656b2368c7d8a0a83d95a0f1087378c897aa1537acdba56"),
                VerificationPolicy.gitHubWorkflow("nearai/compose-manager", ".github/workflows/build.yml"),
            )
            server.asked.clear()
            updater.update(now)
            assertEquals(listOf("17.root.json", "timestamp.json").map { base + it }, server.asked)
            val later = now.plusSeconds(8 * 86400)
            assertFails(Failure.METADATA_EXPIRED, "timestamp.json") { updater.update(later) }
            val last = assertNotNull(updater.lastGood(later))
            assertTrue(last.json == updated.json && last.isExpired && last.expiration == updated.expiration)
        }
    }

    @Test fun sharedHistoriesGetTheSharedAnswers() = runBlocking<Unit> {
        val shared = Fixtures.json("test-fixtures/mobile/derived/sigstore-updates/cases.json")
        val now = Instant.ofEpochSecond(shared.getValue("now").jsonPrimitive.long)
        val sequences = shared.getValue("sequences").jsonArray.map { it.jsonObject }
        assertEquals(17, sequences.size)
        for (sequence in sequences) {
            val store = Memory()
            val repository = TrustedRootRepository("https://histories.example.test", sequence.string("starting_root")!!.toByteArray())
            val files = HashMap<String, ByteArray>()
            val given = ArrayList<String>()
            for ((i, step) in sequence.getValue("steps").jsonArray.map { it.jsonObject }.withIndex()) {
                val id = "${sequence.string("id")}#$i"
                for ((name, body) in step.getValue("files").jsonObject) if (body is JsonNull) files.remove(name) else files[name] = body.jsonPrimitive.content.toByteArray()
                val updater = TrustedRootUpdater(Server { files }, store, repository)
                var json = ""
                val answer = try {
                    val updated = updater.update(now)
                    json = updated.json
                    assertEquals(step.getValue("skipped").jsonArray.map { it.jsonPrimitive.content }, updated.trustedRoot.skippedEntries.map { "${it.kind.code} ${it.url}" }, id)
                    "accepted"
                } catch (e: TrustedRootUpdateException) {
                    "${e.reason.code} ${e.file}"
                }
                given.add(json)
                assertEquals(step.string("answer"), answer, id)
                assertEquals(given.getOrNull(step.getValue("last_good").jsonPrimitive.int), updater.lastGood(now)?.json, "$id: the last good root")
                assertEquals(step.getValue("last_good_withdrawn").jsonPrimitive.boolean, updater.isLastGoodWithdrawn(), "$id: withdrawn")
            }
        }
    }

    @Test fun anUpdateFollowsTheRepository() = runBlocking<Unit> {
        for (consistent in listOf(true, false)) for (hashes in listOf(true, false)) {
            val repo = Repo { this.consistent = consistent; this.hashes = hashes }
            val client = Client(repo)
            assertNull(client.lastGood())
            assertEquals(String(repo.trustedRoot), client.update().json)
            repo.trustedRoot += ' '.code.toByte()
            for (role in listOf("targets", "snapshot", "timestamp")) repo.version[role] = 2
            repo.publish()
            val updated = client.update()
            assertTrue(updated.json == String(repo.trustedRoot) && updated.expiration == repo.expires["timestamp"])
            assertEquals(String(repo.trustedRoot), client.lastGood()?.json)
        }
    }

    @Test fun everyRootIsSignedByTheOneBeforeAndByItself() = runBlocking<Unit> {
        for ((reason, change) in listOf<Pair<Failure?, Repo.(old: Key) -> Unit>>(
            null to {},
            Failure.SIGNATURES_INSUFFICIENT to { signers["root"] = keys.getValue("root") },
            Failure.SIGNATURES_INSUFFICIENT to { signers["root"] = listOf(it) },
            Failure.VERSION_INVALID to { version["root"] = 3 }, Failure.VERSION_INVALID to { version["root"] = 1 },
        )) {
            val repo = Repo()
            val client = Client(repo)
            client.update()
            repo.rotateRoot(change)
            if (reason != null) {
                assertFails(reason, "2.root.json") { client.update() }
                assertEquals(String(repo.trustedRoot), client.lastGood()?.json, "$reason")
            } else {
                client.update()
                repo.version["root"] = 3
                repo.signers.remove("root")
                repo.files["3.root.json"] = repo.root()
                client.update()
            }
        }
    }

    @Test fun aFilePastItsTimeIsRefused() = runBlocking<Unit> {
        for (role in listOf("root", "timestamp", "snapshot", "targets")) {
            Client(Repo { expires[role] = now }).update()
            assertFails(Failure.METADATA_EXPIRED, if (role == "root" || role == "timestamp") "$role.json" else "1.$role.json") { Client(Repo { expires[role] = now.minusSeconds(1) }).update() }
        }
        val repo = Repo { expires["root"] = now.minusSeconds(1) }
        repo.expires["root"] = now.plusSeconds(1)
        repo.version["root"] = 2
        repo.files["2.root.json"] = repo.root()
        Client(repo).update()
    }

    @Test fun nothingGoesBack() = runBlocking<Unit> {
        suspend fun after(first: Repo.() -> Unit = {}, change: Repo.() -> Unit): Client {
            val repo = Repo {
                for (role in listOf("targets", "snapshot", "timestamp")) version[role] = 5
                first()
            }
            val client = Client(repo)
            client.update()
            repo.change()
            repo.publish()
            return client
        }
        assertFails(Failure.VERSION_INVALID, "timestamp.json") { after { version["timestamp"] = 4 }.update() }
        assertFails(Failure.VERSION_INVALID, "timestamp.json") { after { version["timestamp"] = 6; version["snapshot"] = 4 }.update() }
        assertFails(Failure.VERSION_INVALID, "6.snapshot.json") { after { version["timestamp"] = 6; version["snapshot"] = 6; version["targets"] = 4 }.update() }
        val extra: Repo.() -> Unit = { extraMeta["other.json"] = JsonObject(mapOf("version" to JsonPrimitive(3))) }
        assertFails(Failure.VERSION_INVALID, "6.snapshot.json") {
            after(extra) { version["timestamp"] = 6; version["snapshot"] = 6; extraMeta["other.json"] = JsonObject(mapOf("version" to JsonPrimitive(2))) }.update()
        }
        assertFails(Failure.VERSION_INVALID, "6.snapshot.json") { after(extra) { version["timestamp"] = 6; version["snapshot"] = 6; extraMeta.clear() }.update() }
        assertFails(Failure.CONTENT_MISMATCH, "snapshot.json") { after({ hashes = true }) { version["timestamp"] = 6; extra() }.update() }
        val client = after({ expires["timestamp"] = now.plusSeconds(10) }) { version["timestamp"] = 4; expires["timestamp"] = now.plusSeconds(1000) }
        assertFails(Failure.VERSION_INVALID, "timestamp.json") { client.updater.update(now.plusSeconds(20)) }
        after {
            for (role in listOf("targets", "snapshot", "timestamp")) version[role] = 1
            for (role in listOf("snapshot", "timestamp")) keys[role] = listOf(Key())
            version["root"] = 2
            files["2.root.json"] = root()
        }.update()
    }

    @Test fun aFileIsTheOneNamed() = runBlocking<Unit> {
        suspend fun broken(change: Repo.() -> Unit) = Client(Repo { hashes = true }.apply(change)).update()
        val hash = Repo().targetHash
        val size = Repo().trustedRoot.size
        val target = "targets/$hash.trusted_root.json"
        for ((name, file) in listOf("1.snapshot.json" to "1.snapshot.json", "1.targets.json" to "1.targets.json", target to "trusted_root.json")) {
            assertFails(Failure.CONTENT_MISMATCH, file) { broken { files[name] = files.getValue(name).copyOf().also { it[0] = 0 } } }
            assertFails(Failure.FILE_TOO_LARGE, name) { broken { files[name] = files.getValue(name) + 0x20 } }
            assertFails(Failure.FILE_MISSING, name) { broken { files.remove(name) } }
        }
        assertFails(Failure.FILE_MISSING, "timestamp.json") { broken { files.remove("timestamp.json") } }
        for (role in listOf("snapshot", "targets")) assertFails(Failure.VERSION_INVALID, "2.$role.json") {
            broken {
                hashes = false
                named[role] = 2
                publish()
                files["2.$role.json"] = files.getValue("1.$role.json")
            }
        }
        for ((description, reason, file) in listOf(
            Triple("""{"length":3,"hashes":{"sha256":"$hash"}}""", Failure.FILE_TOO_LARGE, target),
            Triple("""{"length":${size + 1},"hashes":{"sha256":"$hash"}}""", Failure.CONTENT_MISMATCH, "trusted_root.json"),
            Triple("""{"length":$size,"hashes":{"sha256":"$hash","md5":"00"}}""", Failure.CONTENT_MISMATCH, "trusted_root.json"),
            Triple("""{"length":$size,"hashes":{}}""", Failure.METADATA_INVALID, "1.targets.json"), Triple("""{"hashes":{"sha256":"$hash"}}""", Failure.METADATA_INVALID, "1.targets.json"),
            Triple("""{"length":${(1 shl 20) + 1},"hashes":{"sha256":"$hash"}}""", Failure.FILE_TOO_LARGE, "trusted_root.json"),
        )) assertFails(reason, file) { broken { this.target = Json.parseToJsonElement(description); publish() } }
        assertFails(Failure.FILE_MISSING, "trusted_root.json") { broken { targetName = "another.json"; publish() } }
        assertFails(Failure.TRUSTED_ROOT_INVALID, "trusted_root.json") { broken { trustedRoot = "{}".toByteArray(); publish() } }
    }

    @Test fun aFileHasAsManySignersAsItsRootDemands() = runBlocking<Unit> {
        val a = Key()
        val b = Key()
        val stranger = Key()
        for ((signing, enough) in listOf(listOf(a, b) to true, listOf(a) to false, listOf(a, stranger) to false, emptyList<Key>() to false)) {
            val repo = Repo { keys["timestamp"] = listOf(a, b); threshold["timestamp"] = 2; signers["timestamp"] = signing }
            if (enough) Client(repo).update() else assertFails(Failure.SIGNATURES_INSUFFICIENT, "timestamp.json") { Client(repo).update() }
        }
        assertFails(Failure.SIGNATURES_INSUFFICIENT, "timestamp.json") { Client(Repo { keys["timestamp"] = listOf(a, a.with(id = "another name")); threshold["timestamp"] = 2 }).update() }
        for ((reason, change) in listOf<Pair<Failure, (Pair<String, String>) -> List<Pair<String, String>>>>(
            Failure.SIGNATURES_INSUFFICIENT to { listOf(it.first to a.sign(byteArrayOf(1, 2, 3))) }, Failure.SIGNATURES_INSUFFICIENT to { listOf(it.first to "") },
            Failure.METADATA_INVALID to { listOf(it, it) }, Failure.METADATA_INVALID to { listOf(it.first to "xy") },
        )) assertFails(reason, "timestamp.json") { Client(Repo { keys["timestamp"] = listOf(a); changeSignatures = { role, all -> if (role == "timestamp") change(all[0]) else all } }).update() }
        for ((type, scheme) in listOf("rsa" to "rsassa-pss-sha256", "ecdsa" to "ecdsa-sha2-nistp384", "ecdsa" to "ecdsa-sha2-nistp224", "ed25519" to "ed25519")) {
            assertFails(Failure.METADATA_INVALID, "timestamp.json") { Client(Repo { keys["timestamp"] = listOf(a.with(type = type, scheme = scheme)) }).update() }
        }
        assertFails(Failure.METADATA_INVALID, "timestamp.json") { Client(Repo { threshold["timestamp"] = 0 }).update() }
    }

    @Test fun metadataIsReadStrictly() = runBlocking<Unit> {
        fun json(text: String) = Json.parseToJsonElement(text)
        fun set(name: String, value: String?): (MutableMap<String, JsonElement>) -> Unit = { if (value == null) it.remove(name) else it[name] = json(value) }
        fun beside(name: String): (MutableMap<String, JsonElement>) -> Unit = { it[name] = JsonObject(it.getValue(name).jsonObject + ("other" to JsonPrimitive(1))) }
        fun without(name: String, member: String): (MutableMap<String, JsonElement>) -> Unit = { it[name] = JsonObject(it.getValue(name).jsonObject - member) }
        for ((file, change) in listOf(
            "timestamp" to set("_type", "\"snapshot\""), "timestamp" to set("spec_version", "\"2.0\""), "timestamp" to set("spec_version", "\"1\""), "timestamp" to set("spec_version", "\"1.x\""), "timestamp" to set("spec_version", "\"10.0\""), "timestamp" to set("version", "0"), "timestamp" to set("version", "\"1\""),
            "timestamp" to set("expires", "\"2099-01-01\""), "timestamp" to set("expires", "\"2099-01-01T00:00:00.5Z\""), "timestamp" to set("expires", null), "timestamp" to set("meta", "{}"), "timestamp" to set("odd", "1.5"),
            "timestamp" to beside("meta"), "1.snapshot" to set("meta", """{"targets.json":{"version":1},"other.json":{"version":"1"}}"""),
            "1.snapshot" to set("meta", """{"targets.json":{"version":1},"other.json":{}}"""), "1.snapshot" to set("meta", """{"targets.json":{"version":1,"length":0}}"""),
            "1.snapshot" to set("meta", """{"targets.json":{"version":1,"hashes":{}}}"""), "1.snapshot" to set("meta", """{"targets.json":{"version":1,"hashes":{"sha256":"AB"}}}"""),
            "1.targets" to set("targets", null), "1.targets" to beside("targets"),
            "1.targets" to set("delegations", "1"), "1.targets" to set("delegations", """{"keys":{},"roles":[{"name":"a","keyids":[]}]}"""), "1.targets" to set("delegations", """{"keys":{"a":1},"roles":[]}"""),
            "1.targets" to set("delegations", """{"keys":{},"roles":[{"keyids":[],"threshold":1}]}"""), "2.root" to without("roles", "targets"),
            "2.root" to set("consistent_snapshot", null), "2.root" to beside("roles"), "2.root" to beside("keys"),
        )) {
            val repo = Repo()
            repo.changeSigned = { role, signed -> if (file.endsWith(role)) change(signed) }
            repo.version["root"] = 2
            repo.files["2.root.json"] = repo.root()
            repo.publish()
            assertFails(Failure.METADATA_INVALID, "$file.json") { Client(repo).update() }
        }
        for (change in listOf<(String) -> String>({ it.replace("\"signatures\"", "\"signatures\":[],\"signatures\"") }, { it.replace("\"signed\"", "\"signed\":{},\"signed\"") }, { it + "x" })) {
            assertFails(Failure.METADATA_INVALID, "timestamp.json") { Client(Repo().apply { files["timestamp.json"] = change(String(files.getValue("timestamp.json"))).toByteArray() }).update() }
        }
    }

    @Test fun canonicalJsonIsTheOneThatIsSigned() {
        fun canonical(text: String) = StrictJson.parse(Utf8.encode(text))?.let(CanonicalJson::encode)?.let { String(it) }
        assertEquals(
            "{\"B\":{},\"a\\\"\\\\\n\u00e9\u2028/\":\"\u0001\\\"\",\"b\":[1,-2,null,true]}",
            canonical(" { \"b\" : [ 1 , -2, null ,true], \"a\\\"\\\\\\n\\u00e9\\u2028/\" : \"\\u0001\\\"\" , \"B\":{} } "),
        )
        assertEquals("{\"\uFFFD\":2,\"\uD83D\uDE00\":1}", canonical("{\"\\ud83d\\ude00\":1,\"\\ufffd\":2}"))
        for (text in listOf("1.5", "1e2", "1.0", "-0", "9223372036854775808")) assertNull(canonical("[$text]"), text)
        assertEquals("[9223372036854775807,-9223372036854775808]", canonical("[9223372036854775807,-9223372036854775808]"))
    }

    @Test fun aFailureKeepsTheLastGoodRootAndSaysWhatFailed() = runBlocking<Unit> {
        val repo = Repo()
        val client = Client(repo)
        val good = client.update()
        val offline = IOException("offline")
        client.server.failure = offline
        assertSame(offline, assertFails(Failure.TRANSPORT_FAILED, "2.root.json") { client.update() }.cause)
        assertEquals(good.json, client.lastGood()?.json)
        client.server.failure = CancellationException()
        assertFailsWith<CancellationException> { client.update() }
        client.server.failure = null
        repo.rotateRoot {}
        repo.files.remove("timestamp.json")
        assertFails(Failure.FILE_MISSING, "timestamp.json") { client.update() }
        assertEquals(good.json, client.lastGood()?.json)
        client.server.asked.clear()
        repo.publish()
        client.update()
        assertTrue(client.server.asked.first().endsWith("/3.root.json"))
    }

    @Test fun updatesOfOneStoreRunOneAtATime() = runBlocking<Unit> {
        val repo = Repo()
        val store = Memory()
        val held = CompletableDeferred<Unit>()
        val opened = CompletableDeferred<Unit>()
        val transport = TrustedRootTransport { url, _ ->
            val name = url.substringAfter("//").substringAfter('/')
            if (name == "1.snapshot.json" && held.complete(Unit)) opened.await()
            repo.files[name]
        }
        fun updater(url: String = "https://TURNS.example.test:443") = TrustedRootUpdater(transport, store, TrustedRootRepository(url, repo.files.getValue("1.root.json")))
        val older = async { updater("https://turns.example.test").update(now) }
        held.await()
        for (role in listOf("targets", "snapshot", "timestamp")) repo.version[role] = 2
        repo.trustedRoot += ' '.code.toByte()
        repo.publish()
        val newer = async { updater().update(now) }
        var wasRun = false
        val given = async { TrustedRootUpdater({ _, _ -> wasRun = true; null }, store).update(now) }
        delay(200)
        given.cancel()
        withTimeout(5_000) { given.join() }
        assertTrue(!opened.isCompleted)
        opened.complete(Unit)
        older.await()
        assertEquals(String(repo.trustedRoot), newer.await().json)
        assertContentEquals(repo.files["timestamp.json"], TrustedRootUpdater.State.decode(store.state).timestamp)
        assertEquals(String(repo.trustedRoot), updater().lastGood(now)?.json)
        assertTrue(!wasRun, "the one given up was run")
        repo.files.remove("timestamp.json")
        repeat(2) { assertFails(Failure.FILE_MISSING, "timestamp.json") { updater().update(now) } }
    }

    @Test fun aStoreIsNotBelieved() = runBlocking<Unit> {
        val repo = Repo()
        val client = Client(repo)
        val stranger = Client(Repo { trustedRoot += ' '.code.toByte() })
        val good = client.update()
        stranger.update()
        val saved = client.store.state!!
        for (state in listOf(stranger.store.state!!, "{}".toByteArray(), "not a state".toByteArray(), ByteArray(0), saved.copyOf(saved.size / 2))) {
            client.store.state = state
            assertNull(client.lastGood())
            assertEquals(good.json, client.update().json)
        }
        var state = TrustedRootUpdater.State.decode(saved)
        state.good = state.good!!.let { TrustedRootUpdater.State.Good(it.timestamp, it.snapshot, it.targets, it.trustedRoot + 0x20) }
        client.store.state = state.encoded()
        assertNull(client.lastGood())
        client.store.state = saved
        repo.trustedRoot = "{\"mediaType\":\"application/vnd.dev.sigstore.trustedroot+json;version=0.1\"}".toByteArray()
        for (role in listOf("targets", "snapshot", "timestamp")) repo.version[role] = 2
        repo.publish()
        assertFails(Failure.TRUSTED_ROOT_INVALID, "trusted_root.json") { client.update() }
        assertEquals(good.json, client.lastGood()?.json)
        state = TrustedRootUpdater.State.decode(client.store.state)
        state.good = TrustedRootUpdater.State.Good(state.timestamp!!, state.snapshot!!, state.targets!!, repo.trustedRoot)
        client.store.state = state.encoded()
        assertNull(client.lastGood())
        client.store.state = saved
        repo.keys["targets"] = listOf(Key())
        repo.version["root"] = 2
        repo.files["2.root.json"] = repo.root()
        repo.files.remove("timestamp.json")
        assertFails(Failure.FILE_MISSING, "timestamp.json") { client.update() }
        assertTrue(client.updater.isLastGoodWithdrawn())
        state = TrustedRootUpdater.State.decode(client.store.state)
        state.good = state.good!!.let { TrustedRootUpdater.State.Good(it.timestamp, it.snapshot, it.targets, it.trustedRoot + 0x20) }
        client.store.state = state.encoded()
        assertTrue(!client.updater.isLastGoodWithdrawn())
        val full = IOException("full")
        client.store.failure = full
        assertSame(full, assertFails(Failure.STORE_FAILED, "") { client.update() }.cause)
        assertSame(full, assertFails(Failure.STORE_FAILED, "") { client.lastGood() }.cause)
    }

    @Test fun aBodyLongerThanItMayBeIsRefused() = runBlocking<Unit> {
        for ((name, limit) in listOf("2.root.json" to 512_000, "timestamp.json" to 16_384, "1.snapshot.json" to 2_000_000, "1.targets.json" to 5_000_000)) {
            val client = Client(Repo().apply { files[name] = ByteArray(limit + 1) })
            assertFails(Failure.FILE_TOO_LARGE, name) { client.update() }
            assertEquals(limit, client.server.limits[name])
        }
        val repo = Repo { hashes = true }
        val client = Client(repo)
        client.update()
        assertEquals(repo.files.getValue("1.snapshot.json").size, client.server.limits["1.snapshot.json"])
    }

    /** Publishes new root metadata with new keys for `roles`, and takes the timestamp away, so that an update stops halfway. */
    private fun Repo.rotateHalfway(vararg roles: String) {
        for (role in roles) keys[role] = listOf(Key())
        version["root"] = 2
        files["2.root.json"] = root()
        files.remove("timestamp.json")
    }

    private fun Repo.finish() {
        for (role in listOf("targets", "snapshot", "timestamp")) version[role] = 2
        publish()
    }

    private fun Client.keeper() = TrustedRootKeeper(
        repository, server, store, BuiltInTrustedRoot(BuiltInTrustedRoot.sigstore.trustedRoot, TrustedRootVersion(1, 0)),
        TrustedRootKeeper.Limits(wait = 120.seconds, store = 120.seconds, storeInUpdate = 120.seconds),
    )

    private suspend fun TrustedRootKeeper.used(at: Instant, refusal: BundleRefusal? = null, checked: ArrayList<String> = ArrayList()): String = withRoot(at) { root ->
        val name = "${root.source.code} ${root.version.root}.${root.version.targets}${if (root.isStale) " stale" else ""}"
        checked.add(name)
        if (refusal != null) throw BundleRefusedException(refusal)
        name
    }

    @Test fun newKeysForTheTimestampKeepTheLastGoodRootAndCallItStale() = runBlocking<Unit> {
        val repo = Repo { expires["timestamp"] = now.plusSeconds(60 * 86400) }
        val client = Client(repo)
        val keeper = client.keeper()
        assertEquals("updated 1.1", keeper.used(now))
        repo.rotateHalfway("timestamp", "snapshot")
        val checked = ArrayList<String>()
        assertEquals(BundleRefusal.CERTIFICATE_UNTRUSTED, assertFailsWith<BundleRefusedException> { keeper.used(now.plusSeconds(7200), BundleRefusal.CERTIFICATE_UNTRUSTED, checked) }.refusal)
        assertEquals(listOf("updated 1.1"), checked, "a bundle the good root refuses is not checked again under the older one")
        assertEquals("updated 1.1 stale", keeper.used(now.plusSeconds(7200)))
        assertTrue(client.lastGood() == null && client.updater.isLastGoodWithdrawn())
        repo.finish()
        assertEquals("updated 2.2", keeper.used(now.plusSeconds(8 * 86400)))
    }

    @Test fun newKeysForTheTargetsLeaveNoRootUntilTheUpdateIsDone() = runBlocking<Unit> {
        val repo = Repo { expires["timestamp"] = now.plusSeconds(60 * 86400) }
        val client = Client(repo)
        val keeper = client.keeper()
        assertEquals("updated 1.1", keeper.used(now))
        repo.rotateHalfway("targets")
        val checked = ArrayList<String>()
        val later = now.plusSeconds(7200)
        assertFails(Failure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json") { keeper.used(later, BundleRefusal.CERTIFICATE_UNTRUSTED, checked) }
        assertEquals(listOf("updated 1.1"), checked)
        client.server.asked.clear()
        assertFails(Failure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json") { keeper.used(later.plusSeconds(59)) }
        client.store.failure = IOException("locked")
        assertFails(Failure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json") { keeper.used(later.plusSeconds(59)) }
        client.store.failure = null
        assertTrue(client.server.asked.isEmpty())
        assertFails(Failure.TRUSTED_ROOT_WITHDRAWN, "trusted_root.json") { keeper.used(later.plusSeconds(60)) }
        assertEquals(listOf("3.root.json", "timestamp.json"), client.server.asked.map { it.substringAfterLast('/') })
        assertTrue(client.lastGood() == null && client.updater.isLastGoodWithdrawn())
        repo.finish()
        assertEquals("updated 2.2", keeper.used(later.plusSeconds(120)))
    }

    @Test fun aRefusedBundleIsNotCheckedAgainUnderAnOlderRootWhenTheStoreForgets() = runBlocking<Unit> {
        val client = Client(Repo { expires["timestamp"] = now.plusSeconds(60 * 86400) })
        val keeper = client.keeper()
        assertEquals("updated 1.1", keeper.used(now))
        client.server.failure = IOException("offline")
        val checked = ArrayList<String>()
        assertFailsWith<BundleRefusedException> {
            keeper.withRoot(now.plusSeconds(7200)) { root ->
                checked.add(root.source.code)
                client.store.state = null
                throw BundleRefusedException(BundleRefusal.LOG_UNKNOWN)
            }
        }
        assertEquals(listOf("updated"), checked)
    }

    private inline fun assertFails(failure: Failure, file: String, step: () -> Unit): TrustedRootUpdateException {
        val error = assertFailsWith<TrustedRootUpdateException>("$failure at $file") { step() }
        assertEquals("$failure at $file", "${error.reason} at ${error.file}")
        return error
    }

    private class Server(private val files: () -> Map<String, ByteArray>) : TrustedRootTransport {
        var failure: Exception? = null
        val asked = ArrayList<String>()
        val limits = HashMap<String, Int>()
        override suspend fun contents(url: String, limit: Int): ByteArray? {
            asked.add(url)
            val name = url.substringAfter("//").substringAfter('/')
            limits[name] = limit
            failure?.let { throw it }
            return files()[name]
        }
    }

    private class Memory(override val name: String = java.util.UUID.randomUUID().toString()) : TrustedRootStore {
        var state: ByteArray? = null
        var failure: Exception? = null
        override suspend fun load(): ByteArray? = failure?.let { throw it } ?: state
        override suspend fun save(state: ByteArray) {
            failure?.let { throw it }
            this.state = state
        }
    }

    private inner class Client(repo: Repo) {
        val server = Server { repo.files }
        val store = Memory()
        val repository = TrustedRootRepository("https://tuf.example.test/", repo.files.getValue("1.root.json"))
        val updater = TrustedRootUpdater(server, store, repository)
        suspend fun update(): UpdatedTrustedRoot = updater.update(now)
        suspend fun lastGood(): UpdatedTrustedRoot? = updater.lastGood(now)
    }

    private class Key private constructor(val id: String, private val type: String, private val scheme: String, private val pair: java.security.KeyPair) {
        constructor() : this(java.util.UUID.randomUUID().toString(), "ecdsa", "ecdsa-sha2-nistp256", KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair())
        fun with(id: String = this.id, type: String = this.type, scheme: String = this.scheme) = Key(id, type, scheme, pair)
        val json: JsonObject get() = buildJsonObject {
            put("keytype", type)
            put("scheme", scheme)
            putJsonObject("keyval") { put("public", "-----BEGIN PUBLIC KEY-----\n${Base64.getMimeEncoder(64, byteArrayOf(10)).encodeToString(pair.public.encoded)}\n-----END PUBLIC KEY-----\n") }
        }
        fun sign(bytes: ByteArray): String = Hex.encode(Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(bytes); sign() })
    }

    private inner class Repo(change: Repo.() -> Unit = {}) {
        val keys = roles.associateWithTo(HashMap()) { listOf(Key()) }
        val threshold = roles.associateWithTo(HashMap()) { 1 }
        val signers = HashMap<String, List<Key>>()
        val version = roles.associateWithTo(HashMap()) { 1 }
        val named = HashMap<String, Int>()
        val expires = hashMapOf("root" to 300L, "timestamp" to 3L, "snapshot" to 200L, "targets" to 100L).mapValuesTo(HashMap()) { now.plusSeconds(it.value * 86400) }
        var consistent = true
        var hashes = false
        var trustedRoot = Fixtures.bytes(Fixtures.MADE + "trusted-root.json")
        var targetName = "trusted_root.json"
        var target: JsonElement? = null
        val extraMeta = HashMap<String, JsonElement>()
        val files = HashMap<String, ByteArray>()
        var changeSigned: (String, MutableMap<String, JsonElement>) -> Unit = { _, _ -> }
        var changeSignatures: (String, List<Pair<String, String>>) -> List<Pair<String, String>> = { _, all -> all }
        val targetHash: String get() = Hex.encode(Bytes.sha256(trustedRoot))
        init {
            change()
            files["1.root.json"] = root()
            publish()
        }
        fun rotateRoot(change: Repo.(old: Key) -> Unit) {
            val old = keys.getValue("root")[0]
            keys["root"] = listOf(Key())
            signers["root"] = keys.getValue("root") + old
            version["root"] = 2
            change(old)
            files["2.root.json"] = root()
        }
        fun root(): ByteArray = file("root", buildJsonObject {
            putJsonObject("keys") { for (key in keys.values.flatten()) put(key.id, key.json) }
            putJsonObject("roles") { for (role in roles) putJsonObject(role) { putJsonArray("keyids") { for (key in keys.getValue(role)) add(key.id) }; put("threshold", threshold.getValue(role)) } }
            put("consistent_snapshot", consistent)
        })
        fun publish() {
            fun name(role: String) = if (consistent) "${version[role]}.$role.json" else "$role.json"
            files["targets/${if (consistent) "$targetHash." else ""}trusted_root.json"] = trustedRoot
            val targets = file("targets", buildJsonObject {
                putJsonObject("targets") { put(targetName, target ?: Json.parseToJsonElement("""{"length":${trustedRoot.size},"hashes":{"sha256":"$targetHash"}}""")) }
            })
            val snapshot = file("snapshot", buildJsonObject { put("meta", JsonObject(extraMeta + ("targets.json" to describe("targets", targets)))) })
            files[name("targets")] = targets
            files[name("snapshot")] = snapshot
            files["timestamp.json"] = file("timestamp", buildJsonObject { putJsonObject("meta") { put("snapshot.json", describe("snapshot", snapshot)) } })
        }
        private fun describe(role: String, file: ByteArray): JsonObject = buildJsonObject {
            put("version", named[role] ?: version.getValue(role))
            if (hashes) {
                put("length", file.size)
                putJsonObject("hashes") { put("sha512", Hex.encode(Bytes.sha512(file))); put("sha256", Hex.encode(Bytes.sha256(file))) }
            }
        }
        private fun file(role: String, content: JsonObject): ByteArray {
            val signed = content.toMutableMap()
            signed += mapOf("_type" to JsonPrimitive(role), "spec_version" to JsonPrimitive("1.0.31"), "version" to JsonPrimitive(version[role]), "expires" to JsonPrimitive(expires[role].toString()))
            changeSigned(role, signed)
            val text = JsonObject(signed).toString()
            val payload = CanonicalJson.encode(StrictJson.parse(Utf8.encode(text))!!) ?: ByteArray(0)
            val signatures = changeSignatures(role, (signers[role] ?: keys.getValue(role)).map { it.id to it.sign(payload) })
            return """{"signatures":${buildJsonArray { for ((id, sig) in signatures) add(buildJsonObject { put("keyid", id); put("sig", sig) }) }},"signed":$text}""".toByteArray()
        }
    }

    private companion object {
        val roles = listOf("root", "timestamp", "snapshot", "targets")
    }
}

class TrustedRootKeeperTest {
    private val shared = Fixtures.json("test-fixtures/mobile/derived/sigstore-updates/keeper-cases.json")
    private val now = Instant.ofEpochSecond(shared.getValue("now").jsonPrimitive.long)
    private val histories = shared.getValue("histories").jsonArray.map { it.jsonObject }

    @Test fun theBuiltInRootIsTheOneItsVersionsName() = runBlocking<Unit> {
        val recorded = "test-fixtures/mobile/sigstore-root-signing/"
        assertEquals(BuiltInRoot.SHA256, Hex.encode(Bytes.sha256(TrustedRoot.builtInJson)))
        assertContentEquals(Fixtures.bytes(recorded + "targets/${BuiltInRoot.SHA256}.trusted_root.json"), TrustedRoot.builtInJson)
        assertContentEquals(Fixtures.bytes(Fixtures.RECORDED + "trusted-root.json"), TrustedRoot.builtInJson)
        assertEquals(BuiltInRoot.version.root, TrustedMetadata(StartingRoot.json, 0).root.version)
        val names = listOf("16.root.json", "timestamp.json", "166.snapshot.json", "14.targets.json", "targets/${BuiltInRoot.SHA256}.trusted_root.json")
        val repository = Repository(names.associateWith { Fixtures.bytes(recorded + it) })
        val used = TrustedRootKeeper(TrustedRootRepository.SIGSTORE, repository, Store(), BuiltInTrustedRoot.sigstore, patient).withRoot(Instant.ofEpochSecond(1_798_110_000)) { it }
        assertEquals(BuiltInRoot.version, used.version)
        assertTrue(used.source == CurrentTrustedRoot.Source.UPDATED && !used.isStale)
        assertEquals(5, repository.asked.size)
    }

    @Test fun sharedHistoriesGetTheSharedAnswers() = runBlocking<Unit> {
        assertEquals(23, histories.size)
        for (history in histories) {
            val store = Store()
            val repository = Repository(emptyMap())
            val steps = history.getValue("steps").jsonArray.map { it.jsonObject }
            val hangs = steps.any { it.text("store") in setOf("hangs", "stuck") }
            val limits = if (hangs) TrustedRootKeeper.Limits(wait = 120.seconds, store = 120.seconds, storeInUpdate = 3.seconds) else patient
            var starting = ByteArray(0)
            var builtIn = TrustedRootVersion(0, 0)
            var keeper: TrustedRootKeeper? = null
            for ((i, step) in steps.withIndex()) {
                val id = "${history.text("id")}#$i"
                for ((name, body) in step.getValue("files").jsonObject) {
                    if (body is JsonNull) repository.files.remove(name) else repository.files[name] = body.jsonPrimitive.content.toByteArray()
                }
                repository.isOffline = step.getValue("is_offline").jsonPrimitive.boolean
                store.mode = Store.Mode.valueOf(step.text("store").uppercase())
                step.text("starting").let { if (it.isNotEmpty()) starting = it.toByteArray() }
                step.getValue("built_in").let { if (it !is JsonNull) builtIn = TrustedRootVersion(it.jsonArray[0].jsonPrimitive.long, it.jsonArray[1].jsonPrimitive.long) }
                if (step.getValue("launch").jsonPrimitive.boolean) keeper = keeper(repository, store, starting, builtIn, limits)
                val needs = step.text("needs")
                val refusal = BundleRefusal.entries.firstOrNull { it.code == step.text("refusal") }
                val used = ArrayList<CurrentTrustedRoot>()
                val verified = try {
                    keeper!!.withRoot(now.plusMillis((step.getValue("hours").jsonPrimitive.double * 3_600_000).toLong())) { root ->
                        used.add(root)
                        if (needs.isNotEmpty() && needs != name(root)) throw BundleRefusedException(refusal!!)
                    }
                    true
                } catch (e: BundleRefusedException) {
                    assertEquals(refusal, e.refusal, id)
                    false
                } catch (e: TrustedRootUpdateException) {
                    assertEquals(step.text("refusal"), e.reason.code, id)
                    false
                }
                assertEquals(step.getValue("asked").jsonArray.map { it.jsonPrimitive.content }, repository.asked.toList(), "$id: asked")
                repository.asked.clear()
                assertEquals(step.text("used"), used.lastOrNull()?.let(::name).orEmpty(), "$id: used")
                assertEquals(step.getValue("is_stale").jsonPrimitive.boolean, used.lastOrNull()?.isStale ?: false, "$id: stale")
                assertEquals(step.getValue("is_store_failing").jsonPrimitive.boolean, used.lastOrNull()?.isStoreFailing ?: false, "$id: store")
                assertEquals(step.getValue("checks").jsonPrimitive.int, used.size, "$id: checks")
                assertEquals(step.getValue("verified").jsonPrimitive.boolean, verified, "$id: verified")
            }
        }
    }

    @Test fun aCheckDoesNotWaitForASlowUpdateWhichServesTheNext() = runBlocking<Unit> {
        val repository = Repository(files)
        repository.gate = CompletableDeferred()
        val keeper = keeper(repository, Store(), limits = TrustedRootKeeper.Limits(wait = 4.seconds, store = 15.seconds))
        val first = measureTimedValue { used(keeper) }
        assertEquals("built_in 1.0", first.value)
        assertTrue(first.duration >= 3900.milliseconds && first.duration < 15.seconds, "$first")
        val second = measureTimedValue { used(keeper) }
        assertEquals("built_in 1.0", second.value)
        assertTrue(second.duration < 3500.milliseconds, "$second")
        assertEquals(listOf("2.root.json"), repository.asked.toList())
        repository.gate!!.complete(Unit)
        for (i in 0 until 1000) if (used(keeper) != "updated 1.1") delay(50)
        assertEquals("updated 1.1", used(keeper))
    }

    @Test fun aCheckThatIsCancelledLeavesTheUpdateRunning() = runBlocking<Unit> {
        val repository = Repository(files)
        repository.gate = CompletableDeferred()
        val keeper = keeper(repository, Store(), limits = TrustedRootKeeper.Limits(wait = 30.seconds))
        val check = async { runCatching { used(keeper) } }
        while (repository.asked.isEmpty()) delay(5)
        check.cancel()
        val took = kotlin.time.measureTime { check.join() }
        assertTrue(check.isCancelled && took < 15.seconds, "$took")
        repository.gate!!.complete(Unit)
        assertEquals("updated 1.1", used(keeper))
        assertEquals(5, repository.asked.size)
    }

    @Test fun checksAtOnceAskOnce() = runBlocking<Unit> {
        val repository = Repository(files)
        val keeper = keeper(repository, Store())
        assertEquals(setOf("updated 1.1"), List(20) { async(kotlinx.coroutines.Dispatchers.Default) { used(keeper) } }.awaitAll().toSet())
        assertEquals(5, repository.asked.size)
    }

    @Test fun aStoreThatHangsCostsOneCheckItsLimitAndTheNextNothing() = runBlocking<Unit> {
        val store = Store().apply { mode = Store.Mode.HANGS }
        val repository = Repository(files)
        val keeper = keeper(repository, store, limits = TrustedRootKeeper.Limits(wait = 120.seconds, store = 120.seconds, storeInUpdate = 4.seconds))
        val first = measureTimedValue { keeper.withRoot(now) { it } }
        assertEquals("built_in 1.0", name(first.value))
        assertTrue(first.value.isStoreFailing && first.duration >= 3900.milliseconds && first.duration < 15.seconds, "$first")
        val second = measureTimedValue { keeper.withRoot(now) { it } }
        assertTrue(second.value.isStoreFailing && second.duration < 3500.milliseconds, "$second")
        store.mode = Store.Mode.WORKS
        assertEquals("updated 1.1", used(keeper(repository, store)))
        val later = keeper.withRoot(now.plusSeconds(60)) { it }
        assertTrue(name(later) == "updated 1.1" && !later.isStoreFailing, "$later")
        store.gate.countDown()
    }

    @Test fun aStoreThatHangsAfterTheUpdateLeavesTheLastRoot() = runBlocking<Unit> {
        val store = Store()
        val keeper = keeper(Repository(files), store, limits = TrustedRootKeeper.Limits(wait = 120.seconds, store = 2.seconds, storeInUpdate = 120.seconds))
        assertEquals("updated 1.1", used(keeper))
        store.loadsLeft = 1
        val root = measureTimedValue { keeper.withRoot(now) { it } }
        assertTrue(name(root.value) == "updated 1.1" && root.value.isStoreFailing && root.duration < 15.seconds, "$root")
        store.gate.countDown()
    }

    @Test fun aTransportThatHangsEndsWithTheTimeLimitAndGivesTheTurnBack() = runBlocking<Unit> {
        val store = Store()
        val latch = CountDownLatch(1)
        val repository = TrustedRootRepository("https://histories.example.test", files.getValue("1.root.json"))
        val hanging = Repository(files).apply { gate = CompletableDeferred() }
        for (transport in listOf(hanging, TrustedRootTransport { _, _ -> latch.await(); null })) {
            val failed = measureTimedValue { assertFailsWith<TrustedRootUpdateException> { TrustedRootUpdater(transport, store, repository, 300.milliseconds).update(now) } }
            assertEquals("transport_failed: 2.root.json", failed.value.message)
            assertTrue(failed.duration < 15.seconds, "$failed")
        }
        val updated = TrustedRootUpdater(Repository(files), store, repository).update(now)
        assertEquals(String(files.entries.first { it.key.startsWith("targets/") }.value), updated.json)
        hanging.gate!!.complete(Unit)
        latch.countDown()
    }

    private val patient get() = TrustedRootKeeper.Limits(wait = 120.seconds, store = 120.seconds, storeInUpdate = 120.seconds)

    private val files: Map<String, ByteArray> =
        histories[0].getValue("steps").jsonArray[0].jsonObject.getValue("files").jsonObject.mapValues { it.value.jsonPrimitive.content.toByteArray() }

    private fun keeper(
        repository: Repository, store: Store, starting: ByteArray = files.getValue("1.root.json"), builtIn: TrustedRootVersion = TrustedRootVersion(1, 0),
        limits: TrustedRootKeeper.Limits = patient,
    ) = TrustedRootKeeper(
        TrustedRootRepository("https://histories.example.test", starting), repository, store, BuiltInTrustedRoot(BuiltInTrustedRoot.sigstore.trustedRoot, builtIn), limits,
    )

    private fun name(root: CurrentTrustedRoot) = "${root.source.code} ${root.version.root}.${root.version.targets}"
    private suspend fun used(keeper: TrustedRootKeeper): String = keeper.withRoot(now) { name(it) }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    private class Repository(files: Map<String, ByteArray>) : TrustedRootTransport {
        val files = HashMap(files)
        val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
        @Volatile var isOffline = false
        @Volatile var gate: CompletableDeferred<Unit>? = null
        override suspend fun contents(url: String, limit: Int): ByteArray? {
            val name = url.substringAfter("//").substringAfter('/')
            asked.add(if (name.startsWith("targets/")) name.substring("targets/".length + 65) else name)
            if (isOffline) throw IOException("offline")
            gate?.let { withContext(NonCancellable) { it.await() } }
            return files[name]
        }
    }

    private class Store : TrustedRootStore {
        enum class Mode { WORKS, LOSES, FULL, LOCKED, HANGS, STUCK }
        override val name = UUID.randomUUID().toString()
        val gate = CountDownLatch(1)
        @Volatile var mode = Mode.WORKS
        @Volatile var loadsLeft = Int.MAX_VALUE
        @Volatile private var state: ByteArray? = null
        override suspend fun load(): ByteArray? {
            if (mode == Mode.LOCKED) throw IOException("locked")
            if (mode == Mode.HANGS || loadsLeft-- <= 0) gate.await()
            return state
        }
        override suspend fun save(state: ByteArray) {
            if (mode == Mode.FULL || mode == Mode.LOCKED) throw IOException("full")
            if (mode == Mode.HANGS || mode == Mode.STUCK) return gate.await()
            if (mode != Mode.LOSES) this.state = state
        }
    }
}
