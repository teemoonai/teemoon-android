package ai.teemoon.app

import ai.teemoon.app.imaging.ImageCaps
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationService
import ai.teemoon.confidential.DcapOutcome
import ai.teemoon.confidential.DcapVerifier
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.E2EEEnvelope
import ai.teemoon.confidential.ReferencePeer
import ai.teemoon.confidential.E2EEV4Session
import ai.teemoon.confidential.E2EEV4
import ai.teemoon.confidential.E2EESuite
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.Ed25519ToX25519
import ai.teemoon.confidential.GatewayTLSBinding
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.NearSdkNvidia
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.SnpAuth
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.TrustVerdict
import ai.teemoon.confidential.NearEncryption
import ai.teemoon.confidential.XChaChaPoly
import ai.near.inference.verifier.VerifierModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * 1.2.2: the public docs' security claims, each tied to the code constant or fact that backs it. Overstated or
 * wrong security copy is a security bug here (SECURITY.md), and the 1.2.1 inventory found the docs had drifted from the code
 * (an older E2EE version, "ordinary TLS" for a pinned chat, an algorithm list missing what the app runs). Each test reads the
 * public file the claim is in and fails when the words and the code disagree; change both together.
 *
 * Public files: README.md, SECURITY.md, CHANGELOG.md (its draft section only: older sections are history) and
 * docs/ANDROID_NATIVE.md, which SECURITY.md cites for the gateway pin's limit.
 */
class DocsClaimsTest {
    private val repo = File("..").canonicalFile
    private fun doc(path: String) = File(repo, path).readText()
    private val readme by lazy { doc("README.md") }
    private val security by lazy { doc("SECURITY.md") }
    private val native by lazy { doc("docs/ANDROID_NATIVE.md") }
    /** CHANGELOG's newest section (the draft), up to the next release heading. */
    private val changelogDraft by lazy { doc("CHANGELOG.md").substringAfter("\n## ").substringBefore("\n## ") }
    private val publicDocs by lazy { mapOf("README.md" to readme, "SECURITY.md" to security, "CHANGELOG.md (draft)" to changelogDraft) }

    /** Production source of [module], main source set only: a claim backed by a test file isn't backed. */
    private fun mainSource(module: String, relative: String): String =
        File(repo, "$module/src/main/kotlin/ai/teemoon/$relative").readText()

    // -- E2EE version ---------------------------------------------------------------------------------------------------------------

    @Test fun `every E2EE version the docs name is the one a sealed send carries`() {
        val sent = ModelEnclave().peer().seal(CHAT_URL, CHAT).headers.getValue("X-Encryption-Version")
        assertEquals("production sends v4 (no v3 fallback since 1.1.2)", "4", sent)
        // "(v3)" and "version 4" too (security review, 2026-12-20): a version said either way is a version claim. "version 1.1.0" is
        // a release, not an envelope, so a version followed by a dot and digit is not read.
        val named = Regex("""(?i)E2EE v(\d+)|\bv(\d+) envelope|X-Encryption-Version:?\s*`?(\d+)|\(v(\d+)\)|\bversion (\d+)(?!\.\d|\d)""")
        var seen = 0
        publicDocs.forEach { (name, text) ->
            named.findAll(text).forEach { m ->
                seen++
                val v = m.groupValues.drop(1).first { it.isNotEmpty() }
                assertEquals("$name names E2EE v$v in \"${m.value}\", the app sends v$sent", sent, v)
            }
        }
        assertTrue("the README must name the version it sends", named.containsMatchIn(readme))
        assertTrue("a version claim was read", seen > 0)
    }

    @Test fun `the sealed request is one envelope, not per-field ephemerals`() {
        val sealed = ModelEnclave().peer().seal(CHAT_URL, CHAT)
        assertEquals(E2EEV4.VERSION, sealed.headers["X-Encryption-Version"])
        val body = String(sealed.body)
        assertTrue("one encrypted_request field carries the whole body", body.contains("\"encrypted_request\"") && !body.contains("\"messages\""))
        assertTrue("SECURITY says the request goes in one envelope", security.contains("E2EE v${E2EEV4.VERSION} envelope"))
        assertFalse("no public doc may describe per-field sealing as current", publicDocs.values.any { it.contains("per-field", ignoreCase = true) })
    }

    // -- what the seal does not give: forward secrecy -------------------------------------------------------------------------------

