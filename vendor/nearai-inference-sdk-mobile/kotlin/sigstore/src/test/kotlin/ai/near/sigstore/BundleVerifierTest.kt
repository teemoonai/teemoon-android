package ai.near.sigstore

import ai.near.sigstore.shared.Bytes
import ai.near.sigstore.shared.GoJson
import ai.near.sigstore.shared.Hex
import ai.near.sigstore.shared.JsonValue
import java.io.File
import java.util.Base64
import kotlin.test.*
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.*

class VerifierTest {
    private val gitHub = VerificationPolicy.GITHUB_ACTIONS_ISSUER

    @Test fun sharedCasesGiveTheSharedReasons() {
        val predicateIsWrong = setOf(
            "verify-statement-type", "verify-predicate-unknown", "verify-predicate-another-workflow", "verify-predicate-another-repository",
            "verify-predicate-another-commit", "verify-predicate-another-source",
        )
        val verifiers = HashMap<String, Verifier>()
        var accepted = 0
        var refused = 0
        val reasons = HashSet<BundleRefusal>()
        val wrongPredicates = HashSet<String>()
        for (case in Fixtures.cases("provenance").filter { it.string("call") == "verify" }) {
            val id = case.string("id")!!
            val expect = case.getValue("expect").jsonObject
            if (expect.string("code") == "input.invalid") continue
            val path = case.string("trusted_root") ?: (Fixtures.RECORDED + "trusted-root.json")
            val verifier = verifiers.getOrPut(path) { Fixtures.verifier(path) }
            fun texts(name: String) = case[name]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val bundles = texts("bundles").map(Fixtures::bytes) + texts("bundle_text").map { it.toByteArray() }
            val digest = Fixtures.hex(case.string("digest")!!.drop(7).lowercase())
            val policy = policy(case.getValue("policy").jsonObject)
            var last: BundleRefusal? = null
            var verified: VerifiedBundle? = null
            for (bundle in bundles) {
                last = refusal { verified = verifier.verify(bundle, digest, policy) } ?: break
            }
            val v = verified
            val ok = expect["ok"]?.jsonObject
            if (id in predicateIsWrong) {
                assertTrue(v != null && case.string("sigstore") == "source_mismatch", id)
                wrongPredicates.add(id)
            } else if (ok != null) {
                accepted++
                assertNotNull(v, "$id: $last")
                assertEquals(listOf("certificate_identity", "issuer", "ref", "commit").map { ok.string(it) }, listOf(v.certificateIdentity, v.issuer, v.source?.ref, v.source?.commit), id)
                assertEquals(ok.string("predicate_type"), Json.parseToJsonElement(v.statement!!).jsonObject.string("predicateType"), id)
            } else {
                refused++
                assertTrue(v == null && last?.code == case.string("sigstore"), "$id: $last")
                last?.let { reasons.add(it) }
            }
        }
        assertTrue(accepted > 0 && refused > 0 && wrongPredicates == predicateIsWrong, "$accepted accepted, $refused refused")
        assertEquals(BundleRefusal.entries.toSet() - BundleRefusal.TRUSTED_ROOT_INVALID, reasons, "a reason no case shows")
    }

    private fun policy(p: JsonObject): VerificationPolicy {
        fun given(name: String) = p.string(name)?.ifEmpty { null }
        return VerificationPolicy.gitHubWorkflow(
            p.string("repository") ?: "", p.string("workflow") ?: "", given("ref"), given("commit"), given("signer_identity"), given("issuer") ?: gitHub,
        )
    }

    @Test fun recordedAttestationsVerify() {
        val verifier = Fixtures.verifier(Fixtures.RECORDED + "trusted-root.json")
        for (fixture in Fixtures.json(Fixtures.MADE + "upstream-fixtures.json").getValue("fixtures").jsonArray.map { it.jsonObject }) {
            val file = fixture.string("file")!!
            val json = Fixtures.bytes(Fixtures.RECORDED + file)
            val digest = Fixtures.hex(fixture.string("digest")!!.drop(7))
            val p = fixture.getValue("policy").jsonObject
            val verified = verifier.verify(json, digest, policy(p))
            val payload = Json.parseToJsonElement(String(json)).jsonObject.getValue("dsseEnvelope").jsonObject.string("payload")!!
            assertTrue(java.util.Base64.getDecoder().decode(payload).contentEquals(verified.statement!!.toByteArray()), file)
            assertRefused(BundleRefusal.SUBJECT_MISMATCH) { verifier.verify(json, ByteArray(32), policy(p)) }
            assertRefused(BundleRefusal.LOG_UNKNOWN) { Fixtures.verifier().verify(json, digest, policy(p)) }
        }
    }