    @Test fun `the docs say the seal has no forward secrecy, because the model's static key alone opens the request and the reply`() {
        // Whoever later holds the model's long-lived private key, plus only what crossed the wire, recovers the request's secret: the
        // phone's half is the ephemeral public key at the front of encrypted_request (E2EEV4.sealChat: blob = eph_pub || box), and
        // the model's half is static. Nothing else secret goes into it, so a captured request opens later.
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val modelPub = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }
        val modelStaticX25519 = Ed25519ToX25519.privateKey(seed)
        val inner = JsonObject(mapOf("model" to JsonPrimitive("m"), "messages" to JsonPrimitive("captured"), "stream" to JsonPrimitive(true)))
        val sealed = E2EEV4.sealChat(inner, ReferencePeer(modelPub))
        val outer = Json.parseToJsonElement(String(sealed.body)).jsonObject
        val blob = outer.getValue("encrypted_request").jsonPrimitive.content.hexToBytes()
        val ephemeralPub = blob.copyOfRange(0, 32)
        val shared = ByteArray(32).also { assertTrue(X25519.calculateAgreement(modelStaticX25519, 0, ephemeralPub, 0, it, 0)) }
        assertArrayEquals("the request's secret, from the static key and the wire alone", sealed.session.sharedSecret, shared)
        // The request opens: the AAD is all wire data (the X-Client-Pub-Key header, the path, the clear model and stream fields).
        val replyKey = sealed.headers.getValue("X-Client-Pub-Key").hexToBytes()
        val aad = E2EEV4.requestAAD(E2EESuite.ED25519, replyKey, E2EEV4.CHAT_PATH, "m", true)
        val frame = XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), E2EEEnvelope.deriveKey(shared), aad)
        assertTrue("the captured request opens", String(frame).contains("captured"))
        // And the reply key follows: the reply's key is HKDF over that secret, the reply key (a header) and the request nonce, which
        // the opened frame carries (0x04 || unix_secs_u64 || nonce_16 || ...). An attacker's session opens a reply sealed for the phone.
        val nonce = frame.copyOfRange(9, 25)
        assertArrayEquals(sealed.session.requestNonce, nonce)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val replyJson = "{\"choices\":[]}".toByteArray()
        val padded = (ByteArray(4) { (replyJson.size ushr (24 - 8 * it)).toByte() } + replyJson).let { f ->
            f + ByteArray(E2EEV4.paddedLength(f.size, E2EEV4.RESPONSE_BLOCK) - f.size) }
        val real = sealed.session
        val replyBlob = salt + XChaChaPoly.seal(padded, E2EEV4.responseKey(real.sharedSecret, salt, real.suite, real.replyKey, real.requestNonce),
            aad = E2EEV4.responseAAD(real.suite, real.replyKey, real.requestNonce, salt, real.path, real.stream, E2EEV4.FrameKind.RESPONSE, 0, true)).combined
        val attacker = E2EEV4Session(E2EESuite.ED25519, replyKey, shared, nonce, E2EEV4.CHAT_PATH, true)
        assertArrayEquals("the captured reply opens too", replyJson, E2EEV4.openBlob(replyBlob, attacker, E2EEV4.FrameKind.RESPONSE, 0, true).first)
        assertTrue("SECURITY.md must say there is no forward secrecy", security.contains("no forward secrecy", ignoreCase = true))
    }

    private fun String.hexToBytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // -- chat TLS: pinned, not ordinary ---------------------------------------------------------------------------------------------

    @Test fun `the docs say the sealed chat is pinned, and the send path uses the pinned client`() {
        // Read from production source, not run: an OkHttpClient built here picks up the Android platform a Robolectric test earlier in
        // the same JVM left behind. The pin's runtime behaviour is NearWireTest's and OpenAiTransport's own suites'.
        val transport = mainSource("inference", "inference/OpenAiTransport.kt")
        assertTrue("sealed sends go on the pinned connection", transport.contains("wire.post(endpoint, headers, bodyToSend, gatewayPin,"))
        val gateway = mainSource("confidential", "confidential/GatewayTLS.kt")
        assertTrue("the connection's key is checked before the first byte", mainSource("confidential", "confidential/NearWire.kt").contains(".addNetworkInterceptor(departures)"))
        assertTrue("the pin comes only from a Bound binding", gateway.contains("if (attestation.gatewayTLSBinding != GatewayTLSBinding.Bound) return null"))
        assertTrue(security.contains("pinned to the key the gateway's own attestation binds"))
        assertTrue(security.contains("the pinned connection the\n  sealed requests use"))
        // The pin is learned only from a verified binding (TeeContext.pinnedFingerprint: Bound or nothing); "obtained" overstated it.
        listOf("README" to readme, "SECURITY" to security).forEach { (name, text) ->
            assertFalse("$name: the pin needs a verified binding, not an obtained one", text.contains("whenever that attestation was obtained"))
        }
        listOf("README" to readme, "SECURITY" to security.substringAfter("### what blocks a send").substringBefore("\n### ")).forEach { (name, text) ->
            Regex("""(?i)(chat|sealed)[^.]{0,80}(CA-validated|ordinary TLS|plain TLS)""").findAll(text).forEach {
                assertTrue("$name: \"${it.value}\" must be about the unpinned exceptions", it.value.contains("send anyway") || it.value.contains("outside the pin"))
            }
        }
    }

    @Test fun `the count of key-carrying requests outside the pin matches its list`() {
        val section = native.substringAfter("**What the gateway pin does not cover**").substringBefore("\n\n**")
        val items = Regex("""(?m)^(\d+)\. """).findAll(section).count()
        val word = mapOf(4 to "four", 5 to "five", 6 to "six")[items] ?: items.toString()
        assertTrue("ANDROID_NATIVE lists $items requests and must say so", section.contains("$word other requests", ignoreCase = true) || section.contains("$word requests", ignoreCase = true))
        assertTrue("SECURITY.md must say $word", security.contains("$word requests carry the near.ai API key"))
        // The newest CHANGELOG line that counts them (a known limit carried from 1.2.0) must agree too.
        val counted = Regex("""(?m)^- (\w+) requests carry the near.ai API key""").find(doc("CHANGELOG.md"))?.groupValues?.get(1)
        assertEquals("CHANGELOG's newest count", word, counted?.lowercase())
    }

    // -- the algorithm list ---------------------------------------------------------------------------------------------------------

    /**
     * The README's algorithm list, derived from the code (security review, 2026-12-20: the list was a hand-written table, so a
     * primitive the code added, SHA-512 in the Ed25519 → X25519 key conversion, never reached it). Every main source file of every
     * module is scanned for the two ways the app names a primitive: a JCA name (`MessageDigest.getInstance("SHA-512")`) and a
     * BouncyCastle class or named curve. Each name found must be classified here, so a new one fails this test until the README
     * says it; each README name must be found, so a dropped one fails too. TLS is the transport, not an algorithm, and is not listed.
     */
    private val jcaNames: Map<String, String?> = mapOf(
        "SHA-256" to "SHA-256", "SHA-384" to "SHA-384", "SHA-512" to "SHA-512",
        "HmacSHA256" to "HMAC-SHA256",
        "SHA256withECDSA" to null, "SHA384withECDSA" to null, // the curve names below say which ECDSA
        "AES/GCM/NoPadding" to "AES-256-GCM", // the Keystore key is 256-bit: asserted below
        "EC" to null, // a key factory, not an algorithm
    )
    private val curveNames: Map<String, String> = mapOf("secp256r1" to "ECDSA P-256", "secp384r1" to "ECDSA P-384 (ES384)", "secp256k1" to "ECDSA secp256k1")
    private val bouncyCastle: Map<String, String?> = mapOf(
        "rfc7748.X25519" to "X25519", "rfc8032.Ed25519" to "Ed25519", "signers.Ed25519Signer" to "Ed25519",
        "params.Ed25519PublicKeyParameters" to "Ed25519",
        "signers.ECDSASigner" to null, // ECDSA over a named curve (curveNames)
    )

    private val sdkRuns = mapOf("NvidiaNras.kt" to ("ECKey.Builder(Curve.P_384" to "ECDSA P-384 (ES384)"),
        "crypto/Aead.kt" to ("class XChaCha20Poly1305" to "XChaCha20-Poly1305"), "crypto/Curve25519.kt" to ("Bytes.sha512(seed)" to "SHA-512"),
        "crypto/Hkdf.kt" to ("HKDF" to "HKDF-SHA256"), "receipts/ResponseSignature.kt" to ("Ed25519.verify(" to "Ed25519"),
        "crypto/Secp256k1.kt" to ("getByName(\"secp256k1\")" to "ECDSA secp256k1"), "crypto/Secp256k1.kt#2" to ("object Keccak256" to "Keccak-256"))
    private val SDK_SOURCES = "vendor/nearai-inference-sdk-mobile/kotlin/sdk/src/main/kotlin/ai/near/inference"

    private val CHAT_URL = "https://cloud-api.near.ai/v1/chat/completions"
    private val CHAT = """{"messages":"hi","model":"m","stream":true}""".toByteArray()

    private val mainSources: List<File> by lazy {
        repo.listFiles()!!.filter { File(it, "src/main").isDirectory }.flatMap { m -> File(m, "src/main").walkTopDown().filter { it.extension == "kt" }.toList() }
    }

    @Test fun `the README's algorithm list is exactly what the code runs`() {
        val notice = readme.substringAfter("## cryptography notice").substringBefore("\n## ")
        val list = Regex("""standard, published algorithms[^(]*\(((?:[^()]|\([^()]*\))*)\)""").find(notice)?.groupValues?.get(1)
            ?: error("README: the cryptography notice's algorithm list is missing")
        val named = list.split(", ").map { it.trim().removePrefix("and ").trim() }.toSet()

        val found = mutableSetOf<String>()
        val jca = Regex("""\b(?:MessageDigest|Mac|Signature|Cipher|KeyFactory|KeyAgreement|KeyPairGenerator|AlgorithmParameters)\.getInstance\("([^"]+)"""")
        val curve = Regex("""(?:CustomNamedCurves\.getByName|ECGenParameterSpec)\("([^"]+)"\)""")
        val bc = Regex("""import org\.bouncycastle\.(?:crypto|math\.ec)\.((?:signers|modes|engines|digests|params|rfc\d+)\.\w+)""")
        mainSources.forEach { f ->
            val text = f.readText()
            jca.findAll(text).forEach { m -> val n = m.groupValues[1]
                assertTrue("${f.name} runs JCA \"$n\": classify it here and say it in the README", n in jcaNames); jcaNames[n]?.let(found::add) }
            curve.findAll(text).forEach { m -> val n = m.groupValues[1]
                found += curveNames[n] ?: error("${f.name} uses curve \"$n\": classify it here and say it in the README") }
            bc.findAll(text).forEach { m -> val n = m.groupValues[1]
                if (n.startsWith("params.") && n !in bouncyCastle) return@forEach // parameter holders other than a key type name no algorithm
                assertTrue("${f.name} imports BouncyCastle $n: classify it here and say it in the README", n in bouncyCastle); bouncyCastle[n]?.let(found::add) }
            // primitives the app implements itself, by their own objects
            if (Regex("""\bobject Hkdf\b""").containsMatchIn(text)) { assertTrue(text.contains("fun sha256(")); found += "HKDF-SHA256" }
        }
        // what near.ai's shared SDK runs for the app, by the file that runs it (docs/SDK_ADOPTION.md); each must still hold its marker
        for ((file, runs) in sdkRuns) { val (marker, name) = runs; assertTrue("$file: $marker", File(repo, "$SDK_SOURCES/${file.substringBefore('#')}").readText().contains(marker)); found += name }
        val sealsFirst = NearEncryption.entries.first()
        found += sealsFirst.signatureName.uppercase()
        found += AttestationSummary.cipherSuite(sealsFirst).substringAfter("(").substringBefore(" +")
        assertTrue("the Keystore AES key is 256-bit", mainSource("providers", "providers/Keystore.kt").contains(".setKeySize(256)"))
        assertEquals("README algorithm list vs the primitives the code names", found.toSortedSet(), named.toSortedSet())
    }

    @Test fun `AES-GCM is named for key storage, where it runs`() {
        assertTrue(readme.contains("AES-256-GCM in the Android Keystore"))
    }

    // -- where verification happens, and whose code it is ---------------------------------------------------------------------------

    @Test fun `the verifier modules the docs name are the ones the app pins and self-tests`() {
        VerifierModule.entries.forEach { m ->
            assertTrue("SECURITY.md names ${m.fileName}", security.contains(m.fileName))
        }
        val vectors = VerifierModule.entries.sumOf { it.selfTest.size }
        val word = mapOf(2 to "two", 3 to "three", 4 to "four", 5 to "five", 6 to "six")[vectors] ?: vectors.toString()
        assertTrue("SECURITY.md: $word self-test requests", security.contains("$word self-test requests"))
        assertTrue("SECURITY says where the check runs", security.contains("in Android's JavaScript sandbox"))
        val engine = Regex("""(?m)^javascriptengine = "([^"]+)"""").find(doc("gradle/libs.versions.toml"))!!.groupValues[1]
        assertTrue("SECURITY.md names JavaScriptEngine $engine", security.contains("Jetpack JavaScriptEngine $engine"))
        val guava = Regex("""guava:guava"\) \{ version \{ strictly\("([^"]+)"\)""").find(doc("nearai-verifier-android/build.gradle.kts"))!!.groupValues[1]
        assertTrue("SECURITY.md names Guava $guava", security.contains("Guava\n  $guava") || security.contains("Guava $guava"))
    }

    // -- other numbers and hosts the docs state -------------------------------------------------------------------------------------

    @Test fun `the AMD key server the docs name is the one the app asks`() {
        val host = ai.teemoon.confidential.DocumentService.AMD_KDS.removePrefix("https://")
        assertTrue(security.contains("AMD's key server ($host)"))
        // said by the release that began asking it; a later release's section needn't say it again
        assertTrue(doc("CHANGELOG.md").contains("AMD's key server ($host)"))
    }

    @Test fun `images per message and the Android floor`() {
        assertTrue(readme.contains("up to ${ImageCaps.CLOUD_PER_SEND} per message"))
        val minSdk = Regex("""minSdk = (\d+)""").find(doc("app/build.gradle.kts"))!!.groupValues[1].toInt()
        val android = mapOf(34 to 14, 35 to 15, 36 to 16)[minSdk] ?: error("map minSdk $minSdk to its Android version")
        assertTrue("README: Android $android+", readme.contains("Android $android+") || readme.contains("Android $android or later"))   // the public header says "or later"
    }

    @Test fun `the image decoders the README names are the ones the decoder runs`() {
        val gate = mainSource("app", "app/imaging/ImageGate.kt")
        listOf("WEBP", "HEIF", "AVIF", "TIFF").forEach { assertTrue("ImageGate reads $it", gate.contains("$it(setOf(")) }
        assertTrue(readme.contains("JPEG, PNG, GIF and BMP by the memory-safe Wuffs"))
        assertTrue("README must say WebP goes through Android's decoder", readme.contains("WebP by Android's own decoder"))
        listOf("HEIC", "AVIF", "TIFF").forEach { assertFalse("the isolated process can't open $it, so the README doesn't name it", readme.contains(it)) }
    }

    @Test fun `the enclave list cap the docs state is the code's`() {
        val mb = AttestationService.MAX_LIST_BYTES / 1_000_000
        assertEquals("a whole number of MB", mb * 1_000_000, AttestationService.MAX_LIST_BYTES)
        assertTrue(native.contains("$mb MB cap"))
    }

    // -- who gets end-to-end encryption ---------------------------------------------------------------------------------------------

    @Test fun `end-to-end encryption is near_ai's enclaves only, and the docs say what else is plain TLS`() {
        val section = security.substringAfter("### what blocks a send, and what asks first").substringBefore("\n### ")
        assertTrue(section.contains("near.ai models that run in attested secure enclaves are sealed end to end"))
        assertTrue("near.ai's own non-enclave models and /v1/messages are plain TLS too",
            section.contains("near.ai models outside its enclaves, near.ai's /v1/messages and every other cloud provider are plain TLS"))
        val bullet = readme.substringAfter("**end-to-end encryption:**").substringBefore("\n- ")
        assertTrue(bullet.contains("before you send to a near.ai enclave model"))
        assertTrue("near.ai's own non-enclave models and other providers are plain TLS",
            bullet.contains("other cloud providers, and near.ai models outside enclaves, use ordinary TLS. they can read your messages."))
        assertTrue("the README keeps the shared-key limit",
            bullet.contains("each enclave has its own key, and teemoon can only check the enclaves near.ai lists. if near.ai offers no post-quantum key for a model, its enclaves share one key, and that chat's encryption is not post-quantum."))
    }

    // -- the security review of 2026-12-20 -----------------------------------------------------------------------------------------

    @Test fun `the pin's coverage cites the lines that use the pinned client`() {
        // ANDROID_NATIVE cites OpenAiTransport lines for what the pin covers; a citation that drifted names some other line.
        val covers = native.substringAfter("**What the gateway pin does not cover**").substringBefore("Five other requests")
        val transport = mainSource("inference", "inference/OpenAiTransport.kt").lines()
        val cited = Regex("""OpenAiTransport\.kt:(\d+)`(?:, `:(\d+)`)?(?:, `:(\d+)`)?(?:, `:(\d+)`)?""").find(covers)
            ?.groupValues?.drop(1)?.filter { it.isNotEmpty() }?.map { it.toInt() } ?: error("ANDROID_NATIVE: the pin's coverage cites no OpenAiTransport line")
        assertEquals("the pin, the connection, the send and the signature fetch", 4, cited.size)
        cited.forEach { n -> assertTrue("OpenAiTransport.kt:$n must use the pin (gatewayPin / nearWire): \"${transport[n - 1].trim()}\"",
            transport[n - 1].contains("nearWire") || transport[n - 1].contains("gatewayPin")) }
    }

    /**
     * Every `file:line` citation in ANDROID_NATIVE's unpinned-requests section (the coverage line, the five rows and the paragraph
     * after them), each with what the cited line or range must hold. A bare `:n` continues the last file named, and a bare file name
     * the last full path with that name. A citation this table doesn't know fails too: a new one comes with its anchor.
     */
    @Test fun `every file and line the unpinned-requests list cites holds what it is cited for`() {
        val expected = mapOf(
            "inference/OpenAiTransport.kt:173" to "val gatewayPin", "inference/OpenAiTransport.kt:174" to "private val nearWire",
            "inference/OpenAiTransport.kt:612" to "wire.post(endpoint, headers, bodyToSend, gatewayPin", "inference/OpenAiTransport.kt:645" to "(nearWire ?: sharedNearWire).get(",
            "inference/OpenAiTransport.kt:640-645" to "fun fetchSignature",
            "inference/OpenAiTransport.kt:339" to "CredentialHeaders.attach(headers, apiKey", "inference/OpenAiTransport.kt:335" to "AnthropicMessagesRequest.headers(apiKey",
            "inference/OpenAiTransport.kt:619" to "callClient.newCall(request)",
            "confidential/GatewayTLS.kt:129-133" to "GatewayTLSBinding.Bound",
            "confidential/AttestationService.kt:478" to "attestationUrl(nodeUrl, nonce), emptyMap()", "confidential/AttestationService.kt:469" to "suspend fun fetchGpuData",
            "confidential/NearReports.kt:164" to "client(NearSdk.Leg.GATEWAY, null, baseUrl", "confidential/NearReports.kt:286-299" to "PinnedTransport(over, pin)",
            "confidential/NearReports.kt:196-203" to "toVerifiedGateway",
            "confidential/SendGate.kt:181" to "s.sendPolicy != TrustSendPolicy.ALLOW", "app/ChatViewModel.kt:1786" to "make(first)",
            "providers/AddEditProviderModel.kt:1082" to "/attestation/report", "providers/NearKeyWire.kt:33" to "val noKeyToNear",
            "providers/NearAIModelCatalog.kt:361" to "fun fetchLive", "providers/ModelCatalog.kt:407" to "NearAIModelCatalog.fetchLive",
            "providers/EndpointDirectory.kt:187-203" to "fun confidentialHost",
            "providers/TeemoonHttp.kt:77-80" to "val keyStaysOnOrigin", "providers/TeemoonHttp.kt:115" to "addNetworkInterceptor(keyStaysOnOrigin)",
            "app/TrustPresentation.kt:248" to "GATEWAY_LIMIT_BODY",
        )
        val section = native.substringAfter("**What the gateway pin does not cover**").substringBefore("\n## ")
        var file: String? = null
        val byName = mutableMapOf<String, String>()
        val cited = mutableListOf<String>()
        Regex("""`((?:[\w/]+/)?[A-Za-z]+\.kt)?(?::(\d+(?:-\d+)?))?`""").findAll(section).forEach { m ->
            val (f, range) = m.destructured
            if (f.isNotEmpty()) file = if ("/" in f) f.also { byName[f.substringAfterLast('/')] = f } else byName[f] ?: error("ANDROID_NATIVE: $f cited before its path")
            if (range.isNotEmpty()) cited += "${file ?: error("ANDROID_NATIVE: :$range cites no file")}:$range"
        }
        assertTrue("the section's citations were found (${cited.size})", cited.size >= expected.size)
        cited.distinct().forEach { ref ->
            val want = expected[ref] ?: error("ANDROID_NATIVE cites $ref, which this test has no anchor for: add one")
            val path = ref.substringBefore(':'); val range = ref.substringAfter(':')
            val from = range.substringBefore('-').toInt(); val to = range.substringAfter('-', range).toInt()
            val lines = mainSource(path.substringBefore('/'), path).lines()
            val text = lines.subList(from - 1, minOf(to, lines.size)).joinToString("\n")
            assertTrue("$ref must hold \"$want\"; it reads: ${text.trim().take(200)}", text.contains(want))
        }
        assertEquals("every anchor is still cited", expected.keys, cited.toSet())
    }

    @Test fun `SECURITY points to the list of unpinned requests where it is`() {
        val sentence = security.substringAfter("carry your near.ai key outside the pin").substringBefore(". ")
        val target = Regex("""\]\(([^)#]+)""").find(sentence)?.groupValues?.get(1) ?: error("SECURITY: the unpinned requests' pointer is missing")
        assertTrue("SECURITY points to $target, which must list the unpinned requests", doc(target).contains("**What the gateway pin does not cover**"))
    }

    @Test fun `SECURITY says which unfinished checks block, which ask, and when a missing gateway binding asks and when it blocks`() {
        listOf("README" to readme, "SECURITY" to security).forEach { (name, text) -> assertFalse("$name: not every unfinished check asks", text.contains("a check it can't finish asks first")) }
        // Both halves, word for word, so neither can be widened without this test.
        assertTrue(security.contains("a check it can't finish blocks too, with no \"send anyway\", when near.ai's verifier module itself fails on the phone, " +
            "a revocation list is out of date, AMD's key server gives no certificate for the chip, the enclave list didn't load, the model host's report never came, " +
            "or Intel can't be reached and none of its data for the gateway's or an enclave's quote is kept on the phone"))
        assertTrue("Intel out of reach blocks for the gateway's and a listed enclave's quote",
            mainSource("confidential", "confidential/NearSdk.kt").contains("INTEL_UNREACHABLE_BLOCKS = setOf(Leg.GATEWAY, Leg.LISTED)"))
        assertTrue(security.contains("it asks first, with \"send anyway\", when NVIDIA's service or the probe of the model host's certificate can't be reached, " +
            "when Intel can't be reached for the model host's own quote, when the enclave sent no GPU evidence, or when teemoon's own code around near.ai's verifier fails"))
        // The gate: TrustVerdict.sendPolicy over ConfidentialSession.degradeIsHardFailure, which reads each leg's isHardFailure.
        fun policy(hard: Boolean) = TrustVerdict.sendPolicy(requiresConfirmation = true, hardFailure = hard)
        // Ask half: an unreachable NVIDIA service, Intel's collateral that didn't arrive (as DcapVerifier classifies the failed fetch),
        // and an unreachable certificate probe are soft: CONFIRM, the question with "send anyway".
        assertEquals("NVIDIA unreachable asks", TrustSendPolicy.CONFIRM, policy(NrasVerification.Inconclusive("NVIDIA attestation service unreachable").isHardFailure))
        val intelUnreachable = DcapVerifier.collateralUnavailable(IOException("pcs unreachable"))
        assertTrue("Intel unreachable is Unchecked, not Failed", intelUnreachable is DcapVerification.Unchecked)
        assertEquals("Intel unreachable asks", TrustSendPolicy.CONFIRM, policy(RecordDcapVerification(model = intelUnreachable).hasHardFailure))
        assertEquals("the probe unreachable asks", TrustSendPolicy.CONFIRM, policy(TlsAttestation.Inconclusive("probe unreachable").isHardFailure))
        // No GPU evidence sent (ConfidentialSession's EVIDENCE_ABSENT leg) is inconclusive, never hard: it asks.
        assertEquals("no GPU evidence asks", TrustSendPolicy.CONFIRM,
            policy(NrasVerification.Inconclusive(NrasVerification.EVIDENCE_ABSENT).isHardFailure))
        // A throw in teemoon's own wrapper around the verifier reads every quote unchecked (soft), not as the module failing.
        val gate = mainSource("confidential", "confidential/ConfidentialSession.kt")
        assertTrue("a wrapper throw is couldn't-check, soft", gate.contains("warn(\"[dcap] verifier threw: \$e\"); couldntCheckEveryQuote(record)"))
        // Block half, through the outcomes the verifier service actually returns: the module failing on the phone (or unable to run),
        // and a stale revocation list, Intel's or AMD's. Each is Failed with a CouldntCheck kind: BLOCK, no "send anyway".
        val blocking = listOf(DcapOutcome.LocalFault("trap"), DcapOutcome.LocalFault("no webview", engineUnavailable = true),
            DcapOutcome.SnpLocalFault("trap"), DcapOutcome.RevocationUnchecked("crl expired"), DcapOutcome.SnpRevocationUnchecked("crl expired"))
        for (outcome in blocking) {
            val v = outcome.verification
            assertTrue("$outcome is a couldn't-check, not evidence", v is DcapVerification.Failed && v.couldntCheck != null)
            assertEquals("$outcome blocks", TrustSendPolicy.BLOCK, policy(RecordDcapVerification(model = v).hasHardFailure))
        }
        // AMD giving no certificate: a listed entry broken with HARDWARE_UNREACHABLE (SnpAuth.Unreachable), hard in the gate via candidatesBroken.
        val amdDown = ModelCandidates.Listed(listOf(ModelCandidates.Enclave("", "c", "a", null, null,
            ModelCandidates.Result.Mismatch(ModelCandidates.Why.HARDWARE_UNREACHABLE), snp = SnpAuth.Unreachable("no response"))))
        val amdDownRecord = AttestationRecord.preview.copy(modelCandidates = amdDown)
        assertTrue("AMD giving no certificate breaks the entry", amdDownRecord.candidatesBroken)
        assertEquals("AMD giving no certificate blocks", TrustSendPolicy.BLOCK, policy(amdDownRecord.candidatesBroken))
        // A list that didn't load and an unreached read node turn the CONFIRM into BLOCK in sendPolicy itself.
        assertTrue("a list that didn't load and an unreached read node block in the gate",
            gate.contains("policy == TrustSendPolicy.CONFIRM && (enclaveListFailedAsks || readNodeUnreachedAsks)) TrustSendPolicy.BLOCK"))
        // A verified gateway quote that omits the fingerprint is a Mismatch (hard evidence, blocks); only a gateway leg with no
        // verified quote (no binding: rule 7, gatewayUnchecked) asks.
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.FINGERPRINT_ABSENT), GatewayTLSBinding.check(ByteArray(64), "0x" + "11".repeat(20), null, null))
        assertTrue(security.contains("when near.ai's gateway gives no attestation at all (it didn't come), a sealed send asks first"))
        // NearFetchTest.aGatewayAnswerThatIsNoReportBlocks holds the fact.
        assertTrue(security.contains("one that came and could not be verified, or is no report, blocks"))
        assertTrue(security.contains("a verified gateway attestation that leaves out its certificate's key, or names another, blocks"))
    }

    @Test fun `SECURITY says what near_ai's gateway sees, since it ends TLS`() {
        val notProven = security.substringAfter("### what this does not prove").substringBefore("\n### ")
        val outer = Json.parseToJsonElement(String(ModelEnclave().peer().seal(CHAT_URL, CHAT).body)).jsonObject
        assertEquals("only the model name and the stream flag sit beside the sealed blob", setOf("model", "stream", "encrypted_request"), outer.keys)
        listOf("API key", "IP address", "model name", "stream flag").forEach { assertTrue("SECURITY must say the gateway sees your $it", notProven.contains(it)) }
    }

    @Test fun `every request of a message carries a client key of its own`() {
        val peer = ModelEnclave().peer()
        assertNotEquals(peer.seal(CHAT_URL, CHAT).headers["X-Client-Pub-Key"], peer.seal(CHAT_URL, CHAT).headers["X-Client-Pub-Key"])
    }

    @Test fun `SECURITY says only the model node's key verifies a reply, and that the GPU verdict is NVIDIA's`() {
        val notProven = security.substringAfter("### what this does not prove").substringBefore("\n### ")
        val sig = mainSource("confidential", "confidential/TeeSignature.kt")
        val gatewayBranch = sig.substringAfter("if (kind == TEEMessageSignature.Kind.GATEWAY) {").substringBefore("if (algorithm == SigningAlgorithm.ED25519)")
        assertTrue("a gateway signature is gateway trust only", gatewayBranch.contains("GatewayTrustOnly") && !gatewayBranch.contains("ResponseVerification.Verified"))
        assertTrue(notProven.contains("gateway's signature on a reply is gateway trust only"))
        assertFalse("SECURITY must not put the gateway's signing address beside the reply's verification", security.contains("response-signing address to the gateway/GPU quote"))
        val nras = NearSdkNvidia.ENDPOINT.removePrefix("https://").substringBefore("/")
        assertTrue("SECURITY names NVIDIA's service, $nras, as where the GPU verdict comes from", security.contains("($nras)") && notProven.contains("not on the phone"))
        assertTrue(notProven.contains("physical or side-channel"))
    }

    @Test fun `every docs page the public docs link ships in the public cut`() {
        // the public tree has no assembler: there every linked page is simply there or not, and the cut already checked it
        org.junit.Assume.assumeTrue(File(repo, "tools/assemble_publish_candidate.py").exists())
        val script = doc("tools/assemble_publish_candidate.py")
        val keep = Regex(""""([^"]+)"""").findAll(script.substringAfter("KEEP = [").substringBefore("\n]")).map { it.groupValues[1] }.toSet()
        listOf("README.md" to readme, "SECURITY.md" to security).forEach { (name, text) ->
            Regex("""\]\((docs/[^)#]+)""").findAll(text).forEach { m ->
                assertTrue("$name links ${m.groupValues[1]}, which the public cut drops", m.groupValues[1] in keep)
            }
        }
    }

    private fun modelKey(): ByteArray {
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }
    }
}