    @Test fun theGitHubPolicyIsExact() {
        val verifier = Fixtures.verifier()
        val commit = "0123456789abcdef".repeat(2) + "01234567"
        fun answer(
            repository: String = "example/app", workflow: String = ".github/workflows/release.yml", ref: String? = null, commit: String? = null, signer: String? = null, issuer: String = gitHub,
        ) = refusal { verifier.verify(Fixtures.good, Fixtures.digest, VerificationPolicy.gitHubWorkflow(repository, workflow, ref, commit, signer, issuer)) }
        assertNull(answer())
        assertNull(answer(ref = "refs/tags/v1.2.3", commit = commit.uppercase(), signer = Fixtures.IDENTITY))
        assertNull(answer(workflow = "another", signer = Fixtures.IDENTITY), "with a signer the workflow is not compared")
        for (text in listOf("", "example", "example/ap", "Example/app", "example/app/", "other/app")) {
            assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(repository = text), "repository $text")
            assertEquals(BundleRefusal.SOURCE_MISMATCH, answer(repository = text, signer = Fixtures.IDENTITY), "repository $text")
        }
        assertEquals(BundleRefusal.SOURCE_MISMATCH, answer(repository = "example", workflow = "app/.github/workflows/release.yml"))
        for (text in listOf("", "release.yml", ".github/workflows/release.ym", ".github/workflows/release.yml@refs/tags/v1.2.3")) assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(workflow = text), text)
        for (text in listOf("", "$gitHub/", "https://accounts.example.test")) assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(issuer = text), "issuer $text")
        for (text in listOf("", Fixtures.IDENTITY.dropLast(1) + "4", Fixtures.IDENTITY.dropLast(1))) assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(signer = text), "signer $text")
        for (text in listOf("", "refs/tags/v1.2", "v1.2.3", "refs/heads/main")) assertEquals(BundleRefusal.SOURCE_MISMATCH, answer(ref = text), "ref $text")
        for (text in listOf("", "0123456", "0".repeat(40))) assertEquals(BundleRefusal.SOURCE_MISMATCH, answer(commit = text), "commit $text")
    }

    @Test fun anySignerIsAskedForByExactIdentityAndIssuer() {
        val gitLab = "https://gitlab.example.test/group/app//.gitlab-ci.yml@refs/heads/main"
        val made = Fixtures.MADE + "trusted-root.json"
        for ((root, file, identity, issuer) in listOf(
            listOf(made, Fixtures.MADE + "good.bundle.json", Fixtures.IDENTITY, gitHub),
            listOf(made, Fixtures.MADE + "wrong-issuer.bundle.json", Fixtures.IDENTITY, "https://accounts.example.test"),
            listOf(Fixtures.SIGNERS + "trusted-root.json", Fixtures.SIGNERS + "other-signer.bundle.json", gitLab, "https://gitlab.example.test"),
        )) {
            val verifier = Fixtures.verifier(root)
            val bundle = SigstoreBundle.fromJson(Fixtures.bytes(file))
            fun answer(identity: String, issuer: String) = refusal { verifier.verifyDigest(bundle, Fixtures.digest, VerificationPolicy(identity, issuer)) }
            val verified = verifier.verifyDigest(bundle, Fixtures.digest, VerificationPolicy(identity, issuer))
            assertTrue(verified.certificateIdentity == identity && verified.issuer == issuer, file)
            for (wrong in listOf(
                "", "https://github.com/attacker/app/.github/workflows/x.yml@refs/heads/main", identity.dropLast(1), identity.take(1), identity.drop(1), identity + "0", "$identity ",
                identity + "\n", identity + "\u0000", identity.uppercase(), "H" + identity.drop(1), identity.replace("example", "Example"), "*", ".*", issuer,
            )) assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(wrong, issuer), "$file: identity $wrong")
            for (wrong in listOf("", "https://accounts.google.com", issuer.dropLast(1), "$issuer/", issuer.uppercase(), "H" + issuer.drop(1), "*", ".*", identity)) {
                assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(identity, wrong), "$file: issuer $wrong")
            }
            assertTrue(answer("", "") == BundleRefusal.IDENTITY_MISMATCH && answer(issuer, identity) == BundleRefusal.IDENTITY_MISMATCH, file)
        }
        assertRefused(BundleRefusal.IDENTITY_MISMATCH) {
            Fixtures.verifier(Fixtures.SIGNERS + "trusted-root.json").verify(Fixtures.bytes(Fixtures.SIGNERS + "empty-issuer-signer.bundle.json"), Fixtures.digest, VerificationPolicy(Fixtures.IDENTITY, ""))
        }
    }

    @Test fun onlyTheFirstOfTwoNamesIsTheSigner() {
        val bundle = Fixtures.bytes(Fixtures.MADE + "identity-not-first-uri.bundle.json")
        fun answer(policy: VerificationPolicy) = refusal { Fixtures.verifier().verify(bundle, Fixtures.digest, policy) }
        assertNull(answer(VerificationPolicy("https://github.com/attacker/app/.github/workflows/x.yml@refs/heads/main", gitHub)))
        assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(VerificationPolicy(Fixtures.IDENTITY, gitHub)))
        assertEquals(BundleRefusal.IDENTITY_MISMATCH, answer(Fixtures.policy))
    }

    @Test fun theSourceIsTheCertificatesAndOnlyTheGitHubPolicyComparesIt() {
        val verifier = Fixtures.verifier()
        for (policy in listOf(Fixtures.policy, VerificationPolicy(Fixtures.IDENTITY, gitHub))) {
            val source = verifier.verify(Fixtures.good, Fixtures.digest, policy).source!!
            assertEquals(listOf("https://github.com/example/app", "refs/tags/v1.2.3", "0123456789abcdef".repeat(2) + "01234567"), listOf(source.repository, source.ref, source.commit))
        }
        val other = Fixtures.bytes(Fixtures.MADE + "wrong-repository.bundle.json")
        val signer = SigstoreBundle.fromJson(other).parsed.certificate.uris!!.first()
        val source = verifier.verify(other, Fixtures.digest, VerificationPolicy(signer, gitHub)).source
        assertTrue(source != null && source.repository != "https://github.com/example/app")
        assertRefused(BundleRefusal.SOURCE_MISMATCH) { verifier.verify(other, Fixtures.digest, VerificationPolicy.gitHubWorkflow("example/app", "w", signerIdentity = signer)) }
        val elsewhere = Fixtures.verifier(Fixtures.SIGNERS + "trusted-root.json")
        val bundle = Fixtures.bytes(Fixtures.SIGNERS + "other-signer.bundle.json")
        val name = "https://gitlab.example.test/group/app//.gitlab-ci.yml@refs/heads/main"
        val gitLab = "https://gitlab.example.test"
        assertNull(elsewhere.verify(bundle, Fixtures.digest, VerificationPolicy(name, gitLab)).source)
        assertRefused(BundleRefusal.SOURCE_MISMATCH) { elsewhere.verify(bundle, Fixtures.digest, VerificationPolicy.gitHubWorkflow("a/b", "w", signerIdentity = name, issuer = gitLab)) }
    }

    @Test fun aBundleIsRefusedWhenItIsRead() {
        for ((file, reason) in listOf(
            Fixtures.SIGNERS + "email-signer.bundle.json" to BundleRefusal.CERTIFICATE_INVALID, Fixtures.MADE + "unknown-field.bundle.json" to BundleRefusal.BUNDLE_INVALID,
            Fixtures.MADE + "media-type-twice.bundle.json" to BundleRefusal.BUNDLE_INVALID, Fixtures.MADE + "unsupported-rfc3161-timestamp.bundle.json" to BundleRefusal.BUNDLE_UNSUPPORTED,
            Fixtures.MADE + "two-signatures.bundle.json" to BundleRefusal.SIGNATURE_INVALID,
        )) assertRefused(reason, file) { SigstoreBundle.fromJson(Fixtures.bytes(file)) }
        for (text in listOf("", "{}", "[]", "not a bundle")) assertRefused(BundleRefusal.BUNDLE_INVALID) { SigstoreBundle.fromJson(text.toByteArray()) }
        SigstoreBundle.fromJson(Fixtures.bytes(Fixtures.MADE + "unknown-log.bundle.json"))
    }

    @Test fun aDigestIsThirtyTwoBytes() {
        val verifier = Fixtures.verifier()
        val digest = Fixtures.digest
        for (wrong in listOf(ByteArray(0), digest.copyOf(31), digest.copyOf(33), ByteArray(32))) {
            assertRefused(BundleRefusal.SUBJECT_MISMATCH, "${wrong.size} bytes") { verifier.verify(Fixtures.good, wrong, Fixtures.policy) }
        }
        val stranger = Fixtures.bytes(Fixtures.MADE + "unknown-log.bundle.json")
        for (wrong in listOf(ByteArray(0), digest.copyOf(31), digest.copyOf(33))) assertRefused(BundleRefusal.SUBJECT_MISMATCH) { verifier.verify(stranger, wrong, Fixtures.policy) }
        assertRefused(BundleRefusal.LOG_UNKNOWN) { verifier.verify(stranger, digest, Fixtures.policy) }
    }

    @Test fun aVerifierThatRequiresTheLogsTimeRefusesAnAuthoritys() {
        val policy = VerificationPolicy(Fixtures.IDENTITY, gitHub)
        val dated = Fixtures.bytes(Fixtures.DATED + "good.bundle.json")
        val root = Fixtures.verifier(Fixtures.DATED + "trusted-root.json").trustedRoot
        Verifier(root).verify(dated, Fixtures.digest, policy)
        assertRefused(BundleRefusal.BUNDLE_UNSUPPORTED) { Verifier(root, requiresLogTime = true).verify(dated, Fixtures.digest, policy) }
        Verifier(Fixtures.verifier().trustedRoot, requiresLogTime = true).verify(Fixtures.good, Fixtures.digest, policy)
    }

    @Test fun aWitnessWithoutANameSpoilsTheCheckpoint() {
        val verifier = Fixtures.verifier(Fixtures.DATED + "trusted-root.json")
        val policy = VerificationPolicy(Fixtures.IDENTITY, gitHub)
        val named = Fixtures.text(Fixtures.DATED + "good-witness.bundle.json")
        val nameless = named.replace("witness.test/w1 ", " ")
        verifier.verify(named.toByteArray(), Fixtures.digest, policy)
        assertTrue(nameless != named)
        assertRefused(BundleRefusal.INCLUSION_PROOF_INVALID) { verifier.verify(nameless.toByteArray(), Fixtures.digest, policy) }
    }

    @Test fun aTrustedRootIsReadStrictly() {
        val good = Fixtures.text(Fixtures.MADE + "trusted-root.json")
        for (text in listOf("", "{}", "[]", good + "x", good.replace("version=0.1", "version=0.2"), good.replaceFirst("\"tlogs\"", "\"surprise\": 1, \"tlogs\""))) {
            assertRefused(BundleRefusal.TRUSTED_ROOT_INVALID) { TrustedRoot.fromJson(text.toByteArray()) }
        }
    }

    @Test fun toStringSaysNothingUnverified() {
        assertEquals("SigstoreBundle(not verified)", SigstoreBundle.fromJson(Fixtures.good).toString())
        assertEquals("bundle_invalid", BundleRefusedException(BundleRefusal.BUNDLE_INVALID).message)
        assertTrue(Fixtures.verifier().verify(Fixtures.good, Fixtures.digest, Fixtures.policy).toString().startsWith("VerifiedBundle(${Fixtures.IDENTITY}, Source(https://github.com/example/app, "))
    }
}

class SharedCasesTest {
    @Test fun everyCaseGetsTheSharedAnswerAndReason() {
        val cases = Fixtures.cases("sigstore")
        assertTrue(cases.isNotEmpty())
        val verifiers = HashMap<String, Verifier>()
        for (case in cases) {
            val id = case.string("id")!!
            val verifier = verifiers.getOrPut(case.string("trusted_root")!!) { Fixtures.verifier(case.string("trusted_root")!!) }
            val file = case.string("bundle")!!
            val json = if (file.isEmpty()) case.string("bundle_text")!!.toByteArray() else Fixtures.bytes(file)
            val policy = VerificationPolicy(case.string("identity")!!, case.string("issuer")!!)
            var reason: String? = null
            val result: Map<String, JsonElement> = try {
                val bundle = SigstoreBundle.fromJson(json)
                val artifact = case.string("artifact")
                val verified = if (artifact != null) verifier.verifyArtifact(bundle, artifact.toByteArray(), policy) else verifier.verifyDigest(bundle, Fixtures.hex(case.string("sha256")!!), policy)
                buildJsonObject {
                    putJsonObject("ok") {
                        put("content", when (verified.content) {
                            is VerifiedBundle.Content.Statement -> "statement"
                            VerifiedBundle.Content.ArtifactSignature -> "artifact_signature"
                        })
                        put("identity", verified.certificateIdentity)
                        put("issuer", verified.issuer)
                    }
                }
            } catch (e: BundleRefusedException) {
                reason = e.refusal.code
                buildJsonObject { put("refused", true) }
            }
            assertEquals(case.string("refusal"), reason, id)
            assertEquals(case.getValue("expect"), JsonObject(result), id)
        }
    }

    @Test fun theFileAndItsDigestAskTheSame() {
        val verifier = Fixtures.verifier(Fixtures.FILES + "trusted-root.json")
        val file = "a file somebody signed\n".toByteArray()
        val bundle = SigstoreBundle.fromJson(Fixtures.bytes(Fixtures.FILES + "good.bundle.json"))
        val policy = VerificationPolicy(Fixtures.IDENTITY, VerificationPolicy.GITHUB_ACTIONS_ISSUER)
        val verified = verifier.verifyArtifact(bundle, file, policy)
        assertTrue(verified.content === VerifiedBundle.Content.ArtifactSignature && verified.source?.ref == "refs/tags/v1.2.3")
        verifier.verifyArtifact(bundle, file, Fixtures.policy)
        for (at in file.indices) {
            val changed = file.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertRefused(BundleRefusal.SUBJECT_MISMATCH, "byte $at") { verifier.verifyArtifact(bundle, changed, policy) }
        }
    }
}

class ReaderTest {
    private val good = Fixtures.text(Fixtures.MADE + "good.bundle.json")

    @Test fun strictJsonHoldsSixtyFourLevelsAndNotOneMore() {
        assertEquals(64, StrictJson.MAX_DEPTH)
        fun nested(open: String, inner: String, close: String, depth: Int) = (open.repeat(depth - 1) + inner + close.repeat(depth - 1)).toByteArray()
        for ((open, close) in listOf("[" to "]", "{\"a\":" to "}")) for (inner in listOf("[]", "{}", "[1]", "{\"a\":\"x\"}")) {
            assertTrue(StrictJson.parse(nested(open, inner, close, 64)) != null, "64 levels of $open around $inner")
            assertNull(StrictJson.parse(nested(open, inner, close, 65)), "65 levels of $open around $inner")
        }
    }

    @Test fun aRefBeginsWithRefsAndACommitIsFortyHexDigits() {
        val commit = "0123456789abcdef".repeat(2) + "01234567"
        fun source(ref: String?, commit: String?, repository: String? = "https://github.com/example/app") = VerifiedBundle.Source.of(repository, ref, commit)
        val good = assertNotNull(source("refs/tags/v1.2.3", commit.uppercase()))
        assertTrue(good.ref == "refs/tags/v1.2.3" && good.commit == commit)
        for (ref in listOf(null, "", "refs", "ref/tags/v1.2.3", "Refs/tags/v1.2.3", "v1.2.3", " refs/tags/v1.2.3")) assertNull(source(ref, commit), "ref $ref")
        for (other in listOf(null, "", commit.dropLast(1), commit.dropLast(2), commit + "89", commit + "\n", commit.dropLast(1) + "g", "0x" + commit.dropLast(2), commit + commit.take(24))) {
            assertNull(source("refs/tags/v1.2.3", other), "commit $other")
        }
        assertNull(source("refs/tags/v1.2.3", commit, repository = null))
    }

    @Test fun ecdsaSignaturesAreStrictDer() {
        val parsed = BundleVerifier.parse(Fixtures.good)
        val key = parsed.certificate.key
        val message = BundleVerifier.pae("application/vnd.in-toto+json", (parsed.signed as BundleVerifier.Signed.Statement).payload)
        val signature = parsed.signature
        assertTrue(Ecdsa.verify(key, message, signature))
        val content = signature.copyOfRange(2, signature.size)
        check(signature[0].toInt() == 0x30 && signature[1].toInt() == content.size && content[0].toInt() == 2) { "the fixture's signature is not in the short form" }
        val r = content.copyOfRange(2, 2 + content[1])
        val rest = content.copyOfRange(2 + content[1], content.size)
        for ((name, candidate) in mapOf(
            "a byte after the sequence" to signature + 0,
            "a third element in the sequence" to byteArrayOf(0x30, (content.size + 3).toByte()) + content + byteArrayOf(2, 1, 0),
            "a zero in front of r" to byteArrayOf(0x30, (content.size + 1).toByte(), 2, (r.size + 1).toByte(), 0) + r + rest,
            "the length in its long form" to byteArrayOf(0x30, 0x81.toByte(), content.size.toByte()) + content,
            "r without its sign byte, or cut" to byteArrayOf(0x30, (content.size - 1).toByte(), 2, (r.size - 1).toByte()) + r.copyOfRange(1, r.size) + rest,
            "nothing" to ByteArray(0),
            "another message's" to BundleVerifier.parse(Fixtures.bytes(Fixtures.MADE + "good-slsa-v02.bundle.json")).signature,
        )) assertTrue(!Ecdsa.verify(key, message, candidate), name)
        assertTrue(!Ecdsa.verify(key, message + 0, signature), "another message")
    }

    @Test fun anUnknownMemberIsRefusedAtEveryLevelOfABundle() {
        for (name in listOf("mediaType", "payloadType", "sig", "certificate", "rawBytes", "canonicalizedBody", "signedEntryTimestamp", "treeSize", "envelope", "kind", "keyId")) {
            val bundle = good.replaceFirst("\"$name\":", "\"surprise\": 1, \"$name\":")
            check(bundle != good) { name }
            assertRefused(BundleRefusal.BUNDLE_INVALID, "beside $name") { BundleVerifier.parse(bundle.toByteArray()) }
        }
    }

    @Test fun hostileTimesAreRefusals() {
        for (time in listOf("9223372036", "9223372037", "10000000000", "999999999999999999")) {
            val bundle = good.replace("\"integratedTime\": \"1783918860\"", "\"integratedTime\": \"$time\"")
            check(bundle != good)
            assertRefused(BundleRefusal.LOG_ENTRY_INVALID, time) { Fixtures.verifier().verify(bundle.toByteArray(), Fixtures.digest, Fixtures.policy) }
        }
        val der = BundleVerifier.parse(Fixtures.good).certificate.der
        val at = (0 until der.size - 1).first { der[it] == 0x17.toByte() && der[it + 1] == 0x0d.toByte() }
        assertNotNull(Certificate.parse(der))
        for (text in listOf("ZZ0101000000Z", "26071305000ZZ", "2607130500000", "+60713050000Z", "26 713050000Z")) {
            assertNull(Certificate.parse(der.copyOf().also { text.toByteArray().copyInto(it, at + 2) }), text)
        }
    }

    @Test fun aCertificateIsStrictDerThroughout() {
        val der = BundleVerifier.parse(Fixtures.good).certificate.der
        check(der[0] == 0x30.toByte() && der[1] == 0x82.toByte())
        val length = der.copyOfRange(2, 4)
        val content = der.copyOfRange(4, der.size)
        fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        for ((what, bytes) in mapOf(
            "nothing" to ByteArray(0), "cut short" to der.copyOf(der.size - 1), "a byte after it" to der + 0, "a length with a zero in front" to bytes(0x30, 0x83, 0) + length + content,
            "an indefinite length" to bytes(0x30, 0x80) + content + bytes(0, 0), "a primitive sequence" to bytes(0x10) + der.copyOfRange(1, der.size),
            "a tag of two octets" to bytes(0x3f, 0x10) + der.copyOfRange(1, der.size),
        )) assertNull(Certificate.parse(bytes), what)
        val name = String(der, Charsets.ISO_8859_1).indexOf(String(bytes(0x06, 0x03, 0x55, 0x04, 0x0a), Charsets.ISO_8859_1))
        assertNull(Certificate.parse(der.copyOf().also { it[name + 1] = 0x7f }), "a length past the end inside a name")
        fun nested(depth: Int) = (1 until depth).fold(bytes(5, 0)) { inner, _ -> DerReader.encode(0x30, inner) }
        assertTrue(DerReader.isWhole(nested(50)) && !DerReader.isWhole(nested(51)) && !DerReader.isWhole(nested(100_000 / 4)))
        for (tag in listOf(bytes(0x9f, 0x01), bytes(0x9f, 0x21), bytes(0x1f, 0x21), bytes(0xbf, 0x21), bytes(0x5f, 0x81, 0))) assertTrue(!DerReader.isWhole(tag + 0) && !DerReader.isWhole(DerReader.encode(0x30, tag + 0)))
        assertContentEquals(bytes(7), DerReader.single(bytes(4, 1, 7), 4)?.content)
        assertNull(DerReader.single(bytes(4, 1, 7), 0x0c))
        assertTrue(DerReader.isWhole(bytes(0x30, 2, 5, 0)) && !DerReader.isWhole(bytes(0x30, 2, 0, 0)) && !DerReader.isWhole(bytes(0x30, 2, 0x20, 0)))
        assertNull(DerReader.single(bytes(4, 1, 7, 0), 4))
    }

    @Test fun aPemCertificateIsOneBlock() {
        val der = ByteArray(100) { it.toByte() }
        val base64 = Base64.getEncoder().encodeToString(der)
        val first = base64.take(64)
        val rest = base64.drop(64)
        val begin = "-----BEGIN CERTIFICATE-----\n"
        val end = "\n-----END CERTIFICATE-----"
        val good = "$begin$first\n$rest$end"
        for (text in listOf(good, "$good\n", "$begin$base64$end")) assertContentEquals(der, Pem.certificate(text.toByteArray()), text)
        for (text in listOf(
            "", begin, "$begin$end", "\n$good", "x$good", "$good\n\n", "${good}x", "$good\n$good", "$begin$base64-----END CERTIFICATE-----",
            good.replace("BEGIN CERTIFICATE", "BEGIN CERTIFICATF"), good.replace("END CERTIFICATE", "END CERTIFICATF"), "-----BEGIN CERTIFICATE-----$base64$end",
            "$begin$first$$rest$end", "$begin$first\r\n$rest$end", "$begin$first $rest$end", "${begin}a: b\n\n$base64$end",
        )) assertNull(Pem.certificate(text.toByteArray()), text)
    }

    @Test fun aTextIsReadOnceForEveryLevel() {
        var read = 0
        fun parse(text: String): JsonValue? {
            GoJson.onRead.set { read += it }
            try {
                return StrictJson.parse(text.toByteArray())
            } finally {
                GoJson.onRead.remove()
            }
        }
        for (text in listOf("[".repeat(64) + "]".repeat(64), "[" + "[[[[[[1]]]]]],".repeat(1000) + "{\"a\":{\"a\":[{\"b\":1}]}}]")) {
            read = 0
            assertNotNull(parse(text))
            assertEquals(text.length, read)
        }
        for (text in listOf(
            "{\"a\":1,\"a\":1}", "{\"a\":1,\"\\u0061\":2}", "[[{\"b\":[{\"a\":1,\"c\":{},\"a\":[]}]}]]", "[".repeat(65) + "]".repeat(65), "{\"a\":".repeat(64) + "{}" + "}".repeat(64), "[1", "",
        )) assertNull(parse(text), text)
        assertNull(StrictJson.parse(Fixtures.hex("22ff22")))
        assertNull(StrictJson.parse(Fixtures.hex("7b22c080223a317d")))
        assertEquals(2, (parse("{\"\u00e9\":1,\"e\u0301\":2}") as JsonValue.Obj).fields.size)
    }

    @Test fun everyKeyAndSignatureGetsTheSharedAnswer() {
        val vectors = kotlinx.serialization.json.Json.parseToJsonElement(String(Fixtures.bytes("test-fixtures/mobile/platform-crypto/vectors.json"))).jsonArray.map { it.jsonObject }
        assertEquals(231, vectors.size)
        val different = vectors.filter { vector ->
            val key = Fixtures.hex(vector.string("key")!!)
            val message = Fixtures.hex(vector.string("message")!!)
            val signature = Fixtures.hex(vector.string("signature")!!)
            val answer = if (vector.string("op") == "ed25519") {
                TrustedRootData.LogKey.Ed25519Key(key).verifies(signature, message)
            } else {
                val parsed = Ecdsa.publicKey(key)
                parsed != null && when (vector.string("op")) {
                    "key" -> true
                    "digest" -> message.size == 32 && Ecdsa.verifyDigest(parsed, message, signature)
                    else -> Ecdsa.verifyDigest(parsed, when (vector.string("hash")) { "sha256" -> Bytes.sha256(message); "sha384" -> Bytes.sha384(message); else -> Bytes.sha512(message) }, signature)
                }
            }
            answer.toString() != vector.getValue("go").jsonPrimitive.content
        }
        val (stricter, looser) = different.partition { it.getValue("go").jsonPrimitive.content == "true" }
        val small = listOf("identity", "identity-sign-bit", "identity-not-reduced", "order-4-not-reduced").flatMap { listOf("$it/zero-s-identity-r", "$it/zero-s-identity-r-and-it-holds") } +
            listOf("order-2", "order-4", "order-8", "order-8-other").map { "$it/zero-s-identity-r-and-it-holds" }
        assertEquals(small.map { "ed25519/key-of-$it" }.toSet(), stricter.map { it.string("id")!! }.toSet())
        assertEquals(setOf("ed25519/key-with-a-part-of-order-8/only-with-the-cofactor", "ed25519/r-with-a-part-of-order-8/only-with-the-cofactor"), looser.map { it.string("id")!! }.toSet())
    }

    @Test fun aLogsNameIsTheHostOfItsUrl() {
        for (url in listOf("https://log.test", "https://log.test/", "https://log.test:8443/a/b", "http://log.test")) assertEquals("log.test", BundleVerifier.host(url), url)
        for (url in listOf(
            "", "log.test", "https://", "https:///a", "https://:8443", "https://log+x.test", "https://a@log.test", "https://a:b@log.test", "https://log.test?a", "https://log.test#a", "https://l%6fg.test",
            "https://log test",
        )) assertNull(BundleVerifier.host(url), url)
    }

    @Test fun aTimestampStatesItsTimeOnlyWhenItIsOne() {
        val material = Fixtures.json(Fixtures.FILES + "good-timestamp.bundle.json").getValue("verificationMaterial").jsonObject
        val stamp = material.getValue("timestampVerificationData").jsonObject.getValue("rfc3161Timestamps").jsonArray[0].jsonObject
        val response = Base64.getDecoder().decode(stamp.string("signedTimestamp"))
        assertEquals(material.getValue("tlogEntries").jsonArray[0].jsonObject.string("integratedTime"), statedTime(response)?.toString())
        for (bad in listOf(ByteArray(0), response + 0, response.copyOf(response.size - 1))) assertNull(statedTime(bad))
        assertNull(statedTime(response.copyOf().also { it[lastElement(it) + 1]++ }))
        val latinResponse = String(response, Charsets.ISO_8859_1)
        val parameters = latinResponse.indexOf("\u0005\u0000\u0004\u0020")
        assertNull(statedTime(response.copyOf().also { check(parameters > 0); it[parameters + 1] = 4 }))
        val text = String(response, Charsets.ISO_8859_1)
        for ((what, from, to) in listOf(
            Triple("signed data", "2a864886f70d010702", "2a864886f70d010703"), Triple("TSTInfo", "2a864886f70d0109100104", "2a864886f70d0109100105"), Triple("the time", "180f3230", "170f3230"),
        )) {
            fun latin(hex: String) = String(Fixtures.hex(hex), Charsets.ISO_8859_1)
            val changed = text.replaceFirst(latin(from), latin(to))
            check(changed != text) { what }
            assertNull(statedTime(changed.toByteArray(Charsets.ISO_8859_1)), what)
        }
    }

    @Test fun aLoggedHashSaysItIsSha256() {
        for (file in listOf(Fixtures.MADE, Fixtures.FILES).map { it + "good.bundle.json" }) {
            val parsed = BundleVerifier.parse(Fixtures.bytes(file))
            fun check(body: String) = Rekor.verifyBody(body.toByteArray(), parsed.signed, parsed.signature, parsed.certificate.der)
            val body = String(parsed.entry.body)
            check(body)
            for (at in Regex("sha256").findAll(body).map { it.range }) assertRefused(BundleRefusal.LOG_ENTRY_INVALID, file) { check(body.replaceRange(at, "sha512")) }
        }
    }

    @Test fun aBundleAndARootAreAMebibyteAtMost() {
        fun padded(json: ByteArray, size: Int) = json + ByteArray(size - json.size) { ' '.code.toByte() }
        val root = Fixtures.bytes(Fixtures.MADE + "trusted-root.json")
        SigstoreBundle.fromJson(padded(Fixtures.good, 1 shl 20))
        TrustedRoot.fromJson(padded(root, 1 shl 20))
        assertRefused(BundleRefusal.BUNDLE_INVALID) { SigstoreBundle.fromJson(padded(Fixtures.good, (1 shl 20) + 1)) }
        assertRefused(BundleRefusal.TRUSTED_ROOT_INVALID) { TrustedRoot.fromJson(padded(root, (1 shl 20) + 1)) }
    }

    private fun lastElement(der: ByteArray): Int {
        var reader = DerReader(der)
        while (true) {
            var last: DerReader.Element? = null
            while (!reader.isAtEnd) last = reader.next()!!
            if (last!!.tag and 0x20 == 0) return last.start
            reader = last.reader()
        }
    }
}

private fun statedTime(response: ByteArray): Long? = TimestampResponse.parse(response)?.statedTime

object Fixtures {
    const val MADE = "test-fixtures/mobile/derived/provenance/"
    const val FILES = "test-fixtures/mobile/derived/sigstore/"
    const val DATED = "test-fixtures/mobile/derived/sigstore-timestamps/"
    const val RECORDED = "test-fixtures/provenance/"
    const val SIGNERS = "test-fixtures/mobile/signers/"
    private val root = File(System.getProperty("fixtures.root") ?: error("fixtures.root is not set"))

    fun file(path: String): File = File(root, path)
    fun bytes(path: String): ByteArray = file(path).readBytes()
    fun text(path: String): String = file(path).readText()
    fun json(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject
    fun cases(name: String): List<JsonObject> = json("test-fixtures/mobile/cases/$name.json").getValue("cases").jsonArray.map { it.jsonObject }
    fun verifier(root: String = MADE + "trusted-root.json"): Verifier = Verifier(TrustedRoot.fromJson(bytes(root)))
    fun hex(text: String): ByteArray = Hex.decodePlain(text)!!

    val good = bytes(MADE + "good.bundle.json")
    val digest = hex("5f6d0f3b4c1e2a9d8b7c6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b")
    const val IDENTITY = "https://github.com/example/app/.github/workflows/release.yml@refs/tags/v1.2.3"
    val policy = VerificationPolicy.gitHubWorkflow("example/app", ".github/workflows/release.yml")
}

fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

val VerifiedBundle.statement: String? get() = (content as? VerifiedBundle.Content.Statement)?.json

fun Verifier.verify(json: ByteArray, digest: ByteArray, policy: VerificationPolicy): VerifiedBundle = verifyDigest(SigstoreBundle.fromJson(json), digest, policy)

fun refusal(check: () -> Unit): BundleRefusal? = try {
    check()
    null
} catch (e: BundleRefusedException) {
    e.refusal
}

fun assertRefused(reason: BundleRefusal, message: String? = null, check: () -> Unit) =
    kotlin.test.assertEquals(reason, assertFailsWith<BundleRefusedException>(message, check).refusal, message)
